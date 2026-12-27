package com.wutflow.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class Feature(val x: Int, val y: Int, val samples: IntArray)
private data class Match(val x: Int, val y: Int, val dx: Int, val dy: Int)
internal data class Motion(val pose: FarmPose, val votes: Int, val error: Double)

/** Sparse, distinct corner patches. Exclude the fixed HUD, the W panel and flat/repeated textures.
 * Votes spanning the scene separate camera motion from a moving character or an opening tool menu. */
internal class Scene(val w: Int, val h: Int, val points: List<Feature>) {
    val textured get() = points.size >= MIN_VOTES

    fun match(to: Scene, landmark: Boolean = false, near: FarmPose? = null, distributed: Boolean = false): Motion? {
        if (w != to.w || h != to.h || !textured || !to.textured) return null
        val matches = ArrayList<Match>()
        // Require a mutual nearest match. A menu hiding half a field must not steal
        // the surviving points with many-to-one matches to unrelated new textures.
        val reverse = IntArray(to.points.size) { -1 }
        val reverseCost = IntArray(to.points.size) { Int.MAX_VALUE }
        val forward = IntArray(points.size) { -1 }
        for ((j,p) in points.withIndex()) {
            var best = Int.MAX_VALUE
            var second = Int.MAX_VALUE
            var index = -1
            val expected = near?.project(OverlayPoint(p.x,p.y),w,h)
            for (i in to.points.indices) {
                if (expected != null && (abs(to.points[i].x-expected.x) > 16 ||
                        abs(to.points[i].y-expected.y) > 16)) continue
                val samples = to.points[i].samples
                var cost = 0
                for (k in samples.indices) {
                    cost += abs(p.samples[k] - samples[k])
                    if (cost >= second && cost >= reverseCost[i]) break
                }
                if (cost < reverseCost[i]) {
                    reverse[i] = j
                    reverseCost[i] = cost
                }
                if (cost < best) {
                    second = best
                    best = cost
                    index = i
                } else if (cost < second) second = cost
            }
            if (index >= 0 && best <= 25*22 && best*5L < second*4L) forward[j] = index
        }
        for ((j,index) in forward.withIndex()) {
            if (index < 0 || reverse[index] != j) continue
            val p = points[j]
            val q = to.points[index]
            matches += Match(p.x, p.y, q.x-p.x, q.y-p.y)
        }
        return fit(matches,landmark,distributed)
    }

    /** Sparse block-matching optical flow for short gaps in corner detection. Only an
     * inter-frame prediction. Never use it as a saved landmark or a cold-start fix. */
    fun flowTo(frame: HarvestFrame,mask: FrameMask?): Motion? {
        if (frame.w!=w || frame.h!=h || points.size<18) return null
        val matches = ArrayList<Match>()
        fun luma(i: Int): Int {
            val c = frame.rgb[i]
            return ((c shr 16 and 255)+2*(c shr 8 and 255)+(c and 255))/4
        }
        val n=min(48,points.size)
        for (i in 0 until n) {
            val p=points[i*points.size/n]
            if (p.x<16 || p.x>=w-16 || p.y<16 || p.y>=h-16) continue
            if (mask!=null && p.x+16>=mask.left && p.x-16<=mask.right &&
                p.y+16>=mask.top && p.y-16<=mask.bottom) continue
            var best=Int.MAX_VALUE
            var second=Int.MAX_VALUE
            var bx=0
            var by=0
            for (dy in -6..6) for (dx in -6..6) {
                var cost=0
                for (k in 0..24) {
                    val j=(p.y+dy+(k/5-2)*4)*w+p.x+dx+(k%5-2)*4
                    val value=(2*luma(j)+luma(j+1)+luma(j-1)+luma(j+w)+luma(j-w))/6
                    cost+=abs(value-p.samples[k])
                    if (cost>=second) break
                }
                if (cost<best) {
                    second=best
                    best=cost
                    bx=dx
                    by=dy
                } else if (cost<second) second=cost
            }
            if (best<250 && best*5L<second*4L) matches+=Match(p.x,p.y,bx,by)
        }
        return fit(matches,false,true)?.takeIf { it.votes>=14 && it.error<.9 && abs(it.pose.scale-1)<.02 }
    }

