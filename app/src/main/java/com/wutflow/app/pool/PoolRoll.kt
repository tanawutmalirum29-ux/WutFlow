package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

/** Freeze the first clear run for each identified ball. A missing or
 * changing identity ends scoring for that prediction, even if the disk
 * later reappears at the expected stop. */
internal class PoolRoll {
    private class Track(val key:Int) {
        val positions=ArrayDeque<PoolPhysics.Position>()
        var prediction:JSONObject?=null
        var end:V?=null
    }
    private val tracks=mutableMapOf<Int,Track>()
    private val issued=linkedMapOf<Int,JSONObject>()
    val stops get()=tracks.mapNotNull { (id,track) -> track.end?.let { id to it } }.toMap()
    val waiting get()=tracks.values.any { it.end!=null }
    fun result()=JSONArray(issued.values.toList())
    fun gap()=tracks.clear()

    fun observe(ms:Int,frame:Detection,keys:List<Int>) {
        if (frame.pockets.size!=6 || keys.size!=frame.balls.size) return gap()
        val height=frame.table.h
        val margin=maxOf(.008,3.0/height)
        val seen=mutableSetOf<Int>()
        for ((index,b) in frame.balls.withIndex()) {
            val id=b.number ?: continue
            if (b.confidence<.74 || b.radius<.02) continue
            val p=b.center
            fun inside(q:V)=minOf(q.x,2-q.x,q.y,1-q.y)>b.radius+margin
            fun blocked(delta:V):Boolean {
                val axis=delta.unit()
                val length=delta.length()
                return frame.balls.any { other ->
                    if (other===b) false else {
                        val offset=other.center-p
                        val nearest=axis*(offset dot axis).coerceIn(0.0,length)
                        (offset-nearest).length()<b.radius+other.radius+margin
                    }
                }
            }
            if (!inside(p) || blocked(V.ZERO)) continue
            val key=keys[index]
            val old=tracks[id]
            val track=if (old!=null && old.key==key && ms-old.positions.last().ms in 10..180) old
                else Track(key).also { tracks[id]=it }
            seen+=id
            val samples=track.positions
            samples.addLast(PoolPhysics.Position(ms,p))
            while (ms-samples.first().ms>1100) samples.removeFirst()
            val predicted=track.prediction
            if (predicted!=null) {
                val end=track.end ?: continue
                // Several small steps can still cover a substantial distance.
                // Check a time window independently of the predicted endpoint.
                val recent=samples.takeLastWhile { ms-it.ms<=450 }
                if (recent.size>=4 && ms-recent.first().ms>=300 &&
                    recent.all { (it.p-p).length()<=maxOf(.004,2.1/height) }) {
                    predicted.put("stop_ms",ms).put("actual",p.xy()).put("error",(end-p).length().rounded())
                    track.end=null
                }
                continue
            }
            if (id in issued) continue
            val roll=PoolPhysics.freeRoll(samples,b.radius,height) ?: continue
            val end=p+roll.displacement
            if (!inside(end) || blocked(roll.displacement)) continue
            val row=JSONObject().put("ball",id).put("ms",ms).put("from",p.xy()).put("end",end.xy())
                .put("samples",samples.size).put("span_ms",ms-samples.first().ms)
                .put("speed",roll.speed.rounded()).put("drag",PoolPhysics.ROLL_DRAG)
                .put("distance",roll.distance.rounded())
            issued[id]=row
            track.prediction=row
            track.end=end
        }
        tracks.keys.retainAll(seen)
    }
}
