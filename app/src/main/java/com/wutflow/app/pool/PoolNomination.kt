package com.wutflow.app.pool

/** Live nominated shot checks. Every ID
 * is scoped to this table. A positive answer requires the selected first
 * contact, the ordered route, the requested pocket, no scratch and rest. */
internal object PoolNomination {
    fun rejects(route:LabRoute,index:Int,e:Event):Boolean {
        val first=if (route.kick==null) 0 else 1
        if (index<first) return e.kind!=Impact.CUSHION || e.id!=0 || e.other!=route.kick
        if (index==first) return e.kind!=Impact.BALL ||
            !(e.id==0 && e.other==route.ball || e.id==route.ball && e.other==0)
        if (e.kind==Impact.POCKET) return e.id==0 || e.id==route.finisher && e.other!=route.pocket
        if (route.second!=null && e.kind==Impact.BALL &&
            (e.id==route.ball && e.other==route.second || e.id==route.second && e.other==route.ball)) return false
        return !route.bank && (e.id==route.finisher || e.kind==Impact.BALL && e.other==route.finisher)
    }

    fun made(trace:Trace,route:LabRoute,checkedEvents:Boolean=false):Boolean {
        if (!trace.stopped || 0 in trace.potted || !PoolUncertainty.pot(trace,route)) return false
        if (!checkedEvents) trace.events.forEachIndexed { i,e->if (rejects(route,i,e)) return false }
        // A declared combination must reach its own receiver. It cannot
        // pocket a different ball on the way or detour via another object.
        val second=route.second ?: return true
        if (trace.potted.size!=1) return false
        val transfer=trace.events.drop(1+if (route.kick==null) 0 else 1)
            .firstOrNull { e -> e.kind==Impact.BALL && (e.id==route.ball || e.other==route.ball) }
        return transfer!=null && (transfer.id==second || transfer.other==second)
    }

    /** The same centre-to-centre geometry as the Grid Lab, in table heights. */
    fun ratio(mouths:PoolMouths,model:Model)=if (mouths.recessed)
        PoolPhysics.RAIL_TANGENT/PoolPhysics.RAIL_NORMAL else 1.0/model.k.cushion
}

internal object PoolGrid {
    const val COLUMNS=8
    const val ROWS=4
}
