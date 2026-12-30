package com.wutflow.app.pool

import kotlin.math.*

internal data class LabChoice(val route:LabRoute,val percent:Int,val spin:V,val score:Double,
    val key:String,val exploring:Boolean,val stablePots:Int=0,val depth:Int=1) {
    fun shot(angle:Double=route.angle,offset:Int=0)=Shot(angle,(percent+offset)*.01,spin)
}

/** One bounded search per stationary table. Expand in small batches so
 * fresh frames can veto the entire search before any device action. */
internal class PoolShotOptimizer(private val d:Detection,private val settings:LabSettings,
    val model:Model,private val history:PullHistory,private val expert:PoolExpertModel,
    private val memory:PoolExperiment) {
    private val exploring=memory.explore(settings)
    private val candidates=ArrayDeque<LabChoice>()
    private val ranked=mutableListOf<LabChoice>()
    private val finalists=ArrayDeque<LabChoice>()
    private var refining=false
    var winner:LabChoice?=null
        private set
    var done=false
        private set

    fun speed(pct:Int)=memory.curve.at(pct.toDouble())?.speed ?: history.previewSpeed(pct,model.k.speed)

    init {
        require(d.ready && !d.packed)
        val routes=PoolShotPlanner.routes(d.known,d.pockets,settings.group)
            .filter { PoolAutoAim.resolved(it.approach,d.table.h) }
        // Cover distinct targets before taking alternate routes.
        val shortlist=(routes.distinctBy { it.ball }+routes.take(4)+routes.filter { it.bank }.take(2)).distinct()
        val spin=requireNotNull(d.ui.spin)
        val spins=if (settings.spin && d.ui.spinButton!=null)
            listOf(spin,V.ZERO,V(.25,0.0),V(0.0,-.25),V(0.0,.25)).distinct() else listOf(spin)
        for (r in shortlist) {
            // Fixed power restricts the actual candidates. Perturbations in
            // refine() are simulations only and can never replace a candidate.
            val levels=if (settings.fixed) listOf(settings.cap) else {
                val desired=(.55+.42*r.distance+.2*r.cut).coerceAtMost(2.5)
                val mid=(memory.curve.at(desired,true)?.percent?.roundToInt()
                    ?: (100*desired/model.k.speed).roundToInt()).coerceAtLeast(15).coerceAtMost(settings.cap)
                listOf((mid*.7).roundToInt(),mid,settings.cap).distinct()
            }
            for (power in levels) for (s in spins) {
                val key=memory.key(r,power,s)
                candidates+=LabChoice(r,power,s,0.0,key,exploring)
            }
        }
    }

    private fun simulate(c:LabChoice,offset:Int=0,delta:Double=0.0):Trace {
        val pct=(c.percent+offset).coerceIn(1,settings.cap)
        return PoolForecast.lab(d,model,c.shot(c.route.angle+delta,pct-c.percent),speed(pct),expert,false)
    }

    private fun assess(c:LabChoice) {
        val trace=simulate(c)
        if (!PoolUncertainty.safe(trace,c.route,settings.group)) return
        val made=PoolUncertainty.pot(trace,c.route)
        val novelty=memory.uncertainty(c.key)
        val score=(if (made) (if (exploring) 18.0 else 70.0) else 0.0)+
            PoolUncertainty.next(trace,d.pockets,settings.group)-c.route.difficulty-c.percent*.035+
            if (exploring) 45*novelty+min(6,trace.events.size) else -3*novelty
        ranked+=c.copy(score=score)
    }

    // Greedy continuations are planning estimates only. Every actual next
    // stroke starts a new search using the observed positions.
    private fun refine(c:LabChoice) {
        var trace=simulate(c)
        var pots=if (PoolUncertainty.pot(trace,c.route)) 1 else 0
        for (sign in listOf(-1,1)) {
            val test=simulate(c,sign*2,sign*.2)
            if (!PoolUncertainty.safe(test,c.route,settings.group)) return
            if (PoolUncertainty.pot(test,c.route)) pots++
        }
        var depth=1
        while (depth<settings.depth && trace.potted.isNotEmpty()) {
            val balls=trace.end.filterNot { it.id in trace.potted }
            val r=PoolShotPlanner.routes(balls,d.pockets,settings.group).firstOrNull() ?: break
            val shot=Shot(r.angle,c.percent*.01)
            val next=PoolPhysics.play(balls,shot,model.k,holes=d.pockets,previewSpeed=speed(c.percent),expert=expert)
            if (!PoolUncertainty.safe(next,r,settings.group) || !PoolUncertainty.pot(next,r)) break
            depth++
            trace=next
        }
        val result=c.copy(score=c.score+pots*(if (exploring) 1.0 else 8.0)+3*(depth-1),
            stablePots=pots,depth=depth)
        if (result.score>(winner?.score ?: Double.NEGATIVE_INFINITY)) winner=result
    }
    fun step() {
        if (done) return
        if (candidates.isNotEmpty()) {
            repeat(min(4,candidates.size)) { assess(candidates.removeFirst()) }
            return
        }
        if (!refining) {
            refining=true
            finalists.addAll(ranked.sortedByDescending { it.score }.take(5))
        }
        if (finalists.isNotEmpty()) refine(finalists.removeFirst())
        done=finalists.isEmpty()
    }

    fun freeze(frame:Detection,c:LabChoice):Trace {
        val shot=Shot(requireNotNull(frame.ui.aimAngle),c.percent*.01,requireNotNull(frame.ui.spin))
        return PoolForecast.lab(frame,model,shot,speed(c.percent),expert,true)
    }
}
