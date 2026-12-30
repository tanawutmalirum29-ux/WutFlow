package com.wutflow.app

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Diagnostic evidence only. Never updates the signed layout, training bank,
 * planting queue or shop. One slot is evaluated at a time using fresh pixels. */
internal class LayoutAudit(private val template:FarmLayoutTemplate,private val appVersion:String,
    private val aiVersion:String?,private val calibration:CameraPanCalibration,
    private val scan:(HarvestFrame,ScanBox?)->List<ScanMatch>,
    private val classify:(HarvestFrame,List<ScanBox>)->List<Prediction>,
    private val reportView:(JSONObject)->Unit={}) {
    enum class Pass { OVERVIEW, DETAIL }
    enum class Status { FOUND, VISIBLE_NOT_RECOGNIZED, VISUAL_UNREGISTERED, UNLOCATED, SAME_VIEW, NOT_CHECKED, INTERRUPTED }
    sealed interface Step {
        data class Again(val status:String):Step
        data class Pan(val path:List<OverlayPoint>,val before:HarvestFrame):Step
        data class Zoom(val pinch:Pinch,val before:HarvestFrame,val scale:Double?):Step
        data class Finish(val reason:String):Step
    }
    data class Prediction(val box:ScanBox,val topId:String?,val topScore:Double?,
                          val acceptedId:String?,val acceptedScore:Double?)
    data class Evidence(val label:String,val score:Double?,val box:ScanBox,val tiles:List<WheatTile> = emptyList(),
                        val prediction:Prediction?=null,val outline:AuditPlotOutline.Reading?=null) {
        fun agrees(other:Evidence)=label==other.label && box.iou(other.box)>=.72
    }
    internal data class Pose(val scale:Double,val x:Double,val y:Double,val anchors:Int,
                             val frameWidth:Int=0,val frameHeight:Int=0,val cameraX:Double=0.0,val cameraY:Double=0.0) {
        // Pixel scale is measured from landmarks, not an invented camera zoom percentage.
        fun different(other:Pose,height:Int)=abs(scale/other.scale-1)>=.12 ||
            hypot(x-other.x,y-other.y)>=height*.14
        fun stable(other:Pose)=abs(scale/other.scale-1)<=.045 && hypot(x-other.x,y-other.y)<=maxOf(6.0,frameHeight*.015)
    }
    private data class View(val pass:Pass,val status:Status,val pose:Pose?,val evidence:Evidence?,
                            val frame:Long,val elapsed:Long,val reason:String,val guess:Prediction?=null)
    private val records=template.points.associate{it.slot to mutableListOf<View>()}
    private val remaining=template.points.toMutableList()
    private var pass=Pass.OVERVIEW
    private var target:LayoutPoint?=null
    private var lastEvidence:Evidence?=null
    private var lastGuess:Prediction?=null
    private var lastPose:Pose?=null
    private var lastFrame:HarvestFrame?=null
    private var frame=0L
    private var started:Long?=null
    private var visitStart=0L
    private var attempts=0
    private var moves=0
    private var zoomTried=false
    private var visible=false
    private var pendingPan:Step.Pan?=null
    private var pendingZoom:Step.Zoom?=null
    private var zoomWait=0
    private var zoomVotes=0
    private val panVerifier=ShopPanVerifier()
    private var finished:String?=null
    private var pans=0
    private var zooms=0
    private var verifiedPans=0
    private var verifiedZooms=0
    private var rejectedPreflights=0
    private var unregisteredFrames=0
    private var sawAnyPose=false
    private val rejectedCorridors=mutableListOf<ScanBox>()
    private var rejectedView:HarvestFrame?=null
    private var preflightFailures=0
    private var stationaryPans=0
    private var explored=0
    private var recoveryFrame:HarvestFrame?=null
    private var recoveryFrames=0
    private var ambiguousMotions=0

    /** Preflight declined before Android dispatched; not a motion vote. */
    @Synchronized fun preflightRejected(step:Step.Zoom,reason:String) {
        preflightFailures++;rejectedPreflights++
        if(reason=="CORRIDOR_BLOCKED"){
            rejectedView=step.before
            for(path in listOf(step.pinch.first,step.pinch.second)){
                val (a,b)=path
                val r=maxOf(6,step.before.h/35)
                rejectedCorridors+=ScanBox(minOf(a.x,b.x)-r,minOf(a.y,b.y)-r,
                    abs(a.x-b.x)+2*r+1,abs(a.y-b.y)+2*r+1)
            }
        }
    }
    val found:Int get()=records.values.count{v->v.any{it.status==Status.FOUND}}
    val total get()=template.points.size

    /** Only call after Android confirms that the actual gesture was dispatched.
     * No tap, drag on a crop, purchase, or menu-close action exists in this mode. */
    @Synchronized fun completed(step:Step) {
        lastEvidence=null;lastGuess=null;lastPose=null;lastFrame=null
        when(step){
            is Step.Pan->{pendingPan=step;panVerifier.reset();moves++;pans++;preflightFailures=0}
            is Step.Zoom->{pendingZoom=step;zoomWait=0;zoomVotes=0;zoomTried=true;moves++;zooms++;preflightFailures=0}
            else->Unit
        }
    }

    private fun record(p:LayoutPoint,status:Status,pose:Pose?,e:Evidence?,now:Long,reason:String) {
        val v=View(pass,status,pose,e,frame,(now-(started?:now)).coerceAtLeast(0),reason,e?.prediction?:lastGuess)
        records.getValue(p.slot).add(v)
        reportView(viewJson(p,v))
    }
    private fun viewJson(p:LayoutPoint,v:View)=JSONObject().put("slot_id",p.slot).put("name",p.name)
        .put("expected_id",p.id).put("pass",v.pass.name).put("status",v.status.name)
        .put("frame",v.frame).put("elapsed_ms",v.elapsed).put("reason",v.reason)
        .put("verified_frames",if(v.status==Status.FOUND)2 else 0)
        .put("pose",v.pose?.let{JSONObject().put("scale_px_per_layout_unit",rounded(it.scale))
            .put("center_x_px",rounded(it.x)).put("center_y_px",rounded(it.y)).put("anchors",it.anchors)
            .put("frame_width",it.frameWidth).put("frame_height",it.frameHeight)
            .put("camera_layout_x",rounded(it.cameraX)).put("camera_layout_y",rounded(it.cameraY))}?:JSONObject.NULL)
        .put("observed_id",v.evidence?.label?:JSONObject.NULL)
        .put("model_top_id",v.guess?.topId?:JSONObject.NULL)
        .put("model_top_similarity",v.guess?.topScore?.takeIf{it.isFinite()}?.let(::rounded)?:JSONObject.NULL)
        .put("model_accepted_id",v.guess?.acceptedId?:JSONObject.NULL)
        .put("model_probe_box",v.guess?.box?.let{JSONArray(listOf(it.x,it.y,it.w,it.h))}?:JSONObject.NULL)
        .put("visual_similarity",v.evidence?.score?.let(::rounded)?:JSONObject.NULL)
        .put("box",v.evidence?.box?.let{JSONArray(listOf(it.x,it.y,it.w,it.h))}?:JSONObject.NULL)
        .put("tiles",JSONArray(v.evidence?.tiles?.map{it.name}.orEmpty()))
        .put("field_outline",v.evidence?.outline?.let{JSONObject().put("textured_cells",it.occupiedTexture)
            .put("left_edge_votes",it.leftVotes).put("right_edge_votes",it.rightVotes)
            .put("edge_samples",21)}?:JSONObject.NULL)
        .put("review_required",true)
    private fun rounded(v:Double)=kotlin.math.round(v*10000)/10000
    private fun advance(p:LayoutPoint,status:Status,pose:Pose?,e:Evidence?,now:Long,reason:String):Step {
        record(p,status,pose,e,now,reason)
        remaining.remove(p);target=null;lastEvidence=null;lastGuess=null;lastPose=null;lastFrame=null
        attempts=0;moves=0;zoomTried=false;visible=false;pendingPan=null;pendingZoom=null;preflightFailures=0;stationaryPans=0;ambiguousMotions=0
        return Step.Again("สำรวจ $found/$total • "+p.name)
    }
    @Synchronized fun finish(now:Long,reason:String):JSONObject {
        if(finished==null){
            finished=reason
            for(p in template.points){
                // Missing entries explicitly distinguish a stopped survey from
                // an actual view that was searched but yielded no match.
                for(stage in Pass.entries)if(records.getValue(p.slot).none{it.pass==stage}){
                    records.getValue(p.slot).add(View(stage,if(target==p && pass==stage)Status.INTERRUPTED else Status.NOT_CHECKED,
                        null,null,frame,(now-(started?:now)).coerceAtLeast(0),reason))
                }
            }
        }
        return JSONObject().put("kind","wutflow-layout-audit").put("schema",1)
            .put("game_id","hayday").put("app_version",appVersion).put("ai_version",aiVersion?:JSONObject.NULL)
            .put("layout_version",template.version).put("review_required",true)
            .put("camera_only",true).put("finished_reason",finished)
            .put("duration_ms",(now-(started?:now)).coerceAtLeast(0)).put("frames",frame)
            .put("pans",pans).put("zooms",zooms).put("verified_pans",verifiedPans).put("verified_zooms",verifiedZooms)
            .put("rejected_zoom_preflights",rejectedPreflights).put("found_slots",found).put("total_slots",total)
            .put("slots",JSONArray(template.points.map{p->
                val views=records.getValue(p.slot)
                JSONObject().put("slot_id",p.slot).put("name",p.name).put("expected_id",p.id)
                    .put("found",views.any{it.status==Status.FOUND})
                    .put("distinct_confirmed_views",views.count{it.status==Status.FOUND})
                    .put("views",JSONArray(views.map{viewJson(p,it)}))
            }))
    }

    private fun projected(p:LayoutPoint,fit:LayoutFit,f:HarvestFrame):ScanBox? {
        val w=(p.w*fit.scale).roundToInt();val h=(p.h*fit.scale).roundToInt()
        return ScanBox((fit.x(p)-w*.5).roundToInt(),(fit.y(p)-h*.5).roundToInt(),w,h,
            ScanHint.LAYOUT,if(p.field)"crop.*" else p.id,true).takeIf{it.fits(f.w,f.h)}
    }
    /** A target cannot vote for its OWN location. In particular, one of
     * three identical animals cannot be assigned to a slot using itself. */
    private fun independent(p:LayoutPoint,hits:List<ScanMatch>,f:HarvestFrame)=
        WheatMapNavigator.readyFit(template,hits.filter{m->
            m.box.hint!=ScanHint.LAYOUT && if(p.field)m.label.category!="crop" else m.label.id!=p.id
        },f)?.takeIf{it.stable && it.anchors>=2 && it.residual<=.20}
    private fun evidence(p:LayoutPoint,f:HarvestFrame,mask:ScanBox?,box:ScanBox,hits:List<ScanMatch>):Evidence? {
        if(mask?.overlaps(box)==true)return null
        lastGuess=null
        if(p.field){
            // Report the visual class even when the older wheat-only geometry
            // cannot authorize harvesting. Do not hide rejected guesses.
            lastGuess=classify(f,listOf(box)).firstOrNull()
            val fitted=PlantingVision.measure(f,mask,box,p.wheatShape)
            val direct=if(fitted!=null && p.acceptsShape(fitted.shape) && fitted.bounds().iou(box)>=.55)fitted else
                WheatSurvey.read(f,mask).map{it.field}.filter{p.acceptsShape(it.shape) && it.bounds().iou(box)>=.48}
                    .maxByOrNull{it.bounds().iou(box)}
            if(direct!=null){
                val tiles=WheatSurvey.auditTiles(f,mask,direct)
                if(tiles.count{it!=WheatTile.UNKNOWN}>=direct.tileCount*.75)
                    return Evidence("plot.field",null,direct.bounds(),tiles,lastGuess)
            }
            // Independent lower-rim pixels with textured interior can verify
            // the physical 4x3 footprint even if a crop is not wheat. This
            // is diagnostic geometry only: no guessed occupancy or maturity.
            if(p.wheatShape.tileCount==12 && hits.none{it.label.category in setOf("machine","building","animal") && it.box.iou(box)>.25}){
                val outline=AuditPlotOutline.find(f,box,mask)
                if(outline!=null)return Evidence("plot.field",null,outline.box,List(12){WheatTile.UNKNOWN},lastGuess,outline)
            }
            return null
        }
        // Fresh classifier result from this view, not a carried tracker box
        // and not a name copied from the permanent template. The model must
        // visually return the expected ID. Try a small size refinement.
        val native=(hits.filter{it.label.id==p.id && it.box.hint!=ScanHint.LAYOUT && it.box.iou(box)>=.38}.map{it.box}+
            if(p.id==OrderBoardEvidence.ID)OrderBoardEvidence.proposals(f).filter{it.iou(box)>=.38} else emptyList())
            .filter{it.fits(f.w,f.h) && mask?.overlaps(it)!=true}
        val candidates=(native+listOf(1.0,.88,1.12).mapNotNull{k->
            val w=(box.w*k).roundToInt();val h=(box.h*k).roundToInt()
            box.copy(x=box.x+(box.w-w)/2,y=box.y+(box.h-h)/2,w=w,h=h)
                .takeIf{it.fits(f.w,f.h) && mask?.overlaps(it)!=true}
        }).distinct().take(7)
        val predictions=classify(f,candidates)
        lastGuess=predictions.maxByOrNull{it.topScore?:-1.0}
        val direct=predictions.filter{it.acceptedId==p.id && (it.acceptedScore?:0.0)>=.85}
            .maxByOrNull{it.acceptedScore?:0.0}?:return null
        return Evidence(p.id,direct.acceptedScore,direct.box,prediction=direct)
    }

    private fun unavailable(p:LayoutPoint,status:Status,pose:Pose?,f:HarvestFrame,
                            mask:ScanBox?,hits:List<ScanMatch>,now:Long,reason:String):Step {
        // A freshly recognized object type is useful even when its exact
        // slot cannot be independently registered. Never count it as found.
        if(status==Status.UNLOCATED && !p.field){
            val raw=hits.filter{it.label.id==p.id && it.box.hint!=ScanHint.LAYOUT &&
                it.box.fits(f.w,f.h) && mask?.overlaps(it.box)!=true}
            if(raw.size==1){
                val q=classify(f,listOf(raw.single().box)).firstOrNull()
                if(q?.acceptedId==p.id){
                    lastGuess=q
                    return advance(p,Status.VISUAL_UNREGISTERED,null,null,now,"TYPE_SEEN_SLOT_UNKNOWN")
                }
            }
        }
        return advance(p,status,pose,null,now,reason)
    }

    @Synchronized fun inspect(f:HarvestFrame,mask:ScanBox?,now:Long):Step {
        if(finished!=null)return Step.Finish(requireNotNull(finished))
        if(started==null)started=now
        frame++
        if(PlantingVision.covered(f) || CameraPanSafety.picker(f,mask)!=null || SeedMenuPager.panelVisible(f))
            return Step.Finish("MENU_OR_DIALOG_VISIBLE")
        // The growth timer is not a modal; it can be left alone and excluded
        // from both evidence and camera paths. Never touch its diamond button.
        val panel=SowResultEvidence.growthPanel(f)
        recoveryFrame?.let{prior->
            if(ScreenCameraMotion.stationary(prior,f,mask)){
                recoveryFrame=null;recoveryFrames=0
            }else{
                recoveryFrame=f
                if(++recoveryFrames>=5)return Step.Finish("RECOVERY_SCENE_UNSTABLE")
                return Step.Again("รอภาพนิ่งเพื่อค้นหาตำแหน่งใหม่")
            }
        }
        pendingPan?.let{s->
            val d=OverlayPoint(s.path.last().x-s.path.first().x,s.path.last().y-s.path.first().y)
            when(val r=panVerifier.observe(s.before,f,mask,d)){
                ShopPanVerifier.Result.Waiting->return Step.Again("รอกล้องหยุด")
                ShopPanVerifier.Result.Unverified->{
                    pendingPan=null;lastEvidence=null;lastPose=null
                    if(++ambiguousMotions>=3)return Step.Finish("PAN_UNVERIFIED")
                    recoveryFrame=f;recoveryFrames=0;zoomTried=false
                    return Step.Again("เลื่อนไม่ชัด • หาตำแหน่งใหม่")
                }
                ShopPanVerifier.Result.Stationary->{pendingPan=null;zoomTried=false;stationaryPans++}
                is ShopPanVerifier.Result.Confirmed->{calibration.observe(d,r.motion,r.extended);pendingPan=null;stationaryPans=0;ambiguousMotions=0;verifiedPans++}
            }
        }
        // Zoom verification uses fresh picture evidence. Reversing the two
        // images for an enlargement verifies the corresponding shrink.
        var scanned:List<ScanMatch>?=null
        pendingZoom?.let{s->
            val textureMoved=if(s.pinch.enlarge)ScreenCameraMotion.zoomedOut(f,s.before,mask,s.pinch)
                else ScreenCameraMotion.zoomedOut(s.before,f,mask,s.pinch)
            val measuredScale=if(!textureMoved && s.scale!=null){
                scanned=scan(f,mask)
                WheatMapNavigator.readyFit(template,requireNotNull(scanned),f)?.scale
            }else null
            val fitMoved=measuredScale!=null && s.scale!=null &&
                if(s.pinch.enlarge)measuredScale/s.scale>=1.10 else measuredScale/s.scale<=.90
            zoomVotes=if(textureMoved || fitMoved)zoomVotes+1 else 0
            if(zoomVotes>=2){pendingZoom=null;ambiguousMotions=0;verifiedZooms++}
            else if(++zoomWait>=4){
                pendingZoom=null
                if(!ScreenCameraMotion.stationary(s.before,f,mask)){
                    // A quick pinch may translate the farm a little without
                    // changing scale. Never mark zoom as verified or reuse
                    // old projected coordinates. Wait for a stable new frame.
                    if(++ambiguousMotions>=3)return Step.Finish("ZOOM_UNVERIFIED")
                    recoveryFrame=f;recoveryFrames=0;calibration.lawn.reject(f,s.pinch.enlarge)
                    return Step.Again("ซูมไม่ชัด • หาตำแหน่งใหม่")
                }
                calibration.lawn.reject(f,s.pinch.enlarge)
            }else return Step.Again("ตรวจผลซูม")
        }
        val hits=scanned?:scan(f,mask)
        val fit=WheatMapNavigator.readyFit(template,hits,f)
        val nav=fit?:FarmCamera.bearing(template,hits,f)
        if(nav!=null){sawAnyPose=true;unregisteredFrames=0}else unregisteredFrames++
        if(remaining.isEmpty()){
            if(pass==Pass.DETAIL)return Step.Finish("COMPLETE")
            pass=Pass.DETAIL;remaining.addAll(template.points);target=null
        }
        val p=target?:remaining.minByOrNull{q->
            nav?.let{n->
                val b=projected(q,n,f)
                val inside=b!=null && b.x>=f.w*.10 && b.right<=f.w*.90 && b.y>=f.h*.12 &&
                    b.bottom<=f.h*.83 && mask?.overlaps(b)!=true && panel?.overlaps(b)!=true
                CameraGoal.of(f,q,n).remaining+if(inside)0.0 else 100.0
            }?:0.0
        }
            ?.also{target=it;visitStart=now;attempts=0;moves=0;zoomTried=false;visible=false}
            ?:return Step.Finish("COMPLETE")
        val own=independent(p,hits,f)
        val pose=own?.let{Pose(it.scale,it.x(p),it.y(p),it.anchors,f.w,f.h,
            (f.w*.5-it.ox)/it.scale,(f.h*.5-it.oy)/it.scale)}
        val box=own?.let{projected(p,it,f)}
        // Don't treat the phone HUD or a clipped partial view as a failed recognition.
        val inView=box!=null && box.x>=f.w*.10 && box.right<=f.w*.90 &&
            box.y>=f.h*.12 && box.bottom<=f.h*.83 && mask?.overlaps(box)!=true && panel?.overlaps(box)!=true
        val before=records.getValue(p.slot).firstOrNull{it.pass==Pass.OVERVIEW && it.pose!=null}?.pose
        if(!inView){lastEvidence=null;lastPose=null;lastFrame=null;lastGuess=null}
        if(inView && pose!=null && box!=null){
            visible=true
            val distinct=pass==Pass.OVERVIEW || before==null || pose.different(before,f.h)
            if(distinct){
                val e=evidence(p,f,mask,box,hits)
                val prior=lastEvidence
                val priorPose=lastPose
                val stable=lastFrame!==f && prior!=null && e!=null && prior.agrees(e) &&
                    priorPose!=null && pose.stable(priorPose)
                lastEvidence=e;lastPose=pose;lastFrame=f
                if(stable)return advance(p,Status.FOUND,pose,e,now,"TWO_FRESH_VISUAL_READINGS")
                if(++attempts<3 || e!=null && attempts<5)return Step.Again("ตรวจ "+p.name)
                // A visible miss is evidence about the model, not proof that
                // the object is absent or permission to learn a guessed label.
                // The detail pass is the place to retry a new zoom/angle.
                // Do not spend the overview dragging over an already visible
                // plot and repeatedly log the same rejected classification.
                return advance(p,Status.VISIBLE_NOT_RECOGNIZED,pose,null,now,"VISUAL_MATCH_NOT_CONFIRMED")
            } else if(zoomTried)return advance(p,Status.SAME_VIEW,pose,null,now,"NO_DISTINCT_VIEW")
        }
        val beds=WheatSurvey.read(f,mask)
        if(beds.any{WheatSickleFingerprint.find(f,it.field)!=null})return Step.Finish("HARVEST_PICKER_VISIBLE")
        if(rejectedView?.let{!ScreenCameraMotion.stationary(it,f,mask)}==true){
            rejectedView=null;rejectedCorridors.clear()
        }
        val obstacles=hits.map{it.box}+beds.map{it.box}+CameraPanSafety.mappedObstacles(template,nav,f)
        val zoomObstacles=obstacles+rejectedCorridors
        if(moves>=6 || preflightFailures>=4 || now-visitStart>=24_000L)
            return unavailable(p,if(visible)Status.VISIBLE_NOT_RECOGNIZED else Status.UNLOCATED,pose,f,mask,hits,now,"RECOVERY_EXHAUSTED")
        if(nav==null){
            if(unregisteredFrames<3)return Step.Again("ค้นหาจุดอ้างอิง")
            if(!zoomTried && preflightFailures<2)FarmCamera.pinch(f,mask,zoomObstacles,false,fit=null,memory=calibration.lawn)
                ?.let{return Step.Zoom(it,f,null)}
            // No map pose: explore only with a verified camera path, never
            // invent a location. Alternate direction after stationary moves.
            val directions=listOf(0.0 to -.18,-.18 to 0.0,0.0 to .18,.18 to 0.0)
            for(i in directions.indices){
                val (dx,dy)=directions[(explored+i)%directions.size]
                WheatMapNavigator.cameraDrag(f,mask,obstacles,emptyList(),hits,beds,
                    f.h*dx,f.h*dy,calibration.gain,.20)?.let{
                    explored=(explored+i+1)%directions.size;return Step.Pan(it,f)
                }
            }
            if(!sawAnyPose && unregisteredFrames>=5){
                record(p,Status.UNLOCATED,null,null,now,"NO_REGISTERED_VIEW")
                return Step.Finish("NO_REGISTERED_VIEW")
            }
            return unavailable(p,Status.UNLOCATED,null,f,mask,hits,now,"NO_REGISTERED_VIEW")
        }
        val goal=CameraGoal.of(f,p,nav)
        // A second pass intentionally tries a detail view, but preserves
        // navigation evidence and never blindly zooms into a missing object.
        if(inView && pass==Pass.DETAIL && !zoomTried){
            val enlarge=(before==null || (pose!=null && before.scale>=pose.scale*.90)) &&
                box!=null && box.w<f.w*.40 && box.h<f.h*.45
            val center=box?.let{OverlayPoint(it.x+it.w/2,it.y+it.h/2)}
            FarmCamera.pinch(f,mask,zoomObstacles,enlarge,center,nav,calibration.lawn)
                ?.let{return Step.Zoom(it,f,fit?.scale)}
        }
        if(hypot(goal.dx,goal.dy)>f.h*.09 && stationaryPans<2){
            WheatMapNavigator.cameraDrag(f,mask,obstacles,emptyList(),hits,beds,
                -goal.dx,-goal.dy,calibration.gain,.28)?.let{return Step.Pan(it,f)}
        }
        if(!zoomTried){
            val enlarge=box!=null && (box.w<f.w*.12 || box.h<f.h*.12)
            FarmCamera.pinch(f,mask,zoomObstacles,enlarge,fit=nav,memory=calibration.lawn)
                ?.let{return Step.Zoom(it,f,fit?.scale)}
        }
        return unavailable(p,if(inView && pass==Pass.DETAIL && before!=null && pose?.different(before,f.h)==false)Status.SAME_VIEW
            else if(visible)Status.VISIBLE_NOT_RECOGNIZED else Status.UNLOCATED,pose,f,mask,hits,now,"NO_SAFE_CAMERA_PATH")
    }
}
