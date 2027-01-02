package com.wutflow.app.pool

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.SeekBar
import android.widget.Toast
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import com.wutflow.app.R
import com.wutflow.app.BuildConfig
import com.wutflow.app.GameSession
import com.wutflow.app.OverlayPanelViews
import com.wutflow.app.ScreenCaptureService
import org.json.JSONObject
import com.wutflow.app.pool.bridge.PoolLabCommandController
import com.wutflow.app.pool.bridge.WpBridgeRuntime
import com.wutflow.app.pool.bridge.WpCombinedLabExtension
import com.wutflow.app.pool.bridge.WpRecordingExtension

/** One owner per MediaProjection grant, with a bounded capture queue. */
internal class PoolObserver(
    private val context:Context,
    private val store: PoolStore,
    val practice:PowerPractice,
    share:Boolean,
    val lab:PoolAutoPlay?=null,
    val drill:AimDrill?=null,
    autoShotUpload:Boolean=false,
    survey:Boolean=false,
    private val formulaCapture:()->Boolean={false},
    private val update: (Detection?,String)->Unit
) {
    @Volatile var boardSurvey=survey
        private set
    @Volatile var surveyStatus="รอจุดอ้างอิง"
        private set
    private val surveyCoverage=BoardSurveyCoverage()
    fun enableSurvey() {
        if(lab!=null || drill!=null || closed)return
        cancelAssist()
        boardSurvey=true
    }
    @Volatile var share=share
        private set
    @Volatile var autoShotUpload=autoShotUpload
        private set
    private val main=Handler(Looper.getMainLooper())
    var onLabAction:((LabAction)->Unit)?=null
    private val study=lab?.learning
    // Expose only a fresh, independently observed stationary table to the
    // local prediction lab; never use old positions after movement or a lost frame.
    @Volatile var remotePracticeFrame:RemotePracticeFrame?=null
        private set
    var livePhysicsFrame:FocusFrame?=null
        private set
    // Resolve on the pool worker, once per confirmed practice run. A
    // TRAIN run owns its own evolving controller, including paired trials.
    @Volatile private var sessionModel:Model?=null
    @Volatile private var pendingFormula:Model?=null
    private val activeModel get()=study?.controller ?: sessionModel ?: synchronized(this){sessionModel ?: store.model().also{sessionModel=it}}
    fun queueFormula(model:Model) {
        if(lab==null && drill==null && !boardSurvey && !closed)pendingFormula=model
    }
    private fun activeExpert()=expert ?: store.physicsExpert().also { expert=it }
    private var gameSeen=false
    private var healthAt=0L
    private fun checkStudy() {
        val session=study ?: return
        val now=SystemClock.elapsedRealtime()
        val foreground=PoolPowerAccess.researchForeground()==true
        if (foreground) gameSeen=true
        val reason=when {
            session.expired(now) -> { lab?.stop("ครบเวลาฝึก",LabStop.LIMIT); return }
            gameSeen && !foreground -> "หน้าต่างเกมเปลี่ยน • ยืนยันสนามใหม่"
            now-healthAt<1500 -> return
            else -> {
                healthAt=now
                studyResourceProblem(context)
            }
        }
        if (reason!=null) lab?.stop(reason,LabStop.CONTROL)
    }
    private var lastFrame=0L
    private val watchdog=object:Runnable {
        override fun run() {
            if (closed || lab==null) return
            checkStudy()
            when {
                !lab.running -> Unit
                !PoolPowerAccess.connected -> lab.stop("เปิดสิทธิ์ WutFlow • WP ฝึกแรง อีกครั้ง",LabStop.CONTROL)
                com.wutflow.app.FloatingOverlayService.poolStripBusy() -> lastFrame=SystemClock.elapsedRealtime()
                com.wutflow.app.FloatingOverlayService.poolPaused() -> lab.stop("เปิดเมนู WP",LabStop.USER)
                SystemClock.elapsedRealtime()-lastFrame>1800 && !lab.soloTraining && lab.grid==null -> lab.stop("ภาพขาดช่วง • แชร์ทั้งหน้าจออีกครั้ง",LabStop.VISION)
            }
            if (lab.running) main.postDelayed(this,350) else update(null,lab.label)
        }
    }
    val images=FocusHistory()
    // Only one in-flight Lab frame, so recording cannot replace a pending power plan.
    val cadence=PoolCadence(if (lab==null) 2 else 1)
    private val guide=PoolGuideWindow(context)
    // A manual observer can only own the rotation-only controller.
    init { require(drill==null || lab==null) }
    val assist=if (lab==null) PoolAssistAim(drill) {
        runCatching { JSONObject(context.getSharedPreferences("wp-aim-training",Context.MODE_PRIVATE)
            .getString("profile",null) ?: "{}") }.getOrDefault(JSONObject())
    } else null
    @Volatile private var assistTrace:JSONObject?=null
    var controls:(()->Pair<Rect,Rect>?)?=null
    var assistChanged:(()->Unit)?=null
    private var latest:AssistFrame?=null
    private var region:Rect?=null
    @Volatile private var turnGuard:PoolTurnGuard?=null
    @Volatile private var scheduled:DirectShot?=null
    // The expensive, pure nominated forecast must not block the camera
    // queue or its 800ms freshness watchdog. Only immutable snapshots leave
    // the pool worker; a cancelled/obsolete job cannot deliver a result.
    private val assistSolver=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val clearAssist=Runnable {
        if (assist?.active==false) {
            assist.reset()
            assistTrace=null
            clips?.events?.assist(assist.traceState(SystemClock.elapsedRealtime()))
            assistChanged?.invoke()
        }
    }
    private val assistWatch=object:Runnable {
        override fun run() {
            val a=assist ?: return
            if (closed || !a.active) return
            a.checkTime(SystemClock.elapsedRealtime())
            if (a.active && !a.acquiring && (latest?.let { PoolPowerAccess.assistAllowed(this@PoolObserver,it.screen) }==false ||
                    latest==null && drill?.continuous!=true && !a.waitingForEditor))
                if(!a.recoverInput("รอเกมอยู่ด้านหน้า"))a.reset(PoolAssistAim.State.CANCELLED)
            if (a.active) main.postDelayed(this,180) else refreshAssist()
        }
    }

    private var choosePocket=false
    fun toggleAssist(automatic:Boolean=false) {
        val a=assist ?: return
        if (closed || boardSurvey) return
        if(a.selecting && drill?.queue?.targets?.isNotEmpty()==true) {
            a.confirmQueue(SystemClock.elapsedRealtime())
            refreshAssist()
            return
        }
        if (a.active && (drill==null || a.state!=PoolAssistAim.State.READY)) return cancelAssist()
        if (a.active) {
            a.reset()
            main.removeCallbacks(assistWatch)
        }
        main.removeCallbacks(clearAssist)
        when {
            !PoolPowerAccess.connected -> a.fail("แตะ W เปิดสิทธิ์")
            drill==null -> {
                choosePocket=automatic
                a.requestManual(SystemClock.elapsedRealtime())
                turnGuard=PoolTurnGuard()
                main.postDelayed(assistWatch,180)
            }
            else -> {
                openPicker(a,latest)
                if (a.active) {
                    turnGuard=PoolTurnGuard()
                    main.postDelayed(assistWatch,180)
                }
            }
        }
        refreshAssist()
    }

    private fun openPicker(a:PoolAssistAim,f:AssistFrame?) {
        if (f==null) return a.fail("รอภาพโต๊ะใหม่")
        val boxes=controls?.invoke() ?: return a.fail("รอแถบ WP พร้อม")
        if (!PoolPowerAccess.assistAllowed(this,f.screen,starting=true)) return a.fail("รอเกมอยู่ด้านหน้า")
        a.start(f,practice.target,SystemClock.elapsedRealtime(),choosePocket=drill==null && choosePocket)
        if (!a.active) return
        val t=f.d.table
        val wells=f.d.pockets.map { f.screen.project(GuideInk.pixel(t,it)) }
        val pad=GuideInk.POCKET_RADIUS*t.h*maxOf(f.screen.sw.toDouble()/f.screen.w,f.screen.sh.toDouble()/f.screen.h)
        val area=Rect((wells.minOf { it.x }-pad).toInt(),(wells.minOf { it.y }-pad).toInt(),
            (wells.maxOf { it.x }+pad+1).toInt(),(wells.maxOf { it.y }+pad+1).toInt())
        if (!area.intersect(0,0,f.screen.sw,f.screen.sh) ||
            Rect.intersects(area,boxes.second) || Rect.intersects(area,boxes.first))
            return a.fail(if (drill==null) "ย้าย W และแถบ WP ให้พ้นโต๊ะ" else "ย้ายแถบ WP พ้นโต๊ะ")
        region=area
    }

    fun cancelAssist() {
        if (assist?.active!=true) return
        assist.reset(PoolAssistAim.State.CANCELLED)
        refreshAssist()
    }

    fun quickManualPower(percent:Int):Boolean {
        val a=assist ?: return false
        if (closed || lab!=null || drill!=null || !a.canChangeManualPower) return false
        if (!practice.selectManualPreset(percent)) return false
        a.changeManualPower(percent,SystemClock.elapsedRealtime())
        refreshAssist()
        return true
    }

    fun manualShot() {
        latest=null
        if (assist?.active!=true) return
        assist.reset()
        refreshAssist()
    }

    fun assistDelivered(turn:AssistTurn,ok:Boolean,now:Long,reason:String?=null) {
        if (closed || assist?.owns(turn)!=true) return
        assist.delivered(turn,ok,now,reason)
        refreshAssist()
    }

    private fun pick(raw:V) {
        val a=assist ?: return
        if (closed || !a.selecting) return
        if (latest?.let { PoolPowerAccess.assistAllowed(this,it.screen) }!=true) {
            if(!a.recoverInput("รอภาพเกมใหม่"))cancelAssist()
            return
        }
        val prior=a.preparation
        a.tap(raw,SystemClock.elapsedRealtime())
        a.preparation?.takeUnless { it===prior }?.let { preparation ->
            fun preparationFailed() {
                if (!closed && a.preparation===preparation)
                    notice("SYSTEM","เตรียมวิถีล่วงหน้าไม่สำเร็จ")
            }
            GameSession.poolWorker.execute {
                if (closed || a.preparation!==preparation) return@execute
                // Same worker and cancellation rule as a real solve. A
                // miss or timeout simply leaves the normal search in place.
                runCatching {
                    val model=activeModel
                    val pulls=PullHistory(JSONObject((history ?: store.pulls()).data.toString()))
                    val expert=activeExpert()
                    assistSolver.execute {
                        val start=SystemClock.elapsedRealtime()
                        runCatching { preparation.prepare(model,pulls,expert) {
                            closed || a.preparation!==preparation || Thread.currentThread().isInterrupted ||
                                SystemClock.elapsedRealtime()-start>=650
                        } }.onFailure { preparationFailed() }
                    }
                }.onFailure { preparationFailed() }
            }
        }
        refreshAssist()
    }

    val fineGridEnabled get()=lab==null && drill==null && !boardSurvey && preferences.getBoolean("live-grid",false)
    private fun drawGuide(sample:FocusFrame?):Boolean {
        val a=assist
        val inspecting=a?.active==true && a.state!=PoolAssistAim.State.READY
        val drawing=sample?.overlays(drill==null && !inspecting &&
            preferences.getBoolean("live-route",false),
            fineGridEnabled && !inspecting,boardSurvey)
        if (sample==null || a==null || !a.active) return guide.update(drawing)
        // Keep the game contact ring and target rim clear throughout a
        // manual rotation. Restore the forecast after final verification.
        if (a.manualTurning || a.acquiring) return guide.update(null)
        val d=sample.detection
        val shown=drawing ?: RouteDrawing(d.table,sample.pixels.w,sample.pixels.h,
            PoolRoute(emptyList(),"PICK"),disks=d.balls)
        // Keep the game-painted contact and exit branches clear during
        // manual selection too, not just during a rotation lesson.
        val axis=a.ball?.let { ball ->
            val from=d.ui.contact?.takeIf { (it-ball.center).length()<3*ball.radius }
                ?: d.balls.singleOrNull { it.number==0 }?.center
            from?.let { (it-ball.center).unit() }
        }
        return guide.update(shown.copy(selected=a.ball.takeUnless{a.selecting && drill?.queue!=null},selectedPocket=a.hole,selectionAxis=axis,queuedDisks=drill?.queue?.targets?.map{it.reading}.orEmpty().takeIf{a.selecting}.orEmpty()),
            region.takeIf { a.selecting },if (a.selecting) ::pick else null)
    }

    private fun refreshAssist():Boolean {
        val a=assist ?: return drawGuide(images.current)
        val ok=drawGuide(images.current)
        if (!ok && a.active && !a.recoverInput("รอหน้าต่าง WP พร้อม")) a.fail("รอแถบ WP พร้อม")
        if (!a.active) {
            turnGuard=null
            scheduled=null
            region=null
            main.removeCallbacks(assistWatch)
            if (a.state!=PoolAssistAim.State.IDLE) main.postDelayed(clearAssist,2000)
        }
        assistTrace=a.traceState(SystemClock.elapsedRealtime()).also { clips?.events?.assist(it) }
        assistChanged?.invoke()
        val job=a.work ?: run { scheduled=null; return ok }
        if (job===scheduled) return ok
        scheduled=job
        GameSession.poolWorker.execute {
            if (closed || scheduled!==job) return@execute
            runCatching {
                val model=activeModel
                val pulls=PullHistory(JSONObject((history ?: store.pulls()).data.toString()))
                val expert=activeExpert()
                if(closed || scheduled!==job)return@execute
                assistSolver.execute solve@{
                    if(closed || scheduled!==job)return@solve
                    val started=SystemClock.elapsedRealtime()
                    val angle=runCatching {
                        job.solve(model,pulls,expert){closed || scheduled!==job || Thread.currentThread().isInterrupted}
                    }
                    val solveMs=SystemClock.elapsedRealtime()-started
                    main.post {
                        if (closed || scheduled!==job || a.work!==job) return@post
                        scheduled=null
                        if (angle.isFailure) a.fail("คำนวณแนวไม่ได้")
                        else {
                            a.solved(job,angle.getOrNull(),SystemClock.elapsedRealtime())
                            if(drill==null && job.solution!=null &&
                                a.state in listOf(PoolAssistAim.State.AIMING,PoolAssistAim.State.READY) &&
                                !practice.selectAimPower(a.plannedPower))a.fail("รอไม้แรงพร้อม")
                        }
                        a.lastSolveMs=solveMs
                        a.lastVerify=job.verify
                        refreshAssist()
                    }
                }
            }.onFailure {
                main.post {
                    if(!closed && scheduled===job) { scheduled=null; a.fail("คำนวณแนวไม่ได้");refreshAssist() }
                }
            }
        }
        return ok
    }

    private fun assistFrame(f:AssistFrame?,signal:PoolTurnGuard.Signal,sample:FocusFrame?,patch:AimPatch):Boolean {
        latest=f
        val a=assist
        if (a==null || !a.active) return drawGuide(sample)
        if (a.acquiring) {
            val ready=a.acquire(f,signal,SystemClock.elapsedRealtime(),patch) { probe ->
                val boxes=controls?.invoke()
                boxes!=null && PoolPowerAccess.assistAllowed(this,probe.screen,starting=true) &&
                    PoolPowerAccess.rotate(this,probe,boxes.first,boxes.second)
            }
            if (ready) openPicker(a,f)
            return refreshAssist()
        }
        if(drill?.queue!=null && f!=null && !PoolPowerAccess.assistAllowed(this,f.screen)) {
            a.recoverInput("รอเกมอยู่ด้านหน้า")
            return refreshAssist()
        }
        val turn=a.observe(f,signal,SystemClock.elapsedRealtime(),patch)
        if(f!=null && f.stable && sample?.exactPrediction==true && sample.detection===f.d &&
            a.previewAgrees(f.d,sample.focus)==false) {
            a.replanPrediction(f,SystemClock.elapsedRealtime())
            return refreshAssist()
        }
        if (turn!=null) {
            val boxes=controls?.invoke()
            // A synchronous dispatch rejection may already have delivered
            // its failure. Preserve that diagnostic and consume the turn once.
            if ((boxes==null || !PoolPowerAccess.rotate(this,turn,boxes.first,boxes.second)) && a.owns(turn))
                if (drill?.continuous==true) a.rotationRejected(turn,SystemClock.elapsedRealtime()) else a.fail("ส่งคำสั่งหันไม่ได้")
        }
        return refreshAssist()
    }

    private val routes=RouteHistory(followAll=true)
    private val ink=GuideMask()
    private val preferences=context.getSharedPreferences("pool-settings",Context.MODE_PRIVATE)
    private var generation=0
    private var tracker: PoolTracker?=null
    private val expertSession=java.util.UUID.randomUUID().toString()
    private var expert:PoolExpertModel?=if (study!=null) PoolExpertModel() else null
    private val showRoutes=drill==null && (lab==null || lab.settings.mode==LabMode.PLAY)
    private fun newClip()=PoolSessionTrace(store,model=study?.controller,study=study,drill=drill,settings=JSONObject()
        .put("recording_privacy","WP_TABLE_ONLY_HUD_MASK_V1")
        .put("board_survey_enabled",boardSurvey)
        .put("fine_grid_enabled",fineGridEnabled.takeIf { lab==null && drill==null && !boardSurvey })
        .put("grid_lab",true.takeIf{lab?.grid!=null})
        .put("aim_lesson",drill?.lesson?.name)
        .put("learning_role",study?.run?.role?.name)
        .put("locked_pct",study?.run?.lockedPower)
        .put("manual_solo",true.takeIf { study?.run?.manualSolo==true })
        .put("target_pct",practice.target).put("live_route",showRoutes && preferences.getBoolean("live-route",false))
        .put("lab",lab?.settings?.let { s -> JSONObject().put("mode",s.mode.name).put("cap",s.cap).put("fixed",s.fixed)
            .put("explore",s.explore).put("limit",s.limit).put("group",s.group.name)
            .put("spin",s.spin).put("depth",s.depth).apply {
                if (s.untimed) put("untimed",true)
            } }))
    @Volatile private var clips=if (share) newClip() else null
    fun notice(kind:String,label:String,power:Int?=null) {
        if (share) clips?.events?.notice(SystemClock.elapsedRealtime(),kind,label,power=power)
    }
    private var shotTrace:WpShotTrace?=null
    fun shotRecorder(recorder:WpShotRecorder) {
        GameSession.poolWorker.execute {
            shotTrace=WpShotTrace(recorder,JSONObject().put("recording_privacy","WP_TABLE_ONLY_HUD_MASK_V1").put("target_pct",practice.target)
                .put("model_versions",activeModel.json()).put("aim_lesson",drill?.lesson?.name)
                .put("grid_lab",true.takeIf{lab?.grid!=null})
                .put("live_route",preferences.getBoolean("live-route",false))
                .put("fine_grid_enabled",fineGridEnabled.takeIf { lab==null && drill==null && !boardSurvey })
                .put("lab_mode",lab?.settings?.mode?.name))
        }
        drill?.shotBegin={at->GameSession.poolWorker.execute { shotTrace?.begin(at) }}
        drill?.shotFinish={start,end,row->GameSession.poolWorker.execute { shotTrace?.aim(start,end,row) }}
    }
    // Passive manual observation never persists a shot. Starting/stopping
    // a recording changes only the report owner, not the projection or W.
    fun beginManualRecording(stream:Boolean):Boolean {
        if(closed || share || lab!=null || drill!=null)return false
        recordingEndReason=null
        share=true
        autoShotUpload=stream
        GameSession.poolWorker.execute { clips=newClip() }
        return true
    }
    fun endManualRecording(done:(String?)->Unit) {
        share=false
        autoShotUpload=false
        GameSession.poolWorker.execute {
            shotTrace?.finish(SystemClock.elapsedRealtime(),null,"RECORDING_STOPPED")
            shotTrace=null
            val result=runCatching{clips?.finish(recordingEndReason="USER_STOP_RECORDING")}.getOrNull()
            clips=null
            main.post{done(result)}
        }
    }
    private var history:PullHistory?=if (study!=null) PullHistory() else null
    private var powerHistory:PowerHistory?=if (study!=null) PowerHistory() else null
    private fun untracked(plan:PowerPlan)=PoolData.base(BuildConfig.VERSION_NAME,activeModel,
        "observation",plan.frameW,plan.frameH,System.currentTimeMillis())
    private fun interrupt() {
        val item=tracker?.finish(true)
        practice.interrupt(item,::untracked)?.let(::save)
        item?.let(::save)
        lab?.interrupt()
    }
    private var lastStroke=""
    @Volatile var formulaShotNotice=""
        private set
    @Volatile private var formulaShotAt=0L
    private var formulaEvidenceStatus=""
    fun formulaBadge()=if(!formulaCapture())"" else formulaShotNotice.takeIf{SystemClock.elapsedRealtime()-formulaShotAt<8_000 && it.isNotBlank()} ?: "สูตรรอ"
    private fun save(record:JSONObject) {
        if (drill!=null) return
        // Learning functions are explicitly started; ordinary W/preview
        // without a recording is for play only, with no persistent shot data.
        val formulaOnly=lab==null && clips?.isStarted!=true && formulaCapture()
        if(lab==null && clips?.isStarted!=true && !formulaOnly)return
        val hasReplay=record.has("wp_replay_private")
        val train=lab?.complete(record) ?: true
        if (study!=null || lab?.grid!=null) {
            clips?.shot(record)
            return
        }
        store.saveObserved(record,share=false,linked=share,expertSession=expertSession,updateLearning=train)
        if(record.has("physics_examples")) expert=store.physicsExpert()
        clips?.shot(record)
        if (record.has("power_action")) powerHistory=store.powerHistory()
        record.optJSONObject("stroke")?.let {
            history=store.pulls()
            lastStroke="ดึง ${(it.getDouble("pull")*100).toInt()}% • ความเร็ว ${it.opt("speed") ?: "–"} • ระยะ ${it.opt("travel") ?: "–"}"
        }
        if(formulaOnly || formulaCapture()) {
            formulaShotNotice=if(hasReplay)"สูตร✓" else "สูตร?"
            formulaShotAt=SystemClock.elapsedRealtime()
            formulaEvidenceStatus=if(hasReplay)"เก็บช็อตปรับสูตรแล้ว • เปิดปรับสูตรเพื่อดูคำแนะนำ" else "เก็บผลช็อตแล้ว • ยังขาดภาพก่อนยิง/แนวเล็ง/แรงที่ยืนยัน"
        }
    }
    @Volatile private var closed=false
    private data class ObservedFrame(val sample:FocusFrame?,val status:String,val moving:Boolean,val issue:FrameIssue,val action:LabAction?,
        val live:AssistFrame?,val signal:PoolTurnGuard.Signal,val patch:AimPatch,val remote:RemotePracticeFrame?)
    var frameIssue=FrameIssue.OK
        private set
    // Expose the same observed status already shown in the panel for the
    // device smoke test to synchronize with actual fresh frames.
    @Volatile var observationStatus:String="รอภาพโต๊ะ"
        private set
    var failure:String?=null
        private set
    private var captured=0L
    private var overlayFrames=0L
    private var unreadable=0L
    private var partial=0L
    private var frameFailures=0

    fun receive(frame: Bitmap,stamp: Long,blank:Boolean=false,screenW:Int=frame.width,screenH:Int=frame.height,cleanWindow:Boolean=false,next: (Long)->Unit) {
        // Already handed-off samples must drain before the close task.
        if (closed) { frame.recycle(); return }
        val capturedAt=System.currentTimeMillis()
        // ImageReader timestamps can use monotonic or elapsed time. Never
        // disguise a queued old frame as a freshly observed control.
        val elapsed=SystemClock.elapsedRealtime()
        val age=minOf(kotlin.math.abs(elapsed-stamp),kotlin.math.abs(System.nanoTime()/1_000_000-stamp))
        val capturedTick=elapsed-age
        if (lab?.running==true) {
            if (lastFrame==0L) main.postDelayed(watchdog,350)
            lastFrame=capturedTick
            checkStudy()
        }
        val epoch=generation
        val visible=if(cleanWindow)emptyList() else guide.recent
        val guard=turnGuard
        GameSession.poolWorker.execute {
            val result=runCatching {
                val w=frame.width
                val h=frame.height
                val pixels=IntArray(w*h)
                frame.getPixels(pixels,0,w,0,0,w,h)
                val image=Pixels(w,h,pixels)
                val wall=capturedAt
                val t=tracker ?: PoolTracker(BuildConfig.VERSION_NAME,activeModel,
                    positionsOnly=lab==null || lab.settings.mode==LabMode.PLAY,
                    leftControlRestOnly=lab==null || drill!=null || lab.soloTraining || lab?.let { it.settings.mode==LabMode.PLAY && it.learning==null }==true,
                    soloTraining=lab?.soloTraining==true,gridTraining=lab?.grid!=null,manualMatch=lab==null && drill==null,
                    aimVision=lab==null || lab.grid!=null,centrePractice=drill?.queue!=null,expert={ activeExpert() },formulaCapture={formulaCapture()},
                    soloFormula={lab==null && drill==null && study==null && preferences.getBoolean(PoolSoloFormula.PREF,true)}) { history }.also { tracker=it }
                study?.let { t.practiceModel(it.controller) }
                // Apply only between shots, with a measured resting gauge.
                pendingFormula?.let { next ->
                    val prior=t.latest
                    if(prior!=null && !t.moving && t.gauge?.confirmsRest(prior.ui)==true &&
                        (prior.ui.pull ?: 0.0)<.035 && !practice.shotInProgress() && assist?.active!=true) {
                        if(runCatching{t.practiceModel(next)}.isSuccess){
                            sessionModel=next
                            if(pendingFormula===next)pendingFormula=null
                        }
                    }
                }
                val stats=history ?: store.pulls().also { history=it }
                val target=practice.target
                var item:JSONObject?=null
                val begin=System.nanoTime()
                // GameRecording owns the original surface. Keep the cleaned
                // pixels through aim checks, frozen review and the next scan.
                val retainInk=!cleanWindow && visible.none { it.fineGrid!=null }
                if(!cleanWindow)ink.clean(image,visible,retain=retainInk)
                val audit=try {
                    t.selectedSpin=lab?.selectedSpin
                    t.automaticStrokeExpected=practice.shotInProgress()
                    item=t.feed(image,stamp,wall,blank)
                    t.audit
                } catch (e:Exception) {
                    // The clip belongs to the capture session, even when
                    // vision throws. Discard the interrupted tracking state.
                    tracker=null
                    FrameAudit().apply { issue=FrameIssue.DETECTOR }
                }
                val d=if (blank || tracker==null) null else t.latest
                val evidence=if (blank) FrameAudit().apply { issue=FrameIssue.BLANK } else audit
                if (lab?.grid==null && (tracker==null || evidence.issue==FrameIssue.OVERLAY && lab?.selectingSpin!=true && lab?.soloTraining!=true))
                    lab?.stop(evidence.issue.label,LabStop.VISION)
                lab?.sample(capturedTick,d,t.trackKeys,t.moving,t.settledResult)
                lab?.observeRings(image,d)
                // A saved preference for normal play must never paint over the
                // game's contact ring or pocket rims during a rotation drill.
                val routesOn=drill==null && (showRoutes || preferences.getBoolean("live-route",false)) && lab?.selectingSpin!=true
                val planned=if (routesOn && d!=null && !t.moving && item==null) lab?.preview(d,activeExpert()) else null
                val exactPrediction=assist?.exactPrediction==true
                // The guide is hidden during a manual sweep. Leave the
                // camera worker free for optical feedback until verification.
                val rotating=assist?.state==PoolAssistAim.State.AIMING && drill==null
                val focus=planned ?: if (!rotating && !t.moving && (routesOn || drill==null && lab==null))
                    tracker?.preview(target,item,exact=exactPrediction) else null
                val observed=if (clips!=null && drill==null) tracker?.focus(item,estimate=false) else null
                val drawing=if (!routesOn) {
                    routes.reset()
                    null
                } else routes.update(d,w,h,stamp,focus,t.trackKeys,t.moving,t.rollGuides)
                val survey=if(boardSurvey && d!=null && !t.moving && evidence.issue==FrameIssue.OK) BoardSurvey.read(image,d) else null
                val grid=lab?.grid
                if(!t.moving)grid?.inspect(image,d?.takeIf{evidence.issue==FrameIssue.OK},survey,capturedTick)
                val signal=grid?.signal ?: guard?.observe(image,d?.table,capturedTick) ?: PoolTurnGuard.Signal.UNKNOWN
                val drillRest=drill!=null && d!=null && t.gauge?.confirmsRest(d.ui)==true
                val editor=guard!=null && signal==PoolTurnGuard.Signal.UNKNOWN && d!=null &&
                    (PoolPracticeToolbar.visible(image,d.table) ||
                        (PoolPracticeToolbar.triangle(image,d.table)!=null || PoolPracticeToolbar.controlVisible(image,d.table)))
                val rail=if (editor && drill==null && d.ui.manualAimRest()) PoolVision.editorRail(image,d) else null
                val cueCell=survey?.let { grid -> d?.balls?.singleOrNull{it.number==0 && !it.remembered && it.confidence>=.74}
                    ?.let{grid.cell(it.center)} }
                if(boardSurvey) {
                    val rest=d!=null && t.gauge?.confirmsRest(d.ui)==true
                    if(survey!=null) {
                        surveyCoverage.observe(survey,item,rest)
                        clips?.boardSurvey(survey)
                        shotTrace?.boardSurvey(survey)
                    }
                    surveyStatus=if(survey==null)"รอจุดอ้างอิงโต๊ะ" else
                        "${cueCell ?: "–"}  ${survey.diamonds.size}/18 • ${surveyCoverage.count}/32"
                }
                if (retainInk) ink.restore(image)
                val us=(System.nanoTime()-begin)/1000L
                val decision=if (clips!=null && drill==null) (tracker?.decision(us,item,observed,drawing?.board) ?: JSONObject())
                    .apply{assistTrace?.let{put("assist",it)};put("turn_signal",signal.name)
                        .put("fine_grid_enabled",fineGridEnabled.takeIf { lab==null && drill==null && !boardSurvey })
                        .put("practice_control",editor || grid?.tools!=null).put("left_rest",d!=null && t.gauge?.confirmsRest(d.ui)==true)
                        if(boardSurvey)put("survey",JSONObject().put("diamonds",survey?.diamonds?.size ?: 0)
                            .put("cue_cell",cueCell ?: JSONObject.NULL).put("verified",survey!=null).put("all_diamonds_visible",survey?.complete==true)
                            .put("covered_cells",surveyCoverage.count))
                    } else null
                var failedAttempt:JSONObject?=null
                if (drill==null) practice.let { session ->
                    val stats=powerHistory ?: store.powerHistory().also { powerHistory=it }
                    session.frame(d,t.gauge.takeIf { d!=null },t.confirmed!=null,t.moving,stamp,capturedTick,
                        w,h,screenW,screenH,stats,decision,item,::untracked)?.let { failedAttempt=it;save(it) }
                }
                if (decision!=null) lab?.report(decision,d)
                clips?.append(image,capturedTick,d,evidence,decision)
                if(grid!=null)item?.let(::save)
                if(drill==null) shotTrace?.observe(capturedTick,d,w,h,decision,evidence,t.moving,
                    d!=null && t.gauge?.confirmsRest(d.ui)==true,item ?: failedAttempt)
                else shotTrace?.frame(capturedTick,d,w,h,decision,evidence)
                val display=drawing?.copy(byBall=preferences.getBoolean("route-by-ball",true),
                    disks=d?.balls.orEmpty())
                val overlayGrid=if(grid==null) survey else
                    (grid.board ?: survey)?.takeIf{it.table==d?.table}?.copy(refined=grid.book.refined)
                val sample=d?.let { FocusFrame(image,it,focus,captured,stamp,display,exactPrediction,overlayGrid) }
                captured++
                if (evidence.issue==FrameIssue.OVERLAY) overlayFrames++
                else if (d==null) unreadable++ else if (evidence.issue!=FrameIssue.OK) partial++
                if(grid==null)item?.let(::save)
                val patch=AimPatch(image,evidence.felt)
                val remote=if(d!=null && sample!=null && lab==null && drill==null && !boardSurvey &&
                    d.positionsOnly && evidence.issue==FrameIssue.OK && !t.moving &&
                    d.ui.prohibited==null && !d.ui.placing && !d.ui.aimOnly && d.ui.manualAimRest() &&
                    t.gauge?.confirmsRest(d.ui)==true && PoolMouths.read(d.pockets)!=null &&
                    d.balls.none{it.remembered}) {
                    val edit=StudyTools.read(image,d.table)!=null || PoolPracticeToolbar.editVisibleForRemote(image,d.table)
                    val offline=edit || PoolPracticeToolbar.controlVisible(image,d.table)
                    val aim=d.ui.aimAngle;val cue=d.ui.cueAngle
                    if(offline) RemotePracticeFrame("elapsed:${sample.ms}:${sample.index}",d,
                        LabScreen(w,h,screenW,screenH),capturedTick,edit,
                        aim!=null && cue!=null && kotlin.math.abs(PoolAutoAim.error(aim,cue))<=2.0,patch) else null
                } else null
                val action=lab?.frame(image,LabScreen(w,h,screenW,screenH),capturedTick,d,
                    d!=null && t.gauge?.confirmsRest(d.ui)==true,t.confirmed!=null,t.moving,activeModel,
                    history ?: stats,activeExpert(),patch)
                if (lab?.running==false) lab.interrupt()
                val estimate=d?.ui?.pull?.let { stats.estimate(it) }
                val progress=if (share) "บันทึก $captured เฟรม • บางส่วน $partial • อ่านไม่ได้ $unreadable • หน้าผลเกม $overlayFrames" else null
                val detail=evidence.prize?.let {
                    "Lucky Shot • พบลูก ${listOfNotNull(it.cue,it.gold).size}/2 • งดเล็งลงหลุม"
                } ?: if (evidence.issue==FrameIssue.OVERLAY) "หน้าผลเกม • รอโต๊ะ"
                    else if (d==null) "หลักฐานไม่พอ • ${evidence.issue.label} • กำลังตรวจเพิ่ม" else t.status
                clips?.events?.notice(capturedTick,"TRACK",detail)
                ObservedFrame(sample,listOfNotNull(detail,progress,estimate,lastStroke.takeIf { it.isNotEmpty() },formulaEvidenceStatus.takeIf{formulaCapture()&&it.isNotBlank()}).joinToString("\n"),
                    t.moving,evidence.issue,action,
                    if (lab!=null || d==null || evidence.issue==FrameIssue.OVERLAY) null
                    else AssistFrame(LabScreen(w,h,screenW,screenH),capturedTick,rail ?: d,
                        if(drill!=null) drillRest else d.ui.manualAimRest(),
                        if(drill!=null) drillRest else d.ui.meter!=null,editor,rail!=null),signal,patch,remote)
            }
            frame.recycle()
            main.post {
                if (closed) return@post
                result.fold({ (sample,status,moving,issue,action,live,signal,patch,remote) ->
                    if (epoch!=generation || com.wutflow.app.FloatingOverlayService.poolVisionPaused()) {
                        livePhysicsFrame=null;remotePracticeFrame=null
                        if (epoch==generation && !com.wutflow.app.FloatingOverlayService.poolStripBusy())
                            lab?.stop("พักการอ่านภาพ")
                        if(assist?.recoverInput("รอกลับโต๊ะฝึก")!=true)cancelAssist()
                        latest=null
                        guide.hide()
                        next(200L)
                        return@post
                    }
                    if (action!=null) onLabAction?.invoke(action) ?: lab?.stop("ไม่พบปุ่มหยุด",LabStop.CONTROL)
                    frameIssue=issue
                    frameFailures=0
                    val d=sample?.detection
                    val armed=practice.shotInProgress() || (d?.ui?.pull ?: .0)>=.035
                    cadence.complete(SystemClock.elapsedRealtime()-elapsed,
                        moving || sample?.focus!=null || d?.ui?.meter!=null,motion=moving,armed=armed)
                    images.update(sample,moving)
                    livePhysicsFrame=sample?.takeIf { !moving && !armed && issue==FrameIssue.OK &&
                        LivePreviewInput.readable(it.detection) && lab==null && drill==null && !boardSurvey }
                    remotePracticeFrame=remote
                    val drawn=assistFrame(live,signal,sample,patch)
                    observationStatus=if (drawn) (if(cleanWindow) "ภาพเกมล้วน • "+status else status) else "แสดงวิถีบนจอไม่ได้ • ตรวจขนาดภาพและสิทธิ์หน้าต่างลอย"
                    if (clips?.events!=null) {
                        if(cleanWindow)notice("CAPTURE_SOURCE","ANDROID_WINDOW_SCREENSHOT")
                        notice("DISPLAY",if (drawn) "หน้าต่างพร้อม" else observationStatus)
                        notice("POWER",practice.label().substringBefore(" • เป้า "),practice.target)
                    }
                    update(d,observationStatus)
                    next(when {
                        moving || armed -> cadence.localDelay()
                        d==null -> 160L
                        d.ui.meter!=null || sample?.focus!=null -> cadence.localDelay()
                        !d.ready -> 175L
                        // Allow for compositor refresh and detection inside the
                        // 500 ms continuity window even on a still table.
                        else -> 120L
                    })
                }, { cause ->
                    livePhysicsFrame=null;remotePracticeFrame=null
                    if(drill?.queue!=null && cause !is Error) {
                        // Recover transient frame/decoder exceptions without
                        // ending the training or claiming a completed target.
                        frameFailures=(frameFailures+1).coerceAtMost(8)
                        latest=null
                        assist?.recoverInput("อ่านภาพพลาด • กำลังลองใหม่")
                        guide.hide()
                        images.pause()
                        GameSession.poolWorker.execute { tracker=null }
                        update(null,"อ่านภาพพลาด • กำลังลองใหม่")
                        next((150L*frameFailures).coerceAtMost(1200L))
                    } else {
                        cancelAssist()
                        lab?.stop("บันทึกไม่ได้")
                        failure="อ่านหรือบันทึกภาพไม่ได้ • ตรวจพื้นที่ว่างและตัวเข้ารหัส"
                        notice("SYSTEM","อ่านหรือบันทึกภาพไม่ได้ • ตรวจพื้นที่ว่างและตัวเข้ารหัส")
                        next(-1L)
                    }
                })
            }
        }
    }

    fun mark(frame:Long,kind:String,point:V?) {
        if (!share || closed) return
        GameSession.poolWorker.execute { clips?.mark(frame,kind,point) }
    }

    // ACTION_DOWN cannot distinguish a tap from a drag. The existing
    // click handler stops on a tap. Ignore any pre-drag worker result.
    fun stripTouched() {
        val auto=lab ?: return
        generation++
        guide.hide()
        GameSession.poolWorker.execute { auto.stripTouched() }
    }

    fun flush() {
        if (closed) return
        livePhysicsFrame=null;remotePracticeFrame=null
        lab?.stop("เปิดเมนู",LabStop.USER)
        generation++
        if(assist?.recoverInput("รอกลับโต๊ะฝึก")!=true)cancelAssist()
        latest=null
        guide.hide()
        images.pause()
        GameSession.poolWorker.execute {
            routes.reset()
            runCatching { interrupt() }
            tracker=null
        }
    }

    var aimReportStatus=""
        private set

    private var finishedTrace:String?=null
    @Volatile private var recordingEndReason:String?=null
    fun recordingEnding(reason:String) {
        if(recordingEndReason==null)recordingEndReason=reason
    }
    private var traceReady=false
    private val traceCallbacks=mutableListOf<(String?)->Unit>()
    fun recordingStarted(tick:Long,wall:Long,w:Int,h:Int) {
        if (closed) return
        drill?.recording(tick)
        GameSession.poolWorker.execute {
            clips?.started(tick,wall,w,h,null)
            if (clips!=null && lab!=null && lab.trace==null) lab.trace=PoolPlayTrace(tick)
        }
    }
    fun close(done:(String?)->Unit={}) {
        if(traceReady) { done(finishedTrace);return }
        traceCallbacks+=done
        if (closed) return
        closed=true
        assistSolver.shutdownNow()
        if (assist?.active==true && drill==null && clips?.events!=null) {
            assist.reset(PoolAssistAim.State.CANCELLED)
            clips?.events?.assist(assist.traceState(SystemClock.elapsedRealtime()))
        }
        assist?.reset()
        // Stop/close is the single completion point, before optional movie
        // processing. Publish incomplete sessions too, independent of video.
        val closingDrill=drill
        if(closingDrill!=null && closingDrill.number>1) aimReportStatus=runCatching {
            closingDrill.sessionReport(BuildConfig.VERSION_NAME,activeModel.json())?.let{WpAimReportInbox.publish(context,it)}
            "รายงานฝึก • รอส่งอัตโนมัติ"
        }.getOrDefault("บันทึกรายงานฝึกไม่ได้")
        main.removeCallbacks(assistWatch)
        main.removeCallbacks(clearAssist)
        scheduled=null
        turnGuard=null
        controls=null
        assistChanged=null
        latest=null
        lab?.stop("จบการอ่านภาพ")
        main.removeCallbacks(watchdog)
        onLabAction=null
        guide.hide()
        images.reset()
        GameSession.poolWorker.execute {
            routes.reset()
            runCatching { interrupt() }
            shotTrace?.finish(SystemClock.elapsedRealtime(),null,"SESSION_INTERRUPTED")
            shotTrace=null
            study?.let { study ->
                val state=if (lab?.stopCode in listOf(LabStop.USER,LabStop.LIMIT)) "STOPPED" else "PAUSED"
                runCatching {
                    study.close(state,lab?.label.orEmpty())
                }
                    .onFailure { failure="บันทึกไม่ครบ • ตรวจพื้นที่ว่างและเปิดจุดกู้คืนใหม่" }
            }
            val finished=runCatching { clips?.finish(lab?.stopCode,lab?.trace ?: drill?.trace,recordingEndReason ?: "OBSERVER_CLOSED") }.getOrNull()
            clips=null
            tracker=null
            main.post {
                finishedTrace=finished
                traceReady=true
                traceCallbacks.toList().also { traceCallbacks.clear() }.forEach { it(finished) }
            }
        }
    }
}

