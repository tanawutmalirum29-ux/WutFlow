package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The farm moves with the fingers. The camera looks in the opposite direction. */
internal data class CameraGoal(val dx: Double, val dy: Double, val scale: Double) {
    val remaining get() = hypot(dx, dy) / scale
    fun arrow(finger: Boolean = false): String {
        val sign = if (finger) -1 else 1
        val x = if (abs(dx) < abs(dy) * .28) 0 else dx.compareTo(0.0) * sign
        val y = if (abs(dy) < abs(dx) * .28) 0 else dy.compareTo(0.0) * sign
        return listOf("↖", "↑", "↗", "←", "•", "→", "↙", "↓", "↘")[(y + 1) * 3 + x + 1]
    }

    companion object {
        fun of(f: HarvestFrame, target: LayoutPoint, pose: LayoutFit) =
            CameraGoal(pose.x(target) - f.w * .5, pose.y(target) - f.h * .48, pose.scale)
    }
}

internal data class Pinch(val first: List<OverlayPoint>, val second: List<OverlayPoint>, val enlarge: Boolean) {
    init { require(first.size == 2 && second.size == 2) }
}

/** A single unique, fully visible landmark gives a bearing only. Repeated pens
 * or an expected location from the map cannot provide a compass by themselves. */
internal object FarmCamera {
    fun bearing(t: FarmLayoutTemplate, seen: List<ScanMatch>, f: HarvestFrame): LayoutFit? {
        val hypotheses = seen.mapNotNull { m ->
            val p = t.points.singleOrNull { it.id == m.label.id && !it.field } ?: return@mapNotNull null
            val b = m.box
            if (b.hint == ScanHint.LAYOUT || m.score < .90 || !b.fits(f.w, f.h) ||
                b.x < 2 || b.y < 2 || b.right > f.w-2 || b.bottom > f.h-2) return@mapNotNull null
            val sw = b.w / p.w
            val sh = b.h / p.h
            val s = (sw + sh) / 2
            if (sw / sh !in .65..1.55 || s !in f.h * .05..f.h * .90) return@mapNotNull null
            LayoutFit(b.x + b.w * .5 - p.x * s, b.y + b.h * .5 - p.y * s, s, 1, 0.0)
        }
        val a = hypotheses.firstOrNull() ?: return null
        if (hypotheses.any { abs(it.scale/a.scale - 1) > .22 ||
                hypot(a.ox-it.ox, a.oy-it.oy) > a.scale * .60 }) return null
        return a
    }

    /** The board is stationary even when its truck leaves. A complete
     * current board gives a particularly useful direction before zooming.
     * Check the visible gold/paper frame and every plausible scale in a
     * conservative envelope; do not turn an estimated size into a map lock. */
    fun reliableBoardDirection(t: FarmLayoutTemplate, seen: List<ScanMatch>, f: HarvestFrame,
                               mask: ScanBox?, target: LayoutPoint, goal: CameraGoal?): Boolean {
        goal ?: return false
        val mark = t.points.singleOrNull { it.id == OrderBoardEvidence.ID && !it.field } ?: return false
        val hit = seen.singleOrNull { it.label.id == mark.id } ?: return false
        val b = hit.box
        if (hit.score < .90 || b.hint == ScanHint.LAYOUT || !b.fits(f.w,f.h) ||
            b.x < 2 || b.y < 2 || b.right > f.w-2 || b.bottom > f.h-2 ||
            mask?.overlaps(b) == true || !OrderBoardEvidence.visible(f,b)) return false
        val sw = b.w / mark.w
        val sh = b.h / mark.h
        if (sw / sh !in .65..1.55) return false
        val distance = hypot(goal.dx,goal.dy)
        if (distance < f.h*.115) return false
        val scales = listOf(minOf(sw,sh)*.75,maxOf(sw,sh)*1.25)
        // Allow the center of a locally measured board to move slightly
        // within its crop; direction must still agree at both scale extremes.
        return scales.all { scale ->
            listOf(-.10,.10).all { ox -> listOf(-.10,.10).all { oy ->
                val dx = b.x + b.w*.5 + ox*scale + (target.x-mark.x)*scale - f.w*.5
                val dy = b.y + b.h*.5 + oy*scale + (target.y-mark.y)*scale - f.h*.48
                val d = hypot(dx,dy)
                d >= f.h*.115 && dx*goal.dx + dy*goal.dy >= .90*d*distance
            } }
        }
    }

