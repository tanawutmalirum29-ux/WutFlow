package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.*

internal fun Double.rounded() = (this*100000).roundToLong()/100000.0
internal fun V.xy() = JSONArray(listOf((x/2).rounded(),y.rounded()))
internal fun V.vector() = JSONArray(listOf(x.rounded(),y.rounded()))
internal fun Ball.json() = JSONArray(listOf(id,(p.x/2).rounded(),p.y.rounded(),radius.rounded()))
internal fun Shot.json() = JSONArray(listOf(angle.rounded(),power.rounded(),spin.x.rounded(),spin.y.rounded()))
internal fun Sample.json() = JSONArray(listOf(ms,id,(p.x/2).rounded(),p.y.rounded(),v.x.rounded(),v.y.rounded()))
internal fun Trace.json() = JSONObject().put("path",JSONArray(path.map { it.json() }))
    .put("end",JSONArray(end.map { it.json() })).put("potted",JSONArray(potted.toList()))
    .put("duration_ms",duration).put("stopped",stopped)
    .put("events",JSONArray(events.map {
        JSONArray(listOf(it.ms,it.kind.ordinal,it.id,it.other,(it.contact.x/2).rounded(),it.contact.y.rounded(),
            it.incoming.x.rounded(),it.incoming.y.rounded(),it.outgoing.x.rounded(),it.outgoing.y.rounded()))
    }))

internal fun Model.json():JSONObject {
    val extended=dynamics!=PoolDynamics.DEFAULT || formulaVersion!=null
    return JSONObject().put("game_id","pool").put("schema",if(extended)2 else 1)
        .put("version",version).put("coefficients",JSONArray(k.values())).apply {
            if(extended) put("parameters",JSONObject().also { o ->
                PoolParameter.writable.filterNot { it.coefficient }.forEach { p ->
                    if(p.value(this@json)!=p.baseline)o.put(p.id,p.value(this@json))
                }
            })
            formulaVersion?.let{put("formula_version",it)}
        }
}

internal fun parseModel(o: JSONObject): Model {
    val schema=o.getInt("schema")
    require(schema in 1..2 && o.length()==(if(schema==1)4 else if(o.has("formula_version"))6 else 5))
    require(o.getString("game_id")=="pool")
    val version=o.getString("version")
    require(version.matches(Regex("[0-9]{1,5}([.][0-9]{1,5}){2}")))
    val a=o.getJSONArray("coefficients")
    require(a.length()==5 && (0 until 5).all{a.get(it) is Number})
    val m=Model(version,Coefficients(a.getDouble(0),a.getDouble(1),a.getDouble(2),a.getDouble(3),a.getDouble(4)))
    if(schema==1)return m
    val changes=PoolFormulaChannel.values(o.getJSONObject("parameters"))
    require(changes.keys.none{PoolParameter.lookup(it).coefficient})
    return PoolFormulaChannel.merge(m,changes).copy(formulaVersion=o.optString("formula_version").takeIf{it.isNotEmpty()}?.also{require(PoolRelease.validVersion(it))})
}

internal object PoolData {
    fun base(app: String,model: Model,source: String,width: Int,height: Int,time: Long) =
        JSONObject().put("id",UUID.randomUUID().toString()).put("time_ms",time).put("source",source)
            .put("app_version",app).put("model_versions",model.json())
            .put("resolution",JSONArray(listOf(width,height)))

