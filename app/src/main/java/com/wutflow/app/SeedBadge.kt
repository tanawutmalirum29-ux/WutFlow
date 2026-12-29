package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Pale quantity badge with separate dark numeral strokes. All bounding boxes are
 * relative to observed controls. A badge alone does not identify a seed. */
internal data class SeedBadge(val cx: Int, val cy: Int, val stock: Int?) {
    fun icons(unit: Int) = listOf(1.0, .83, 1.18).map {
        val radius = (unit * it).roundToInt()
        ScanBox(cx - radius, cy - radius, radius * 2, radius * 2, ScanHint.PRODUCT)
    }

    companion object {
        // Coarse 3x5 occupancy templates. Treat ties/low contrast as unreadable,
        // never interpreting the icon, a timer or an inventory label as a count.
        private val digits = listOf(
            "111101101101111", "010110010010111", "111001111100111", "111001111001111",
            "101101111001001", "111100111001111", "111100111101111", "111001010010010",
            "111101111101111", "111101111001111"
        )

        private fun digit(box: ScanBox, dark: (Int, Int) -> Boolean): Int? {
            if (box.w * 2 < box.h) return 1
            val bits = CharArray(15) { i ->
                var count = 0
                var ink = 0
                for (y in box.y + i / 3 * box.h / 5 until box.y + (i / 3 + 1) * box.h / 5)
                    for (x in box.x + i % 3 * box.w / 3 until box.x + (i % 3 + 1) * box.w / 3) {
                        count++
                        if (dark(x, y)) ink++
                    }
                if (ink * 100 >= count * 45) '1' else '0'
            }
            val scores = digits.map { pattern -> bits.indices.count { bits[it] != pattern[it] } }
            val best = scores.min()
            return scores.indices.singleOrNull { scores[it] == best && best <= 3 }
        }

        fun find(f: HarvestFrame, selected: OverlayPoint, unit: Int, mask: ScanBox?, readStock:Boolean=true, verifiedMenu:Boolean=false): List<SeedBadge> {
            val l = maxOf(1, selected.x - 13 * unit)
            val t = maxOf(1, selected.y - 10 * unit)
            val w = minOf(f.w - 1, selected.x + 6 * unit) - l
            val h = minOf(f.h - 1, selected.y + 3 * unit) - t
            if (unit < 6 || w <= 0 || h <= 0) return emptyList()
            val pale = BooleanArray(w * h) { i ->
                val c = f.rgb[(t + i / w) * f.w + l + i % w]
                (c shr 16 and 255) > 211 && (c shr 8 and 255) > 198 && (c and 255) > 146
            }
            fun dark(x: Int, y: Int): Boolean {
                val c = f.rgb[y * f.w + x]
                return (c shr 16 and 255) < 100 && (c shr 8 and 255) < 100 && (c and 255) < 100
            }
            val queue = IntArray(pale.size)
            val result = mutableListOf<SeedBadge>()
            for (i in pale.indices) {
                if (!pale[i]) continue
                var head = 0
                var tail = 0
                fun push(j: Int) {
                    if (pale[j]) { pale[j] = false; queue[tail++] = j }
                }
                push(i)
                var x0 = w
                var x1 = 0
                var y0 = h
                var y1 = 0
                while (head < tail) {
                    val j = queue[head++]
                    val x = j % w
                    val y = j / w
                    x0 = minOf(x0, x)
                    x1 = maxOf(x1, x)
                    y0 = minOf(y0, y)
                    y1 = maxOf(y1, y)
                    if (x > 0) push(j - 1)
                    if (x < w - 1) push(j + 1)
                    if (y > 0) push(j - w)
                    if (y < h - 1) push(j + w)
                }
                val bw = x1 + 1 - x0
                val bh = y1 + 1 - y0
                if (bw !in unit..unit * 3 || bh !in unit / 2..unit * 2 ||
                    bw.toDouble() / bh !in 1.05..3.7 || tail < bw * bh * .34) continue
                val badge = ScanBox(l + x0, t + y0, bw, bh)
                if (mask?.overlaps(badge) == true) continue
                if(!readStock) {
                    // Use the pill-shaped badge solely to localize its adjacent
                    // icon. Never OCR or interpret the number for planting.
                    // On a positively identified native page the badge can be
                    // pale/blurred: the signed icon still must match uniquely.
                    var ink=0
                    for(y in badge.y+1 until badge.bottom-1)for(x in badge.x+1 until badge.right-1)
                        if(dark(x,y))ink++
                    if(verifiedMenu || ink>=maxOf(5,bw*bh/90))
                        result+=SeedBadge(badge.right+unit*4/5,badge.y+bh,null)
                    continue
                }
                val glyphs = mutableListOf<ScanBox>()
                var start = -1
                var top = badge.bottom
                var bottom = 0
                for (x in badge.x + 1 until badge.right) {
                    var hit = false
                    if (x < badge.right - 1) for (y in badge.y + 1 until badge.bottom - 1) {
                        if (!dark(x, y)) continue
                        hit = true
                        top = minOf(y, top)
                        bottom = maxOf(y, bottom)
                    }
                    if (hit && start < 0) start = x
                    if (!hit && start >= 0) {
                        if (bottom - top >= bh * .32 && x - start >= 2)
                            glyphs += ScanBox(start, top, x - start, bottom - top + 1)
                        start = -1
                        top = badge.bottom
                        bottom = 0
                    }
                }
                if (glyphs.size !in 1..4 || glyphs.any { abs(it.y + it.h / 2 - badge.y - bh / 2) > bh / 4 }) continue
                val numbers = glyphs.map { digit(it, ::dark) }
                val count = when {
                    numbers.all { it != null } -> numbers.fold(0) { a, b -> a * 10 + requireNotNull(b) }
                    // Three separate full-size digits imply at least 100 units.
                    // Use the lower bound only, never display it as an exact count.
                    numbers.size >= 3 && numbers.first() != 0 && glyphs.all { it.h >= bh * .5 } -> 100
                    else -> null
                }
                result += SeedBadge(badge.right + unit * 4 / 5, badge.y + bh, count)
            }
            return result
        }
    }
}