    /** Repeated animal pens or measured beds can tell how far we are zoomed
     * even when their slot is not known. This returns no x/y coordinates. */
    fun sceneScale(t: FarmLayoutTemplate, seen: List<ScanMatch>, f: HarvestFrame): Double? {
        val scales = seen.mapNotNull { hit ->
            val b = hit.box
            if (hit.score < .90 || !b.fits(f.w, f.h) || b.x<=1 || b.y<=1 ||
                b.right>=f.w-1 || b.bottom>=f.h-1) return@mapNotNull null
            val points = t.points.filter { it.id == hit.label.id }
            if (points.size < 2 || hit.label.id !in setOf("plot.field","animal.chicken","animal.cow")) return@mapNotNull null
            val p = points.minBy { abs((b.w.toDouble()/b.h)/(it.w/it.h)-1) }
            if ((b.w.toDouble()/b.h)/(p.w/p.h) !in .85..1.18) return@mapNotNull null
            (b.w/p.w+b.h/p.h)/2
        }.sorted()
        val scale = scales.getOrNull(scales.size/2) ?: return null
        return scale.takeIf { scales.all { it/scale in .80..1.2 } }
    }

    /** A unique machine plus a separately measured full bed can fix the map
     * when their spacing, dimensions and relative direction allow only one slot. */
    fun corroborate(t: FarmLayoutTemplate, seen: List<ScanMatch>, beds: List<WheatObservation>,
                    f: HarvestFrame): LayoutFit? {
        if (beds.isEmpty()) return null
        val hint = bearing(t, seen, f) ?: return null
        val strong = seen.filter { it.score >= .90 && it.label.category != "crop" }
        val machine = strong.singleOrNull() ?: return null
        val mark = t.points.singleOrNull { it.id == machine.label.id } ?: return null
        val mx = machine.box.x + machine.box.w / 2.0
        val my = machine.box.y + machine.box.h / 2.0
        val votes = beds.mapNotNull { bed ->
            val b = bed.box
            if (!b.fits(f.w, f.h) || bed.tiles.any { it == WheatTile.UNKNOWN } || b.iou(machine.box) > .12)
                return@mapNotNull null
            val x = b.x + b.w / 2.0
            val y = b.y + b.h / 2.0
            val valid = t.points.mapNotNull point@{ p ->
                if (!p.field || bed.field.shape != p.wheatShape) return@point null
                val s = (b.w / p.w + b.h / p.h + hint.scale) / 3
                if (b.w / (p.w*s) !in .83..1.18 || b.h / (p.h*s) !in .80..1.20 ||
                    hint.scale / s !in .84..1.16) return@point null
                val err = hypot(x - mx - (p.x-mark.x)*s, y - my - (p.y-mark.y)*s) / s
                if (err > .32) return@point null
                LayoutFit((x+mx-(mark.x+p.x)*s)/2, (y+my-(mark.y+p.y)*s)/2, s, 2, err/2, true)
            }
            valid.singleOrNull()?.takeIf { it.residual <= .10 }
        }
        val best = votes.minByOrNull { it.residual } ?: return null
        return best.takeIf { votes.all { v -> hypot(v.ox-best.ox, v.oy-best.oy) <= best.scale * .22 } }
    }

