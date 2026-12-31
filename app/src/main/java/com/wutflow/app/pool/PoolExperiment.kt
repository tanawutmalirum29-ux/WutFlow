package com.wutflow.app.pool

import org.json.JSONObject
import kotlin.math.*

/** The optical power percentage, shaft travel and early cue speed are
 * independent measurements. Interpolate only between supported anchors. */
internal class PoolPowerCurve(private val data:JSONObject=JSONObject()) {
    data class Anchor(val percent:Double,val pull:Double,val speed:Double,val count:Int)
    fun accept(pct:Double,pull:Double,speed:Double) {
        if (pct !in 1.0..100.0 || pull !in .01..1.0 || speed !in .03..10.0 ||
            abs(pull-pct*.01*GaugeSample.ACTIVE_FRACTION)>.05) return
        val key=(pct/5).roundToInt().toString()
        val row=data.optJSONObject(key) ?: JSONObject().also { data.put(key,it) }
        val n=row.optInt("n")+1
        row.put("n",n)
        for ((k,x) in listOf("pct" to pct,"pull" to pull,"v" to speed)) {
            val mean=row.optDouble(k,0.0)
            val next=mean+(x-mean)/n
            row.put(k,next)
            if (k=="v") row.put("m2",row.optDouble("m2",0.0)+(x-mean)*(x-next))
        }
    }
    fun anchors()=(0..20).mapNotNull { i ->
        val row=data.optJSONObject(i.toString()) ?: return@mapNotNull null
        val v=row.getDouble("v")
        val n=row.getInt("n")
        if (n<3 || row.getDouble("m2")/(n-1)>.04*v*v) null
        else Anchor(row.getDouble("pct"),row.getDouble("pull"),v,n)
    }
    fun at(value:Double,inverse:Boolean=false):Anchor? {
        val a=anchors()
        fun x(p:Anchor)=if (inverse) p.speed else p.percent
        if (a.zipWithNext().any { (l,r)->l.speed>=r.speed || l.pull>=r.pull }) return null
        a.firstOrNull { abs(x(it)-value)<1e-6 }?.let { return it }
        for ((l,r) in a.zipWithNext()) if (value in x(l)..x(r)) {
            val f=(value-x(l))/(x(r)-x(l))
            return Anchor(l.percent+(r.percent-l.percent)*f,l.pull+(r.pull-l.pull)*f,
                l.speed+(r.speed-l.speed)*f,min(l.count,r.count))
        }
        return null
    }
}

/** Aggregate results only after the frozen prediction has been scored.
 * Poorly sampled or inaccurate classes get priority in exploration. */
internal class PoolExperiment(val state:JSONObject=JSONObject()) {
    private fun section(k:String)=state.optJSONObject(k) ?: JSONObject().also { state.put(k,it) }
    val curve=PoolPowerCurve(section("curve"))
    val trials get()=state.optInt("trials")
    val scored get()=state.optInt("scored")
    val potted get()=state.optInt("pots")
    fun mean(k:String)=state.optInt(k+"N").takeIf { it>0 }?.let { state.getDouble(k)/it }
    fun explore(s:LabSettings)=when (s.mode) {
        LabMode.PLAY -> false
        LabMode.LAB -> true
        LabMode.HYBRID -> state.optInt("credit")+s.explore>=100
    }
    fun key(r:LabRoute,pct:Int,spin:V):String {
        val tip=if (spin.length()<=.10) "centre" else buildString {
            if (abs(spin.x)>.08) append(if (spin.x>0) "right" else "left")
            if (abs(spin.y)>.08) append(if (spin.y>0) "follow" else "draw")
            if (spin.length()>.4) append("-deep")
        }
        return "${r.kind}-${pct/10}-$tip"
    }

    // Positional play cannot establish numbered pots. Only compare a
    // continuously tracked white with the pre-dispatch stop prediction.
    // Keep this separate from the power curve and labelled experiments.
    fun observeCue(c:LabChoice,expected:V,record:JSONObject):Boolean {
        val action=record.optJSONObject("power_action") ?: return false
        val obs=record.optJSONObject("observations") ?: return false
        val stroke=record.optJSONObject("stroke") ?: return false
        val spin=obs.optJSONArray("spin") ?: return false
        if (record.optString("source")!="observation" || !stroke.optBoolean("cue_continuous") ||
            stroke.optInt("samples")<3 || action.optString("status")!="MEASURED" ||
            action.optInt("target_pct")!=c.percent || abs(action.optDouble("measured_pct")-c.percent) !in .0..2.0 ||
            abs(PoolAutoAim.error(c.route.angle,obs.optDouble("aim_deg"))) !in .0..PoolAutoAim.TOLERANCE ||
            (V(spin.optDouble(0),spin.optDouble(1))-c.spin).length() !in .0.. .10) return false
        val balls=record.optJSONObject("actual_results")?.optJSONArray("balls") ?: return false
        val i=(0 until balls.length()).singleOrNull { balls.optJSONArray(it)?.optInt(0,-1)==0 } ?: return false
        val cue=balls.getJSONArray(i)
        val point=V(2*cue.optDouble(1),cue.optDouble(2))
        if (cue.optDouble(4) !in .74..1.0 || point.x !in .0..2.0 || point.y !in .0..1.0) return false
        val error=(expected-point).length()
        val buckets=section("cue_routes")
        val row=buckets.optJSONObject(c.key) ?: JSONObject().also { buckets.put(c.key,it) }
        val n=row.optInt("n")+1
        row.put("n",n).put("mean",row.optDouble("mean",0.0)+(error-row.optDouble("mean",0.0))/n)
        record.put("cue_route",JSONObject().put("class",c.key).put("error_h",error.rounded()))
        return true
    }

    // Bounded tie-breaker only. No single outcome can override a safety
    // check or teach a missing object position.
    fun cuePenalty(key:String):Double {
        val row=state.optJSONObject("cue_routes")?.optJSONObject(key) ?: return 0.0
        val n=row.optInt("n")
        if (n<3) return 0.0
        return 4.0*(row.optDouble("mean",.1)/.2-.5).coerceIn(-.5,1.0)*n/(n+4.0)
    }
    fun uncertainty(key:String):Double {
        val row=section("buckets").optJSONObject(key) ?: return 1.0
        val n=row.getInt("n")
        return .65/sqrt(n+1.0)+.35*(row.optDouble("error",0.0)/n/.08).coerceIn(0.0,1.0)
    }
    fun record(settings:LabSettings,key:String,result:LabResult) {
        state.put("trials",trials+1).put("last",result.json().put("class",key))
        if (settings.mode==LabMode.HYBRID) state.put("credit",(state.optInt("credit")+settings.explore)%100)
        fun metric(k:String,v:Double?) {
            if (v==null) return
            state.put(k,state.optDouble(k,0.0)+v).put(k+"N",state.optInt(k+"N")+1)
        }
        metric("angle",result.angleError)
        metric("power",result.powerError)
        if (result.pot!=null) {
            state.put("scored",scored+1)
            if (result.pot) state.put("pots",potted+1)
        }
        if (!result.learn) return
        metric("endpoint",result.endpoint)
        val bucket=section("buckets")
        val row=bucket.optJSONObject(key) ?: JSONObject().also { bucket.put(key,it) }
        row.put("n",row.optInt("n")+1).put("error",row.optDouble("error",0.0)+requireNotNull(result.endpoint))
        result.speed?.let { curve.accept(requireNotNull(result.measured),requireNotNull(result.pull),it) }
    }
}
