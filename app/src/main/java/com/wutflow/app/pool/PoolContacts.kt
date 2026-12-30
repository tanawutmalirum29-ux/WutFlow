package com.wutflow.app.pool

import org.json.JSONArray
import kotlin.math.abs

/** Evidence at the middle of three measured frames. Sparse sampling cannot
 * identify every impact. Do not interpolate contacts, or infer one from a
 * missing disk, a forecast, or the end position. */
internal class PoolContacts {
    private data class Frame(val time:Int,val balls:Map<Int,Ball>)
    private var older:Frame?=null
    private var prior:Frame?=null
    private val events=JSONArray()

    fun gap() { older=null; prior=null }
    fun observe(ms:Int,balls:Map<Int,Ball>,holes:List<V>,height:Int) {
        val a=older
        val b=prior
        older=b
        prior=Frame(ms,balls)
        if (a==null || b==null || b.time-a.time !in 1..200 || ms-b.time !in 1..200) return
        val noise=maxOf(3.0/height,.012)
        fun record(kind:Impact,id:Int,other:Int) {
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
                    transfer<=.01*(ms-b.time)) record(Impact.BALL,id,target.id)
            }
        }
    }

    fun result()=events
}
