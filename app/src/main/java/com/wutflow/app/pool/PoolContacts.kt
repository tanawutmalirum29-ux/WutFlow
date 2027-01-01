package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Evidence at the middle of three measured frames. Sparse sampling cannot
 * identify every impact. Do not interpolate contacts, or infer one from a
 * missing disk, a forecast, or the end position. */
internal class PoolContacts {
    private data class Frame(val time:Int,val balls:Map<Int,Ball>)
    private var older:Frame?=null
    private var prior:Frame?=null
    private val events=JSONArray()
    var firstImpact:JSONObject?=null
        private set
    private var post:Pair<Int,Int>?=null

    private val recent=ArrayDeque<Frame>()
    fun gap() { older=null; prior=null; post=null; recent.clear() }

    /** Three adjacent images at high FPS can have less than one pixel of
     * displacement. Keep the actual extremum until both legs clear the
     * detector noise. Never bridge a lost identity, second ball or mouth. */
    private fun banks(frame:Frame,holes:List<V>,height:Int) {
        val time=frame.time
        if(recent.lastOrNull()?.let { time-it.time !in 1..200 }==true)recent.clear()
        recent.addLast(frame)
        while(time-recent.first().time>360 || recent.size>36)recent.removeFirst()
        if(recent.size<4 || events.length()>=64)return
        val noise=maxOf(3.0/height,.012)
        for((id,ball) in frame.balls) {
            val p=ball.p
            if(minOf(p.x,2-p.x,p.y,1-p.y)>ball.radius+.22)continue
            for(rail in 0..3) {
                fun depth(q:V)=when(rail) { 0->q.x;1->2-q.x;2->q.y;else->1-q.y }
                if(depth(p)>ball.radius+.22)continue
                var low=depth(p)
                var peak=frame
                for(i in recent.lastIndex-1 downTo 0) {
                    val item=recent[i]
                    val b=item.balls[id] ?: break
                    if(item.balls.any{(k,other)-> k!=id && (b.p-other.p).length()<=b.radius+other.radius+noise*2})break
                    val d=depth(b.p)
                    if(d<low) { peak=item;low=d;continue }
                    if(low>ball.radius+noise || depth(p)-low<=noise || d-low<=noise ||
                        maxOf(d,depth(p))-low<.016)continue
                    val mid=peak.balls.getValue(id).p
                    if(peak.time-item.time !in 1..200 || time-peak.time !in 1..200 ||
                        holes.any{(it-mid).length()<3*ball.radius} ||
                        (mid-b.p).length()>.01*(peak.time-item.time) ||
                        (p-mid).length()>.01*(time-peak.time))break
                    if(!seen(peak.time,id,rail))events.put(JSONArray(listOf(peak.time,Impact.CUSHION.ordinal,id,rail)))
                    if(events.length()>=64)return
                    break
                }
            }
        }
    }

    private fun seen(time:Int,id:Int,rail:Int)=(0 until events.length()).any { i->
        val e=events.getJSONArray(i)
        e.getInt(1)==Impact.CUSHION.ordinal && e.getInt(2)==id && e.getInt(3)==rail && abs(e.getInt(0)-time)<220
    }
    fun observe(ms:Int,balls:Map<Int,Ball>,holes:List<V>,height:Int) {
        val a=older
        val b=prior
        older=b
        prior=Frame(ms,balls)
        banks(requireNotNull(prior),holes,height)
        if (a==null || b==null || b.time-a.time !in 1..200 || ms-b.time !in 1..200) return
        // Only the two frames strictly after contact supply this speed.
        // Another immediate hit, a lost identity or a long interval abstains.
        val pending=post
        post=null
        val noise=maxOf(3.0/height,.012)
        fun record(kind:Impact,id:Int,other:Int) {
            if(kind==Impact.CUSHION && seen(b.time,id,other))return
            if (events.length()<64) events.put(JSONArray(listOf(b.time,kind.ordinal,id,other)))
        }
        for ((id,mid) in b.balls) {
            val start=a.balls[id] ?: continue
            val end=balls[id] ?: continue
            val p=mid.p
            val incoming=p-start.p
            val outgoing=end.p-p
            if (incoming.length()> .01*(b.time-a.time) || outgoing.length()> .01*(ms-b.time)) continue
            if (holes.any { (it-p).length()<3*mid.radius }) continue
            val near=b.balls.values.filter { it.id!=id && (it.p-p).length()<=mid.radius+it.radius+noise*2 }
            if (near.isEmpty()) {
                // A blinking selection rim can displace a stationary disk
                // for one frame. Require at least one substantial leg.
                if (maxOf(incoming.length(),outgoing.length())<mid.radius) continue
                val edge=mid.radius+noise
                val rail=when {
                    p.x<=edge && incoming.x < -noise && outgoing.x>noise -> 0
                    p.x>=2-edge && incoming.x>noise && outgoing.x < -noise -> 1
                    p.y<=edge && incoming.y < -noise && outgoing.y>noise -> 2
                    p.y>=1-edge && incoming.y>noise && outgoing.y < -noise -> 3
                    else -> continue
                }
                if (if (rail<2) abs(incoming.y)>noise && incoming.y*outgoing.y< -noise*noise
                    else abs(incoming.x)>noise && incoming.x*outgoing.x< -noise*noise) continue
                record(Impact.CUSHION,id,rail)
            } else {
                val target=near.singleOrNull() ?: continue
                val from=a.balls[target.id] ?: continue
                val to=balls[target.id] ?: continue
                val normal=(target.p-p).unit()
                val transfer=(to.p-target.p) dot normal
                // A resolved hand-off to a previously stationary neighbour.
                if ((target.p-from.p).length()<=noise && (incoming dot normal)>noise &&
                    transfer>noise && transfer-(outgoing dot normal)>noise &&
                    transfer<=.01*(ms-b.time)) {
                    if (events.length()>=64) continue
                    record(Impact.BALL,id,target.id)
                    if (id==0 && firstImpact==null) {
                        val point=mid.p+normal*mid.radius
                        firstImpact=JSONObject().put("ms",b.time).put("ball",target.id).put("point",point.xy())
                        post=ms to target.id
                    }
                }
            }
        }
        if (pending!=null && pending.first==b.time) {
            val id=pending.second
            val p=b.balls[id] ?: return
            val q=balls[id] ?: return
            val v=(q.p-p.p)*(1000.0/(ms-b.time))
            fun clear(pos:Ball,all:Map<Int,Ball>)=all.values.none {
                it.id!=id && (it.p-pos.p).length()<it.radius+pos.radius+noise
            } && minOf(pos.p.x,2-pos.p.x,pos.p.y,1-pos.p.y)>pos.radius+noise
            if (v.length()<=10 && (q.p-p.p).length()>noise && clear(p,b.balls) && clear(q,balls)) {
                firstImpact?.put("post_speed",v.length().rounded())?.put("post_ms",JSONArray(listOf(b.time,ms)))
            }
        }
    }

    fun result()=JSONArray((0 until events.length()).map{events.getJSONArray(it)}.sortedBy{it.getInt(0)})
}
