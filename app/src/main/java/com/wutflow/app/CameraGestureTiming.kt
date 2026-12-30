package com.wutflow.app

import kotlin.math.hypot
import kotlin.math.roundToLong

/** Camera-only strokes. They begin moving at t=0, with no dwell, and
 * use verified grass to keep the initial contact away from objects.
 * Crop drags and native tool taps retain their separate timings. */
internal object CameraGestureTiming {
    data class PinchTiming(val durationMs:Long,val sdk:Int,val sampleMs:Int?,val refreshHz:Float?)
    // AOSP before Android R sends gesture samples every 100 ms. Keep the
    // legacy stroke long enough for a movement sample; changing startTime
    // to zero again cannot remove that platform delay. On R+ the platform
    // samples by display refresh, so both fingers can travel much faster.
    fun pinchTiming(sdk:Int, refreshHz:Float?):PinchTiming {
        val hz=refreshHz?.takeIf{it.isFinite() && it>0f}
        val sample=if(sdk<30)100 else hz?.let{(1000f/it).toInt().coerceAtLeast(1)}
        val duration=if(sdk<30)120L else maxOf(72L,(sample?.times(2)?.plus(8)?.toLong()?:72L)).coerceAtMost(120L)
        return PinchTiming(duration,sdk,sample,hz)
    }
    fun panMs(path:List<OverlayPoint>,displayHeight:Int):Long {
        require(path.size==2 && path[0]!=path[1] && displayHeight>0)
        val (a,b)=path
        val fraction=hypot((b.x-a.x).toDouble(),(b.y-a.y).toDouble())/displayHeight
        // A fast release triggered a second, inertial movement much longer
        // than the finger stroke. Keep camera velocity below one height/s.
        return (fraction*1100).roundToLong().coerceIn(105L,200L)
    }
}
