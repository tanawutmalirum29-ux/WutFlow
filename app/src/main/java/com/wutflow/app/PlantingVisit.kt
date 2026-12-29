package com.wutflow.app

import kotlin.math.abs

/** A single slot owns the screen from travel to two post-action observations.
 * Worker-only. Discard the entire visit when the session is invalidated. */
internal class PlantingVisit(
    template: FarmLayoutTemplate,
    val point: LayoutPoint,
    initial: PlotPlan,
    private val scan: (HarvestFrame, ScanBox?, OverlayPoint?, Boolean) -> List<ScanMatch>,
    private val classify: (HarvestFrame, List<ScanBox>) -> List<Pair<ScanBox, Candidate>> = VisionBrain::plantingHints,
    private val trace:(PlantingVision.Observation,VisibleWheatField)->Unit={_,_->},
    private val traceCheck:((String,Boolean,Int?,Int)->Unit)?=null,
    private val recovery:ActiveVision.Session=ActiveVision.Session()
) {
    sealed interface Step {
        data class Navigate(val reading: WheatSearch.Reading) : Step
        data object Again : Step
        data object Dim : Step
        data class Recover(val move:ActiveVision.Move) : Step
        data class Open(val point: OverlayPoint, val sow: Boolean, val plan: PlotPlan) : Step
        data class ChangeSeedPage(val point:OverlayPoint,val from:Int):Step
        data class Drag(val route: List<OverlayPoint>, val sow: Boolean, val checkpoint: PlotPlan) : Step
        data class End(val plan: PlotPlan, val reached: Boolean, val halt: Boolean = false) : Step
    }

    private val template=template
    private var search = WheatSearch(template, point)
    private var plan = initial
    private var navigationFrames = 0
    private var previous: VisibleWheatField? = null
    private var lastState: PlantingVision.Observation? = null
    private var lock: WheatBedLock? = null
    private var selected = -1
    private var sow = false
    private var lastTool: PlantingVision.Tool? = null
    private var dragged = false
    private var attempts = 0
    private var confirmed = 0
    private var actionStarted = 0L
    private var previousPage:SeedMenuPager.Page?=null
    private var pendingPage:Int?=null
    private var pageCeiling = 6
    private var pageWait=0
    private var pageArea:ScanBox?=null
    private var bareBeforeSow:WheatBedLock?=null
    private val sowVotes=SowResultEvidence.Consensus()
    private var lastSowFrame:HarvestFrame?=null
    private var recoveringPan:Pair<WheatBedLock,ActiveVision.Move>?=null
    private var relocatedSow=false
    private var topUp=false
    private var allowedVacancies:Set<Int>?=null
    private var sowStarted=initial.plantedAt
    private var recovering=false
    private var dimFrames = 0

    /** Shorten only the wait for a second positive reading. The runner still
     * waits for animations after input and requests a fresh capture each time. */
    val confirming: Boolean get() = when {
        lock == null -> previous != null && lastState != null && lastState?.state != PlantingVision.State.UNCLEAR
        dragged -> confirmed == 1
        else -> lastTool != null || previousPage != null
    }

    private fun fail(why: PlotPhase, now: Long, halt: Boolean = false) =
        Step.End(if(plan.phase==PlotPhase.SOWING)plan.awaitSowCheck(now,sowStarted)
            else plan.failed(why, now), lock != null, halt)
    private fun recheck(now:Long)=Step.End(if(plan.phase==PlotPhase.SOWING)
        plan.awaitSowCheck(now,sowStarted) else plan.copy(phase=PlotPhase.UNCLEAR,wake=now+5_000L*(1L shl plan.failures.coerceIn(0,3)),
        failures=(plan.failures+1).coerceAtMost(3),checkedAt=now,similarity=null),lock!=null)
    private fun restartMap() {
        search=WheatSearch(template,point);lock=null;previous=null;lastState=null
        lastTool=null;previousPage=null;pendingPage=null;pageArea=null
        navigationFrames=0;attempts=0
        sowVotes.clear();lastSowFrame=null;confirmed=0
    }
    private fun recover(f:HarvestFrame,mask:ScanBox?,observation:ActiveVision.Observation,now:Long,elapsed:Long):Step {
        // Recompute obstacles only when recovery is actually needed; do
        // not keep old scan boxes after a picker recentered the camera.
        val fresh=scan(f,mask,null,true)
        val blocked=fresh.map{it.box}+listOfNotNull(observation.obstruction)
        val move=recovery.choose(f,mask,observation,blocked,elapsed)
            ?:return if(plan.phase==PlotPhase.SOWING)Step.End(plan.awaitSowCheck(now,sowStarted),true) else recheck(now)
        recovering=true
        val bed=lock
        when(move.method){
            ActiveVision.Method.PAN -> {
                // Only a proved translation can carry the bed across recovery.
                recoveringPan=bed?.let{WheatBedLock(it.field,f) to move}
                if(recoveringPan==null)restartMap()
                else {previous=null;lastTool=null;lastSowFrame=null;sowVotes.clear();confirmed=0;attempts=0}
            }
            ActiveVision.Method.WAIT -> {previous=null;lastTool=null;lastSowFrame=null;sowVotes.clear();confirmed=0}
            else -> {relocatedSow=plan.phase==PlotPhase.SOWING;restartMap()}
        }
        return Step.Recover(move)
    }

    fun inspect(f: HarvestFrame, mask: ScanBox?, now: Long, elapsed: Long, completedAt: Long, controls: ScanBox? = mask): Step {
        when (PlantingVision.cover(f)) {
            PlantingVision.Cover.DIALOG ->
                return fail(if (lock == null) PlotPhase.UNCLEAR else if (sow) PlotPhase.SEEDS else PlotPhase.STORAGE, now, true)
            PlantingVision.Cover.DIM -> {
                // A fade may last one or two captures. Never carry a vote
                // across it, reset a gesture, or wait indefinitely for light.
                if (++dimFrames > 2) return fail(PlotPhase.UNCLEAR, now, true)
                search.interruptView()
                previous = null
                lastState = null
                lastTool = null
                previousPage = null
                confirmed = 0
                sowVotes.clear()
                lastSowFrame = null
                return Step.Dim
            }
            PlantingVision.Cover.CLEAR -> Unit
        }
        recoveringPan?.let{(prior,move)->
            val a=move.path.first();val b=move.path.last()
            val shift=ScreenCameraMotion.estimate(prior.frame,f,mask,OverlayPoint(b.x-a.x,b.y-a.y))
            val moved=shift?.takeIf{WheatSearch.aligned(OverlayPoint(b.x-a.x,b.y-a.y),it)}
            if(moved!=null){
                val field=prior.field.translated(moved.dx,moved.dy)
                val measured=PlantingVision.measure(f,mask,field.bounds(),field.shape,field)
                if(measured!=null && field.stable(measured)){
                    lock=WheatBedLock(measured,f);relocatedSow=true;recoveringPan=null
                    return Step.Again
                }
            }
            // No fresh aligned geometry: abandon coordinates, use a new map
            // fit from current landmarks. Never retry the same drag blindly.
            recoveringPan=null;relocatedSow=plan.phase==PlotPhase.SOWING;restartMap()
            return Step.Again
        }
        if(recovering && recovery.timedOut(elapsed) && lock==null){
            recovery.observe(elapsed,0.0,false)
            return if(plan.phase==PlotPhase.SOWING)Step.End(plan.awaitSowCheck(now,sowStarted),false) else recheck(now)
        }
        val bed = lock
        if (bed == null) return navigate(f, mask, now, elapsed, controls)
        if(dragged && sow) return verifySow(f,mask,now,elapsed,completedAt,bed)
        val shift = ScreenCameraMotion.estimate(bed.frame, f, mask)
        val field = if (shift != null) bed.field.translated(shift.dx, shift.dy) else bed.field
        val clear = field.points.all { VisibleWheatVision.inside(f, it, field.tileW, field.tileH, mask) }
        // A known plot can move slightly when its tool opens. Require fresh edge
        // alignment or texture consensus outside the bed, not just old coordinates.
        val measured = if (clear) PlantingVision.measure(f, mask, field.bounds(), field.shape, field) else null
        // The canopy estimate is slightly taller than the furrow estimate.
        // Bound cross-detector jitter to a quarter tile, then still require
        // strict stability across consecutive tool and result observations.
        // Opening the sickle puts a large translucent fan over the locked
        // bed and invalidates generic whole-frame stationary matching. First
        // prove the native tool belongs to the exact selected tile, then
        // compare independent texture with only that tool fan excluded.
        val sickle = if (clear && !sow && !dragged) PlantingVision.sickle(f,field,selected,mask) else null
        val sameGeometry=measured!=null && field.sameFootprint(measured) &&
            abs(measured.tileW-field.tileW)<=field.tileW/10 &&
            field.points.zip(measured.points).all{(a,b)->
                abs(a.x-b.x)+abs(a.y-b.y)<=field.tileW/4
            }
        val measuredPage=if(clear && sow && !dragged && sameGeometry)
            SeedMenuPager.onBed(f,requireNotNull(measured),selected,mask) else null
        val pickerField=if(measuredPage!=null)requireNotNull(measured) else field
        val pager=measuredPage ?: if(clear && sow && !dragged)SeedMenuPager.onBed(f,field,selected,mask) else null
        if(sow && pager!=null){pageArea=pager.area}
        val toolArea = pager?.area ?: if(sow && !dragged)pageArea else sickle?.let { ScanBox(it.point.x-field.tileW,it.point.y-field.tileH*2,
            field.tileW*3,field.tileH*5) }
        val translatedPicker=sow && !dragged && pager!=null && shift!=null &&
            ScreenCameraMotion.translatedOutsideTool(bed.frame,f,mask,pager.area,shift,
                (field.tileW/12).coerceIn(2,8))
        val same = clear && (translatedPicker || sameGeometry || measured==null && ScreenCameraMotion.stationary(bed.frame,f,mask) ||
            toolArea!=null && (sow || measured==null) && ScreenCameraMotion.stationaryOutsideTool(bed.frame,f,mask,toolArea,
                if(sow)(field.tileW/7).coerceIn(3,12) else (field.tileW/12).coerceIn(2,8),
                minimumQuadrants=if(sow)2 else 3))
        if (dragged) {
            val verified = same && completedAt > 0 && VisibleWheatVision.empty(f, field, mask) == field.tileCount
            confirmed = if (verified && previous?.stable(field) != false) confirmed + 1 else if (verified) 1 else 0
            previous = field
            traceCheck?.invoke(if(sow)"verify_sow" else "verify_harvest",verified,null,confirmed)
            if (confirmed >= 2) {
                recovery.observe(elapsed,1.0,true)
                val next = if (sow) plan.growing(now, completedAt) else plan.empty(now)
                return Step.End(next.timed(sow, elapsed - actionStarted), true)
            }
            // A reward animation can cover the bed until the last allowed
            // observation. If real bare soil becomes positive at that point,
            // reserve at least one more fresh frame. Do not advance on one
            // reading or ever issue an extra harvest gesture here.
            if (++attempts >= 3 && (!clear || SowResultEvidence.growthPanel(f)!=null)){
                val panel=SowResultEvidence.growthPanel(f)
                recovery.observe(elapsed,0.0,false)
                if(!recovery.exhausted(elapsed))return recover(f,mask,ActiveVision.Observation(field.bounds(),0.0,panel,
                    complete=clear, detail=field.tileW>=f.h*.045,steady=same),now,elapsed)
            }
            if (attempts >= 10 && (confirmed==0 || attempts>=12))
                return fail(if (sow) PlotPhase.SEEDS else PlotPhase.STORAGE, now)
            return Step.Again
        }

        val tool = when {
            !same -> null
            sow && (pager==null || pager.page==1) -> PlantingVision.seed(f, pickerField, selected, mask, plan.crop,pager,classify)
            sow -> null
            else -> sickle
        }
        // Every automatic crop is on the first native seed page. If another
        // page is positively verified, tap the real back arrow only after two
        // matching frames and re-observe the page before any further gesture.
        if(sow) {
            val waiting=pendingPage
            if(waiting!=null) {
                val changed=same && (pager!=null && pager.page==waiting-1 ||
                    waiting==2 && tool!=null)
                if(!changed) {
                    lastTool=null;previousPage=null
                    if(++pageWait>=7)return recheck(now)
                    return Step.Again
                }
                pendingPage=null;pageWait=0;attempts=0
                // A navigation result is not a fresh seed-tool confirmation.
                lastTool=null;previousPage=null
            }
            if(same && pager!=null && pager.page>1) {
                val priorPage=previousPage
                val steadyPage = priorPage?.stable(pager) == true && previous?.stable(pickerField) == true
                previousPage=pager
                lastTool=null
                previous=pickerField
                pageArea=pager.area
                lock=WheatBedLock(pickerField,f)
                traceCheck?.invoke("seed_page_check",steadyPage,pager.page,attempts)
                if (pager.page > pageCeiling) return recheck(now)
                if (steadyPage) {
                    pageCeiling = pager.page - 1
                    pendingPage=pager.page;pageWait=0;previousPage=null
                    // Anchor the next observation to the current camera; the
                    // picker remains open, so no new plot selection is made.
                    return Step.ChangeSeedPage(pager.back,pager.page)
                }
                if (++attempts >= 8) return recheck(now)
                return Step.Again
            }
            previousPage=null
        }
        val prior = lastTool
        lastTool = tool
        val actionField=if(sow && pager!=null)pickerField else field
        val steady = previous?.stable(actionField) == true
        previous = actionField
        if(sow) {
            traceCheck?.invoke("seed_geometry",same,pager?.page,attempts)
            traceCheck?.invoke("seed_icon",tool!=null,pager?.page,attempts)
        }
        traceCheck?.invoke(if(sow)"seed_check" else "sickle_check",tool!=null&&steady,pager?.page,attempts)
        if (tool == null || prior == null || !steady ||
            abs(tool.point.x - prior.point.x) + abs(tool.point.y - prior.point.y) > maxOf(5, f.h / 72)) {
            if (++attempts >= 8 && (tool == null || attempts > 8)) {
                // An unconfirmed seed is not evidence of zero stock. Let
                // other plots run and reopen on a fresh visit.
                return if(sow)recheck(now) else fail(PlotPhase.CONFIRM,now)
            }
            return Step.Again
        }
        val vacancies=allowedVacancies
        val path = if(sow && vacancies!=null)ActiveVision.vacancyRoute(actionField,vacancies,selected)
            else actionField.route(selected)
        if(path.isEmpty() || path.distinct().size!=path.size ||
            (vacancies==null && path.size!=actionField.tileCount))return fail(PlotPhase.CONFIRM,now)
        plan = plan.copy(phase = if (sow) PlotPhase.SOWING else PlotPhase.HARVESTING, checkedAt = now)
        dragged = true
        sowVotes.clear();lastSowFrame=null;confirmed=0
        attempts = 0
        previous = null
        lock = WheatBedLock(actionField, f)
        return Step.Drag(listOf(tool.point) + path, sow, plan)
    }

    private fun verifySow(f:HarvestFrame,mask:ScanBox?,now:Long,elapsed:Long,completedAt:Long,bed:WheatBedLock):Step {
        if(completedAt>0)sowStarted=completedAt
        val field=bed.field
        val panel=SowResultEvidence.growthPanel(f)
        val regions=listOfNotNull(mask,pageArea,field.bounds(),panel)
        val background=ScreenCameraMotion.stationaryOutsideRegions(bed.frame,f,regions,0,minimumQuadrants=2) ||
            lastSowFrame?.let{ScreenCameraMotion.stationaryOutsideRegions(it,f,regions,0,minimumQuadrants=2)}==true
        val fullGeometry=if(!background && panel==null && field.points.all{
            VisibleWheatVision.inside(f,it,field.tileW,field.tileH,mask) && WheatSurvey.shoots(f,it,field.tileW,field.tileH)}) {
            PlantingVision.measure(f,mask,field.bounds(),field.shape,field)?.let{field.stable(it)}==true
        }else false
        val same=(background || fullGeometry || relocatedSow && ScreenCameraMotion.stationary(bed.frame,f,mask)) &&
            (completedAt>0 || sowStarted>0 || relocatedSow)
        val cells=if(same)SowResultEvidence.cells(bareBeforeSow,f,field,mask,panel)
            else SowResultEvidence.Cells(emptySet(),emptySet(),field.tileCount)
        val verified=if(same)sowVotes.observe(cells,field) else {sowVotes.clear();null}
        confirmed=if(cells.full)1 else 0
        lastSowFrame=if(same)f else null
        traceCheck?.invoke("verify_sow",verified?.full==true,null,verified?.planted?.size?:cells.planted.size)
        if(verified?.full==true){
            recovery.observe(elapsed,1.0,true)
            val next=if(sowStarted>0)plan.growing(now,sowStarted) else plan.growing(now)
            return Step.End(next.timed(true,elapsed-actionStarted),true)
        }
        if(verified?.complete==true && verified.bare.isNotEmpty() && panel==null &&
            (verified.planted.isNotEmpty() || relocatedSow) && !topUp){
            // A fresh, complete two-frame cell partition, not a timeout or
            // an empty count, establishes the exact additional route.
            recovery.observe(elapsed,verified.confidence,true)
            allowedVacancies=verified.bare
            selected=verified.bare.minByOrNull{field.points[it].x}!!
            topUp=true;dragged=false;attempts=0;lastTool=null;previous=null
            pageArea=null;lock=WheatBedLock(field,f);sowVotes.clear();confirmed=0
            return Step.Open(field.points[selected],true,plan)
        }
        val selectedObstruction=if(panel==null && !cells.complete && attempts>=1)
            SowResultEvidence.selectedObstruction(f,field,mask,cells) else null
        val obstruction=panel?:selectedObstruction
        if(++attempts>=2 && (obstruction!=null || !field.bounds().fits(f.w,f.h) ||
            field.tileW<f.h*.045 || cells.planted.isNotEmpty() && !cells.complete ||
            !same && attempts>=5 && lastSowFrame==null && ScreenCameraMotion.estimate(bed.frame,f,mask)!=null)){
            recovery.observe(elapsed,verified?.confidence?:cells.confidence,verified!=null && verified.complete)
            if(recovery.exhausted(elapsed))return Step.End(plan.awaitSowCheck(now,sowStarted),true)
            val observation=ActiveVision.Observation(field.bounds(),cells.confidence,obstruction,
                complete=cells.complete,detail=field.tileW>=f.h*.045,steady=same)
            return recover(f,mask,observation,now,elapsed)
        }
        if(attempts>=10 && (confirmed==0 || attempts>=12)){
            recovery.observe(elapsed,verified?.confidence?:0.0,false)
            if(!recovery.exhausted(elapsed) && !cells.complete && attempts<12)
                return recover(f,mask,ActiveVision.Observation(field.bounds(),cells.confidence,panel,
                    complete=false,steady=same),now,elapsed)
            return Step.End(plan.awaitSowCheck(now,sowStarted),true)
        }
        return Step.Again
    }

    private fun navigate(f: HarvestFrame, mask: ScanBox?, now: Long, elapsed: Long, controls: ScanBox?): Step {
        if (++navigationFrames > 40) return fail(PlotPhase.LOST, now)
        val picker = CameraPanSafety.picker(f, mask)
        val matches = if (picker == null) scan(f, mask, search.expectedDrag, confirming) else emptyList()
        val beds = if (picker == null) WheatSurvey.read(f, mask) else emptyList()
        // Use the existing landmark fit, pan verification and grass safety, but
        // never delegate an action to the wheat-only choice function.
        val reading = search.observe(f, mask, matches, beds, picker, controls) { emptyList() }
        when (reading.status) {
            WheatSearch.Status.WRONG_WAY, WheatSearch.Status.PICKER_BLOCKED -> return fail(PlotPhase.LOST, now, true)
            WheatSearch.Status.LIMIT, WheatSearch.Status.NO_MOTION -> return fail(PlotPhase.POSITION, now)
            else -> Unit
        }
        if (reading.step != WheatMapNavigator.Step.WaitForCrop) {
            if(reading.step is WheatMapNavigator.Step.Pan || reading.step is WheatMapNavigator.Step.Zoom) attempts=0
            previous = null
            lastState = null
            return Step.Navigate(reading)
        }
        val field = reading.selected?.field ?: reading.projected?.let {
            PlantingVision.measure(f, mask, it, point.wheatShape)
        }
        if (field == null || field.shape != point.wheatShape) {
            previous = null
            return if (++attempts >= 6) fail(PlotPhase.LOST, now) else Step.Navigate(reading)
        }
        if(recovering && plan.phase==PlotPhase.HARVESTING){
            val stable=previous?.stable(field)==true
            val empty=VisibleWheatVision.empty(f,field,mask)==field.tileCount
            previous=field
            confirmed=if(empty && stable)confirmed+1 else if(empty)1 else 0
            if(confirmed>=2){
                recovery.observe(elapsed,1.0,true)
                return Step.End(plan.empty(now),true)
            }
            if(++attempts>=8)return fail(PlotPhase.STORAGE,now)
            return Step.Navigate(reading)
        }
        if(plan.phase==PlotPhase.SOWING){
            val panel=SowResultEvidence.growthPanel(f)
            val cells=SowResultEvidence.cells(bareBeforeSow,f,field,mask,panel)
            val verified=sowVotes.observe(cells,field)
            val stable=previous?.stable(field)==true
            previous=field
            if(!stable)return Step.Navigate(reading)
            if(verified?.full==true){
                recovery.observe(elapsed,1.0,true)
                return Step.End(if(sowStarted>0)plan.growing(now,sowStarted) else plan.growing(now),true)
            }
            // Fresh map alignment after a pinch or a deferred visit. Do not
            // use stale screen coordinates or an old partial result.
            lock=WheatBedLock(field,f);sow=true;dragged=true;relocatedSow=true
            if(actionStarted==0L)actionStarted=elapsed
            lastSowFrame=f;attempts=0;confirmed=0
            return Step.Again
        }
        // The rotation decides what to sow, never which ripe crop to collect.
        val local = PlantingVision.inspect(f, field, mask, classify)
        val result = PlantingVision.reconcile(local, field, point.slot, matches)
        if (result != local) traceCheck?.invoke("crop_conflict", false, null, attempts)
        trace(result,field)
        val stable = previous?.stable(field) == true && lastState?.agrees(result) == true
        lastState = result
        previous = field
        if (!stable) {
            if(result.state==PlantingVision.State.UNCLEAR && attempts>=5 && !recovering)
                return recover(f,mask,ActiveVision.Observation(field.bounds(),0.0,
                    complete=result!=local || local.state!=PlantingVision.State.UNCLEAR,detail=field.tileW>=f.h*.045,
                    conflict=result!=local),now,elapsed)
            // One extra capture for a first clear observation right at the limit.
            return if (++attempts >= 6 && (!confirming || attempts > 6)) fail(PlotPhase.UNCLEAR, now)
                else Step.Navigate(reading)
        }
        recovery.observe(elapsed,1.0,true)
        when (result.state) {
            PlantingVision.State.EMPTY -> {
                // Recover a manual harvest or a process death after the drag.
                // A verified harvest yields the screen before any replant.
                if (plan.current != null) return Step.End(plan.empty(now), true)
                if (plan.phase == PlotPhase.SOWING) return Step.End(plan.awaitSowCheck(now,0),true)
                plan = plan.empty(now)
                sow = true
                bareBeforeSow=WheatBedLock(field,f)
            }
            PlantingVision.State.PLANTED, PlantingVision.State.GROWING -> {
                if (plan.phase == PlotPhase.HARVESTING) return fail(PlotPhase.STORAGE, now)
                if (plan.due > 0 && now - plan.due > 60_000) return fail(PlotPhase.CONFIRM, now)
                return Step.End(plan.growing(now), true)
            }
            PlantingVision.State.MATURE -> {
                // Fresh evidence supersedes an old timer or an interrupted harvest.
                // A new sickle lock is still required. A failed live drag is never retried here.
                plan = plan.mature(now, requireNotNull(result.score), requireNotNull(result.crop))
                sow = false
            }
            else -> return fail(PlotPhase.CONFIRM, now)
        }
        selected = field.points.indices.sortedBy { field.points[it].x }.firstOrNull {
            field.route(it).size == field.tileCount
        } ?: return fail(PlotPhase.CONFIRM, now)
        lock = WheatBedLock(field, f)
        attempts = 0
        actionStarted = elapsed
        return Step.Open(field.points[selected], sow, plan)
    }
}
