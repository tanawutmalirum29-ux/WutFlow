package com.wutflow.app.pool

import org.json.JSONObject

/** One lesson per position, including both halves of a live comparison.
 * The live heading is read from the game before every release. */
internal object SoloPractice {
    const val MIN_POWER=10
    private const val STEP=5

    // Release on the recessed editor cloth. The first visible interval
    // may already be rolling at 5/7 of this speed. Interpolate *release*
    // anchors only. Do not submit a synthetic interval to the meter.
    fun nominal(power:Double):Double {
        require(power in .1..1.0)
        return when {
            power<=.25 -> power*(2.70+.56*power)
            power<=.30 -> .71+(.849-.71)*(power-.25)/.05
            power<=.50 -> .849+(1.498-.849)*(power-.30)/.20
            power<=.75 -> 1.498+(2.70-1.498)*(power-.50)/.25
            else -> 2.70+(5.26-2.70)*(power-.75)/.25
        }
    }

    fun release(power:Double,model:Model,reference:Double):Double {
        require(reference in 1.0..3.0)
        val nominal=nominal(power)
        val learned=model.practice?.launch(power,model.k.speed) ?: (power*model.k.speed)
        return nominal*(learned/(reference*power)).coerceIn(.75,1.25)
    }

    fun predict(cue:Ball,holes:List<V>,shot:Shot,model:Model,reference:Double,expert:PoolExpertModel):Trace {
        require(cue.id==0 && shot.spin==V.ZERO)
        val speed=if (PoolMouths.read(holes)?.recessed==true) release(shot.power,model,reference) else null
        return PoolPhysics.play(listOf(cue),shot,model.k,holes=holes,expert=expert,
            practice=model.practice,releaseSpeed=speed)
    }

    // Per-level evidence avoids repeatedly scheduling the first power
    // in a broad 20-point band. Only TRAIN/FIT results update this cache.
    class Reviews {
        private class Entry(var count:Int=0,var error:Double=.0)
        private val levels=mutableMapOf<Int,Entry>()
        fun record(pct:Int,error:Double?) {
            val row=levels.getOrPut(pct) { Entry() }
            if (error!=null && error in .0..3.0) {
                row.error=if (row.count==0) error else row.error*.75+error*.25
                row.count++
            }
        }
        fun score(pct:Int):Double?=levels[pct]?.let {
            if (it.count==0) 1.1 else it.error.coerceAtMost(.5)+.08/(1+it.count)
        }
    }

    fun choose(cap:Int,first:Boolean,lesson:Int,skip:Int,plan:JSONObject?,reviews:Reviews?=null):StudyLayout {
        require(cap in 20..100 && lesson>=0 && skip>=0)
        val levels=(MIN_POWER..cap step STEP).toList().let { if (it.last()==cap) it else it+cap }
        // Every fifth lesson revisits an underserved or high-error FIT band.
        // Rotate the review slot across FIT and SHADOW, which alternate.
        val review=lesson%5==4 && plan!=null
        val index=if (plan==null) lesson else lesson-lesson/5
        val spacing=minOf(3,(levels.size-1)/2)
        val pct=when {
            first -> MIN_POWER
            review -> levels.indices.map { (it+lesson/5)%levels.size }.filter { i ->
                // Leave both the preceding and upcoming sweep levels alone.
                (i-index%levels.size+levels.size)%levels.size in spacing until levels.size-spacing
            }.map { levels[it] }.maxBy { power ->
                val row=plan.optJSONObject(StudyPlan.key("ชิ่ง",power))
                reviews?.score(power) ?: if (row==null) 1.0 else row.optDouble("error",.0).coerceAtMost(.5)+
                    .04/(1+row.optInt("groups"))+.002*row.optInt("since").coerceAtMost(60)
            }
            else -> levels[index%levels.size]
        }
        // Reserve a perpendicular lane away from all six mouths on the
        // last re-plan. Never silently increase the requested power.
        val offset=if (skip>=2) .0 else listOf(.0,.19,-.14,.28,-.24,.09,-.30)[(lesson+skip)%7]
        val x=if (lesson%2==0) .54 else 1.46
        val y=.64+.04*(lesson%4)
        return StudyLayout(StudyDrill.SOLO,V(x,y),V(x+offset,.03),null,V.ZERO,level=pct)
    }
}
