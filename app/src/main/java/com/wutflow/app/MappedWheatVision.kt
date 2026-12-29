package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Local recovery when wheat touches a road or is split across patches.
 * The map only limits where to look. Measure both soil/grass edges and their
 * endpoints on this frame, independently of the canopy and the expected pose.
 * A recovered outline still needs a separate reading of all real tiles. */
internal object MappedWheatVision {
    fun projection(target: LayoutPoint, fit: LayoutFit, f: HarvestFrame): ScanBox? {
        if (!target.field || !fit.stable || fit.anchors < 2 || fit.residual > .20) return null
        val w = (target.w * fit.scale).roundToInt()
        val h = (target.h * fit.scale).roundToInt()
        return ScanBox((fit.x(target) - w / 2.0).roundToInt(), (fit.y(target) - h / 2.0).roundToInt(),
            w, h, ScanHint.LAYOUT).takeIf { it.fits(f.w, f.h) }
    }

    private fun ground(c: Int) = VisibleWheatVision.earth(c) || HarvestVision.wheat(c)

    private fun grass(c: Int): Boolean {
        val r = c shr 16 and 255
        val g = c shr 8 and 255
        val b = c and 255
        return g >= 80 && g > r + 12 && g > b + 22
    }

    fun locate(f: HarvestFrame, mask: ScanBox?, region: ScanBox,
               shape:WheatFieldShape=WheatFieldShape.RECTANGLE, reference:VisibleWheatField?=null): VisibleWheatField? {
        if(shape==WheatFieldShape.L4)return IrregularWheatVision.locate(f,mask,region,reference)
        if (!region.fits(f.w, f.h) || region.w.toDouble()/region.h !in 1.75..2.20) return null
        val unit = region.w / 3.5
        if (unit < 22 || unit > f.h * .40) return null
        val cx = region.x + region.w / 2.0
        val cy = region.y + region.h / 2.0
        val pad = maxOf(2, (unit * .07).roundToInt())
        val left = maxOf(1, (cx - unit * 2.65).roundToInt())
        val right = minOf(f.w - 2, (cx + unit * 2.65).roundToInt())
        val top = maxOf(pad, (cy - unit * .50).roundToInt())
        val bottom = minOf(f.h - pad - 1, (cy + unit * 1.50).roundToInt())
        val edges = mutableListOf<OverlayPoint>()
        // An isometric boundary votes along 2y - x = constant or 2y + x = constant.
        val rising = IntArray(2 * f.h + f.w)
        val falling = IntArray(rising.size)
        for (x in left..right) for (y in top..bottom) {
            val i = y * f.w + x
            if (!ground(f.rgb[i]) || ground(f.rgb[i + f.w]) ||
                !ground(f.rgb[i - pad * f.w]) || !grass(f.rgb[i + pad * f.w])) continue
            // An adjacent road runs parallel to the far rim. Only the
            // near pair of sides intercept the vertical axis below center.
            val dy = 2 * (y - cy)
            val dx = x - cx
            val onLeft = dx <= .75 * unit && dy - dx in .40 * unit..3.24 * unit
            val onRight = dx >= -.75 * unit && dy + dx in .40 * unit..3.24 * unit
            if (onLeft) rising[2 * y - x + f.w]++
            if (onRight) falling[2 * y + x]++
            if (onLeft || onRight) edges += OverlayPoint(x,y)
        }
        if (edges.size < unit * 1.8) return null
        val tolerance = maxOf(2, (unit * .055).roundToInt())
        fun peak(hist: IntArray): Double? {
            var count = 0
            var sum = 0
            var best = 0
            var mean = 0.0
            for (i in hist.indices) {
                count += hist[i]
                sum += i * hist[i]
                val prev = i - 2 * tolerance - 1
                if (prev >= 0) {
                    count -= hist[prev]
                    sum -= prev * hist[prev]
                }
                if (count > best) {
                    best = count
                    mean = sum.toDouble()/best
                }
            }
            return mean.takeIf { best >= unit * .80 }
        }
        val a = (peak(rising) ?: return null) - f.w
        val b = peak(falling) ?: return null
        val bx = (b - a) / 2
        val by = (a + b) / 4 + .5
        if (abs(bx - cx) > .97 * unit || by - cy !in .28 * unit..1.50 * unit) return null

        // Walk away from the measured lower vertex. Ignore short missing
        // sections (snow or glare), but never bridge a gap to another plot.
        fun arm(sign: Int): Double? {
            val support = BooleanArray((unit * 2.65).roundToInt())
            for (p in edges) {
                val d = (p.x - bx) * sign
                if (d >= 0 && d.roundToInt() in support.indices &&
                    abs(2 * p.y + d - 2 * (by - .5)) <= tolerance + 1) support[d.roundToInt()] = true
            }
            var last = 0
            var count = 0
            var end = 0
            val window = maxOf(5, (unit * .18).roundToInt())
            var recent = 0
            for (d in support.indices) {
                if (d - last > unit * .23) break
                if (d >= window && support[d-window]) recent--
                if (!support[d]) continue
                last = d
                count++
                recent++
                if (recent >= window * .70) end = d
            }
            // The interior probe at y - pad falls outside the diamond at
            // each side tip. Restore that distance after trimming stray hits.
            return (end + pad.toDouble()).takeIf { end >= unit && count >= end * .62 }
        }
        val l = arm(-1) ?: return null
        val r = arm(1) ?: return null
        if (maxOf(l,r) / minOf(l,r) !in 1.16..1.56) return null
        val cols = if (l > r) 4 else 3
        val rows = 12 / cols
        val tw = (l + r) / 3.5
        if (tw / unit !in .80..1.22 || tw > f.h * .34 || tw < 23) return null
        val x = bx - (cols - rows) * tw / 4
        val y = by - 7 * tw / 8
        if (hypot(cx - x, cy - y) > region.w * .20) return null
        val points = List(12) { i ->
            val u = cols - .5 - i % cols
            val v = rows - .5 - i / cols
            OverlayPoint((bx - (u - v) * tw / 2).roundToInt(), (by - (u + v) * tw / 4).roundToInt())
        }
        val field = VisibleWheatField(points, cols, rows, tw.roundToInt(), (tw / 2).roundToInt())
        val box = field.bounds()
        if (box.x < f.w * .08 || box.right > f.w * .92 || box.y < f.h * .09 || box.bottom > f.h * .90 ||
            mask?.overlaps(box) == true) return null
        return field
    }
}
