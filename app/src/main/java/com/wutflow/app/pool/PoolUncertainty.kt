package com.wutflow.app.pool

/** Perturbation counts describe stability in simulation. They are not
 * calibrated probabilities of winning or pocketing a ball. */
internal object PoolUncertainty {
    fun safe(trace:Trace,route:LabRoute,group:LabGroup,obstacles:Set<Int>?=null,
             black:Set<Int> = if (obstacles==null) setOf(8) else emptySet()):Boolean {
        if (!trace.stopped || 0 in trace.potted) return false
        // Group and red-ring restrictions apply to the FIRST contact.
        // A later opponent pot is legal. Only a scratch or a premature
        // black pot vetoes the stroke, including a dark anonymous disk.
        if (trace.potted.any { it in black && it!=route.ball }) return false
        if (obstacles?.contains(route.ball) ?: (!group.accepts(route.ball) &&
                !(route.ball==8 && trace.end.none { it.id!=0 && it.id!=8 }))) return false
        val hit=trace.events.indexOfFirst { it.kind==Impact.BALL && (it.id==0 || it.other==0) }
        if (hit!=(if (route.kick==null) 0 else 1)) return false
        if (route.kick!=null && !rail(trace.events[0],0,route.kick)) return false
        if (route.second==route.ball || route.second==0) return false
        val first=trace.events[hit]
        if ((if (first.id==0) first.other else first.id)!=route.ball) return false
        return trace.potted.isNotEmpty() || (hit+1 until trace.events.size).any { trace.events[it].kind==Impact.CUSHION }
    }
    private fun rail(e:Event,id:Int,side:Int?)=e.kind==Impact.CUSHION && e.id==id &&
        (side==null || e.other==side)

    /** Verify the ordered milestones without treating an incidental
     * collision, rebound or opponent pot as a foul. Pocket IDs and rail
     * IDs occupy different namespaces from the ball IDs. */
    fun pot(trace:Trace,route:LabRoute):Boolean {
        if (route.pocket==null || route.finisher !in trace.potted) return false
        var i=0
        fun cushion(id:Int,side:Int?):Boolean {
            while (i<trace.events.size) if (rail(trace.events[i++],id,side)) return true
            return false
        }
        fun hits(id:Int,other:Int):Boolean {
            while (i<trace.events.size) {
                val e=trace.events[i++]
                if (e.kind==Impact.BALL && (e.id==id && e.other==other || e.id==other && e.other==id)) return true
            }
            return false
        }
        if (route.kick!=null && !cushion(0,route.kick)) return false
        if (!hits(0,route.ball)) return false
        if (route.second!=null) {
            if (route.relayRail!=null && !cushion(route.ball,route.relayRail)) return false
            if (!hits(route.ball,route.second)) return false
        }
        val last=route.finisher
        if (route.bank && !cushion(last,route.bankRail)) return false
        while (i<trace.events.size) {
            val e=trace.events[i++]
            if (e.kind==Impact.POCKET && e.id==last) return e.other==route.pocket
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
