package com.wutflow.app

import android.app.Activity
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
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import com.wutflow.app.pool.research.ResearchActivity
import com.wutflow.app.pool.research.ResearchCapture
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Transparent consent gate. A token is exchanged once for a live projection. */
class CaptureConsentActivity : Activity() {
    companion object {
        private const val REQUEST = 418
        const val EXTRA_FROM_OVERLAY = "wutflow.capture.fromOverlay"
        const val EXTRA_TEACH = "wutflow.capture.teach"
        const val EXTRA_GARDENS = "wutflow.capture.gardens"
        const val EXTRA_BLOCKS = "wutflow.capture.blocks"
        const val EXTRA_RESEARCH = "wutflow.capture.research"
        const val EXTRA_POOL = "wutflow.capture.pool"
        const val EXTRA_HARVEST = "wutflow.capture.harvest"
        const val EXTRA_DEBUG_CAPTURE = "wutflow.capture.debug"
    }
    private var accepted = false
    private var leaseToken = 0L
    private fun overlayConsentValid(): Boolean =
        !intent.getBooleanExtra(EXTRA_FROM_OVERLAY, false) ||
            FloatingOverlayService.isConsentValid(intent.getLongExtra(FloatingOverlayService.EXTRA_CONSENT_TOKEN, 0L))
    private fun releaseConsent() {
        ScreenCaptureService.releaseConsent(this, leaseToken)
        leaseToken = 0L
    }
    private fun closeConsent() {
        // Main-app captures close only this activity; a capture from the
        // floating panel removes its isolated task so Android resumes the
        // previous app, not WutFlow's main activity.
        if (intent.getBooleanExtra(EXTRA_FROM_OVERLAY, false) && isTaskRoot)
            finishAndRemoveTask()
        else finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0,0)
    }
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        if (!overlayConsentValid()) {
            closeConsent()
            return
        }
        if (savedInstanceState != null) {
            leaseToken = savedInstanceState.getLong("capture-lease")
            if (!ScreenCaptureService.isConsentPending(leaseToken)) closeConsent()
            return
        }
        // Only the explicitly chosen overlay action can request a Debug
        // frame. Studio/main capture remains Normal by default.
        val debug = intent.getBooleanExtra(EXTRA_DEBUG_CAPTURE,false)
        val live = intent.getBooleanExtra(EXTRA_HARVEST,false)
        val teaching = intent.getBooleanExtra(EXTRA_TEACH,false)
        val pool=intent.getBooleanExtra(EXTRA_POOL,false)
        val gardens=intent.getBooleanExtra(EXTRA_GARDENS,false)
        val blocks=intent.getBooleanExtra(EXTRA_BLOCKS,false)
        val research=intent.getBooleanExtra(EXTRA_RESEARCH,false)
        if (research && (gardens || blocks || pool || debug || teaching || live || ResearchCapture.pending==null ||
                Game.selected(this)!=Game.POOL || ScreenCaptureService.active || ResearchCapture.finalizing)) {
            closeConsent()
            return
        }
        if(gardens && (blocks || pool || debug || teaching || live || !intent.getBooleanExtra(EXTRA_FROM_OVERLAY,false) || FloatingOverlayService.wgRuntime()==null || ScreenCaptureService.active)){closeConsent();return}
        if(blocks && (gardens || research || pool || debug || teaching || live ||
            !intent.getBooleanExtra(EXTRA_FROM_OVERLAY,false) || Game.selected(this)!=Game.BLOCK ||
            FloatingOverlayService.wbRuntime()==null || ScreenCaptureService.active)){closeConsent();return}
        if (pool && (debug || teaching || live || !intent.getBooleanExtra(EXTRA_FROM_OVERLAY,false) ||
                FloatingOverlayService.poolObserver()==null || ScreenCaptureService.active)) {
            closeConsent()
            return
        }
        if (teaching && (debug || live || !intent.getBooleanExtra(EXTRA_FROM_OVERLAY,false) ||
                FloatingOverlayService.liveTeacher() == null)) {
            closeConsent()
            return
        }
        if (live && (debug || !intent.getBooleanExtra(EXTRA_FROM_OVERLAY,false) ||
                FloatingOverlayService.harvestRequest() == null || ScreenCaptureService.active)) {
            closeConsent()
            return
        }
        if (debug && !intent.getBooleanExtra(EXTRA_FROM_OVERLAY,false)) {
            CaptureStore.setStatus(this,"แคป Debug จากหน้าต่าง W เท่านั้น")
            closeConsent()
            return
        }
        val mode = when {
            research -> CaptureMode.RESEARCH
            gardens -> CaptureMode.GARDENS
            blocks -> CaptureMode.BLOCK
            pool -> CaptureMode.POOL
            teaching -> CaptureMode.TEACH
            live -> CaptureMode.HARVEST
            debug -> CaptureMode.DEBUG
            else -> CaptureMode.NORMAL
        }
        if (!research && !live && !pool && !gardens && !blocks && ScreenCaptureService.requestShot(this,mode)) {
            closeConsent()
            return
        }
        leaseToken = ScreenCaptureService.reserveConsent(mode) ?: run {
            Toast.makeText(this,"กำลังแคปภาพอยู่",Toast.LENGTH_SHORT).show()
            closeConsent()
            return
        }
        FloatingOverlayService.suspendForCapture(this)
        requestProjection()
    }

    private fun requestProjection() {
        try {
            val manager = requireNotNull(getSystemService(MediaProjectionManager::class.java))
            val request = if (Build.VERSION.SDK_INT >= 34 && !intent.getBooleanExtra(EXTRA_RESEARCH,false)) {
                manager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
            } else manager.createScreenCaptureIntent()
            @Suppress("DEPRECATION")
            startActivityForResult(request,REQUEST)
        } catch (e: Exception) {
            CaptureStore.setStatus(this,"เปิดหน้าต่างขอสิทธิ์ไม่สำเร็จ")
            releaseConsent()
            closeConsent()
        }
    }
    override fun onSaveInstanceState(outState: android.os.Bundle) {
        outState.putLong("capture-lease",leaseToken)
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Platform consent result API supports minSdk 26 without extra dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode != REQUEST) return
        if (!overlayConsentValid() || !ScreenCaptureService.isConsentPending(leaseToken)) {
            releaseConsent()
            closeConsent()
            return
        }
        if(resultCode == RESULT_OK && data != null) {
            val service = Intent(this, ScreenCaptureService::class.java)
                .putExtra(ScreenCaptureService.EXTRA_LEASE,leaseToken)
                .putExtra(ScreenCaptureService.EXTRA_RESULT,resultCode)
                .putExtra(ScreenCaptureService.EXTRA_DATA,data)
            try {
                startForegroundService(service)
                accepted = true
                if (intent.getBooleanExtra(EXTRA_RESEARCH,false)) moveTaskToBack(true)
                ScreenCaptureService.expireUnclaimedConsent(applicationContext,leaseToken)
            } catch(e: Exception) {
                CaptureStore.setStatus(this,"เปิดการแคปภาพไม่สำเร็จ")
                Toast.makeText(this,"เปิดการแคปภาพไม่สำเร็จ",Toast.LENGTH_SHORT).show()
            }
        } else CaptureStore.setStatus(this,"ยกเลิกสิทธิ์แคปภาพ")
        if (!accepted) releaseConsent()
        closeConsent()
    }
    override fun onDestroy() {
        // If a denied/cancelled dialog closes without a service, never leave
        // the W bubble permanently hidden. A running service restores it later.
        if (isFinishing && !accepted) releaseConsent()
        super.onDestroy()
    }
}

