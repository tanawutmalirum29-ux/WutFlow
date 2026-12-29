package com.wutflow.app

import android.content.Context

/** Tiny durable aggregates; no raw screen images, coordinates or unverified
 * recognition labels are retained as learning samples. */
internal object ActiveVisionStore {
    fun history(context:Context):ActiveVision.History {
        val prefs=context.applicationContext.getSharedPreferences("active-vision-v1",Context.MODE_PRIVATE)
        val initial=prefs.all.filterKeys{!it.startsWith("metrics/")}.mapNotNull{(key,value)->
            val parts=(value as? String)?.split(":") ?: return@mapNotNull null
            val n=parts.getOrNull(0)?.toIntOrNull()?:return@mapNotNull null
            val w=parts.getOrNull(1)?.toIntOrNull()?:return@mapNotNull null
            if(n<0 || w !in 0..n)null else key to (n to w)
        }.toMap()
        return ActiveVision.History(initial){ totals,outcome->
            val edit=prefs.edit()
            totals.forEach{(key,value)->edit.putString(key,"${value.first}:${value.second}")}
            val key="metrics/${outcome.problem.name}/${outcome.method.name}"
            val prior=prefs.getString(key,null)?.split(":")?.mapNotNull{it.toDoubleOrNull()}
            val n=(prior?.getOrNull(0)?:0.0)+1
            val sums=listOf(outcome.dx.toDouble(),outcome.dy.toDouble(),outcome.zoom.toDouble(),
                outcome.zoomRatio,outcome.before,outcome.after,outcome.elapsedMs.toDouble()).mapIndexed{i,v->
                (prior?.getOrNull(i+1)?:0.0)+v
            }
            edit.putString(key,(listOf(n)+sums).joinToString(":"))
            edit.apply()
        }
    }
}