    /** Match two real, independent fixed landmarks if texture flow lacks votes.
     * A blind Android gesture callback is not proof of camera motion. */
    fun translation(t: FarmLayoutTemplate, old: List<ScanMatch>, now: List<ScanMatch>, height: Int): ScreenPan? {
        val fixed = t.points.filter { !it.field }.groupBy { it.id }.filterValues { it.size == 1 }
        fun box(hits: List<ScanMatch>, id: String) = hits.singleOrNull {
            it.label.id == id && it.score >= .9 && it.box.hint != ScanHint.LAYOUT
        }?.box
        val votes = fixed.keys.mapNotNull { id ->
            val a = box(old, id) ?: return@mapNotNull null
            val b = box(now, id) ?: return@mapNotNull null
            if (b.w.toDouble()/a.w !in .90..1.10 || b.h.toDouble()/a.h !in .90..1.10) return@mapNotNull null
            OverlayPoint(b.x-a.x+(b.w-a.w)/2, b.y-a.y+(b.h-a.h)/2)
        }
        if (votes.size < 2) return null
        val dx = votes.map { it.x }.average()
        val dy = votes.map { it.y }.average()
        if (hypot(dx,dy) < height*.03 || votes.any { hypot(it.x-dx,it.y-dy) > height*.022 }) return null
        return ScreenPan(dx.roundToInt(), dy.roundToInt(), .90)
    }

    /** Zoom around the middle of the play area. Both fingers start on observed
     * free grass outside controls. Never pinch from a seed, dialog or inferred tile. */
    fun pinch(f: HarvestFrame, mask: ScanBox?, obstacles: List<ScanBox>, enlarge: Boolean,
              allowGround:Boolean=false): Pinch? {
        if (f.w <= f.h || f.h < 180) return null
        // A native progress bar includes a premium speed-up control. Its
        // full bounds protect all camera consumers, not only sow checks.
        val panel=SowResultEvidence.growthPanel(f)
        val near = (f.h * .17).roundToInt()
        val far = (f.h * .25).roundToInt()
        val from = if (enlarge) near else far
        val to = if (enlarge) far else near
        val delta = maxOf(6, f.h/28)
        // Prefer existing grass search. On an overview recovery only,
        // permit a broader safe placement over positively textured ordinary
        // ground (road/soil), never on a tool, crop, or protected UI.
        for(fallback in if(allowGround)listOf(false,true) else listOf(false)){
        for(span in if(fallback)listOf(1.0,.80,.65,.50) else listOf(1.0)){
        val xs = (if(fallback)-13..13 else -6..6).sortedBy { abs(it) }
        val ys = (if(fallback)-9..9 else -5..5).sortedBy { abs(it) }
        for (iy in ys) for (ix in xs) {
            val cx = f.w/2 + ix*delta
            val cy = (f.h*.48).roundToInt() + iy*delta
            for ((vx, vy) in listOf(1.0 to 0.0, .8 to .6, .8 to -.6, 0.0 to 1.0)) {
                fun finger(sign: Int) = listOf(from, to).map { radius ->
                    OverlayPoint(cx+(vx*sign*radius*span).roundToInt(), cy+(vy*sign*radius*span).roundToInt())
                }
                val a = finger(-1)
                val b = finger(1)
                if ((a+b).any { it.x !in (f.w*.13).toInt()..(f.w*.87).toInt() ||
                        it.y !in (f.h*.15).toInt()..(f.h*.81).toInt() }) continue
                if (listOf(a,b).any { (p,q) ->
                        val path=ScanBox(minOf(p.x,q.x)-4,minOf(p.y,q.y)-4,abs(p.x-q.x)+9,abs(p.y-q.y)+9)
                        val blocked=mask?.overlaps(path)==true || panel?.overlaps(path)==true
                        val safe=if(!fallback)CameraPanSafety.grass(f,mask,obstacles,p.x,p.y) else {
                            val pad=maxOf(5,f.h/36)
                            val sweep=ScanBox(path.x-pad,path.y-pad,path.w+pad*2,path.h+pad*2)
                            obstacles.none{it.overlaps(sweep)} && mask?.overlaps(sweep)!=true &&
                                panel?.overlaps(sweep)!=true &&
                                listOf(p,OverlayPoint((p.x+q.x)/2,(p.y+q.y)/2),q).all { point ->
                                    CameraPanSafety.grass(f,mask,obstacles,point.x,point.y) ||
                                        CameraPanSafety.ordinaryGround(f,point.x,point.y)
                                }
                        }
                        blocked || !safe
                    }) continue
                return Pinch(a,b,enlarge)
            }
        }
        }
        }
        return null
    }
}
