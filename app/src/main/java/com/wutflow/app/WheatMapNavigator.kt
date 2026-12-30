package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Landmarks guide the camera. Only independent live tile evidence can select a crop. */
internal object WheatMapNavigator {
    sealed class Step {
        data object Inspect:Step()
        data object WaitForCrop:Step()
        data class Found(val choice:WheatBedChoice):Step()
        data class Pan(val points:List<OverlayPoint>,val searching:Boolean=false):Step()
        data class Zoom(val pinch:Pinch):Step()
        data class Dismiss(val point:OverlayPoint):Step()
    }

    private val plot=Identity("plot.field","แปลง","Plot","crop",Place.PLOT)

    /** A measured footprint is one observation even if the crop classifier
     * also returned several windows for the soil and the plants on that bed. */
    fun landmarks(template:FarmLayoutTemplate,matches:List<ScanMatch>,beds:List<WheatObservation>):List<ScanMatch> {
        val measured=beds.mapNotNull { bed ->
            val coverage=bed.tiles.count{it!=WheatTile.UNKNOWN}/bed.field.tileCount.toDouble()
            if(coverage>=.90)ScanMatch(bed.box,plot,coverage) else null
        }
        val seen=matches.filter { m ->
            m.box.hint!=ScanHint.LAYOUT && m.score>=.85 &&
                if(m.label.category=="crop") m.box.hint==ScanHint.FIELD && m.score>=.90 &&
                    measured.none{it.box.overlapsCenter(m.box)}
                else template.points.any{!it.field && it.id==m.label.id}
        }
        return seen+measured
    }

    private fun ScanBox.overlapsCenter(other:ScanBox) =
        other.x+other.w/2 in x..right && other.y+other.h/2 in y..bottom

    fun readyFit(template:FarmLayoutTemplate,matches:List<ScanMatch>,f:HarvestFrame,
                 beds:List<WheatObservation> = emptyList(),prior:LayoutFit?=null):LayoutFit? {
        return fitObserved(template,landmarks(template,matches,beds),f,beds,prior)
    }

    fun fitObserved(template:FarmLayoutTemplate, observed:List<ScanMatch>, f:HarvestFrame,
                    beds:List<WheatObservation>, prior:LayoutFit?):LayoutFit? {
        return StandardFarmLayout.fit(template,observed,f.w,f.h,prior)
            ?.takeIf{it.stable && it.anchors>=2 && it.residual<=.20}
            ?: FarmCamera.corroborate(template,observed,beds,f)
    }

    data class Focused(val fit: LayoutFit, val bed: WheatObservation)

    /** Only directly seen landmarks can establish the camera for this
     * shortcut. A local measurement must never vote for its own projection. */
    fun focus(template: FarmLayoutTemplate, target: LayoutPoint, observed: List<ScanMatch>,
              f: HarvestFrame, mask: ScanBox?, previous: VisibleWheatField?): Focused? {
        val fixed = observed.filter { it.label.category != "crop" && it.box.hint != ScanHint.LAYOUT }
        if (fixed.size < 2 || fixed.map { it.label.id }.distinct().size < 2) return null
        val fit = fitObserved(template, fixed, f, emptyList(), null) ?: return null
        if (fit.residual > .12 || fit.scale !in maxOf(48.0,f.h*.125)..f.h*.49) return null
        val box = MappedWheatVision.projection(target,fit,f) ?: return null
        if (mask?.overlaps(box)==true || !centered(f,target,fit)) return null
        // Conflicting visual crops in the target area require a full survey.
        if (observed.any { it.label.category=="crop" && it.box.overlaps(box) && !it.box.sameObject(box) }) return null
        val field = PlantingVision.measure(f,mask,box,target.wheatShape,previous) ?: return null
        if (previous!=null && !previous.stable(field) || distance(field,target,fit)==null) return null
        val bed = WheatSurvey.verifyLocal(f,mask,field) ?: return null
        return Focused(fit,bed).takeIf { WheatTile.UNKNOWN !in bed.tiles }
    }

    internal fun centered(f: HarvestFrame, target: LayoutPoint, fit: LayoutFit): Boolean {
        val x=fit.x(target);val y=fit.y(target)
        val halfW=target.w*fit.scale/2;val halfH=target.h*fit.scale/2
        return x-halfW>=f.w*.12 && x+halfW<=f.w*.88 && y-halfH>=f.h*.14 && y+halfH<=f.h*.82 &&
            abs(f.w*.5-x)<=f.w*.16 && abs(f.h*.48-y)<=f.h*.17
    }

