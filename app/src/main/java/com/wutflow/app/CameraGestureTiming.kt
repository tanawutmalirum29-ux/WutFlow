package com.wutflow.app

import kotlin.math.hypot
import kotlin.math.roundToLong

/** Camera-only strokes. They begin moving at t=0, with no dwell, and
 * finish before a farm item can enter its long-press interaction.
 * Crop drags and native tool taps retain their separate timings. */
internal object CameraGestureTiming {
    const val PINCH_MS = 120L
    fun panMs(path:List<OverlayPoint>,displayHeight:Int):Long {
        require(path.size==2 && path[0]!=path[1] && displayHeight>0)
        val (a,b)=path
        val fraction=hypot((b.x-a.x).toDouble(),(b.y-a.y).toDouble())/displayHeight
        return (fraction*450).roundToLong().coerceIn(90L,180L)
    }
}
