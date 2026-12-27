package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

internal data class FarmReading(
    val pose: FarmPose?, val reference: BoardFrame?, val visible: BoardFrame?,
    val stable: Boolean, val matches: Int, val boardMatched: Boolean, val lastMove: FarmPose? = null,
    val confidence: Int = 100, val anchors: Int = 0,
    val level: CalibrationLevel = CalibrationLevel.TRACKED, val frozen: Boolean = false,
    val errorFraction: Double? = null, val corrections: Map<String,FarmPose> = emptyMap(),
    val recentAnchor: Boolean = false, val pendingBoard: BoardFrame? = null
) {
    val calibrated get() = pendingBoard == null && pose != null && confidence >= 75 && level != CalibrationLevel.CONFLICT
    val scaleSafe get() = zoomOK || (calibrated && (anchors > 0 || recentAnchor) && pose != null && (visible == null || boardMatched) && pose.scale in .55..1.65)
    val zoomOK get() = pendingBoard == null && pose != null && pose.scale in .96..1.04 && (visible == null || boardMatched)
}

/** One per projection, confined to the vision worker. No screenshot is kept between frames. */
internal class FarmTracker(private val saved: BoardFrame? = null, private val restoring: Boolean = saved != null,
                           private val hint: BoardFrame? = null) {
    private data class Key(val scene: Scene, val pose: FarmPose)
    private var reference = saved
    private var last: Key? = null
    private var first: Key? = null
    private var previous: FarmPose? = null
    private var still = 0
    private var initialized = false
    private val search = AnchorSearch()
    private var tick = 0
    private var traveled = 0.0
    private var lastFix = 0
    private var previousStamp: Long? = null
    private var repeated = 0
    private var restingPose: FarmPose? = null
    private var lastMove: FarmPose? = null

    fun read(frame: HarvestFrame, mask: FrameMask? = null, drawn: FarmPlan? = null,
             registry: FarmPlan? = drawn, acting: Boolean = false): FarmReading {
        tick++
        var stamp = 0L
        if (acting) {
            for (y in frame.h/6 until frame.h*5/6 step 5) for (x in frame.w/6 until frame.w*5/6 step 5) {
                if (mask?.contains(x,y) != true) stamp = stamp*31 + frame.rgb[y*frame.w+x]
            }
        }
        repeated = if (acting && stamp == previousStamp) repeated+1 else 0
        previousStamp = if (acting) stamp else null
        val overlay = previous?.let { drawn?.labelMask(it,frame.w,frame.h) }
        val scene = Scene.from(frame, mask, overlay)
        val prior = last
        val local = prior?.scene?.match(scene)
        var pose = local?.let { prior.pose.then(it.pose) }
        var matches = local?.votes ?: 0
        // A hand-drawn outline is a search window, never a confirmed camera anchor.
        val expected = if (reference == null) hint?.transform(pose ?: FarmPose()) else null
        val board = if (expected == null) BoardVision.near(frame,mask,reference,pose,tick)
            else BoardVision.near(frame,mask,expected,FarmPose(),1)?.takeIf { BoardGuide.matches(expected,it) }
        val anchor = board?.let { reference?.align(it) }
        // A fast fling can remove all overlap. Never rebase the world on the new screen.
        if (pose == null && anchor == null && first != null && first !== prior) {
            val origin = requireNotNull(first)
            origin.scene.match(scene)?.let {
                traveled = 0.0
                pose = origin.pose.then(it.pose)
                matches = it.votes
            }
        }
        if (!initialized && !restoring && (board != null || scene.textured)) pose = FarmPose()
        initialized = true
        val votes = mutableListOf<AnchorVote>()
        if (anchor != null) votes += AnchorVote(anchor,7,true,10)
        val prediction = pose
        val hasObjects = registry != null && registry.landmarks.isNotEmpty()
        if (hasObjects && (acting || prediction == null || still == 1 || tick%3 == 0 || lastFix == 0)) {
            val farm = requireNotNull(registry)
            val near = prediction ?: anchor
            if (near != null) votes += search.find(farm,frame,near,mask,overlay,wide=false)
            if (votes.isEmpty() && (prediction == null || tick%12 == 0 || acting)) {
                votes += search.find(farm,frame,null,mask,overlay,wide=true)
            }
        }
        val fix = AnchorConsensus.resolve(votes,prediction,frame.w,frame.h)
        if (fix.level == CalibrationLevel.CONFLICT) pose = null
        val absolute = fix.pose
        if (absolute != null) {
            traveled = 0.0
            lastFix = tick
            // Ignore subpixel jitter of a measured edge while retaining the scene's precise offset.
            val difference = prediction?.inverse()?.then(absolute)
            pose = if (difference != null && abs(difference.scale-1) < .018 &&
                hypot((difference.x+(difference.scale-1)/2)*frame.w,
                    (difference.y+(difference.scale-1)/2)*frame.h) < 1.6) prediction else absolute
        }
        val current = pose?.takeIf { it.scale in .35..3.0 && abs(it.x) < 100 && abs(it.y) < 100 }
        if (current == null) {
            previous = null
            still = 0
            return FarmReading(null,reference,board,false,0,false,confidence=0,
                level=if (fix.level == CalibrationLevel.CONFLICT) fix.level else CalibrationLevel.LOST,
                pendingBoard=if (reference == null) hint else null)
        }
        val old = previous
        val delta = old?.inverse()?.then(current)
        if (delta != null && absolute == null)
            traveled += hypot(delta.x,delta.y) + abs(delta.scale-1)
        val settled = delta != null && abs(delta.scale-1) < .006 &&
            hypot(delta.x*frame.w, delta.y*frame.h) <= 1.6
        still = if (settled) min(still+1, 2) else 0
        val acquired = reference == null && board != null
        if (acquired) {
            reference = requireNotNull(board).transform(current.inverse())
            traveled = 0.0
            lastFix = tick
        }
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
        val count = fix.count + if (acquired) 1 else 0
        val confidence = when {
            count >= 2 -> 98
            count == 1 -> 93
            matches < 6 -> 40
            else -> ((if (matches >= 10) 89 else 80) - traveled*9).toInt().coerceAtLeast(0)
        }
        val recent = count == 0 && lastFix > 0 && tick-lastFix <= 2 && matches >= 10
        val shifts = if (prediction == null) emptyMap() else fix.accepted.mapNotNull { vote ->
            vote.key?.let { it to prediction.inverse().then(vote.pose) }
        }.toMap()
        return FarmReading(current,reference,board,still >= 2,matches,anchor != null || acquired,lastMove,
            confidence,count,if (acquired) CalibrationLevel.LOCAL else fix.level,repeated >= 1,
            local?.error?.div(frame.w),shifts,recent,if (reference == null) hint?.transform(current) else null)
    }
}