/** Offline drawing for the WP lab. */
private class Diagram(context: Context,private val balls: List<Ball>,private val holes: List<V>,
                      private val run: Run?=null) : View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale=minOf(width/2f,height.toFloat())*.91f
        canvas.translate(width/2f-scale,height/2f-scale*.5f)
        canvas.save()
        canvas.scale(scale,scale)
        paint.color=0xff116968.toInt()
        canvas.drawRect(0f,0f,2f,1f,paint)
        paint.color=0xff080b1d.toInt()
        for (h in holes) canvas.drawCircle(h.x.toFloat(),h.y.toFloat(),.046f,paint)
        fun path(trace: Trace,color: Int,stroke: Float) {
            paint.color=color
            paint.strokeWidth=stroke
            for (points in trace.path.groupBy { it.id }.values) {
                for ((a,b) in points.zipWithNext()) {
                    canvas.drawLine(a.p.x.toFloat(),a.p.y.toFloat(),b.p.x.toFloat(),b.p.y.toFloat(),paint)
                }
            }
        }
        run?.let { path(it.forecast,OverlayPanelViews.ACCENT,.016f); path(it.observed,Color.CYAN,.007f) }
        // Draw text in device pixels. Very small font sizes under the table
        // transform can collapse the two digits of 10–15 onto each other.
        canvas.restore()
        val palette=intArrayOf(0xffffff,0xffcf47,0x559fff,0xf75454,0xb07df3,
            0xff822e,0x55d585,0x97362b,0x10111a)
        paint.textSize=maxOf(10*resources.displayMetrics.density,.056f*scale)
        paint.textAlign=Paint.Align.CENTER
        paint.isFakeBoldText=true
        for (b in balls) {
            val color=if (b.id<0) Color.GRAY else palette[if (b.id>8) b.id-8 else b.id] or Color.BLACK
            val x=b.p.x.toFloat()*scale
            val y=b.p.y.toFloat()*scale
            val radius=b.radius.toFloat()*scale
            paint.color=if (b.id>8) Color.WHITE else color
            canvas.drawCircle(x,y,radius,paint)
            if (b.id>8) {
                canvas.save()
                canvas.clipRect(x-radius,y-radius*.43f,x+radius,y+radius*.43f)
                paint.color=color
                canvas.drawCircle(x,y,radius,paint)
                canvas.restore()
            }
            val label=when (b.id) { -1 -> "?"; 0 -> "ขาว"; else -> b.id.toString() }
            val baseline=if (y>paint.textSize+radius) y-radius-3f else y+radius+paint.textSize
            paint.color=Color.WHITE
            canvas.drawText(label,x,baseline,paint)
        }
    }
}

