package com.wutflow.app.pool

import kotlin.math.sqrt

/** The rack has observable outlines but no reliable ball numbers. Aim at
 * the apex by frame index. Do not predict the spread or train from it. */
internal data class PoolOpening(val target:Int,val angle:Double,val ghost:V) {
    companion object {
        fun read(d:Detection,practice:Boolean=false):PoolOpening? {
            if (!d.packed) return null
            val cue=d.balls.singleOrNull { it.number==0 && it.confidence>=.74 } ?: return null
            // The editor may leave the white at centre after a re-rack.
            val maxX=if (practice) 1.05 else .95
            if (cue.center.x !in .1..maxX || cue.center.y !in .1.. .9) return null
            // Check every slot against this frame's detected centres. A
            // cluster of fifteen balls near the foot spot isn't enough.
            var target=-1
            for (column in 0..4) for (row in 0..column) {
                val slot=V(1.5+column*.0604*sqrt(.75),.5+(row-.5*column)*.0604)
                val index=d.balls.indices.singleOrNull {
                    val ball=d.balls[it]
                    ball.radius in .024.. .035 && (ball.center-slot).length()<.012
                } ?: return null
                if (column==0) target=index
            }
            val apex=d.balls[target]
            if (practice && apex.blackCandidate) return null
            val direction=(apex.center-cue.center).unit()
            val ghost=apex.center-direction*(cue.radius+apex.radius)
            if (!PoolAutoAim.resolved((ghost-cue.center).length(),d.table.h)) return null
            return PoolOpening(target,(direction.degrees()+360)%360,ghost)
        }
    }

    fun reaches(d:Detection,percent:Int,model:Model,history:PullHistory):Boolean {
        val cue=d.known.single { it.id==0 }
        val apex=d.balls[target]
        // The second body is a temporary collision partner, not a label.
        val trace=PoolPhysics.play(listOf(cue,Ball(1,apex.center,apex.radius)),
            Shot(angle,percent*.01,requireNotNull(d.ui.spin)),model.k,holes=d.pockets,
            previewSpeed=if (model.practice==null) history.previewSpeed(percent,model.k.speed) else null,
            firstContactOnly=true,practice=model.practice)
        return trace.events.firstOrNull()?.kind==Impact.BALL
    }
}
