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
    private val recovery:ActiveVision.Session=ActiveVision.Session(),
    private val cameraCalibration:CameraPanCalibration=CameraPanCalibration()
) {
    sealed interface Step {
        data class Navigate(val reading: WheatSearch.Reading) : Step
        data object Again : Step
        data object Dim : Step
        data class Recover(val move:ActiveVision.Move) : Step
        data class Open(val point: OverlayPoint, val sow: Boolean, val plan: PlotPlan) : Step
        data class ChangeSeedPage(val point:OverlayPoint,val from:Int):Step
        data class Drag(val route: List<OverlayPoint>, val sow: Boolean, val checkpoint: PlotPlan, val centerRetrace:Boolean=false) : Step
        data class End(val plan: PlotPlan, val reached: Boolean, val halt: Boolean = false, val navigationFailure: WheatSearch.Reading? = null) : Step
    }

    private val template=template
    private var search = WheatSearch(template, point,cameraCalibration)
    // Only an unsent, owned navigation zoom may be replanned. The
    // production action checkpoint, rotation and sow/harvest status stay intact.
    fun zoomPreflightRejected(pinch:Pinch,reason:String):Boolean=search.preflightRejected(pinch,reason)
    private var plan = initial
    private var navigationFrames = 0
    private var previous: VisibleWheatField? = null
    private var lastState: PlantingVision.Observation? = null
    private var lock: WheatBedLock? = null
    private var selected = -1
    private var sow = false
    private var lastTool: PlantingVision.Tool? = null
    private var dragged = false
    private var sowAfterHarvest = false
    private var attempts = 0
    private var confirmed = 0
    private var actionStarted = 0L
    private var previousPage:SeedMenuPager.Page?=null
    private var pendingPage:Int?=null
    private var pageCeiling = 6
    private var pageWait=0
    private var pageArea:ScanBox?=null
    private var seedOrigin:WheatBedLock?=null
    private var reopenUsed=false
    private var clearSoil:VisibleWheatField?=null
    private var blockedMenuFrames=0
    private var bareBeforeSow:WheatBedLock?=null
    private val sowVotes=SowResultEvidence.Consensus()
    private var lastSowFrame:HarvestFrame?=null
    private var recoveringPan:Pair<WheatBedLock,ActiveVision.Move>?=null
    private var recoveryPanFrames=0
    private var relocatedSow=false
    private var topUp=false
    private var allowedVacancies:Set<Int>?=null
    private var sowStarted=initial.plantedAt
    private var recovering=false
    private var actionToolArea:ScanBox?=null
    private var actionReference:WheatBedLock?=null
    private var lastRecoveryAt=0L
    private var maturityProbe=false
    private var priorProbeCandidate=false
    private var probePanelVotes=0
    private var probeHadPanel=false
    private var dimFrames = 0

    /** Shorten only the wait for a second positive reading. The runner still
     * waits for animations after input and requests a fresh capture each time. */
    val confirming: Boolean get() = when {
        lock == null -> previous != null && (priorProbeCandidate || sowAfterHarvest ||
            plan.phase == PlotPhase.SOWING || lastState?.let { it.state != PlantingVision.State.UNCLEAR } == true)
        dragged -> confirmed == 1
        else -> lastTool != null || previousPage != null
    }

    private fun fail(why: PlotPhase, now: Long, halt: Boolean = false) =
        Step.End(if(plan.phase==PlotPhase.SOWING)plan.awaitSowCheck(now,sowStarted)
            else if(plan.phase==PlotPhase.HARVESTING)plan.awaitHarvestCheck(now)
            else plan.failed(why, now), lock != null, halt)
    private fun recheck(now:Long)=Step.End(if(plan.phase==PlotPhase.SOWING)
        plan.awaitSowCheck(now,sowStarted) else if(plan.phase==PlotPhase.HARVESTING)plan.awaitHarvestCheck(now)
        else plan.copy(phase=PlotPhase.UNCLEAR,wake=now+5_000L*(1L shl plan.failures.coerceIn(0,3)),
        failures=(plan.failures+1).coerceAtMost(3),checkedAt=now,similarity=null),lock!=null)
    private fun restartMap() {
        search=WheatSearch(template,point,cameraCalibration);lock=null;previous=null;lastState=null
        priorProbeCandidate=false;maturityProbe=false;probePanelVotes=0
        seedOrigin=null;clearSoil=null
        actionReference=null;actionToolArea=null
        lastTool=null;previousPage=null;pendingPage=null;pageArea=null
        navigationFrames=0;attempts=0
        sowVotes.clear();lastSowFrame=null;confirmed=0
    }
    private fun recover(f:HarvestFrame,mask:ScanBox?,observation:ActiveVision.Observation,now:Long,elapsed:Long,cameraBeds:List<WheatObservation> = emptyList()):Step {
        // Recompute obstacles only when recovery is actually needed; do
        // not keep old scan boxes after a picker recentered the camera.
        val fresh=scan(f,mask,null,true)
        if (CameraPanSafety.picker(f,mask)!=null || SeedMenuPager.panelVisible(f)) return recheck(now)
        // The old seed fan is only a source-frame registration mask. It
        // has already closed (verified above), so keeping it as a current
        // obstacle wrongly rules out most safe recovery paths.
        val blocked=CameraPanSafety.interactive(fresh)+listOfNotNull(observation.obstruction)
        val fit=WheatMapNavigator.readyFit(template,fresh,f,cameraBeds)
        val objects=fresh.map{it.box}+cameraBeds.map{it.box}+CameraPanSafety.mappedObstacles(template,fit,f)
        val move=recovery.choose(f,mask,observation,blocked,elapsed,objects,fit,cameraCalibration.lawn)
            ?:return if(plan.phase==PlotPhase.SOWING)Step.End(plan.awaitSowCheck(now,sowStarted),true) else recheck(now)
        recovering=true;lastRecoveryAt=elapsed
        val bed=lock
        if(move.method!=ActiveVision.Method.WAIT){actionReference=null;actionToolArea=null;pageArea=null}
        when(move.method){
            ActiveVision.Method.PAN -> {
                // Only a proved translation can carry the bed across recovery.
                recoveringPan=bed?.let{WheatBedLock(it.field,f) to move};recoveryPanFrames=0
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
                return fail(PlotPhase.UNCLEAR, now, true)
            PlantingVision.Cover.DIM -> {
                // A fade may last one or two captures. Never carry a vote
                // across it, reset a gesture, or wait indefinitely for light.
                if (++dimFrames > 2) return fail(PlotPhase.UNCLEAR, now, true)
                search.interruptView()
                previous = null
                lastState = null
                clearSoil = null
                seedOrigin = null
                lastTool = null
                previousPage = null
                confirmed = 0
                sowVotes.clear()
                lastSowFrame = null
                probePanelVotes=0;priorProbeCandidate=false
                return Step.Dim
            }
            PlantingVision.Cover.CLEAR -> Unit
        }
        recoveringPan?.let{(prior,move)->
            val a=move.path.first();val b=move.path.last()
            val delta=OverlayPoint(b.x-a.x,b.y-a.y)
            val panel=SowResultEvidence.growthPanel(f)
            val registered=PostActionView.register(prior,f,mask,SowResultEvidence.growthPanel(prior.frame),panel,delta)
            if(registered!=null){
                val field=registered.field
                val measured=PlantingVision.measure(f,mask,field.bounds(),field.shape,field)?.takeIf{field.stable(it)}
                // The full physical grid was established BEFORE the sow. A
                // cloud or reward can prevent edge re-detection after a pan;
                // re-prove translation on independent background instead of
                // treating the crop as lost. This is not a planting vote.
                val recovered=measured ?: field.takeIf{dragged && sow &&
                    it.points.all{p->VisibleWheatVision.inside(f,p,it.tileW,it.tileH,mask)}}
                if(recovered!=null){
                    lock=WheatBedLock(recovered,f);relocatedSow=plan.phase==PlotPhase.SOWING
                    recoveringPan=null;actionReference=null;pageArea=null
                    return Step.Again
                }
            }
            // One fresh capture can catch a still-coasting camera. Never
            // dispatch another gesture from an unregistered view.
            if(++recoveryPanFrames<2)return Step.Again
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
        if(dragged)return if(sow)verifySow(f,mask,now,elapsed,completedAt,bed)
            else continueAfterHarvest(f,mask,now,elapsed,completedAt,bed)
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
        val currentPage=measuredPage ?: if(clear && sow)SeedMenuPager.onBed(f,field,selected,mask) else null
        val recovered=if(sow && currentPage==null)seedOrigin?.let{SeedMenuPager.reacquire(it,f,selected,mask)} else null
        val pickerField=recovered?.first ?: if(measuredPage!=null)requireNotNull(measured) else field
        val pager=currentPage ?: recovered?.second
        if(sow && pager!=null){pageArea=pager.area}
        val toolArea = pager?.area ?: if(sow && !dragged)pageArea else sickle?.let { ScanBox(it.point.x-field.tileW,it.point.y-field.tileH*2,
            field.tileW*3,field.tileH*5) }
        val translatedPicker=sow && !dragged && pager!=null && shift!=null &&
            ScreenCameraMotion.translatedOutsideTool(bed.frame,f,mask,pager.area,shift,
                (field.tileW/12).coerceIn(2,8))
        val same = recovered!=null || clear && (translatedPicker || sameGeometry || measured==null && ScreenCameraMotion.stationary(bed.frame,f,mask) ||
            toolArea!=null && (sow || measured==null) && ScreenCameraMotion.stationaryOutsideTool(bed.frame,f,mask,toolArea,
                if(sow)(field.tileW/7).coerceIn(3,12) else (field.tileW/12).coerceIn(2,8),
                minimumQuadrants=if(sow)2 else 3))
        if(maturityProbe && !sow){
            val panel=SowResultEvidence.growthPanel(f)
            if(panel!=null && sickle==null){
                val registered=PostActionView.register(bed,f,mask,null,panel)
                val observed=registered?.field?:field
                val q=observed.points.getOrNull(selected)
                // Timer belongs to the actually selected plant, not just
                // any blue UI elsewhere. Never tap its premium control.
                val outlined=q!=null && VisibleWheatVision.inside(f,q,observed.tileW+8,observed.tileH+8,mask) &&
                    SeedMenuPager.compressedOutline(f,q,
                        (observed.tileW*1.08).toInt(),(observed.tileH*1.12).toInt())
                val verifiedTimer=(same || registered!=null) && (outlined || !probeHadPanel)
                probePanelVotes=if(verifiedTimer)probePanelVotes+1 else 0
                traceCheck?.invoke("maturity_timer",verifiedTimer,null,probePanelVotes)
                if(probePanelVotes>=2){
                    recovery.observe(elapsed,1.0,true)
                    return Step.End(plan.growing(now),true)
                }
                if(++attempts>=8)return recheck(now)
                return Step.Again
            }
            probePanelVotes=0
        }
        val unregisteredMenu = sow && pager==null && SeedMenuPager.panelVisible(f)
        val tool = when {
            !same -> null
            // Page two can return to the compact, unpaged seed fan.
            // Missing outlines on a still-visible pager never count as that transition.
            sow && (pager?.page==1 || pager==null && (pageArea==null || pendingPage==2) &&
                !unregisteredMenu) -> PlantingVision.seed(f,pickerField,selected,mask,plan.crop,pager,classify)
            sow -> null
            else -> sickle
        }
        // Every automatic crop is on the first native seed page. If another
        // page is positively verified, tap the real back arrow only after two
        // matching frames and re-observe the page before any further gesture.
        if(sow) {
            if(same && pager!=null && seedOrigin==null)seedOrigin=bed
            if(recovered!=null)traceCheck?.invoke("seed_recenter",true,pager?.page,attempts)
            val waiting=pendingPage
            if(waiting!=null) {
                val changed=same && (pager!=null && pager.page==waiting-1 ||
                    waiting==2 && tool!=null)
                if(!changed) {
                    lastTool=null;previousPage=null
                    if(++pageWait>=7)return recheck(now)
                    return Step.Again
                }
                if (pager==null) pageArea=null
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
        // A tap during harvest rewards can be consumed without opening
        // anything. Retry only the *open*, once, after two measured bare
        // views of the same bed. Never repeat a drag or advance the plan.
        val waitingForSoil = sowAfterHarvest && sow && !topUp && !reopenUsed && pageArea==null && tool==null
        if (waitingForSoil) {
            val bare = measured?.takeIf { attempts>=2 && shift==null && bed.field.stable(it) &&
                PlantingVision.canReopen(f,it,selected,mask) && SowResultEvidence.growthPanel(f)==null &&
                !unregisteredMenu && CameraPanSafety.picker(f,mask)==null }
            if (bare!=null && clearSoil?.stable(bare)==true) {
                reopenUsed=true
                clearSoil=null
                traceCheck?.invoke("reopen_after_rewards",true,null,attempts)
                return openNextSeed(f,mask,bare,null,elapsed) ?: recheck(now)
            }
            clearSoil=bare
        } else clearSoil=null
        val prior = lastTool
        lastTool = tool
        val actionField=if(sow && pager!=null)pickerField else field
        val steady = previous?.stable(actionField) == true
        previous = actionField
        // The game auto-recenters when a native seed picker opens. Once the
        // actual page, selected soil and independent camera evidence agree,
        // register the CURRENT tool frame as the next reference. Otherwise a
        // wide translucent picker repeatedly corrupts matching against the
        // old closed-menu frame, discarding a correctly recognized seed.
        // Keep both-frame tool confirmation; this does not authorize a drag.
        if(sow && same && pager?.page==1) {
            lock=WheatBedLock(actionField,f)
            // Reward sprites can obscure the initial post-harvest frame.
            // Use the fresh, verified seed-picker view as a baseline instead
            // of pretending that an obscured plot was observed bare.
            if(bareBeforeSow==null && sowAfterHarvest)bareBeforeSow=lock
            traceCheck?.invoke("seed_picker_registered",true,pager.page,attempts)
        }
        if(sow) {
            traceCheck?.invoke("seed_geometry",same,pager?.page,attempts)
            traceCheck?.invoke("seed_icon",tool!=null,pager?.page,attempts)
        }
        traceCheck?.invoke(if(sow)"seed_check" else "sickle_check",tool!=null&&steady,pager?.page,attempts)
        if (tool == null || prior == null || !steady ||
            abs(tool.point.x - prior.point.x) + abs(tool.point.y - prior.point.y) > maxOf(5, f.h / 72)) {
            // Allow a bounded grace period for the last XP sprites to fade.
            val limit = if (waitingForSoil && elapsed-actionStarted < 4_000) 12 else 8
            if (++attempts >= limit && (tool == null || attempts > limit)) {
                // An unconfirmed seed is not evidence of zero stock. Let
                // other plots run and reopen on a fresh visit.
                return if(sow || maturityProbe)recheck(now) else fail(PlotPhase.CONFIRM,now)
            }
            return Step.Again
        }
        if(maturityProbe && !sow)recovery.observe(elapsed,1.0,true)
        val vacancies=allowedVacancies
        val centerRetrace=vacancies==null && actionField.shape==WheatFieldShape.T4
        val path = if(sow && vacancies!=null)ActiveVision.vacancyRoute(actionField,vacancies,selected)
            else if(centerRetrace)actionField.harvestRoute(selected)
            else actionField.route(selected)
        if(path.isEmpty() || (!centerRetrace && path.distinct().size!=path.size) ||
            (vacancies==null && path.distinct().size!=actionField.tileCount))return fail(PlotPhase.CONFIRM,now)
        plan = plan.copy(phase = if (sow) PlotPhase.SOWING else PlotPhase.HARVESTING, checkedAt = now)
        dragged = true
        seedOrigin=null
        sowVotes.clear();lastSowFrame=null;confirmed=0
        attempts = 0
        previous = null
        lock = WheatBedLock(actionField, f)
        actionToolArea=toolArea
        actionReference=lock
        return Step.Drag(listOf(tool.point) + path, sow, plan,centerRetrace)
    }

    private fun verifySow(f:HarvestFrame,mask:ScanBox?,now:Long,elapsed:Long,completedAt:Long,bed:WheatBedLock):Step {
        if(completedAt>0)sowStarted=completedAt
        val panel=SowResultEvidence.growthPanel(f)
        val reg=PostActionView.register(actionReference?:bed,f,mask,actionToolArea?:pageArea,panel)
        val field=reg?.field?:bed.field
        val regions=listOfNotNull(mask,pageArea,field.bounds(),panel)
        val background=reg!=null || lastSowFrame?.let{
            ScreenCameraMotion.stationaryOutsideRegions(it,f,regions,0,minimumQuadrants=2)}==true
        val fullGeometry=if(!background && panel==null && field.points.all{
            VisibleWheatVision.inside(f,it,field.tileW,field.tileH,mask) && WheatSurvey.shoots(f,it,field.tileW,field.tileH)}) {
            PlantingVision.measure(f,mask,field.bounds(),field.shape,field)?.let{field.stable(it)}==true
        }else false
        val same=(background || fullGeometry || relocatedSow && ScreenCameraMotion.stationary(bed.frame,f,mask)) &&
            (completedAt>0 || sowStarted>0 || relocatedSow)
        if(reg!=null && !bed.field.stable(field)){
            // Preserve the pre-drag reference until an intentional recovery
            // gesture. The game can finish a recenter in multiple frames.
            // Only a materially new footprint resets previous votes.
            lock=WheatBedLock(field,f);sowVotes.clear();confirmed=0
            pageArea=null
        }
        val cells=if(same)SowResultEvidence.cells(bareBeforeSow,f,field,mask,panel)
            else SowResultEvidence.Cells(emptySet(),emptySet(),field.tileCount)
        val verified=if(same)sowVotes.observe(cells,field) else {sowVotes.clear();null}
        confirmed=if(cells.full || same && cells.bare.isEmpty() && cells.planted.size>=field.tileCount-2)1 else 0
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
            pageArea=null;lock=WheatBedLock(field,f);seedOrigin=lock;sowVotes.clear();confirmed=0
            return Step.Open(field.points[selected],true,plan)
        }
        val selectedObstruction=if(panel==null && !cells.complete && attempts>=1)
            SowResultEvidence.selectedObstruction(f,field,mask,cells) else null
        // A progress bar below the field is not an occlusion of the field.
        val obstruction=panel?.takeIf{it.overlaps(field.bounds())}?:selectedObstruction
        ++attempts
        if(obstruction==null && same && cells.bare.isEmpty() && cells.planted.size>=field.tileCount-2 &&
            attempts<3)return Step.Again
        if(attempts>=2 && (obstruction!=null || !field.bounds().fits(f.w,f.h) ||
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

    /** The user authorizes assuming a completed, full mathematical route
     * harvested the plot. Do not wait for the floating crop/XP rewards or
     * for all-soil votes. A cancelled gesture never closes the crop.
     * Camera registration is still required before any new tap. */
    private fun continueAfterHarvest(f:HarvestFrame,mask:ScanBox?,now:Long,elapsed:Long,completedAt:Long,bed:WheatBedLock):Step {
        if(completedAt<=0L)return if(++attempts>=3)Step.End(plan.awaitHarvestCheck(now),true) else Step.Again
        plan=plan.empty(now).timed(false,elapsed-actionStarted)
        traceCheck?.invoke("harvest_route_completed",true,null,bed.field.tileCount)
        if(!plan.active)return Step.End(plan,true)
        sow=true;dragged=false;sowAfterHarvest=true;maturityProbe=false;priorProbeCandidate=false
        recovery.nextAction();recovering=false;recoveringPan=null;relocatedSow=false
        attempts=0;confirmed=0;previous=null;lastState=null;lastTool=null;previousPage=null
        pendingPage=null;pageArea=null;pageWait=0;pageCeiling=6;topUp=false;allowedVacancies=null
        sowStarted=0;bareBeforeSow=null;sowVotes.clear();lastSowFrame=null
        val panel=SowResultEvidence.growthPanel(f)
        val reg=PostActionView.register(actionReference?:bed,f,mask,actionToolArea,panel)
        // Independent geometric remeasurement is also acceptable if the
        // field remains in the same place. No test of empty/harvested cells.
        val field=reg?.field?:PlantingVision.measure(f,mask,bed.field.bounds(),bed.field.shape,bed.field)
            ?.takeIf{bed.field.sameFootprint(it) &&
                abs(it.tileW-bed.field.tileW)<=bed.field.tileW/6 &&
                it.points.zip(bed.field.points).all{(a,b)->abs(a.x-b.x)+abs(a.y-b.y)<=bed.field.tileW/4}}
        actionReference=null;actionToolArea=null
        return if(field!=null)openNextSeed(f,mask,field,panel,elapsed)
            ?:run{restartMap();Step.Again}
        else {restartMap();Step.Again}
    }

    private fun openNextSeed(f:HarvestFrame,mask:ScanBox?,field:VisibleWheatField,panel:ScanBox?,elapsed:Long):Step.Open? {
        if(!field.points.all{VisibleWheatVision.inside(f,it,field.tileW,field.tileH,mask)})return null
        // Prefer the normal leftmost eligible route start; never tap the
        // growth panel/premium button or a floating app control.
        val starts=if (reopenUsed) listOf(selected) else field.points.indices.sortedBy{field.points[it].x}
        selected=starts.firstOrNull{i->
            val p=field.points[i]
            field.harvestRoute(i).distinct().size==field.tileCount &&
                panel?.overlaps(ScanBox(p.x-8,p.y-8,17,17))!=true
        }?:return null
        lock=WheatBedLock(field,f)
        seedOrigin=lock
        actionStarted=elapsed;attempts=0;lastTool=null;previous=null
        return Step.Open(field.points[selected],true,plan)
    }

    private fun navigate(f: HarvestFrame, mask: ScanBox?, now: Long, elapsed: Long, controls: ScanBox?): Step {
        if (++navigationFrames > 40) return fail(PlotPhase.LOST, now)
        val picker = CameraPanSafety.picker(f, mask)
        if (picker==null && SeedMenuPager.panelVisible(f)) {
            search.interruptView()
            previous=null;lastState=null;priorProbeCandidate=false
            return if (++blockedMenuFrames>=3) fail(PlotPhase.UNCLEAR,now,true) else Step.Again
        }
        blockedMenuFrames=0
        val checking = if (picker == null) search.checkRecovery(f,controls) else null
        val matches = if (picker == null && checking == null) scan(f, mask, search.expectedDrag, confirming) else emptyList()
        val reading = checking ?: search.observe(f,mask,matches,picker=picker,controls=controls,
            reference=previous.takeIf { confirming }) { emptyList() }
        val beds = reading.beds
        when (reading.status) {
            WheatSearch.Status.WRONG_WAY, WheatSearch.Status.PICKER_BLOCKED -> return fail(PlotPhase.LOST, now, true).copy(navigationFailure=reading)
            WheatSearch.Status.LIMIT, WheatSearch.Status.NO_GRASS, WheatSearch.Status.NO_MOTION -> return fail(PlotPhase.POSITION, now).copy(navigationFailure=reading)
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
        if (field == null || !point.acceptsShape(field.shape)) {
            previous = null
            return if (++attempts >= 6) {
                recovery.observe(elapsed,0.0,false)
                if(!recovery.exhausted(elapsed) && reading.projected!=null)
                    recover(f,mask,ActiveVision.Observation(reading.projected,0.0,complete=false),now,elapsed,beds)
                else recheck(now)
            } else Step.Navigate(reading)
        }
        if(sowAfterHarvest && plan.phase==PlotPhase.EMPTY){
            // A camera change after the harvest requires re-localization,
            // not another maturity or all-bare classifier pass.
            if(previous?.stable(field)!=true){previous=field;return Step.Navigate(reading)}
            return openNextSeed(f,mask,field,SowResultEvidence.growthPanel(f),elapsed)?:recheck(now)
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
            if(++attempts>=8)return Step.End(plan.awaitHarvestCheck(now),true)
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
        val geometryStable=previous?.stable(field)==true
        val stable = geometryStable && lastState?.agrees(result) == true
        val maybeMature=result.state!=PlantingVision.State.EMPTY && result.state!=PlantingVision.State.MATURE &&
            (result.state==PlantingVision.State.UNCLEAR || reading.selected?.tiles?.any{it==WheatTile.RIPE}==true ||
                plan.due>0L && now>=plan.due ||
                plan.due==0L && result.state==PlantingVision.State.GROWING)
        val occupied=result==local && maybeMature && field.points.all{p->
            VisibleWheatVision.inside(f,p,field.tileW,field.tileH,mask) &&
                !PlantVision.isSoil(f,p,field.tileW,field.tileH) &&
                (WheatSurvey.occupied(f,p,field.tileW,field.tileH) || PlantingVision.foliage(f,p,field.tileW,field.tileH))
        }
        val probeNow=geometryStable && priorProbeCandidate && occupied
        priorProbeCandidate=occupied
        lastState = result
        previous = field
        if(probeNow){
            val panel=SowResultEvidence.growthPanel(f)
            // Prefer a visibly ripe-looking tile, still requiring live
            // sickle proof on two later frames before any harvest drag.
            selected=field.points.indices.sortedWith(compareBy<Int>{
                reading.selected?.tiles?.getOrNull(it)!=WheatTile.RIPE
            }.thenBy{field.points[it].x}).firstOrNull{i->
                val p=field.points[i]
                field.harvestRoute(i).distinct().size==field.tileCount &&
                    panel?.overlaps(ScanBox(p.x-8,p.y-8,17,17))!=true
            }?:return recheck(now)
            maturityProbe=true;sow=false;lock=WheatBedLock(field,f)
            attempts=0;actionStarted=elapsed;lastTool=null;probePanelVotes=0;probeHadPanel=panel!=null
            traceCheck?.invoke("maturity_probe",true,null,selected)
            return Step.Open(field.points[selected],false,plan)
        }
        if (!stable) {
            if(result.state==PlantingVision.State.UNCLEAR && attempts>=(if(recovering)2 else 5) && !recovery.exhausted(elapsed) &&
                (!recovering || elapsed-lastRecoveryAt>=1_000)){
                recovery.observe(elapsed,0.0,false)
                // A measured full footprint and uncertain crop are DIFFERENT
                // problems. Zooming out a visible but unreadable crop makes
                // its fruit smaller. Keep the physical completeness test
                // independent from class confidence; prefer detail recovery.
                val complete=field.points.all{VisibleWheatVision.inside(f,it,field.tileW,field.tileH,mask)}
                return recover(f,mask,ActiveVision.Observation(field.bounds(),0.0,
                    complete=complete,detail=field.tileW>=f.h*.045 && (!complete || local.state!=PlantingVision.State.UNCLEAR),
                    conflict=result!=local),now,elapsed,beds)
            }
            // One extra capture for a first clear observation right at the limit.
            return if (++attempts >= 6 && (!confirming || attempts > 6)) fail(PlotPhase.UNCLEAR, now)
                else Step.Navigate(if (confirming) reading.copy(status=WheatSearch.Status.VERIFY_BED) else reading)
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
                if(occupied)return Step.Navigate(reading)
                if (plan.phase == PlotPhase.HARVESTING) return Step.End(plan.awaitHarvestCheck(now),true)
                if (plan.due > 0 && now - plan.due > 60_000) return fail(PlotPhase.CONFIRM, now)
                return Step.End(plan.growing(now), true)
            }
            PlantingVision.State.MATURE -> {
                // Fresh evidence supersedes an old timer or an interrupted harvest.
                // A new sickle lock is still required. A failed live drag is never retried here.
                plan = plan.mature(now, requireNotNull(result.score), requireNotNull(result.crop))
                sow = false
            }
            else -> return recheck(now)
        }
        selected = field.points.indices.sortedBy { field.points[it].x }.firstOrNull {
            field.harvestRoute(it).distinct().size == field.tileCount
        } ?: return fail(PlotPhase.CONFIRM, now)
        lock = WheatBedLock(field, f)
        if(sow)seedOrigin=lock
        attempts = 0
        actionStarted = elapsed
        return Step.Open(field.points[selected], sow, plan)
    }
}
