package com.wutflow.app

import kotlin.math.abs

/** Worker-only. During placement the whole selected object pulses while the
 * rest of the farm stays still. A rejected placement is tinted deep red.
 * These signals can only veto input, never authorize a gesture. */
internal class FarmMoveGuard {
    private var last: HarvestFrame? = null
    private var watch = 0

    fun afterZoom() {
        watch = 6
        last = null
    }

    enum class Stop { RED_PLACEMENT, PULSING_OBJECT }

    fun observe(f: HarvestFrame, mask: ScanBox?): Stop? {
        val prior = last?.takeIf { it.w == f.w && it.h == f.h }
        last = if (watch > 1) f else null
        if (watch > 0) watch--
        val step = maxOf(2, f.h/96)
        // 14 x 14 samples, half-overlapping windows. Four counter increments
        // per matching sample and no connected-component pass over the image.
        val cols = f.w/(7*step)+2
        val n = cols*(f.h/(7*step)+2)
        val red = IntArray(n)
        val pulse = if (prior != null) IntArray(n) else null
        var unchanged = 0
        var total = 0
        for (y in f.h/8 until f.h*5/6 step step) for (x in f.w/9 until f.w*8/9 step step) {
            if (mask != null && x in mask.x until mask.right && y in mask.y until mask.bottom) continue
            val i = y*f.w+x
            val c = f.rgb[i]
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            val k = y/(step*7)*cols+x/(step*7)
            if (r >= 100 && g <= 20 && b <= 20) {
                red[k]++
                red[k+1]++
                red[k+cols]++
                red[k+cols+1]++
            }
            if (prior == null || pulse == null) continue
            val a = prior.rgb[i]
            val dr = r-(a shr 16 and 255)
            val dg = g-(a shr 8 and 255)
            val db = b-(a and 255)
            val lo = minOf(dr,dg,db)
            val hi = maxOf(dr,dg,db)
            total++
            if (lo > -14 && hi < 14) unchanged++
            if (hi-lo > 26 || hi >= 90 || lo <= -90) continue
            val sign = if (lo >= 13) 1 else if (hi <= -13) -1 else continue
            pulse[k] += sign
            pulse[k+1] += sign
            pulse[k+cols] += sign
            pulse[k+cols+1] += sign
        }
        if (red.any { it >= 135 }) return Stop.RED_PLACEMENT
        if (pulse != null && unchanged*100 >= total*60 && pulse.any { abs(it) >= 128 })
            return Stop.PULSING_OBJECT
        return null
    }

    /** Repeat only the two corridors on a fresh capture, never the AI pass. */
    fun stillClear(f: HarvestFrame, mask: ScanBox?, pinch: Pinch): Boolean {
        if (PlantingVision.covered(f)) return false
        val lawn = CameraLawn(f, listOfNotNull(mask, SowResultEvidence.growthPanel(f)))
        return lawn.clear(pinch) && !SeedMenuPager.panelVisible(f) && CameraPanSafety.picker(f,mask) == null
    }
}
