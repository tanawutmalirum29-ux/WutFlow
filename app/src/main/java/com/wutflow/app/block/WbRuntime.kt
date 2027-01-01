package com.wutflow.app.block

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.wutflow.app.FloatingOverlayService
import com.wutflow.app.HarvestAccess
import com.wutflow.app.RecordingTrace
import com.wutflow.app.BuildConfig
import com.wutflow.app.block.control.WbRuntimeControl
import com.wutflow.app.block.control.WbControlState
import com.wutflow.app.block.control.WbCaptureRunPolicy
import com.wutflow.app.block.control.WbLiveFrame
import com.wutflow.app.block.control.WbLiveTarget
import com.wutflow.app.block.control.WbLiveMode
import com.wutflow.app.block.control.WbAssistPace
import com.wutflow.app.block.control.WbAssistMotionWatch
import com.wutflow.app.block.control.WbAssistRegionStability
import com.wutflow.app.block.control.WbAssistVision
import com.wutflow.app.block.control.WbEvidenceImage
import com.wutflow.app.block.control.WbKnowledgeImportActivity
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

internal data class WbPreview(val capture:WbFrameCapture,val bitmap:Bitmap,val proposal:WbRect?,val bubble:WbRect?,
    val regions:Map<WbRegion,WbRect> = emptyMap())
private data class WbAnalysis(val capture:WbFrameCapture,val assessment:WbFrameAssessment,val attempted:Boolean,
    val regions:Map<WbRegion,WbRect>,val shapes:WbFullTray?,val boardBits:Long?,val liveFrame:WbLiveFrame?,val freshBoard:Boolean,val pieceCandidates:List<WbPieceDiscovery.Candidate>,val trayPieces:List<WbRect>)
internal data class WbCaptureTarget(val geometry:WbGeometry,val generation:Long)

 /** Read-only WB owner. Exactly one frame in flight; no gesture or solver API.
  * Keep one volatile cropped viewport preview; persist only bounded observed shape crops.
  * All UI state and owner checks run on the main looper. */
