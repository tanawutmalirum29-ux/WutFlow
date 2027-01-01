package com.wutflow.app

import android.annotation.SuppressLint
import com.wutflow.app.pool.PoolPanel
import com.wutflow.app.pool.PoolObserver
import com.wutflow.app.pool.WpOverlayPlacement
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.min

/**
 * User-started native overlay. One movable window for the collapsed button and every menu.
 */
class FloatingOverlayService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val game by lazy { Game.selected(this) }
    private val pool get() = game==Game.POOL
    private val gardens get() = game==Game.GARDENSCAPES
    private val blocks get() = game==Game.BLOCK
    private val farm get() = game==Game.HAYDAY
    private var wg:com.wutflow.app.gardens.WgPanel?=null
    private var wb:com.wutflow.app.block.WbPanel?=null
    private var wbGuide:com.wutflow.app.block.WbGuideOverlay?=null
    private var wbAssistGhost:com.wutflow.app.block.WbAssistGhostOverlay?=null
    private var wbAssistGhostOwner:com.wutflow.app.block.WbRuntime?=null
    private var wp: PoolPanel?=null
    private val preferences by lazy {
        getSharedPreferences(if (pool) "pool-overlay" else if(gardens) "wg-overlay" else if(blocks) "wb-overlay" else "floating_overlay", MODE_PRIVATE)
    }
    private val appPrefs by lazy { getSharedPreferences("MainActivity", MODE_PRIVATE) }
    private val overlayContext: Context by lazy {
        if (Build.VERSION.SDK_INT >= 30) {
            val manager = getSystemService(DISPLAY_SERVICE) as DisplayManager
            val display = manager.getDisplay(Display.DEFAULT_DISPLAY)
            if (display != null) createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null) else this
        } else this
    }
    private val windowManager by lazy { overlayContext.getSystemService(WINDOW_SERVICE) as WindowManager }
    private val power by lazy { getSystemService(POWER_SERVICE) as PowerManager }
    private val keyguard by lazy { getSystemService(KEYGUARD_SERVICE) as KeyguardManager }
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    private var controlWindow: LiveControlWindow? = null
    private val currentView get() = controlWindow?.getChildAt(0)
    private val ui by lazy { OverlayPanelViews(overlayContext) { thai } }
    private val menu by lazy { OverlayMenu(debugMode) }
    private val planting by lazy { PlantingBook(applicationContext) }
    private val plantingUi by lazy {
        PlantingPanel(overlayContext, ui, planting, { thai },
            { harvest?.takeIf { it.mode == HarvestMode.PLANTING } },
            { page ->
                if (page == null) menu.dismissEditor() else menu.edit(page)
                result = null
                showOverlay()
            }, ::plantingPower, ::toggle)
    }
    private var liveButton: TextView? = null
    private var liveDetails: TextView? = null
    private val updatePlanting = object : Runnable {
        override fun run() {
            if (stopping || captureHidden) return
            if (expanded) plantingUi.tick() else refreshLiveButton()
            if (expanded || harvest?.mode == HarvestMode.PLANTING) handler.postDelayed(this, 1000)
        }
    }
    private fun refreshLiveButton() {
        val work = harvest ?: return
        val status = work.wakeAt?.let { work.waitReason ?: plantingTime(it - System.currentTimeMillis()) } ?: work.progress.orEmpty()
        val scan = work.mode == HarvestMode.SCAN
        val audit=work.mode==HarvestMode.LAYOUT_AUDIT
        val first = work.plotNumber?.let { tr("แปลง ", "Plot ") + it } ?: if (scan) tr("สแกน", "Scan") else if(audit)tr("ตรวจผัง","Audit") else "W"
        val second = if (scan) "${work.scanCount} " + tr("รายการ", "items") else if(audit)
            "${work.scanCount}/${VisionBrain.farmTemplate().points.size}" else status.substringBefore("  ·  ")
        val dot = if (work.record) "● " else ""
        val value = dot + first + "\n" + second
        liveButton?.let {
            if (it.text.toString()!=value) it.text=value
            it.contentDescription=tr("สถานะ AI ", "AI status ")+value+tr(" • ลากเพื่อย้าย", " • drag to move")
        }
        liveDetails?.text = dot + (if (scan) tr("กำลังสแกน", "Scanning") else if(audit)status else if(work.mode==HarvestMode.SELLING)tr("ขายของ","Selling")else tr("ข้าวสาลี", "Wheat")) +
            "\n" + second + "  ·  " + work.scanFrames + tr(" เฟรม", " frames")
    }
    private val plantingSelected get()=preferences.getBoolean("game_planting_enabled",false)
    private val shopSelected get()=preferences.getBoolean("roadside_with_planting",false)
    private fun startGameWork(){
        if(harvest!=null)return
        if(!plantingSelected&&!shopSelected){result=tr("เปิดฟังก์ชันอย่างน้อยหนึ่งอย่างก่อน","Enable at least one function");showOverlay();return}
        if(shopSelected&&VisionBrain.farmTemplate().points.none{it.id=="building.shop"}){
            result=tr("อัปเดต AI ที่มีร้านริมทางก่อน","Update AI with shop layout first");showOverlay();return
        }
        if(plantingSelected)plantingPower(true) else startHarvest(HarvestMode.SELLING)
    }
    private fun plantingPower(on: Boolean) {
        if (!on) {
            stopHarvest(tr("หยุดแล้ว • เก็บการตั้งค่าไว้", "Stopped • settings retained"))
            return
        }
        val points = VisionBrain.farmTemplate().points.filter { it.field }
        if (!planting.ready || planting.failed || points.none { planting.plan(it).active }) {
            result = tr("เพิ่มพืชและเปิดแปลงที่ต้องการก่อน", "Add crops and enable at least one plot")
            showOverlay()
            return
        }
        if (VisionBrain.state?.release?.reviewed.isNullOrEmpty()) {
            result = tr("รอ AI พร้อม หรือตรวจชุดอัปเดต AI", "Wait for AI or check for an update")
            showOverlay()
            return
        }
        if(preferences.getBoolean("roadside_with_planting",false)&&VisionBrain.farmTemplate().points.none{it.id=="building.shop"}){
            result=tr("อัปเดต AI ที่มีร้านริมทางก่อน","Update AI with shop layout first");showOverlay();return
        }
        startHarvest(HarvestMode.PLANTING)
    }
    private val panelTitle get() = overlayTitle(preferences.getString("panel_title", null).orEmpty())
    private var titleField: EditText? = null
    // Page-local scroll state belongs to the mounted view, not to the menu
    // (which may already have changed when the redraw is requested).
    private val scrollMemory=mutableMapOf<String,Int>()
    private var panelScroll:android.widget.ScrollView?=null
    private var scrollPage:String?=null
    private fun rememberScroll() {
        val key=scrollPage
        val scroll=panelScroll
        if(key!=null && scroll!=null && scroll.isLaidOut)scrollMemory[key]=scroll.scrollY
        panelScroll=null
        scrollPage=null
    }
    private val videoGate=RecordingOfferGate<HarvestRequest,RecordedClip>()
    private val videoChoice=RecordingChoice<RecordedClip>()
    private val videoOffer get()=videoChoice.clip
    private var videoCancel:java.util.concurrent.atomic.AtomicBoolean?=null
    private var videoProgress:TextView?=null
    private var videoPercent=0
    private var videoError=false
    private var videoQuotaFull=false
    private val videoWorker=java.util.concurrent.Executors.newSingleThreadExecutor()
    // Ephemeral opaque IDs refer only to the current, verified WP offer.
    // Never expose a URI, arbitrary file lookup, media bytes, or signed URL.
    private var remoteWpClip:RecordedClip?=null
    private var remoteWpClipId:String?=null
    private var remoteWpTerminal:org.json.JSONObject?=null
    private var remoteWpStopOwner:PoolObserver?=null
    private fun wpClip(clip:RecordedClip)=runCatching{VideoInbox.screenKey(clip.trace)!=null}.getOrDefault(false)
    private fun wpState(state:String, reason:String?=null)=org.json.JSONObject()
        .put("state",state).apply{if(reason!=null)put("reason",reason)}
    private fun wpOfferState(state:String,clip:RecordedClip,id:String)=wpState(state)
        .put("clipId",id).put("bytes",clip.bytes).put("durationMs",clip.duration).put("progressPct",videoPercent)
    private fun offerVideo(clip:RecordedClip?,expandOffer:Boolean=true) {
        if(clip==null || stopping || debugMode || harvest!=null)return
        videoChoice.offer(clip)
        if(videoChoice.clip!==clip)return
        videoPercent=0;videoError=false;videoQuotaFull=false
        if(pool && wpClip(clip)){
            remoteWpClip=clip;remoteWpClipId=java.util.UUID.randomUUID().toString();remoteWpTerminal=null
        }
        // Explicit web stop offers the same private clip in Lab without
        // taking focus from the table. Opening WP locally still shows it.
        expanded=expandOffer
    }
    private fun wpRecordingStatus():org.json.JSONObject {
        if(stopping||!pool)return wpState("UNAVAILABLE")
        val clip=videoOffer
        val id=remoteWpClipId
        if(clip!=null && clip===remoteWpClip && id!=null) {
            return wpOfferState(when{videoCancel!=null->"UPLOADING";videoError->"FAILED";else->"OFFER_READY"},clip,id)
        }
        val owner=wp?.observer
        val rec=owner?.let(ScreenCaptureService::manualPoolRecordingState)
        if(rec=="STARTING")return wpState("RECORDING").put("pending",true)
        if(rec=="RECORDING"||rec=="FINALIZING")return wpState(rec)
        remoteWpTerminal?.let{return org.json.JSONObject(it.toString())}
        return if(rec==null)wpState("UNAVAILABLE") else wpState("IDLE")
    }
    private fun wpRecordingAction(command:String,clipId:String?):org.json.JSONObject {
        check(Looper.myLooper()==Looper.getMainLooper())
        if(stopping||!pool)return wpState("UNAVAILABLE","WP_NOT_ACTIVE")
        fun denied(reason:String)=wpRecordingStatus().put("reason",reason)
        val owner=wp?.observer
        when(command) {
            "startPracticeRecording" -> {
                // Reuse the existing visible consented WP observer; do not
                // start a new projection or record arbitrary foreground apps.
                if(owner==null||owner.lab!=null||owner.drill!=null||owner.boardSurvey||
                    com.wutflow.app.pool.PoolPowerAccess.researchForeground()!=true)
                    return denied("WP_TABLE_REQUIRED")
                val frame=owner.livePhysicsFrame
                if(frame==null||android.os.SystemClock.elapsedRealtime()-frame.ms !in 0L..1000L)
                    return denied("FRESH_STATIONARY_TABLE_REQUIRED")
                if(videoOffer!=null||videoCancel!=null)return denied("PREVIOUS_CLIP_PENDING")
                if(!ScreenCaptureService.toggleManualPoolRecording(owner,true,false))return denied("RECORDER_BUSY")
                // Web Lab recording is not the optional auto-send GitHub mode.
                remoteWpTerminal=null;remoteWpStopOwner=null
                showOverlay()
            }
            "stopPracticeRecording" -> {
                if(owner==null||owner.lab!=null||owner.drill!=null||owner.autoShotUpload)
                    return denied("MANUAL_RECORDING_REQUIRED")
                if(!ScreenCaptureService.toggleManualPoolRecording(owner,false,false))return denied("RECORDER_BUSY")
                remoteWpStopOwner=owner
                showOverlay()
            }
            "sendPracticeRecording" -> {
                val clip=videoOffer
                if(clip==null||clip!==remoteWpClip||clipId==null||clipId!=remoteWpClipId)
                    return denied("STALE_CLIP")
                if(videoCancel!=null)return denied("UPLOAD_BUSY")
                // The exact same local one-shot consent gate, upload worker,
                // private destination, retry ID and cancellation behavior.
                videoChoice.choose(clip,true,::sendVideo)
            }
            else -> return denied("UNSUPPORTED")
        }
        return wpRecordingStatus()
    }
    private fun sendVideo(clip:RecordedClip) {
        if(videoCancel!=null || clip!==videoOffer)return
        val remoteId=remoteWpClipId?.takeIf{clip===remoteWpClip&&pool}
        val cancel=java.util.concurrent.atomic.AtomicBoolean(false)
        videoCancel=cancel;videoPercent=0;videoError=false;videoQuotaFull=false
        // WP upload is a background transfer: give the table its live view
        // immediately. The user can reopen the existing offer to see progress.
        if(pool)expanded=false
        showOverlay()
        videoWorker.execute {
            val transfer=runCatching{VideoInbox(applicationContext).submit(clip,cancel){percent->
                handler.post{if(videoCancel===cancel){videoPercent=percent;videoProgress?.text=videoStatus()}}
            }}
            handler.post {
                if(stopping||videoCancel!==cancel)return@post
                videoCancel=null
                videoChoice.finished(transfer.isFailure && !cancel.get())
                if(remoteId!=null) {
                    if(transfer.isSuccess)remoteWpTerminal=wpOfferState("SENT",clip,remoteId).put("progressPct",100)
                    else if(cancel.get())remoteWpTerminal=wpState("FAILED","UPLOAD_CANCELLED")
                }
                if(transfer.isSuccess){
                    if(blocks)com.wutflow.app.block.WbClipStore.markSubmitted(applicationContext,clip)
                    result=tr("ส่งคลิปและรายงานเข้าคิวคลังส่วนตัวแล้ว","Video and report queued for private review")
                }
                else if(cancel.get()){result=tr("หยุดส่ง • คลิปยังอยู่ใน WutFlow","Upload stopped • clip retained")}
                else {videoError=true;videoQuotaFull=(transfer.exceptionOrNull() as? VideoInbox.Rejected)?.code==429}
                if(videoOffer==null) result?.let { if(pool)wp?.uploadStatus(it) else if(gardens)wg?.uploadStatus(it) else if(blocks)wb?.uploadStatus(it) }
                if(pool && videoOffer==null)expanded=false
                showOverlay()
            }
        }
    }
    private fun videoStatus()=when {
        videoCancel!=null -> tr("กำลังส่ง $videoPercent%","Uploading $videoPercent%")
        videoQuotaFull -> tr("คลังพักหรือโควตาเต็ม • คลิปยังอยู่ในเครื่อง","Staging capacity or quota full • clip retained")
        videoError -> tr("ส่งไม่สำเร็จ • คลิปยังอยู่ในเครื่อง","Upload failed • clip retained")
        else -> tr("เลือกส่งเฉพาะคลิปที่เพิ่งบันทึก","Send only this finished clip")
    }
    private fun videoPanel(content:LinearLayout,clip:RecordedClip) {
        content.note(tr("บันทึกวิดีโอสำเร็จแล้ว","Video saved"),true)
        content.note(tr("ระยะเวลา ","Duration ")+plantingTime(clip.duration)+" • "+"%.1f".format(clip.bytes/1048576.0)+" MB")
        if(blocks) content.note("WB • ส่งคลิปจริงและรายงาน JSON รอบเดียวกันเพื่อวิเคราะห์ข้อผิดพลาด • ไม่ใช้เป็นข้อมูลรูปร่างที่ยืนยันแล้ว")
        content.note(tr("ส่งคลิปนี้พร้อมการตั้งค่าและบันทึกการตรวจ/คำสั่ง AI ไปคลัง Cloudflare R2 ส่วนตัวหรือไม่? ไม่มีการส่งเอง","Send this clip, settings and AI decision log to the private Cloudflare R2 library? Nothing is sent automatically."))
        if (clip.aimDrill) content.note(tr("รวมเป้าฝึก แนวลาก เวลาและผลการหันคิว • ไม่ส่งก็ฝึกต่อในเครื่องได้",
            "Includes targets, swipe paths, timing and aim results. Practice can continue locally."))
        if (clip.training) content.note(tr("รวมผลฝึก WP น้ำหนักรุ่น และจุดฝึกต่อของรอบนี้ • ไม่ส่งก็ฝึกต่อในเครื่องได้",
            "Includes WP results, weights and a training checkpoint. Local practice continues if you decline."))
        content.line(ui.note(videoStatus()).also{videoProgress=it})
        if(videoCancel!=null) {
            content.line(button(tr("หยุดส่ง","Cancel upload"),muted){videoCancel?.set(true)})
        }else{
            content.line(button(tr("ส่งคลิปนี้","Send this clip"),OverlayPanelViews.ACCENT){videoChoice.choose(clip,true,::sendVideo)})
            content.line(button(tr("ไม่ส่ง","Don't send"),muted){
                videoChoice.choose(clip,false,::sendVideo)
                if(clip===remoteWpClip){remoteWpClip=null;remoteWpClipId=null;remoteWpTerminal=null}
                if(pool)expanded=false
                showOverlay()
            })
        }
    }
    private var params: WindowManager.LayoutParams? = null
    private var geometry: OverlayBounds? = null
    private val displays by lazy { getSystemService(DISPLAY_SERVICE) as DisplayManager }
    // WindowContext can still report the old dimensions in the rotation callback.
    // Reproject once the display has settled, without rebuilding on refresh-rate changes.
    private val refreshBounds = Runnable {
        val previous = geometry ?: return@Runnable
        if (stopping || captureHidden || teacher != null || controlWindow == null) return@Runnable
        val (w,h) = safeScreen()
        if (w != previous.screenWidth || h != previous.screenHeight) showOverlay()
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                handler.removeCallbacks(refreshBounds)
                handler.postDelayed(refreshBounds, 180L)
            }
        }
    }
    private val performanceHud by lazy {
        PerformanceHud(overlayContext,windowManager,preferences,handler,{thai}){
            disablePerformanceHud()
        }
    }
    private var scanOverlay: ScreenScanOverlay? = null
    private val blue = OverlayPanelViews.PRIMARY
    private val muted = OverlayPanelViews.SURFACE
    private var expanded = false
    private var captureHidden = false
    // Only the explicit debug capture owner can show read-only surfaces under a held lease.
    private var debugCaptureVisible = false
    private var foreground = false
    @Volatile private var stopping = false
    private var registered = false
    private var pendingLaunchToken = 0L
    private val ink = OverlayPanelViews.INK
    private val primary = OverlayPanelViews.PRIMARY
    private val cream = Color.WHITE
    private val light = OverlayPanelViews.SECONDARY
    private val red = Color.rgb(173, 43, 76)

    private var debugMode = false
    private var harvest: HarvestRequest? = null
    private var teacher: LiveTeacher? = null
    private var result: String? = null
    private var aiBusy=false
    private var aiAvailable:String?=null
    private var aiStatus:String?=null
    private val thai get() = appPrefs.getBoolean("thai", true)

    private val lockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) emergencyStop()
        }
    }

    private val recoverPendingLaunch = Runnable {
        val token = pendingLaunchToken
        pendingLaunchToken = 0L
        if (!stopping && !ScreenCaptureService.captureInProgress && captureGate.abandonConsent(token)) {
            // Android background Activity starts can be silently denied.
            restoreCapture()
            Toast.makeText(this, tr("เปิดหน้าขอสิทธิ์ไม่สำเร็จ กรุณาลองจากแอปหลัก", "Consent screen did not open. Try from WutFlow."), Toast.LENGTH_SHORT).show()
        }
    }

    private val guard = object : Runnable {
        override fun run() {
            if (stopping) return
            if (!hasPermission(this@FloatingOverlayService) || !power.isInteractive ||
                keyguard.isKeyguardLocked || tooHot()) {
                emergencyStop()
                return
            }
            if (!captureHidden) {
                if(wbGuide!=null && wb?.runtime?.target()==null)hideWbGuide()
                if(blocks && wb?.isReviewing==true && wb?.runtime?.target()==null){
                    wb?.dismissReview();expanded=false;showOverlay()
                }
                performanceHud.refresh(harvest)
                if(pool && !expanded && !captureGate.isSuspended())wp?.ensurePassive()
            }
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        captureHidden = captureGate.isSuspended()
        active = this
        if (farm && VisionBrain.state == null) VisionBrain.refresh(applicationContext)
    }

    private fun registerGuards() {
        if (registered) return
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(lockReceiver, filter, RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(lockReceiver, filter)
        }
        registered = true
        displays.registerDisplayListener(displayListener, handler)
        if (Build.VERSION.SDK_INT >= 29) {
            val listener = PowerManager.OnThermalStatusChangedListener { value ->
                if (value >= PowerManager.THERMAL_STATUS_SEVERE) emergencyStop()
            }
            power.addThermalStatusListener(mainExecutor, listener)
            thermalListener = listener
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EMERGENCY) {
            emergencyStop()
            return START_NOT_STICKY
        }
        if (stopping) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!foreground) {
            // Even a stale start must satisfy Android's foreground contract before stopping.
            try {
                val notification = createNotification()
                if (Build.VERSION.SDK_INT >= 34)
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                else startForeground(NOTIFICATION_ID, notification)
                foreground = true
            } catch (_: RuntimeException) {
                emergencyStop()
                return START_NOT_STICKY
            }
            debugMode = intent?.getBooleanExtra(DEBUG_MODE, false) == true
            if (intent==null || GameSession.switching || intent.getStringExtra("game_id")!=game.id ||
                game!=Game.selected(this) || if (!farm) debugMode else debugMode!=appPrefs.getBoolean(DEBUG_MODE,false)) {
                emergencyStop()
                return START_NOT_STICKY
            }
            if (pool) {
                wp=PoolPanel(overlayContext,ui,::showOverlay,
                    { expanded=true; showOverlay() },{ expanded=false; showOverlay() },
                    { controlWindow?.resumeAfterTap() }) {
                    monitorPosition=null
                    wp?.resetShotPositions()
                    expanded=false
                    openOwn(CaptureConsentActivity::class.java,observePool=true)
                    if (!captureHidden) {
                        expanded=true
                        wp?.endObservation("เปิดหน้าขอสิทธิ์ไม่ได้")
                    }
                }
            } else if(gardens) {
                wg=com.wutflow.app.gardens.WgPanel(overlayContext,ui,::showOverlay,
                    { expanded=false;showOverlay() },
                    {
                        expanded=false
                        openOwn(CaptureConsentActivity::class.java,observeGardens=true)
                        if(!captureHidden){expanded=true;wg?.end("เปิดหน้าขอสิทธิ์ไม่ได้")}
                    })
            } else if(blocks) {
                wb=com.wutflow.app.block.WbPanel(overlayContext,ui,::showOverlay,
                    { expanded=false;showOverlay() },
                    {
                        expanded=false
                        openOwn(CaptureConsentActivity::class.java,observeBlocks=true)
                        if(!captureHidden){expanded=true;wb?.end("เปิดหน้าขอสิทธิ์ไม่ได้")}
                    },::showWbGuide,::requestWbShapeReview,{ clip -> offerVideo(clip);showOverlay() })
            } else if (!debugMode) {
                menu.select(OverlayTopic.GAME_FEATURES)
                planting.load {
                    if (!stopping && expanded && menu.topic == OverlayTopic.GAME_FEATURES) {
                        // The async database startup must not replace a user's live
                        // tab strip while they are navigating. Home's status and AI
                        // toggle can be updated in place; only pages whose rows
                        // depend on the loaded plans need to be rebuilt.
                        when (menu.editor) {
                            null -> plantingUi.tick()
                            OverlayEditor.PLANS, OverlayEditor.LIVE -> showOverlay()
                            else -> Unit
                        }
                    }
                }
            }

        }
        if (!hasPermission(this) || !power.isInteractive || keyguard.isKeyguardLocked || tooHot()) {
            emergencyStop()
            return START_NOT_STICKY
        }
        try {
            registerGuards()
        } catch (_: RuntimeException) {
            emergencyStop()
            return START_NOT_STICKY
        }
        // The app shortcut opens this same panel over the game. Start projection only
        // after the player confirms that the intended screen is in front of W.
        if (farm && intent?.action == ACTION_LIVE_MENU && teacher == null && harvest == null &&
            !captureHidden && !captureGate.isSuspended()) {
            menu.select(if (debugMode) OverlayTopic.AI else OverlayTopic.SCAN)
            expanded = true
            result = null
            showOverlay()
        } else if (captureGate.isSuspended()) suspendCapture()
        else if (captureHidden && pendingLaunchToken == 0L) restoreCapture()
        else if (currentView == null && !captureHidden) showOverlay()
        handler.removeCallbacks(guard)
        if (!stopping) {
            handler.post(guard)
            notifyState()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hideWbGuide()
        if(wg?.runtime!=null){wg?.end("ขนาดจอเปลี่ยน • หยุด WG");ScreenCaptureService.stopSession(this)}
        if(wb?.runtime!=null){wb?.end("ขนาดหรือทิศหน้าจอเปลี่ยน • หยุด WB และอนุญาตใหม่");ScreenCaptureService.stopSession(this)}
        if (wp?.observer!=null) {
            wp?.endObservation("ขนาดจอเปลี่ยน • หยุดสังเกต")
            ScreenCaptureService.stopSession(this)
        }
        if (teacher?.ready == true) {
            endTeaching()
            return
        }
        if (harvest != null) stopHarvest(tr("หน้าจอเปลี่ยน • หยุดแล้ว", "Screen changed. Stopped."))
        if (!stopping && !captureHidden) showOverlay()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the main task may leave a foreground service alive. Never
        // confuse this with our isolated, self-closing screen consent task.
        if (!debugMode && rootIntent?.component?.className != CaptureConsentActivity::class.java.name)
            emergencyStop()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopping = true
        if (active === this) {
            ScanLayoutJournal.clear()
            active = null
            notifyState()
        }
        videoCancel?.set(true)
        videoWorker.shutdown()
        videoGate.start(null,false)
        handler.removeCallbacksAndMessages(null)
        detachWindow()
        performanceHud.close()
        if (!debugMode && farm) planting.close()
        stopCapture()
        if (registered) {
            displays.unregisterDisplayListener(displayListener)
            runCatching { unregisterReceiver(lockReceiver) }
        }
        if (Build.VERSION.SDK_INT >= 29) thermalListener?.let { listener ->
            runCatching { power.removeThermalStatusListener(listener) }
        }
        thermalListener = null
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        super.onDestroy()
    }

    private fun tooHot() = Build.VERSION.SDK_INT >= 29 &&
        power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

    private fun emergencyStop() {
        if (stopping) return
        stopping = true
        videoCancel?.set(true)
        videoGate.start(null,false)
        ScanLayoutJournal.clear()
        handler.removeCallbacksAndMessages(null)
        detachWindow()
        stopCapture()
        stopSelf()
    }

    // Explicit component in this app. Capture service releases its MediaProjection on destruction.
    private fun stopCapture() {
        if (stopping) {
            wp?.close()
            wp=null
            wg?.close()
            wg=null
            wb?.close()
            wb=null
        }
        controlWindow?.restore()
        teacher?.release()
        teacher = null
        harvest?.takeIf{it.mode==HarvestMode.SCAN}?.let{ScanLayoutJournal.seal(it.scanJournalToken)}
        clearAnnotations()
        val ended=harvest
        harvest = null
        if(!stopping && ended!=null)offerVideo(videoGate.stopped(ended))
        captureGate.invalidateConsent()
        runCatching { ScreenCaptureService.cancelPendingConsent(this) }
        try {
            stopService(Intent(this, ScreenCaptureService::class.java))
        } catch (_: RuntimeException) { /* already stopped or unavailable */ }
    }

    private fun suspendCapture() {
        hideWbGuide()
        handler.removeCallbacks(recoverPendingLaunch)
        pendingLaunchToken = 0L
        if (stopping || (captureHidden && !debugCaptureVisible)) return
        captureHidden = true
        debugCaptureVisible = false
        scanOverlay?.hide()
        detachWindow()
    }

    private fun restoreCapture() {
        if (stopping || !captureHidden || captureGate.isSuspended()) return
        handler.removeCallbacks(recoverPendingLaunch)
        pendingLaunchToken = 0L
        captureHidden = false
        debugCaptureVisible = false
        if(wg?.runtime!=null && !ScreenCaptureService.active){expanded=true;wg?.end("ยังไม่ได้อนุญาตอ่านหน้าจอ")}
        if(wb?.runtime!=null && !ScreenCaptureService.active){expanded=true;wb?.end("ยังไม่ได้อนุญาตอ่านหน้าจอ")}
        if (wp?.observer!=null && !ScreenCaptureService.active) {
            expanded=true
            wp?.endObservation("ยังไม่ได้อนุญาตอ่านหน้าจอ")
        }
        if (teacher?.ready == false) {
            teacher?.release()
            teacher = null
            expanded = true
            result = tr("ยังไม่ได้อนุญาตให้อ่านหน้าจอ", "Screen sharing was not granted.")
        }
        if (harvest != null && !ScreenCaptureService.active) {
            clearAnnotations()
            harvest = null
            expanded = true
            result = tr("ยังไม่ได้อนุญาตจับภาพ", "Screen capture was not granted.")
        }
        if (!foreground) return
        if (!hasPermission(this) || !power.isInteractive || keyguard.isKeyguardLocked || tooHot()) emergencyStop()
        else showOverlay()
    }

    /** Show real compositor windows for a deliberate debug capture only.
     * Capture lease remains held and all workflow/overlay controls stay paused. */
    private fun revealDebugCapture(): Boolean {
        if (stopping || !foreground || !captureHidden || !captureGate.isSuspended() ||
            !hasPermission(this) || !power.isInteractive || keyguard.isKeyguardLocked || tooHot()) return false
        debugCaptureVisible = true
        showOverlay()
        return !stopping && debugCaptureVisible && currentView != null
    }

    private fun createNotification(): Notification {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "WutFlow floating controls", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1,
            Intent(this, FloatingOverlayService::class.java).setAction(ACTION_EMERGENCY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val app = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_wutflow)
            .setContentTitle("WutFlow • " + tr("หน้าต่างลอย", "Floating controls"))
            .setContentText(tr("แตะเพื่อเปิดแอป หรือหยุดฉุกเฉิน", "Open app or stop immediately"))
            .setContentIntent(app)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_wutflow),
                tr("หยุดฉุกเฉิน", "Emergency stop"), stop).build())
            .build()
    }

    private fun tr(th: String, en: String) = if (appPrefs.getBoolean("thai", true)) th else en
    private fun dp(n: Int) = (overlayContext.resources.displayMetrics.density * n + .5f).toInt().coerceAtLeast(1)
    private var monitorPosition:OverlayPosition?=null
    private fun position(key: String): OverlayPosition {
        val other = if (key == "portrait") "landscape" else "portrait"
        return OverlayPosition(
            preferences.getFloat(key + "_x", preferences.getFloat(other + "_x", if (pool) 1f else .92f)),
            preferences.getFloat(key + "_y", preferences.getFloat(other + "_y", if (pool) 0f else .42f))).safe()
    }
    private fun savePosition(key: String, p: OverlayPosition) {
        preferences.edit().putFloat(key + "_x", p.x).putFloat(key + "_y", p.y).apply()
    }

    /** Drag coordinates are in display pixels. A service's current window can
     * be portrait-sized even while a full-screen game is already landscape. */
    @Suppress("DEPRECATION")
    private fun safeScreen(): Pair<Int, Int> {
        val display = displays.getDisplay(Display.DEFAULT_DISPLAY) ?: windowManager.defaultDisplay
        val real = DisplayMetrics()
        display.getRealMetrics(real)
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windowManager.maximumWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return (real.widthPixels - bars.left - bars.right).coerceAtLeast(1) to
                (real.heightPixels - bars.top - bars.bottom).coerceAtLeast(1)
        }
        val usable = DisplayMetrics()
        display.getMetrics(usable)
        if ((usable.widthPixels > usable.heightPixels) != (real.widthPixels > real.heightPixels))
            return real.widthPixels to real.heightPixels
        return usable.widthPixels.coerceAtLeast(1) to usable.heightPixels.coerceAtLeast(1)
    }

    private fun detachWindow() {
        hideWbGuide()
        controlWindow?.let { view ->
            try { windowManager.removeViewImmediate(view) } catch (_: RuntimeException) { /* already removed */ }
        }
        controlWindow = null
        params = null
        geometry = null
        performanceHud.detach()
        resetBindings()
    }

    private fun resetBindings() {
        rememberScroll()
        titleField = null
        liveButton = null
        liveDetails = null
        videoProgress=null
        handler.removeCallbacks(updatePlanting)
        wp?.detach()
        wg?.detach()
        wb?.detach()
        if (!debugMode && farm) plantingUi.detach()
    }

    private fun hideWbAssistGhost():Boolean {
        val current=wbAssistGhost?:return true
        if(!current.hide())return false
        wbAssistGhost=null;wbAssistGhostOwner=null;return true
    }
    private fun hideWbGuide(){
        hideWbAssistGhost()
        wbGuide?.hide();wbGuide=null
    }

    private fun requestWbShapeReview(){
        // Existing bounded WB overlay only, never a separate system-wide modal.
        if(!blocks || stopping || expanded || captureHidden || wbGuide!=null ||
            videoOffer!=null || captureGate.isSuspended() || controlWindow?.busy!=false)return
        if(wb?.beginReview()!=true)return
        expanded=true;showOverlay()
    }
    private fun showWbGuide(preview:com.wutflow.app.block.WbPreview):Boolean {
        val owner=wb?.runtime?:return false
        val target=owner.target()?:return false
        val geometry=preview.capture.geometry
        if(!blocks || stopping || !owner.isPaused || owner.record || owner.preview!==preview ||
            target.geometry.packageId!=geometry.packageId || target.geometry.screenWidth!=geometry.screenWidth ||
            target.geometry.screenHeight!=geometry.screenHeight || target.geometry.rotation!=geometry.rotation ||
            !target.geometry.viewport.contains(geometry.viewport) || preview.regions.isEmpty())return false
        hideWbGuide()
        expanded=false;showOverlay()
        val guide=com.wutflow.app.block.WbGuideOverlay(overlayContext,windowManager,geometry,preview.regions)
        if(!guide.show()){expanded=true;showOverlay();return false}
        wbGuide=guide
        return true
    }

    private fun clearAnnotations() {
        hideWbGuide()
        scanOverlay?.hide()
        scanOverlay = null
    }

    private fun text(value: String, size: Float = 13f, color: Int = cream) = TextView(overlayContext).apply {
        text = value
        textSize = size
        setTextColor(color)
        includeFontPadding = true
    }

    private fun button(value: String, color: Int = primary, action: () -> Unit) = ui.button(value, color, action)

    private fun LinearLayout.note(message: String, emphasized: Boolean = false) {
        addView(ui.note(message, emphasized), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    private fun column() = LinearLayout(overlayContext).apply { orientation = LinearLayout.VERTICAL }
    private fun LinearLayout.line(vararg views: View) {
        val row = LinearLayout(overlayContext).apply { orientation = LinearLayout.HORIZONTAL }
        for ((index, v) in views.withIndex())
            row.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) marginStart = dp(6)
            })
        addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
    }

    private fun showOverlay() {
        if (!foreground || stopping || (!debugCaptureVisible && (captureHidden || captureGate.isSuspended()))) return
        try {
            renderWindow()
            syncPerformanceHud()
        } catch (_: RuntimeException) {
            emergencyStop()
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun renderWindow() {
        // A running task owns a movable circle; taps cannot reopen a panel
        // and accidentally obstruct the screen while a gesture is planned.
        if (harvest != null) expanded = false
        val typing = expanded && ((farm && menu.editor == OverlayEditor.TITLE) || (pool && wp?.livePhysicsTyping==true && videoOffer==null))
        val pendingTitle = if (farm && typing) titleField?.text?.toString() else null
        resetBindings()
        val (screenWidth, screenHeight) = safeScreen()
        teacher?.takeIf { it.ready }?.let { live ->
            live.layout(screenWidth,screenHeight)
            // Only PAN leaves the game touchable. Drawing never forwards or simulates input.
            val height = if (live.panning) min(screenHeight,live.barHeight) else screenHeight
            val width = if (live.panning) live.barWidth(screenWidth) else screenWidth
            val layout = WindowManager.LayoutParams(width,height,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                (if (live.typing) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT).apply {
                title = "WutFlow Floating"
                gravity = Gravity.TOP or Gravity.LEFT
                x = (screenWidth-width)/2
                y = if (live.atTop) 0 else screenHeight-height
            }
            mountWindow(live.root,layout,null)
            return
        }
        if (pool && expanded) {
            val review=wp?.reviewWindow { expanded=false; showOverlay() }
            if (review!=null) {
                val layout=WindowManager.LayoutParams(screenWidth,screenHeight,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT).apply {
                    gravity=Gravity.CENTER
                    title="WutFlow WP review"
                }
                mountWindow(review,layout,null)
                return
            }
        }
        val scale = preferences.getInt("size", 1).coerceIn(0, 2)
        val bubble = if (!farm) 48 else if (harvest != null) listOf(72, 80, 88)[scale] else listOf(48, 56, 64)[scale]
        val watching=pool && wp?.observer!=null
        val strip=watching && !expanded
        // Leave the spin marker, rack button and editor's left palette clear.
        val autoStrip=strip && wp?.observer?.lab!=null
        val recordOnWp=pool && !expanded && wp?.recordButtonVisible==true
        val baseWidth = if (autoStrip) min(dp(148),screenWidth/5)
            else if (strip) min(dp(186),screenWidth*27/100) else
            min(screenWidth, dp(if (expanded) listOf(280, 316, 356)[scale] else bubble))
        val width=if(recordOnWp) min(screenWidth,baseWidth+dp(45)) else baseWidth
        val homeHeight=if(videoOffer==null)wp?.homeHeightDp else null
        val height = min(screenHeight,dp(when {
            expanded && blocks && videoOffer==null && wb?.compact==true -> 280
            expanded -> homeHeight ?: listOf(382,416,456)[scale]
            strip -> if (autoStrip) 24 else if (recordOnWp) 42 else 28
            else -> bubble
        }))
        val bounds = OverlayBounds(screenWidth, screenHeight, width, height)
        var p = position(bounds.orientationKey)
        if (!expanded && preferences.getBoolean("dock", false)) p = bounds.dock(p)
        // WP begins in the top-right; the separate W/force window begins
        // in the top-left. Preserve manual drags only within this session.
        val point = if (pool && !expanded) bounds.project(monitorPosition ?: WpOverlayPlacement.monitorStart)
            else bounds.project(p)
        val layout = WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            (if (typing) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                (if (debugCaptureVisible) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
            PixelFormat.TRANSLUCENT).apply {
            // Drag coordinates are physical screen x/y, even on RTL devices.
            gravity = Gravity.TOP or Gravity.LEFT
            title = "WutFlow Floating"
            x = point.x
            y = point.y
            alpha = listOf(.65f, .8f, 1f)[preferences.getInt("alpha", 2).coerceIn(0, 2)]
        }
        // W is one tightly bounded window. Switching topics replaces its child in place.
        // Only capture and teardown remove the window.
        val panel=wp
        val view = when {
            !expanded -> buildBubble().let { if(recordOnWp)panel?.bindRecorder(it) ?: it else it }
            gardens -> ui.panel("WG • Gardenscapes",emptyList(),OverlayTopic.AI,
                { expanded=false; showOverlay() },::emergencyStop,::dragHandle,{},videoOffer?.let { clip -> column().also { videoPanel(it,clip) } } ?: requireNotNull(wg).body(),0,
                closeText="ปิด WG") { }
            blocks -> ui.panel("WB • Block Intelligence",emptyList(),OverlayTopic.AI,
                { wb?.dismissReview();if(wb?.runtime?.isPaused==true)wb?.runtime?.resume();expanded=false;showOverlay() },::emergencyStop,::dragHandle,{},
                videoOffer?.let{clip->column().also{videoPanel(it,clip)}}?:requireNotNull(wb).body(),0,
                closeText="ปิด WB"){ }
            panel==null -> buildPanel(pendingTitle)
            else -> ui.panel("WP • 8 Ball Pool",emptyList(),OverlayTopic.AI,
                { expanded=false; showOverlay() },::emergencyStop,::dragHandle,{},
                videoOffer?.let { clip -> column().also { videoPanel(it,clip) } } ?: panel.body(),
                if (videoOffer!=null || panel.resetScroll) 0 else scrollMemory[panel.pageId] ?: 0,closeText="ปิด WP") { scroll ->
                    panelScroll=scroll
                    scrollPage=if(videoOffer!=null)"pool-video-offer" else panel.pageId
                }
        }
        mountWindow(view, layout, bounds)
        if (pool && !expanded) panel?.mountShot(screenWidth,screenHeight,view)
        if (harvest != null) refreshLiveButton()
        if (farm && !debugMode && (harvest?.mode == HarvestMode.PLANTING ||
                expanded && menu.topic == OverlayTopic.GAME_FEATURES)) handler.post(updatePlanting)
    }

    private fun mountWindow(view: View, layout: WindowManager.LayoutParams, bounds: OverlayBounds?) {
        val window = controlWindow ?: LiveControlWindow(overlayContext)
        if (window.getChildAt(0) !== view) {
            window.removeAllViews()
            window.addView(view, FrameLayout.LayoutParams(-1, -1))
        }
        params = layout
        geometry = bounds
        if (controlWindow == null) {
            windowManager.addView(window, layout)
            controlWindow = window
        } else {
            windowManager.updateViewLayout(window, layout)
        }
    }

    private fun buildBubble(): View {
        val work = harvest
        if (work != null) return FrameLayout(overlayContext).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(ink)
                setStroke(dp(2), OverlayPanelViews.ACCENT)
            }
            clipToOutline = true
            val monitor = text("W", 11f, cream).apply {
                gravity = Gravity.CENTER
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(8), dp(2), dp(8), 0)
                setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setOnClickListener { /* Status only. The menu opens after stop. */ }
                dragHandle(this)
            }
            liveButton = monitor
            addView(monitor, FrameLayout.LayoutParams(-1, -1).apply { topMargin=dp(6);bottomMargin=dp(26) })
            val stop = text("■", 16f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                background = ui.shape(red, 20)
                contentDescription = tr("หยุดการทำงาน", "Stop task")
                setOnClickListener { stopHarvest(tr("หยุดแล้ว", "Stopped")) }
            }
            addView(stop, FrameLayout.LayoutParams(dp(34), dp(23), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin=dp(4) })
        }
        val bubble=button(if (pool) "WP" else if(gardens) "WG" else if(blocks) "WB" else "W", ink) {
            if(blocks && wbGuide!=null){
                hideWbGuide();val resumed=wb?.runtime?.resume()==true
                expanded=!resumed;showOverlay();return@button
            }
            expanded = true
            if (wp?.observer?.lab!=null) {
                wp?.endObservation(if (wp?.observer?.lab?.learning!=null) "พักห้องฝึก • ยืนยันใหม่เพื่อฝึกต่อ"
                    else "หยุด • เปิดเมนู WP")
                ScreenCaptureService.stopSession(this)
                return@button
            }
            if(gardens)wg?.runtime?.pause("เปิดแผง WG • พักการทำงาน")
            if(blocks){
                if(wb?.runtime?.record==true){ScreenCaptureService.stopSession(this);return@button}
                else wb?.pause()
            }
            menu.dismissEditor()
            showOverlay()
        }.apply {
            textSize = if (!farm) 15f else 23f
            background = ui.shape(ink, 40, OverlayPanelViews.ACCENT)
            setTextColor(OverlayPanelViews.ACCENT)
            contentDescription = if (pool) "WP เปิดแผงควบคุม ลากเพื่อย้าย" else tr("WutFlow เปิดแผงควบคุม ลากเพื่อย้าย", "WutFlow open controls, drag to move")
            if (pool && wp?.observer!=null) {
                if (wp?.observer?.lab!=null) contentDescription=if (wp?.observer?.lab?.learning!=null)
                    "WP แตะเพื่อพัก ลากเพื่อย้ายแถบสถานะ" else "WP แตะเพื่อหยุด ลากเพื่อย้ายแถบสถานะ"
                setPadding(dp(4),0,dp(4),0)
                isSingleLine=true
                maxLines=1
                ellipsize=android.text.TextUtils.TruncateAt.END
                includeFontPadding=false
                textSize=11f
                setAutoSizeTextTypeUniformWithConfiguration(8,12,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                background=ui.shape(ink,12,OverlayPanelViews.ACCENT)
            }
            dragHandle(this)
        }
        if(blocks)wb?.bindBubble(bubble)
        return if (pool && wp?.observer!=null) wp?.bindMonitor(bubble) ?: bubble else bubble
    }

    private fun stopHarvest(reason: String) {
        val plantingActive = harvest?.mode == HarvestMode.PLANTING
        val isWheat=harvest?.mode==HarvestMode.WHEAT_LOOP
        val scan=harvest?.takeIf { it.mode==HarvestMode.SCAN }
        val audit=harvest?.mode==HarvestMode.LAYOUT_AUDIT
        result = if(audit)reason+"\n"+tr("ดูรายงานหลังหยุดในผังมาตรฐาน","See report in standard layout after stopping") else if(scan==null) reason else reason+"\n"+
            tr("อ่าน ${scan.scanFrames} เฟรม • ตรวจ ${scan.scanChecks} พื้นที่",
                "${scan.scanFrames} frames • ${scan.scanChecks} regions checked")
        harvest?.let { it.trace.event("stop",it.plotNumber,org.json.JSONObject().put("reason",reason)) }
        expanded = true
        stopCapture()
        if (plantingActive) menu.select(OverlayTopic.GAME_FEATURES)
        if(isWheat){menu.select(OverlayTopic.GAME_FEATURES);menu.edit(OverlayEditor.WHEAT)}
        showOverlay()
    }

    private fun startHarvest(mode: HarvestMode) {
        if(aiBusy){result=tr("รอ AI อัปเดตเสร็จก่อน","Wait for the AI update");showOverlay();return}
        if (harvest != null || teacher != null || (debugMode && mode != HarvestMode.SCAN)) return
        result = when {
            !HarvestAccess.connected -> tr("เปิดการช่วยเหลือพิเศษให้ WutFlow ก่อน", "Enable WutFlow in Accessibility settings first.")
            !HarvestAccess.foreground() -> tr("เปิด Hay Day ก่อน • ทำงานในเกมเท่านั้น", "Open Hay Day first. Only available in-game.")
            resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE ->
                tr("หมุนเกมเป็นแนวนอน", "Switch to landscape.")
            ScreenCaptureService.active || ScreenCaptureService.captureInProgress ->
                tr("รอให้การจับภาพเดิมหยุดก่อน", "Wait for the previous capture to stop.")
            else -> null
        }
        if (result != null) { showOverlay(); return }
        if(mode==HarvestMode.LAYOUT_AUDIT && VisionBrain.activeVersion()==null){
            result=tr("รอ AI พร้อมก่อนตรวจผัง","Wait for AI before auditing");showOverlay();return
        }
        harvest = HarvestRequest(HarvestArea.screen, thai, mode,
            mode!=HarvestMode.LAYOUT_AUDIT && preferences.getBoolean("wheat_harvest",true),
            mode!=HarvestMode.LAYOUT_AUDIT && preferences.getBoolean("wheat_plant",true),
            preferences.getString("wheat_plot",null).takeUnless{mode==HarvestMode.LAYOUT_AUDIT},
            if (mode == HarvestMode.PLANTING) planting else null,
            record = !debugMode && preferences.getBoolean("record_game",false),
            autoSell=mode==HarvestMode.SELLING || mode==HarvestMode.PLANTING && preferences.getBoolean("roadside_with_planting",false)).apply {
            if(mode==HarvestMode.SCAN)scanJournalToken=ScanLayoutJournal.begin() else progress=if(mode==HarvestMode.SELLING)tr("หาร้านริมทาง","Find shop")else if(mode==HarvestMode.LAYOUT_AUDIT)tr("เตรียมสำรวจผัง","Preparing audit")else tr("หาแปลง","Find bed")
        }
        videoChoice.offer(null)
        videoGate.start(harvest,harvest?.record==true)
        expanded = false
        openOwn(CaptureConsentActivity::class.java, live = true)
        if (!captureHidden) {
            harvest?.takeIf{it.mode==HarvestMode.SCAN}?.let{ScanLayoutJournal.seal(it.scanJournalToken)}
            clearAnnotations()
            harvest = null
            expanded = true
            result = tr("เปิดหน้าขอสิทธิ์ไม่ได้", "Could not open screen consent.")
            showOverlay()
        }
    }

    private fun toggle(title: String, checked: Boolean, change: (Boolean) -> Unit) =
        android.widget.Switch(overlayContext).apply {
            minHeight = dp(48)
            minimumHeight = dp(48)
            text = title
            setTextColor(cream)
            textSize = 14f
            setPadding(dp(7),0,dp(7),0)
            background = ui.shape(OverlayPanelViews.SURFACE)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = android.content.res.ColorStateList(states, intArrayOf(OverlayPanelViews.ACCENT, light))
            trackTintList = android.content.res.ColorStateList(states, intArrayOf(primary, OverlayPanelViews.LINE))
            isChecked = checked
            setOnCheckedChangeListener { _, value -> change(value) }
        }

    private fun startTeaching() {
        if (stopping || teacher != null || aiBusy) return
        if (harvest != null || ScreenCaptureService.captureInProgress) {
            Toast.makeText(this,tr("หยุดงานปัจจุบันก่อนสอนสด","Stop the current session before teaching"),Toast.LENGTH_SHORT).show()
            return
        }
        result = null
        teacher = LiveTeacher(overlayContext,thai,::showOverlay) { endTeaching() }
        openOwn(CaptureConsentActivity::class.java,teach = true)
        if (!captureHidden && teacher?.ready == false) endTeaching(stop = false)
    }

    private fun endTeaching(stop: Boolean = true) {
        val live = teacher ?: return
        teacher = null
        live.release()
        if (stop) ScreenCaptureService.stopSession(this)
        expanded = true
        menu.dismissEditor()
        showOverlay()
    }

    private fun teachAction(content: LinearLayout) {
        content.line(button(tr("สอน AI สด","Teach live"),primary,::startTeaching)
            .withIcon(R.drawable.ic_ai).apply { isEnabled = !aiBusy })
    }

    private fun recordingControls(content: LinearLayout) {
        if (debugMode || harvest != null) return
        content.line(ui.recordingCheckbox(preferences,::showOverlay))
        if(preferences.getBoolean("record_game",false))content.note(tr("ทั้งจอพร้อมกรอบสแกน • ไม่มีเสียง • หยุดเมื่อออกจากเกม\nบันทึกในคลัง WutFlow",
            "Full screen with guides • silent • stops on leaving the game\nSaved privately in WutFlow"))
    }

    private fun buildScanPage(content: LinearLayout) {
        scanAction(content)
        if(!debugMode)content.line(button(tr("ค้นหาทุกอย่างในผัง","Find all layout objects"),OverlayPanelViews.ACCENT){
            startHarvest(HarvestMode.LAYOUT_AUDIT)
        }.withIcon(R.drawable.ic_scan))
        if(!debugMode)content.note(tr("เดินกล้องตรวจทุกจุดที่รู้จัก สองมุมเมื่อทำได้ • ไม่เก็บเกี่ยว ไม่แตะเครื่อง • ดูรายงานในผังมาตรฐาน",
            "Camera-only audit of every known slot, two distinct views where possible • no harvesting or taps • report in layout"))
        recordingControls(content)
        teachAction(content)
        content.line(button(tr("ผังมาตรฐาน / ส่งออกข้อมูล","Standard layout / export"), muted) {
            openOwn(LayoutMemoryActivity::class.java)
        }.withIcon(R.drawable.ic_export))
        if (result == null) content.note(tr("สแกนในเกมโดยไม่แตะจอ แตะปุ่มหยุดสีแดงเมื่อต้องการส่งออกผล",
            "Read only. Tap the red stop button before exporting the scan."))
        content.line(button(tr("ตั้งค่าสิทธิ์","Permissions"),muted) { openMain() }.withIcon(R.drawable.ic_settings))
    }

    private fun scanAction(content: LinearLayout) {
        result?.let { content.note(it, true) }
        content.line(button(tr("สแกนทั้งจอ • อ่านภาพ","Scan screen • read only"), OverlayPanelViews.ACCENT) {
            startHarvest(HarvestMode.SCAN)
        }.withIcon(R.drawable.ic_scan))
    }

    private fun buildGameFeatures(content:LinearLayout){
        result?.let{content.note(it,true)}
        when(menu.editor){
            OverlayEditor.SHOP -> {
                content.line(button(tr("‹ ฟังก์ชันหลักเกม","‹ Game functions"),muted){menu.dismissEditor();showOverlay()})
                content.note(tr("ขายของชิ้นแรกในยุ้งฉาง • เก็บสำรอง 120 ชิ้น • ราคาปกติ • รับเงินเมื่อขายแล้ว • โฆษณาฟรีทุก 5 นาที","First silo item • keep 120 • regular price • collect sold goods • free ads every 5 minutes"))
                content.note(tr("เปิดฟังก์ชันขายที่หน้าหลักเกม แล้วกดเริ่มทำงานเกมปุ่มเดียว; หากเปิดทั้งคู่ งานปลูกมาก่อนเสมอ","Enable selling on the game functions page. Start both using the single game button; planting has priority."))
            }
            OverlayEditor.PLANS -> {
                if(harvest==null)content.line(button(tr("ทดสอบแปลงเดี่ยว","Single-bed test"),muted){menu.edit(OverlayEditor.HARVEST);showOverlay()})
                plantingUi.plans(content)
            }
            OverlayEditor.ROTATION -> plantingUi.editor(content)
            OverlayEditor.LIVE -> plantingUi.monitor(content)
            OverlayEditor.HARVEST->{
                content.line(button(tr("‹ การปลูก","‹ Planting"),muted){menu.edit(OverlayEditor.PLANS);showOverlay()})
                content.line(button(tr("ข้าวสาลี","Wheat"),OverlayPanelViews.ACCENT){menu.edit(OverlayEditor.WHEAT);showOverlay()})
            }
            OverlayEditor.PLOT->{
                content.line(button(tr("‹ ข้าวสาลี","‹ Wheat"),muted){menu.edit(OverlayEditor.WHEAT);showOverlay()})
                val slots=VisionBrain.farmTemplate().points.filter{it.field}.sortedBy{it.number}
                slots.forEach{p->content.line(button(if(thai)p.name else "Plot "+p.number,
                    if(preferences.getString("wheat_plot",null)==p.slot)primary else muted){
                    preferences.edit().putString("wheat_plot",p.slot).apply();menu.edit(OverlayEditor.WHEAT);showOverlay()
                })}
            }
            OverlayEditor.WHEAT->{
                content.line(button(tr("‹ เก็บเกี่ยวผลผลิต","‹ Harvest crops"),muted){menu.edit(OverlayEditor.HARVEST);showOverlay()})
                val selected=VisionBrain.farmTemplate().points.firstOrNull{it.field&&it.slot==preferences.getString("wheat_plot",null)}
                content.line(button(tr("เลือกแปลง","Choose bed")+" • "+(selected?.let{if(thai)it.name else "Plot "+it.number}?:tr("ยังไม่เลือก","Not selected")),muted){
                    menu.edit(OverlayEditor.PLOT);showOverlay()
                })
                val reap=preferences.getBoolean("wheat_harvest",true);val sow=preferences.getBoolean("wheat_plant",true)
                content.line(toggle(tr("เก็บเกี่ยวอัตโนมัติ","Auto harvest"),reap){preferences.edit().putBoolean("wheat_harvest",it).apply();showOverlay()})
                content.line(toggle(tr("ปลูกอัตโนมัติ","Auto plant"),sow){preferences.edit().putBoolean("wheat_plant",it).apply();showOverlay()})
                content.line(button(tr("เริ่ม","Start"),OverlayPanelViews.ACCENT){
                    startHarvest(HarvestMode.WHEAT_LOOP)
                }.withIcon(R.drawable.ic_play).apply{isEnabled=(reap||sow)&&selected!=null&&harvest==null})
                recordingControls(content)
                content.note(tr("กรอบฟ้า = จุดอ้างอิง • เหลือง = แปลงที่พบ • เขียว = แปลงที่เลือก • ลูกศร = ทิศลากจอ","Blue = landmark • Gold = detected bed • Green = selected bed • Arrow = drag direction"))
                if(!HarvestAccess.connected)content.line(button(tr("ตั้งค่าสิทธิ์","Permissions"),muted){openMain()})
            }
            else -> {
                if(harvest==null){
                    content.line(button(tr("เริ่มทำงานเกม","Start game work"),OverlayPanelViews.ACCENT,::startGameWork).withIcon(R.drawable.ic_play).apply{isEnabled=plantingSelected||shopSelected})
                }
                plantingUi.home(content,plantingSelected){on->
                    if(harvest==null){preferences.edit().putBoolean("game_planting_enabled",on).apply();result=null;showOverlay()}
                }
                if(harvest==null){
                    content.line(button(tr("ขายของอัตโนมัติ","Auto sell"),muted){menu.edit(OverlayEditor.SHOP);showOverlay()},
                        toggle(tr("เปิด","Enable"),shopSelected){on->preferences.edit().putBoolean("roadside_with_planting",on).apply();result=null;showOverlay()}.apply{contentDescription=tr("เปิดฟังก์ชันขายของ","Enable selling function")})
                }
                recordingControls(content)
            }
        }
    }

    private fun checkAiUpdate(){
        if(aiBusy || harvest!=null)return
        aiBusy=true;aiStatus=tr("กำลังตรวจรุ่น AI…","Checking AI version…");showOverlay()
        VisionBrain.task(this,{app,state->state.release.version to VisionReleases(app).latest()}) { outcome ->
            handler.post{
                if(stopping||!foreground)return@post
                aiBusy=false
                outcome.onSuccess{(current,next)->
                    aiAvailable=next.takeIf{VisionReleases.newer(it,current)}
                    aiStatus=if(aiAvailable!=null)tr("พบ AI รุ่นใหม่ ","New AI available ")+next
                        else tr("AI เป็นรุ่นล่าสุดแล้ว","AI is up to date")
                }.onFailure{aiStatus=tr("ตรวจรุ่นไม่สำเร็จ • ลองใหม่","Could not check AI. Retry.")}
                showOverlay()
            }
        }
    }

    private fun downloadAiUpdate(next:String){
        if(aiBusy || harvest!=null)return
        aiBusy=true;aiStatus=tr("กำลังดาวน์โหลดและตรวจลายเซ็น…","Downloading and verifying signature…");showOverlay()
        VisionBrain.task(this,{app,state->
            if(VisionReleases.newer(next,state.release.version))
                VisionBrain.load(app,version=next,download=true).release.version
            else state.release.version
        }){outcome->
            handler.post{
                if(stopping||!foreground)return@post
                aiBusy=false
                outcome.onSuccess{version->
                    aiAvailable=null;aiStatus=tr("AI พร้อมใช้งาน ","AI ready ")+version
                    // Next scan gets its own session. Do not start capture or play automatically.
                }.onFailure{aiStatus=tr("อัปเดตไม่สำเร็จ • ใช้ AI เดิม","Update failed • previous AI retained")}
                showOverlay()
            }
        }
    }

    private fun buildAiPage(content: LinearLayout) {
        teachAction(content)
        val current = VisionBrain.activeVersion() ?: runCatching { VisionReleases(this).current }.getOrNull()
        content.addView(text(tr("AI ที่ใช้อยู่ ", "Active AI ") + (current ?: "…"), 16f).apply {
            setPadding(dp(4), dp(8), 0, 0)
        })
        content.note(aiStatus ?: tr("ตรวจและอัปเดตได้ในเกม • ใช้ AI เดิมจนตรวจลายเซ็นสำเร็จ",
            "Update here. Your current AI stays active until verification succeeds."))
        content.line(button(tr("ตรวจอัปเดต AI", "Check AI update"), primary) {
            checkAiUpdate()
        }.withIcon(R.drawable.ic_update).apply { isEnabled = !aiBusy })
        aiAvailable?.takeIf { current != null && VisionReleases.newer(it, current) }?.let { next ->
            content.line(button(tr("ดาวน์โหลดและติดตั้ง AI ", "Download and install AI ") + next, blue) {
                downloadAiUpdate(next)
            }.apply { isEnabled = !aiBusy })
        }
        content.line(button(tr("สอน AI • ให้ทายก่อน", "Teach AI • review guesses"), muted) {
            openOwn(AIReviewActivity::class.java)
        }.withIcon(R.drawable.ic_ai).apply { isEnabled = !aiBusy })
        content.line(button(tr("ความจำ AI", "AI memory"), muted) {
            openOwn(VisionMemoryActivity::class.java)
        }.withIcon(R.drawable.ic_archive).apply { isEnabled = !aiBusy })
    }

    private fun buildDebugCapture(content: LinearLayout) {
        scanAction(content)
        content.line(button(tr("แคปปกติ • ซ่อน W", "Capture clean • hide W")) {
            openOwn(CaptureConsentActivity::class.java)
        }, button(tr("แคป Debug • ติด W", "Capture debug • show W")) {
            openOwn(CaptureConsentActivity::class.java, debug = true)
        })
        content.line(button(tr("คลังภาพ / ROI", "Image library / ROI"), muted) {
            openOwn(CaptureStudioActivity::class.java)
        }, button(tr("เทียบซูม 2 ภาพ", "Compare zoom"), muted) { openOwn(ZoomCheckActivity::class.java) })
        content.line(button(tr("หยุดสิทธิ์แคปภาพ", "End capture session"), red) {
            ScreenCaptureService.stopSession(this)
        })
        if (result == null) content.note(tr("ใช้ภาพปกติสำหรับตรวจจับ ภาพ Debug จะแยกเก็บไว้ดูตำแหน่ง W",
            "Use clean captures for detection. Debug images are saved separately to check W’s position."))
    }

    private fun buildTools(content: LinearLayout) {
        val target = selectedTargetLabel()
        content.line(button(tr("เลือกแอปเป้าหมาย", "Choose target")) {
            menu.edit(OverlayEditor.TARGET)
            showOverlay()
        }, button(tr("กลับแอป", "Return to app") + if (target.isEmpty()) "" else "\n" + target.take(20)) {
            launchTarget()
        }.apply { isEnabled = target.isNotEmpty() })
        content.line(button("Flow Studio", muted) { openOwn(FlowStudioActivity::class.java) },
            button("Hay Day", muted) { openOwn(HayDayProfileActivity::class.java) })
        content.line(button(tr("ผังมาตรฐาน / ส่งออกข้อมูล", "Standard layout / export"), muted) {
            openOwn(LayoutMemoryActivity::class.java)
        }.withIcon(R.drawable.ic_export))
        content.line(button(tr("แชร์ / นำเข้าโปรไฟล์", "Share / import profiles"), muted) {
            openOwn(ProfileTransferActivity::class.java)
        }.withIcon(R.drawable.ic_profiles))
        content.note(result ?: tr("เลือกแอปเป้าหมายครั้งเดียว แล้วแตะกลับแอปเพื่อเปิดอีกครั้ง",
            "Choose a target once, then tap Return to app to reopen it."), result != null)
    }

    private fun buildTargetPicker(content: LinearLayout) {
        content.line(button(tr("‹ กลับ", "‹ Back"), muted) { closeEditor() })
        content.addView(text(tr("เลือกแอปเป้าหมายด้วยตัวเอง", "Choose a target app explicitly"), 14f))
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps = packageManager.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .sortedBy { it.loadLabel(packageManager).toString().lowercase() }
        for (app in apps) {
            val target = app.activityInfo.packageName
            val label = app.loadLabel(packageManager).toString().take(64)
            content.line(button(label + "\n" + target, muted) {
                preferences.edit().putString("target", target).putString("target_label", label).apply()
                closeEditor()
            }.apply { contentDescription = "$label, $target" })
        }
        if (apps.isEmpty()) content.note(tr("ไม่พบแอปที่เปิดจากหน้าหลักได้", "No launchable apps found"))
    }

    private fun buildSettings(content: LinearLayout) {
        content.line(button(tr("เปลี่ยนหัวข้อ", "Rename panel"), muted) {
            menu.edit(OverlayEditor.TITLE)
            showOverlay()
        }.withIcon(R.drawable.ic_pen))
        val size = preferences.getInt("size", 1).coerceIn(0, 2)
        val opacity = preferences.getInt("alpha", 2).coerceIn(0, 2)
        content.line(button(tr("ขนาด", "Size") + " " + (size + 1), muted) {
            preferences.edit().putInt("size", (size + 1) % 3).apply()
            showOverlay()
        }, button(tr("ความทึบ", "Opacity") + " " + listOf(65, 80, 100)[opacity] + "%", muted) {
            preferences.edit().putInt("alpha", (opacity + 1) % 3).apply()
            showOverlay()
        })
        content.line(toggle(tr("ชิดขอบเมื่อย่อ", "Dock W when minimized"), preferences.getBoolean("dock", false)) {
            preferences.edit().putBoolean("dock", it).apply()
        })
        val metrics = preferences.getBoolean("metrics", false)
        content.line(toggle(tr("หน้าต่างประสิทธิภาพ", "Performance HUD"), metrics) {
            preferences.edit().putBoolean("metrics", it).apply()
            showOverlay()
        })
        content.line(button(tr("แอปหลัก", "Main app"), muted) { openMain() },
            button(tr("อัปเดตแอป", "App update"), muted) { openOwn(AppUpdateActivity::class.java) })
        content.addView(text(tr("ลากชื่อเพื่อย้าย  •  แตะเพื่อย่อ", "Drag the title to move  •  Tap to minimize"),
            12f, light).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
        })
    }

    private fun buildTitleEditor(content: LinearLayout, pending: String?) {
        val field = EditText(overlayContext).apply {
            setSingleLine()
            hint = "WutFlow"
            contentDescription = tr("ชื่อหัวแผง", "Panel title")
            setTextColor(cream)
            setHintTextColor(light)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = ui.shape(OverlayPanelViews.INSET, border = OverlayPanelViews.ACCENT)
            filters = arrayOf(android.text.InputFilter.LengthFilter(32))
            setText(pending ?: panelTitle)
            setSelectAllOnFocus(pending == null)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        titleField = field
        fun save(value: String) {
            preferences.edit().putString("panel_title", overlayTitle(value)).apply()
            closeEditor()
        }
        field.setOnEditorActionListener { _, action, _ ->
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) false
            else { save(field.text.toString()); true }
        }
        content.addView(text(tr("ชื่อหัวแผง", "Panel title"), 14f, light))
        content.line(field)
        content.line(button(tr("ยกเลิก", "Cancel"), muted) { closeEditor() },
            button(tr("บันทึกชื่อ", "Save title")) { save(field.text.toString()) })
        content.line(button(tr("คืนชื่อ WutFlow", "Reset to WutFlow"), muted) { save("") })
        field.post {
            if (field === titleField && field.isAttachedToWindow && field.requestFocus()) {
                overlayContext.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.showSoftInput(field, 0)
            }
        }
    }

    private fun closeEditor() {
        // Dismiss the IME while the editor still owns its window token. Merely
        // replacing the child and setting NOT_FOCUSABLE can leave a pending
        // keyboard/insets transition when the user immediately minimizes W.
        titleField?.let { field ->
            overlayContext.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(field.windowToken, 0)
            field.clearFocus()
        }
        menu.dismissEditor()
        showOverlay()
    }

    private fun buildPanel(pendingTitle: String?): View {
        val content = column()
        val selected = menu.topic
        val work = harvest
        val offer=videoOffer.takeIf{work==null}
        val topics = if (work != null || offer!=null) emptyList() else menu.topics
        when {
            offer!=null -> videoPanel(content,offer)
            work != null && work.mode != HarvestMode.PLANTING -> {
                content.line(ui.note("", true).also { liveDetails = it })
                content.line(button(tr("หยุดการทำงาน", "Stop task"), red) {
                    stopHarvest(tr("หยุดแล้ว", "Stopped"))
                })
                content.note(tr("ลากหัวแผงเพื่อย้าย • แตะหัวแผงเพื่อย่อ", "Drag the title to move • tap to minimize"))
            }
            menu.editor == OverlayEditor.TITLE -> buildTitleEditor(content, pendingTitle)
            menu.editor == OverlayEditor.TARGET -> buildTargetPicker(content)
            else -> when (selected) {
                OverlayTopic.SCAN -> buildScanPage(content)
                OverlayTopic.GAME_FEATURES -> buildGameFeatures(content)
                OverlayTopic.AI -> buildAiPage(content)
                OverlayTopic.CAPTURE -> buildDebugCapture(content)
                OverlayTopic.TOOLS -> buildTools(content)
                OverlayTopic.SETTINGS -> buildSettings(content)
            }
        }
        val page=if(offer!=null)"video-offer" else if(work!=null && work.mode!=HarvestMode.PLANTING) "task:${work.mode}" else
            "${selected.name}:${menu.editor?.name.orEmpty()}"+
                (if(menu.editor==OverlayEditor.ROTATION) ":${plantingUi.targetSlot.orEmpty()}" else "")
        return ui.panel(panelTitle, topics, selected, minimize = {
            expanded = false
            menu.dismissEditor()
            showOverlay()
        }, stop = ::emergencyStop, drag = ::dragHandle, choose = { next ->
            if (next != selected || menu.editor != null) {
                menu.select(next)
                result = null
                showOverlay()
            }
        }, body = content, initialScroll=scrollMemory[page] ?: 0,
            bindScroll={ scroll -> panelScroll=scroll; scrollPage=page })
    }

    private fun disablePerformanceHud(){
        preferences.edit().putBoolean("metrics",false).apply()
        performanceHud.detach()
        showOverlay()
    }
    private fun syncPerformanceHud(){
        if(!farm || !preferences.getBoolean("metrics",false) || harvest!=null || stopping || !foreground ||
            captureHidden || debugCaptureVisible || teacher!=null){
            performanceHud.detach();return
        }
        val (w,h)=safeScreen()
        performanceHud.show(w,h)
        performanceHud.refresh(harvest)
    }

    private fun openMain(page: Int = -1) {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (page >= 0) intent.putExtra(EXTRA_PAGE, page)
        try { startActivity(intent) } catch (_: RuntimeException) { openFailed() }
        expanded = false
        menu.dismissEditor()
        showOverlay()
    }

    private fun openOwn(screen: Class<out android.app.Activity>, debug: Boolean = false, live: Boolean = false,
                        teach: Boolean = false, observePool: Boolean=false, observeGardens:Boolean=false, observeBlocks:Boolean=false) {
        val intent = Intent(this,screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (screen == FlowStudioActivity::class.java || screen == HayDayProfileActivity::class.java ||
            screen == ProfileTransferActivity::class.java)
            intent.putExtra("thai", appPrefs.getBoolean("thai", true))
        val capture = screen == CaptureConsentActivity::class.java
        var token = 0L
        if (capture) {
            val mode = when {
                teach -> CaptureMode.TEACH
                debug -> CaptureMode.DEBUG
                else -> CaptureMode.NORMAL
            }
            if (!live && !observePool && !observeGardens && !observeBlocks && ScreenCaptureService.requestShot(this,mode)) return
            if (ScreenCaptureService.captureInProgress) {
                Toast.makeText(this, tr("กำลังขอสิทธิ์หรือแคปภาพอยู่", "Consent or capture already in progress"), Toast.LENGTH_SHORT).show()
                return
            }
            token = captureGate.requestConsent() ?: return
            // Distinct short-lived task preserves the underlying foreground app.
            intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                .putExtra(CaptureConsentActivity.EXTRA_FROM_OVERLAY, true)
                .putExtra(CaptureConsentActivity.EXTRA_DEBUG_CAPTURE, debug)
                .putExtra(CaptureConsentActivity.EXTRA_HARVEST, live)
                .putExtra(CaptureConsentActivity.EXTRA_POOL, observePool)
                .putExtra(CaptureConsentActivity.EXTRA_GARDENS,observeGardens)
                .putExtra(CaptureConsentActivity.EXTRA_BLOCKS,observeBlocks)
                .putExtra(CaptureConsentActivity.EXTRA_TEACH, teach)
                .putExtra(EXTRA_CONSENT_TOKEN, token)
        }
        try {
            startActivity(intent)
            if (!capture) {
                expanded = false
                showOverlay()
            }
            if (capture) {
                suspendCapture()
                pendingLaunchToken = token
                handler.postDelayed(recoverPendingLaunch, 5000L)
            }
        } catch (_: RuntimeException) {
            if (capture && captureGate.abandonConsent(token)) restoreCapture()
            openFailed()
        }
    }

    private fun clearTarget() {
        preferences.edit().remove("target").remove("target_label").apply()
    }

    private fun selectedTargetLabel(): String {
        val packageId = preferences.getString("target", "").orEmpty()
        if (packageId.isEmpty()) return ""
        return try {
            if (packageManager.getLaunchIntentForPackage(packageId) == null) {
                clearTarget()
                ""
            } else preferences.getString("target_label", packageId).orEmpty().ifEmpty { packageId }
        } catch (_: RuntimeException) {
            clearTarget()
            ""
        }
    }

    private fun launchTarget() {
        val packageId = preferences.getString("target", "").orEmpty()
        val intent = try { packageManager.getLaunchIntentForPackage(packageId) }
            catch (_: RuntimeException) { null }
        if (intent == null) {
            clearTarget()
            openFailed()
            showOverlay()
            return
        }
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            expanded = false
            showOverlay()
        } catch (_: RuntimeException) { openFailed() }
    }

    private fun openFailed() {
        Toast.makeText(this, tr("ไม่สามารถเปิดหน้าต่างได้ กรุณาเปิดจากแอปหลัก", "Could not open this screen. Please open WutFlow."), Toast.LENGTH_SHORT).show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun dragHandle(view: View) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var dragged = false
        view.setOnTouchListener { v, event ->
            val current = params ?: return@setOnTouchListener false
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val (w,h) = safeScreen()
                geometry = OverlayBounds(w,h,current.width,current.height)
            }
            val bounds = geometry ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!expanded) wp?.observer?.stripTouched()
                    downX = event.rawX; downY = event.rawY
                    originX = current.x; originY = current.y
                    dragged = false; true
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Some remote touch streams coalesce the last MOVE into UP.
                    val released = event.actionMasked == MotionEvent.ACTION_UP
                    if (event.actionMasked != MotionEvent.ACTION_CANCEL) {
                        val dx = event.rawX - downX; val dy = event.rawY - downY
                        if (abs(dx) > slop || abs(dy) > slop) dragged = true
                        if (dragged) {
                            val point = bounds.clamp(originX + dx.toInt(), originY + dy.toInt())
                            current.x = point.x; current.y = point.y
                        }
                    }
                    if (dragged) {
                        if (event.actionMasked != MotionEvent.ACTION_MOVE) {
                            val key = bounds.orientationKey
                            var p = bounds.normalize(OverlayPoint(current.x, current.y), position(key))
                            if (!expanded && pool) monitorPosition=p
                            else {
                                if (!expanded && preferences.getBoolean("dock", false)) p = bounds.dock(p)
                                savePosition(key, p)
                            }
                            val point = bounds.project(p)
                            current.x = point.x; current.y = point.y
                        }
                        updateLayout(current)
                        if(pool && !expanded && event.actionMasked!=MotionEvent.ACTION_MOVE) wp?.repositionShot()
                    } else if (released) v.performClick()
                    true
                }
                else -> true
            }
        }
    }

    private fun updateLayout(layout: WindowManager.LayoutParams) {
        controlWindow?.let {
            try { windowManager.updateViewLayout(it, layout) } catch (_: RuntimeException) { emergencyStop() }
        }
    }

    fun interface Listener {
        fun onOverlayChanged()
    }

    companion object {
        const val DEBUG_MODE = "debug_mode"
        // Registered only while the activity is resumed. All access is on the main looper.
        private val listeners = mutableSetOf<Listener>()
        fun observe(listener: Listener) { listeners.add(listener) }
        fun unobserve(listener: Listener) { listeners.remove(listener) }
        private fun notifyState() { listeners.toList().forEach { it.onOverlayChanged() } }
        internal fun wbRuntime():com.wutflow.app.block.WbRuntime?=active?.takeUnless{it.stopping}?.wb?.runtime
        internal fun wbPaused()=active?.let{it.expanded || it.captureHidden || it.wbGuide!=null || it.controlWindow?.busy!=false}?:true
        internal fun wbHideAssistGhost(owner:com.wutflow.app.block.WbRuntime):Boolean {
            val service=active?:return true
            if(service.wb?.runtime!==owner && service.wbAssistGhostOwner!==owner)return false
            return service.hideWbAssistGhost()
        }
        internal fun wbAssistGhostVisible(owner:com.wutflow.app.block.WbRuntime):Boolean =
            active?.let{it.wb?.runtime===owner&&it.wbAssistGhostOwner===owner&&it.wbAssistGhost?.visible==true}==true
        /** 0 when no overlay was visible, otherwise earliest compositor-safe
         * timestamp. Null means invisibility failed, so the caller must not capture. */
        internal fun wbPrepareCleanCapture(owner:com.wutflow.app.block.WbRuntime):Long? {
            val service=active?:return null
            if(service.wb?.runtime!==owner)return null
            val ghost=service.wbAssistGhost?:return 0L
            if(!ghost.visible)return 0L
            if(!ghost.suspendForCapture())return null
            return android.os.SystemClock.elapsedRealtime()+100L
        }
        internal fun wbShowAssistGhost(owner:com.wutflow.app.block.WbRuntime,hint:com.wutflow.app.block.control.WbAssistHint?) {
            val service=active?:return
            if(service.wb?.runtime!==owner)return
            if(hint==null||service.stopping||service.expanded||service.captureHidden||owner.isPaused||
                owner.controlStatus.mode!=com.wutflow.app.block.control.WbLiveMode.ASSIST){
                service.hideWbAssistGhost();return
            }
            val target=owner.target()?:run{service.hideWbAssistGhost();return}
            val now=android.os.SystemClock.elapsedRealtime()
            if(hint.target.geometry!=target.geometry||hint.target.generation!=target.generation||now-hint.frameStampMs !in 0L..1600L){
                service.hideWbAssistGhost();return
            }
            val old=service.wbAssistGhost
            if(old!=null&&service.wbAssistGhostOwner===owner&&old.update(hint))return
            if(!service.hideWbAssistGhost())return
            val ghost=com.wutflow.app.block.WbAssistGhostOverlay(service.overlayContext,service.windowManager,hint)
            if(ghost.show()){service.wbAssistGhost=ghost;service.wbAssistGhostOwner=owner}
        }
        internal fun wbEnded(owner:com.wutflow.app.block.WbRuntime,reason:String?){
            val service=active?:return
            if(!service.stopping && service.wb?.runtime===owner){
                service.hideWbGuide();service.expanded=true;service.wb?.end(reason?:"หยุด WB แล้ว",fromCapture=true);service.showOverlay()
            }
        }
        internal fun wbMovieFinished(owner:com.wutflow.app.block.WbRuntime,clip:RecordedClip?){
            val service=active?.takeUnless{it.stopping}?:return
            if(service.wb?.runtime===owner)service.wb?.end("หยุดบันทึกแล้ว",fromCapture=true)
            if(service.wb?.movieFinished(owner,clip)!=true)return
            service.offerVideo(clip);service.expanded=true;service.showOverlay()
        }
        internal fun wgRuntime():com.wutflow.app.gardens.WgRuntime? = active?.takeUnless { it.stopping }?.wg?.runtime
        internal fun wgEnded(owner:com.wutflow.app.gardens.WgRuntime,reason:String?){
            val service=active?:return
            if(!service.stopping&&service.wg?.runtime===owner){service.expanded=true;service.wg?.end(reason?:"หยุด WG แล้ว",fromCapture=true);service.showOverlay()}
        }
        internal fun wgMovieFinished(owner:com.wutflow.app.gardens.WgRuntime,clip:RecordedClip?) {
            val service=active?.takeUnless{it.stopping} ?: return
            if(service.wg?.runtime===owner)service.wg?.end("หยุดบันทึกแล้ว",fromCapture=true)
            if(service.wg?.movieFinished(owner,clip)!=true)return
            service.offerVideo(clip)
            service.expanded=true
            service.showOverlay()
        }
        internal fun wgPaused()=active?.let { it.expanded || it.captureHidden || it.controlWindow?.busy!=false }?:true
        /** Keep the game coin counter visible before a WG coin purchase. Move
         * only our collapsed bubble, not the game, and do not change saved
         * positioning preferences. The next capture must confirm the price. */
        internal fun wgRevealCoinHud(owner:com.wutflow.app.gardens.WgRuntime):Boolean {
            val service=active?.takeUnless{it.stopping || it.expanded || it.captureHidden || it.wg?.runtime!==owner}?:return false
            if(service.controlWindow?.busy!=false)return false
            val layout=service.params?:return false
            val bounds=service.geometry?:return false
            val bubble=bubbleBounds()?:return false
            val hud=android.graphics.Rect(0,0,bounds.screenWidth/4,bounds.screenHeight/7)
            if(!android.graphics.Rect.intersects(hud,bubble))return false
            val to=bounds.clamp(bounds.screenWidth-layout.width,bounds.screenHeight/2-layout.height/2)
            if(layout.x==to.x && layout.y==to.y)return false
            layout.x=to.x;layout.y=to.y
            service.updateLayout(layout)
            return true
        }

        internal fun poolObserver(): PoolObserver? = active?.takeUnless { it.stopping }?.wp?.observer
        internal fun poolEnded(owner: PoolObserver, reason: String?) {
            val service=active ?: return
            if (!service.stopping && service.wp?.observer===owner) {
                service.expanded=true
                service.wp?.endObservation(reason ?: "หยุดสังเกตแล้ว",fromCapture=true)
                if(service.wp?.predictionRecoveryPending==true && service.videoOffer==null){
                    service.expanded=false
                    service.showOverlay()
                }
            }
        }
        internal fun poolMovieFinished(owner:PoolObserver,clip:RecordedClip?) {
            val service=active?.takeUnless{it.stopping} ?: return
            if(service.wp?.observer===owner)
                service.wp?.endObservation("หยุดบันทึกแล้ว",fromCapture=true)
            if(service.wp?.movieFinished(owner,clip)!=true)return
            service.offerVideo(clip)
            service.expanded=clip!=null || service.wp?.predictionRecoveryPending!=true
            service.showOverlay()
        }
        internal fun remoteWpRecordingStatus():org.json.JSONObject {
            check(Looper.myLooper()==Looper.getMainLooper())
            return active?.wpRecordingStatus()?:org.json.JSONObject().put("state","UNAVAILABLE")
        }
        internal fun remoteWpRecordingAction(command:String,clipId:String?):org.json.JSONObject {
            check(Looper.myLooper()==Looper.getMainLooper())
            return active?.wpRecordingAction(command,clipId)?:org.json.JSONObject().put("state","UNAVAILABLE")
        }
        internal fun poolManualMovieFinished(owner:PoolObserver,clip:RecordedClip?,stream:Boolean) {
            val service=active?.takeUnless{it.stopping} ?: return
            val remoteStop=service.remoteWpStopOwner===owner
            if(remoteStop)service.remoteWpStopOwner=null
            val stillOwner=service.wp?.manualMovieFinished(owner,clip,stream)==true
            if(!stillOwner&&(!remoteStop||!service.pool))return
            // Legacy recording keeps its existing explicit send offer.
            // Automatic GitHub shot upload does not open a modal or stop W.
            if(clip!=null)service.offerVideo(clip,expandOffer=!remoteStop)
            else if(remoteStop)service.remoteWpTerminal=service.wpState("FAILED","CLIP_UNAVAILABLE")
            service.showOverlay()
        }
        internal fun poolStripBusy() = active?.let {
            !it.expanded && it.wp?.observer?.lab!=null && it.controlWindow?.busy==true
        }==true
        internal fun poolPaused() = active?.let { it.expanded || it.controlWindow?.busy!=false } ?: true
        // Read-only vision is separate from gesture permission. Even when
        // reviewing upload progress or settings, WP may compute on a fresh
        // visible table. Never grant touch authority behind an expanded panel.
        internal fun poolVisionPaused() = active?.let {
            com.wutflow.app.pool.PoolPredictionLifecycle.visionPaused(
                it.captureHidden,it.controlWindow?.busy!=false,it.expanded,
                it.wp?.expandedPredictionAllowed==true)
        } ?: true
        internal fun liveTeacher(): LiveTeacher? = active?.takeUnless { it.stopping }?.teacher
        internal fun teachingEnded(owner: LiveTeacher) {
            val service = active ?: return
            if (service.teacher === owner && !service.stopping) service.endTeaching(stop = false)
        }
        internal fun harvestRequest(): HarvestRequest? = active?.takeUnless { it.stopping }?.harvest
        internal fun harvestEnded(request: HarvestRequest, reason: String?) {
            val service = active ?: return
            if (service.stopping || service.harvest !== request) return
            service.clearAnnotations()
            service.harvest = null
            service.offerVideo(service.videoGate.stopped(request))
            service.expanded = true
            if (request.mode == HarvestMode.PLANTING) {
                service.menu.select(OverlayTopic.GAME_FEATURES)
                service.menu.edit(OverlayEditor.LIVE)
            }
            if(request.mode==HarvestMode.WHEAT_LOOP){service.menu.select(OverlayTopic.GAME_FEATURES);service.menu.edit(OverlayEditor.WHEAT)}
            if(request.mode==HarvestMode.LAYOUT_AUDIT)service.menu.select(OverlayTopic.SCAN)
            service.result = listOfNotNull(reason ?: service.tr("หยุดแล้ว", "Stopped"), request.focus).joinToString("\n")
            service.showOverlay()
        }
        internal fun movieFinished(request:HarvestRequest,clip:RecordedClip?) {
            val service=active?.takeUnless{it.stopping} ?: return
            val offer=service.videoGate.published(request,clip)
            if(offer!=null){
                service.offerVideo(offer)
                service.showOverlay()
            }
        }

        internal fun wheatProgress(request:HarvestRequest,message:String){
            active?.takeIf{!it.stopping && it.harvest===request && request.mode!=HarvestMode.SCAN}?.apply{
                request.progress=message
                if(request.record)request.trace.event("progress",request.plotNumber,org.json.JSONObject().put("status",message),sample=true)
                refreshLiveButton()
            }
        }
        internal fun wheatFrame(request:HarvestRequest,guide:WheatGuide,fw:Int,fh:Int,dw:Int,dh:Int){
            active?.takeIf{!it.stopping && it.harvest===request && request.mode!=HarvestMode.SCAN}?.apply {
                if(captureHidden || !HarvestAccess.foreground()){scanOverlay?.hide();return}
                val view=scanOverlay ?: ScreenScanOverlay(overlayContext,windowManager,thai).also{scanOverlay=it}
                try { view.showWheat(guide,fw,fh,dw,dh) } catch (_:RuntimeException){emergencyStop()}
            }
        }
        private fun controls(request: HarvestRequest) = active?.takeIf {
            !it.stopping && !it.captureHidden && it.harvest === request
        }?.controlWindow
        internal fun prepareVisionFrame(request: HarvestRequest, ready: () -> Unit) =
            controls(request)?.sampleVisible(ready) == true
        internal fun restoreVisionFrame(request: HarvestRequest) { controls(request)?.restore() }
        internal fun controlsBusy(request: HarvestRequest) = controls(request)?.busy != false

        internal fun prepareWheatCapture(request:HarvestRequest):Boolean =
            active?.takeIf{!it.stopping && it.harvest===request && request.mode!=HarvestMode.SCAN}
                ?.scanOverlay?.beforeWheatCapture()==true

        internal fun suspendPerformance(request:HarvestRequest):Boolean =
            active?.takeIf{!it.stopping && it.harvest===request}?.performanceHud?.suspend()==true

        internal fun suspendPerformanceGesture(request:HarvestRequest,points:List<OverlayPoint>):Boolean =
            active?.takeIf{!it.stopping && it.harvest===request}?.performanceHud?.suspendForGesture(points)==true

        internal fun restorePerformance(request:HarvestRequest){
            // The performance popup stays closed during a task. The saved
            // preference is applied again by showOverlay after the task ends.
            active?.takeIf{!it.stopping && it.harvest===request}?.performanceHud?.detach()
        }

        internal fun hideScanAnnotations(request: HarvestRequest) {
            active?.takeIf { !it.stopping && it.harvest===request }?.scanOverlay?.hide()
        }
        internal fun scanFrame(request: HarvestRequest,matches: List<ScanMatch>,
                               fw: Int,fh: Int,dw: Int,dh: Int) {
            active?.takeIf { !it.stopping && it.harvest===request && request.mode==HarvestMode.SCAN }?.apply {
                if(captureHidden || !HarvestAccess.foreground()) { scanOverlay?.hide();return }
                refreshLiveButton()
                val view=scanOverlay ?: ScreenScanOverlay(overlayContext,windowManager,thai).also { scanOverlay=it }
                try { view.update(matches,fw,fh,dw,dh) } catch (_: RuntimeException) { emergencyStop() }
            }
        }
        internal fun bubbleBounds(): android.graphics.Rect? {
            val view = active?.currentView ?: return null
            if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return null
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            return android.graphics.Rect(location[0],location[1],location[0]+view.width,location[1]+view.height)
        }

        private const val CHANNEL = "wutflow_overlay"
        private const val NOTIFICATION_ID = 1201
        private const val ACTION_LIVE_MENU = "com.wutflow.app.overlay.LIVE_MENU"
        private const val ACTION_EMERGENCY = "com.wutflow.app.overlay.EMERGENCY"
        const val EXTRA_PAGE = "com.wutflow.app.overlay.PAGE"
        const val EXTRA_CONSENT_TOKEN = "com.wutflow.app.overlay.CONSENT_TOKEN"
        private val captureGate = OverlayCaptureGate()
        @Volatile private var active: FloatingOverlayService? = null

        fun hasPermission(context: Context): Boolean = Settings.canDrawOverlays(context)
        fun permissionIntent(context: Context) = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + context.packageName))
        fun start(context: Context, debug: Boolean, liveMenu: Boolean = false): Boolean {
            if (!hasPermission(context)) return false
            return try {
                context.startForegroundService(Intent(context, FloatingOverlayService::class.java).apply {
                    if (liveMenu) action = ACTION_LIVE_MENU
                    putExtra(DEBUG_MODE, debug)
                    putExtra("game_id",Game.selected(context).id)
                })
                true
            } catch (_: RuntimeException) { false }
        }
        fun stop(context: Context) {
            val service = active
            if (service != null) {
                if (Looper.myLooper() == Looper.getMainLooper()) service.emergencyStop()
                else service.handler.post { service.emergencyStop() }
                return
            }
            try { context.stopService(Intent(context, FloatingOverlayService::class.java)) }
            catch (_: RuntimeException) { /* not active */ }
        }
        fun isRunning(): Boolean = active?.stopping == false

        /** Reject stale overlay consent after stop, timeout, or process death. */
        fun isConsentValid(token: Long): Boolean =
            active?.stopping == false && captureGate.isConsentValid(token)

        /** Capture owner may suspend even when the overlay service is not running. */
        fun suspendForCapture(@Suppress("UNUSED_PARAMETER") context: Context) {
            captureGate.hold()
            val service = active ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) service.suspendCapture()
            else service.handler.post { if (captureGate.isSuspended()) service.suspendCapture() }
        }
        /** Called by the active debug capture service on the main thread after consent.
         * Do not clear the gate, allow input, or restart a stopped overlay. */
        fun showForDebugCapture(@Suppress("UNUSED_PARAMETER") context: Context): Boolean {
            if (Looper.myLooper() != Looper.getMainLooper()) return false
            val service = active ?: return false
            return service.revealDebugCapture()
        }

        /** The capture service checks actual window attachment after compositor settle. */
        fun isDebugCaptureReady(@Suppress("UNUSED_PARAMETER") context: Context): Boolean {
            if (Looper.myLooper() != Looper.getMainLooper()) return false
            val service = active ?: return false
            return !service.stopping && service.debugCaptureVisible && captureGate.isSuspended() &&
                service.currentView?.isAttachedToWindow == true
        }

        /** Never restarts stopped services or restores over another active capture. */
        fun restoreAfterCapture(@Suppress("UNUSED_PARAMETER") context: Context) {
            if (!captureGate.release()) return
            val service = active ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) service.restoreCapture()
            else service.handler.post { service.restoreCapture() }
        }
    }
}