    fun detection(d: Detection,w: Int,h: Int): JSONObject {
        val b=d.table
        val ui=d.ui
        return JSONObject().put("table",JSONArray(listOf(b.l.toDouble()/w,b.t.toDouble()/h,
            b.r.toDouble()/w,b.b.toDouble()/h).map { it.rounded() }))
            .put("holes",JSONArray(d.pockets.map { it.xy() }))
            .put("tray",d.surround.tray).put("group_left",d.surround.leftGroup)
            .put("group_right",d.surround.rightGroup)
            .put("balls",JSONArray(d.balls.filterNot { it.remembered }.map {
                JSONArray(listOf(it.number ?: -1,(it.center.x/2).rounded(),it.center.y.rounded(),
                    it.radius.rounded(),it.confidence.rounded()))
            })).put("confidence",d.confidence.rounded())
            .put("cue_deg",ui.cueAngle).put("aim_deg",ui.aimAngle).put("contact",ui.contact?.xy())
            .put("pull",ui.pull?.rounded()).put("power",ui.power?.rounded()).put("spin",ui.spin?.vector())
            .put("meter",ui.meter?.let { m ->
                JSONArray(listOf(m.l.toDouble()/w,m.t.toDouble()/h,m.r.toDouble()/w,m.b.toDouble()/h).map { it.rounded() })
            })
    }

    // Palette RLE keeps evidence small. Only the local simulator can supply
    // these pixels. Device screenshots are never read by the batch builder.
    private fun picture(balls: List<Ball>): JSONArray {
        val f=PracticeTable.render(balls,144)
        val out=JSONArray().put(f.w).put(f.h)
        var i=0
        while (i<f.rgb.size) {
            val color=f.rgb[i]
            var j=i+1
            while (j<f.rgb.size && f.rgb[j]==color) j++
            out.put(j-i).put(color and 0xffffff)
            i=j
        }
        return out
    }

    fun record(app: String,model: Model,stage: Int,bin: Int,e: Experiment,time: Long): JSONObject {
        val error=e.errors
        val ok=PoolCourse.passed(stage,e)
        val valid=e.complete && e.detection?.ready==true && e.accuracy>=.999
        val shots=JSONArray()
        val images=JSONArray()
        for (run in e.runs) {
            shots.put(JSONObject().put("start",JSONArray(run.start.map { it.json() }))
                .put("shot",run.action.json()).put("predictions",run.forecast.json())
                .put("actual_results",run.observed.json()))
            images.put(picture(run.start))
            images.put(picture(run.observed.end.filterNot { it.id in run.observed.potted }))
        }
        return base(app,model,"simulator",720,400,time).put("stage",stage).put("bin",bin)
            .put("observations",e.detection?.let { detection(it,720,400) } ?: JSONObject.NULL)
            .put("table",JSONArray(listOf(40.0/720,.1,680.0/720,.9)))
            .put("holes",JSONArray(PoolPhysics.pockets.map { it.xy() }))
            .put("hits",e.hits).put("expected",max(e.scenario.balls.size,e.detection?.balls?.size ?: 0))
            .put("trajectories",shots).put("screenshots",images)
            .put("errors",JSONObject().put("angle_deg",error.angle?.rounded()).put("power",error.force?.rounded())
                .put("rail_deg",error.rail?.rounded()).put("final",error.final.rounded())
                .put("speed",error.speed.rounded()).put("distance",error.distance.rounded())
                .put("impacts",error.collisions).put("pockets",error.pockets))
            .put("usable",valid && ok && error.collisions==0 && error.pockets==0).put("passed",ok)
            .put("failed_cases",when {
                !valid -> "uncertain"
                !ok -> "lesson"
                error.pockets+error.collisions>0 -> "events"
                else -> "none"
            })
    }

    const val REPLAY_MS=1500
    fun replayTrace(records: List<JSONObject>): ByteArray {
        require(records.size in 1..12)
        val events=JSONArray()
        records.forEachIndexed { i,item ->
            events.put(JSONObject().put("t_ms",i*REPLAY_MS).put("plot",JSONObject.NULL)
                .put("type",if (item.getString("source")=="screen") "pool_screen" else "pool_replay")
                .put("data",item))
        }
        return JSONObject().put("schema",1).put("recording_offset_ms",0)
            .put("settings",JSONObject().put("game_id","pool").put("mode","POOL_REPLAY"))
            .put("events",events).put("dropped_events",0).toString().toByteArray()
            .also { require(it.size<=220*1024) }
    }