    private fun distance(field:VisibleWheatField,target:LayoutPoint,fit:LayoutFit):Double? {
        if(!target.acceptsShape(field.shape))return null
        val b=field.bounds()
        val d=hypot(b.x+b.w*.5-fit.x(target),b.y+b.h*.5-fit.y(target))/fit.scale
        return d.takeIf{it<=.40 && b.w/(target.w*fit.scale) in .65..1.55 &&
            b.h/(target.h*fit.scale) in .60..1.65}
    }

    fun targetBed(beds:List<WheatObservation>,target:LayoutPoint,fit:LayoutFit?):WheatObservation? {
        if(fit==null || !fit.stable || fit.anchors<2 || fit.residual>.20)return null
        val ranked=beds.mapNotNull { bed -> distance(bed.field,target,fit)?.let{bed to it} }.sortedBy{it.second}
        return ranked.firstOrNull()?.takeIf{ranked.size==1 || ranked[1].second-it.second>.18}?.first
    }

    fun decide(f:HarvestFrame,mask:ScanBox?,target:LayoutPoint,fit:LayoutFit?,
               choices:List<WheatBedChoice>,matches:List<ScanMatch>,beds:List<WheatObservation> = emptyList(),
               avoid:List<ScanBox> = emptyList(),sceneObstacles:List<ScanBox> = emptyList(),
               calibration:CameraPanCalibration?=null):Step {
        if(fit==null || !fit.stable || fit.anchors<2 || fit.residual>.20)return Step.Inspect
        val x=fit.x(target);val y=fit.y(target)
        val visible=centered(f,target,fit)
        val dx=f.w*.5-x;val dy=f.h*.48-y
        // Recenter edge beds before opening the game tool, even when all tiles
        // were detected. Keep the crop picker and the route away from the HUD.
        if(!visible && abs(dx)+abs(dy)>=f.h*.07) {
            val obstacles=matches.map{it.box}+beds.map{it.box}+choices.map{it.field.bounds()}+sceneObstacles
            return cameraDrag(f,mask,obstacles,avoid,matches,beds,dx,dy,
                calibration?.gain?:CameraPanCalibration.FIRST_GAIN,if(calibration!=null).34 else .20)?.let{Step.Pan(it)} ?: Step.Inspect
        }
        if(!visible)return Step.Inspect
        if(beds.isNotEmpty()){
            val candidate=targetBed(beds,target,fit)
            return candidate?.choice?.takeIf{it in choices}?.let{Step.Found(it)} ?: Step.WaitForCrop
        }
        val ranked=choices.mapNotNull{choice-> distance(choice.field,target,fit)?.let{choice to it} }.sortedBy{it.second}
        return if(ranked.isNotEmpty() && (ranked.size==1 || ranked[1].second-ranked[0].second>.18))
            Step.Found(ranked.first().first) else Step.WaitForCrop
    }

    /** Once a map-confirmed bed has repeatedly been unreadable, tighten the
     * normal centering tolerance instead of inspecting the identical edge
     * view until LOST. It is still only camera navigation, never plot identity. */
    fun recenterUnreadable(f:HarvestFrame,mask:ScanBox?,target:LayoutPoint,fit:LayoutFit?,
                           matches:List<ScanMatch>,beds:List<WheatObservation>,avoid:List<ScanBox>,
                           obstacles:List<ScanBox>,calibration:CameraPanCalibration?=null):Step.Pan? {
        if(fit==null || !fit.stable || fit.anchors<2 || fit.residual>.20)return null
        val dx=f.w*.5-fit.x(target);val dy=f.h*.48-fit.y(target)
        if(abs(dx)<f.w*.075 && abs(dy)<f.h*.075)return null
        return cameraDrag(f,mask,matches.map{it.box}+beds.map{it.box}+obstacles,
            avoid,matches,beds,dx,dy,calibration?.gain?:CameraPanCalibration.FIRST_GAIN)?.let{Step.Pan(it)}
    }

