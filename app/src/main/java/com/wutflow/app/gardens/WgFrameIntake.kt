package com.wutflow.app.gardens

/** Counts consecutive unusable frames; an expired sample is never authorized for dispatch. */
internal class WgFrameIntake(private val limit:Int=8) {
    var consecutive=0
        private set
    fun reject():Boolean { consecutive=(consecutive+1).coerceAtMost(limit);return consecutive>=limit }
    fun accepted(){consecutive=0}
    companion object {
        const val MAX_AGE_MS=1000L
        fun issue(ageMs:Long,stamp:Long,lastStamp:Long,sameDimensions:Boolean,sameWindow:Boolean):String?=when {
            stamp<=0L || ageMs>MAX_AGE_MS -> "stale"
            stamp<=lastStamp -> "duplicate"
            !sameDimensions -> "dimensions_changed"
            !sameWindow -> "window_changed"
            else -> null
        }
    }
}
