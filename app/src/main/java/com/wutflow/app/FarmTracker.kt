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
    val recentAnchor: Boolean = false, val pendingBoard: BoardFrame? = null,
    val closure: Boolean = false, val blocked: Boolean = false, val fitCells: Double? = null,
    private val continuous: Boolean = false
) {
    val ready get() = stable && calibrated && scaleSafe && !frozen
    /** A moving grid is only a guide. Selection, teaching and actions still require ready. */
    val drawable get() = calibrated && !frozen && (scaleSafe || (continuous && pose != null &&
        pose.scale in .55..1.65 && (visible==null || boardMatched)))
    val calibrated get() = !blocked && (fitCells == null || fitCells <= .1) && pendingBoard == null && pose != null && confidence >= 75 && level != CalibrationLevel.CONFLICT && level != CalibrationLevel.PENDING && level != CalibrationLevel.LOST
    val scaleSafe get() = zoomOK || (calibrated && (anchors > 0 || recentAnchor || closure) &&
        pose != null && (visible == null || boardMatched) && pose.scale in .55..1.65)
    val zoomOK get() = pendingBoard == null && pose != null && pose.scale in .98..1.02 && (visible == null || boardMatched)
}

/** One per projection, confined to the vision worker. No screenshot is kept between frames. */
internal class FarmTracker(saved: BoardFrame? = null, private val restoring: Boolean = saved != null,
                           private val hint: BoardFrame? = null, initialKeys: List<SceneKey> = emptyList(),
                           private val useBoard: Boolean = true) {
    private val frames = Keyframes(initialKeys)
    val keyframes get() = frames.entries

    /** On explicit teaching only. The caller has verified the pose and removed all overlays. */
    fun remember(plan: FarmPlan, pose: FarmPose, frame: HarvestFrame, mask: FrameMask?) {
        frames.add(plan,pose) { Scene.from(frame,mask,null,dense=true) }
    }

    fun interrupt() {
        previous = null
        last = null
        still = 0
        restingPose = null
    }

    private data class Key(val scene: Scene, val pose: FarmPose)
    private var reference = saved.takeIf { useBoard }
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
        val refiner = if (registry!=null) PatchRefiner(frame,mask,overlay) else null
        val prior = last
        val local = prior?.scene?.match(scene,distributed=registry!=null,refiner=refiner)
            ?: if (registry!=null) prior?.scene?.flowTo(frame,mask,overlay) else null
        var pose = local?.let { requireNotNull(prior).pose.then(it.pose) }
        var matches = local?.votes ?: 0
        // A hand-drawn outline is a search window, never a confirmed camera anchor.
        // New maps are defined by their fence and field. Never promote an incidental sign.
        val boardEnabled = useBoard && (registry == null || registry.board != null || hint != null)
        if (!boardEnabled) reference = null
        val guide = hint.takeIf { boardEnabled && reference == null }
        val expected = guide?.transform(pose ?: FarmPose())
        val board = if (!boardEnabled) null
            else if (expected == null) BoardVision.near(frame,mask,reference,pose,tick)
            else BoardVision.near(frame,mask,expected,FarmPose(),1)?.takeIf { BoardGuide.matches(expected,it) }
        val anchor = board?.let { reference?.align(it) }
        // A fast fling can remove all overlap. Never rebase the world on the new screen.
        if (pose == null && anchor == null && first != null && first !== prior) {
            val origin = requireNotNull(first)
            origin.scene.match(scene,distributed=registry!=null,refiner=refiner)?.let {
                traveled = 0.0
                pose = origin.pose.then(it.pose)
                matches = it.votes
            }
        }
        if (!initialized && !restoring && (board != null || scene.textured)) pose = FarmPose()
        if (pose!=null || restoring) initialized = true
        val votes = mutableListOf<AnchorVote>()
        if (anchor != null) votes += AnchorVote(anchor,7,true,10,fixed=true)
        val dense by lazy { Scene.from(frame,mask,overlay,dense=true) }
        // Match against a fixed observation instead of integrating incremental zoom indefinitely.
        // Reading clean keys is safe with labels masked. Writing keys still requires a clean frame.
        val loop = if (registry != null)
            frames.find(pose ?: anchor,refiner) { dense } else null
        if (loop != null) {
            pose = loop.pose
            matches = loop.votes
            traveled = 0.0
        }
        val prediction = pose
        val hasObjects = registry != null && registry.cameraLandmarks.isNotEmpty()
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
            pose = if (loop!=null && difference!=null && abs(difference.scale-1)<.035 &&
                hypot((difference.x+(difference.scale-1)/2)*frame.w,
                    (difference.y+(difference.scale-1)/2)*frame.h)<frame.h*.022) loop.pose
            else if (difference != null && abs(difference.scale-1) < .018 &&
                hypot((difference.x+(difference.scale-1)/2)*frame.w,
                    (difference.y+(difference.scale-1)/2)*frame.h) < 1.6) prediction else absolute
        }
        val current = pose?.takeIf { it.scale in .35..3.0 && abs(it.x) < 100 && abs(it.y) < 100 }
        if (current == null) {
            interrupt()
            return FarmReading(null,reference,board,false,0,false,confidence=0,
                level=if (fix.level == CalibrationLevel.TRACKED) CalibrationLevel.LOST else fix.level,
                pendingBoard=guide)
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
        if (loop!=null) lastFix = tick
        val count = fix.count + if (acquired) 1 else 0
        val confidence = when {
            count >= 2 -> 98
            count == 1 -> 93
            loop != null -> 91
            matches < 6 -> 40
            else -> ((if (matches >= 10) 89 else 80) - traveled*9).toInt().coerceAtLeast(0)
        }
        val recent = count == 0 && lastFix > 0 && tick-lastFix <= 2 && matches >= 10
        val shifts = if (prediction == null) emptyMap() else fix.accepted.mapNotNull { vote ->
            vote.key?.let { it to prediction.inverse().then(vote.pose) }
        }.toMap()
        val residual = loop?.error ?: local?.error
        val fit = registry?.let { farm ->
            val origin = farm.field.at(0.0,0.0)
            val a = farm.coordinates(origin,FarmPose())
            residual?.let { e ->
                val x = farm.coordinates(origin.copy(x=origin.x+(e*1e6/frame.w/current.scale).toInt()),FarmPose())
                val y = farm.coordinates(origin.copy(y=origin.y+(e*1e6/frame.h/current.scale).toInt()),FarmPose())
                maxOf(hypot(x.first-a.first,x.second-a.second),hypot(y.first-a.first,y.second-a.second))
            }
        }
        if (registry!=null && drawn==null && still>=2 && confidence>=85 && !acting &&
            (fit==null || fit<=.1) && (anchor!=null || count>=2 || (loop!=null && loop.votes>=45)))
            frames.add(registry,current) { dense }
        // Briefly bridge a gap between known areas for display only. The local matcher enforces
        // spatial coverage before returning a distributed motion for a registered farm.
        val continuous = registry!=null && !acting && lastFix>0 && traveled<=.4 &&
            local!=null && local.votes>=20 && fit!=null && fit<=.075
        return FarmReading(current,reference,board,still >= 2,matches,anchor != null || acquired,lastMove,
            confidence,count,if (acquired) CalibrationLevel.LOCAL else fix.level,repeated >= 1,
            residual?.div(frame.w),shifts,recent,if (reference == null) guide?.transform(current) else null,
            closure=loop!=null,fitCells=fit,continuous=continuous)
    }
}
