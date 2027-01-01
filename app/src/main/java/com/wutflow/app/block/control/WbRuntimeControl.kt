package com.wutflow.app.block.control

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.wutflow.app.block.WbCloudQueue
import com.wutflow.app.block.WbFullTray
import com.wutflow.app.block.WbRect
import com.wutflow.app.block.WbTrayProposal
import com.wutflow.app.block.model.*
import com.wutflow.app.block.simulator.*
import java.io.File
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Actual integration facade. Instantiate one per active WB capture runtime.
 * analyzeStable: vision worker after current crop/board/overlay checks;
 * accept: main looper only after final target/freshness/bubble validation.
 * Observation I/O runs on a bounded dedicated queue, independent of input.
 * Unknown shape confirmation stays with the existing WB shape registry.
 */
internal class WbRuntimeControl(context:Context,private val profileId:String,
    private val gamePackage:String,onStatus:(WbControlStatus)->Unit={},private val evidenceWarning:(String)->Unit={},
    private val fullBoardPhotos:Boolean=false,private val onDiagnostic:(org.json.JSONObject)->Unit={}){
    private val app=context.applicationContext
    private val root=File(app.filesDir,"wb-control-v1/"+WbModelFormat.sha256(profileId.toByteArray(Charsets.UTF_8)))
    private val key:PublicKey?=runCatching {
        // Reuse the APK-pinned WutFlow v3 owner release trust, with a strict
        // distinct wb_weights / wb_live_play_gate manifest domain.
        val der=app.assets.open("release-public-v3.der").use{it.readBytes()}
        require(der.size in 32..2048)
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
    }.getOrNull()
    private val main=Handler(Looper.getMainLooper())
    private val signedCorpus=WbCorpusStore(File(root,"corpus.bin"),WbCorpusVerifier(key))
    private val models=WbModelRegistry(File(root,"model-state.bin"),WbModelVerifier(key))
    private val gates=WbFieldGateStore(File(root,"field-gate.bin"),key)
    private val templates=WbGameOverTemplateStore(File(root,"game-over-template.bin"),key,profileId,gamePackage)
    @Volatile private var gameOverTemplate:WbGameOverTemplate?=templates.load()
    private val store=WbTransitionStore(File(root,"observations"),onEvidenceBudget={warnEvidence("พื้นที่ภาพหลักฐานเต็ม • เก็บข้อมูลโครงสร้างเท่านั้น")})
    private val worker=ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue<Runnable>(8))
    private val session=UUID.randomUUID().toString()
    private val diagnosticWorker=ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue<Runnable>(32))
    private val diagnostics=WbAutoDiagnostics(session,profileId,save={row->
        // Do not lose a terminal diagnostic behind PNG encoding or a large
        // reconcile batch. All writes stay app-private and off the UI thread.
        try{diagnosticWorker.execute{
            if(store.appendRecord(row))reconcile() else evidenceWarning("เก็บรายงาน Auto ไม่สำเร็จ")
        }}catch(_:java.util.concurrent.RejectedExecutionException){evidenceWarning("คิวรายงาน Auto เต็ม")}
    },trace=onDiagnostic)
    private val installationId=app.getSharedPreferences("wb-installation-v1",Context.MODE_PRIVATE).let{p->
        p.getString("id",null)?:UUID.randomUUID().toString().also{p.edit().putString("id",it).commit()}
    }
    fun fieldScope(compat:WbModelCompatibility):WbPlayExpectations?=WbAndroidGesturePort(gamePackage).currentTarget()?.let{
        WbPlayExpectations(compat,installationId,gamePackage,it.geometrySha256)
    }
    @Volatile private var localConfirmed=emptySet<String>()
    @Volatile private var signedConfirmed=emptySet<String>()
    private val confirmed get()=localConfirmed+signedConfirmed
    @Volatile private var lastTrace:String?=null
    private val refreshTicket=java.util.concurrent.atomic.AtomicLong(0)
    @Volatile var knowledgeStatus:String="ยังไม่มีชุดข้อมูลที่ยืนยัน"
        private set
    @Volatile private var corpus:VerifiedCorpus?=null
    @Volatile private var compatibility:WbModelCompatibility?=null
    @Volatile private var installedGate:WbInstalledGate?=null
    @Volatile private var model:WbVerifiedModel?=null
    @Volatile private var closed=false
    // This explicit mode uses the owner's stated line-clear hypothesis and
    // current independently read geometry. It has NO Auto gesture permit.
    @Volatile private var advisoryMode=false
    @Volatile private var observationTargetMode=true
    // An Auto+MP4 session keeps its game-window identity for recording
    // after input is disarmed. This does NOT keep any gesture permit.
    @Volatile private var strictMovieCapture=false
    private fun observationTarget()=observationTargetMode&&!strictMovieCapture
    fun captureTarget()=com.wutflow.app.HarvestAccess.wbTarget(gamePackage,observationTarget())
    fun captureDiagnostic(type:String,reason:String){
        if(!researchAutoPending&&!autoActive&&type !in setOf("auto_stop","capture_failure"))return
        diagnostics.record(wbAutoEvent(type,reason,WbAndroidControlClock.elapsedMs(),
            if(researchAutoPending)"PENDING_AUTO" else controller.status.mode.name,controller.status.state.name))
    }
    @Volatile private var advisoryObserved=emptySet<String>()
    val assistActive get()=advisoryMode
    @Volatile private var autoActive=false
    @Volatile private var researchAutoMode=false
    @Volatile private var researchStart:WbResearchAutoStart?=null
    val researchAutoPending get()=researchStart!=null
    val researchAutoActive get()=researchAutoMode
    val readOnlyResearchActive get()=!autoActive||researchAutoMode
    val freshVisionActive get()=advisoryMode||researchAutoMode||researchAutoPending
    @Volatile private var assistPace=WbAssistPace.BALANCED
    fun setAssistPace(value:WbAssistPace){
        if(value==assistPace)return
        assistPace=value
        if(advisoryMode)controller.clearAssistAdvice("ปรับความเร็วคิด • คิดแผนใหม่")
    }
    private val vision=WbVisionControlBridge(profileId)
    private val researchGate=WbResearchFrameGate()
    private val researchGapPending=java.util.concurrent.atomic.AtomicBoolean(false)
    private val transitionRecorder=WbObserveTransitions(session,{WbControlShape.parse(it)!=null},WbTransitionSink{t->
        store.append(t).also{if(!it)warnEvidence("พื้นที่ข้อมูล WB เต็มหรือบันทึกไม่สำเร็จ")}
    },{r,images->store.appendRecord(r,images).also{if(!it)warnEvidence("พื้นที่ข้อมูล WB เต็มหรือบันทึกไม่สำเร็จ")}})
    @Volatile var fullBoardPhotoCount=0
        private set
    private var photoWarningAt=0L
    private val batches=WbObservedBatches(session,{WbControlShape.parse(it)!=null},{r,images->
        store.appendRecord(r,images,requireEvidence=fullBoardPhotos).also{if(!it&&!fullBoardPhotos)warnEvidence("พื้นที่ข้อมูล WB เต็มหรือบันทึกไม่สำเร็จ")}
    },captureEveryBatch=fullBoardPhotos,onPhotoSaved={
        fullBoardPhotoCount++
        // Put this crop and its parent into the existing persistent Cloud
        // queue immediately; its sender still waits for the parent receipt.
        reconcile()
    },onPhotoFailed={
        val now=WbAndroidControlClock.elapsedMs()
        if(photoWarningAt==0L||now-photoWarningAt>=5000L){
            photoWarningAt=now
            warnEvidence("เก็บภาพกระดานและถาดไม่สำเร็จ • รอภาพชัดหรือพื้นที่")
        }
    })
    @Volatile private var gameOver=WbGameOverEvidence(session,gameOverTemplate?.let{setOf(it.templateSha256)}.orEmpty(),{it in confirmed},{r,images->store.appendRecord(r,images)})
    private val planner=WbAdaptiveBatchPlanner(context={
        val verified=corpus
        val compat=compatibility
        if((advisoryMode||researchAutoMode) && (verified==null || compat==null || verified.profileId!=profileId ||
            verified.shapes.any{it.mask !in confirmed} || advisoryObserved.any{it !in verified.shapes.map{s->s.mask}})){
            val masks=(confirmed+advisoryObserved).sorted()
            if(masks.isEmpty())null else WbSearchContext(profileId,"assist-hypothesis-v1:"+WbModelFormat.sha256(masks.joinToString("|").toByteArray()),
                masks.map(SimShape::parse),EvalWeights(),assistPace,WbComboPolicy(2),allowPlanMemory=advisoryMode&&!researchAutoMode)
        }else if(verified==null || compat==null || verified.profileId!=profileId || verified.shapes.any{it.mask !in confirmed})null
        else{
            val active=model
            WbSearchContext(profileId,listOf(compat.ruleSha256,compat.registrySha256,compat.datasetSha256.orEmpty(),
                active?.manifest?.version?.toString()?:"baseline").joinToString(":"),
                verified.shapes,EvalWeights(active?.weights?.let{w->EvalWeights.FEATURE_NAMES.map{w.getValue(it)}}?:EvalWeights.DEFAULT),if(advisoryMode||researchAutoMode)assistPace else null,
                if(advisoryMode||researchAutoMode)WbComboPolicy(2) else null,allowPlanMemory=advisoryMode&&!researchAutoMode)
        }
    },trace={lastTrace=it},planCache=WbExactPlanCache(File(app.noBackupFilesDir,
        "wb-plan-memory-v1/"+WbModelFormat.sha256(("$gamePackage|$profileId").toByteArray(Charsets.UTF_8)))))
    private val livePort=WbAndroidGesturePort(gamePackage,observation={observationTarget()},
        gestureEnabled={autoActive&&!observationTargetMode},diagnostic={request,reason->
            diagnostics.record(wbAutoEvent("gesture_platform",reason,WbAndroidControlClock.elapsedMs(),
                WbLiveMode.AUTO_PLAY.name,request=request))
        })
    private val controller=WbLiveController(WbAndroidControlClock,livePort,planner,{it in confirmed || ((advisoryMode||researchAutoMode) && it in advisoryObserved)},onStatus={status->
        autoActive=status.mode==WbLiveMode.AUTO_PLAY
        observationTargetMode=!autoActive&&!researchAutoPending
        if(status.mode!=WbLiveMode.AUTO_PLAY)researchAutoMode=false
        if(status.mode!=WbLiveMode.ASSIST){advisoryMode=false;if(!researchAutoMode)advisoryObserved=emptySet()}
        if(Looper.myLooper()==Looper.getMainLooper())onStatus(status)else main.post{onStatus(status)}},onDiagnostic=diagnostics::record)
    private fun warnEvidence(message:String){
        evidenceWarning(message)
        main.post{if(!closed&&researchAutoMode)controller.invalidate("หยุดเล่นเอง • "+message)}
    }
    val controlStatus get()=controller.status
    val corpusReady get()=corpus!=null && compatibility!=null
    val fieldGateReady get()=installedGate!=null && corpusReady
    fun latestSearchTrace():String?=lastTrace
    fun confirmedFromSignedCorpus(mask:String)=mask in signedConfirmed
    fun currentFieldScope():WbPlayExpectations?=compatibility?.let(::fieldScope)
    val activeModelVersion get()=model?.manifest?.version

    /** Main runtime supplies status from the actual local shape ledger. */
    fun updateConfirmedMasks(masks:Set<String>){
        localConfirmed=masks.filter{WbControlShape.parse(it)!=null}.toSet()
        if(corpus?.shapes?.map{it.mask}?.toSet()?.let{it!=confirmed}==true){
            corpus=null;compatibility=null;model=null;installedGate=null;lastTrace=null
            knowledgeStatus="คลังใหม่ยังไม่ผ่านการยืนยัน"
            controller.invalidate("คลังรูปร่างเปลี่ยน • ต้องยืนยันกติกาใหม่")
        }
    }
    /** There is no unsigned caller-visible rule/corpus activation path. */
    private fun applySignedCorpus(value:WbVerifiedCorpus):Boolean{
        val verified=value.result.corpus
        val compat=value.compatibility
        if(!value.result.report.ready || verified==null || verified.profileId!=profileId ||
            compat.profileId!=profileId || !localConfirmed.all{it in value.masks})return false
        val nextModel=models.active(compat)
        val planContextChanged=compatibility!=compat ||
            corpus?.shapes?.map{it.mask}?.sorted()!=verified.shapes.map{it.mask}.sorted() ||
            model!=nextModel
        signedConfirmed=value.masks
        corpus=verified;compatibility=compat;model=nextModel
        installedGate=fieldScope(compat)?.let{gates.open(it,System.currentTimeMillis())}
        knowledgeStatus="กติกาและคลังผ่านการยืนยัน • พร้อมแนะนำ"
        // Refresh never auto-starts. An explicit read-only assist may continue
        // after invalidating any cached plan with the updated corpus.
        when {
            advisoryMode -> if(planContextChanged)controller.clearAssistAdvice("ปรับคลังข้อมูล • คิดแผนใหม่")
            autoActive -> if(planContextChanged)controller.invalidate("คลังข้อมูลเปลี่ยน • เริ่ม Auto ใหม่เมื่อพร้อม")
            !researchAutoPending&&controller.status.state!=WbControlState.SAFE_PAUSE -> controller.beginObserve(false)
        }
        return true
    }
    /** Restore exact cached signed proof while offline. Recheck after local
     * registry changes, not just because a previous status said ready. */
    fun restoreKnowledge(){enqueue{
        val value=signedCorpus.load(profileId,localConfirmed)?:return@enqueue
        main.post{if(!closed)applySignedCorpus(value)}
    }}
    /** Authenticated immutable corpus/model refresh. Scope tokens stay inside
     * existing cloud queue callbacks; no UI/log/remote key or executable. */
    fun refreshKnowledge(notify:(String)->Unit={}){
        val ticket=refreshTicket.incrementAndGet()
        knowledgeStatus="กำลังตรวจชุดข้อมูลที่ลงนาม"
        notify(knowledgeStatus)
        main.postDelayed({
            if(!closed && refreshTicket.compareAndSet(ticket,ticket+1) && knowledgeStatus=="กำลังตรวจชุดข้อมูลที่ลงนาม"){
                knowledgeStatus="ยังไม่เชื่อมสิทธิ์ชุดข้อมูลหรือหมดเวลาติดต่อคลาวด์";notify(knowledgeStatus)
            }
        },25_000L)
        WbCloudQueue.withDatasetAccess(app){token->
            val result=runCatching{
                val p=WbHttpsModelSource(CLOUD_ORIGIN){token}.fetchCorpus(profileId)
                signedCorpus.install(p,profileId,localConfirmed)?:error("ไม่ผ่านลายเซ็น/กติกา/คลัง")
            }
            main.post{
                if(closed || refreshTicket.get()!=ticket)return@post
                refreshTicket.incrementAndGet()
                val value=result.getOrNull()
                if(value==null || !applySignedCorpus(value)){
                    knowledgeStatus="ยังไม่มีชุดข้อมูลที่ยืนยันหรือดาวน์โหลดไม่ได้"
                    notify(knowledgeStatus);return@post
                }
                notify(knowledgeStatus)
                WbCloudQueue.withModelAccess(app){modelToken->
                    val loaded=refreshModel(CLOUD_ORIGIN){modelToken}
                    main.post{if(!closed)notify(if(loaded is WbModelRegistry.InstallResult.Installed)"อัปเดตสมองที่ลงนามแล้ว" else "ใช้สมองเดิม/สูตรพื้นฐาน")}
                }
            }
        }
    }
    /** User/authorized operator selects inert signed ZIP via document picker. */
    fun importCorpus(uri:Uri):Boolean{
        if(uri.scheme!="content")return false
        val p=runCatching{app.contentResolver.openInputStream(uri)?.use{WbCorpusPackage.readZip(it)}}.getOrNull()?:return false
        val value=signedCorpus.install(p,profileId,localConfirmed)?:return false
        main.post{if(!closed)applySignedCorpus(value)}
        return true
    }
    /** Data-only verified import; never changes gameplay mode. */
    fun installModel(p:WbModelPackage):WbModelRegistry.InstallResult{
        val compat=compatibility ?:return WbModelRegistry.InstallResult.Rejected("ยังไม่ยืนยันกติกา/คลัง")
        val result=models.install(p,compat)
        if(result is WbModelRegistry.InstallResult.Installed&&model!=result.model){
            planner.cancel();model=result.model
            if(autoActive)controller.invalidate("สมองเปลี่ยน • เริ่ม Auto ใหม่เมื่อพร้อม")
            else if(advisoryMode)controller.clearAssistAdvice("ปรับสมอง • คิดแผนใหม่")
        }
        return result
    }
    fun rollbackModel():Boolean{
        val compat=compatibility?:return false
        val rolled=models.rollback(compat)?:return false
        if(model!=rolled){
            planner.cancel();model=rolled
            if(autoActive)controller.invalidate("สมองย้อนรุ่น • เริ่ม Auto ใหม่เมื่อพร้อม")
            else if(advisoryMode)controller.clearAssistAdvice("ปรับสมอง • คิดแผนใหม่")
        }
        return true
    }
    /** Call on a background thread only after opt-in with authorized existing
     * cloud token. Exact signed artifact still required. */
    fun refreshModel(origin:String,scopedBearer:()->String?):WbModelRegistry.InstallResult=runCatching{
        installModel(WbHttpsModelSource(origin,scopedBearer).fetch(profileId))
    }.getOrElse{WbModelRegistry.InstallResult.Rejected(it.message?:"โหลดโมเดลไม่ได้")}

    fun installFieldGate(p:WbFieldGatePackage,scope:WbPlayExpectations):Boolean{
        if(corpus==null || scope.modelCompatibility!=compatibility || scope!=fieldScope(scope.modelCompatibility))return false
        installedGate=gates.install(p,scope,System.currentTimeMillis())?:return false
        return true
    }
    /** Operator picks a signed ZIP through Android ACTION_OPEN_DOCUMENT.
     * No raw path or external intent can directly enable a gesture.
     * Call on background I/O, then return to exact game before the explicit Start Auto tap. */
    fun importFieldGate(uri:Uri,scope:WbPlayExpectations):Boolean {
        if(uri.scheme!="content" || corpus==null || scope.modelCompatibility!=compatibility ||
            scope.installationId!=installationId || scope.gamePackage!=gamePackage)return false
        // The document picker may temporarily own foreground; certificate still
        // binds the pre-picker exact saved scope and is rechecked at beginAuto.
        val p=runCatching{app.contentResolver.openInputStream(uri)?.use{WbFieldGatePackage.readZip(it)}}.getOrNull()?:return false
        installedGate=gates.install(p,scope,System.currentTimeMillis())?:return false
        return true
    }
    /** A real signed positive UI template can be imported BEFORE corpus
     * validation to collect actual game-over evidence. No unsigned allowlist.
     */
    fun importGameOverTemplate(uri:Uri):Boolean{
        if(uri.scheme!="content")return false
        val p=runCatching{app.contentResolver.openInputStream(uri)?.use{WbGameOverTemplatePackage.readZip(it)}}.getOrNull()?:return false
        val template=templates.install(p)?:return false
        gameOverTemplate=template
        gameOver=WbGameOverEvidence(session,setOf(template.templateSha256),{it in confirmed},{r,images->store.appendRecord(r,images)})
        return true
    }
    /** Always explicit fresh local tap; rejected if field gate absent. */
    fun beginAuto():Boolean{
        researchStart=null;researchAutoMode=false;advisoryMode=false;advisoryObserved=emptySet();observationTargetMode=false
        com.wutflow.app.HarvestAccess.resetWbObservationIdentity()
        captureTarget()?.geometry?.let{diagnostics.begin(it);diagnostics.record(wbAutoEvent("auto_requested","signed_auto_tap",WbAndroidControlClock.elapsedMs(),"PENDING_AUTO"))}
        val gate=installedGate?.certificate
        return controller.beginAuto(gate,gate?.scope)
    }
    /** Explicit local tap only. Switch capture to the strict observation
     * target before requesting projection, but do not bind the actual
     * gesture permit until after consent and first valid game frame. */
    fun armResearchAuto(geometry:com.wutflow.app.block.WbGeometry,liftY:Double,recordMovie:Boolean=false):Boolean{
        if(closed||geometry.packageId!=gamePackage)return false
        diagnostics.begin(geometry)
        diagnostics.record(wbAutoEvent("auto_requested","explicit_local_tap",WbAndroidControlClock.elapsedMs(),"PENDING_AUTO"))
        if(com.wutflow.app.HarvestAccess.wbTarget(gamePackage,false)?.geometry!=geometry){
            diagnostics.record(wbAutoEvent("start_rejected","target_changed",WbAndroidControlClock.elapsedMs(),"PENDING_AUTO"))
            return false
        }
        val request=WbResearchAutoStart.fromExplicitTap(geometry,liftY,WbAndroidControlClock.elapsedMs())?:run{
            diagnostics.record(wbAutoEvent("start_rejected","invalid_request",WbAndroidControlClock.elapsedMs(),"PENDING_AUTO"))
            return false
        }
        strictMovieCapture=recordMovie
        researchAutoMode=false;advisoryMode=false;advisoryObserved=emptySet()
        researchStart=request
        controller.beginObserve(false)
        observationTargetMode=false
        com.wutflow.app.HarvestAccess.resetWbObservationIdentity()
        return true
    }
    private fun completeResearchStart(frame:WbLiveFrame,now:Long){
        val request=researchStart?:return
        when(request.review(frame,livePort.currentTarget(),now)){
            WbResearchAutoStart.Result.WAIT -> {
                diagnostics.record(wbAutoEvent("start_wait","frame_guard",now,"PENDING_AUTO",frame=frame))
                return
            }
            WbResearchAutoStart.Result.REJECT -> {
                diagnostics.record(wbAutoEvent("start_rejected","frame_target_or_age",now,"PENDING_AUTO",frame=frame))
                researchStart=null
                controller.rejectResearchStart("ไม่ยืนยันหน้าจอหลังขอสิทธิ์ Auto • กดเริ่มใหม่")
            }
            WbResearchAutoStart.Result.READY -> {
                diagnostics.record(wbAutoEvent("start_bound","first_frame_guard",now,"PENDING_AUTO",frame=frame))
                researchStart=null
                advisoryMode=false;researchAutoMode=true;advisoryObserved=emptySet();observationTargetMode=false
                if(!controller.beginResearch(request.liftY,frame.target))researchAutoMode=false
            }
        }
    }
    fun beginAssist():Boolean{
        if(closed)return false
        researchStart=null;researchAutoMode=false;advisoryMode=true;advisoryObserved=emptySet();observationTargetMode=true
        controller.beginObserve(true);return true
    }
    fun observeOnly(){researchStart=null;researchAutoMode=false;advisoryMode=false;advisoryObserved=emptySet();observationTargetMode=true;controller.beginObserve(false)}
    fun clearAssistAdvice(reason:String,keepPlan:Boolean=false)=controller.clearAssistAdvice(reason,keepPlan)
    fun researchMotion(){controller.researchUnsettled();enqueue{researchGate.reset()}}
    fun researchGap(){controller.researchUnsettled();enqueue{researchGate.reset();transitionRecorder.gap();batches.gap()}}
    fun stopInput(){researchStart=null;controller.stop()}
    fun tick(){
        if(researchStart?.expired(WbAndroidControlClock.elapsedMs())==true){
            captureDiagnostic("start_rejected","start_deadline")
            researchStart=null
            controller.rejectResearchStart("หมดเวลารอเริ่ม Auto • กดเริ่มใหม่")
        }
        controller.tick()
    }

    /** Worker-side call, current crop only. Do not call on stale/flat frames. */
    fun analyzeStable(target:WbLiveTarget,viewport:WbRect,originalStampMs:Long,w:Int,h:Int,gray:IntArray,
        board:WbRect,tray:WbTrayProposal.Candidate?,full:WbFullTray?,bubble:WbRect):WbLiveFrame?{
        if(closed)return null
        val at=WbAndroidControlClock.captureElapsedMs(originalStampMs)?:return null
        return vision.capture(target,viewport,at,w,h,gray,board,tray,full,bubble,installedGate?.guard,gameOverTemplate)
    }
    fun analyzeAdvisory(target:WbLiveTarget,viewport:WbRect,originalStampMs:Long,w:Int,h:Int,
        rgb:IntArray,gray:IntArray,board:WbRect,bubble:WbRect,candidates:List<com.wutflow.app.block.WbPieceDiscovery.Candidate>):WbLiveFrame?{
        if(closed||!readOnlyResearchActive)return null
        val at=WbAndroidControlClock.captureElapsedMs(originalStampMs)?:return null
        return WbAssistVision.capture(target,viewport,at,w,h,rgb,gray,board,bubble,candidates)
    }
    fun refreshAdvisory(previous:WbLiveFrame,target:WbLiveTarget,viewport:WbRect,originalStampMs:Long,w:Int,h:Int,rgb:IntArray,bubble:WbRect):WbLiveFrame?{
        if(closed||!advisoryMode)return null
        val at=WbAndroidControlClock.captureElapsedMs(originalStampMs)?:return null
        return WbAssistVision.exactRefresh(previous,target,viewport,at,w,h,rgb,bubble)
    }
    fun resetVision(){vision.reset()} // worker thread, before new epoch
    /** Main-side call, only after WbRuntime final foreground validation. */
    fun accept(frame:WbLiveFrame,gameOverMatch:WbGameOverTemplateMatch?=null){
        if(closed)return
        if(frame.target!=livePort.currentTarget()){captureDiagnostic("precondition_rejected","capture_target_changed");return}
        val acceptedAt=WbAndroidControlClock.elapsedMs()
        if(!frame.validCapture(acceptedAt)){captureDiagnostic("precondition_rejected","capture_invalid");return}
        completeResearchStart(frame,acceptedAt)
        // A rejected/expired request may switch back to observation identity;
        // the unreconciled strict frame is no longer eligible.
        if(frame.target!=livePort.currentTarget())return
        if(advisoryMode||researchAutoMode)advisoryObserved=frame.masks()?.filterNotNull()?.toSet().orEmpty()
        val assisting=advisoryMode
        val research=researchAutoMode
        val wasPending=controller.activeResearchAction
        if(assisting||research)controller.onFrame(frame)
        val hint=controller.status.hint
        val advice=controller.status.suggestion?.takeIf{
            advisoryMode&&hint!=null&&hint.target==frame.target&&hint.frameStampMs==frame.capturedAtMs
        }
        val issued=if(research&&wasPending==null&&controller.status.state==WbControlState.EXECUTING)controller.activeResearchAction else null
        val researchFrame=frame.copy(advice=advice?:issued)
        enqueue{
            if(researchGapPending.getAndSet(false)){researchGate.reset();transitionRecorder.invalidate();batches.invalidate()}
            if(researchFrame.surface==WbSurface.GAME_OVER){researchGate.reset();transitionRecorder.invalidate();batches.invalidate();gameOver.observe(researchFrame,gameOverMatch?:researchFrame.gameOverMatch,acceptedAt)}
            else if(researchGate.accept(researchFrame,acceptedAt)){
                val scored=researchFrame.copy(scoreStable=researchGate.scoreStable)
                transitionRecorder.observe(scored,acceptedAt);batches.observe(scored,acceptedAt)
            }
            else if(!researchFrame.usable(acceptedAt)||researchFrame.masks()==null){transitionRecorder.gap();batches.gap()}
            if(acceptedAt-lastFrameReconcileMs>=2000L){lastFrameReconcileMs=acceptedAt;reconcile()}
        }
        if(!assisting&&!research)controller.onFrame(frame)
    }
    private var lastFrameReconcileMs=0L
    private var snapshotSequence=0
    fun recordTraySnapshot(target:WbLiveTarget,stamp:Long,masks:List<String?>,crop:android.graphics.Bitmap,done:(Boolean)->Unit){
        if(closed||target.geometry.packageId!=gamePackage||stamp<=0||masks.size!=3||masks.filterNotNull().any{WbControlShape.parse(it)==null}){crop.recycle();done(false);return}
        try{worker.execute{
            val saved=runCatching{
                val pixels=IntArray(crop.width*crop.height)
                crop.getPixels(pixels,0,crop.width,0,0,crop.width,crop.height)
                val png=WbTrayPng.encode(crop.width,crop.height,pixels)?:error("tray image too large")
                val digest=WbModelFormat.sha256(png)
                val record=org.json.JSONObject().put("schema",1).put("game_id","wb").put("source","real")
                    .put("review_status","needs_validation").put("provenance","observed_tray_snapshot")
                    .put("session_id",session).put("profile_id",profileId).put("game_package",gamePackage)
                    .put("geometry_sha256",target.geometrySha256).put("sequence",snapshotSequence)
                    .put("masks",org.json.JSONArray(masks.map{it?:org.json.JSONObject.NULL}))
                    .put("stamp_ms",stamp).put("capture_sha256",digest).put("capture_evidence_sha256",digest)
                if(!store.appendRecord(record,mapOf("capture" to png)))false else{snapshotSequence++;reconcile();true}
            }.getOrDefault(false)
            crop.recycle()
            main.post{done(saved);if(!saved)evidenceWarning("เก็บภาพถาด WB ไม่สำเร็จ • ไม่ยืนยันข้อมูล")}
        }}catch(_:java.util.concurrent.RejectedExecutionException){crop.recycle();done(false)}
    }
    /** Foreground/rotation/permissions/overlay interruption, not animation. */
    fun invalidate(reason:String){
        val pendingStart=researchStart!=null
        if(pendingStart||autoActive)captureDiagnostic("capture_failure","frame_invalidated")
        researchStart=null
        if(pendingStart)controller.rejectResearchStart("Auto • "+reason+" • กดเริ่มใหม่")
        else controller.invalidate(reason)
        enqueue{researchGate.reset();transitionRecorder.invalidate();batches.invalidate()}
    }
    fun reconcilePending(){enqueue{repeat(17){reconcile()}}}
    private var reconcileOffset=0
    @Synchronized private fun reconcile(){
        var page=store.pending(32,reconcileOffset)
        if(page.isEmpty()){reconcileOffset=0;page=store.pending(32)}
        reconcileOffset+=page.size
        for(record in page){
            val id=record.evidenceSha256
            val parentDone=WbCloudQueue.observationAcknowledged(app,id)
            if(!parentDone)WbCloudQueue.enqueueObservation(app,id,record.payload)
            // Persist both parent and image in the durable sync queue now.
            // Its sender still waits for the parent receipt before the image.
            var imagesDone=true
            for((part,bytes) in record.images){
                val sha=WbModelFormat.sha256(bytes)
                if(!WbCloudQueue.observationEvidenceAcknowledged(app,id,part,sha)){
                    imagesDone=false;WbCloudQueue.enqueueObservationEvidence(app,id,part,bytes)
                }
            }
            if(parentDone&&imagesDone)store.acknowledge(id,id)
        }
    }
    private fun enqueue(action:()->Unit){
        if(closed)return
        try{worker.execute{runCatching(action).onFailure{researchGapPending.set(true);evidenceWarning("เก็บหรือส่งข้อมูล WB ไม่สำเร็จ")}}}
        catch(_:java.util.concurrent.RejectedExecutionException){researchGapPending.set(true);evidenceWarning("คิว WB เต็ม • ไม่บันทึกข้อมูลที่ไม่ครบ")}
    }
    fun close(){
        if(closed)return
        captureDiagnostic("auto_stop","session_closed")
        diagnostics.flush()
        closed=true;researchStart=null;controller.stop();planner.close()
        // Drain accepted evidence to the persistent queue even after the last
        // capture. The periodic cloud worker handles offline/restart delivery.
        runCatching{worker.execute{transitionRecorder.invalidate();repeat(17){reconcile()}}}
        diagnosticWorker.shutdown()
        worker.shutdown()
    }
    private companion object{const val CLOUD_ORIGIN="https://wutflow-learning-inbox.tanawutmalirum29.workers.dev"} // drain accepted metadata; no more input
}
