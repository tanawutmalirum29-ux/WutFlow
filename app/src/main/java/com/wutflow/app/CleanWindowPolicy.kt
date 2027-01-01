package com.wutflow.app

/** Native window screenshots are deliberately opt-in and restricted to observation.
 * Existing fast capture and all touch-control workflows keep their original source. */
internal object CleanWindowPolicy {
    const val PREFERENCE = "clean_window_vision"
    const val MIN_API = 34
    const val INTERVAL_MS = 400L
    const val MAX_AGE_MS = 500L

    fun eligible(api: Int, enabled: Boolean, mode: CaptureMode, readOnly: Boolean): Boolean =
        api >= MIN_API && enabled && readOnly &&
            mode in setOf(CaptureMode.HARVEST,CaptureMode.POOL,CaptureMode.GARDENS,CaptureMode.BLOCK)

    data class Geometry(val left: Int,val top: Int,val right: Int,val bottom: Int,
                        val screenW: Int,val screenH: Int) {
        val width get() = right-left
        val height get() = bottom-top
        val valid get() = screenW in 1..8192 && screenH in 1..8192 &&
            left>=0 && top>=0 && right<=screenW && bottom<=screenH &&
            width>=screenW*.88 && height>=screenH*.82
        fun accepts(w:Int,h:Int) = valid && w==width && h==height
    }

    fun fresh(requested:Long,captured:Long,now:Long):Boolean =
        requested>=0 && captured>=requested && now>=captured &&
            now-requested<=MAX_AGE_MS && now-captured<=MAX_AGE_MS
}
