package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.sqrt

/** A route starts at the OBJECT ball. A ray ends at the next possible
 * obstruction, never at an invented stopping distance. Only a measured
 * launch can supply a timed path, bounces or a pocket prediction. */
internal data class PoolRoute(val points:List<V>,val end:String,val calibrated:Boolean=false) {
    companion object {
        fun ray(d:Detection,index:Int,ghost:V,axis:V?=null):PoolRoute? {
            val target=d.balls[index]
            val p=target.center
            val r=target.radius
            val v=axis ?: (p-ghost).unit()
            if (v==V.ZERO) return null
            val margin=maxOf(.004,2.0/d.table.h)
            // The measured ghost ring may mark an outline we failed to
            // segment. Never project a different ball through that outline.
            if (d.ui.contact?.let { (it-ghost).length()>r*.8 }==true) return null
            fun edge(x:Double,dx:Double,limit:Double)=when {
                dx>1e-8 -> (limit-r-x)/dx
                dx< -1e-8 -> (r-x)/dx
                else -> Double.POSITIVE_INFINITY
            }
            var travel=minOf(edge(p.x,v.x,2.0),edge(p.y,v.y,1.0))
            var end="LIMIT"
            for ((i,b) in d.balls.withIndex()) {
                if (i==index || b.number==0) continue
                val delta=b.center-p
                val along=delta dot v
                val side=abs(delta dot v.normal())
                val radius=r+b.radius
                if (along<=0 || side>radius+margin) continue
                val dist=along-sqrt(maxOf(0.0,radius*radius-side*side))
                if (dist<travel) {
                    travel=dist
                    end=if (side>=radius-margin) "UNCERTAIN" else "BALL"
                }
            }
            if (!travel.isFinite() || travel<=margin) return null
            return PoolRoute(listOf(p,p+v*travel),end)
        }

        fun plan(ball:Ball,trace:Trace,at:Int):PoolRoute? {
            val points=mutableListOf(ball.p)
            // Object balls have zero spin in this solver, so line segments
            // between exact events preserve the path, including short banks.
            val events=trace.events.filter { e -> e.ms>=at &&
                (e.id==ball.id || e.kind==Impact.BALL && e.other==ball.id) }
            val stamps=events.mapTo(mutableSetOf()) { it.ms }
            for (s in trace.path) if (s.id==ball.id && s.ms>=at && (s.ms in stamps || s.v==V.ZERO)) {
                if ((s.p-points.last()).length()>.001) points+=s.p
                if (points.size==16) return PoolRoute(points,"LIMIT",true)
            }
            val stop=trace.end.single { it.id==ball.id }.p
            if ((stop-points.last()).length()>.001) points+=stop
            if (points.size<2 || (points.last()-ball.p).length()<.002 && points.size==2) return null
            return PoolRoute(points,if (ball.id in trace.potted) "POCKET" else "STOP",true)
        }
    }
}

internal data class RouteDrawing(val table:Bounds,val width:Int,val height:Int,
    val route:PoolRoute,val measured:List<V> = emptyList())

/** Freeze the last pre-release prediction. The measured line follows
 * mutually matched outlines only and never bridges a missing observation. */
internal class RouteHistory {
    private var pending:RouteDrawing?=null
    private var last=0L
    private var key:Int?=null
    private var number:Int?=null
    private var running=false
    private val actual=mutableListOf<V>()
    fun reset() { pending=null; actual.clear(); key=null; number=null; running=false }
    fun update(d:Detection?,w:Int,h:Int,ms:Long,focus:PoolFocus?,keys:List<Int>,moving:Boolean):RouteDrawing? {
        val prior=pending
        if (d==null || d.balls.isEmpty() || keys.size!=d.balls.size) { reset(); return null }
        if (prior!=null && (ms-last !in 1..350 || w!=prior.width || h!=prior.height ||
            !sameTable(prior.table,d.table))) reset()
        if (!moving) {
            if (running) reset()
            val i=focus?.target
            val route=focus?.route
            if (i==null || route==null) {
                // The guide often vanishes a frame before the cue moves.
                if (focus!=null || d.ui.aimAngle!=null || d.ui.cueAngle!=null) reset()
                return null
            }
            key=keys[i]
            number=d.balls[i].number
            last=ms
            pending=RouteDrawing(d.table,w,h,route)
            actual.clear()
            actual+=d.balls[i].center
            return pending
        }
        val plan=pending ?: return null
        running=true
        last=ms
        val match=d.balls.getOrNull(keys.indexOfFirst { it==key })
        // The aiming guide can cover the white rim before release. A
        // stationary, mutually matched disk changing from solid to its
        // stripe partner is an uncertain identity, not a new trajectory.
        val id=match?.number
        if (match!=null && actual.size==1 && (match.center-actual.first()).length()<match.radius*.4 &&
            id!=null && number?.let { abs(it-id)==8 }==true) number=null
        if (match==null || id==0 || number!=null && id!=null && id!=number) {
            reset()
            return null
        }
        if (actual.size<160 && (match.center-actual.last()).length()>maxOf(.005,2.0/d.table.h))
            actual+=match.center
        return plan.copy(measured=actual.toList())
    }

    private fun sameTable(a:Bounds,b:Bounds):Boolean {
        val drift=maxOf(3,a.h/120)
        return abs(a.l-b.l)<=drift && abs(a.t-b.t)<=drift &&
            abs(a.r-b.r)<=drift && abs(a.b-b.b)<=drift
    }
}
