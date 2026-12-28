package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Bounding box of the four painted rails, excluding the feet and wooden ledge. */
internal typealias BoardFrame = ObjectBox

/** Normalized to the image or to the first camera view in world space. */
internal data class ObjectBox(val cx: Double, val cy: Double, val width: Double, val height: Double) {
    fun transform(pose: FarmPose) = ObjectBox(cx * pose.scale + pose.x, cy * pose.scale + pose.y,
        width * pose.scale, height * pose.scale)

    fun align(live: BoardFrame): FarmPose? {
        val sx = live.width / width
        val sy = live.height / height
        if (abs(sx / sy - 1) > .075) return null
        val zoom = (sx + sy) / 2
        return FarmPose(live.cx - cx * zoom, live.cy - cy * zoom, zoom)
    }
}

/** Ignore our floating window in both the anchor search and the scene matcher. */
internal data class FrameMask(val left: Int, val top: Int, val right: Int, val bottom: Int,
                              val game: CropRegion? = null) {
    fun contains(x: Int, y: Int) = (x in left..right && y in top..bottom) ||
        (game != null && (x !in game.x+9 until game.x+game.width-9 || y !in game.y+9 until game.y+game.height-9))
}

internal object BoardVision {
    private data class Post(val x: Int, val top: Int, val bottom: Int) {
        val length get() = bottom - top + 1
    }

    // The supplied board has two vertical rails and two parallel rails rising about
    // half a pixel per horizontal pixel. Color alone would also match wheat and UI icons.
    fun near(f: HarvestFrame, mask: FrameMask?, ref: BoardFrame?, prediction: FarmPose?, tick: Int): BoardFrame? {
        if (ref == null || prediction == null || tick % 16 == 0) return find(f,mask)
        val b = ref.transform(prediction)
        val box = FrameMask(((b.cx-b.width*.7)*f.w).roundToInt()-16,((b.cy-b.height*.7)*f.h).roundToInt()-16,
            ((b.cx+b.width*.7)*f.w).roundToInt()+16,((b.cy+b.height*.7)*f.h).roundToInt()+16)
        return find(f,mask,box)
    }

    fun find(f: HarvestFrame, mask: FrameMask? = null, region: FrameMask? = null): BoardFrame? {
        val w = f.w
        val h = f.h
        if (h < 120 || w <= h) return null
        fun gold(x: Int, y: Int): Boolean {
            if (x !in 0 until w || y !in 0 until h || mask?.contains(x,y) == true) return false
            val c = f.rgb[y*w+x]
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            return r >= 160 && g * 10 in r * 5..r * 8 && b <= 90 && g - b > 68
        }
        val posts = ArrayList<Post>()
        val min = maxOf(12, h / 17)
        for (x in maxOf(2,region?.left ?: 2) until minOf(w-2,region?.right ?: w)) {
            var top = -1
            var end = -1
            for (y in maxOf(0,region?.top ?: 0) until minOf(h,region?.bottom ?: h)) {
                if (gold(x,y)) {
                    if (top == -1) top = y
                    end = y
                } else if (top >= 0 && y-end > 2) {
                    if (end-top >= min && top > 1 && end-top < h*.55) posts += Post(x,top,end)
                    top = -1
                }
            }
        }
        if (posts.size > w) return null
        var best: BoardFrame? = null
        var bestScore = 0
        for ((i,a) in posts.withIndex()) for (j in i+1 until posts.size) {
            val b = posts[j]
            val dx = b.x-a.x
            if (dx > h * .57) break
            if (dx < min || a.length.toDouble() !in dx*.79..dx*1.12 || abs(a.length-b.length) > dx*.11 ||
                (a.top-b.top) !in (dx*.38).roundToInt()..(dx*.61).roundToInt() ||
                (a.bottom-b.bottom) !in (dx*.38).roundToInt()..(dx*.61).roundToInt()) continue
            val inset = maxOf(1,(dx*.033).roundToInt())
            var upper = 0
            var lower = 0
            var wood = 0
            var paper = 0
            for (t in 1..19) {
                val x = a.x + (dx*t + 10)/20
                val y0 = a.top + ((b.top-a.top)*t/20.0).roundToInt()
                val y1 = a.bottom + ((b.bottom-a.bottom)*t/20.0).roundToInt()
                if (gold(x,y0+inset) || gold(x,y0+inset+1)) upper++
                if (gold(x,y1-inset) || gold(x,y1-inset-1)) lower++
                for (row in 2..8) {
                    val c = f.rgb[(y0 + (y1-y0)*row/10)*w + x]
                    val r = c shr 16 and 255
                    val g = c shr 8 and 255
                    val blue = c and 255
                    if (r in 100..228 && r-g in 18..89 && g-blue in 8..62 && blue >= 42) wood++
                    if (r > 185 && g > 170 && blue > 144 && abs(g-blue) < 51) paper++
                }
            }
            if (upper < 15 || lower < 15 || wood < 46 || paper < 3) continue
            val candidate = BoardFrame((a.x+b.x)/2.0/w, (a.top+a.bottom+b.top+b.bottom)/4.0/h,
                (dx+1.0)/w, (a.bottom-b.top+1.0)/h)
            val other = best
            if (other != null && (abs(other.cx-candidate.cx) > other.width*.22 ||
                    abs(other.cy-candidate.cy) > other.height*.22)) return null
            // Prefer the outermost valid pair so the measurement includes the painted edge.
            val score = dx*3 + upper + lower - abs(a.length-b.length)
            if (score > bestScore) { best = candidate; bestScore = score }
        }
        return best
    }
}