internal class WbRuntime(private val context:Context,val packageId:String,val record:Boolean,
                         private val update:(String)->Unit,val fullBoardPhotos:Boolean=false) {
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val stability=WbStability()
    private val assistGridCache=WbAssistGridCache()
    private val assistRegionStability=WbAssistRegionStability()
    private val assistMotionWatch=WbAssistMotionWatch()
    private var watchSamples=0L
    private var watchChanges=0L
    private fun watchKey()=control.controlStatus.hint?.let{h->
        "${h.target.generation}:${h.frameStampMs}:${h.placements.firstOrNull()?.order}:${h.slot}"
    }
    fun canWatchGhost():Boolean{
        val key=watchKey()?:return false
        val hint=control.controlStatus.hint?:return false
        val actual=target()?:return false
        return !nativeVision&&assistDisplayActive&&captureReady()&&
            hint.target==WbLiveTarget(actual.geometry,actual.generation)&&
            FloatingOverlayService.wbAssistGhostVisible(this)&&assistMotionWatch.canWatch(key,SystemClock.elapsedRealtime())
    }
    /** Legacy composited watch frame: NEVER forwarded to perception, solver,
     * recording report, or training. It only wakes a fresh clean capture. */
    fun receiveGhostWatch(bitmap:Bitmap,stamp:Long,sw:Int,sh:Int,captured:WbCaptureTarget,next:(Long)->Unit){
        val key=watchKey()
        val hint=control.controlStatus.hint
        if(key==null||hint?.target!=WbLiveTarget(captured.geometry,captured.generation)||!captureReady()||!matches(captured,stamp,sw,sh)){
            bitmap.recycle();assistMotionWatch.reset();FloatingOverlayService.wbHideAssistGhost(this);next(0L);return
        }
        var scaled:Bitmap?=null
        val steady=runCatching{
            val ratio=minOf(1.0,160.0/max(bitmap.width,bitmap.height))
            val w=(bitmap.width*ratio).roundToInt().coerceAtLeast(1)
            val h=(bitmap.height*ratio).roundToInt().coerceAtLeast(1)
            val small=Bitmap.createScaledBitmap(bitmap,w,h,false);scaled=small
            val rgb=IntArray(w*h);small.getPixels(rgb,0,w,0,0,w,h)
            assistMotionWatch.unchanged(key,SystemClock.elapsedRealtime(),w,h,rgb)
        }.getOrDefault(false)
        scaled?.takeIf{it!==bitmap}?.recycle();bitmap.recycle();watchSamples++
        if(!steady){watchChanges++;assistMotionWatch.reset()}
        next(if(steady)WbAssistMotionWatch.POLL_MS else 0L)
    }
    private var lastAssistFrame:WbLiveFrame?=null
    private var lastAssistPieces=emptyList<WbPieceDiscovery.Candidate>()
    private var pendingFeedback:WbEvidenceImage?=null
    private var pendingFeedbackStamp=0L
    private val proof=WbAutoCalibration()
    private val shapeProof=WbShapeProof()
    private val pieceProof=WbPieceProof()
    private val snapshots=WbTraySnapshotGate()
    val traySnapshotCount get()=snapshots.saved
    private var measuredBoard:WbRect?=null
    private var measuredGeometry:WbGeometry?=null
    private var pieceProofGeometry:WbGeometry?=null
    private val shapeStore=WbShapeRegistryStore(context,packageId)
    private var shapeState=shapeStore.snapshot()
    private val trace=RecordingTrace(record)
    private val control=WbRuntimeControl(context,packageId,packageId,evidenceWarning={message->main.post{if(!closed)report(message)}},fullBoardPhotos=fullBoardPhotos,
        onDiagnostic={event->trace.event("wb_auto_diagnostic",null,event)})
    val fullBoardPhotoCount get()=control.fullBoardPhotoCount
    private var cloudConfirmed=emptySet<String>()
    private var cloudPollAt=0L
    private var knowledgePollAt=0L
    private fun updateControlMasks(){
        control.updateConfirmedMasks(shapeState?.records?.values?.filter{it.status==WbShapeStatus.CONFIRMED}
            ?.map{it.shape.serial}?.toSet().orEmpty()+cloudConfirmed)
    }
    private fun remoteKnown(mask:String)=mask in cloudConfirmed || control.confirmedFromSignedCorpus(mask)
    private fun pollCloudKnowledge(){
        val now=SystemClock.elapsedRealtime()
        if(cloudPollAt!=0L&&now-cloudPollAt<30_000L)return
        cloudPollAt=now
        worker.execute{
            val masks=WbCloudQueue.knownConfirmedMasks(context,packageId)
            main.post{
                if(!closed&&masks!=cloudConfirmed){
                    cloudConfirmed=masks;updateControlMasks();report(status)
                }
            }
        }
    }
    val cloudShapeCount get()=cloudConfirmed.size
    val corpusReady get()=control.corpusReady
    val knowledgeStatus get()=control.knowledgeStatus
    fun refreshKnowledge()=control.refreshKnowledge{if(!closed)report(it)}
    private fun maybeRefreshKnowledge(){
        val now=SystemClock.elapsedRealtime()
        if(!WbCloudQueue.canRefreshKnowledge(context)||control.controlStatus.mode==WbLiveMode.AUTO_PLAY ||
            (knowledgePollAt!=0L&&now-knowledgePollAt<6*60*60*1000L))return
        knowledgePollAt=now
        control.refreshKnowledge{if(!closed)report(it)}
    }
    fun importKnowledge(gate:Boolean)=WbKnowledgeImportActivity.open(context,control,gate)
    fun latestSearchTrace()=control.latestSearchTrace()

    val controlStatus get()=control.controlStatus
    val awaitingAutoStart get()=control.researchAutoPending
    val cleanObservationEligible get()=!awaitingAutoStart&&!control.researchAutoActive && controlStatus.mode!=WbLiveMode.AUTO_PLAY
    private val capturePolicy get()=WbCaptureRunPolicy(record,control.assistActive,closed)
    val assistDisplayActive get()=capturePolicy.displayAssist
    // Automatic projection recovery remains read-only and recording-off.
    val continuousAssist get()=capturePolicy.recoverProjection
    fun canRetryRecordedAnalysis(encoderActive:Boolean,blocked:Boolean,retries:Int)=
        capturePolicy.recoverRecordingAnalysis(recordingSafe(),encoderActive,blocked,retries)
    @Volatile private var assistPace=WbAssistPace.BALANCED
    fun setAssistPace(pace:WbAssistPace){
        if(pace==assistPace)return
        assistPace=pace;control.setAssistPace(pace)
        if(assistDisplayActive){assistMotionWatch.reset();FloatingOverlayService.wbHideAssistGhost(this)}
    }
    val fieldGateReady get()=control.fieldGateReady
    val activeModelVersion get()=control.activeModelVersion
    fun startAssist():Boolean=control.beginAssist().also{started->
        if(started)trace.event("wb_mode",null,JSONObject().put("mode","ASSIST").put("video_enabled",record))
    }
    fun startAuto():Boolean {
        if(com.wutflow.app.ScreenCaptureService.cleanObservation){report("ภาพเกมล้วน • สังเกตเท่านั้น ปิดโหมดก่อนเริ่ม Auto");return false}
        return capturePolicy.canStartAuto && control.beginAuto()
    }
    fun armResearchAuto(geometry:WbGeometry,liftY:Double):Boolean {
        if(com.wutflow.app.ScreenCaptureService.cleanObservation){report("ต้องขอสิทธิ์จับภาพใหม่เพื่อเริ่ม Auto");return false}
        if(!capturePolicy.canStartResearchAuto||!fullBoardPhotos||
            record&&geometry.viewport!=WbRect(0.0,0.0,1.0,1.0))return false
        return control.armResearchAuto(geometry,liftY,record).also{if(it)report("Auto • รอภาพแรกหลังอนุญาต")}
    }
    fun stopInput(){control.observeOnly();trace.event("wb_mode",null,JSONObject().put("mode","OBSERVE").put("video_enabled",record))}

    private var savingShapes=false
    val pendingShapes get()=shapeState?.records?.values?.count{it.status==WbShapeStatus.PENDING&&!remoteKnown(it.shape.serial)}?:0
    val confirmedShapes get()=shapeState?.confirmedCount?:0
    val observedShapeBatches get()=shapeState?.batchObservations?:0
    val shapeStoreAvailable get()=shapeState!=null
    var latestObservation:WbReadOnlyObservation?=null
        private set
    fun pendingReview(excluded:Set<String>,automatic:Boolean=true):WbShapeReview? {
        val skip=excluded+shapeState?.records?.values.orEmpty().filter{remoteKnown(it.shape.serial)}.map{it.shape.id}
        return if(shapeState?.records?.values?.any{it.status==WbShapeStatus.PENDING&&it.shape.id !in skip&&
                (!automatic||it.promptedAtMs==null)}==true)
            shapeStore.pendingReview(skip,automatic) else null
    }
    fun markShapePrompted(id:String):Boolean {
        if(closed || record || target()==null)return false
        shapeState=shapeStore.markPrompted(id,System.currentTimeMillis())?:return false
        return true
    }
    fun reviewShape(id:String,choice:WbShapeStatus):Boolean {
        if(closed || !paused || target()==null)return false
        val updated=shapeStore.review(id,choice,System.currentTimeMillis())?:return false
        shapeState=updated
        updateControlMasks()
        if(choice==WbShapeStatus.CONFIRMED)WbCloudQueue.reconcileConfirmed(context)
        trace.event("wb_shape_review",null,JSONObject().put("shape_id",id).put("status",choice.name))
        return true
    }
    fun confirmedShapeExports()=shapeStore.confirmedExports()
    fun trustedFullObservation():WbReadOnlyObservation? {
        val value=latestObservation?:return null
        val owner=target()?:return null
        return value.takeIf{!closed&&!paused&&currentCalibration&&age(it.capture.stampMs)<=1600L &&
            owner.generation==it.capture.windowGeneration &&
            owner.geometry.packageId==it.capture.geometry.packageId &&
            owner.geometry.screenWidth==it.capture.geometry.screenWidth &&
            owner.geometry.screenHeight==it.capture.geometry.screenHeight &&
            owner.geometry.rotation==it.capture.geometry.rotation &&
            owner.geometry.viewport.contains(it.capture.geometry.viewport)}
    }

    private val store=WbCalibrationStore(context)
    private var calibration:WbCalibration?=null
    private var latestComplete=false
    val hasCalibration get()=calibration!=null
    val currentCalibration get()=!paused && latestComplete && calibration!=null && target()!=null
    val frameCount get()=frames
    val acceptedCount get()=accepted
    private var stabilityToken=Long.MIN_VALUE
    private var wasStable=false
    private var lastProposalAttempt=0L
    private var proposalGeometry:WbGeometry?=null
    private var epoch=0L
    private var closed=false
    private var processing=false
    private var paused=false
    private var movieTarget:WbCaptureTarget?=null
    var captureFailure:String?=null
        private set
    fun noteCaptureFailure(reason:String){captureFailure=reason;control.captureDiagnostic("capture_failure","capture_service_failed");trace.event("wb_capture_failure",null,JSONObject().put("reason",reason))}
    private var frames=0L
    private var accepted=0L
    private var boardProbes=0L
    private var fullTrayProbes=0L
    private var maskProbes=0L
    private var shapeProofs=0L
    private var independentCandidates=0L
    private var independentProofs=0L
    private var shapeSaveFailures=0L
    private var recordedAssistKey:String?=null
    private var lastFrameTraceAt=0L
    private var lastFrameTraceKey:String?=null
    var preview:WbPreview?=null
        private set
    var status="รอสิทธิ์อ่านภาพ WB"
        private set
    val isPaused get()=paused
    init {
        // WbPanel prevents a new runtime while the old movie is finalizing.
        // Do not reset this identity on close: finishMovie still has to
        // verify the last authorized window before preserving the clip.
        HarvestAccess.resetWbObservationIdentity()
        updateControlMasks();control.restoreKnowledge();control.reconcilePending();pollCloudKnowledge()
        trace.settings(JSONObject().put("game_id","wb").put("app_version",BuildConfig.VERSION_NAME)
            .put("mode","OBSERVE").put("schema_version",1).put("ai_version",JSONObject.NULL))
    }
    private fun report(message:String){
        status=if(control.controlStatus.state==WbControlState.SAFE_PAUSE)control.controlStatus.message else message
        update(status)
    }
    fun target():WbCaptureTarget?=control.captureTarget()
    fun captureReady():Boolean=!closed && !processing && !paused && !FloatingOverlayService.wbPaused() && target()!=null
    fun pause(){assistMotionWatch.reset();FloatingOverlayService.wbHideAssistGhost(this);if(!closed && !paused){epoch++;paused=true;proof.reset();shapeProof.reset();pieceProof.reset();latestObservation=null;control.invalidate("พักการอ่านภาพ");report("พักการอ่านภาพ")}}
    fun resume():Boolean {
        if(closed || target()==null)return false
        epoch++;paused=false;latestComplete=false;proof.reset();shapeProof.reset();pieceProof.reset();latestObservation=null;control.invalidate("กลับมาอ่านภาพ");report("กำลังอ่านภาพ… เล่นได้ตามปกติ");return true
    }
    fun close(){
        if(closed)return
        assistMotionWatch.reset();FloatingOverlayService.wbHideAssistGhost(this);closed=true;epoch++;proof.reset();shapeProof.reset();pieceProof.reset();latestObservation=null;control.close();clearPreview();worker.shutdown()
    }
    private fun clearPreview(){preview?.bitmap?.recycle();preview=null}
    fun invalidateFrame(message:String){
        if(closed)return
        assistMotionWatch.reset();FloatingOverlayService.wbHideAssistGhost(this);epoch++;proof.reset();shapeProof.reset();pieceProof.reset();latestObservation=null;latestComplete=false;control.invalidate(message);clearPreview();report(message)
        trace.event("frame_rejected",null,JSONObject().put("reason",message),sample=true)
    }
    private fun age(stamp:Long):Long=if(stamp<=0)Long.MAX_VALUE else
        minOf(abs(SystemClock.elapsedRealtime()-stamp),abs(System.nanoTime()/1_000_000-stamp))
    fun matches(captured:WbCaptureTarget,stamp:Long,sw:Int,sh:Int):Boolean =
        target()==captured && captured.geometry.screenWidth==sw && captured.geometry.screenHeight==sh && age(stamp)<=1600L
    fun prepareRecording(captured:WbCaptureTarget,stamp:Long,sw:Int,sh:Int):Boolean {
        if(!record || !matches(captured,stamp,sw,sh) || captured.geometry.viewport!=WbRect(0.0,0.0,1.0,1.0))return false
        if(movieTarget==null)movieTarget=captured
        return movieTarget==captured
    }
    fun recordingSafe():Boolean=record && movieTarget?.let{target()==it}==true
    private var nativeVision=false
    fun captureSource(clean:Boolean){
        nativeVision=clean
        control.captureDiagnostic("capture_source",if(clean)"clean_window" else "legacy_projection")
        trace.event("capture_source",null,JSONObject().put("clean_window_vision",clean))
    }
    fun autoCaptureWait(reason:String){control.captureDiagnostic("capture_wait",reason)}
    fun recordingStarted()=trace.recordingStarted()
    fun recordingFinished():String {
        val stored=shapeStore.snapshot()
        trace.event("wb_collection_summary",null,JSONObject()
            .put("frames",frames).put("ghost_watch_samples",watchSamples).put("ghost_watch_wakeups",watchChanges).put("stable_frames",accepted).put("board_probes",boardProbes)
            .put("full_tray_probes",fullTrayProbes).put("mask_probes",maskProbes).put("shape_proofs",shapeProofs)
            .put("independent_candidates",independentCandidates).put("independent_proofs",independentProofs)
            .put("shape_save_failures",shapeSaveFailures).put("confirmed",stored?.confirmedCount?:JSONObject.NULL)
            .put("pending",stored?.pendingCount?:JSONObject.NULL)
            .put("clean_window_vision",nativeVision).put("control_mode_at_finish",control.controlStatus.mode.name)
            .put("distinct_batches",stored?.batchObservations?:JSONObject.NULL).put("full_board_photos_enabled",fullBoardPhotos)
            .put("full_board_photos_saved",fullBoardPhotoCount).put("status",status).put("review_deferred_recording",record))
        trace.event("recording_finished",null)
        return trace.snapshot()
    }

    fun receive(bitmap:Bitmap,stamp:Long,sw:Int,sh:Int,captured:WbCaptureTarget,next:(Long)->Unit){
        if(!captureReady() || !matches(captured,stamp,sw,sh)){
            bitmap.recycle();invalidateFrame("ภาพหมดอายุหรือเจ้าของหน้าต่างเปลี่ยน");next(500L);return
        }
        control.tick();pollCloudKnowledge();maybeRefreshKnowledge()
        val token=epoch
        val bubble=FloatingOverlayService.bubbleBounds()?.let{
            WbRect(it.left.toDouble()/sw,it.top.toDouble()/sh,it.right.toDouble()/sw,it.bottom.toDouble()/sh)
        }?.takeIf{it.valid}
        if(bubble==null){
            bitmap.recycle();invalidateFrame("ยังยืนยันตำแหน่งปุ่มลอยไม่ได้");next(500L);return
        }
        if(assistDisplayActive&&control.controlStatus.hint==null&&control.controlStatus.state!=com.wutflow.app.block.control.WbControlState.PLANNING)report("กำลังอ่านกระดานและรูปร่าง…")
        processing=true
        worker.execute {
            var owned:Bitmap?=null
            val result=runCatching {
                if(stabilityToken!=token){stability.reset();assistGridCache.reset();assistRegionStability.reset();lastAssistFrame=null;lastAssistPieces=emptyList();pendingFeedback=null;pendingFeedbackStamp=0L;control.resetVision();stabilityToken=token;wasStable=false;lastProposalAttempt=0L;proposalGeometry=null}
                val v=captured.geometry.viewport
                // Crop inward: never retain pixels outside the confirmed game's window.
                val x0=ceil(v.left*bitmap.width).toInt().coerceIn(0,bitmap.width)
                val y0=ceil(v.top*bitmap.height).toInt().coerceIn(0,bitmap.height)
                val x1=floor(v.right*bitmap.width).toInt().coerceIn(0,bitmap.width)
                val y1=floor(v.bottom*bitmap.height).toInt().coerceIn(0,bitmap.height)
                require(x1-x0>=32 && y1-y0>=32)
                val crop=Bitmap.createBitmap(bitmap,x0,y0,x1-x0,y1-y0)
                owned=crop
                val viewport=WbRect(x0.toDouble()/bitmap.width,y0.toDouble()/bitmap.height,x1.toDouble()/bitmap.width,y1.toDouble()/bitmap.height)
                val geometry=captured.geometry.copy(viewport=viewport)
                val record=WbFrameCapture(geometry,bitmap.width,bitmap.height,stamp,captured.generation)
                val (gw,gh,gdata)=grayscale(crop,128)
                var assessment=stability.assess(record,WbGray(gw,gh,gdata),age(stamp))
                val canProbe=assessment.state!=WbFrameState.BLACK_OR_FLAT&&assessment.state!=WbFrameState.STALE
                val assistSource=if(control.freshVisionActive&&canProbe)scaledPixels(crop,720)else null
                val prior=lastAssistFrame
                if(assistSource!=null&&prior!=null){
                    val (pw,ph,rgb)=assistSource
                    val target=WbLiveTarget(captured.geometry,captured.generation)
                    // A current clean capture with exactly the same board+tray
                    // pixels is a fresh confirmation, not a stale screenshot.
                    val same=control.refreshAdvisory(prior,target,viewport,stamp,pw,ph,rgb,bubble)
                    if(same!=null){
                        pendingFeedback=null;pendingFeedbackStamp=0L
                        lastAssistFrame=same
                        val r=mapOf(WbRegion.BOARD to requireNotNull(same.boardBounds),WbRegion.TRAY to requireNotNull(same.trayBounds))
                        return@runCatching WbAnalysis(record,assessment.copy(state=WbFrameState.STABLE),false,r,null,same.board,same,true,lastAssistPieces,emptyList())
                    }
                    // Score/particle animations outside the grid must not
                    // force a stable grid to disappear. The changed region
                    // is still remeasured, and controller requires fresh
                    // matching states before showing a new ghost.
                    if(assessment.state==WbFrameState.CHANGING&&(pendingFeedback==null||stamp-pendingFeedbackStamp>5000L)){
                        // Retain at most one real animation sample from the same
                        // authorized game board/tray. No per-frame upload.
                        val sample=WbAssistVision.feedback(prior,target,viewport,pw,ph,rgb,bubble)
                        if(sample!=null){pendingFeedback=sample;pendingFeedbackStamp=stamp}
                    }
                    val board=prior.boardBounds;val tray=prior.trayBounds
                    if(control.assistActive&&prior.target==target&&board!=null&&tray!=null&&
                        assistRegionStability.offer(target,viewport,board,tray,bubble,pw,ph,rgb,stamp)){
                        assessment=assessment.copy(state=WbFrameState.STABLE)
                    }
                }
                val stable=assessment.state==WbFrameState.STABLE || (control.assistActive&&assessment.state==WbFrameState.UNCHANGED_TOO_LONG)
                if(!stable || proposalGeometry!=geometry){wasStable=false;lastProposalAttempt=0L}
                // Geometry probes use real grayscale edges and observed tray
                // groups; partial trays abstain. Two distinct stable probes
                // confirm calibration, then reduce probe cadence.
                // Shape collector needs fresh tray observations even after calibration.
                // Two fresh measured probes are still required; faster stable-frame
                // probes avoid missing an entire three-piece batch during normal play.
                val delay=if(control.freshVisionActive)0L else 600L
                val attempt=stable && (!wasStable || stamp-lastProposalAttempt>=delay)
                var shapes:WbFullTray?=null
                var boardBits:Long?=null
                var liveFrame:WbLiveFrame?=null
                var freshBoard=false
                var pieceCandidates=emptyList<WbPieceDiscovery.Candidate>()
                var trayPieces=emptyList<WbRect>()
                if(measuredGeometry!=geometry){
                    measuredGeometry=geometry
                    measuredBoard=store.load(geometry)?.regions?.get(WbRegion.BOARD)?.let{r->
                        WbRect((r.left-viewport.left)/viewport.width,(r.top-viewport.top)/viewport.height,
                            (r.right-viewport.left)/viewport.width,(r.bottom-viewport.top)/viewport.height)
                    }?.takeIf{it.valid}
                }
                val canSearch=assessment.state!=WbFrameState.BLACK_OR_FLAT && assessment.state!=WbFrameState.STALE
                val source=if(canSearch && (attempt || measuredBoard!=null))assistSource?:scaledPixels(crop,720)else null
                val regions=if(attempt){
                    lastProposalAttempt=stamp
                    val (pw,ph,rgba)=requireNotNull(source)
                    val pdata=toGray(rgba)
                    val fresh=if(control.freshVisionActive)assistGridCache.find(pw,ph,pdata)?.relative else WbGridProposal.find(pw,ph,pdata)?.relative
                    freshBoard=fresh!=null && !viewport.within(fresh).overlaps(bubble)
                    if(freshBoard)measuredBoard=fresh
                    // Existing measured calibration can locate a visible tray even
                    // when a full board is obscured or grid fitting fails. It is
                    // never proof of current board occupancy or legal gestures.
                    val known=store.load(geometry)?.regions?.get(WbRegion.BOARD)?.let{r->
                        WbRect((r.left-viewport.left)/viewport.width,(r.top-viewport.top)/viewport.height,
                            (r.right-viewport.left)/viewport.width,(r.bottom-viewport.top)/viewport.height)
                    }?.takeIf{it.valid}
                    val board=fresh?.takeIf{freshBoard}?:known
                    if(measuredBoard==null)measuredBoard=known
                    val screenBoard=board?.let(viewport::within)
                    if(board==null || screenBoard==null)emptyMap()
                    else {
                        val tray=if(control.freshVisionActive)null else WbTrayProposal.find(pw,ph,pdata,board)
                        val core=tray?.regions(board)?.mapValues{(_,r)->viewport.within(r)}
                        val detected=if(core!=null && WbCalibration(geometry,1,core).shapeIssue(bubble)==null && tray!=null){
                            shapes=WbShapeVision.find(pw,ph,pdata,board,tray)
                            if(tray.rotationToUpright==0)trayPieces=tray.pieces
                            if(freshBoard)boardBits=WbBoardOccupancy.upright(pw,ph,pdata,board,tray.rotationToUpright)
                            core
                        }else mapOf(WbRegion.BOARD to screenBoard)
                        if(freshBoard&&!control.freshVisionActive)liveFrame=control.analyzeStable(WbLiveTarget(captured.geometry,captured.generation),viewport,stamp,pw,ph,pdata,board,tray,shapes,bubble)
                        detected
                    }
                }else emptyMap()
                // Shape evidence is independent of global game animation, but
                // comes only from the previously measured geometry, foreground
                // still checked on main. Never use these candidates for input.
                if(source!=null && measuredBoard!=null){
                    val (pw,ph,rgba)=source
                    pieceCandidates=WbPieceDiscovery.find(pw,ph,rgba,requireNotNull(measuredBoard))
                        .filter{!viewport.within(it.piece.relative).overlaps(bubble)}
                }
                if(control.readOnlyResearchActive&&attempt&&freshBoard&&source!=null&&measuredBoard!=null){
                    val (pw,ph,rgba)=source
                    // Read-only candidate capture works even with flat tiles
                    // and without a full-tray reference. Never replace a
                    // positive signed game-over template or an Auto frame.
                    val advisory=control.analyzeAdvisory(WbLiveTarget(captured.geometry,captured.generation),viewport,stamp,pw,ph,rgba,toGray(rgba),requireNotNull(measuredBoard),bubble,pieceCandidates)
                    if(control.freshVisionActive||liveFrame?.surface!=com.wutflow.app.block.control.WbSurface.GAME_OVER){
                        if(advisory!=null||control.freshVisionActive)liveFrame=advisory
                        if(control.freshVisionActive&&advisory!=null){
                            val old=lastAssistFrame
                            val changed=old!=null&&old.target==advisory.target&&(old.board!=advisory.board||old.masks()!=advisory.masks())
                            val feedback=pendingFeedback?.takeIf{changed&&stamp-pendingFeedbackStamp in 1L..5000L}
                            val accepted=advisory.copy(feedback=feedback)
                            liveFrame=accepted;lastAssistFrame=accepted;lastAssistPieces=pieceCandidates
                            pendingFeedback=null;pendingFeedbackStamp=0L;assistRegionStability.reset()
                        }
                    }
                }
                wasStable=stable;proposalGeometry=geometry
                WbAnalysis(record,assessment,attempt,regions,shapes,boardBits,liveFrame,freshBoard,pieceCandidates,trayPieces)
            }
            if(owned!==bitmap)bitmap.recycle()
            main.post {
                processing=false
                val frame=owned
                val currentBubble=FloatingOverlayService.bubbleBounds()?.let{
                    WbRect(it.left.toDouble()/sw,it.top.toDouble()/sh,it.right.toDouble()/sw,it.bottom.toDouble()/sh)
                }
                if(closed || token!=epoch || !captureReady() || !matches(captured,stamp,sw,sh) || currentBubble!=bubble){
                    frame?.recycle()
                    if(!closed && token==epoch)invalidateFrame("ตำแหน่งหน้าต่างหรือภาพเปลี่ยนระหว่างอ่าน")
                    next(500L);return@post
                }
                frames++
                val analysis=result.getOrNull()
                if(frame==null || analysis==null){
                    frame?.recycle();invalidateFrame("อ่านภาพไม่สำเร็จ");next(600L);return@post
                }
                val (metadata,assessment,attempted,regions,shapes,boardBits,liveFrame,freshBoard,pieceCandidates,trayPieces)=analysis
                val proposal=regions[WbRegion.BOARD]
                if(attempted && freshBoard)boardProbes++
                if(attempted && regions.size>=5)fullTrayProbes++
                if(shapes!=null)maskProbes++
                if(pieceProofGeometry!=metadata.geometry){pieceProof.reset();pieceProofGeometry=metadata.geometry}
                independentCandidates+=pieceCandidates.size
                val provenPieces=pieceProof.offer(pieceCandidates,stamp)
                independentProofs+=provenPieces.size
                if(provenPieces.isNotEmpty())rememberCandidates(frame,provenPieces)
                // Independent repeated piece proofs do not require board occupancy,
                // the user can simply play. Only the three current slots qualify.
                val ordered=pieceCandidates.sortedBy{it.slot}
                val snapshotFull=ordered.map{it.slot}==listOf(0,1,2)&&ordered.all{it.piece in provenPieces}
                if(snapshotFull){
                    val pieces=ordered.map{it.piece}
                    snapshotTray(frame,metadata.geometry.viewport,bubble,WbLiveTarget(captured.geometry,captured.generation),stamp,
                        pieces.map{it.relative},pieces.map{it.shape.serial},"mask:"+pieces.joinToString("|"){it.shape.serial})
                }
                val regionJson=JSONObject()
                regions.forEach{(kind,r)->regionJson.put(kind.name,r.toJson())}
                // Keep distinct logical changes and a periodic heartbeat,
                // not 500ms duplicate stamp/score animation samples that
                // evict earlier recommendations from the bounded report.
                val frameTraceKey="${assessment.state}:${control.controlStatus.mode}:$freshBoard:${pieceCandidates.map{it.piece.shape.serial}}"
                if(record&&(lastFrameTraceKey!=frameTraceKey&&stamp-lastFrameTraceAt>=700L||stamp-lastFrameTraceAt>=3000L)){
                lastFrameTraceKey=frameTraceKey;lastFrameTraceAt=stamp
                trace.event("wb_frame",null,JSONObject().put("schema_version",1).put("stamp_ms",stamp)
                    .put("state",assessment.state.name).put("difference",assessment.difference)
                    .put("control_mode",control.controlStatus.mode.name)
                    .put("captured_width",metadata.capturedWidth).put("captured_height",metadata.capturedHeight)
                    .put("source_width",sw).put("source_height",sh).put("rotation",metadata.geometry.rotation)
                    .put("viewport",metadata.geometry.viewport.toJson()).put("regions",regionJson)
                    .put("probe_attempted",attempted).put("fresh_board",freshBoard).put("mask_detected",shapes!=null)
                    .put("piece_candidates",pieceCandidates.size).put("piece_proofs",provenPieces.size)
                    .put("piece_masks",org.json.JSONArray(pieceCandidates.map{it.piece.shape.serial}))
                    .put("piece_collection_reason",when{provenPieces.isNotEmpty()->"repeated_piece_proof";pieceCandidates.isNotEmpty()->"candidate";else->"no_piece_proof"})
                    .put("collection_reason",when{!attempted->"wait_stable";proposal==null->"board_missing";liveFrame!=null&&control.freshVisionActive->"advisory_frame";regions.size<5->"tray_geometry_missing";shapes==null->"mask_uncertain";else->"candidate"}),sample=true)
                }
                if(assessment.state==WbFrameState.STABLE || (control.assistActive&&assessment.state==WbFrameState.UNCHANGED_TOO_LONG)){
                    accepted++
                    if(attempted&&liveFrame==null){control.captureDiagnostic("precondition_rejected","vision_no_live_frame");control.researchGap();if(control.assistActive)control.clearAssistAdvice("รอกระดานและช่องที่อ่านได้ครบ",keepPlan=true)}
                    if(attempted&&!freshBoard){
                        // While research Auto is armed, one missed grid read
                        // is uncertainty, not evidence to drag or restart.
                        // Clear proof, give the strict target a bounded fresh
                        // rescan; the controller watchdog safely disarms.
                        if(control.researchAutoActive||awaitingAutoStart)control.researchGap()
                        else control.invalidate("กระดานไม่ยืนยัน • เก็บเฉพาะรูปร่าง")
                    }
                    liveFrame?.let{control.accept(it)}
                    if(control.assistActive&&liveFrame!=null){
                        val hint=control.controlStatus.hint
                        FloatingOverlayService.wbShowAssistGhost(this,hint)
                        val displayed=FloatingOverlayService.wbAssistGhostVisible(this)
                        val wk=watchKey()
                        if(!nativeVision&&displayed&&wk!=null&&liveFrame.boardBounds!=null&&liveFrame.trayBounds!=null){
                            assistMotionWatch.begin(wk,SystemClock.elapsedRealtime(),liveFrame.boardBounds,liveFrame.trayBounds)
                        }else assistMotionWatch.reset()
                        // Record exact, current advice in the same MP4/JSON session.
                        // Never report stale plan coordinates as an executed action.
                        val action=control.controlStatus.suggestion
                        val key=if(hint!=null&&action!=null&&hint.target==liveFrame.target&&hint.frameStampMs==liveFrame.capturedAtMs)
                            "${liveFrame.target.generation}:${liveFrame.board}:${liveFrame.masks()}:${hint.placements.firstOrNull()?.order}:${control.controlStatus.plan}" else null
                        if(record&&key!=null&&key!=recordedAssistKey&&action!=null){
                            val details=JSONObject().put("mode","ASSIST").put("capture_sha256",liveFrame.captureSha256)
                                .put("stamp_ms",liveFrame.capturedAtMs).put("slot",action.slot).put("x",action.x).put("y",action.y)
                                .put("expected_board",java.lang.Long.toUnsignedString(action.expectedBoard,16).padStart(16,'0'))
                                .put("empty_finish",hint?.emptyFinish==true).put("is_recommendation",true).put("ghost_displayed",displayed)
                                .put("board",liveFrame.board?.let{java.lang.Long.toUnsignedString(it,16).padStart(16,'0')})
                                .put("masks",org.json.JSONArray(liveFrame.masks().orEmpty().map{it?:JSONObject.NULL}))
                                .put("visible_ghosts",org.json.JSONArray(hint?.placements.orEmpty().map{ghost->
                                    JSONObject().put("order",ghost.order).put("slot",ghost.slot)}))
                                .put("planned_order",org.json.JSONArray(control.controlStatus.plan.mapIndexed{i,step->
                                    JSONObject().put("order",(hint?.placements?.firstOrNull()?.order?:1)+i)
                                        .put("slot",step.slot).put("x",step.x).put("y",step.y)}))
                            trace.event("wb_assist_decision",null,details)
                        }
                        if(key!=null)recordedAssistKey=key
                    }
                    else {assistMotionWatch.reset();FloatingOverlayService.wbHideAssistGhost(this)}
                    val geometry=metadata.geometry
                    if(calibration!=null && calibration?.geometry!=geometry){calibration=null;shapeProof.reset();latestObservation=null}
                    if(attempted){
                        val current=WbCalibration(geometry,1,regions)
                        latestComplete=freshBoard && current.issue(bubble)==null
                        if(latestComplete && calibration?.let{!WbAutoCalibration.compatible(it,current)}==true)calibration=null
                        val confirmed=if(latestComplete)proof.offer(geometry,regions,bubble,stamp)else{proof.reset();null}
                        if(confirmed!=null){
                            // Fallback: full geometry persists across stable probes;
                            // retain the image for human review even with uncertain masks.
                            if(!snapshotFull && trayPieces.size==3 && shapes==null){
                                val partial=(0..2).map{slot->ordered.firstOrNull{it.slot==slot && it.piece in provenPieces}?.piece?.shape?.serial}
                                val key="geometry:"+trayPieces.joinToString("|"){r->
                                    listOf(r.width,r.height).joinToString(","){(it*40).roundToInt().toString()}
                                }+":"+partial.joinToString("|"){it?:"?"}
                                snapshotTray(frame,geometry.viewport,bubble,WbLiveTarget(captured.geometry,captured.generation),stamp,trayPieces,partial,key)
                            }
                            val saved=store.load(geometry)
                            if(saved!=null && WbAutoCalibration.compatible(saved,confirmed))calibration=saved
                            else {
                                val updated=store.save(geometry,confirmed.regions)
                                if(updated!=null){calibration=updated;logCalibration(updated)}
                            }
                        }
                        // Only after two compatible stable full-tray detections,
                        // current capture and bubble foreground proof. Partial or
                        // ambiguous geometry never enters the persistent catalog.
                        val shapeCalibration=current.takeIf{it.shapeIssue(bubble)==null && (freshBoard || store.load(geometry)!=null)}
                        val confirmedShapes=shapeProof.offer(shapeCalibration,shapes,stamp,bubble,shapeOnly=true)
                        if(confirmedShapes && shapes!=null){
                            if(!snapshotFull && shapes.pieces.all{it.rotationToUpright==0})snapshotTray(frame,geometry.viewport,bubble,
                                WbLiveTarget(captured.geometry,captured.generation),stamp,shapes.pieces.map{it.relative},
                                shapes.pieces.map{it.shape.serial},"mask:"+shapes.pieces.joinToString("|"){it.shape.serial})
                            shapeProofs++
                            if(latestComplete && calibration!=null && boardBits!=null)latestObservation=WbReadOnlyObservation(metadata,boardBits,shapes)
                            else latestObservation=null
                            rememberShapes(frame,shapes)
                        }else latestObservation=null
                    }
                    // Don't repaint a prior proposal over a later frame. A failed
                    // probe also replaces the old proposal; a non-probe may keep it.
                    if(attempted || preview==null || preview?.capture?.geometry!=geometry || preview?.bubble!=bubble){
                        clearPreview();preview=WbPreview(metadata,frame,proposal,bubble,regions)
                    }else frame.recycle()
                    report(when {
                        awaitingAutoStart -> "Auto • รอกระดานและถาดที่ยืนยันได้"
                        assistDisplayActive || control.researchAutoActive || control.controlStatus.state==com.wutflow.app.block.control.WbControlState.SAFE_PAUSE -> control.controlStatus.message
                        latestComplete && calibration!=null -> "กรอบพร้อม ✓ เล่นต่อได้ตามปกติ"
                        latestComplete -> "พบกระดานและบล็อกครบ 3 ชิ้น • กำลังยืนยัน"
                        preview?.proposal!=null && calibration!=null -> "บันทึกกรอบแล้ว • กำลังอ่านภาพ"
                        preview?.proposal!=null -> "พบกระดาน • อ่านบล็อกแต่ละชิ้น"
                        else -> "ยังไม่พบกระดาน • เปิดเกมให้เห็นทั้งกระดาน"
                    })
                }else{
                    control.captureDiagnostic("capture_wait",if(assessment.state==WbFrameState.UNCHANGED_TOO_LONG)"image_unchanged_too_long" else "frame_unstable")
                    control.researchMotion();if(control.assistActive)control.clearAssistAdvice("กำลังอ่านหลังเคลื่อนบล็อก",keepPlan=true)
                    assistMotionWatch.reset();FloatingOverlayService.wbHideAssistGhost(this)
                    frame.recycle()
                    shapeProof.reset();latestObservation=null
                    latestComplete=false
                    if(assessment.state!=WbFrameState.UNCHANGED_TOO_LONG){
                        proof.reset();latestComplete=false;clearPreview()
                    }
                    report(if(control.controlStatus.state==com.wutflow.app.block.control.WbControlState.SAFE_PAUSE)control.controlStatus.message
                    else if(awaitingAutoStart)"Auto • รอภาพเกมนิ่งก่อนเริ่มลาก" else when(assessment.state){
                        WbFrameState.BLACK_OR_FLAT -> "ภาพดำ • กลับเข้าเกมที่เปิดไว้"
                        WbFrameState.STALE -> "กำลังรอภาพใหม่"
                        WbFrameState.UNCHANGED_TOO_LONG -> if(preview?.proposal!=null && calibration==null)
                            "พบกระดาน • อ่านรูปร่างที่เหลือได้"
                            else "ภาพนิ่งนาน • เล่นเกมต่อได้ตามปกติ"
                        else -> "กำลังอ่านภาพ… เล่นต่อได้ตามปกติ"
                    })
                }
                val steady=assessment.state==WbFrameState.STABLE||control.assistActive&&assessment.state==WbFrameState.UNCHANGED_TOO_LONG
                next(if(assistDisplayActive){if(control.controlStatus.hint!=null&&steady)if(canWatchGhost())WbAssistMotionWatch.FIRST_POLL_MS else if(nativeVision)WbAssistMotionWatch.POLL_MS else assistPace.ghostDwellMs else if(steady)assistPace.stableDelayMs else assistPace.changingDelayMs}else if(control.researchAutoActive||awaitingAutoStart)if(steady)350L else 180L else if(steady)450L else 250L)
            }
        }
    }
    /** Capture the union of the three measured piece rects, without score,
     * board, ads, app chrome or overlay. The fully accepted viewport is the
     * source, and only a successful durable candidate advances dedup. */
    private fun snapshotTray(frame:Bitmap,viewport:WbRect,bubble:WbRect,target:WbLiveTarget,stamp:Long,
        pieces:List<WbRect>,masks:List<String?>,key:String){
        if(fullBoardPhotos||record||closed||pieces.size!=3||masks.size!=3||pieces.any{!it.valid}||stamp<=0)return
        val rect=WbRect((pieces.minOf{it.left}-.004).coerceAtLeast(0.0),(pieces.minOf{it.top}-.004).coerceAtLeast(0.0),
            (pieces.maxOf{it.right}+.004).coerceAtMost(1.0),(pieces.maxOf{it.bottom}+.004).coerceAtMost(1.0))
        if(!rect.valid||rect.width*rect.height>.25||viewport.within(rect).overlaps(bubble)||!snapshots.reserve(key))return
        val crop=runCatching{
            val x=ceil(rect.left*frame.width).toInt();val y=ceil(rect.top*frame.height).toInt()
            val w=floor(rect.right*frame.width).toInt()-x;val h=floor(rect.bottom*frame.height).toInt()-y
            require(w>=8&&h>=8)
            Bitmap.createBitmap(frame,x,y,w,h).also{require(it!==frame)}
        }.getOrNull()
        if(crop==null){snapshots.finish(key,false);return}
        // Queue the already accepted crop immediately. The control worker drains
        // accepted work even if the user stops WB while PNG encoding is running.
        control.recordTraySnapshot(target,stamp,masks,crop){saved->
            snapshots.finish(key,saved)
            if(!closed&&saved)report(status)
        }
    }

    private fun rememberShapes(frame:Bitmap,tray:WbFullTray)=remember(frame,tray.pieces,tray)
    private fun rememberCandidates(frame:Bitmap,pieces:List<WbPieceCandidate>)=remember(frame,pieces,null)
    private fun remember(frame:Bitmap,pieces:List<WbPieceCandidate>,tray:WbFullTray?){
        val state=shapeState?:return
        if(savingShapes || closed || (tray!=null&&state.lastBatchKey==tray.key))return
        val fresh=pieces.distinctBy{it.shape.id}.filter{it.shape.id !in state.records}
        if(tray==null && fresh.isEmpty())return
        if(state.records.size+fresh.size>WbShapeLedger.MAX_SHAPES){shapeSaveFailures++;report("คลังรูปร่างเต็ม • เก็บแบบใหม่ไม่ได้");return}
        val crops=linkedMapOf<String,Bitmap>()
        for(piece in fresh){
            val crop=WbShapeRegistryStore.cropPiece(frame,piece)
            if(crop==null){
                shapeSaveFailures++;trace.event("wb_shape_crop_failed",null,JSONObject().put("reason","invalid_crop"))
                crops.values.forEach{it.recycle()};return
            }
            crops[piece.shape.id]=crop
        }
        savingShapes=true
        val at=System.currentTimeMillis()
        worker.execute{
            val saved=try{if(tray!=null)shapeStore.observe(tray,at,crops) else shapeStore.observeCandidates(fresh,at,crops)}finally{crops.values.forEach{it.recycle()}}
            main.post{
                savingShapes=false
                if(closed)return@post
                if(saved!=null){
                    // A user review can have committed between worker completion
                    // and this main callback. Reload under the store lock.
                    shapeState=shapeStore.snapshot();updateControlMasks()
                    trace.event(if(tray==null)"wb_piece_discovery" else "wb_shape_batch",null,JSONObject().put("new_shapes",fresh.size).put("pending",pendingShapes)
                        .put("distinct_full_tray_observations",observedShapeBatches))
                    // Existing overlay may offer newly pending masks on game screen.
                    report(status)
                }else {shapeSaveFailures++;report("เก็บรูปร่างไม่สำเร็จ • ไม่ส่งข้อมูล")}
            }
        }
    }
    private fun grayscale(bitmap:Bitmap,limit:Int):Triple<Int,Int,IntArray>{
        val (w,h,rgb)=scaledPixels(bitmap,limit)
        return Triple(w,h,toGray(rgb))
    }
    private fun toGray(rgb:IntArray)=IntArray(rgb.size){i->
        val p=rgb[i];((p shr 16 and 255)*77+(p shr 8 and 255)*150+(p and 255)*29) shr 8
    }
    private fun scaledPixels(bitmap:Bitmap,limit:Int):Triple<Int,Int,IntArray>{
        val factor=minOf(1.0,limit.toDouble()/max(bitmap.width,bitmap.height))
        val w=(bitmap.width*factor).roundToInt().coerceAtLeast(2)
        val h=(bitmap.height*factor).roundToInt().coerceAtLeast(2)
        val image=Bitmap.createScaledBitmap(bitmap,w,h,true)
        return try {
            val data=IntArray(w*h)
            image.getPixels(data,0,w,0,0,w,h)
            Triple(w,h,data)
        }finally{if(image!==bitmap)image.recycle()}
    }
    fun logCalibration(profile:WbCalibration){
        calibration=profile
        val j=JSONObject()
        profile.regions.forEach{(region,r)->j.put(region.name,r.toJson())}
        trace.event("calibration_saved",null,JSONObject().put("schema_version",1).put("layout_revision",profile.layoutRevision).put("regions",j))
    }
}
