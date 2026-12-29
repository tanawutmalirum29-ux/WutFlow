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
    private val traceCheck:((String,Boolean,Int?,Int)->Unit)?=null
) {
    sealed interface Step {
        data class Navigate(val reading: WheatSearch.Reading) : Step
        data object Again : Step
        data object Dim : Step
        data class Open(val point: OverlayPoint, val sow: Boolean, val plan: PlotPlan) : Step
        data class ChangeSeedPage(val point:OverlayPoint,val from:Int):Step
        data class Drag(val route: List<OverlayPoint>, val sow: Boolean, val checkpoint: PlotPlan) : Step
        data class End(val plan: PlotPlan, val reached: Boolean, val halt: Boolean = false) : Step
    }

    private val search = WheatSearch(template, point)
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
    private var recognizedSeedMenu=false
    private var bareBeforeSow:WheatBedLock?=null
    private var lastSowCells=emptySet<Int>()
    private var lastSowFrame:HarvestFrame?=null
    private var dimFrames = 0

    /** Shorten only the wait for a second positive reading. The runner still
     * waits for animations after input and requests a fresh capture each time. */
    val confirming: Boolean get() = when {
        lock == null -> previous != null && lastState != null && lastState?.state != PlantingVision.State.UNCLEAR
        dragged -> confirmed == 1
        else -> lastTool != null || previousPage != null
    }

    private fun fail(why: PlotPhase, now: Long, halt: Boolean = false) =
        Step.End(plan.failed(why, now), lock != null, halt)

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
                lastSowCells = emptySet()
                lastSowFrame = null
                return Step.Dim
            }
            PlantingVision.Cover.CLEAR -> Unit
        }
        val bed = lock
        if (bed == null) return navigate(f, mask, now, elapsed, controls)
        // The game opens a growing-crop progress panel at the final tile.
        // The seed menu has disappeared, and even a full successful sow can
        // have an obscured tile. Verify real before/after changes instead of
        // requiring every cell to match the older green-wheat-only pattern.
        if(dragged && sow) {
            val baseline=bareBeforeSow
            val panel=SowResultEvidence.growthPanel(f)
            val field=bed.field
            val regions=listOfNotNull(mask,pageArea,field.bounds(),panel)
            // Independent stable background outside both native overlays and
            // the newly changed crop. If the camera really moved, do not
            // transplant the locked geometry; defer to a fresh map visit.
            val background=ScreenCameraMotion.stationaryOutsideRegions(bed.frame,f,regions,0,minimumQuadrants=2) ||
                lastSowFrame?.let{ScreenCameraMotion.stationaryOutsideRegions(it,f,regions,0,minimumQuadrants=2)}==true
            // Keep the original strict, independent whole-footprint proof
            // when every tile is visible (e.g. a low-texture surrounding
            // scene). A partial/obscured result must use background proof.
            val fullGeometry=if(!background && panel==null &&
                field.points.all{VisibleWheatVision.inside(f,it,field.tileW,field.tileH,mask) &&
                    WheatSurvey.shoots(f,it,field.tileW,field.tileH)}) {
                val measured=PlantingVision.measure(f,mask,field.bounds(),field.shape,field)
                measured!=null && field.sameFootprint(measured) &&
                    abs(measured.tileW-field.tileW)<=field.tileW/10 &&
                    field.points.zip(measured.points).all{(a,b)->
                        abs(a.x-b.x)+abs(a.y-b.y)<=field.tileW/4
                    }
            }else false
            val same=completedAt>0 && baseline!=null && (background || fullGeometry)
            val changed=if(same)SowResultEvidence.changed(requireNotNull(baseline),f,field,mask,panel) else emptySet()
            val positive=changed.size>=2
            confirmed=if(positive && (changed intersect lastSowCells).size>=2 &&
                previous?.stable(field)==true) confirmed+1 else if(positive)1 else 0
            lastSowCells=changed;lastSowFrame=if(positive)f else null;previous=field
            traceCheck?.invoke("verify_sow",positive,null,changed.size)
            if(confirmed>=2)return Step.End(plan.growing(now,completedAt).timed(true,elapsed-actionStarted),true)
            // A completed gesture without sufficient result pixels is not
            // a wrong seed. Keep this slot active for a fresh later visit;
            // do not immediately try another gesture or claim all planted.
            if (++attempts >= 10 && (confirmed == 0 || attempts >= 12))
                return Step.End(plan.awaitSowCheck(now,completedAt),true)
            return Step.Again
        }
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
        if(sow && pager!=null){pageArea=pager.area;recognizedSeedMenu=true}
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
                val next = if (sow) plan.growing(now, completedAt) else plan.empty(now)
                return Step.End(next.timed(sow, elapsed - actionStarted), true)
            }
            // A reward animation can cover the bed until the last allowed
            // observation. If real bare soil becomes positive at that point,
            // reserve at least one more fresh frame. Do not advance on one
            // reading or ever issue an extra harvest gesture here.
            if (++attempts >= 10 && (confirmed==0 || attempts>=12))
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
                    if(++pageWait>=7)return fail(PlotPhase.SEEDS,now)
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
                if (pager.page > pageCeiling) return fail(PlotPhase.SEEDS, now)
                if (steadyPage) {
                    pageCeiling = pager.page - 1
                    pendingPage=pager.page;pageWait=0;previousPage=null
                    // Anchor the next observation to the current camera; the
                    // picker remains open, so no new plot selection is made.
                    return Step.ChangeSeedPage(pager.back,pager.page)
                }
                if (++attempts >= 8) return fail(PlotPhase.UNCLEAR, now)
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
            if (++attempts >= 8 && (tool == null || attempts > 8)) return fail(if (sow && recognizedSeedMenu) PlotPhase.UNCLEAR
                else if(sow) PlotPhase.SEEDS else PlotPhase.CONFIRM, now)
            return Step.Again
        }
        val path = actionField.route(selected)
        if (path.size != actionField.tileCount || path.distinct().size != path.size) return fail(PlotPhase.CONFIRM, now)
        plan = plan.copy(phase = if (sow) PlotPhase.SOWING else PlotPhase.HARVESTING, checkedAt = now)
        dragged = true
        attempts = 0
        previous = null
        lock = WheatBedLock(actionField, f)
        return Step.Drag(listOf(tool.point) + path, sow, plan)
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
        // The rotation decides what to sow, never which ripe crop to collect.
        val local = PlantingVision.inspect(f, field, mask, classify)
        val result = PlantingVision.reconcile(local, field, point.slot, matches)
        if (result != local) traceCheck?.invoke("crop_conflict", false, null, attempts)
        trace(result,field)
        val stable = previous?.stable(field) == true && lastState?.agrees(result) == true
        lastState = result
        previous = field
        if (!stable) {
            // One extra capture for a first clear observation right at the limit.
            return if (++attempts >= 6 && (!confirming || attempts > 6)) fail(PlotPhase.UNCLEAR, now)
                else Step.Navigate(reading)
        }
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
