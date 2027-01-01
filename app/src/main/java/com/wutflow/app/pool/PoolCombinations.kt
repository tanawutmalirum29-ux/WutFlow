package com.wutflow.app.pool

import kotlin.math.*

/** Work backwards from the nominated pocket. Each leg can go straight or
 * touch one cushion. Geometry seeds the search only. A candidate still has
 * to reproduce the collision sequence with the actual speed and spin. */
internal class PoolCombinations(private val balls:List<Ball>,private val holes:List<V>,
    private val ratio:Double) {
    private val cue=balls.single { it.id==0 }
    private val ratios=if (ratio==1.0) doubleArrayOf(1.0) else doubleArrayOf(ratio,1.0)
    private data class Leg(val start:V,val end:V,val length:Double,val rail:Int?)

    private fun inside(p:V,r:Double)=minOf(p.x,2-p.x,p.y,1-p.y)>=r

    private fun paths(b:Ball,to:V,target:Int?):List<Leg> {
        val out=mutableListOf<Leg>()
        val p=b.p
        val r=b.radius
        fun clear(a:V,z:V,ignore:Int?)=PoolShotPlanner.clear(balls,a,z,r,b.id,b===cue && a==p,ignore)
        if (clear(p,to,target)) out+=Leg(to,p,(to-p).length(),null)
        for (edge in 0..3) {
            val axis=if (edge<2) V(1.0,0.0) else V(0.0,1.0)
            val limit=if (edge%2==0) r else (if (edge<2) 2.0 else 1.0)-r
            val a=limit-(p dot axis)
            val z=limit-(to dot axis)
            if (a*z<=0) continue
            val along=(to-p) dot axis.normal()
            for (k in ratios) {
                val bounce=p+axis*a+axis.normal()*(along*a/(a+k*z))
                if (holes.any { (bounce-it).length()<.12 } ||
                    !clear(p,bounce,null) || !clear(bounce,to,target)) continue
                out+=Leg(bounce,bounce,(bounce-p).length()+(to-bounce).length(),edge)
            }
        }
        return out
    }

    fun routes(targets:List<Ball>,canStart:(Int)->Boolean):List<LabRoute> =
        routes(targets,null,canStart)

    // For a nominated bank, a ball a fraction of a radius from a cushion
    // can rebound almost immediately. Use the actual length of both clear
    // legs in paths(), without the general planner's 8% shortlist cutoff.
    fun indirect(target:Ball,pocket:Int)=routes(listOf(target),pocket) { it==target.id }

    /** Keep a manual nomination on the same ball through a carom.
     * A transfer finishing on a different ball is a lab-only exercise. */
    fun caroms(target:Ball,pocket:Int)=routes(balls.filter { it.id!=0 },pocket) { it==target.id }
        .filter { it.glance && it.finisher==target.id }

    private fun routes(targets:List<Ball>,nominated:Int?,canStart:(Int)->Boolean):List<LabRoute> {
        if (PoolMouths.read(holes)==null) return emptyList()
        val starters=targets.filter { canStart(it.id) }
        if (starters.isEmpty()) return emptyList()
        val routes=mutableListOf<LabRoute>()
        // Cache by the requested outgoing direction. Many finishes share
        // the same first leg, especially on a crowded table.
        val approaches=mutableMapOf<Pair<Int,V>,List<Leg>>()
        fun aim(first:Ball,at:V,pocket:Int,remaining:Double,bank:Int?,second:Int?=null,
                transfer:Int?=null,secondCut:Double=0.0,glance:Boolean=false) {
            val normal=(at-first.p).unit()
            if (normal==V.ZERO) return
            val ghost=first.p-normal*(cue.radius+first.radius)
            if (!inside(ghost,cue.radius)) return
            val legs=approaches.getOrPut(first.id to ghost) { paths(cue,ghost,first.id) }
            for (leg in legs) {
                val objectBank=leg.rail==null && second==null && nominated!=null && bank!=null
                if (leg.rail==null && second==null && !objectBank) continue
                val contact=(ghost-leg.end).unit() dot normal
                if (contact<if (objectBank) .30 else .35) continue
                val ray=leg.start-cue.p
                routes+=LabRoute(first.id,pocket,(ray.degrees()+360)%360,
                    acos(contact.coerceAtMost(1.0))+secondCut,leg.length+remaining,ray.length(),
                    bank!=null,leg.rail,second,transfer,bank,glance)
            }
        }
        for (last in targets) for ((i,hole) in holes.withIndex()) {
            if (nominated!=null && i!=nominated) continue
            for (finish in paths(last,hole,null)) {
                if (canStart(last.id)) aim(last,finish.start,i,finish.length,finish.rail)
                for (first in starters) {
                    if (first===last) continue
                    val n=(finish.start-last.p).unit()
                    val ghost=last.p-n*(first.radius+last.radius)
                    if (!inside(ghost,first.radius)) continue
                    for (leg in paths(first,ghost,last.id)) {
                        val cos=(ghost-leg.end).unit() dot n
                        if (cos<.45) continue
                        aim(first,leg.start,i,leg.length+finish.length,finish.rail,last.id,
                            leg.rail,acos(cos.coerceAtMost(1.0)))
                    }
                }
            }
            // Carom: the moving object keeps the tangential component of
            // its velocity. Construct the two tangents from the opening
            // to the circle of contact around the second stationary ball.
            for (first in starters) {
                if (first===last) continue
                val delta=hole-last.p
                val r=first.radius+last.radius
                if (delta.length()<=r) continue
                val fraction=r/delta.length()
                val axis=delta.unit()
                for (sign in -1..1 step 2) {
                    val n=axis*fraction+axis.normal()*(sign*sqrt(1-fraction*fraction))
                    val touch=last.p+n*r
                    if (!inside(touch,first.radius) ||
                        !PoolShotPlanner.clear(balls,touch,hole,first.radius,first.id,destination=last.id)) continue
                    for (leg in paths(first,touch,last.id)) {
                        val incoming=(touch-leg.end).unit()
                        val forward=incoming dot (hole-touch).unit()
                        if ((incoming dot n)>-.15 || forward<.45) continue
                        aim(first,leg.start,i,leg.length+(hole-touch).length(),null,last.id,
                            leg.rail,acos(forward.coerceAtMost(1.0)),true)
                    }
                }
            }
        }
        return routes.sortedBy { it.difficulty }
    }
}
