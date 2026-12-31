package com.wutflow.app.pool

import org.json.JSONObject

/** One lesson per position, including both halves of a live comparison.
 * Aim at a resolved rail even when the ball will stop short of it. */
internal object SoloPractice {
    const val MIN_POWER=10
    private const val STEP=5

    fun choose(cap:Int,first:Boolean,lesson:Int,skip:Int,plan:JSONObject?):StudyLayout {
        require(cap in 20..100 && lesson>=0 && skip>=0)
        val levels=(MIN_POWER..cap step STEP).toList().let { if (it.last()==cap) it else it+cap }
        // Every fifth lesson revisits an underserved or high-error FIT band.
        // Rotate the review slot across FIT and SHADOW, which alternate.
        val review=lesson%5==4 && plan!=null
        val index=lesson-lesson/5
        val pct=when {
            first -> MIN_POWER
            review -> levels.indices.map { levels[(it+lesson/5)%levels.size] }.maxBy { power ->
                val row=plan?.optJSONObject(StudyPlan.key("ชิ่ง",power))
                if (row==null) 1.0 else row.optDouble("error",.0).coerceAtMost(.5)+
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
