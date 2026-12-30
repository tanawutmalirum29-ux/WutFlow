package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot

/** One search for the selected slot. A successful Android callback does not
 * prove movement. Compare clean frames before planning another gesture. */
internal class WheatSearch(private val template:FarmLayoutTemplate,private val target:LayoutPoint,
                           private val calibration:CameraPanCalibration=CameraPanCalibration()) {
    enum class Status { SCANNING, LANDMARKS, NO_GRASS, SEARCH_PAN, TARGET_PAN, CHECK_PAN,
        NO_MOTION, WRONG_WAY, LIMIT, ZOOM_IN, ZOOM_OUT, RELOCALIZE, VERIFY_BED, NOT_READY, UNREADABLE, DISMISS_PICKER, CHECK_PICKER, PICKER_BLOCKED }

    data class Reading(
        val step:WheatMapNavigator.Step, val status:Status,
        val landmarks:List<ScanMatch> = emptyList(),
        val beds:List<WheatObservation> = emptyList(),
        val selected:WheatObservation? = null,
        val anchors:Int=0, val motion:ScreenPan?=null, val projected:ScanBox?=null, val goal:CameraGoal?=null,
        val recoveryReason:String?=null,val estimatedScale:Double?=null
    )

    private data class Pending(val frame:HarvestFrame,val delta:OverlayPoint,val fit:LayoutFit?,val start:OverlayPoint,val searching:Boolean,
                               val landmarks:List<ScanMatch>,val goal:CameraGoal)
    private var pending:Pending?=null
    private var glide:ScreenPan?=null
    private var glideView:HarvestFrame?=null
    private var reacquireBearing = false
    private var progressFrom: CameraGoal? = null
    private var suspect = 0
    private var zooms = 0
    // Bounded acquisition of a usable overview when there is no scale at all.
    // Unlike a map-guided zoom, this needs independent visual camera evidence.
    private data class RecoveryZoom(val before:HarvestFrame,val pinch:Pinch,var frames:Int=0,var votes:Int=0,var unchanged:HarvestFrame?=null)
    private var recoveryZoom:RecoveryZoom?=null
    private var recoveryZooms=0
    private var rejectedZoomView:HarvestFrame?=null
    private val rejectedZoomCorridors=mutableListOf<ScanBox>()
    private var rejectedZoomPlans=0

    /** A preflight veto occurs before input. Roll back only the anticipated
     * zoom, never record it as a camera motion or an ineffective pinch. A
     * different corridor must be selected on the next fresh, stationary view. */
    fun preflightRejected(pinch:Pinch,reason:String):Boolean {
        val recovery=recoveryZoom
        val before=if(recovery?.pinch==pinch) recovery.before else
            zoomBefore?.takeIf{plannedMapZoom==pinch} ?:return false
        if(reason !in setOf("CORRIDOR_BLOCKED","FRESH_CAPTURE_EXPIRED","PLAN_EXPIRED"))return false
        if(recovery?.pinch==pinch){recoveryZoom=null;recoveryZooms=(recoveryZooms-1).coerceAtLeast(0)}
        else {zooms=(zooms-1).coerceAtLeast(0);zoomBefore=null;zoomFrom=null;plannedMapZoom=null}
        zoomFrames=0;zoomVotes=0;zoomDirection=null;lastZoomScale=0.0
        rejectedZoomPlans++
        if(reason=="CORRIDOR_BLOCKED"){
            rejectedZoomView=before
            for(path in listOf(pinch.first,pinch.second)){
                val (a,b)=path
                val r=maxOf(6,before.h/35)
                rejectedZoomCorridors+=ScanBox(minOf(a.x,b.x)-r,minOf(a.y,b.y)-r,
                    abs(a.x-b.x)+2*r+1,abs(a.y-b.y)+2*r+1)
            }
        }
        interruptView()
        return true
    }
    private var unlocatedFrame:HarvestFrame?=null
    private var unlocatedVotes=0
    private var zoomBefore: HarvestFrame? = null
    private var plannedMapZoom:Pinch?=null
    private var zoomFrom: Double? = null
    private var previousScale: Double? = null
    private var zoomIn = false
    private var zoomFrames = 0
    private var zoomVotes = 0
    private var zoomDirection: Boolean? = null
    private var lastZoomScale = 0.0
    private var heldBearing: LayoutFit? = null
    private var bearingFrames = 0
    private var boardSighted = false
    val expectedDrag get()=pending?.delta
    private var stationary=0
    private var probes=0
    private var pans=0
    private var missed=0
    private var registration:LayoutFit?=null
    private var failedPans=0
    private val avoid=mutableListOf<ScanBox>()
    private val dismissAvoid=mutableListOf<ScanBox>()
    private var dismissals=0
    private var menuWait=0
    private var menuClearFrames=0
    private var unreadableFrames=0

    /** An interrupted view breaks consecutive votes. Keep pending gestures
     * and attempt limits so a dark transition can never authorize a repeat. */
    fun interruptView() {
        heldBearing = null
        bearingFrames = 0
        boardSighted = false
        previousScale = null
        unlocatedFrame = null
        unlocatedVotes = 0
        recoveryZoom?.votes = 0
        recoveryZoom?.unchanged = null
        zoomVotes = 0
        stationary = 0
        glide = null
        glideView = null
        menuClearFrames = 0
        unreadableFrames = 0
        registration = null
    }

    /** Run this cheap negative check before invoking the object classifier
     * or surveying beds. A second settled view with no verified reduction
     * ends this attempt, including a pinch against the zoom limit. */
    fun checkRecovery(f:HarvestFrame, controls:ScanBox?):Reading? {
        val recovery = recoveryZoom ?: return null
        fun wait() = Reading(WheatMapNavigator.Step.Inspect,Status.RELOCALIZE)
        fun stop(): Reading {
            calibration.lawn.reject(f,false)
            return Reading(WheatMapNavigator.Step.Inspect,Status.LIMIT,recoveryReason="ZOOM_UNVERIFIED")
        }
        if (++recovery.frames > 6) return stop()
        if (!ScreenCameraMotion.zoomedOut(recovery.before,f,controls,recovery.pinch)) {
            recovery.votes = 0
            if (recovery.unchanged?.let { ScreenCameraMotion.stationary(it,f,controls) } == true) return stop()
            recovery.unchanged = f
            return wait()
        }
        recovery.unchanged = null
        if (++recovery.votes < 2) return wait()
        recoveryZoom = null
        unlocatedFrame = null
        unlocatedVotes = 0
        missed = 0
        return null
    }

    fun observe(f:HarvestFrame,mask:ScanBox?,matches:List<ScanMatch>,survey:List<WheatObservation>?=null,
                picker:ScanBox?=CameraPanSafety.picker(f,mask),
                controls:ScanBox?=mask, reference:VisibleWheatField?=null,
                choose:(List<WheatObservation>)->List<WheatBedChoice>):Reading {
        // A confirmed tool picker can consume the gesture and make landmarks
        // disappear. Close it only by tapping verified bare grass outside it.
        if(picker!=null){
            menuClearFrames=0
            pending?.let{avoid+=CameraPanSafety.failedStart(f,it.start)}
            pending=null;stationary=0;glide=null;glideView=null;progressFrom=null;heldBearing=null;bearingFrames=0;boardSighted=false
            recoveryZoom=null;unlocatedFrame=null;unlocatedVotes=0
            if(dismissals>0 && menuWait++<3)
                return Reading(WheatMapNavigator.Step.Inspect,Status.CHECK_PICKER)
            if(dismissals>=2)return Reading(WheatMapNavigator.Step.Inspect,Status.PICKER_BLOCKED)
            val obstacles=matches.map{it.box}+survey.orEmpty().map{it.box}+avoid+dismissAvoid+
                CameraPanSafety.mappedObstacles(template,registration,f)+listOfNotNull(SowResultEvidence.growthPanel(f))
            val point=CameraPanSafety.dismissPoint(f,controls,obstacles,picker)
                ?:return Reading(WheatMapNavigator.Step.Inspect,Status.PICKER_BLOCKED)
            dismissals++;menuWait=0
            dismissAvoid+=CameraPanSafety.failedStart(f,point)
            registration=null
            return Reading(WheatMapNavigator.Step.Dismiss(point),Status.DISMISS_PICKER)
        }
        if(dismissals>0){
            if(++menuClearFrames<2)return Reading(WheatMapNavigator.Step.Inspect,Status.CHECK_PICKER)
            dismissals=0;menuWait=0;menuClearFrames=0;missed=0;dismissAvoid.clear()
        }
        checkRecovery(f,controls)?.let { return it }
        // A new actual camera view invalidates old screen-space vetoes, not
        // the independent bounded preflight budget for this visit.
        rejectedZoomView?.let { prior ->
            if(prior.w!=f.w || prior.h!=f.h || !ScreenCameraMotion.stationary(prior,f,controls)){
                rejectedZoomView=null;rejectedZoomCorridors.clear()
            }
        }
        if(rejectedZoomPlans>=3)return Reading(WheatMapNavigator.Step.Inspect,Status.LIMIT,
            recoveryReason="ZOOM_PREFLIGHT_LIMIT")
        fun zoomOnGrass(zoomIn: Boolean, fit: LayoutFit?, beds: List<WheatObservation>, at: OverlayPoint? = null): Pinch? {
            val blocked = matches.map { it.box } + beds.map { it.box } + avoid + rejectedZoomCorridors +
                CameraPanSafety.mappedObstacles(template,fit,f)
            return FarmCamera.pinch(f,controls,blocked,zoomIn,at,fit,calibration.lawn)
        }
        val direct=WheatMapNavigator.landmarks(template,matches,emptyList())
        val previous=pending
        var motion:ScreenPan?=null
        if(previous!=null){
            motion=ScreenCameraMotion.estimate(previous.frame,f,mask,previous.delta)
                ?: FarmCamera.translation(template,previous.landmarks,direct,f.h)
            // A fast flick may leave only a narrow strip of common pixels.
            // Confirm the same displacement twice before learning from it.
            // Never carry old coordinates or issue a corrective drag from
            // this measurement: reacquire a fresh independent layout.
            val extended = if (motion == null) !ScreenCameraMotion.stationary(previous.frame,f,mask)
                else !aligned(previous.delta,motion) && aligned(previous.delta,motion,true)
            val priorGlide = glide
            val priorGlideView = glideView
            glide = null
            glideView = null
            if (extended) {
                val measured = CameraGlide.measure(previous.frame,f,mask,previous.delta)
                val settled = if (measured == null)
                    CameraGlide.confirmSettled(priorGlide,priorGlideView,motion,f,mask) else null
                val corroborated = measured ?: settled
                if (motion != null && (corroborated == null ||
                        abs(motion.dx-corroborated.dx)+abs(motion.dy-corroborated.dy) > maxOf(6,f.h/60))) {
                    // An abstention is not evidence that the camera moved in
                    // the wrong direction. Wait for up to five fresh frames;
                    // never issue another input while the result is uncertain.
                    return Reading(WheatMapNavigator.Step.Inspect,
                        if (++stationary >= 5) Status.WRONG_WAY else Status.CHECK_PAN,
                        motion=motion,recoveryReason="PAN_EVIDENCE_DISAGREES")
                }
                motion = corroborated
            }
            if (motion != null && extended) {
                if (!aligned(previous.delta,motion,true)) return Reading(WheatMapNavigator.Step.Inspect,Status.WRONG_WAY)
                if (priorGlide == null || abs(priorGlide.dx-motion.dx)+abs(priorGlide.dy-motion.dy) > maxOf(4,f.h/80)) {
                    if (++stationary >= 5) return Reading(WheatMapNavigator.Step.Inspect,Status.NO_MOTION)
                    glide = motion
                    glideView = f
                    return Reading(WheatMapNavigator.Step.Inspect,Status.CHECK_PAN,motion=motion)
                }
            }
            if(motion==null){
                if(++stationary<5)return Reading(WheatMapNavigator.Step.Inspect,Status.CHECK_PAN)
                if(failedPans>=2 || !ScreenCameraMotion.stationary(previous.frame,f,mask))
                    return Reading(WheatMapNavigator.Step.Inspect,Status.NO_MOTION)
                // The game may consume a drag without moving the camera.
                // Try zooming around that same point instead of blindly
                // repeating the drag. Never carry the old registration.
                if(recoveryZooms<2) {
                    val pinch=zoomOnGrass(false,previous.fit,survey ?: WheatSurvey.read(f,mask),previous.start)
                    if(pinch!=null) {
                        recoveryZooms++;recoveryZoom=RecoveryZoom(f,pinch)
                        pending=null;stationary=0;registration=null;progressFrom=null
                        heldBearing=null;bearingFrames=0;boardSighted=false
                        unlocatedFrame=null;unlocatedVotes=0;avoid.clear()
                        return Reading(WheatMapNavigator.Step.Zoom(pinch),Status.ZOOM_OUT,
                            recoveryReason="PAN_STATIONARY")
                    }
                }
                // A verified stationary pan can try another grass origin.
                failedPans++
                avoid+=CameraPanSafety.failedStart(f,previous.start)
                registration=previous.fit
                if(previous.searching)probes=(probes-1).coerceAtLeast(0)
                pending=null;stationary=0
            }else{
                if(!aligned(previous.delta,motion,extended))return Reading(WheatMapNavigator.Step.Inspect,Status.WRONG_WAY)
                calibration.observe(previous.delta,motion,extended)
                registration=if(extended)null else previous.fit?.moved(motion.dx,motion.dy)
                // An overshoot can legitimately cross the target. Before
                // changing direction require a new stable bearing instead.
                reacquireBearing=extended
                progressFrom=if(extended)null else previous.goal
                heldBearing=null
                bearingFrames=0
                boardSighted=false
                pending=null;stationary=0;failedPans=0;avoid.clear()
            }
        }
        // Defer the expensive whole-screen crop pass until motion is proved.
        // The focused path never registers a map from the bed it just found.
        val focused=if(survey==null && previous==null && zoomFrom==null && recoveryZoom==null)
            WheatMapNavigator.focus(template,target,direct,f,mask,reference) else null
        val beds=survey ?: focused?.let{listOf(it.bed)} ?: WheatSurvey.read(f,mask)
        val seen=if(focused!=null || beds.isEmpty())direct else WheatMapNavigator.landmarks(template,matches,beds)
        val fit=focused?.fit ?: WheatMapNavigator.fitObserved(template,seen,f,beds,registration)
        val hint = fit ?: FarmCamera.bearing(template,seen,f)
        val goal = hint?.let { CameraGoal.of(f,target,it) }
        val landmarks = seen.filter { it.label.category!="crop" }
        fun inspect(status: Status) = Reading(WheatMapNavigator.Step.Inspect, status, landmarks, beds,
            anchors = hint?.anchors ?: 0, motion = motion, goal = goal)
        // A zoom changes all offsets. Require a new scale in the requested
        // direction on two frames, without carrying the old world transform.
        val scale = goal?.scale ?: FarmCamera.sceneScale(template,seen,f)
        // A repeated pen (or a visible crop) may give a scale but no
        // position or direction. Scale alone must not suppress recovery.
        // Do not interrupt an already-dispatched, still-verifying zoom.
        if (needsOverview(goal!=null,fit!=null,zoomFrom!=null) && !PlantingVision.covered(f)) {
            // Require unchanged, textured farm imagery for three consecutive
            // frames. A blank/loading image or moving scene is not enough.
            val prior=unlocatedFrame
            unlocatedVotes=if(prior!=null && ScreenCameraMotion.stationary(prior,f,controls)) unlocatedVotes+1 else 1
            unlocatedFrame=f
            if(unlocatedVotes>=3) {
                if(recoveryZooms>=2)return inspect(Status.LIMIT)
                val pinch=zoomOnGrass(false,fit,beds)
                if(pinch!=null) {
                    recoveryZooms++
                    recoveryZoom=RecoveryZoom(f,pinch)
                    registration=null;heldBearing=null;bearingFrames=0;boardSighted=false;progressFrom=null
                    unlocatedFrame=null;unlocatedVotes=0;avoid.clear()
                    return inspect(Status.ZOOM_OUT).copy(step=WheatMapNavigator.Step.Zoom(pinch),
                        recoveryReason="NO_BEARING",estimatedScale=scale)
                }
                // No legal pinch after repeated confirmed stationary views.
                // Return to scheduler instead of spending 40 identical frames.
                return inspect(Status.LIMIT).copy(recoveryReason="NO_SAFE_PINCH",estimatedScale=scale)
            }
        } else { unlocatedFrame=null;unlocatedVotes=0 }
        val steady = scale!=null && previousScale?.let { abs(it/scale-1) < .09 }==true
        previousScale = scale
        zoomFrom?.let { old ->
            val unchanged = zoomBefore?.let { ScreenCameraMotion.stationary(it,f,controls) } == true
            if (++zoomFrames > 6 || unchanged && zoomFrames >= 2) {
                calibration.lawn.reject(f,zoomIn)
                return inspect(Status.LIMIT).copy(recoveryReason="ZOOM_UNVERIFIED")
            }
            val ratio = (scale ?: 0.0)/old
            if (unchanged || scale == null || (if (zoomIn) ratio !in 1.065..2.2 else ratio !in .45.. .94)) {
                zoomVotes=0
                return inspect(Status.RELOCALIZE)
            }
            zoomVotes = if (abs(lastZoomScale/scale - 1) <= .09) zoomVotes+1 else 1
            lastZoomScale = scale
            if (zoomVotes < 2) return inspect(Status.RELOCALIZE)
            zoomBefore=null
            plannedMapZoom=null
            zoomFrom=null
            zoomVotes=0
            zoomDirection=null
            missed=0
        }
        // A changed landmark, bad size estimate or oscillation must never
        // reverse a just-verified drag. Allow a few frames to reacquire.
        progressFrom?.let { old ->
            if (goal != null) {
                val closer = goal.remaining < old.remaining - .05 || goal.remaining < .35
                val compatible = goal.scale/old.scale in .76..1.30
                val reversed = goal.dx*old.dx + goal.dy*old.dy < 0 && goal.remaining > .65
                if (!closer || !compatible || reversed) {
                    registration=null
                    return inspect(if (++suspect >= 4) Status.LIMIT else Status.RELOCALIZE)
                }
                suspect=0
                // Continue only when a fresh fit proves meaningful approach.
                // Refund a successful leg, not a repeated/failed gesture;
                // outer visit frame/time limits still bound acquisition.
                if(goal.remaining < old.remaining-.20) {
                    pans=(pans-1).coerceAtLeast(0)
                    probes=(probes-1).coerceAtLeast(0)
                }
                progressFrom=null
            }
        }
        // A visible machine under the projected plot is evidence against
        // this registration. A landmark may guide travel, never be the bed.
        if (fit != null && landmarks.any { hit ->
                val b = hit.box
                hit.score >= .90 && fit.x(target) in b.x.toDouble()..b.right.toDouble() &&
                    fit.y(target) in b.y.toDouble()..b.bottom.toDouble()
            }) {
            registration=null
            return inspect(if (++suspect >= 4) Status.LIMIT else Status.RELOCALIZE)
        }
        // Only freshly supported transforms are eligible to open a tool.
        registration=fit
        val prior = heldBearing
        bearingFrames = if (hint != null && prior != null &&
            abs(prior.scale/hint.scale-1) <= .09 &&
            hypot(prior.x(target)-hint.x(target),prior.y(target)-hint.y(target)) < .35*hint.scale)
            bearingFrames+1 else if (hint==null) 0 else 1
        heldBearing=hint
        if (reacquireBearing && hint!=null) {
            if (bearingFrames<2) return inspect(Status.RELOCALIZE)
            reacquireBearing=false
        }
        if (fit!=null) missed=0 else missed++
        // A unique fixed order board establishes a reliable bearing even
        // at a close zoom, but it never establishes the selected bed. Prefer
        // two agreeing board sightings and a verified lawn drag over pinching
        // away the only landmark. All existing pending-motion checks apply.
        val boardDirection = fit == null && probes < 4 && !PlantingVision.covered(f) &&
            FarmCamera.reliableBoardDirection(template,seen,f,controls,target,goal)
        val boardAgrees = boardDirection && boardSighted && bearingFrames >= 2
        boardSighted = boardDirection
        if (boardDirection && !boardAgrees) return inspect(Status.LANDMARKS)
        val boardPan = if (boardDirection) WheatMapNavigator.explore(f,controls,template,target,
            matches,beds,probes,avoid,calibration) as? WheatMapNavigator.Step.Pan else null
        // A centered, fully read target already supplies the required detail.
        // Do not discard good geometry just because the scale is unusual.
        val initial=WheatMapNavigator.targetBed(beds,target,fit)
        val resolved = fit != null && initial != null && WheatTile.UNKNOWN !in initial.tiles &&
            WheatMapNavigator.centered(f,target,fit) && controls?.overlaps(initial.box) != true
        var blockedZoom = false
        if (!resolved && boardPan == null && scale != null && zooms < 2 && !PlantingVision.covered(f)) {
            val zoom = when {
                scale > f.h*.49 || fit==null && scale > f.h*.32 -> false
                fit!=null && scale < maxOf(48.0,f.h*.125) && goal!=null && goal.remaining < 1.45 -> true
                fit==null && missed >= 6 && scale > f.h*.18 && (goal==null || goal.remaining < .85) -> false
                else -> null
            }
            if (zoom != null && (zooms==0 || zoom==zoomIn)) {
                if (zoomDirection != zoom || !steady || goal!=null && bearingFrames < 2) {
                    zoomDirection=zoom
                    return inspect(Status.RELOCALIZE)
                }
                val pinch = zoomOnGrass(zoom,fit,beds)
                blockedZoom = pinch == null
                if (pinch!=null) {
                    zooms++
                    zoomIn=zoom
                    zoomBefore=f
                    plannedMapZoom=pinch
                    zoomFrom=scale
                    zoomVotes=0
                    zoomFrames=0
                    lastZoomScale=0.0
                    heldBearing=null
                    boardSighted=false
                    registration=null
                    progressFrom=null
                    avoid.clear()
                    return inspect(if(zoom) Status.ZOOM_IN else Status.ZOOM_OUT)
                        .copy(step=WheatMapNavigator.Step.Zoom(pinch))
                }
            }
        }
        // A map-guided detection must never become an anchor for its own fit.
        val projected=fit?.let{MappedWheatVision.projection(target,it,f)}
        // A detected crop fragment may overlap the mapped area but not
        // establish all cells. It must not prevent local edge recovery.
        val recovered=if(focused==null && projected!=null && (initial==null || initial.choice==null))
            WheatSurvey.local(f,mask,projected,target.wheatShape) else null
        val visible=if(recovered==null || beds.any{it.choice!=null && it.field.shape==recovered.field.shape && it.box.sameObject(recovered.box)})beds else {
            val recoveredKnown=recovered.tiles.count{it!=WheatTile.UNKNOWN}
            beds.filterNot{bed -> bed.field.shape==recovered.field.shape && bed.box.sameObject(recovered.box) &&
                bed.choice==null && recoveredKnown>=bed.tiles.count{it!=WheatTile.UNKNOWN}}+recovered
        }
        val selected=WheatMapNavigator.targetBed(visible,target,fit)
        // Known mature non-wheat on this same visible bed vetoes wheat
        // harvest, even when yellow canopy fooled the tile-color heuristic.
        val choices=choose(visible).filterNot{choice->
            !choice.sowing && matches.any{m->
                m.label.category=="crop" && m.label.state=="ripe" && m.label.id!="crop.wheat" &&
                    m.score>=.90 && (m.layoutPoint?.slot==target.slot ||
                    m.box.sameObject(choice.field.bounds()))
            }
        }
        var step=boardPan ?: WheatMapNavigator.decide(f,controls,target,fit,choices,matches,visible,
            avoid,CameraPanSafety.mappedObstacles(template,fit,f),calibration)
        if(boardPan==null && fit==null && missed>=4 && bearingFrames>=2 && seen.isNotEmpty()){
            step=WheatMapNavigator.explore(f,controls,template,target,matches,beds,probes,avoid,calibration)
        }
        // Map projection/partial raster detections do not imply a visible
        // footprint. After two consecutive unreadable observations, center
        // more tightly, requiring the usual safe drag and measured motion.
        val unreadable=step==WheatMapNavigator.Step.WaitForCrop &&
            (selected==null || WheatTile.UNKNOWN in selected.tiles)
        unreadableFrames=if(unreadable)unreadableFrames+1 else 0
        if(unreadableFrames>=2 && fit!=null){
            WheatMapNavigator.recenterUnreadable(f,controls,target,fit,matches,visible,avoid,
                CameraPanSafety.mappedObstacles(template,fit,f),calibration)?.let{
                step=it
                unreadableFrames=0
            }
            // Use the common active-vision policy's safe short-pan path for
            // a last-resort unreadable, partially covered target. The normal
            // registration/motion proof below still gates every input.
            if(step==WheatMapNavigator.Step.WaitForCrop){
                val box=selected?.box?:projected
                val panel=SowResultEvidence.growthPanel(f)
                if(box!=null && panel?.overlaps(box)==true){
                    val blocked=CameraPanSafety.interactive(matches)+listOf(panel)+avoid
                    ActiveVision.shortPan(f,controls,box,blocked,panel,
                        matches.map{it.box}+visible.map{it.box}+CameraPanSafety.mappedObstacles(template,fit,f))?.let{
                        step=WheatMapNavigator.Step.Pan(it,false)
                        unreadableFrames=0
                    }
                }
            }
        }
        if (blockedZoom && (step == WheatMapNavigator.Step.Inspect || unreadable && step == WheatMapNavigator.Step.WaitForCrop))
            return inspect(Status.LIMIT).copy(recoveryReason="NO_SAFE_PINCH",estimatedScale=scale)
        val status=when(step){
            WheatMapNavigator.Step.Inspect->when {
                fit!=null -> Status.NO_GRASS
                seen.isEmpty() -> Status.SCANNING
                hint==null || bearingFrames<2 -> Status.LANDMARKS
                missed<4 -> Status.LANDMARKS
                probes>=4 -> Status.LIMIT
                else -> Status.NO_GRASS
            }
            WheatMapNavigator.Step.WaitForCrop->if(selected==null || WheatTile.UNKNOWN in selected.tiles)Status.UNREADABLE else Status.NOT_READY
            is WheatMapNavigator.Step.Found->Status.VERIFY_BED
            is WheatMapNavigator.Step.Dismiss->Status.DISMISS_PICKER
            is WheatMapNavigator.Step.Zoom->if(step.pinch.enlarge)Status.ZOOM_IN else Status.ZOOM_OUT
            is WheatMapNavigator.Step.Pan->{
                if(pans>=8)return Reading(WheatMapNavigator.Step.Inspect,Status.LIMIT)
                pans++
                missed=0
                val a=step.points.first();val b=step.points.last()
                pending=Pending(f,OverlayPoint(b.x-a.x,b.y-a.y),fit,a,step.searching,landmarks,requireNotNull(goal))
                if(step.searching){probes++;Status.SEARCH_PAN}else Status.TARGET_PAN
            }
        }
        return Reading(step,status,seen.filter{it.label.category!="crop"},visible,selected,hint?.anchors?:0,motion,
            projected.takeIf{selected==null && status==Status.UNREADABLE},goal)
    }

    companion object {
        /** A scale estimate is deliberately not an input to this decision. */
        internal fun needsOverview(hasBearing:Boolean,hasFit:Boolean,zoomPending:Boolean)=
            !hasBearing && !hasFit && !zoomPending

        fun aligned(delta:OverlayPoint,motion:ScreenPan,glide:Boolean=false):Boolean {
            val expected=hypot(delta.x.toDouble(),delta.y.toDouble())
            val actual=hypot(motion.dx.toDouble(),motion.dy.toDouble())
            val dot=delta.x*motion.dx+delta.y*motion.dy
            if(glide) return expected>0 && motion.score>=.55 && actual in expected*1.30..expected*CameraGlide.MAX_GAIN &&
                dot>=.98*expected*actual
            return expected>0 && actual in expected*.18..expected*1.8 && dot>=.90*expected*actual
        }
    }
}