    private fun fit(matches: List<Match>,landmark: Boolean,distributed: Boolean): Motion? {
        if (matches.size < MIN_VOTES) return null

        // Fit translation + uniform zoom. Test a bounded set of distant pairs, not every triplet.
        var votes = 0
        var bx = 0.0
        var by = 0.0
        var bs = 0.0
        fun consider(p: Match, slope: Double) {
            if (slope !in (if (landmark) -.48.. .70 else -.35.. .35)) return
            val tx = p.dx - slope*p.x
            val ty = p.dy - slope*p.y
            var n = 0
            for (m in matches) {
                if (abs(m.dx-slope*m.x-tx) <= 2 && abs(m.dy-slope*m.y-ty) <= 2) n++
            }
            if (n > votes) { votes = n; bx = tx; by = ty; bs = slope }
        }
        for (m in matches) consider(m, 0.0)
        if (votes*10 < matches.size*9) {
            val stride = max(1, matches.size/20)
            for (i in matches.indices step stride) for (j in i+1 until matches.size step stride) {
                val a = matches[i]
                val b = matches[j]
                val x = a.x-b.x
                val y = a.y-b.y
                val span = x*x+y*y
                if (span > (if (landmark) 18*18 else h*h/16)) consider(a, (x*(a.dx-b.dx) + y*(a.dy-b.dy)).toDouble()/span)
            }
        }
        if (votes < MIN_VOTES || votes*2 <= matches.size ||
            (landmark && votes*4 < points.size)) return null
        val good = matches.filter { abs(it.dx-bs*it.x-bx) <= 2 && abs(it.dy-bs*it.y-by) <= 2 }
        val spanX = if (landmark) max(14,(points.maxOf { it.x }-points.minOf { it.x })/3) else w/5
        val spanY = if (landmark) max(9,(points.maxOf { it.y }-points.minOf { it.y })/3) else h/6
        if (good.maxOf { it.x }-good.minOf { it.x } < spanX ||
            good.maxOf { it.y }-good.minOf { it.y } < spanY) return null
        if (distributed) {
            // Repeated corners on one translated barn cannot prove that the whole scene moved.
            if (good.maxOf { it.x }-good.minOf { it.x } < w*.38 ||
                good.maxOf { it.y }-good.minOf { it.y } < h*.34 ||
                good.map { it.x*4/w + 4*(it.y*4/h) }.distinct().size < 6) return null
        }
        val cx = good.sumOf { it.x }.toDouble()/votes
        val cy = good.sumOf { it.y }.toDouble()/votes
        val slope = good.sumOf { (it.x-cx)*it.dx + (it.y-cy)*it.dy } /
            good.sumOf { (it.x-cx)*(it.x-cx) + (it.y-cy)*(it.y-cy) }
        val ds = if (abs(slope) < .004) 0.0 else slope
        val tx = good.map { it.dx - ds*it.x }.sorted()[votes/2]
        val ty = good.map { it.dy - ds*it.y }.sorted()[votes/2]
        val error = good.sumOf { kotlin.math.hypot(it.dx-it.x*ds-tx,it.dy-it.y*ds-ty) } / votes
        return Motion(FarmPose(tx/w, ty/h, 1+ds), votes, error)
    }

    companion object {
        const val MIN_VOTES = 6

        fun from(f: HarvestFrame, mask: FrameMask?, overlay: BooleanArray?,
                 dense: Boolean = false, region: FrameMask? = null): Scene {
            val w = f.w
            val h = f.h
            val light = IntArray(f.rgb.size) { i ->
                val c = f.rgb[i]
                ((c shr 16 and 255) + 2*(c shr 8 and 255) + (c and 255))/4
            }
            val points = ArrayList<Feature>()
            val step = if (dense) max(8,w/56) else max(18,w/23)
            val marginX = if (dense) max(10,w/14) else max(10,w/8)
            val marginY = if (dense) max(10,h/14) else max(10,h/8)
            for (top in marginY until h-marginY step step) for (left in marginX until w-marginX step step) {
                if (region != null && (left > region.right || left+step < region.left ||
                    top > region.bottom || top+step < region.top)) continue
                var best = if (dense) 70 else 38
                var idx = -1
                for (y in top until min(top+step,h-marginY)) for (x in left until min(left+step,w-marginX)) {
                    val i = y*w+x
                    if (mask?.contains(x,y) == true || overlay?.get(i) == true) continue
                    // A corner must have contrast in both directions, not a single stripe.
                    val a = light[i-3*w-3]
                    val b = light[i-3*w+3]
                    val c = light[i+3*w-3]
                    val d = light[i+3*w+3]
                    val score = min(abs(a-b)+abs(c-d), abs(a-c)+abs(b-d)) +
                        min(abs(a-d),abs(b-c))
                    if (score > best) { best = score; idx = i }
                }
                if (idx < 0) continue
                val samples = IntArray(25) { k ->
                    val i = idx + (k%5-2)*4 + (k/5-2)*4*w
                    (2*light[i]+light[i-1]+light[i+1]+light[i-w]+light[i+w])/6
                }
                points += Feature(idx%w, idx/w, samples)
            }
            return Scene(w,h,points)
        }
    }
}
