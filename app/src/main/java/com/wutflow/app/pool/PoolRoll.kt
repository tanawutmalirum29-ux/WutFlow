package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

internal data class RollGuide(val ball:Int,val radius:Double,val path:List<V>)

/** First clean prediction per ball, compared only with independently observed
 * stationary positions. Keep interrupted/uncertain predictions in the report
 * but never use them as measured stops or training labels. */
internal class PoolRoll(private val cushion:Double=.78,private val expert:PoolExpertModel=PoolExpertModel()) {
    private class Track(val key:Int) {
        val positions=ArrayDeque<PoolPhysics.Position>()
        var prediction:JSONObject?=null
        var guide:RollGuide?=null
    }
    private val tracks=mutableMapOf<Int,Track>()
    private val issued=linkedMapOf<Int,JSONObject>()
    val guides get()=tracks.values.mapNotNull { it.guide }
    val waiting get()=guides.isNotEmpty()
    fun result()=JSONArray(issued.values.toList())
    private fun interrupt(track:Track,why:String) {
        if(track.guide!=null) track.prediction?.put("status",why)
        track.guide=null
    }
    fun gap() {
        tracks.values.forEach { interrupt(it,"GAP") }
        tracks.clear()
    }
    fun finish() { tracks.values.forEach { interrupt(it,"UNCONFIRMED") } }

    fun observe(ms:Int,frame:Detection,keys:List<Int>) {
        if (frame.pockets.size!=6 || keys.size!=frame.balls.size) return gap()
        val height=frame.table.h
        val margin=maxOf(.008,3.0/height)
        val seen=mutableSetOf<Int>()
        for ((index,b) in frame.balls.withIndex()) {
            val id=b.number ?: continue
            if (b.confidence<.74 || b.radius<.02 || frame.balls.count { it.number==id }!=1) continue
            val p=b.center
            fun inside(q:V)=minOf(q.x,2-q.x,q.y,1-q.y)>b.radius+margin
            val others=frame.balls.filterIndexed { i,_ -> i!=index }.map { Ball(it.number ?: -1,it.center,it.radius) }
            val old=tracks[id]
            if (old!=null && (old.key!=keys[index] || ms-old.positions.last().ms !in 10..180)) {
                interrupt(old,"GAP")
                tracks.remove(id)
            }
            // A later contact or pocket traversal invalidates the free-roll
            // continuation, while a rail approach alone must not invalidate a bank.
            if (others.any { (it.p-p).length()<b.radius+it.radius+margin } ||
                frame.pockets.any { (it-p).length()<b.radius*2.6+margin }) {
                tracks.remove(id)?.let { interrupt(it,"CONTACT_OR_POCKET") }
                continue
            }
            val track=tracks.getOrPut(id) { Track(keys[index]) }
            seen+=id
            val samples=track.positions
            samples.addLast(PoolPhysics.Position(ms,p))
            while (ms-samples.first().ms>1100) samples.removeFirst()
            val predicted=track.prediction
            if (predicted!=null) {
                val guide=track.guide ?: continue
                val recent=samples.takeLastWhile { ms-it.ms<=450 }
                if (recent.size>=4 && ms-recent.first().ms>=300 &&
                    recent.all { (it.p-p).length()<=maxOf(.004,2.1/height) }) {
                    predicted.put("stop_ms",ms).put("actual",p.xy())
                        .put("error",(guide.path.last()-p).length().rounded()).put("status","MEASURED")
                    track.guide=null
                }
                continue
            }
            if (id in issued || !samples.all { inside(it.p) }) continue
            if(samples.size<8)continue
            val span=(samples.last().ms-samples.first().ms)/1000.0
            if(span<=0)continue
            val roughSpeed=(samples.last().p-samples.first().p).length()/span
            val drag=expert.predict(ExpertKind.DRAG,id,roughSpeed,0.0,cushion)
            val roll=PoolPhysics.freeRoll(samples,b.radius,height,drag) ?: continue
            // The first rail's incidence controls the compact regressor.
            val axis=roll.velocity.unit()
            val dx=if(axis.x>1e-8)(2-b.radius-p.x)/axis.x else if(axis.x< -1e-8)(b.radius-p.x)/axis.x else Double.POSITIVE_INFINITY
            val dy=if(axis.y>1e-8)(1-b.radius-p.y)/axis.y else if(axis.y< -1e-8)(b.radius-p.y)/axis.y else Double.POSITIVE_INFINITY
            val incidence=if(dx<dy) kotlin.math.abs(axis.x) else kotlin.math.abs(axis.y)
            val normal=expert.predict(ExpertKind.NORMAL,id,roll.speed,incidence,cushion)
            val tangent=expert.predict(ExpertKind.TANGENT,id,roll.speed,incidence,cushion)
            val path=PoolPhysics.rollPath(p,b.radius,roll,normal,frame.pockets,others,margin,tangent) ?: continue
            if(path.points.size<2) continue
            val row=JSONObject().put("ball",id).put("ms",ms).put("from",p.xy()).put("end",path.points.last().xy())
                .put("samples",samples.size).put("span_ms",ms-samples.first().ms)
                .put("speed",roll.speed.rounded()).put("drag",roll.drag.rounded())
                .put("distance",path.distance.rounded()).put("path",JSONArray(path.points.map { it.xy() }))
                .put("rails",JSONArray(path.rails)).put("cushion",normal).put("tangent",tangent)
                .put("rail_profile",if(expert.has(ExpertKind.NORMAL,id)||expert.has(ExpertKind.TANGENT,id)) "learned-real" else if(id==0) "cue-screen-fit" else "signed-model-estimate").put("status","PENDING")
            issued[id]=row
            track.prediction=row
            track.guide=RollGuide(id,b.radius,path.points)
        }
        for(id in tracks.keys.toList()) if(id !in seen) tracks.remove(id)?.let { interrupt(it,"GAP") }
    }
}