internal class PoolPanel(
    private val context: Context,private val ui: OverlayPanelViews,
    private val redraw: ()->Unit,private val expand:()->Unit,private val resume:()->Unit,
    private val resumeAfterTap:()->Unit,
    private val requestCapture: ()->Unit
) {
    private enum class Page { HOME, FUNCTIONS, BOARD_SURVEY, AIM_DRILL, LAB_OPTIONS, LAB_STATS, MORE, POWER, DETECTION, PHYSICS, LIVE_PHYSICS, STATS, HISTORY, MODEL }
    private val main=Handler(Looper.getMainLooper())
    private val prefs=context.getSharedPreferences("pool-settings",Context.MODE_PRIVATE)
    private val auto=PoolAutoPanel(context,ui,prefs)
    private val store=PoolStore(context)
    private var page=Page.HOME
    private var finishingClip=false
    private var pendingMovie:PoolObserver?=null
    private var targetPct=prefs.getInt("target-pct",50).coerceIn(1,100)
    private val shotWindow=PoolShotWindow(context)
    private val manualWindow=PoolShotWindow(context)
    private var monitor:TextView?=null
    private var quickLevels:PoolQuickLevels?=null
    private var mini:FocusMini?=null
    private var reviewing:FocusFrame?=null
    private var livePhysicsPanel:PoolLiveLabPanel?=null
    private var livePhysicsLoading=false
    private val remoteLabOpener:()->Unit={
        main.post {
            if(!closed && observer!=null && livePhysicsPanel==null && !livePhysicsLoading)openLivePhysics(freezeInitial=false,remoteOnly=true)
        }
    }
    private val remotePractice=PoolRemotePractice({observer}){pct->quickPower(WP_QUICK_POWER_LEVELS.indexOf(pct))}
    @Volatile private var formulaMode=false
    private var liveRemoteController:PoolLabCommandController?=null
    private var liveRemoteExtension:WpCombinedLabExtension?=null
    val livePhysicsTyping get()=page==Page.LIVE_PHYSICS
    private fun leaveLivePhysics() {
        liveRemoteController?.let(WpBridgeRuntime::uninstall)
        liveRemoteController=null
        liveRemoteExtension?.close();liveRemoteExtension=null
        livePhysicsPanel?.close();livePhysicsPanel=null
    }
    private fun openLivePhysics(freezeInitial:Boolean=true,remoteOnly:Boolean=false) {
        if (closed || updateBusy || finishingClip || observer?.let { it.lab!=null || it.drill!=null || it.boardSurvey }==true)return
        val initial=observer?.livePhysicsFrame
        val initialPower=observer?.practice?.target ?: targetPct
        if(!remoteOnly){
            formulaMode=true
            page=Page.LIVE_PHYSICS;observer?.cancelAssist()
        }
        if(livePhysicsPanel!=null || livePhysicsLoading){if(!remoteOnly){redraw();livePhysicsPanel?.requestLatestEvidence()};return}
        livePhysicsLoading=true
        if(!remoteOnly)redraw()
        GameSession.poolWorker.execute {
            val loaded=runCatching { PoolLiveEdits(store.livePhysics()) }
            main.post {
                livePhysicsLoading=false
                if(closed || (remoteOnly && observer==null) || (!remoteOnly && page!=Page.LIVE_PHYSICS && observer==null))return@post
                loaded.onSuccess { edits ->
                    val labPanel=PoolLiveLabPanel(context,ui,edits,{ profile,done ->
                        GameSession.poolWorker.execute {
                            val ok=runCatching{store.saveLiveExperiment(profile)}.isSuccess
                            main.post{if(!closed)done(ok)}
                        }
                    },{
                        if(observer==null){leaveLivePhysics();page=Page.HOME;startManual(false)}
                        else resume()
                    },{limit->store.replayIndex(limit)},{id,a,b->store.replayShot(id,a,b,allowEndpointOnly=true)},
                        {profile,done->
                            GameSession.poolWorker.execute {
                                val model=runCatching{store.applyDeviceFormula(profile);store.model()}.getOrNull()
                                main.post{if(!closed){model?.let{observer?.queueFormula(it)};done(model!=null)}}
                            }
                        },store.deviceFormulaValues(),{id,done->
                            GameSession.poolWorker.execute {
                                val model=runCatching{store.followGlobalFormula(id);store.model()}.getOrNull()
                                main.post{if(!closed){model?.let{observer?.queueFormula(it)};done(model!=null)}}
                            }
                        },{formulaMode},{enabled->
                            formulaMode=enabled
                        })
                    livePhysicsPanel=labPanel
                    val extension=WpCombinedLabExtension(edits,labPanel::remotePreview,labPanel::remoteFreeze,
                        labPanel::stopRemote,{store.replayIndex()},{id,profile->store.replayShot(id,b=profile)},
                        {labPanel.remoteBoard()?.let{remotePractice.expose(observer?.remotePracticeFrame,it)}},
                        remotePractice::command,remotePractice::stop)
                    liveRemoteExtension=extension
                    val controller=PoolLabCommandController(edits.lab,{ profile ->
                        store.saveLiveExperiment(profile);edits.saved(profile)
                    },WpRecordingExtension(extension),edits::setAll,edits::reset,labPanel::remoteChanged)
                    liveRemoteController=controller
                    WpBridgeRuntime.install(controller)
                    labPanel.initialSnapshot(initial,initialPower,freezeInitial)
                    if(page==Page.LIVE_PHYSICS)redraw()
                }.onFailure{if(!remoteOnly){message("เปิดห้องทดลองไม่ได้");redraw()}}
            }
        }
    }

    fun reviewWindow(resume:()->Unit):View? {
        val frame=reviewing ?: return null
        val owner=observer ?: return null
        fun leave() { reviewing=null; redraw() }
        fun read() { reviewing=null; resume() }
        return focusReview(context,ui,frame,owner.share,
            prefs.getBoolean("live-route",false) || !frame.guide?.trails.isNullOrEmpty(),
            owner.fineGridEnabled,::leave,::read) { kind,point ->
            owner.mark(frame.index,kind,point)
            read()
        }
    }
    private var compact="กำลังรอโต๊ะ"
    private var shotHint:String?=null
    private var uploadCountAt=0L
    private var uploadCount=""
    private val clearShotHint=Runnable {
        shotHint=null
        monitor?.text=stripText()
    }
    private fun stripText():String {
        val a=observer?.assist
        val status=when {
            a==null -> compact
            observer?.drill!=null -> a.label
            a.state!=PoolAssistAim.State.IDLE || PoolPowerAccess.connected && observer?.practice?.canTap()==true -> a.label
            else -> compact
        }
        if(observer?.autoShotUpload==true && SystemClock.elapsedRealtime()-uploadCountAt>=1000) {
            uploadCountAt=SystemClock.elapsedRealtime()
            uploadCount=" • ↑${WpShotInbox.sent(context)}/${WpShotInbox.pending(context)}"
        }
        val survey=observer?.takeIf{it.boardSurvey && it.lab==null}?.surveyStatus
        val shown=shotHint?.let(::wpStripStatus) ?: observer?.lab?.takeIf{it.grid!=null}?.label ?: survey ?: wpStripStatus(status)
        if (survey==null && (a==null || a.state==PoolAssistAim.State.IDLE || shotHint!=null))
            observer?.notice("STRIP",shown)
        return shown+(observer?.formulaBadge()?.takeIf{it.isNotEmpty()}?.let{" • $it"} ?: "")+if(observer?.autoShotUpload==true)uploadCount else ""
    }

    private fun access() {
        if (PoolPowerAccess.connected) {
            if (observer!=null) resume() else redraw()
            return
        }
        Toast.makeText(context,"เปิด WutFlow • WP ฝึกแรง แล้วกลับเข้าเกม",Toast.LENGTH_LONG).show()
        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
            message("ไปที่การช่วยเหลือพิเศษ → WutFlow • WP ฝึกแรง")
        }
    }

    private var recordStarting=false
    private val predictionLifecycle=PoolPredictionLifecycle()
    private val liveOverlayEnabled get()=prefs.getBoolean("live-route",false) || prefs.getBoolean("live-grid",false)
    val predictionRecoveryPending get()=observer==null && !finishingClip && liveOverlayEnabled && predictionLifecycle.canStart()
    // A menu does not own the prediction switch. Only full-screen frozen
    // image review or a training controller may suspend a live route.
    val expandedPredictionAllowed get()=reviewing==null && observer?.let {
        it.lab==null && it.drill==null && (page==Page.LIVE_PHYSICS || prefs.getBoolean("live-route",false) || it.fineGridEnabled)
    }==true
    val recordButtonVisible get()=observer?.let{it.lab==null && it.drill==null} ?: true
    fun ensurePassive() {
        if(predictionLifecycle.canStart() && !finishingClip && !recordStarting && observer==null &&
            PoolPowerAccess.connected && PoolPowerAccess.researchForeground()==true) {
            startManual(false)
        }
    }
    fun bindRecorder(base:View):View {
        if(!recordButtonVisible)return base
        val dp=context.resources.displayMetrics.density
        val rec=observer?.share==true
        val action=android.widget.Button(context).apply {
            text=if(rec)"■" else "●"
            contentDescription=if(rec)"หยุดอัดคลิป WP" else "เริ่มอัดคลิป WP"
            isAllCaps=false;textSize=19f
            minWidth=0;minimumWidth=0;minHeight=0;minimumHeight=0
            setPadding(0,0,0,0);stateListAnimator=null
            val tint=if(rec)0xFFFF736C.toInt() else OverlayPanelViews.ACCENT
            setTextColor(if(rec)tint else Color.WHITE)
            background=android.graphics.drawable.GradientDrawable().apply {
                shape=android.graphics.drawable.GradientDrawable.OVAL;setColor(OverlayPanelViews.INK)
                setStroke((2*dp).toInt().coerceAtLeast(1),tint)
            }
            setOnClickListener { recordTap() }
        }
        return LinearLayout(context).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=android.view.Gravity.CENTER_VERTICAL
            addView(base,LinearLayout.LayoutParams(0,-1,1f))
            addView(action,LinearLayout.LayoutParams((42*dp).toInt(),(42*dp).toInt()).apply { marginStart=(3*dp).toInt() })
        }
    }
    private fun startManual(share:Boolean) {
        if(closed || finishingClip || updateBusy || recordStarting || observer!=null) return
        if(ScreenCaptureService.active || ScreenCaptureService.captureInProgress) return
        predictionLifecycle.starting()
        observe(manualRecord=share)
    }
    private fun togglePrediction()=toggleOverlay("live-route")
    private fun toggleGrid()=toggleOverlay("live-grid")
    private fun toggleOverlay(key:String) {
        val on=!prefs.getBoolean(key,false)
        prefs.edit { putBoolean(key,on) }
        val owner=observer
        owner?.notice(if (key=="live-grid") "GRID" else "ROUTE",if (on) "เปิด" else "ปิด")
        if(on && owner==null) { predictionLifecycle.explicitEnable(); startManual(false) }
        else if(owner!=null) resume()
        else redraw()
    }
    private fun recordTap() {
        if(closed || finishingClip || updateBusy || recordStarting) return
        val owner=observer
        if(owner==null) { startManual(true);return }
        if(owner.drill!=null || owner.lab!=null) return
        if(owner.share) {
            if(!ScreenCaptureService.toggleManualPoolRecording(owner,false,false))
                message("รอปิดการบันทึกเดิม")
            redraw()
            return
        }
        val stream=prefs.getBoolean("wp-shot-auto",false)
        if(stream && (!PoolPowerAccess.connected || !WpShotInbox.ready(context))) {
            message("เปิดสิทธิ์ WP และเชื่อมรหัสส่งคลิปก่อน");expand();return
        }
        if(!ScreenCaptureService.toggleManualPoolRecording(owner,true,stream)) {
            message("รอการจับภาพพร้อมก่อนเริ่มอัด");return
        }
        redraw()
    }
    private fun quickPower(index:Int):Boolean {
        val pct=WP_QUICK_POWER_LEVELS.getOrNull(index) ?: return false
        val owner=observer
        if(owner!=null && !owner.quickManualPower(pct)) {
            main.removeCallbacks(clearShotHint)
            shotHint="รอช็อตหรือการเล็งนี้จบ"
            monitor?.text=stripText()
            main.postDelayed(clearShotHint,1500L)
            return false
        }
        targetPct=pct;prefs.edit { putInt("target-pct",pct) }
        main.removeCallbacks(clearShotHint);shotHint=null
        compact=owner?.practice?.label() ?: "เป้า $pct%"
        monitor?.text=stripText();shotWindow.refresh(false)
        return true
    }
    private fun powerRow():PoolQuickLevels {
        val presets=WP_QUICK_POWER_LEVELS
        lateinit var levels:PoolQuickLevels
        levels=PoolQuickLevels(context,ui,presets.map { "$it%" },
            presets.map { "แรงแทง $it เปอร์เซ็นต์" },presets.indexOf(observer?.practice?.target ?: targetPct)) { index ->
            if(!closed && quickPower(index))levels.showSelection(index)
        }
        quickLevels=levels
        return levels
    }
    fun resetShotPositions() { shotWindow.resetPositions();manualWindow.resetPositions() }
    fun repositionShot() { shotWindow.reposition();manualWindow.reposition() }
    fun mountShot(width:Int,height:Int,strip:View) {
        val owner=observer
        if(owner==null) {
            if(finishingClip || recordStarting) return
            shotWindow.attach(width,height,strip,powerRow=powerRow()) { _,_ -> startManual(false) }
            return
        }
        val emergency=owner.lab?.let { lab ->
            owner.onLabAction={ action ->
                val boxes=shotWindow.obstacles(strip)
                val manual=if (lab.manualSolo) manualWindow.obstacles(strip)?.first else null
                if (observer!==owner || closed || boxes==null || lab.manualSolo && manual==null)
                    lab.stop("ไม่พบปุ่มควบคุม",LabStop.CONTROL)
                else if (manual!=null && (action !is LabAction.Shoot ||
                        Rect.intersects(manual,Rect(action.plan.x-3,action.plan.y-3,action.plan.x+4,action.plan.endY+4))))
                    lab.stop("ย้าย W ให้พ้นแถบแรงซ้าย",LabStop.CONTROL)
                else PoolPowerAccess.perform(owner,action,boxes.first,boxes.second)
            }
            val stop:()->Unit={
                lab.stop("ผู้ใช้หยุด",LabStop.USER)
                if (observer===owner && !closed) observe()
            }
            stop
        } ?: owner.drill?.let {
            val stop:()->Unit={ if (observer===owner && !closed) observe() }
            stop
        }
        if (owner.assist!=null) owner.controls={ shotWindow.obstacles(strip) }
        shotWindow.attach(width,height,strip,emergency,owner.drill!=null || owner.lab?.learning?.run?.editor==true || owner.lab?.grid!=null,
            powerRow=if(owner.drill==null && owner.lab==null)powerRow() else null) { button,bar ->
            if (observer!==owner || closed || owner.drill!=null || owner.assist?.blocksShot==true) return@attach
            if (!PoolPowerAccess.connected) {
                // Pause the projection before leaving for Android Settings.
                owner.notice("SHOT","เปิดสิทธิ์ WutFlow • WP ฝึกแรง",owner.practice.target)
                page=Page.HOME
                expand()
                access()
                return@attach
            }
            val reason=PoolPowerAccess.trigger(owner,button,bar)
            owner.notice("SHOT",reason ?: "ส่งคำสั่ง W",owner.practice.target)
            if (reason==null) owner.manualShot()
            // A bottom toast covers the middle pocket long enough to
            // invalidate a stationary preview. Use the existing strip.
            main.removeCallbacks(clearShotHint)
            // A live readiness hint must not hide a newly ready W for 1.5 s.
            shotHint=reason?.takeUnless { it==owner.practice.hint() && !owner.practice.canTap() }
            monitor?.text=stripText()
            if (shotHint!=null) main.postDelayed(clearShotHint,1500L)
            shotWindow.refresh(false)
        }
        manualWindow.detach()
        owner.lab?.takeIf { it.manualSolo }?.let { lab ->
            manualWindow.attach(width,height,strip,avoidStop={ shotWindow.obstacles(strip)?.first }) { _,_ ->
                if (observer===owner && !closed && PoolPowerAccess.connected) {
                    val pressed=lab.pressW(SystemClock.elapsedRealtime())
                    manualWindow.refresh(false)
                    monitor?.text=if (pressed) "ตรวจแนวก่อนยิง" else stripText()
                }
            }
        }
    }
    private var origin=""
    private var lastIssue=""
    val quickPowerVisible get()=observer?.let { it.lab==null && it.drill==null }==true

    fun bindMonitor(label:TextView):View {
        monitor=label
        label.text=stripText()
        val owner=observer ?: return label
        val a=owner.assist ?: return label
        if(owner.boardSurvey)return label
        val dp=context.resources.displayMetrics.density
        val showMini=owner.drill==null && prefs.getBoolean("live-route",false) && prefs.getBoolean("focus-mini",false)
        val dual=owner.drill==null
        val width=(34*dp).toInt()
        label.setPadding(((if (showMini) 46 else 4)*dp).toInt(),0,if (dual) width*2 else width,0)
        fun button(automatic:Boolean)=AssistButton(context,{ a.active },automatic) {
            if (observer===owner && !closed) {
                resumeAfterTap()
                main.removeCallbacks(clearShotHint)
                shotHint=null
                owner.toggleAssist(automatic)
            }
        }
        val crosshair=button(false)
        val autoHole=if (dual) button(true) else null
        fun showAction() {
            autoHole?.update(a)
            crosshair.update(a)
            if (owner.drill!=null) crosshair.contentDescription=when {
                a.selecting && owner.drill?.queue!=null -> "เริ่มฝึกตามคิว"
                a.state==PoolAssistAim.State.READY -> "เลือกเป้าใหม่"
                a.active -> "ยกเลิกการหันคิว"
                else -> "เลือกลูกฝึกหันคิว"
            }
        }
        showAction()
        owner.assistChanged={
            showAction()
            val text=stripText()
            if (label.text.toString()!=text) label.text=text
            quickLevels?.showSelection(WP_QUICK_POWER_LEVELS.indexOf(owner.practice.target))
            shotWindow.refresh(!a.blocksShot && owner.practice.canTap())
        }
        val statusRow=android.widget.FrameLayout(context).apply {
            addView(label,android.widget.FrameLayout.LayoutParams(-1,-1))
            if (showMini) {
                val preview=FocusMini(context)
                mini=preview
                addView(preview,android.widget.FrameLayout.LayoutParams((38*dp).toInt(),(19*dp).toInt(),
                    android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START).apply {
                    marginStart=(5*dp).toInt()
                })
            }
            if (autoHole!=null) addView(autoHole,android.widget.FrameLayout.LayoutParams(
                width,-1,android.view.Gravity.END).apply { marginEnd=width })
            addView(crosshair,android.widget.FrameLayout.LayoutParams(width,-1,android.view.Gravity.END))
        }
        return statusRow
    }
    private var status=""
    private var statusLabel: TextView?=null
    private var closed=false
    private var detection: Detection?=null
    private var report=JSONObject()
    private var version="…"
    private var official="…"
    private var availableUpdate:String?=null
    private var updateBusy=false
    private var updateStatus="ตรวจสอบรุ่น WP จากช่องอัปเดตโดยตรง"
    private var formulaStatus="สูตร GitHub: กำลังตรวจสอบ"
    private var formulaSyncing=false
    private val formulaWatch=object:Runnable{
        override fun run(){
            if(closed)return
            syncFormula()
            main.postDelayed(this,120_000L)
        }
    }
    private fun syncFormula() {
        if(closed || formulaSyncing)return
        formulaSyncing=true
        // Download using its own short-lived thread; SQLite installs atomically.
        Thread {
            val result=runCatching { PoolStore(context.applicationContext).use { syncStore ->
                val changed=PoolUpdates(context.applicationContext).syncFormula(syncStore)
                Triple(changed,"สูตร GitHub ${syncStore.formulaVersion()} • เครื่องแก้ ${syncStore.deviceFormulaCount()} ค่า",syncStore.model())
            } }
            val summary=result.getOrNull()?.second ?: "สูตรในเครื่อง"
            main.post {
                if(closed)return@post
                formulaSyncing=false
                if(result.getOrNull()?.first==true)result.getOrNull()?.third?.let{observer?.queueFormula(it)}
                formulaStatus=summary+if(result.isFailure)" • ใช้ค่าที่เก็บไว้ (ตรวจออนไลน์ไม่ได้)" else if(result.getOrNull()?.first==true)" • อัปเดตแล้ว มีผลช็อตถัดไปเมื่อโต๊ะนิ่ง" else " • ล่าสุด"
                if(page==Page.MODEL || page==Page.PHYSICS)redraw()
            }
        }.apply{isDaemon=true;name="WP-formula-sync"}.start()
    }
    private var history=listOf<String>()
    var observer: PoolObserver?=null
        private set
    val pageId get() = "pool-"+page.name
    val resetScroll get()=page==Page.HOME
    val homeHeightDp:Int? get() {
        if (page!=Page.HOME || observer==null) return null
        return (if (PoolPowerAccess.connected) 214 else 267)+(if (observer?.share==true) 40 else 0)
    }

    init {
        WpBridgeRuntime.registerLabOpener(remoteLabOpener)
        // Preserve a saved user choice across upgrades; the default remains off
        // when no preference exists. Only togglePrediction writes live-route.
        if (!prefs.getBoolean("prediction-visibility-v2",false)) prefs.edit {
            putBoolean("prediction-visibility-v2",true)
        }
        PoolUploadJob.suspendLegacy(context)
        WpAimReportInbox.schedule(context)
        GameSession.poolWorker.execute {
            if(!closed) runCatching {
                WpAimReportInbox.recoverProfile(context.applicationContext,BuildConfig.VERSION_NAME,store.model().version)
            }.onSuccess{queued->
                if(queued)main.post{
                    if(!closed && observer==null && !finishingClip) message("พบข้อมูลฝึกเดิม • "+WpAimReportInbox.status(context))
                }
            }
        }
        refresh()
        syncFormula()
        main.postDelayed(formulaWatch,120_000L)
    }

    private fun message(value: String) {
        if (value in listOf("ทำรายการไม่สำเร็จ • ตรวจพื้นที่ว่างแล้วลองใหม่","รอปิดการบันทึกเดิม",
                "ไม่มีภาพโต๊ะที่อ่านได้ • ย่อแผงเพื่อรับภาพใหม่","หยุดการอัดหรือฟังก์ชันก่อน"))
            observer?.notice("SYSTEM",value)
        status=value
        statusLabel?.text=value
    }
    private fun <T> background(work: ()->T,done: (T)->Unit) {
        GameSession.poolWorker.execute {
            val result=runCatching(work)
            main.post {
                if (!closed) result.fold(done,{
                    message("ทำรายการไม่สำเร็จ • ตรวจพื้นที่ว่างแล้วลองใหม่")
                    redraw()
                })
            }
        }
    }
    private data class Snapshot(val report: JSONObject,val version: String,val official:String,val history: List<String>)
    private fun refresh() {
        background({
            val r=store.progress().report().put("meter",store.pulls().summary())
            r.put("power_stats",store.powerHistory().summary()).put("last_power",store.lastPower())
                .put("expert",store.physicsExpertSummary())
                .put("lab",PoolLabStore(store).memory().state)
            if(page==Page.BOARD_SURVEY)r.put("grid",store.gridBook().report())
            store.comparison()?.let { r.put("comparison",it) }
            store.screenResult()?.let { r.put("screen_result",it) }
            Snapshot(r,store.model().version,store.officialVersion(),store.history())
        }) {
            report=it.report
            version=it.version
            official=it.official
            history=it.history
            if (page in listOf(Page.BOARD_SURVEY,Page.LAB_STATS,Page.HISTORY,Page.STATS,Page.MODEL,Page.PHYSICS)) redraw()
        }
    }
    private fun remoteUpdate(install:Boolean) {
        if(closed || updateBusy || observer!=null)return
        val next=availableUpdate
        if(install && next==null)return
        updateBusy=true
        updateStatus=if(install) "กำลังดาวน์โหลด ตรวจลายเซ็น และทดสอบโมเดล…" else "กำลังตรวจสอบรุ่น WP…"
        redraw()
        GameSession.poolWorker.execute {
            val result=runCatching {
                val remote=PoolUpdates(context.applicationContext)
                if(install) {
                    check(remote.install(store,requireNotNull(next)))
                    null
                } else remote.available(store)
            }
            main.post {
                if(closed)return@post
                updateBusy=false
                result.fold({available->
                    availableUpdate=available
                    updateStatus=if(install) "อัปเดตโมเดล WP สำเร็จ"
                        else if(available==null) "ใช้รุ่นทางการล่าสุดแล้ว" else "พบรุ่น WP $available"
                    if(install){
                        detection=null
                    }
                },{
                    availableUpdate=null
                    updateStatus=if(install) "คงโมเดลเดิม • ตรวจลายเซ็นหรือผลทดสอบไม่ผ่าน"
                        else "ตรวจสอบ WP ไม่สำเร็จ • ลองใหม่เมื่อเชื่อมต่อ"
                })
                refresh()
                redraw()
            }
        }
    }

    private fun rollbackModel() {
        if(closed || updateBusy || observer!=null)return
        updateBusy=true
        availableUpdate=null
        redraw()
        GameSession.poolWorker.execute {
            val result=runCatching{store.rollback()}
            main.post {
                if(closed)return@post
                updateBusy=false
                updateStatus=if(result.getOrDefault(false)) "ย้อนรุ่น WP แล้ว" else "ยังไม่มีรุ่นก่อนหน้า"
                detection=null
                refresh()
                redraw()
            }
        }
    }

    private fun show(next: Page) {
        page=next
        if (next in listOf(Page.BOARD_SURVEY,Page.LAB_STATS,Page.HISTORY,Page.MODEL,Page.STATS,Page.PHYSICS)) refresh()
        redraw()
    }

    private val aimPrefs=context.getSharedPreferences("wp-aim-training",Context.MODE_PRIVATE)
    private fun aimMemory()=runCatching { JSONObject(aimPrefs.getString("profile",null) ?: "{}") }.getOrDefault(JSONObject())
    private fun beginAim(lesson:AimLesson) {
        if (closed || page!=Page.AIM_DRILL || observer?.let{ it.lab!=null || it.drill!=null || it.share }==true || finishingClip || updateBusy) return
        auto.startProblem()?.let { message(it); redraw(); return }
        val drill=AimDrill(lesson,10,SystemClock.elapsedRealtime(),aimMemory(),continuous=true,queued=lesson==AimLesson.BALL) { raw ->
            aimPrefs.edit { putString("profile",raw) }
        }
        observe(drill=drill)
    }
    private fun beginSurvey() {
        if(closed || finishingClip || updateBusy)return
        val owner=observer
        if(owner==null) {
            observe(manualRecord=prefs.getBoolean("record_game",false),survey=true)
        } else {
            if(owner.share || owner.lab!=null || owner.drill!=null)return
            owner.enableSurvey()
            page=Page.HOME
            resume()
            if(prefs.getBoolean("record_game",false))recordTap()
        }
    }

    private fun observe(settings:LabSettings?=null,drill:AimDrill?=null,manualRecord:Boolean?=null,survey:Boolean=false) {
        if(finishingClip)return
        if (observer!=null && (settings!=null || drill!=null)) {
            val old=observer ?: return
            if(old.share || old.lab!=null || old.drill!=null) {message("หยุดการอัดหรือฟังก์ชันก่อน");redraw();return}
            endObservation("เปลี่ยนฟังก์ชัน WP")
            ScreenCaptureService.stopSession(context)
            var tries=0
            val next=object:Runnable {
                override fun run() {
                    if(closed)return
                    if(!ScreenCaptureService.active && !ScreenCaptureService.captureInProgress)
                        observe(settings,drill,manualRecord,survey)
                    else if(++tries<50)main.postDelayed(this,100)
                    else message("ปิดการอ่านจอเดิมไม่สำเร็จ")
                }
            }
            main.post(next);return
        }
        if (observer!=null) {
            // Stopping a session must not turn off the user's route switch.
            endObservation(observer?.lab?.label ?: if(observer?.drill!=null)"จบการฝึก" else "หยุดบันทึกแล้ว")
            ScreenCaptureService.stopSession(context)
            return
        }
        detection=null
        page=Page.HOME
        origin="ภาพหน้าจอล่าสุด"
        lastIssue=""
        if (settings!=null && auto.startProblem()!=null) {
            message("")
            redraw()
            return
        }
        if(settings!=null || survey || drill!=null)formulaMode=false
        val initial=settings?.cap ?: targetPct
        val grid=if(survey && settings!=null)GridSession({store.gridBook()},store::saveGrid) else null
        val practice=PowerPractice(initial,settings?.cap,solo=grid!=null)
        val lab=settings?.let { PoolAutoPlay(it,PoolLabStore(store),practice,grid=grid) }
        compact=lab?.label ?: if (PoolPowerAccess.connected) practice.label() else "แตะ W เปิดสิทธิ์"
        val requested=manualRecord ?: (prefs.getBoolean("record_game",false) || prefs.getBoolean("wp-shot-auto",false))
        val stream=requested && prefs.getBoolean("wp-shot-auto",false)
        if(stream && !PoolPowerAccess.connected) {
            message("เปิดสิทธิ์ WP เพื่อยืนยันว่าเกมอยู่ด้านหน้า");redraw();return
        }
        if(stream && !WpShotInbox.ready(context)) {
            message("เชื่อมสิทธิ์ส่ง WP ก่อน");redraw();return
        }
        predictionLifecycle.starting()
        observer=PoolObserver(context.applicationContext,store,practice,requested,lab,drill,stream,survey,{formulaMode}) { d,text ->
            if (d!=null) {
                detection=d
                origin="ภาพหน้าจอล่าสุด"
                lastIssue=""
            } else {
                origin="ภาพก่อนหน้าที่อ่านได้"
                lastIssue=text.substringBefore("\n")
            }
            val sample=observer?.images?.current
            mini?.update(sample)
            livePhysicsPanel?.takeIf{it.isAttachedToWindow || it.hasRemoteWork()}?.let{panel->
                val stationary=observer?.livePhysicsFrame
                panel.offer(stationary,practice.target)
                panel.observeBoard(sample,stationary!=null,observer?.frameIssue?:FrameIssue.OVERLAY,practice.target)
            }
            shotWindow.refresh(observer?.assist?.blocksShot!=true && practice.canTap())
            if (lab?.manualSolo==true) manualWindow.refresh(lab.manualReady(SystemClock.elapsedRealtime()))
            val line=observer?.takeIf { drill!=null }?.assist?.label ?: lab?.label ?: if (PoolPowerAccess.connected) practice.label() else "แตะ W เปิดสิทธิ์ • เป้า ${practice.target}%"
            if (compact!=line || lab?.manualSolo==true || observer?.autoShotUpload==true || observer?.boardSurvey==true || formulaMode) {
                compact=line
                val status=stripText()
                if (monitor?.text?.toString()!=status) monitor?.text=status
            }
            message(line+"\n"+text+if(observer?.autoShotUpload==true) "\nGitHub"+uploadCount else "")
            if(drill?.mastered==true) {
                val owner=observer
                if(owner?.drill===drill) {
                    // The capture owner closes and queues one numeric report.
                    endObservation(drill.result)
                    ScreenCaptureService.stopSession(context)
                }
                return@PoolObserver
            }
            if (lab?.running==false) main.post {
                if (!closed && observer?.lab===lab) {
                    endObservation(lab.label)
                    ScreenCaptureService.stopSession(context)
                }
            }
        }
        message("รอสิทธิ์อ่านหน้าจอ")
        requestCapture()
    }
    private var aimReportWatch:Runnable?=null
    private fun watchAimReport(reason:String) {
        aimReportWatch?.let(main::removeCallbacks)
        val check=object:Runnable{
            override fun run(){
                if(closed || observer!=null)return
                val upload=WpAimReportInbox.status(context)
                if(upload.contains("รอส่ง"))main.postDelayed(this,1500L)
                else if(upload.isNotBlank() && page==Page.AIM_DRILL && !finishingClip){
                    message(reason+"\n"+upload);redraw()
                }
            }
        }
        aimReportWatch=check;main.postDelayed(check,1000L)
    }
    fun endObservation(reason:String,fromCapture:Boolean=false) {
        leaveLivePhysics()
        reviewing=null
        val owner=observer ?: return
        observer=null
        if(owner.lab!=null || owner.drill!=null) predictionLifecycle.trainingEnded()
        else if(fromCapture) predictionLifecycle.captureEnded(reason,prefs.getBoolean("live-route",false) || owner.fineGridEnabled)
        owner.lab?.stop(reason.removePrefix("หยุด • "))
        val willFinish=owner.share && (fromCapture || ScreenCaptureService.active)
        pendingMovie=owner.takeIf { willFinish }
        finishingClip=willFinish
        page=when {
            owner.lab?.grid!=null -> Page.BOARD_SURVEY
            owner.drill!=null -> Page.AIM_DRILL
            else -> Page.HOME
        }
        owner.recordingEnding(if(owner.lab?.grid!=null)"GRID_${owner.lab.stopCode ?: LabStop.ENDED}" else reason)
        owner.close()
        formulaMode=false
        if(owner.lab?.grid!=null)refresh()
        val detail=listOf(reason,owner.aimReportStatus,if(willFinish)"กำลังบันทึกวิดีโอ…" else "").filter{it.isNotBlank()}.joinToString("\n")
        message(detail)
        if(owner.aimReportStatus.startsWith("รายงานฝึก"))watchAimReport(reason)
        if (owner.lab!=null || owner.drill!=null) expand() else redraw()
    }
    fun movieFinished(owner:PoolObserver,clip:com.wutflow.app.RecordedClip?):Boolean {
        if(closed || pendingMovie!==owner)return false
        pendingMovie=null
        finishingClip=false
        val result=if(owner.autoShotUpload) "ส่งแล้ว ${WpShotInbox.sent(context)} • รอส่ง ${WpShotInbox.pending(context)}"
            else if (clip==null) "ไม่มีวิดีโอที่บันทึกสำเร็จ • ไม่ส่งข้อมูล" else "บันทึกวิดีโอสำเร็จแล้ว"
        message(owner.lab?.let { it.label+"\n"+result } ?: if(owner.drill!=null)
            listOf(owner.drill.result.takeIf{owner.drill.mastered} ?: "จบการฝึก",if(owner.aimReportStatus.isNotBlank())WpAimReportInbox.status(context).ifBlank{owner.aimReportStatus} else "",result).filter{it.isNotBlank()}.joinToString("\n") else result)
        return true
    }
    fun manualMovieFinished(owner:PoolObserver,clip:com.wutflow.app.RecordedClip?,stream:Boolean):Boolean {
        if(closed || observer!==owner)return false
        message(if(stream) "ส่งแล้ว ${WpShotInbox.sent(context)} • รอส่ง ${WpShotInbox.pending(context)}"
            else if(clip!=null) "บันทึกวิดีโอสำเร็จแล้ว" else "ไม่มีวิดีโอที่บันทึกสำเร็จ • ไม่ส่งข้อมูล")
        return true
    }
    fun uploadStatus(value:String) { message(value) }
    fun detach() {
        observer?.apply {
            controls=null
            assistChanged=null
            if(assist?.recoverInput("รอหน้าต่าง WP กลับมา")!=true)cancelAssist()
        }
        main.removeCallbacks(clearShotHint)
        shotHint=null
        statusLabel=null
        monitor=null
        quickLevels=null
        manualWindow.detach()
        shotWindow.detach()
        mini?.update(null)
        mini=null
    }
    fun close() {
        if (closed) return
        closed=true
        recordStarting=false
        WpBridgeRuntime.unregisterLabOpener(remoteLabOpener)
        leaveLivePhysics()
        observer?.close()
        observer=null
        main.removeCallbacksAndMessages(null)
        detach()
        detection=null
        reviewing=null
        GameSession.poolWorker.execute { store.close() }
    }

    fun body(): LinearLayout {
        if(!expandedPredictionAllowed)observer?.flush()
        val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        fun add(view: View,height: Int=-2) {
            body.addView(view,LinearLayout.LayoutParams(-1,height).apply {
                topMargin=(5*context.resources.displayMetrics.density).toInt()
            })
        }
        fun note(text: String) = add(ui.note(text))
        fun action(name: String,active: Boolean=true,accent: Boolean=false,click: ()->Unit) {
            val color=if (accent) OverlayPanelViews.ACCENT else OverlayPanelViews.SURFACE
            add(ui.button(name,color,click).apply { isEnabled=active && !updateBusy })
        }
        fun diagram(balls: List<Ball>,holes: List<V>,run: Run?=null) =
            add(Diagram(context,balls,holes,run),(144*context.resources.displayMetrics.density).toInt())
        fun pair(left:String,first:()->Unit,right:String,second:()->Unit,primary:Boolean=false) {
            add(LinearLayout(context).apply {
                val gap=(5*context.resources.displayMetrics.density).toInt()
                addView(ui.button(left,if (primary) OverlayPanelViews.ACCENT else OverlayPanelViews.SURFACE,first)
                    .apply { isEnabled=!updateBusy },LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=gap })
                addView(ui.button(right,OverlayPanelViews.SURFACE,second).apply { isEnabled=!updateBusy },
                    LinearLayout.LayoutParams(0,-2,1f))
            })
        }
        fun grid(vararg items: Pair<String,()->Unit>) {
            for (cells in items.toList().chunked(2)) add(LinearLayout(context).apply {
                val gap=(5*context.resources.displayMetrics.density).toInt()
                cells.forEachIndexed { i,(name,click) ->
                    addView(ui.button(name,OverlayPanelViews.SURFACE,click).apply { isEnabled=!updateBusy },
                        LinearLayout.LayoutParams(0,-2,1f).apply { if (i==0) marginEnd=gap })
                }
            })
        }
        fun toggle(name: String,key: String,default: Boolean) =
            add(android.widget.CheckBox(context).apply {
                text=name
                textSize=14f
                setTextColor(Color.WHITE)
                minHeight=(44*context.resources.displayMetrics.density).toInt()
                isChecked=prefs.getBoolean(key,default)
                setOnCheckedChangeListener { _,value -> prefs.edit { putBoolean(key,value) } }
            })
        fun shotUploadOption() {
            add(android.widget.CheckBox(context).apply {
                text="ส่งช็อตเข้า GitHub ส่วนตัวอัตโนมัติ"
                textSize=13f;setTextColor(Color.WHITE)
                isChecked=prefs.getBoolean("wp-shot-auto",false) && WpShotInbox.ready(context)
                setOnCheckedChangeListener { button,value ->
                    if(value && !WpShotInbox.ready(context)) {
                        button.isChecked=false
                        context.startActivity(Intent(context,WpShotSetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } else {
                        prefs.edit { putBoolean("wp-shot-auto",value) }
                        if(value) WpShotInbox.schedule(context)
                    }
                }
            })
            if(WpShotInbox.ready(context)) {
                note("GitHub • ส่งแล้ว ${WpShotInbox.sent(context)} • รอส่ง ${WpShotInbox.pending(context)}")
                WpShotInbox.issue(context)?.let{note(it)}
            }
        }
        fun applyPower(pct: Int) {
            targetPct=pct
            prefs.edit { putInt("target-pct",pct) }
            val owner=observer
            if (owner==null) show(Page.HOME)
            else {
                // Already paused. Preserve consent, upload queue and session ID.
                GameSession.poolWorker.execute { owner.practice.select(pct) }
                page=Page.HOME
                compact="เป้า $pct% • วัด –"
                resume()
            }
        }
        if (page!=Page.HOME) action("‹ เมนู WP") { show(Page.HOME) }
        if (page !in listOf(Page.POWER,Page.LAB_OPTIONS,Page.LAB_STATS) &&
            status.isNotBlank() && (page!=Page.HOME || observer==null)) {
            add(ui.note(status,true).also { statusLabel=it })
        }
        when (page) {
            Page.AIM_DRILL -> if (!finishingClip && observer?.let{it.lab!=null || it.drill!=null || it.share}!=true) {
                note("วางลูก → เลือกขั้น → แตะเป้าเลือกลูกตามลำดับ → แตะเป้าอีกครั้งเพื่อเริ่ม")
                add(ui.recordingCheckbox(prefs) {})
                shotUploadOption()
                note("ฝึก 36 มุม ทุก 10° • ผ่าน 3 ชุดติดกันแล้วจบเอง")
                note("ส่ง Log เมื่อหยุดหรือฝึกสำเร็จ และส่งสถิติเดิมครั้งเดียว แม้ไม่อัดคลิป")
                WpAimReportInbox.status(context).takeIf{it.isNotBlank()}?.let{note(it)}
                if (!PoolPowerAccess.connected) action("เปิดสิทธิ์ควบคุม WP") { access() }
                action("1   เลือกคิวลูก • ฝึกหันเข้ากลาง",PoolPowerAccess.connected,true) { beginAim(AimLesson.BALL) }
                action("2   เลือกลูกและหลุม • ฝึกแนวลง",PoolPowerAccess.connected) { beginAim(AimLesson.POCKET) }
                note("สนามฝึกฟรี • หันคิวอย่างเดียว ไม่แทงจริง • ขั้น 2 เลือกแรงตามผลทำนาย")
                note("เลือกได้ทุกลูกที่วางบนโต๊ะฝึก • แตะลูกเดิมเอาออก • ผ่านแล้วไปลูกถัดไป")
                val aimProfile=aimMemory()
                note("เลือกลูก: "+AimCoverage(aimProfile,AimLesson.BALL).summary())
                note("เลือกหลุม: "+AimCoverage(aimProfile,AimLesson.POCKET).summary())
                aimProfile.optJSONObject("last")?.let { last ->
                    val delta=if (last.has("error_deg")) "คลาด ${last.getDouble("error_deg")}°" else "ยังไม่ยืนยันมุม"
                    note("ล่าสุด $delta • ${last.optInt("drags")} ลาก • ${last.optLong("elapsed_ms")} ms")
                }
            }
            Page.BOARD_SURVEY -> {
                note("ตาราง 8 × 4 • หากขอบบนถูกบัง ให้เห็นขอบล่าง 6 จุดและด้านข้างฝั่งละ 3 จุด")
                note("วางลูกขาวตามช่อง เล่นเองตามปกติ ระบบไม่ขยับลูกหรือยิงเอง")
                add(ui.recordingCheckbox(prefs) {})
                note("ติ๊กอัดเพื่อส่งคลิปจริงและพิกัดอ้างอิงพร้อมรายงาน WP เดิม")
                action("เริ่มเก็บข้อมูลกระดาน",observer?.let{!it.share && it.lab==null && it.drill==null}!=false,true) { beginSurvey() }
                note("ห้องทดลองอัตโนมัติ • เปิดแถบจัดลูกในสนามฝึกเดี่ยวที่อนุญาต เหลือลูกขาวลูกเดียว สปินกลาง ห้ามใช้ในแมตช์")
                note("ระบบจะย้ายลูก เล็ง และยิงต่อเนื่อง กดหยุดได้ทุกเมื่อ บันทึกพิกัดในเครื่องแม้ไม่อัดวิดีโอ")
                if(!PoolPowerAccess.connected)action("เปิดสิทธิ์ควบคุม WP") { access() }
                auto.startProblem()?.let{note(it)}
                action("ยืนยันสนามฝึก • เริ่มเก็บอัตโนมัติ",auto.startProblem()==null &&
                    observer?.let{!it.share && it.lab==null && it.drill==null}!=false && !updateBusy,true) {
                    observe(settings=LabSettings(cap=100,untimed=true),survey=true)
                }
                note(report.optString("grid","กำลังอ่านข้อมูลห้องทดลอง"))
            }
            Page.FUNCTIONS -> {
                add(auto.launch(::access,{ settings->observe(settings) },::togglePrediction,!updateBusy,
                    if(observer?.boardSurvey==true) null else ::toggleGrid))
                action("ฝึกหันคิว") { show(Page.AIM_DRILL) }
                action("เก็บข้อมูลกระดาน") { show(Page.BOARD_SURVEY) }
                action("ตั้งค่าออโต้") { show(Page.LAB_OPTIONS) }
                action("ปรับสูตรฟิสิกส์",observer?.let{it.lab!=null || it.drill!=null || it.boardSurvey}!=true,true){openLivePhysics()}
            }
            Page.HOME -> {
                val owner=observer
                when {
                    finishingClip -> Unit
                    owner==null -> {
                        add(auto.launch(::access,{ settings ->
                            if (!closed && page==Page.HOME && observer==null && !updateBusy) observe(settings)
                        },::togglePrediction,!updateBusy,::toggleGrid))
                        action("ปรับสูตรฟิสิกส์",!updateBusy,true){openLivePhysics()}
                        shotUploadOption()
                        action("ฝึกหันคิว") { show(Page.AIM_DRILL) }
                        action("เก็บข้อมูลกระดาน") { show(Page.BOARD_SURVEY) }
                        grid("ตั้งค่าออโต้" to { show(Page.LAB_OPTIONS) },"เพิ่มเติม" to { show(Page.MORE) })
                        note("A เลือกลูกให้ระบบหาหลุม • เป้า เลือกลูกแล้วเลือกหลุมเอง")
                        note("ช่วยเล็งอย่างเดียว ไม่แทงให้ • เฉพาะสนามฝึกเดี่ยวฟรีที่อนุญาต")
                    }
                    owner.drill!=null -> {
                        pair("กลับไปฝึก",resume,"จบการฝึก",{ observe() },true)
                        note("แตะเป้าเพื่อเลือกคิว/เริ่มฝึก หรือหยุดหมุนชั่วคราว")
                    }
                    owner.lab!=null -> action("หยุดเล่นอัตโนมัติ") { observe() }
                    else -> {
                        pair("กลับไปยิง",resume,if(owner.boardSurvey)"จบเก็บข้อมูล" else "หยุด",{ observe() },true)
                        if(owner.boardSurvey)note(owner.surveyStatus+" • วางลูกตามช่องและยิงเอง")
                        add(LinearLayout(context).apply {
                            for (pct in WP_QUICK_POWER_LEVELS) addView(ui.button("$pct%",
                                if (pct==targetPct) OverlayPanelViews.PRIMARY else OverlayPanelViews.SURFACE) { applyPower(pct) },
                                LinearLayout.LayoutParams(0,-2,1f))
                        })
                        grid("ปรับแรง $targetPct%" to { show(Page.POWER) },"เพิ่มเติม" to { show(Page.MORE) })
                        val routeLabel=if(prefs.getBoolean("live-route",false)) "ปิดเส้นทำนาย" else "เปิดเส้นทำนาย"
                        if(!owner.boardSurvey)action("ปรับสูตรฟิสิกส์",!updateBusy,true){openLivePhysics()}
                        if(formulaMode)action("จบปรับสูตร • เล่นปกติ"){formulaMode=false;leaveLivePhysics();redraw()}
                        if(owner.boardSurvey) action(routeLabel,click=::togglePrediction)
                        else pair(routeLabel,::togglePrediction,fineGridLabel(owner.fineGridEnabled),::toggleGrid)
                        if (!PoolPowerAccess.connected) action("เปิดสิทธิ์ W") { access() }
                        if (!owner.share) {
                            shotUploadOption()
                            action("ฟังก์ชัน WP") { show(Page.FUNCTIONS) }
                        }
                        if (owner.share) note("พักอ่านภาพ • วิดีโอยังบันทึกอยู่")
                    }
                }
            }
            Page.LAB_OPTIONS -> {
                add(auto.options(redraw))
                action("ดูสถิติและกราฟแรง") { show(Page.LAB_STATS) }
            }
            Page.LAB_STATS -> add(auto.stats(report.optJSONObject("lab")))
            Page.MORE -> {
                observer?.let { owner ->
                    fun inspect(frame:FocusFrame?) {
                        if (frame==null) message("ไม่มีภาพโต๊ะที่อ่านได้ • ย่อแผงเพื่อรับภาพใหม่")
                        else { reviewing=frame; redraw() }
                    }
                    action("ตรวจเส้นบนภาพล่าสุด") { inspect(owner.images.current) }
                    action("ตรวจภาพก่อนลูกเคลื่อน") { inspect(owner.images.before) }
                    owner.images.lastTrails?.let { shot ->
                        action("แยกเส้นช็อตล่าสุด") { inspect(shot) }
                    }
                }
                if (observer==null) grid("แรงเล็งเอง $targetPct%" to { show(Page.POWER) },
                    "ตั้งค่าทั่วไป" to { show(Page.MODEL) })
                else action("ตั้งค่าทั่วไป") { show(Page.MODEL) }
                note("ผลการเรียนรู้")
                grid("ตรวจจับล่าสุด" to { show(Page.DETECTION) },"สถิติ" to { show(Page.STATS) },
                    "ประวัติ" to { show(Page.HISTORY) },"ฟิสิกส์" to { show(Page.PHYSICS) })
            }
            Page.POWER -> {
                var selected=targetPct
                val target=ui.note(context.getString(R.string.pool_target_pct,selected),true)
                add(target)
                val slider=SeekBar(context).apply {
                    min=1
                    max=100
                    progress=selected
                    contentDescription="เลือกแรง 1 ถึง 100 เปอร์เซ็นต์"
                    setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(bar:SeekBar,value:Int,user:Boolean) {
                            selected=value
                            target.text=context.getString(R.string.pool_target_pct,value)
                        }
                        override fun onStartTrackingTouch(bar:SeekBar) = Unit
                        override fun onStopTrackingTouch(bar:SeekBar) = Unit
                    })
                }
                add(LinearLayout(context).apply {
                    for (pct in WP_QUICK_POWER_LEVELS) addView(ui.button("$pct%",OverlayPanelViews.SURFACE) {
                        slider.progress=pct
                    },LinearLayout.LayoutParams(0,-2,1f))
                })
                add(LinearLayout(context).apply {
                    addView(ui.button("−1",OverlayPanelViews.SURFACE) { slider.progress-- },LinearLayout.LayoutParams(0,-2,1f))
                    addView(slider,LinearLayout.LayoutParams(0,-1,3f))
                    addView(ui.button("+1",OverlayPanelViews.SURFACE) { slider.progress++ },LinearLayout.LayoutParams(0,-2,1f))
                })
                action(if (observer==null) "ใช้แรงนี้" else "ใช้แรงนี้แล้วกลับเกม",accent=true) { applyPower(selected) }
            }
            Page.DETECTION -> {
                val d=detection
                if (lastIssue.isNotEmpty()) note(lastIssue)
                if (d==null) note("ยังไม่มีภาพโต๊ะที่ตรวจได้")
                else {
                    val cue=if (d.balls.any { it.number==0 }) "เห็นลูกขาว" else "รอลูกขาว"
                    note("$origin • ${d.table.w} × ${d.table.h} px\n$cue • หลุม ${d.pockets.size}/6")
                    if (origin!="สนามฝึก" && !d.positionsOnly) {
                        val s=d.surround
                        note("รางขวา ${s.tray ?: "–"} • ไอคอนบนซ้าย ${s.leftGroup ?: "–"} ขวา ${s.rightGroup ?: "–"}\n"+
                            "ไอคอนกลุ่มไม่นับเพิ่ม • – ยังอ่านไม่ได้")
                        if (d.countConflict) note("ยอดในรางอาจคลาดเคลื่อน")
                    }
                    diagram(d.balls.map { Ball(it.number ?: -1,it.center,it.radius) },d.pockets)
                    val u=d.ui
                    note("ดึงไม้ซ้าย ${u.pull?.let { "${(it*100).toInt()}%" } ?: "รอจุดพักและปลายไม้"} • แรงจากมาตรวัด ${u.power?.let { "%.1f%%".format(it*100) } ?: "–"}\n"+
                        "คิว ${u.cueAngle ?: "–"}° • เล็ง ${u.aimAngle ?: "–"}°\nวงสัมผัส ${u.contact?.xy() ?: "–"} • สปิน ${u.spin?.vector() ?: "–"}")
                    note("หน่วยระยะ = ความสูงโต๊ะ • ความเร็ว = ความสูงโต๊ะ/วินาที")
                }
            }
            Page.LIVE_PHYSICS -> {
                val panel=livePhysicsPanel
                if(panel==null) {
                    note(if(livePhysicsLoading)"กำลังเปิดห้องทดลอง" else "ลองเปิดห้องทดลองอีกครั้ง")
                    if(!livePhysicsLoading)action("เปิดห้องทดลอง"){openLivePhysics()}
                } else {
                    (panel.parent as? android.view.ViewGroup)?.removeView(panel)
                    add(panel)
                    panel.offer(observer?.livePhysicsFrame,observer?.practice?.target ?: targetPct)
                }
            }
            Page.PHYSICS -> {
                action("ปรับสูตรฟิสิกส์",observer?.let{it.lab!=null || it.drill!=null || it.boardSurvey}!=true,true){openLivePhysics()}
                note(report.optString("screen_result","ยังไม่มีผลการทำนายจากเกมจริง"))
                note(report.optString("last_power","ยังไม่มีข้อมูลแรงแทง"))
            }
            Page.STATS -> {
                note(report.optString("expert","WP Expert • รอหลักฐานเกมจริง"))
                note(report.optString("screen_result","คำทายจากจอจริง • รอสอบเทียบไม้ซ้ายและแนวเล็ง"))
                note(report.optString("meter","กำลังอ่านสถิติไม้ซ้าย"))
                note(report.optString("last_power","ยังไม่มีช็อต")+"\n"+report.optString("power_stats",""))
            }
            Page.HISTORY -> note(history.joinToString("\n").ifEmpty { "ยังไม่มีประวัติ" })
            Page.MODEL -> {
                note("WP $version • ทางการ $official")
                toggle("สูตรลูกขาวทดลอง 2.0 (ไม่ใส่สปิน)",PoolSoloFormula.PREF,true)
                note("ปิดเพื่อย้อนกลับสูตรเดิม • ใช้เฉพาะลูกขาวเดี่ยว ไม่เปลี่ยนลูกสี/สปิน")
                toggle("สีเส้นตามลูก","route-by-ball",true)
                toggle("แสดงแนวในแถบ WP","focus-mini",false)
                note("ข้าวหลามตัด = จุดชน • วงเล็ก = จุดหยุด • แถบสีขอบหลุม = คาดว่าลง")
                val idle=observer==null
                note(updateStatus)
                note(formulaStatus)
                action("ตรวจสูตรล่าสุดจาก GitHub",!formulaSyncing){syncFormula();redraw()}
                action("คืนค่าที่เครื่องแก้ ตามสูตร GitHub",idle){
                    background({store.clearDeviceFormula();store.model()}){model->observer?.queueFormula(model);formulaStatus="คืนค่าทุกจุดให้ตาม GitHub แล้ว";refresh();redraw()}
                }
                if(!idle)note("หยุดฝึกหรือหยุดสังเกตก่อนอัปเดต")
                availableUpdate?.let{next->action("ดาวน์โหลด WP $next",idle,true){remoteUpdate(true)}}
                action("ตรวจสอบอัปเดต WP",idle){remoteUpdate(false)}
                action("ย้อนกลับรุ่นก่อนหน้า",idle){rollbackModel()}
                note("นำเข้าไฟล์ WP เองได้จากแอปหลัก")
            }
        }
        return body
    }
}

internal fun wpStripStatus(text:String):String {
    val state=text.substringBefore('•').substringBefore('\n').trim()
    return when {
        state.startsWith("ตรวจโต๊ะ ") -> "ตรวจโต๊ะ"
        state.startsWith("เล่นแล้ว ") -> "รอโต๊ะ"
        state.startsWith("ปรับมุมครั้งที่ ") -> "ปรับมุม"
        else -> state
    }
}
