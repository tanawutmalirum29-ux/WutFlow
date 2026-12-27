package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot

/** Diagnostic only. A ratio between hand-drawn boxes is never a camera correction. */
internal data class ZoomComparison(val ratio: Double?, val reason: Reason, val votes: Int = 0) {
    enum class Reason { SMALL, ASPECT, RANGE, INCONSISTENT, MANUAL, MATCH }

    companion object {
        fun compare(first: CropRegion, second: CropRegion, w: Int, h: Int, motion: Motion?): ZoomComparison {
            if (minOf(first.width,first.height,second.width,second.height) < 24)
                return ZoomComparison(null,Reason.SMALL)
            val x = second.width.toDouble()/first.width
            val y = second.height.toDouble()/first.height
            if (abs(x/y-1) > .075) return ZoomComparison(null,Reason.ASPECT)
            val ratio = (x+y)/2
            if (ratio !in .35..3.0) return ZoomComparison(null,Reason.RANGE)
            if (motion == null) return ZoomComparison(ratio,Reason.MANUAL)
            val p = motion.pose
            val dx = (first.x+first.width/2.0)*p.scale+p.x*w - (second.x+second.width/2.0)
            val dy = (first.y+first.height/2.0)*p.scale+p.y*h - (second.y+second.height/2.0)
            if (abs(ratio/p.scale-1) > .06 || hypot(dx,dy) > maxOf(8.0,minOf(second.width,second.height)*.12))
                return ZoomComparison(null,Reason.INCONSISTENT,motion.votes)
            return ZoomComparison(ratio,Reason.MATCH,motion.votes)
        }
    }
}