    fun batch(records: List<JSONObject>): ByteArray {
        require(records.size in 1..12)
        return JSONObject().put("schema",1).put("game_id","pool").put("confirmed",true)
            .put("records",JSONArray(records)).toString().toByteArray().also { require(it.size<=1_400_000) }
    }
}

/** Sufficient statistics, selection history and the next reproducible seed.
 * Committed in the same transaction as the complete experiment. */
internal class Progress(val state: JSONObject = JSONObject()) {
    val stage get() = state.optInt("stage",1)
    val total get() = state.optInt("total",0)
    private fun numbers(name: String) = state.optJSONArray(name) ?: JSONArray(listOf(0,0,0,0))
    private fun retry(): JSONArray? {
        val saved=state.optJSONArray("retry") ?: return null
        // Alternate an exact retry with a fresh scenario so a small retry
        // set cannot trap the learner in identical repeats indefinitely.
        if (stage!=10 || saved.length()==0 || total%2==0) return null
        return saved.getJSONArray((total/2)%saved.length())
    }
    fun bin() = retry()?.getInt(1) ?: PoolCourse.select(List(4) { numbers("counts").getInt(it) },
        List(4) { numbers("risk").getDouble(it) })
    fun scenario(bin: Int): Scenario {
        val original=retry() ?: return PoolCourse.generate(stage,bin,total)
        return PoolCourse.generate(original.getInt(0),original.getInt(1),original.getInt(2))
    }
    fun markReview(record:JSONObject) {
        retry()?.let { record.put("review_of",it).put("usable",false) }
    }

    fun accept(record: JSONObject) {
        val bin=record.getInt("bin")
        val errors=record.getJSONObject("errors")
        fun add(key: String,n: Int=1) { state.put(key,state.optInt(key,0)+n) }
        val counts=numbers("counts")
        val risk=numbers("risk")
        val passed=record.getBoolean("passed")
        val failed=record.getString("failed_cases")!="none"
        if (failed) {
            add("failed")
            state.put("last_failure",record.getString("id"))
            if (stage in 2..9) {
                val retry=state.optJSONArray("retry") ?: JSONArray()
                if (retry.length()>=24) retry.remove(0)
                state.put("retry",retry.put(JSONArray(listOf(stage,bin,total))))
            }
        }
        add("total")
        add("hits",record.getInt("hits"))
        add("expected",record.getInt("expected"))
        if (!failed && passed && record.getBoolean("usable")) add("verified_usable")
        for (key in listOf("angle_deg","power","rail_deg","final")) {
            if (errors.has(key)) {
                add(key+"_n")
                state.put(key,state.optDouble(key,0.0)+errors.getDouble(key))
            }
        }
        state.put("counts",counts.put(bin,counts.getInt(bin)+1))
        state.put("risk",risk.put(bin,errors.getDouble("final")*5+if (passed) 0.0 else 1.0))
        val window=state.optString("window","").plus(if (passed) "1" else "0").takeLast(8)
        state.put("window",window)
        if (stage<10 && (0..3).all { counts.getInt(it)>0 } && window.count { it=='1' }>=6) {
            state.put("stage",stage+1).remove("window")
            state.remove("counts")
            state.remove("risk")
        }
    }

    fun report(): JSONObject {
        val result=JSONObject().put("total",total).put("usable",state.optInt("verified_usable",0))
            .put("stage",stage).put("failed",state.optInt("failed",0))
            .put("recommend_bin",bin()).put("last_failure",state.optString("last_failure","").ifEmpty { null })
        val n=state.optInt("expected",0)
        if (n>0) result.put("detection_accuracy",(state.getInt("hits").toDouble()/n).rounded())
        for (key in listOf("angle_deg","power","rail_deg","final")) {
            val count=state.optInt(key+"_n",0)
            if (count>0) result.put(key,(state.getDouble(key)/count).rounded())
        }
        return result
    }
}
