package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** A fast swipe can keep scrolling after Android reports completion. The
 * normal tracker needs most of the original viewport. When that fails, look
 * for a unique shift of the remaining textured strip in BOTH directions.
 * This result is for navigation only. It must never move a tool/bed lock. */
internal object CameraGlide {
    const val MAX_GAIN = 3.6

    /**
     * The independent strip tracker may abstain on the next settled frame
     * because of moving decorations or compression. A fresh strong normal
     * measurement may corroborate an already independently measured glide,
     * but only if the displacement agrees AND the two post-pan views are
     * independently stationary. No gesture is authorized by this alone.
     */
    fun confirmSettled(prior: ScreenPan?, priorView: HarvestFrame?, current: ScreenPan?,
                       view: HarvestFrame, mask: ScanBox?): ScreenPan? {
        if (prior == null || priorView == null || priorView === view || current == null ||
            prior.score < .55 || current.score < .55 ||
            abs(prior.dx-current.dx)+abs(prior.dy-current.dy) > maxOf(4,view.h/80) ||
            !ScreenCameraMotion.stationary(priorView,view,mask)) return null
        return ScreenPan(current.dx,current.dy,minOf(prior.score,current.score))
    }

    fun measure(old: HarvestFrame, now: HarvestFrame, mask: ScanBox?, drag: OverlayPoint): ScreenPan? {
        val w = old.w
        val h = old.h
        val length = maxOf(abs(drag.x), abs(drag.y))
        if (now.w != w || now.h != h || w < 240 || h < 135 || length !in 24..maxOf(w,h)) return null
        fun difference(a: Int, b: Int) = abs((a shr 16 and 255)-(b shr 16 and 255)) +
            abs((a shr 8 and 255)-(b shr 8 and 255)) + abs((a and 255)-(b and 255))
        fun excluded(x: Int, y: Int) =
            (mask != null && x in mask.x until mask.right && y in mask.y until mask.bottom) ||
                (x >= w/2 && (y >= h*5/6 || x >= w*3/4 && y < h/6))

        val total = IntArray(8)
        val good = IntArray(8)
        val offset = maxOf(1, h/180)
        fun score(dx: Int, dy: Int, verify: Boolean): Double {
            val l = w/9 + maxOf(0,-dx)
            val t = h/48 + maxOf(0,-dy)
            val width = w - 2*(w/9) - abs(dx)
            val height = h - 2*(h/48) - abs(dy)
            if (width < w/6 || height < h/12) return 0.0
            var sum = 0.0
            var n = 0
            total.fill(0)
            good.fill(0)
            // A second, denser lattice verifies the winner. Its samples
            // lie between the search samples, independent of the finger.
            val cols = if (verify) 48 else 24
            val rows = if (verify) 24 else 12
            for (j in 0 until rows) {
                val y = t + (2*j+1)*height/(2*rows)
                for (i in 0 until cols) {
                    val x = l + (2*i+1)*width/(2*cols)
                    if (excluded(x,y) || excluded(x+dx,y+dy)) continue
                    val a = y*w+x
                    val b = (y+dy)*w+x+dx
                    val c = old.rgb[a]
                    if (difference(c,old.rgb[a+offset])+difference(c,old.rgb[a+offset*w]) < 50) continue
                    val diff = difference(c,now.rgb[b])
                    val region = (j*2/rows)*4+i*4/cols
                    total[region]++
                    if (diff <= 65) good[region]++
                    sum += (1.0-diff/150.0).coerceAtLeast(0.0)
                    n++
                }
            }
            if (n < (if (verify) 120 else 32)) return 0.0
            if (verify) {
                var columns = 0
                var regions = 0
                for (i in total.indices) if (total[i] >= 12 && good[i] >= total[i]*.65) {
                    columns = columns or (1 shl (i%4))
                    regions++
                }
                if (regions < 4 || columns.countOneBits() < 3) return 0.0
            }
            return sum/n
        }

        val limit = (length*MAX_GAIN).roundToInt()
        val scores = DoubleArray(2*limit+1)
        var best = 0.0
        var peak = 0
        var bx = 0
        var by = 0
        val vertical = abs(drag.y) > abs(drag.x)
        for (i in -limit..limit) {
            if (abs(i) < length*1.35) continue
            val dx = (drag.x.toDouble()*i/length).roundToInt()
            val dy = (drag.y.toDouble()*i/length).roundToInt()
            for (j in -2..2) {
                val x = if (vertical) dx+j else dx
                val y = if (vertical) dy else dy+j
                val s = score(x,y,false)
                scores[i+limit] = maxOf(scores[i+limit],s)
                if (s > best) { best = s; peak = i; bx = x; by = y }
            }
        }
        if (best < .55 || scores.indices.any { abs(it-limit-peak) > 8 && scores[it] >= best-.08 }) return null
        val evidence = score(bx,by,true)
        if (evidence < .55 || evidence < score(0,0,false)+.15) return null
        return ScreenPan(bx,by,evidence)
    }
}