/** A consent-scoped projection session. One VirtualDisplay is reused; its surface is detached between explicit screenshots. */
class ScreenCaptureService : Service() {
    companion object {
        const val EXTRA_RESULT = "projection-result"
        const val EXTRA_DATA = "projection-data"
        private const val CHANNEL = "capture"
        private const val NOTICE_ID = 418
        private const val ACTION_SHOT = "com.wutflow.app.CAPTURE_SHOT"
        private const val ACTION_STOP = "com.wutflow.app.CAPTURE_STOP"
        const val EXTRA_LEASE = "projection-lease"
        private val lease = CaptureLease()
        @Volatile private var sessionReady = false
        @Volatile internal var cleanObservation=false
            private set
        private val cleanExecutor=Executors.newSingleThreadExecutor()
        private var currentPoolService:java.lang.ref.WeakReference<ScreenCaptureService>?=null
        internal fun toggleManualPoolRecording(owner:com.wutflow.app.pool.PoolObserver,record:Boolean,stream:Boolean):Boolean {
            check(Looper.myLooper()==Looper.getMainLooper())
            return currentPoolService?.get()?.changeManualPoolRecording(owner,record,stream)==true
        }
        // Main-thread only: distinguish a requested recorder from a real
        // encoder and from the asynchronous finalization of this exact movie.
        internal fun manualPoolRecordingState(owner:com.wutflow.app.pool.PoolObserver):String? {
            check(Looper.myLooper()==Looper.getMainLooper())
            val service=currentPoolService?.get()?:return null
            if(!sessionReady || service.captureMode!=CaptureMode.POOL || service.poolObserver!==owner)return null
            return when {
                service.manualMovieFinalizing -> "FINALIZING"
                owner.share -> if(service.recording!=null)"RECORDING" else "STARTING"
                else -> "IDLE"
            }
        }
        val active: Boolean get() = sessionReady
        fun requestShot(context: Context, mode: CaptureMode = CaptureMode.NORMAL): Boolean {
            if (!sessionReady || mode==CaptureMode.RESEARCH || mode == CaptureMode.HARVEST || mode == CaptureMode.POOL || mode == CaptureMode.GARDENS || mode==CaptureMode.BLOCK) return false
            if (mode == CaptureMode.TEACH && FloatingOverlayService.liveTeacher() == null) return false
            val token = lease.reserve(mode)
            if (token == null) {
                Toast.makeText(context,"กำลังแคปภาพอยู่",Toast.LENGTH_SHORT).show()
                return true
            }
            FloatingOverlayService.suspendForCapture(context)
            try {
                context.startService(Intent(context,ScreenCaptureService::class.java)
                    .setAction(ACTION_SHOT).putExtra(EXTRA_LEASE,token))
                expireUnclaimedConsent(context.applicationContext,token)
            } catch(e: Exception) {
                releaseConsent(context,token)
                CaptureStore.setStatus(context,"ส่งคำสั่งแคปไม่สำเร็จ")
            }
            return true
        }
        fun stopSession(context: Context) {
            cancelPendingConsent(context)
            CaptureStore.setStatus(context,"หยุดเซสชันแคปภาพแล้ว")
            context.stopService(Intent(context,ScreenCaptureService::class.java))
        }
        val captureInProgress: Boolean get() = lease.inProgress
        fun reserveConsent(mode: CaptureMode = CaptureMode.NORMAL): Long? = if(sessionReady) null else lease.reserve(mode)
        fun isConsentPending(token: Long): Boolean = lease.isPending(token)
        fun releaseConsent(context: Context, token: Long) {
            if (lease.releasePending(token)) FloatingOverlayService.restoreAfterCapture(context)
        }
        fun cancelPendingConsent(context: Context) {
            if (lease.cancelPending()) {
                CaptureStore.setStatus(context,"หยุดขอสิทธิ์แคปภาพแล้ว")
                FloatingOverlayService.restoreAfterCapture(context)
            }
        }
        fun expireUnclaimedConsent(context: Context, token: Long) {
            Handler(Looper.getMainLooper()).postDelayed({
                if (lease.releasePending(token)) {
                    CaptureStore.setStatus(context,"บริการแคปภาพไม่เริ่มทำงาน")
                    FloatingOverlayService.restoreAfterCapture(context)
                }
            },10000L)
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor()
    private var leaseToken = 0L
    private var captureMode = CaptureMode.NORMAL
    private var research:ResearchCapture?=null
    private var runner: HarvestRunner? = null
    private var wbOwner:com.wutflow.app.block.WbRuntime?=null
    private var wbTarget:com.wutflow.app.block.WbCaptureTarget?=null
    private var wbBubble:android.graphics.Rect?=null
    private var wbMovieFinalizing=false
    private var wbMissingWindow=0
    private var wbCleanAfterMs=0L
    private var wbGhostWatchOnly=false
    private var wbRetries=0
    /** Keep only the existing authorized projection. Non-recording Assist
     * can wait outside the game without capturing. A recording may retry
     * only temporary analyzer failures with its original positively verified
     * game/window still intact, existing encoder and no privacy/thermal block. */
    private fun retryWbAssist(message:String):Boolean {
        val owner=wbOwner
        if(captureMode!=CaptureMode.BLOCK||owner==null||
            owner!==FloatingOverlayService.wbRuntime()||cancelled||destroyed||!active||leaseToken==0L||projection==null)return false
        val recordingRetry=owner.canRetryRecordedAnalysis(recording!=null,blockedReason()!=null,wbRetries)
        if(!owner.continuousAssist&&!recordingRetry)return false
        detachReader();main.removeCallbacks(wbTimeout);main.removeCallbacks(wbFrame)
        wbTarget=null;wbBubble=null;wbCleanAfterMs=0L;wbGhostWatchOnly=false;received=true
        wbRetries=(wbRetries+1).coerceAtMost(8)
        if(wbRetries==1)owner.invalidateFrame(message)
        // Restore the existing video surface while the analyzer waits; never
        // restart a lost writer or continue onto a changed game window.
        if(recordingRetry&&!resumeMovie())return true
        main.postDelayed(wbFrame,(350L*wbRetries).coerceAtMost(2000L))
        return true
    }
    private val wbTimeout:Runnable=Runnable {
        if(!received && !cancelled){
            val message=if(blankFrames>0)"WB • ภาพดำหรือว่าง • รอภาพใหม่" else "WB • ไม่พบภาพใหม่ • รออ่านอีกครั้ง"
            if(!retryWbAssist(message))fail(message)
        }
    }
    private val wbFrame:Runnable=object:Runnable {
        override fun run(){
            if(cancelled || destroyed)return
            val owner=wbOwner
            if(owner==null || owner!==FloatingOverlayService.wbRuntime()){fail("WB หยุดแล้ว");return}
            val target=owner.target()
            if(target==null){
                if(retryWbAssist("WB • รอกลับเข้าเกม • ช่วยวางยังเปิดอยู่"))return
                // Immediately after explicit Auto + projection consent the
                // old consent Activity may still be closing. No gesture
                // permit exists yet. Briefly await the exact game; never
                // recover an already armed Auto when its window is lost.
                val awaiting=owner.awaitingAutoStart
                owner.autoCaptureWait("foreground_unavailable")
                if(!awaiting)owner.invalidateFrame("ยังยืนยันเกมด้านหน้าไม่ได้")
                if(++wbMissingWindow>=(if(awaiting)20 else 8)){fail("WB • เกมไม่อยู่ด้านหน้าหรือมีหน้าต่างอื่นทับ");return}
                main.postDelayed(this,350);return
            }
            wbMissingWindow=0
            if(wbTarget?.geometry?.let{it!=target.geometry}==true){
                val prev=wbTarget?.geometry
                if(owner.continuousAssist && prev!=null && prev.screenWidth==target.geometry.screenWidth&&prev.screenHeight==target.geometry.screenHeight&&prev.rotation==target.geometry.rotation){
                    if(retryWbAssist("WB • พื้นที่เกมเปลี่ยน • ตรวจใหม่"))return
                }
                fail("WB • ขนาด ทิศ หรือพื้นที่เกมเปลี่ยน • อนุญาตใหม่");return
            }
            if(!owner.captureReady()){owner.autoCaptureWait("capture_not_ready");main.postDelayed(this,350);return}
            blockedReason()?.let{if(!retryWbAssist(it))fail(it);return}
            // On legacy projection keep the ghost visible for a lightweight
            // motion-only sample; no composited frame reaches perception.
            // Clean-window vision needs no hide/fence. All real analyzer
            // captures retain the original compositor fence.
            wbGhostWatchOnly=!ownsCleanObservation&&owner.canWatchGhost()
            val clean=if(ownsCleanObservation||wbGhostWatchOnly)0L else FloatingOverlayService.wbPrepareCleanCapture(owner)
            if(clean==null){if(!retryWbAssist("WB • ปิดเงาก่อนอ่านภาพไม่ได้ • รออ่านใหม่"))fail("WB • ปิดเงาก่อนอ่านภาพไม่ได้");return}
            if(clean>0L){wbCleanAfterMs=clean;main.postDelayed(this,110);return}
            if(android.os.SystemClock.elapsedRealtime()<wbCleanAfterMs){main.postDelayed(this,20);return}
            val bubble=FloatingOverlayService.bubbleBounds()
            if(bubble==null){owner.autoCaptureWait("bubble_unavailable");main.postDelayed(this,350);return}
            received=false;blankFrames=0;wbTarget=target;wbBubble=android.graphics.Rect(bubble)
            main.postDelayed(wbTimeout,3500)
            beginFrame()
        }
    }
    private var wgOwner:com.wutflow.app.gardens.WgRuntime?=null
    private var wgCaptureEpoch=0L
    private val wgTimeout=Runnable { if(!received && !cancelled) fail("WG • ไม่พบภาพใหม่") }
    private val wgFrame=object:Runnable {
        override fun run() {
            if(cancelled || destroyed)return
            val owner=wgOwner
            if(owner==null || owner!==FloatingOverlayService.wgRuntime()){fail("WG หยุดแล้ว");return}
            if(!owner.captureReady()){main.postDelayed(this,300);return}
            received=false
            blankFrames=0
            wgCaptureEpoch=HarvestAccess.wgGeneration()
            main.postDelayed(wgTimeout,3500)
            beginFrame()
        }
    }
    private var poolObserver: com.wutflow.app.pool.PoolObserver?=null
    // Shared WP capture runs on the projection clock, not the detector's
    // retry policy. Bound outstanding bitmaps even on a slow encoder.
    private var poolPending=0
    private var poolDue=0L
    private val poolRecovery=com.wutflow.app.pool.PoolFrameRecovery()
    private val poolTimeout=Runnable {
        if (FloatingOverlayService.poolVisionPaused()) {
            received=true
            resumePoolWhenReady()
        } else if(poolObserver?.let { it.lab==null && it.drill==null && it===FloatingOverlayService.poolObserver() }==true &&
            !cancelled && !destroyed && display!=null) {
            // Reuse the authorized projection and recreate only its reader.
            // The movie, if present, keeps its encoder surface between attempts.
            retryPassivePoolFrame()
        } else fail("ไม่พบเฟรมใหม่ • หยุดสังเกต")
    }
    private fun retryPassivePoolFrame() {
        received=true
        main.removeCallbacks(poolRefresh)
        detachReader()
        if(recording==null || resumeMovie())main.postDelayed(poolFrame,poolRecovery.retryDelay())
    }
    private fun resumePoolWhenReady() { main.postDelayed(poolFrame,250) }
    private val poolRefresh=Runnable {
        if (!cancelled && !destroyed && !received && poolObserver!=null && !FloatingOverlayService.poolVisionPaused()) {
            val r=reader
            if (r!=null) runCatching {
                display?.surface=null
                display?.surface=r.surface
            }.onFailure {
                // Passive timeout will rebuild only the reader if this
                // compositor reconnection fails; keep the existing session.
                if(poolObserver?.let { it.lab==null && it.drill==null }!=true)
                    fail("เชื่อมภาพ WP ไม่สำเร็จ")
            }
        }
    }
    private val poolFrame=object : Runnable {
        override fun run() {
            if (cancelled || destroyed) return
            if (poolObserver==null || poolObserver!==FloatingOverlayService.poolObserver()) {
                fail("หยุดสังเกตแล้ว")
                return
            }
            if (FloatingOverlayService.poolVisionPaused()) {
                if(poolObserver?.share==true && recording!=null && reader!=null) {
                    detachReader()
                    if(!resumeMovie())return
                }
                main.postDelayed(this,250)
                return
            }
            received=false
            blankFrames=0
            main.postDelayed(poolTimeout,4000)
            // Hold one virtual display and reader. Reconnect the surface only
            // if the compositor stopped delivering frames on a still screen.
            if (reader==null) beginFrame() else {
                main.postDelayed(poolRefresh,90)
                reader?.let(::captureFrame)
            }
        }
    }
    private var teacher: LiveTeacher? = null
    private var teachSequence = 0L
    private var liveRequest: HarvestRequest? = null
    private var endStatus: String? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recording: CaptureMovie? = null
    private var poolMovieFinalizing=false
    private var manualMovieFinalizing=false
    private var wgMovieFinalizing=false
    private val movieGuard = object : Runnable {
        override fun run() {
            if (recording == null || cancelled) return
            if(recording is com.wutflow.app.pool.WpShotRecorder &&
                com.wutflow.app.pool.PoolPowerAccess.researchForeground()!=true) {
                (recording as? com.wutflow.app.pool.WpShotRecorder)?.invalidate()
                fail("หยุดส่งช็อต • ออกจากเกม WP");return
            }
            val ownerValid=recordingOwnerValid()
            if (!ownerValid || realMetrics().let { it.widthPixels != sourceWidth || it.heightPixels != sourceHeight }) {
                if(captureMode==CaptureMode.BLOCK)(recording as? GameRecording)?.discard()
                fail("หยุดอัดวิดีโอ • เกมไม่อยู่ด้านหน้าหรือขนาดจอเปลี่ยน")
                return
            }
            main.postDelayed(this, 300)
        }
    }
    private var reader: ImageReader? = null
    private var received = false
    private var blankFrames = 0
    private var lastLiveStamp = 0L
    @Volatile private var cancelled = false
    private var destroyed = false
    private var writing = false
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    private var receiverRegistered = false
    private var width = 0
    private var height = 0
    private var dpi = 0
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var cleanTicket=0L
    private var cleanNextAt=0L
    private var cleanFailures=0
    private var ownsCleanObservation=false
    private val screenOff = object: BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            fail("หยุดแคปภาพ: หน้าจอล็อก")
        }
    }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            fail("หยุดแคปภาพ: ถอนสิทธิ์")
        }
        override fun onCapturedContentResize(width: Int, height: Int) {
            // Do not start another virtual display on a single-use token.
            // A changed orientation while capturing is deliberately cancelled.
            // Some OEMs report app-content bounds excluding system insets
            // rather than display pixels. Reject orientation flips here and
            // actual display-size changes in captureFrame.
            if (leaseToken != 0L && reader != null && this@ScreenCaptureService.width > 0 && width > 0 && height > 0 &&
                ((width > height) != (this@ScreenCaptureService.width > this@ScreenCaptureService.height))) {
                shotFailed("หน้าจอหมุนระหว่างแคป กรุณาลองใหม่")
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(intent?.action == ACTION_STOP) {
            fail("หยุดเซสชันแคปภาพแล้ว")
            return START_NOT_STICKY
        }
        if (leaseToken != 0L) return START_NOT_STICKY
        val token = intent?.getLongExtra(EXTRA_LEASE,0L) ?: 0L
        val mode = lease.claimMode(token) ?: run {
            if(!sessionReady) stopSelf()
            return START_NOT_STICKY
        }
        leaseToken = token
        captureMode = mode
        if (mode==CaptureMode.BLOCK) {
            wbOwner=FloatingOverlayService.wbRuntime()
            if(wbOwner==null || Game.selected(this)!=Game.BLOCK){fail("WB หยุดแล้ว");return START_NOT_STICKY}
        }
        if (mode==CaptureMode.GARDENS) {
            wgOwner=FloatingOverlayService.wgRuntime()
            if(wgOwner==null){fail("WG หยุดแล้ว");return START_NOT_STICKY}
        }
        if (mode==CaptureMode.POOL) {
            poolObserver=FloatingOverlayService.poolObserver()
            if (poolObserver==null) {
                fail("ยกเลิกการสังเกตแล้ว")
                return START_NOT_STICKY
            }
        }
        if (mode == CaptureMode.TEACH) {
            teacher = FloatingOverlayService.liveTeacher()
            if (teacher == null) {
                fail("ยกเลิกการสอนสดแล้ว")
                return START_NOT_STICKY
            }
        }
        if (mode == CaptureMode.HARVEST) {
            liveRequest = FloatingOverlayService.harvestRequest()
            if (liveRequest == null) {
                fail("ยกเลิกการตรวจแปลงแล้ว")
                return START_NOT_STICKY
            }
        }
        received = false
        blankFrames = 0
        writing = false
        if(intent?.action != ACTION_SHOT) {
            val readOnly=when(mode) {
                CaptureMode.POOL -> poolObserver?.let{it.lab==null && it.drill==null && !it.autoShotUpload}==true
                CaptureMode.GARDENS -> wgOwner?.observeOnly==true
                CaptureMode.BLOCK -> wbOwner?.cleanObservationEligible==true
                CaptureMode.HARVEST -> liveRequest?.mode==HarvestMode.SCAN
                else -> false
            }
            ownsCleanObservation=CleanWindowPolicy.eligible(Build.VERSION.SDK_INT,
                getSharedPreferences("MainActivity",Context.MODE_PRIVATE).getBoolean(CleanWindowPolicy.PREFERENCE,false),
                mode,readOnly)
            cleanObservation=ownsCleanObservation
            wbOwner?.captureSource(ownsCleanObservation)
            wgOwner?.captureSource(ownsCleanObservation)
            if(ownsCleanObservation){
                CaptureStore.setStatus(this,"อ่านภาพจากหน้าต่างเกม • เล็งและควบคุมด้วยตนเอง")
                liveRequest?.trace?.event("capture_source",null,org.json.JSONObject().put("source","ANDROID_WINDOW_SCREENSHOT"))
            }
        }
        try {
            if (intent?.action == ACTION_SHOT) {
                if (!sessionReady || display == null || cancelled) {
                    fail("หมดเซสชันแคปภาพ กรุณาอนุญาตใหม่")
                    return START_NOT_STICKY
                }
                if (mode == CaptureMode.TEACH) {
                    createNotification()
                    beginTeaching()
                } else scheduleShot(120L)
                return START_NOT_STICKY
            }
            createNotification()
            blockedReason()?.let { fail(it); return START_NOT_STICKY }
            if (!receiverRegistered) {
                val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
                if(Build.VERSION.SDK_INT >= 33) registerReceiver(screenOff,filter,Context.RECEIVER_NOT_EXPORTED)
                else @Suppress("DEPRECATION") registerReceiver(screenOff,filter)
                receiverRegistered = true
            }
            if(Build.VERSION.SDK_INT >= 29) {
                val power = requireNotNull(getSystemService(PowerManager::class.java))
                val listener = PowerManager.OnThermalStatusChangedListener { status ->
                    if(status >= PowerManager.THERMAL_STATUS_SEVERE) main.post { fail("เครื่องร้อนเกินไป หยุดเซสชันแคปภาพ") }
                }
                power.addThermalStatusListener(listener)
                thermalListener = listener
            }
            val result = intent?.getIntExtra(EXTRA_RESULT,Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
            val data = if(Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA,Intent::class.java)
                else @Suppress("DEPRECATION") intent?.getParcelableExtra<Intent>(EXTRA_DATA)
            if(result != Activity.RESULT_OK || data == null) { fail("ไม่พบสิทธิ์แคปภาพ"); return START_NOT_STICKY }
            projection = requireNotNull(getSystemService(MediaProjectionManager::class.java)).getMediaProjection(result,data)
            projection?.registerCallback(callback,main)
            metrics()
            // Android 14+ allows only one VirtualDisplay per projection. The
            // surface can be detached while idle and resized/replaced per shot.
            display = projection?.createVirtualDisplay("WutFlow capture session",width,height,dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,null,null)
            check(display != null)
            sessionReady = true
            if(mode==CaptureMode.POOL)currentPoolService=java.lang.ref.WeakReference(this)
            if (mode==CaptureMode.RESEARCH) {
                check(Game.selected(this)==Game.POOL && !ResearchCapture.finalizing)
                val request=requireNotNull(ResearchCapture.pending)
                ResearchCapture.pending=null
                val owner=ResearchCapture(applicationContext,width,height,request,::fail)
                research=owner
                owner.start()
                display?.surface=owner.surface
            } else if(mode==CaptureMode.BLOCK) {
                FloatingOverlayService.restoreAfterCapture(this)
                main.postDelayed(wbFrame,500)
            } else if(mode==CaptureMode.GARDENS) {
                FloatingOverlayService.restoreAfterCapture(this)
                main.postDelayed(wgFrame,500)
            } else if (mode==CaptureMode.POOL) {
                FloatingOverlayService.restoreAfterCapture(this)
                main.postDelayed(poolFrame,200)
            } else if (mode == CaptureMode.TEACH) beginTeaching()
            else if (mode == CaptureMode.HARVEST) {
                val request = requireNotNull(liveRequest)
                val live = HarvestRunner(applicationContext,request, {
                    received = false
                    blankFrames = 0
                    beginFrame()
                }, ::fail)
                runner = live
                FloatingOverlayService.restoreAfterCapture(this)
                live.start()
            } else scheduleShot(650L)
        } catch(e: Exception) { fail("เปิดการแคปภาพไม่สำเร็จ") }
        return START_NOT_STICKY
    }
    private fun beginTeaching() {
        val owner = requireNotNull(teacher)
        owner.bind {
            val sequence = ++teachSequence
            fun current() = !cancelled && sequence == teachSequence && owner.awaitingFrame &&
                owner === FloatingOverlayService.liveTeacher()
            // Wait for the transparent shield to replace the controls on the compositor.
            main.postDelayed({
                if (current()) {
                    received = false
                    blankFrames = 0
                    beginFrame()
                }
            },240L)
            main.postDelayed({
                if (current()) fail("อ่านหน้าจอไม่ได้ • กลับแผง W แล้ว")
            },5500L)
        }
        FloatingOverlayService.restoreAfterCapture(this)
    }

    private fun scheduleShot(delay: Long) {
        CaptureStore.setStatus(this,if (captureMode == CaptureMode.DEBUG) "กำลังแคปภาพ Debug…" else "กำลังแคปภาพ…")
        FloatingOverlayService.suspendForCapture(this)
        val token = leaseToken
        main.postDelayed({
            if (cancelled || leaseToken != token) return@postDelayed
            blockedReason()?.let { fail(it); return@postDelayed }
            if (captureMode == CaptureMode.DEBUG) {
                if (!FloatingOverlayService.showForDebugCapture(this)) {
                    shotFailed("แสดงหน้าต่าง Debug ไม่สำเร็จ ไม่บันทึกภาพ")
                    return@postDelayed
                }
                main.postDelayed({ if (leaseToken == token) beginFrame() },650)
            } else beginFrame()
        },delay)
        main.postDelayed({ if(leaseToken == token && !received)
            shotFailed(if (blankFrames > 0) "ภาพว่างหรือมืดมาก ไม่บันทึกภาพ; ตรวจสิทธิ์และลองใหม่"
                else "แคปภาพไม่สำเร็จหรือหน้าจอไม่ได้อนุญาต") },6500)
    }
    private fun blockedReason(): String? {
        val power = getSystemService(PowerManager::class.java) ?: return "ไม่พบระบบจัดการพลังงาน"
        val keyguard = getSystemService(KeyguardManager::class.java) ?: return "ไม่พบสถานะหน้าจอ"
        if(!power.isInteractive || keyguard.isKeyguardLocked) return "หน้าจอล็อก ไม่แคปภาพ"
        if(Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)
            return "เครื่องร้อนเกินไป หยุดแคปภาพ"
        return null
    }
    private fun realMetrics(): DisplayMetrics {
        val manager = requireNotNull(getSystemService(WindowManager::class.java))
        val d = DisplayMetrics()
        @Suppress("DEPRECATION")
        manager.defaultDisplay.getRealMetrics(d)
        return d
    }
    private fun metrics() {
        val d = realMetrics()
        sourceWidth = d.widthPixels
        sourceHeight = d.heightPixels
        val limit = when (captureMode) {
            CaptureMode.RESEARCH -> 960.0
            CaptureMode.HARVEST -> if(liveRequest?.mode==HarvestMode.SCAN)640.0 else 1024.0
            CaptureMode.POOL, CaptureMode.TEACH, CaptureMode.GARDENS, CaptureMode.BLOCK -> 1024.0
            else -> 2560.0
        }
        val ratio = min(1.0,limit/max(d.widthPixels,d.heightPixels))
        width = (d.widthPixels*ratio).roundToInt().coerceAtLeast(1)
        height = (d.heightPixels*ratio).roundToInt().coerceAtLeast(1)
        if (captureMode==CaptureMode.RESEARCH && height>width) {
            val portraitWidth=width
            width=height
            height=portraitWidth
        }
        if (captureMode==CaptureMode.RESEARCH || liveRequest?.record == true || captureMode==CaptureMode.POOL ||
            captureMode==CaptureMode.GARDENS && wgOwner?.record==true || captureMode==CaptureMode.BLOCK && wbOwner?.record==true) {
            // H.264 encoders on cloud Android commonly require macroblock alignment.
            width = (width / 16).coerceAtLeast(1) * 16
            height = (height / 16).coerceAtLeast(1) * 16
        }
        dpi = d.densityDpi
    }
    private fun debugReady(): Boolean = captureMode != CaptureMode.DEBUG ||
        FloatingOverlayService.isDebugCaptureReady(this)
    private fun beginFrame() {
        if(cancelled || !active || leaseToken == 0L) return
        blockedReason()?.let { if(!retryWbAssist(it))fail(it); return }
        if (!debugReady()) {
            shotFailed("หน้าต่างและกรอบ Debug ยังไม่พร้อม ไม่บันทึกภาพ")
            return
        }
        try {
            if(ownsCleanObservation && realMetrics().let{it.widthPixels!=sourceWidth || it.heightPixels!=sourceHeight}){
                fail("ภาพเกมล้วน • ขนาดจอเปลี่ยน กรุณาเริ่มใหม่");return
            }
            metrics()
            if(ownsCleanObservation && Build.VERSION.SDK_INT>=34){
                beginCleanWindowFrame()
                return
            }
            val r = ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2)
            reader = r
            r.setOnImageAvailableListener({ captureFrame(it) },main)
            val d = requireNotNull(display)
            if (recording == null) d.resize(width,height,dpi)
            d.surface = r.surface
        } catch(e: Exception) { fail("เชื่อมจอแคปภาพไม่สำเร็จ") }
    }
    private fun captureFrame(source: ImageReader) {
        if(received || cancelled || source !== reader || leaseToken == 0L) { runCatching { source.acquireLatestImage()?.close() }; return }
        blockedReason()?.let { if(!retryWbAssist(it))fail(it); return }
        if (!debugReady()) { shotFailed("หน้าต่าง Debug หายระหว่างแคป ไม่บันทึกภาพ"); return }
        val metrics = runCatching { realMetrics() }.getOrNull()
        if (metrics == null || sourceWidth != metrics.widthPixels || sourceHeight != metrics.heightPixels) {
            shotFailed("ขนาดหน้าจอเปลี่ยนระหว่างแคป กรุณาลองใหม่"); return
        }
        val image = try { source.acquireLatestImage() } catch(e: Exception) { null } ?: return
        if(captureMode==CaptureMode.BLOCK){
            if(wbCleanAfterMs>0L){
                val captureAt=com.wutflow.app.block.control.WbAndroidControlClock.captureElapsedMs(image.timestamp/1_000_000L)
                if(captureAt==null||captureAt<wbCleanAfterMs){image.close();return}
                wbCleanAfterMs=0L
            }
            if(wbTarget==null || wbOwner?.target()!=wbTarget || image.timestamp<=0L){
                image.close();if(!retryWbAssist("WB • หน้าต่างเกมหรือเวลาภาพเปลี่ยน • รออ่านใหม่"))fail("WB • หน้าต่างเกมหรือเวลาภาพเปลี่ยนระหว่างจับภาพ");return
            }
            if(wbBubble!=FloatingOverlayService.bubbleBounds()){
                image.close();detachReader();main.removeCallbacks(wbTimeout)
                if(recording!=null)(recording as? GameRecording)?.discard()
                if(recording!=null)fail("WB • ปุ่มลอยย้ายระหว่างอัดคลิป")
                else main.postDelayed(wbFrame,350)
                return
            }
        }
        var bitmap: Bitmap? = null
        var readFailed = false
        var blank=false
        try {
            if ((captureMode == CaptureMode.HARVEST || captureMode == CaptureMode.TEACH || captureMode==CaptureMode.POOL || captureMode==CaptureMode.GARDENS || captureMode==CaptureMode.BLOCK) && image.timestamp > 0) {
                if (image.timestamp <= lastLiveStamp) return
                lastLiveStamp = image.timestamp
            }
            val plane = image.planes[0]
            plane.buffer.rewind()
            if (!FrameSample.visibleRgba(plane.buffer,width,height,plane.rowStride,plane.pixelStride)) {
                blankFrames++
                if (captureMode!=CaptureMode.POOL || poolObserver?.share!=true) return
                blank=true
            }
            val paddedWidth = plane.rowStride / plane.pixelStride
            check(paddedWidth >= width)
            val padded = Bitmap.createBitmap(paddedWidth,height,Bitmap.Config.ARGB_8888)
            try {
                plane.buffer.rewind()
                val needed = padded.byteCount
                if(plane.buffer.remaining() >= needed) padded.copyPixelsFromBuffer(plane.buffer)
                else {
                    val bytes = java.nio.ByteBuffer.allocate(needed)
                    bytes.put(plane.buffer)
                    bytes.rewind()
                    padded.copyPixelsFromBuffer(bytes)
                }
                bitmap = Bitmap.createBitmap(padded,0,0,width,height)
            } finally { if(bitmap !== padded) padded.recycle() }
        } catch(e: Exception) { readFailed = true }
        catch(e: OutOfMemoryError) { readFailed = true }
        finally { runCatching { image.close() } }
        if (readFailed) { bitmap?.recycle(); shotFailed("อ่านภาพไม่สำเร็จหรือหน่วยความจำไม่พอ"); return }
        val frame = bitmap ?: return
        dispatchFrame(frame,blank)
    }

    /** A single bounded request with no fallback to the composited frame.
     * Existing MediaProjection still owns optional video; clean snapshots do
     * not switch or create a second VirtualDisplay. */
    @androidx.annotation.RequiresApi(34)
    private fun beginCleanWindowFrame() {
        val ticket=++cleanTicket
        val game=Game.selected(this)
        fun service()=if(game==Game.POOL)com.wutflow.app.pool.PoolPowerAccess.windowCaptureService()
            else HarvestAccess.windowCaptureService()
        fun generation()=if(game==Game.POOL)com.wutflow.app.pool.PoolPowerAccess.captureGeneration()
            else if(game==Game.BLOCK)wbOwner?.target()?.generation?:-1L else HarvestAccess.wgGeneration()
        fun current()=!cancelled && !destroyed && ownsCleanObservation && active &&
            leaseToken!=0L && cleanTicket==ticket && !received && Game.selected(this)==game
        fun reject(message:String){
            if(!current())return
            if(++cleanFailures>=5){fail("ภาพเกมล้วน • $message • ตรวจสิทธิ์หรือปิดโหมดนี้แล้วเริ่มใหม่");return}
            when(captureMode){
                CaptureMode.BLOCK -> {
                    main.removeCallbacks(wbTimeout)
                    received=true
                    main.postDelayed(wbFrame,400L)
                }
                CaptureMode.GARDENS -> {
                    main.removeCallbacks(wgTimeout)
                    received=true
                    main.postDelayed(wgFrame,400L)
                }
                CaptureMode.POOL -> {
                    main.removeCallbacks(poolTimeout)
                    received=true
                    main.postDelayed(poolFrame,400L)
                }
                else -> beginCleanWindowFrame()
            }
        }
        val delay=(cleanNextAt-android.os.SystemClock.uptimeMillis()).coerceAtLeast(0L)
        main.postDelayed({
            if(!current())return@postDelayed
            blockedReason()?.let{fail(it);return@postDelayed}
            if(captureMode==CaptureMode.POOL && FloatingOverlayService.poolVisionPaused() ||
                captureMode==CaptureMode.GARDENS && wgOwner?.captureReady()!=true ||
                captureMode==CaptureMode.BLOCK && wbOwner?.captureReady()!=true ||
                captureMode==CaptureMode.HARVEST && !HarvestAccess.foreground()){
                // Do not keep stale observations or capture while controls are open.
                reject("กลับเข้าเกมและเริ่มใหม่");return@postDelayed
            }
            cleanNextAt=android.os.SystemClock.uptimeMillis()+CleanWindowPolicy.INTERVAL_MS
            val access=service()
            val target=access?.let{CleanWindowCapture.target(it,game,generation())}
            if(access==null || target==null || target.geometry.screenW!=sourceWidth ||
                target.geometry.screenH!=sourceHeight){
                reject("ไม่พบหน้าต่างเกมที่ยืนยัน");return@postDelayed
            }
            try {
                CleanWindowCapture.request(access,target,width,height,cleanExecutor){sample,error->
                    Handler(Looper.getMainLooper()).post {
                        if(!current()){sample?.bitmap?.recycle();return@post}
                        blockedReason()?.let{sample?.bitmap?.recycle();fail(it);return@post}
                        if(sample==null){reject(error?:"ไม่ได้ภาพใหม่");return@post}
                        val valid=service()===access && CleanWindowCapture.target(access,game,generation())==target &&
                            android.os.SystemClock.uptimeMillis()-sample.capturedUptime in 0..CleanWindowPolicy.MAX_AGE_MS &&
                            realMetrics().let{it.widthPixels==sourceWidth && it.heightPixels==sourceHeight} &&
                            (captureMode!=CaptureMode.POOL || !FloatingOverlayService.poolVisionPaused()) &&
                            (captureMode!=CaptureMode.GARDENS || wgOwner?.captureReady()==true) &&
                            (captureMode!=CaptureMode.BLOCK || wbOwner?.target()==wbTarget && wbBubble==FloatingOverlayService.bubbleBounds() && wbOwner?.captureReady()==true)
                        val stamp=android.os.SystemClock.elapsedRealtime()-
                            (android.os.SystemClock.uptimeMillis()-sample.capturedUptime)
                        if(!valid || stamp*1_000_000L<=lastLiveStamp){
                            sample.bitmap.recycle();reject("หน้าต่างหรือเวลาภาพเปลี่ยน");return@post
                        }
                        cleanFailures=0
                        lastLiveStamp=stamp*1_000_000L
                        dispatchFrame(sample.bitmap,false)
                    }
                }
            }catch(_:RuntimeException){reject("สิทธิ์ภาพหน้าต่างไม่พร้อม")}
        },delay)
    }

    private fun dispatchFrame(frame:Bitmap,blank:Boolean) {
        if(cancelled) { frame.recycle(); return }
        received = true
        if (!ownsCleanObservation && (captureMode!=CaptureMode.POOL || poolObserver?.share==true)) detachReader()
        if(captureMode==CaptureMode.BLOCK) {
            main.removeCallbacks(wbTimeout)
            val owner=wbOwner
            val target=wbTarget
            val watchOnly=wbGhostWatchOnly;wbGhostWatchOnly=false
            val stamp=lastLiveStamp/1_000_000
            fun again(delay:Long){if(!cancelled && !destroyed && owner===wbOwner)main.postDelayed(wbFrame,delay)}
            if(owner==null || owner!==FloatingOverlayService.wbRuntime() || target==null){
                frame.recycle();fail("WB หยุดแล้ว")
            }else if(!owner.matches(target,stamp,sourceWidth,sourceHeight)){
                frame.recycle()
                owner.invalidateFrame("ภาพหมดอายุหรือเจ้าของหน้าต่างเปลี่ยน")
                if(recording!=null){(recording as? GameRecording)?.discard();fail("WB • หยุดคลิปที่ไม่ยืนยัน")}
                else again(500L)
            }else{
                val firstMovie=owner.record && recording==null
                if(owner.record && (!owner.prepareRecording(target,stamp,sourceWidth,sourceHeight) || !resumeMovie())){
                    frame.recycle();(recording as? GameRecording)?.discard();fail("WB • ไม่สามารถยืนยันคลิปเกมเต็มจอ")
                }else if(firstMovie){frame.recycle();again(400L)}
                else {
                    wbRetries=0
                    if(watchOnly)owner.receiveGhostWatch(frame,stamp,sourceWidth,sourceHeight,target,::again)
                    else owner.receive(frame,stamp,sourceWidth,sourceHeight,target,::again)
                }
            }
            return
        }
        if(captureMode==CaptureMode.GARDENS) {
            main.removeCallbacks(wgTimeout)
            val owner=wgOwner
            if(owner==null || owner!==FloatingOverlayService.wgRuntime()){frame.recycle();fail("WG หยุดแล้ว")}
            else {
                // Starting the H.264 encoder may take longer than a captured frame's validity.
                // Do not submit the pre-encoder frame; start the recorder once and acquire a fresh one.
                val firstMovie=owner.record && recording==null
                if(owner.record && !resumeMovie())frame.recycle()
                else if(firstMovie){
                    frame.recycle();owner.recordingWarmup()
                    if(!cancelled && !destroyed && owner===wgOwner)main.postDelayed(wgFrame,300)
                }else owner.receive(frame,lastLiveStamp/1_000_000,sourceWidth,sourceHeight,wgCaptureEpoch) {
                    if(!cancelled && !destroyed && owner===wgOwner)main.postDelayed(wgFrame,300)
                }
            }
            return
        }
        if (captureMode==CaptureMode.POOL) {
            poolRecovery.recovered()
            main.removeCallbacks(poolRefresh)
            main.removeCallbacks(poolTimeout)
            val observer=poolObserver
            if (observer==null || observer!==FloatingOverlayService.poolObserver()) {
                frame.recycle()
                fail("หยุดสังเกตแล้ว")
            } else if (FloatingOverlayService.poolVisionPaused()) {
                frame.recycle()
                if(observer.share && recording!=null && !resumeMovie())return
                main.postDelayed(poolFrame,250)
            } else {
                if(observer.share && !resumeMovie()) { frame.recycle();return }
                val stamp=if (lastLiveStamp>0) lastLiveStamp/1_000_000 else android.os.SystemClock.elapsedRealtime()
                val warm=Build.VERSION.SDK_INT>=29 &&
                    (getSystemService(PowerManager::class.java)?.currentThermalStatus ?: 0)>=PowerManager.THERMAL_STATUS_MODERATE
                // A live assist turn must see the newest processed table.
                // Remember which frame owns the timer even across cancellation.
                val capacity=if (observer.assist?.blocksShot==true) 1 else observer.cadence.capacity
                val waitForResult=poolPending+1>=capacity
                val recordingFrame=observer.share
                if (recordingFrame) {
                    poolPending++
                    poolDue=android.os.SystemClock.uptimeMillis()+observer.cadence.recordDelay(warm,poolPending)
                    if (!waitForResult) main.postAtTime(poolFrame,poolDue)
                }
                observer.receive(frame,stamp,blank,sourceWidth,sourceHeight,cleanWindow=ownsCleanObservation) { delay ->
                    if (!cancelled && !destroyed && observer===poolObserver) {
                        if (delay<0) fail(observer.failure ?: "บันทึกภาพ WP ไม่สำเร็จ")
                        else if (recordingFrame) {
                            // Only the transition out of backpressure needs
                            // to resume capture. Never queue two timers.
                            poolPending--
                            if (waitForResult) main.postAtTime(poolFrame,poolDue)
                        } else main.postDelayed(poolFrame,if (warm) delay*3 else delay)
                    }
                }
            }
            return
        }
        if (captureMode == CaptureMode.TEACH) {
            val owner = teacher
            if (owner != null && owner === FloatingOverlayService.liveTeacher() && owner.awaitingFrame)
                owner.receive(frame,sourceWidth,sourceHeight)
            else frame.recycle()
            return
        }
        if (captureMode == CaptureMode.HARVEST) {
            if (liveRequest?.record == true && !resumeMovie()) {
                frame.recycle()
                return
            }
            // Reference crops stay in the private farm store. Full frames never enter the gallery pipeline.
            val live = runner
            if (live != null) live.receive(frame, sourceWidth, sourceHeight,cleanWindow=ownsCleanObservation) else frame.recycle()
            return
        }
        writing = true
        val mode = captureMode
        val dimensions = "${width}×${height}"
        writer.execute {
            val store = CaptureStore(this)
            var prepared: java.io.File? = null
            var published: java.io.File? = null
            val error = runCatching {
                if(!cancelled && blockedReason() == null) {
                    prepared = store.prepareCapture(frame,mode)
                    val p = requireNotNull(prepared)
                    if(!cancelled && blockedReason() == null) published = store.publishCapture(p)
                }
            }.exceptionOrNull()
            frame.recycle()
            prepared?.let { store.discardPreparedCapture(it) }
            main.post {
                writing = false
                if(cancelled || blockedReason() != null) {
                    published?.let { store.deleteCapture(it) }
                    if (!cancelled) fail(blockedReason() ?: "หยุดแคปภาพ")
                    else if(!destroyed) stopSelf()
                    return@post
                }
                val message = when {
                    error != null -> error.message ?: "บันทึกภาพไม่สำเร็จ"
                    published == null -> "ยกเลิกการบันทึกภาพ"
                    else -> (if(mode == CaptureMode.DEBUG) "แคป Debug แล้ว (ไม่ใช้วิเคราะห์) " else "แคปภาพแล้ว ") +
                        dimensions + " • คลัง WutFlow"
                }
                CaptureStore.setStatus(this,message)
                Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
                finishShot()
            }
        }
    }
    // One projection and one virtual display. Swap its output back to the
    // encoder between sampled AI frames so the actual visible overlays and
    // movements appear in the video without contaminating the model input.
    /** All game sessions use this one recorder and VirtualDisplay; only
     * owner validity and report payload differ by game. */
    private fun recordingOwnerValid():Boolean=when(captureMode) {
        CaptureMode.POOL -> poolObserver?.let { it.share && it===FloatingOverlayService.poolObserver() }==true
        CaptureMode.GARDENS -> wgOwner?.let { it.record && it===FloatingOverlayService.wgRuntime() && (HarvestAccess.wgForeground() || FloatingOverlayService.wgPaused() && HarvestAccess.ownWindow()) }==true
        CaptureMode.BLOCK -> wbOwner?.let{it===FloatingOverlayService.wbRuntime() && it.recordingSafe()}==true
        CaptureMode.HARVEST -> liveRequest?.let { it===FloatingOverlayService.harvestRequest() && HarvestAccess.foreground() }==true
        else -> false
    }
    private fun resumeMovie(): Boolean {
        if(!recordingOwnerValid()) {
            fail("หยุดอัดวิดีโอ • เซสชันเกมไม่ทำงานแล้ว")
            return false
        }
        if(captureMode==CaptureMode.POOL && poolObserver?.autoShotUpload==true &&
            com.wutflow.app.pool.PoolPowerAccess.researchForeground()!=true) {
            (recording as? com.wutflow.app.pool.WpShotRecorder)?.invalidate()
            fail("หยุดส่งช็อต • ไม่พบเกม WP ด้านหน้า");return false
        }
        return try {
            val movie = recording ?: (if(captureMode==CaptureMode.POOL && poolObserver?.autoShotUpload==true)
                com.wutflow.app.pool.WpShotRecorder(applicationContext,width,height)
                else GameRecording(applicationContext,width,height,poolPrivacy=captureMode==CaptureMode.POOL)).also { video ->
                video.start { main.post { if (recording === video) fail("หยุดอัดวิดีโอ • ตรวจพื้นที่ว่าง") } }
                recording = video
                if(video is com.wutflow.app.pool.WpShotRecorder)poolObserver?.shotRecorder(video)
                when(captureMode) {
                    CaptureMode.HARVEST -> liveRequest?.trace?.recordingStarted()
                    CaptureMode.POOL -> poolObserver?.recordingStarted(android.os.SystemClock.elapsedRealtime(),System.currentTimeMillis(),width,height)
                    CaptureMode.GARDENS -> wgOwner?.recordingStarted()
                    CaptureMode.BLOCK -> wbOwner?.recordingStarted()
                    else -> Unit
                }
                main.post(movieGuard)
            }
            requireNotNull(display).surface = movie.surface
            true
        } catch (_: Exception) {
            fail("อัดวิดีโอไม่ได้ • ตรวจพื้นที่ว่างแล้วลองใหม่")
            false
        }
    }

    /** The existing consent authorizes the one display. Switching recorder
     * on/off does not stop the manual observer or request a new grant. */
    private fun changeManualPoolRecording(owner:com.wutflow.app.pool.PoolObserver,start:Boolean,stream:Boolean):Boolean {
        if(cancelled || destroyed || !sessionReady || captureMode!=CaptureMode.POOL ||
            owner!==poolObserver || owner!==FloatingOverlayService.poolObserver() ||
            owner.lab!=null || owner.drill!=null || manualMovieFinalizing)return false
        if(start) {
            if(ownsCleanObservation && stream)return false
            if(owner.share || recording!=null)return false
            // The first new frame will attach the encoder and start the
            // report on the serial pool worker, as for ordinary recording.
            return owner.beginManualRecording(stream)
        }
        if(!owner.share)return false
        val movie=recording
        val automatic=owner.autoShotUpload
        recording=null
        main.removeCallbacks(movieGuard)
        if(reader==null)runCatching{display?.surface=null}
        manualMovieFinalizing=true
        owner.endManualRecording { trace ->
            Thread {
                val clip=runCatching {
                    val uri=movie?.finish()
                    if(uri!=null)GameRecording.remember(applicationContext,uri)
                    if(trace!=null && uri!=null)RecordedClip.inspect(applicationContext,uri,trace) else null
                }.getOrNull()
                Handler(Looper.getMainLooper()).post {
                    manualMovieFinalizing=false
                    FloatingOverlayService.poolManualMovieFinished(owner,clip,automatic)
                }
            }.start()
        }
        return true
    }

    private fun finishMovie() {
        val movie = recording ?: return
        recording = null
        main.removeCallbacks(movieGuard)
        val app = applicationContext
        val pool=poolObserver.takeIf { captureMode==CaptureMode.POOL }
        pool?.recordingEnding(endStatus ?: "CAPTURE_SERVICE_ENDED")
        val wg=wgOwner.takeIf { captureMode==CaptureMode.GARDENS }
        val wb=wbOwner.takeIf{captureMode==CaptureMode.BLOCK}
        if(wb!=null){wbMovieFinalizing=true;if(!wb.recordingSafe())(movie as? GameRecording)?.discard()}
        val request=liveRequest.takeIf { captureMode==CaptureMode.HARVEST }
        if(pool!=null)poolMovieFinalizing=true
        if(wg!=null)wgMovieFinalizing=true
        if(movie is com.wutflow.app.pool.WpShotRecorder && pool!=null) {
            // Drain observer events first, then close the codec. No session
            // movie, no legacy manual offer and no Cloudflare video route.
            pool.close {
                Thread {
                    runCatching { movie.finish() }
                    Handler(Looper.getMainLooper()).post {
                        FloatingOverlayService.poolMovieFinished(pool,null)
                    }
                }.start()
            }
            return
        }
        var uri:android.net.Uri?=null
        var trace:String?=null
        var movieDone=false
        var traceDone=false
        fun deliver() {
            if(!movieDone || !traceDone)return
            var result=if(trace==null)null else uri?.let { RecordedClip.inspect(app,it,requireNotNull(trace)) }
            val finishedUri=uri
            if(wb!=null){
                if(result==null || !com.wutflow.app.block.WbClipStore.remember(app,requireNotNull(result))){
                    if(finishedUri!=null)runCatching{app.contentResolver.delete(finishedUri,null,null)}
                    result=null
                }
            }else if(finishedUri!=null)GameRecording.remember(app,finishedUri)
            if(pool!=null) FloatingOverlayService.poolMovieFinished(pool,result)
            else if(wg!=null) FloatingOverlayService.wgMovieFinished(wg,result)
            else if(wb!=null) FloatingOverlayService.wbMovieFinished(wb,result)
            else if(request!=null) FloatingOverlayService.movieFinished(request,result)
            val thai=request?.thai!=false
            Toast.makeText(app,if(result!=null) {
                if(thai)"บันทึกในคลัง WutFlow แล้ว" else "Saved privately in WutFlow"
            } else if(thai)"บันทึกวิดีโอไม่ได้หรือคลิปสั้นเกินไป" else "Video unavailable or too short",Toast.LENGTH_LONG).show()
        }
        if(pool!=null)pool.close { value -> trace=value;traceDone=true;deliver() }
        else {
            trace=if(wg!=null)runCatching{wg.recordingFinished()}.getOrNull()
            else if(wb!=null)runCatching{wb.recordingFinished()}.getOrNull()
            else request?.let { it.trace.event("recording_finished",it.plotNumber);runCatching{it.trace.snapshot()}.getOrNull() }
            traceDone=true
        }
        writer.execute {
            val finished=movie.finish()
            Handler(Looper.getMainLooper()).post {
                uri=finished;movieDone=true;deliver()
            }
        }
    }

    private fun createNotification() {
        val nm = requireNotNull(getSystemService(NotificationManager::class.java))
        nm.createNotificationChannel(NotificationChannel(CHANNEL,"WutFlow Capture",NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this,1,Intent(this,ScreenCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this,CHANNEL)
            .setContentTitle("WutFlow • Screen Capture")
            .setContentText(if(ownsCleanObservation) "อ่านหน้าต่างเกมล้วน • โหมดสังเกต" else when (captureMode) {
                CaptureMode.RESEARCH -> "WP • Physics Research • แตะเพื่อดูสถานะ"
                CaptureMode.GARDENS -> if(wgOwner?.record==true) "WG • อัดหน้าจอจริง • แตะหยุดเพื่อบันทึก" else "WG • อ่านภาพในเครื่อง • แตะหยุดเพื่อปิด"
                CaptureMode.BLOCK -> "WB • อ่านภาพเกมที่ยืนยัน • แตะหยุดเพื่อปิด"
                CaptureMode.POOL -> if (poolObserver?.share==true) "WP • อัดหน้าจอพร้อมกรอบ AI • แตะหยุดเพื่อบันทึก"
                    else "WP • อ่านทั้งจอในเครื่อง • แตะหยุดเพื่อปิด"
                CaptureMode.TEACH -> "สอน AI สด • อ่านหน้าจอเมื่อสั่งให้ทาย"
                CaptureMode.HARVEST -> if (liveRequest?.record == true) "● อัดหน้าจอพร้อมกรอบ AI • แตะหยุดเพื่อบันทึก"
                    else "กำลังตรวจภาพแปลง • แตะหยุดเพื่อปิด"
                else -> "พร้อมแคปเมื่อสั่ง • หยุดเพื่อปิดสิทธิ์เซสชัน"
            })
            .apply {
                if (captureMode==CaptureMode.RESEARCH) setContentIntent(PendingIntent.getActivity(
                    this@ScreenCaptureService,2,Intent(this@ScreenCaptureService,ResearchActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true).addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_menu_close_clear_cancel),"หยุด",stop).build())
            .build()
        if(Build.VERSION.SDK_INT >= 29) startForeground(NOTICE_ID,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTICE_ID,notification)
    }
    private fun finishShot() {
        detachReader()
        val token = leaseToken
        leaseToken = 0L
        if (lease.releaseActive(token)) FloatingOverlayService.restoreAfterCapture(this)
    }
    private fun shotFailed(message: String) {
        if(cancelled || leaseToken == 0L || writing) return
        if (captureMode == CaptureMode.HARVEST || captureMode == CaptureMode.TEACH || captureMode==CaptureMode.POOL || captureMode==CaptureMode.GARDENS || captureMode==CaptureMode.BLOCK) { fail(message); return }
        CaptureStore.setStatus(this,message)
        Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
        finishShot()
    }
    private fun fail(message: String) {
        if(cancelled) return
        endStatus = message
        if(captureMode==CaptureMode.BLOCK && message!="หยุดเซสชันแคปภาพแล้ว"){
            wbOwner?.noteCaptureFailure(message)
            (recording as? GameRecording)?.discard()
        }
        cancelled = true
        runner?.close()
        sessionReady = false
        if (lease.cancelPending()) FloatingOverlayService.restoreAfterCapture(this)
        CaptureStore.setStatus(this,message)
        releaseProjection()
        if(!writing) stopSelf()
    }
    private fun detachReader() {
        cleanTicket++
        val r = reader; reader = null
        runCatching { r?.setOnImageAvailableListener(null,null) }
        runCatching { display?.surface = null }
        runCatching { r?.close() }
    }
    private fun releaseProjection() {
        detachReader()
        val d = display; display = null
        val p = projection; projection = null
        runCatching { d?.release() }
        research?.close(if (endStatus==null || endStatus=="หยุดเซสชันแคปภาพแล้ว") "STOP" else "PROJECTION_ENDED")
        research=null
        finishMovie()
        runCatching { p?.unregisterCallback(callback) }
        runCatching { p?.stop() }
    }
    override fun onDestroy() {
        destroyed = true
        cancelled = true
        sessionReady = false
        if(ownsCleanObservation)cleanObservation=false
        if(currentPoolService?.get()===this)currentPoolService=null
        runner?.close()
        sessionReady = false
        if (lease.cancelPending()) FloatingOverlayService.restoreAfterCapture(this)
        if(CaptureStore.status(this).startsWith("กำลัง")) CaptureStore.setStatus(this,"หยุดเซสชันแคปภาพแล้ว")
        val hadPoolMovie=captureMode==CaptureMode.POOL && (recording!=null || poolMovieFinalizing)
        val hadWgMovie=captureMode==CaptureMode.GARDENS && (recording!=null || wgMovieFinalizing)
        val hadWbMovie=captureMode==CaptureMode.BLOCK && (recording!=null || wbMovieFinalizing)
        releaseProjection()
        if (lease.releaseActive(leaseToken)) FloatingOverlayService.restoreAfterCapture(this)
        leaseToken = 0L
        main.removeCallbacks(wgFrame)
        main.removeCallbacks(wgTimeout)
        wgOwner?.let {
            FloatingOverlayService.wgEnded(it,endStatus)
            if(it.record && !hadWgMovie) FloatingOverlayService.wgMovieFinished(it,null)
        }
        wgOwner=null
        main.removeCallbacks(wbFrame)
        main.removeCallbacks(wbTimeout)
        wbOwner?.let{
            FloatingOverlayService.wbEnded(it,endStatus)
            if(it.record && !hadWbMovie)FloatingOverlayService.wbMovieFinished(it,null)
            it.close()
        }
        wbOwner=null;wbTarget=null;wbBubble=null;wbCleanAfterMs=0L;wbGhostWatchOnly=false;wbRetries=0
        main.removeCallbacks(poolFrame)
        main.removeCallbacks(poolTimeout)
        main.removeCallbacks(poolRefresh)
        poolObserver?.let {
            FloatingOverlayService.poolEnded(it,endStatus)
            if(it.share && !hadPoolMovie) FloatingOverlayService.poolMovieFinished(it,null)
        }
        poolObserver=null
        liveRequest?.let { FloatingOverlayService.harvestEnded(it,endStatus) }
        teacher?.let { FloatingOverlayService.teachingEnded(it) }
        teacher = null
        if(receiverRegistered) { unregisterReceiver(screenOff); receiverRegistered = false }
        if(Build.VERSION.SDK_INT >= 29) thermalListener?.let {
            getSystemService(PowerManager::class.java)?.removeThermalStatusListener(it)
        }
        writer.shutdown()
        if(!writing) main.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
