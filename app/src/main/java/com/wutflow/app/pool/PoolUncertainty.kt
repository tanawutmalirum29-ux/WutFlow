package com.wutflow.app.pool

/** Perturbation counts describe stability in simulation. They are not
 * calibrated probabilities of winning or pocketing a ball. */
internal object PoolUncertainty {
    fun safe(trace:Trace,route:LabRoute,group:LabGroup,obstacles:Set<Int>?=null):Boolean {
        if (!trace.stopped || 0 in trace.potted) return false
        if (trace.potted.any { it!=route.ball && (obstacles?.contains(it) ?: !group.accepts(it)) }) return false
        val hit=trace.events.indexOfFirst { it.kind==Impact.BALL && (it.id==0 || it.other==0) }
        if (hit<0 || route.pocket==null && hit!=0 || obstacles?.contains(route.ball)==true) return false
        val first=trace.events[hit]
        if ((if (first.id==0) first.other else first.id)!=route.ball) return false
        return trace.potted.isNotEmpty() || (hit+1 until trace.events.size).any { trace.events[it].kind==Impact.CUSHION }
    }
    fun pot(trace:Trace,route:LabRoute)=trace.events.any {
        it.kind==Impact.POCKET && it.id==route.ball && it.other==route.pocket
    }

    // A nominated bank must actually be a first hit, a single
    // object-ball rebound and a pot at that opening. A cue kick, a
    // carom or a lucky pot in a different well cannot substitute.
    fun bankPot(trace:Trace,route:LabRoute):Boolean {
        val first=trace.events.firstOrNull() ?: return false
        if (first.kind!=Impact.BALL || !(first.id==0 && first.other==route.ball ||
                first.id==route.ball && first.other==0)) return false
        var rails=0
        for (i in 1 until trace.events.size) {
            val e=trace.events[i]
            when (e.kind) {
                Impact.BALL -> if (e.id==route.ball || e.other==route.ball) return false
                Impact.CUSHION -> if (e.id==route.ball) rails++
                Impact.POCKET -> if (e.id==route.ball) return rails==1 && e.other==route.pocket
            }
        }
        return false
    }

    fun next(trace:Trace,holes:List<V>,group:LabGroup,obstacles:Set<Int>?=null):Double {
        val end=trace.end.filterNot { it.id in trace.potted }
        val cue=end.single { it.id==0 }
        val danger=holes.minOf { (it-cue.p).length() }
        val best=PoolShotPlanner.routes(end,holes,group,obstacles,includeBanks=false).firstOrNull()
        val ease=if (best==null) 0.0 else 1.0/(1+best.difficulty)
        return ease*20-12*(1-danger/.18).coerceIn(0.0,1.0)
    }
}
