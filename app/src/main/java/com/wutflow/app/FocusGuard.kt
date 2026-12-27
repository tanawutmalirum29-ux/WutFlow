package com.wutflow.app

import kotlin.math.roundToInt

/** No cycle can consume a transient frame during the camera's focus animation. */
internal class FocusGuard {
    private var analyzed: FarmPose? = null
    private var gesture: FarmPose? = null
    private var tapped = false
    private var polls = 0
    private var fresh = 0
    var lastShift: FarmPose? = null
        private set
    var movement: FarmPose? = null
        private set

    enum class Result { WAIT, READY, LOST, ZOOM, CLIPPED }

    fun afterGesture(tap: Boolean = true) {
        tapped = tap
        gesture = analyzed
        fresh = 0
    }

    fun check(reading: FarmReading, area: HarvestArea?): Result {
        val pose = reading.pose
        movement = null
        if (!reading.stable || !reading.calibrated || reading.frozen || pose == null || (gesture != null && ++fresh < 2)) {
            if (!reading.stable || reading.frozen || !reading.calibrated) fresh = 0
            return if (++polls < 14) Result.WAIT else Result.LOST
        }
        polls = 0
        if (tapped) gesture?.let { lastShift = it.inverse().then(pose) }
        gesture = null
        if (!reading.scaleSafe) return Result.ZOOM
        if (area == null) return Result.CLIPPED
        val old = analyzed
        if (old != null && old != pose) movement = old.inverse().then(pose)
        analyzed = pose
        return Result.READY
    }
}

internal fun FarmPose.report(width: Int, height: Int, thai: Boolean, tap: Boolean = true): String {
    val dx = ((x + (scale-1)/2)*width).roundToInt()
    val dy = ((y + (scale-1)/2)*height).roundToInt()
    val label = if (tap) (if (thai) "หลังแตะ" else "After tap") else (if (thai) "เลื่อนล่าสุด" else "Last move")
    return label +
        " Δx $dx  Δy $dy px · ${(scale*100).roundToInt()}%"
}
