package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

internal data class LocationHint(val expected: FarmCell,val cell: FarmCell?,val dx: Int,val dy: Int) {
    val moved get() = cell != null && cell != expected
    fun message(thai: Boolean): String {
        fun tr(th: String,en: String) = if (thai) th else en
        if (moved) return tr("อาจย้ายไป ","Possible move to ") + "X ${cell?.col}  Y ${cell?.row}"
        if (cell != null) return tr("พบขอบที่เดิม","Edges verified at saved location")
        val direction = (if (dx > 0) "→" else if (dx < 0) "←" else "") +
            (if (dy > 0) "↓" else if (dy < 0) "↑" else "")
        return if (direction.isEmpty()) tr("ยังยืนยันจุดเดิมไม่ได้","Saved position unverified")
            else tr("ลากภาพ ","Drag scene ") + direction + "   Δx $dx  Δy $dy px"
    }
}

/** User-directed search. Exclude the item being searched for from camera estimation.
 * A moved building is a proposal only. It takes two agreeing views with independent landmarks. */
internal class MapSearch {
    private var previous: Pair<FarmCell,FarmCell>? = null
    fun observe(plan: FarmPlan,origin: FarmCell,frame: HarvestFrame,state: FarmReading,mask: FrameMask?,
                displayWidth: Int,displayHeight: Int): LocationHint? {
        val item = plan.places[origin] ?: return null
        val pose = state.pose
        if (pose == null || !state.stable || !state.calibrated || !state.scaleSafe) { previous = null; return null }
        val center = pose.project(plan.field.at(origin.col+(item.columns-1)/2.0,origin.row+(item.rows-1)/2.0))
        fun shift(p: Int,size: Int) = if (p in 230000..770000) 0 else ((.5-p/1e6)*size).roundToInt()
        val reference = item.anchor?.takeIf { it.usable }
        val observation = if (reference != null && (state.anchors > 0 || state.recentAnchor)) {
            val scene = Scene.from(frame,mask,null,dense=true)
            val match = reference.edges.match(scene,landmark=true)
            if (match == null || match.votes < 8) null else locate(plan,origin,pose,reference.pose.then(match.pose))
        } else null
        val confirmed = confirm(origin,observation)
        return LocationHint(origin,confirmed,shift(center.x,displayWidth),shift(center.y,displayHeight))
    }
    fun confirm(origin: FarmCell,found: FarmCell?): FarmCell? {
        val pair = found?.let { origin to it }
        val ready = pair != null && previous == pair
        previous = pair
        return found.takeIf { ready }
    }
    fun locate(plan: FarmPlan,origin: FarmCell,camera: FarmPose,observed: FarmPose): FarmCell? {
        if (abs(observed.scale/camera.scale-1) > .04) return null
        val item = plan.places[origin] ?: return null
        val mapped = observed.project(plan.field.at(origin.col.toDouble(),origin.row.toDouble()))
        val (x,y) = plan.coordinates(mapped,camera)
        val cell = FarmCell(x.roundToInt(),y.roundToInt())
        if (abs(x-cell.col) > .17 || abs(y-cell.row) > .17) return null
        if (cell != origin && (item.kind.weight < 5 || cell in plan.places ||
            plan.put(origin,null)?.put(cell,item) == null)) return null
        return cell
    }
}

/** Passive audit rotates through missing buildings. The suspect never contributes a vote to
 * this frame's camera. A proposal opens the normal independent recheck before any move. */
internal class MoveAudit {
    private var nextCheck = 0L
    private var cursor = 0
    private var candidate: FarmCell? = null
    private var search = MapSearch()

    fun reset() {
        candidate=null
        search=MapSearch()
    }

    fun review(plan: FarmPlan,reading: FarmReading,frame: HarvestFrame,mask: FrameMask?,
               now: Long): LocationHint? {
        if (!reading.ready || (!reading.boardMatched && reading.corrections.size<2)) {
            reset()
            return null
        }
        if (now<nextCheck) return null
        if (candidate!=null && now-nextCheck>5000) reset()
        val absent=plan.landmarks.filterValues { item ->
            item.kind.weight>=5 && item.anchor?.key !in reading.corrections
        }.keys.toList()
        if (absent.isEmpty()) { reset(); return null }
        val selected=candidate?.takeIf { it in absent } ?: absent[cursor%absent.size]
        val hint=search.observe(plan,selected,frame,reading,mask,frame.w,frame.h)
        if (candidate==selected) {
            cursor=(cursor+1)%absent.size
            nextCheck=now+if (hint?.moved==true) 30000L else 1500L
            reset()
            return hint?.takeIf { it.moved }
        }
        candidate=selected
        nextCheck=now+200
        return null
    }
}
