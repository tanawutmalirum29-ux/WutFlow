package com.wutflow.app.pool.research

import com.wutflow.app.pool.Ball
import com.wutflow.app.pool.Coefficients
import com.wutflow.app.pool.Model
import com.wutflow.app.pool.PoolPhysics
import com.wutflow.app.pool.Shot
import com.wutflow.app.pool.V
import com.wutflow.app.pool.json
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal object Protocol {
    val conditions=buildList {
        add("free")
        for (p in 5..100 step 5) add("power_$p")
        for (a in listOf(0,15,30,45,60,75,85)) add("cut_$a")
        for (n in 0..5) add("rails_$n")
        for (s in listOf("centre","top","bottom","left","right","top_left","top_right","bottom_left","bottom_right"))
            add("spin_$s")
        add("single")
        add("chain")
    }
    fun repetitions(key:String):Int=when {
        (key.removePrefix("power_").toIntOrNull() ?: 0)>=75 -> 10
        (key.removePrefix("cut_").toIntOrNull() ?: 0)>=60 -> 10
        (key.removePrefix("rails_").toIntOrNull() ?: 0)>=2 -> 10
        else -> 5
    }
    fun plan(condition:String,dataset:String)=json("target_only" to condition,"dataset" to dataset,
        "controlled" to "Keep table, cue, layout and other inputs fixed within each trial. Rails 5 means 5+. Repeat from the same marks.",
        "conditions" to JSONArray(conditions.drop(1).map { json("axis" to it,"repetitions" to repetitions(it)) }),
        "split" to "Lock role before capture. Keep a whole session in one split. Reserve independent sessions for validation.")
}