    /** A single landmark may suggest which part of the farm to reveal, never a
     * field number. Small search movements require visual farm evidence. */
    fun explore(f:HarvestFrame,mask:ScanBox?,template:FarmLayoutTemplate,target:LayoutPoint,
                matches:List<ScanMatch>,beds:List<WheatObservation>,attempt:Int,avoid:List<ScanBox> = emptyList(),
                calibration:CameraPanCalibration?=null):Step {
        val seen=landmarks(template,matches,beds)
        if(attempt !in 0..3 || seen.isEmpty())return Step.Inspect
        val hint=FarmCamera.bearing(template,seen,f) ?: return Step.Inspect
        val goal=CameraGoal.of(f,target,hint)
        // Attempt number limits travel. It never changes the bearing.
        if (hypot(goal.dx,goal.dy) < f.h*.115) return Step.Inspect
        val obstacles=matches.map{it.box}+beds.map{it.box}
        return cameraDrag(f,mask,obstacles,avoid,matches,beds,-goal.dx,-goal.dy,
            calibration?.gain?:CameraPanCalibration.FIRST_GAIN,if(calibration==null).20 else if(hint.anchors>=2).30 else .24)?.let{Step.Pan(it,true)} ?: Step.Inspect
    }

    /** Prefer verified grass; use real textured road if no grass origin exists.
     * Long drags only; do not start or cross interactive UI.
     * Motion verification in WheatSearch remains mandatory after every pan. */
    internal fun cameraDrag(f:HarvestFrame,mask:ScanBox?,preferredObstacles:List<ScanBox>,
                           avoid:List<ScanBox>,matches:List<ScanMatch>,beds:List<WheatObservation>,
                           dx:Double,dy:Double,gain:Double=CameraPanCalibration.FIRST_GAIN,reach:Double=.20):List<OverlayPoint>? {
        if(PlantingVision.covered(f))return null
        val interactive=CameraPanSafety.interactive(matches)+listOfNotNull(SowResultEvidence.growthPanel(f))
        // Existing WheatSearch closes a verified seed picker before navigation.
        // A visible ripe-tool picker must also block a drag.
        if(beds.any{WheatSickleFingerprint.find(f,it.field)!=null})return null
        // A long diagonal can move most of the shared texture off-screen.
        // Before extending past the original drag, use the verifier's current
        // texture lattice to find the longest leg that retains evidence.
        // Still require independent motion in the next fresh frame.
        val proposed=CameraPanCalibration.command(dx,dy,f.w,f.h,gain,reach)
        val normal=CameraPanCalibration.command(dx,dy,f.w,f.h,gain,.12)
        val overlap=if(proposed!=normal)ScreenCameraMotion.panOverlap(f,mask) else null
        val upperGain=maxOf(1.24,gain)
        val base=if(overlap==null)proposed else
            CameraPanCalibration.evidenceBounded(proposed,normal,upperGain,overlap)
        // Move as far toward the measured goal as safe visible endpoints
        // allow, compensating for actual drag-to-camera displacement.
        val lawn = CameraLawn(f, preferredObstacles + avoid + interactive + listOfNotNull(mask))
        for(useTerrain in listOf(false,true)) for(length in listOf(1.0,.72,.50)){
                val delta=OverlayPoint((base.x*length).roundToInt(),(base.y*length).roundToInt())
                val mx=delta.x;val my=delta.y
                if(hypot(mx.toDouble(),my.toDouble())<maxOf(12.0,f.h*.03))continue
                for(start in CameraPanSafety.cameraPoints(f)){
                    val px=start.x;val py=start.y
                    if (!(if(useTerrain)lawn.clearTerrain(px,py) else lawn.clear(px,py))) continue
                    val q=OverlayPoint(px+mx,py+my)
                    if(q.x !in (f.w*.12).toInt()..(f.w*.88).toInt()||q.y !in (f.h*.14).toInt()..(f.h*.82).toInt())continue
                    val path=ScanBox(minOf(px,q.x)-5,minOf(py,q.y)-5,abs(mx)+11,abs(my)+11)
                    if(mask?.overlaps(path)==true || interactive.any{it.overlaps(path)})continue
                    val r=maxOf(5,f.h/36)
                    val startBox=ScanBox(px-r,py-r,r*2+1,r*2+1)
                    if(avoid.any{it.overlaps(startBox)} || interactive.any{it.overlaps(startBox)})continue
                    return listOf(start,q)
                }
        }
        return null
    }
}
