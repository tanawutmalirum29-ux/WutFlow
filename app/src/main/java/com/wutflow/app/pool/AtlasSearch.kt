package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.roundToInt

/** A single solver thread owns both the immutable reference set and the
 * bounded, on-device cache. Neither is a source of physics measurements. */
internal class AtlasLibrary(val model:Model,private val reference:ShotAtlas?,private var local:ShotAtlas?=null) {
    init {
        require(reference==null || reference.model==model)
        local?.let { require(it.model==model && it.size<=MAX_LOCAL) }
    }
    val revision get()=reference?.revision ?: 0
    val localSize get()=local?.size ?: 0
    fun nearest(balls:List<Ball>,selected:Ball,slot:Int,spin:V):List<AtlasHint> {
        val cue=balls.singleOrNull { it.id==0 } ?: return emptyList()
        val other=AtlasHint.blocker(balls,cue,selected)
        val count=balls.size-2
        val recent=local?.lookup(cue,selected,other,count,slot,spin,6).orEmpty().filter {
            (cue.p-it.cue).length()<.045 && (selected.p-it.target).length()<.045
        }
        return recent+reference?.lookup(cue,selected,other,count,slot,spin,32).orEmpty()
    }

    /** Learn a search seed only after the motor stopped, a fresh guide
     * passed the fixed-step solver AND the visible preview agreed. */
    fun remember(verified:DirectShot):ByteArray? {
        if (!verified.verify || !verified.autoPower || !verified.confirmedWith(model) ||
            verified.frame.balls.any { it.remembered } || model.practice!=null) return null
        val result=verified.solution ?: return null
        val frame=verified.frame
        val bodies=frame.positionBodies()
        val mouths=PoolMouths.read(frame.pockets)?.takeIf { it.recessed } ?: return null
        val route=result.route
        val kind=when {
            route.glance -> AtlasHint.CAROM
            route.indirect -> AtlasHint.RAIL
            else -> {
                val centre=PoolShotPlanner.direct(bodies,frame.pockets,verified.target,verified.pocket)
                val mouth=PoolShotPlanner.direct(bodies,frame.pockets,verified.target,verified.pocket,mouths)
                fun error(r:LabRoute?)=r?.let { abs(PoolAutoAim.error(route.angle,it.angle)) } ?: Double.MAX_VALUE
                if (error(centre)<=error(mouth)) AtlasHint.DIRECT else AtlasHint.MOUTH
            }
        }
        val shot=Shot(result.angle,result.percent/100.0,frame.ui.spin ?: V.ZERO)
        val hint=AtlasHint.from(bodies,frame.pockets,route,shot,kind,0,verified.verifiedRails,route.distance)
            ?: return null
        val rows=local?.entries()?.toMutableList() ?: mutableListOf()
        rows.removeAll {
            it.pocket==hint.pocket && it.kind==hint.kind && it.bank==hint.bank && it.kick==hint.kick &&
                it.percent==hint.percent && (it.spin-hint.spin).length()<.01 &&
                (it.cue-hint.cue).length()<.003 && (it.target-hint.target).length()<.003 &&
                it.obstacles==hint.obstacles && abs(it.side-hint.side)<.001
        }
        // Evict one from the densest bucket, never the only example of
        // a rare table while another bucket has duplicates.
        if (rows.size>=MAX_LOCAL) {
            fun key(it:AtlasHint)=PoolGrid.index(it.pocket,it.cue,it.target)
            val dense=rows.groupingBy(::key).eachCount().maxBy { it.value }.key
            rows.removeAt(rows.indexOfFirst { key(it)==dense })
        }
        rows+=hint
        val bytes=ShotAtlas.encode(model,1,rows)
        local=ShotAtlas.read(bytes,model)
        return bytes
    }
    companion object { const val MAX_LOCAL=128 }
}

/** Rebuild each line against current centres, mouth positions and all
 * blockers. A hint can propose only a lateral offset and a power. */
