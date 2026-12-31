package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** One directly measured label per effect and per shot. Normal speeds on
 * opposite sides of an impact are interval estimates. They are not the
 * instantaneous coefficients used by PoolPhysics. */
internal object StudySignals {
    private data class Point(val ms:Int,val cue:V,val target:V?)
    // Positive means the cue rolled further along the predicted final
    // leg. After a square bank the launch axis would give the wrong sign.
    fun residual(data:JSONObject,before:JSONObject,angle:Double):JSONArray? {
        val locked=before.optJSONArray("baseline_stop") ?: return null
        val actual=data.optJSONArray("actual_stop") ?: return null
        val solo=before.has("solo_reference")
        val tolerance=if (solo) 2.5 else 2.0
        if (abs(data.optDouble("power_delta_pp")) !in .0..tolerance ||
            abs(data.optDouble("angle_delta_deg")) !in .0.. .30) return null
        val error=V((actual.getDouble(0)-locked.getDouble(0))*2,actual.getDouble(1)-locked.getDouble(1))
        var axis=V.direction(angle)
        if (solo) {
            val forecast=before.optJSONObject("baseline_prediction") ?: before.optJSONObject("prediction") ?: return null
            val events=forecast.getJSONArray("events")
            if (events.length()>0) {
                val last=events.getJSONArray(events.length()-1)
                if (last.getInt(1)!=Impact.CUSHION.ordinal || last.getInt(2)!=0) return null
                axis=V(last.getDouble(8),last.getDouble(9)).unit()
                if (axis==V.ZERO) return null
            }
            // Angular misses and pocket branches do not identify a force correction.
            if (abs(error dot axis.normal())>.04+.1*error.length()) return null
        }
        val signed=error dot axis
        if (signed !in -1.0..1.0) return null
        return JSONArray(listOf((data.getDouble("measured_pct")*.01).rounded(),signed.rounded()))
    }

    fun measure(data:JSONObject,before:JSONObject,spin:V,stroke:JSONObject,angle:Double):JSONObject {
        val out=JSONObject()
        fun put(name:String,x:Double,y:Double) {
            val effect=StudyEffect.valueOf(name)
            if (x in .0..1.0 && y in effect.low..effect.high)
                out.put(name,JSONArray(listOf(x.rounded(),y.rounded())))
        }
        val power=data.getDouble("measured_pct")*.01
        if (spin==V.ZERO) {
            if (power>=.1) put("LAUNCH",power,data.optDouble("speed_h_s"))
            // CueMotion.drag requires a continuous pre-contact straight
            // segment, at least 5 distinct samples and a 300 ms baseline.
            val drag=stroke.optDouble("drag")
            if (data.has("speed_h_s") && (drag>=.25 || drag in .05.. .15 && data.getDouble("speed_h_s")<=.8))
                put("DRAG",power,drag)
            residual(data,before,angle)?.let { out.put("RESIDUAL",it) }
        }
        val events=data.getJSONArray("events")
        val samples=data.getJSONArray("samples")
        val cue=data.getInt("cue_key")
        val target=data.optInt("target_key",-1)
        val keys=data.getJSONArray("contact_keys")
        fun point(i:Int):Point? {
            val frame=samples.optJSONArray(i) ?: return null
            val balls=frame.optJSONArray(1) ?: return null
            fun position(id:Int):V? {
                for (j in 0 until balls.length()) {
                    val b=balls.getJSONArray(j)
                    if (b.getInt(0)==id) return V(b.getDouble(2)*2,b.getDouble(3))
                }
                return null
            }
            return Point(frame.getInt(0),position(cue) ?: return null,position(target))
        }
        // Isolate the first white contact. Discard extra impacts, long
        // exposure gaps and strokes with an unresolved contact neighbour.
        val hit=(0 until events.length()).firstOrNull { events.getJSONArray(it).getInt(2)==0 } ?: return out
        val event=events.getJSONArray(hit)
        val ms=event.getInt(0)
        val i=(2 until samples.length()-2).firstOrNull { samples.getJSONArray(it).getInt(0)==ms } ?: return out
        val window=(i-2..i+2).map { point(it) ?: return out }
        // A 7 Hz capture has ~143 ms between frames. Only an isolated
        // cue may use PoolContacts' full 200 ms window. Still require all
        // five centres, one event and a reversal of the normal component.
        val limit=if (data.optBoolean("solo_valid") && event.getInt(1)==Impact.CUSHION.ordinal) 200 else 125
        if (window.zipWithNext().any { (a,b)->b.ms-a.ms !in 15..limit } ||
            (0 until events.length()).any { it!=hit && events.getJSONArray(it).getInt(0) in window.first().ms..window.last().ms }) return out
        val (a,b,c,d,e)=window
        val incoming=(b.cue-a.cue)*(1000.0/(b.ms-a.ms))
        val outgoing=(e.cue-d.cue)*(1000.0/(e.ms-d.ms))
        val v=incoming.length()
        if (v !in .18..4.0 || (b.cue-a.cue).length()<.015 ||
            (incoming.unit() dot (c.cue-b.cue).unit())<.94 || outgoing.length()>1.3*v) return out
        val other=event.getInt(3)
        when (event.getInt(1)) {
            Impact.CUSHION.ordinal -> {
                val n=when (other) {
                    0 -> V(-1.0,.0)
                    1 -> V(1.0,.0)
                    2 -> V(.0,-1.0)
                    3 -> V(.0,1.0)
                    else -> return out
                }
                val normal=incoming dot n
                if (normal<.16 || (outgoing dot n)>=-.05) return out
                if (spin==V.ZERO) put("REBOUND",normal/v,-(outgoing dot n)/normal)
                if (abs(spin.x)>.1 && abs(spin.y)<.05 && normal/v>.98)
                    put("SIDE",(spin.x+1)/2,((outgoing-incoming) dot n.normal())/normal)
            }
            Impact.BALL.ordinal -> {
                if (data.optBoolean("target_lost") || keys.optInt(other-1,-1)!=target || target<0) return out
                val t=c.target ?: return out
                val n=(t-c.cue).unit()
                if (window.take(2).any { it.target==null || (it.target-t).length()>.009 }) return out
                val transfer=((e.target ?: return out)-(d.target ?: return out))*(1000.0/(e.ms-d.ms))
                val incidence=(incoming dot n)/v
                if (incidence<.25 || (transfer.unit() dot n)<.94 || transfer.length()<.10) return out
                val ratio=transfer.length()/v
                if (spin==V.ZERO && ratio*ratio+outgoing.length()*outgoing.length()/(v*v)<=1.08)
                    put("TRANSFER",incidence,ratio*ratio)
                if (abs(spin.y)>.1 && abs(spin.x)<.05 && incidence>.95)
                    put("FOLLOW",(spin.y+1)/2,(outgoing dot n)/v)
            }
        }
        return out
    }
}
