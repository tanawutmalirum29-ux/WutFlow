package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal data class FarmReading(
    val pose: FarmPose?, val reference: BoardFrame?, val visible: BoardFrame?,
    val stable: Boolean, val matches: Int, val boardMatched: Boolean, val lastMove: FarmPose? = null
) {
    val zoomOK get() = pose != null && pose.scale in .96..1.04 && (visible == null || boardMatched)
}

/** One per projection, confined to the vision worker. No screenshot is kept between frames. */
internal class FarmTracker(private val saved: BoardFrame? = null) {
    private data class Key(val scene: Scene, val pose: FarmPose)
    private var reference = saved
    private var last: Key? = null
    private var first: Key? = null
    private var previous: FarmPose? = null
    private var still = 0
    private var initialized = false
    private var restingPose: FarmPose? = null
    private var lastMove: FarmPose? = null

    fun read(frame: HarvestFrame, mask: FrameMask? = null, drawn: FarmPlan? = null): FarmReading {
        val board = BoardVision.find(frame, mask)
        val overlay = previous?.let { drawn?.labelMask(it,frame.w,frame.h) }
        val scene = Scene.from(frame, mask, overlay)
        val anchor = board?.let { reference?.align(it) }
        val prior = last
        val local = prior?.scene?.match(scene)
        var pose = local?.let { prior.pose.then(it.pose) }
        var matches = local?.votes ?: 0
        // A fast fling can remove all overlap. Never rebase the world on the new screen.
        if (pose == null && anchor == null && first != null && first !== prior) {
            val origin = requireNotNull(first)
            origin.scene.match(scene)?.let {
                pose = origin.pose.then(it.pose)
                matches = it.votes
            }
        }
        if (!initialized && saved == null && (board != null || scene.textured)) pose = FarmPose()
        initialized = true
        if (anchor != null) {
            // Anchor position is absolute. Avoid amplifying a one-pixel rail jitter at distant cells.
            val predicted = pose
            val zoom = if (predicted != null && abs(anchor.scale/predicted.scale-1) < .022)
                predicted.scale else anchor.scale
            val ref = requireNotNull(reference)
            val corrected = FarmPose(board.cx-ref.cx*zoom, board.cy-ref.cy*zoom, zoom)
            pose = if (predicted != null && predicted.scale == zoom &&
                hypot((corrected.x-predicted.x)*frame.w, (corrected.y-predicted.y)*frame.h) < 1.4)
                predicted else corrected
        }
        val current = pose?.takeIf { it.scale in .35..3.0 && abs(it.x) < 100 && abs(it.y) < 100 }
        if (current == null) {
            previous = null
            still = 0
            return FarmReading(null, reference, board, false, 0, false)
        }
        val old = previous
        val delta = old?.inverse()?.then(current)
        val settled = delta != null && abs(delta.scale-1) < .006 &&
            hypot(delta.x*frame.w, delta.y*frame.h) <= 1.6
        still = if (settled) min(still+1, 2) else 0
        val acquired = reference == null && board != null
        if (acquired) reference = requireNotNull(board).transform(current.inverse())
        if (still >= 2) {
            restingPose?.inverse()?.then(current)?.let {
                if (abs(it.scale-1) >= .006 || hypot(it.x*frame.w, it.y*frame.h) > 1.6) lastMove = it
            }
            restingPose = current
        }
        previous = current
        if (scene.textured) {
            val key = Key(scene, current)
            if (first == null) first = key
            last = key
        } else last = null
        return FarmReading(current, reference, board, still >= 2, matches, anchor != null || acquired, lastMove)
    }
}

private data class Feature(val x: Int, val y: Int, val samples: IntArray)
private data class Match(val x: Int, val y: Int, val dx: Int, val dy: Int)
private data class Motion(val pose: FarmPose, val votes: Int)

/** Sparse, distinct corner patches. Exclude the fixed HUD, the W panel and flat/repeated textures.
 * Votes spanning the scene separate camera motion from a moving character or an opening tool menu. */
private class Scene(val w: Int, val h: Int, val points: List<Feature>) {
    val textured get() = points.size >= MIN_VOTES

    fun match(to: Scene): Motion? {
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
            for (i in to.points.indices) {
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
            if (index >= 0 && best <= 25*22 && best*5 < second*4) forward[j] = index
        }
        for ((j,index) in forward.withIndex()) {
            if (index < 0 || reverse[index] != j) continue
            val p = points[j]
            val q = to.points[index]
            matches += Match(p.x, p.y, q.x-p.x, q.y-p.y)
        }
        if (matches.size < MIN_VOTES) return null

        // Fit translation + uniform zoom. Test a bounded set of distant pairs, not every triplet.
        var votes = 0
        var bx = 0.0
        var by = 0.0
        var bs = 0.0
        fun consider(p: Match, slope: Double) {
            if (abs(slope) > .35) return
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
                if (span > h*h/16) consider(a, (x*(a.dx-b.dx) + y*(a.dy-b.dy)).toDouble()/span)
            }
        }
        if (votes < MIN_VOTES || votes*2 <= matches.size) return null
        val good = matches.filter { abs(it.dx-bs*it.x-bx) <= 2 && abs(it.dy-bs*it.y-by) <= 2 }
        if (good.maxOf { it.x }-good.minOf { it.x } < w/5 ||
            good.maxOf { it.y }-good.minOf { it.y } < h/6) return null
        val cx = good.sumOf { it.x }.toDouble()/votes
        val cy = good.sumOf { it.y }.toDouble()/votes
        val slope = good.sumOf { (it.x-cx)*it.dx + (it.y-cy)*it.dy } /
            good.sumOf { (it.x-cx)*(it.x-cx) + (it.y-cy)*(it.y-cy) }
        val ds = if (abs(slope) < .004) 0.0 else slope
        val tx = good.map { it.dx - ds*it.x }.sorted()[votes/2]
        val ty = good.map { it.dy - ds*it.y }.sorted()[votes/2]
        return Motion(FarmPose(tx/w, ty/h, 1+ds), votes)
    }

    companion object {
        const val MIN_VOTES = 6

        fun from(f: HarvestFrame, mask: FrameMask?, overlay: BooleanArray?): Scene {
            val w = f.w
            val h = f.h
            val light = IntArray(f.rgb.size) { i ->
                val c = f.rgb[i]
                ((c shr 16 and 255) + 2*(c shr 8 and 255) + (c and 255))/4
            }
            val points = ArrayList<Feature>()
            val step = max(18, w/23)
            val marginX = max(10, w/8)
            val marginY = max(10, h/8)
            for (top in marginY until h-marginY step step) for (left in marginX until w-marginX step step) {
                var best = 38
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
