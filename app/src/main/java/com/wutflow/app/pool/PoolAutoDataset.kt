package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs

internal data class LabResult(val reason:String,val angleError:Double?=null,val measured:Double?=null,
    val powerError:Double?=null,val spinError:Double?=null,val endpoint:Double?=null,
    val pot:Boolean?=null,val speed:Double?=null,val pull:Double?=null,val scratch:Boolean=false,
    val distances:JSONArray=JSONArray()) {
    val learn get()=reason=="OK" && endpoint!=null
    fun json()=JSONObject().put("status",reason).put("angle_error_deg",angleError)
        .put("power_measured",measured).put("power_error_pct",powerError).put("spin_error",spinError)
        .put("stop_error_h",endpoint).put("ball_errors_h",distances).put("target_potted",pot)
        .put("scratch",scratch).put("speed",speed).put("pull",pull).put("learn",learn)
}

/** A local-only experiment. Save the complete hypothesis before dispatch.
 * The later measurements are separate, even if the attempt is interrupted. */
internal class LabTrial(val settings:LabSettings,val choice:LabChoice,val plan:PowerPlan,
    val trace:Trace,val model:Model,val speed:Double?,val expertOutputs:Int,val revision:Int) {
    val id=UUID.randomUUID().toString()
    private val observations=JSONArray()
    private var truncated=false
    fun before():JSONObject {
        val r=choice.route
        return JSONObject().put("schema",1).put("id",id).put("model",model.json())
            .put("expert_outputs",expertOutputs).put("revision",revision)
            .put("strategy",settings.mode.name).put("group",settings.group.name)
            .put("exploring",choice.exploring).put("hypothesis",choice.key)
            .put("target",r.ball).put("pocket",r.pocket).put("bank",r.bank)
            .put("route",r.kind).put("kick_rail",r.kick).put("second",r.second)
            .put("transfer_rail",r.relayRail).put("finish_rail",r.bankRail).put("finisher",r.finisher)
            .put("angle_target",r.angle).put("angle_aligned",plan.angle)
            .put("power_target",choice.percent).put("power_limit",settings.cap).put("fixed",settings.fixed)
            .put("spin_target",choice.spin.vector()).put("speed_calibrated",speed)
            .put("stable_pots_of_3",choice.stablePots).put("lookahead",choice.depth)
            .put("score",choice.score).put("controls",plan.json())
            .put("observations",PoolData.detection(plan.frame,plan.frameW,plan.frameH))
            .put("prediction",trace.json())
    }

    // The shared report contains only the bounded decision and its measured
    // result. The full prediction, frame samples and table crop stay local.
    fun summary(result:LabResult)=JSONObject().put("id",id).put("mode",settings.mode.name)
        .put("model",model.version).put("revision",revision).put("hypothesis",choice.key)
        .put("exploring",choice.exploring).put("target",choice.route.ball).put("pocket",choice.route.pocket)
        .put("route",choice.route.kind).put("finisher",choice.route.finisher)
        .put("angle_target",choice.route.angle).put("angle_aligned",plan.angle)
        .put("power_target",choice.percent).put("spin_target",choice.spin.vector())
        .put("predicted_pots",JSONArray(trace.potted.toList())).put("evaluation",result.json())

    fun observe(at:Long,d:Detection?,keys:List<Int>) {
        if (observations.length()>=1000) { truncated=true;return }
        val positions=d?.balls?.mapIndexed { i,b ->
            JSONArray(listOf(keys.getOrNull(i) ?: -1,b.number ?: -1,(b.center.x/2).rounded(),
                b.center.y.rounded(),b.confidence.rounded()))
        }
        observations.put(JSONArray().put(at-plan.capturedAt).put(positions?.let { JSONArray(it) } ?: JSONObject.NULL))
    }
    fun after(record:JSONObject?,result:LabResult)=JSONObject().put("evaluation",result.json())
        .put("samples",observations).put("truncated",truncated).put("actual",record)

    fun evaluate(record:JSONObject):LabResult {
        val action=record.optJSONObject("power_action")
        val obs=record.optJSONObject("observations")
        val angle=obs?.optDouble("aim_deg")?.takeIf { it.isFinite() }
        val angleError=angle?.let { abs(PoolAutoAim.error(choice.route.angle,it)) }
        val spin=obs?.optJSONArray("spin")?.takeIf { it.length()==2 }?.let { V(it.getDouble(0),it.getDouble(1)) }
        val spinError=spin?.let { (it-choice.spin).length() }
        val measured=action?.optDouble("measured_pct")?.takeIf { it in 0.0..100.0 }
        val error=measured?.let { abs(it-choice.percent) }
        val failed=LabResult("VISION",angleError,measured,error,spinError)
        if (record.optString("source")!="observation" || action==null || action.optInt("target_pct")!=choice.percent ||
            action.optString("status")!="MEASURED") return failed.copy(reason="CONTROL")
        if (record.optString("failed_cases")!="none" || truncated) return failed
        val actual=record.optJSONObject("actual_results")?.optJSONArray("balls") ?: return failed
        val down=record.optJSONArray("potted") ?: return failed
        val pots=(0 until down.length()).map { down.getInt(it) }.toSet()
        val seen=mutableMapOf<Int,V>()
        for (i in 0 until actual.length()) {
            val row=actual.getJSONArray(i)
            val id=row.getInt(0)
            if (id !in 0..15 || id in seen || id in pots || row.getDouble(4)<.74) return failed
            seen[id]=V(2*row.getDouble(1),row.getDouble(2))
        }
        if (seen.keys+pots!=plan.frame.known.map { it.id }.toSet()) return failed
        val scored=failed.copy(pot=choice.route.finisher in pots && 0 !in pots,scratch=0 in pots)
        if (angleError==null || spinError==null) return scored
        if (angleError>PoolAutoAim.TOLERANCE || error==null || error>2.0 ||
            spinError>.10 || measured>settings.cap) return scored.copy(reason="CONTROL")
        val distances=JSONArray()
        val errors=mutableListOf<Double>()
        for (b in trace.end) {
            val q=seen[b.id] ?: continue
            if (b.id in trace.potted) continue
            val start=plan.frame.known.single { it.id==b.id }.p
            if (b.id!=0 && (b.p-start).length()<.005 && (q-start).length()<.01) continue
            val distance=(b.p-q).length()
            errors+=distance
            distances.put(JSONArray(listOf(b.id,distance.rounded())))
        }
        if (errors.isEmpty()) return scored.copy(reason="NO_ENDPOINT")
        val stroke=record.optJSONObject("stroke")?.takeIf { it.optBoolean("cue_continuous") && spin==V.ZERO }
        val pull=stroke?.optDouble("pull")?.takeIf { it in .01..1.0 }
        val speed=stroke?.optDouble("speed")?.takeIf { pull!=null && it in .03..10.0 }
        return scored.copy(reason="OK",endpoint=errors.average(),distances=distances,speed=speed,pull=pull)
    }
}

internal interface PoolAutoDataset {
    fun memory():PoolExperiment
    fun saveCueMemory(memory:PoolExperiment) {}
    fun begin(trial:LabTrial,pixels:Pixels)
    fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment)
}