/** The only bridge into the predictor. Reads finalized observations; never writes to the model store. */
internal object OfflineValidation {
    private data class Case(val initial:List<Ball>,val shot:Shot,val holes:List<V>,val end:Ball) {
        fun error(k:Coefficients):Double? {
            val trace=PoolPhysics.play(initial,shot,k,holes=holes,recordPath=false)
            if (!trace.stopped || 0 in trace.potted) return null
            return (trace.end.single { it.id==0 }.p-end.p).length()
        }
    }
    private fun parse(o:JSONObject):Case? {
        if (!o.optBoolean("continuous") || o.optString("status")!="OPTICAL_STOP") return null
        val power=o.optDouble("gauge")
        val angle=o.optDouble("cue_deg").takeIf { it.isFinite() } ?: o.optDouble("aim_deg")
        if (power !in .001..1.0 || !angle.isFinite()) return null
        val spin=o.optJSONArray("spin_ui")?.vector() ?: return null
        val holes=o.getJSONArray("pockets")
        if (holes.length()!=6) return null
        fun balls(key:String):List<Ball> {
            val arr=o.getJSONArray(key)
            return (0 until arr.length()).map {
                val b=arr.getJSONObject(it)
                require(b.getDouble("confidence")>=.74 && !b.isNull("number"))
                Ball(b.getInt("number"),b.getJSONArray("p").vector(),b.getDouble("r"))
            }
        }
        val before=balls("before")
        val after=balls("after")
        if (before.map { it.id }.sorted()!=after.map { it.id }.sorted()) return null
        return Case(before,Shot(angle,power,spin),List(6) { holes.getJSONArray(it).vector() },after.single { it.id==0 })
    }
    private fun variants(k:Coefficients)=buildMap {
        for (delta in listOf(-.05,.05)) {
            val factor=1+delta
            val suffix=if (delta>0) "+5%" else "-5%"
            fun add(name:String,alter:()->Coefficients) {
                runCatching { alter() }.getOrNull()?.let { put(name+suffix,it) }
            }
            add("speed") { k.copy(speed=k.speed*factor) }
            add("drag") { k.copy(drag=k.drag*factor) }
            add("cushion") { k.copy(cushion=k.cushion*factor) }
            add("restitution") { k.copy(restitution=k.restitution*factor) }
            add("spin") { k.copy(spin=k.spin*factor) }
        }
    }
    fun run(dir:File,model:Model?,dataset:String):JSONObject {
        val groups=sortedMapOf<String,Moments>()
        val sensitivity=sortedMapOf<String,Moments>()
        val outcomes=sortedMapOf<String,Moments>()
        val variations=if (dataset=="TRAIN" && model!=null) variants(model.k) else emptyMap()
        var excluded=0
        var count=0
        val all=Moments()
        val csv=File(dir,"experiment_results.csv.pending")
        csv.bufferedWriter().use { w ->
            w.appendLine("shot,start_us,end_us,dataset,status,gauge_pct,pull,cut_deg,rails,hits,spin_x,spin_y,initial_speed,cue_distance,cue_forward_H,cue_lateral_H,endpoint_error_H")
            ResearchLog.each(dir,Stream.SHOTS) { line ->
                val o=JSONObject(line)
                val t=o.getLong("t_us")
                val trial=runCatching { parse(o) }.getOrNull()
                val gauge=o.optDouble("gauge").takeIf { it.isFinite() }?.times(100)
                val cut=o.optDouble("cut_deg").takeIf { it.isFinite() }
                val rails=o.getInt("cushions")
                val spin=o.optJSONArray("spin_ui")?.vector()
                val forward=o.optDouble("cue_forward_H").takeIf { it.isFinite() }
                val lateral=o.optDouble("cue_lateral_H").takeIf { it.isFinite() }
                if (spin!=null && forward!=null && lateral!=null && gauge!=null && o.optBoolean("continuous")) {
                    val label="power_${(gauge/5).roundToInt()*5}_rails_${rails.coerceAtMost(5)}_hits_${o.getInt("hits")}_spin_${(spin.x*2).roundToInt()}_${(spin.y*2).roundToInt()}"
                    outcomes.getOrPut(label+"_forward") { Moments() }.add(forward,1.0,t)
                    outcomes.getOrPut(label+"_lateral") { Moments() }.add(lateral,1.0,t)
                }
                val error=if (model!=null && trial!=null) runCatching { trial.error(model.k) }.getOrNull() else null
                if (error==null || trial==null) excluded++ else {
                    count++
                    all.add(error,1.0,t)
                    val keys=listOf("power_${(requireNotNull(gauge)/5).roundToInt()*5}",
                        "cut_${cut?.let { (it/15).roundToInt()*15 } ?: "none"}","rails_${rails.coerceAtMost(5)}",
                        "spin_${spin?.let { "${(it.x*2).roundToInt()}_${(it.y*2).roundToInt()}" }}")
                    keys.forEach { groups.getOrPut(it) { Moments() }.add(error,1.0,t) }
                    for ((key,k) in variations) {
                        val changed=runCatching { trial.error(k) }.getOrNull() ?: continue
                        sensitivity.getOrPut(key) { Moments() }.add(changed-error,1.0,t)
                    }
                }
                w.appendLine(listOf(o.getInt("shot"),t,o.getLong("end_us"),dataset,o.getString("status"),gauge,
                    o.optDouble("pull").takeIf { it.isFinite() },cut,rails,o.getInt("hits"),spin?.x,spin?.y,
                    o.getDouble("first_interval_speed"),o.getDouble("cue_distance"),forward,lateral,error).joinToString(",") { it?.toString().orEmpty() })
            }
        }
        check(csv.renameTo(File(dir,"experiment_results.csv")))
        fun describe(m:Map<String,Moments>)=JSONObject().apply { m.forEach { (key,v) -> put(key,v.summary()) } }
        val priorities=if (dataset=="TRAIN") groups.entries.filter { !it.key.startsWith("spin_") }
            .sortedByDescending { it.value.mean+(it.value.sd ?: 0.0) }.take(5)
            .map { json("bin" to it.key,"extra_repeats" to Protocol.repetitions(it.key)) } else emptyList()
        return json("dataset" to dataset,"model" to model?.json(),"compared" to count,"excluded" to excluded,
            "endpoint_error_H" to all.summary(),"by_observed_condition" to describe(groups),
            "spin_ui_outcomes_H" to describe(outcomes),
            "spin_scope" to "UI spin x,y in half-unit bins. Cue displacement relative to first movement. Associations, not isolated effects.",
            "training_sensitivity_delta_H" to describe(sensitivity),"additional_training" to JSONArray(priorities),
            "limits" to "Cue endpoint only, complete visible IDs, gauge, angle and spin required. Missing inputs, pots and unfinished runs excluded. Sensitivity is not causal attribution. No profile changes.")
    }
}
