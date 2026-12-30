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
    fun key(r:LabRoute,pct:Int,spin:V)=
        "${if(r.bank) "bank" else if(r.cut>.55) "cut" else "direct"}-${pct/10}-${if(spin.length()>.1) "spin" else "centre"}"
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