internal class AtlasSearch(private val hints:List<AtlasHint>,private val radiusSum:Double,
                           private val cancelled:()->Boolean,
                           private val predict:(LabRoute,Double,Int)->Trace?) {
    private data class Ranked(val choice:DirectShot.Solution,val stability:Int,val rails:Int,val approachRails:Int)
    private data class Candidate(val hint:AtlasHint,val route:LabRoute,val angle:Double)
    private val order=compareByDescending<Ranked> { it.stability }
        .thenBy { it.approachRails }.thenBy { it.choice.route.distance }
        .thenBy { it.rails }.thenBy { it.choice.percent }
    // Re-rank the nearby seeds using CURRENT route geometry. A robust long
    // bank on a training table must not crowd out a shorter available line.
    private fun plannedRails(r:LabRoute)=listOf(r.kick,r.bankRail,r.relayRail).count { it!=null }
    val hasCarom get()=hints.any { it.kind==AtlasHint.CAROM }
    private val tried=mutableSetOf<Triple<LabRoute,Int,Int>>()

    fun direct(centre:LabRoute?,mouth:LabRoute?):DirectShot.Solution? =
        choose(false) { h->when (h.kind) {
            AtlasHint.DIRECT -> centre
            AtlasHint.MOUTH -> mouth
            else -> null
        } }

    fun indirect(routes:List<LabRoute>):DirectShot.Solution? =
        choose(true) { h->routes.asSequence().filter {
            it.kick==h.kick && it.bankRail==h.bank && it.glance==(h.kind==AtlasHint.CAROM)
        }.minByOrNull { abs(PoolAutoAim.error(it.angle,h.heading)) } }

    private fun choose(indirect:Boolean,routeFor:(AtlasHint)->LabRoute?):DirectShot.Solution? {
        var best:Ranked?=null
        var count=0
        var valid=0
        val candidates=hints.mapNotNull { hint ->
            if ((hint.kind>=AtlasHint.RAIL)!=indirect) return@mapNotNull null
            val route=routeFor(hint) ?: return@mapNotNull null
            val angle=hint.project(route,radiusSum) ?: return@mapNotNull null
            Candidate(hint,route,angle)
        }.sortedWith(compareBy<Candidate> { plannedRails(it.route) }
            .thenBy { it.route.distance }.thenByDescending { it.hint.stability/25 }
            .thenBy { it.hint.rails }.thenBy { it.hint.percent })
        for ((hint,route,angle) in candidates) {
            if (cancelled()) return null
            val force=hint.percent
            if (!tried.add(Triple(route,(angle*1000).roundToInt(),force))) continue
            if (++count>if (indirect) 12 else 6) break
            val trace=predict(route,angle,force) ?: continue
            if (trace.potted.size!=1) continue
            val approachRails=trace.events.takeWhile { it.kind!=Impact.POCKET || it.id!=route.finisher }
                .count { it.kind==Impact.CUSHION }
            // A seed that only pots after extra, unplanned rebounds must not
            // short-circuit the normal search for a simpler line.
            if (approachRails>plannedRails(route)) continue
            // Bound the work even on a full table. Check the two sides
            // of the optical tolerance and both sides of the force setting.
            var held=0
            var tests=0
            fun test(a:Double,p:Int) {
                if (p !in PoolNomination.MIN_POWER..100) return
                tests++
                if (predict(route,(a+360)%360,p)?.potted?.size==1) held++
            }
            test(angle-PoolNomination.ANGLE_NOISE,force)
            test(angle+PoolNomination.ANGLE_NOISE,force)
            test(angle,force-PoolNomination.POWER_NOISE)
            test(angle,force+PoolNomination.POWER_NOISE)
            if (cancelled()) return null
            val rank=Ranked(DirectShot.Solution(route,angle,force),100*held/tests,
                trace.events.count { it.kind==Impact.CUSHION },approachRails)
            if (best==null || order.compare(rank,best)<0) best=rank
            // Short paths were tried first. An exact, robust live replay
            // can finish immediately; uncertain ones still get alternatives.
            if (held==tests || ++valid>=3) break
        }
        return best?.choice
    }
}
