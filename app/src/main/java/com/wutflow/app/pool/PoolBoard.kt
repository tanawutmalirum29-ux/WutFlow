package com.wutflow.app.pool

/** Display coordinates are attached to this frame's list indices, never
 * painted numbers. No calculated endpoint enters an observation or a label. */
internal data class BoardLine(val index:Int,val cue:Boolean,val radius:Double,
    val points:List<V>,val potted:Boolean)
internal data class BoardContact(val ms:Int,val surface:V)
internal data class BoardPlan(val lines:List<BoardLine>,val target:Int?,val calibrated:Boolean,
    val contacts:List<BoardContact>) {
    companion object {
        fun fromTrace(balls:List<Ball>,trace:Trace,calibrated:Boolean):BoardPlan {
            val hit=trace.events.firstOrNull { it.kind==Impact.BALL && (it.id==0 || it.other==0) }
            val target=hit?.let { e ->
                balls.indexOfFirst { it.id==if (e.id==0) e.other else e.id }.takeIf { it>=0 }
            }
            val paths=balls.mapIndexedNotNull { index,b ->
                val events=trace.events.filter { it.id==b.id || it.kind==Impact.BALL && it.other==b.id }
                val stamps=events.mapTo(mutableSetOf()) { it.ms }
                val points=mutableListOf(b.p)
                var last=0
                for (s in trace.path) {
                    if (s.id!=b.id) continue
                    // Retain exact collisions, rail changes, spin curvature
                    // and the true solver endpoint, without retaining a Trace.
                    if (s.ms !in stamps && !(b.id==0 && s.ms-last>=100)) continue
                    if ((s.p-points.last()).length()>.002) {
                        points+=s.p
                        last=s.ms
                    }
                }
                val end=trace.end.single { it.id==b.id }.p
                // A disk already on the lip can drop on the next tick.
                // Keep the pocket marker even with no visible travel.
                if ((end-points.last()).length()>.002 || points.size==1 && b.id in trace.potted)
                    points+=end
                else if (points.size>1) points[points.lastIndex]=end
                if (points.size<2) null else BoardLine(index,b.id==0,b.radius,points,b.id in trace.potted)
            }
            // Surface points differ from both ball centres. Preserve every
            // secondary contact, even if one ball barely moves afterwards.
            val contacts=trace.events.filter { it.kind==Impact.BALL }.map { BoardContact(it.ms,it.contact) }
            return BoardPlan(paths,target,calibrated,contacts)
        }

        /** A pulled but not yet locally calibrated cue can still be previewed
         * using the installed model. This never creates a calibrated forecast. */
        fun estimate(d:Detection,model:Model,previousPocket:V?=null):BoardPlan? {
            val pull=d.ui.pull?.takeIf { it in .035..1.0 } ?: return null
            val angle=d.ui.aimAngle ?: d.ui.cueAngle ?: return null
            val holes=d.pockets+listOfNotNull(previousPocket)
            if (d.packed || d.missingBlockers || PoolMouths.read(holes)==null || d.balls.size !in 1..16) return null
            val cue=d.balls.indexOfFirst { it.number==0 && it.confidence>=.74 }
            if (cue<0) return null
            var next=1
            val balls=d.balls.mapIndexed { index,b ->
                Ball(if (index==cue) 0 else next++,b.center,b.radius)
            }
            val white=d.ui.guide?.let { g->balls.getOrNull(g.target)?.let { FirstWhiteContact(it.id,g.centre,g.cueExit,g.objectExit) } }
            // Only simultaneous optical tip + colour evidence can override
            // raw shaft travel. A button request or pointer is never force.
            val force=d.ui.verifiedPower ?: pull
            val trace=PoolPhysics.play(balls,Shot(angle,force,d.ui.spin ?: V.ZERO),model.k,holes=holes,white=white)
            return if (trace.stopped) fromTrace(balls,trace,false) else null
        }
    }
}
