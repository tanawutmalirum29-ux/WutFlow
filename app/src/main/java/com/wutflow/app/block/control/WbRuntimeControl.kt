package com.wutflow.app.block.control

import android.content.Context
import android.net.Uri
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
    private val gamePackage:String,onStatus:(WbControlStatus)->Unit={},private val evidenceWarning:(String)->Unit={}){
    private val app=context.applicationContext
    private val root=File(app.filesDir,"wb-control-v1/"+WbModelFormat.sha256(profileId.toByteArray(Charsets.UTF_8)))
    private val key:PublicKey?=runCatching {
        // Reuse the APK-pinned WutFlow v3 owner release trust, with a strict
        // distinct wb_weights / wb_live_play_gate manifest domain.
        val der=app.assets.open("release-public-v3.der").use{it.readBytes()}
        require(der.size in 32..2048)
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
    }.getOrNull()
    private val models=WbModelRegistry(File(root,"model-state.bin"),WbModelVerifier(key))
    private val gates=WbFieldGateStore(File(root,"field-gate.bin"),key)
    private val store=WbTransitionStore(File(root,"observations"))
    private val worker=ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue<Runnable>(32))
    private val session=UUID.randomUUID().toString()
    private val installationId=app.getSharedPreferences("wb-installation-v1",Context.MODE_PRIVATE).let{p->
        p.getString("id",null)?:UUID.randomUUID().toString().also{p.edit().putString("id",it).commit()}
    }
    fun fieldScope(compat:WbModelCompatibility):WbPlayExpectations?=WbAndroidGesturePort(gamePackage).currentTarget()?.let{
        WbPlayExpectations(compat,installationId,gamePackage,it.geometrySha256)
    }
    @Volatile private var confirmed=emptySet<String>()
    @Volatile private var corpus:VerifiedCorpus?=null
    @Volatile private var compatibility:WbModelCompatibility?=null
    @Volatile private var installedGate:WbInstalledGate?=null
    @Volatile private var model:WbVerifiedModel?=null
    @Volatile private var closed=false
    private val vision=WbVisionControlBridge(profileId)
    private val transitionRecorder=WbObserveTransitions(session,{it in confirmed},WbTransitionSink{t->
        store.append(t).also{if(!it)evidenceWarning("พื้นที่ข้อมูล WB เต็มหรือบันทึกไม่สำเร็จ")}
    })
    private val batches=WbObservedBatches(session,{it in confirmed}){r->
        store.appendRecord(r).also{if(!it)evidenceWarning("พื้นที่ข้อมูล WB เต็มหรือบันทึกไม่สำเร็จ")}
    }
    @Volatile private var gameOver=WbGameOverEvidence(session,emptySet(),{it in confirmed},store::appendRecord)
    private val planner=WbControlPlanner{input->
        val verified=corpus ?:return@WbControlPlanner null
        val byMask=verified.shapes.associateBy{it.mask}
        if(input.pieces.values.any{it !in confirmed || it !in byMask})return@WbControlPlanner null
        val options=SearchOptions(timeBudgetMs=minOf(120L,(input.deadlineMs-WbAndroidControlClock.elapsedMs()).coerceAtLeast(1)),
            nodeBudget=80_000,weights=EvalWeights(model?.weights?.let{w->EvalWeights.FEATURE_NAMES.map{w.getValue(it)}}?:EvalWeights.DEFAULT))
        val result=WbSolver.plan(SimBoard(input.board),input.pieces.map{(slot,mask)->SimPiece(slot,byMask.getValue(mask))},options,verified.shapes)
        val step=result.steps.firstOrNull()?:return@WbControlPlanner null
        WbControlAction(step.action.slot,step.action.x,step.action.y,step.result.board.bits)
    }
    private val controller=WbLiveController(WbAndroidControlClock,WbAndroidGesturePort(gamePackage),planner,{it in confirmed},onStatus=onStatus)
    val controlStatus get()=controller.status
    val fieldGateReady get()=installedGate!=null && corpus!=null
    val activeModelVersion get()=model?.manifest?.version

    /** Main runtime supplies status from the actual local shape ledger. */
    fun updateConfirmedMasks(masks:Set<String>){
        confirmed=masks.filter{WbControlShape.parse(it)!=null}.toSet()
        if(corpus?.shapes?.map{it.mask}?.toSet()?.let{it!=confirmed}==true){
            corpus=null;compatibility=null;model=null;installedGate=null
            controller.invalidate("คลังรูปร่างเปลี่ยน • ต้องยืนยันกติกาใหม่")
        }
    }
    /** Only local reviewed corpus/rule validation may call this. Never pass
     * candidate/inferred cloud records to WbRuleGate as if independently reviewed.
     */
    fun setVerifiedCorpus(result:CorpusGateResult,compat:WbModelCompatibility,scope:WbPlayExpectations?=null):Boolean{
        val verified=result.corpus
        if(!result.report.ready || verified==null || verified.profileId!=profileId || compat.profileId!=profileId ||
            verified.shapes.any{it.mask !in confirmed}){
            corpus=null;compatibility=null;model=null;installedGate=null
            controller.invalidate("กติกาหรือคลังที่ตรวจแล้วไม่พร้อม");return false
        }
        corpus=verified;compatibility=compat;model=models.active(compat)
        val exactScope=fieldScope(compat)
        installedGate=exactScope?.takeIf{scope==null || scope==it}?.let{gates.open(it,System.currentTimeMillis())}
        return true
    }
    /** Data-only verified import; never changes gameplay mode. */
    fun installModel(p:WbModelPackage):WbModelRegistry.InstallResult{
        val compat=compatibility ?:return WbModelRegistry.InstallResult.Rejected("ยังไม่ยืนยันกติกา/คลัง")
        val result=models.install(p,compat)
        if(result is WbModelRegistry.InstallResult.Installed)model=result.model
        return result
    }
    fun rollbackModel():Boolean{
        val compat=compatibility?:return false
        val rolled=models.rollback(compat)?:return false
        model=rolled;return true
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
        val p=runCatching{app.contentResolver.openInputStream(uri)?.use(WbFieldGatePackage::readZip)}.getOrNull()?:return false
        installedGate=gates.install(p,scope,System.currentTimeMillis())?:return false
        return true
    }
    /** Configure only reviewed, positively observed UI template digests
     * from the verified local field report. None bundled; abstain by default. */
    fun configureGameOverTemplates(approved:Set<String>){
        gameOver=WbGameOverEvidence(session,approved.filter(WbModelFormat.hashPattern::matches).toSet(),
            {it in confirmed},store::appendRecord)
    }
    /** Always explicit fresh local tap; rejected if field gate absent. */
    fun beginAuto():Boolean{
        val gate=installedGate?.certificate
        return controller.beginAuto(gate,gate?.scope)
    }
    fun beginAssist():Boolean{
        if(corpus==null || compatibility==null)return false
        controller.beginObserve(true);return true
    }
    fun observeOnly(){controller.beginObserve(false)}
    fun stopInput(){controller.stop()}
    fun tick(){controller.tick()}

    /** Worker-side call, current crop only. Do not call on stale/flat frames. */
    fun analyzeStable(target:WbLiveTarget,viewport:WbRect,originalStampMs:Long,w:Int,h:Int,gray:IntArray,
        board:WbRect,tray:WbTrayProposal.Candidate?,full:WbFullTray?,bubble:WbRect):WbLiveFrame?{
        if(closed)return null
        val at=WbAndroidControlClock.captureElapsedMs(originalStampMs)?:return null
        return vision.capture(target,viewport,at,w,h,gray,board,tray,full,bubble,installedGate?.guard)
    }
    fun resetVision(){vision.reset()} // worker thread, before new epoch
    /** Main-side call, only after WbRuntime final foreground validation. */
    fun accept(frame:WbLiveFrame,gameOverMatch:WbGameOverTemplateMatch?=null){
        if(closed || frame.target!=WbAndroidGesturePort(gamePackage).currentTarget())return
        val acceptedAt=WbAndroidControlClock.elapsedMs()
        if(!frame.validCapture(acceptedAt))return
        enqueue{
            if(frame.surface==WbSurface.GAME_OVER)gameOver.observe(frame,gameOverMatch,acceptedAt)
            else{transitionRecorder.observe(frame,acceptedAt);batches.observe(frame,acceptedAt)}
            reconcile()
        }
        controller.onFrame(frame)
    }
    /** Foreground/rotation/permissions/overlay interruption, not animation. */
    fun invalidate(reason:String){
        controller.invalidate(reason)
        enqueue{transitionRecorder.invalidate();batches.invalidate()}
    }
    fun reconcilePending(){enqueue{reconcile()}}
    private fun reconcile(){
        for(record in store.pending(32)){
            if(WbCloudQueue.observationAcknowledged(app,record.evidenceSha256))
                store.acknowledge(record.evidenceSha256,record.evidenceSha256)
            else WbCloudQueue.enqueueObservation(app,record.evidenceSha256,record.payload)
        }
    }
    private fun enqueue(action:()->Unit){
        if(closed)return
        try{worker.execute{runCatching(action).onFailure{evidenceWarning("เก็บหรือส่งข้อมูล WB ไม่สำเร็จ")}}}
        catch(_:java.util.concurrent.RejectedExecutionException){evidenceWarning("คิว WB เต็ม • ไม่บันทึกข้อมูลที่ไม่ครบ")}
    }
    fun close(){closed=true;controller.stop();worker.shutdown()} // drain accepted metadata; no more input
}
