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
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Transparent, explicitly launched consent gate. Each capture requests fresh
 * permission; no reused MediaProjection tokens or automatic screen capture.
 */
class CaptureConsentActivity : Activity() {
    companion object {
        private const val REQUEST = 418
        const val EXTRA_FROM_OVERLAY = "wutflow.capture.fromOverlay"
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
        if (debug && !intent.getBooleanExtra(EXTRA_FROM_OVERLAY,false)) {
            CaptureStore.setStatus(this,"แคป Debug จากหน้าต่าง W เท่านั้น")
            closeConsent()
            return
        }
        leaseToken = ScreenCaptureService.reserveConsent(if (debug) CaptureMode.DEBUG else CaptureMode.NORMAL) ?: run {
            Toast.makeText(this,"กำลังแคปภาพอยู่",Toast.LENGTH_SHORT).show()
            closeConsent()
            return
        }
        FloatingOverlayService.suspendForCapture(this)
        try {
            val manager = requireNotNull(getSystemService(MediaProjectionManager::class.java))
            val request = if (Build.VERSION.SDK_INT >= 34) {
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

/** Single-flight foreground MediaProjection session. One ImageReader and one
 * VirtualDisplay; no frame retained after writing selected full-frame PNG.
 * Projection, notification, display and reader are always disposed together.
 */
class ScreenCaptureService : Service() {
    companion object {
        const val EXTRA_RESULT = "projection-result"
        const val EXTRA_DATA = "projection-data"
        private const val CHANNEL = "capture"
        private const val NOTICE_ID = 418
        private const val ACTION_STOP = "com.wutflow.app.CAPTURE_STOP"
        const val EXTRA_LEASE = "projection-lease"
        private val lease = CaptureLease()
        val active: Boolean get() = lease.active
        val captureInProgress: Boolean get() = lease.inProgress
        fun reserveConsent(mode: CaptureMode = CaptureMode.NORMAL): Long? = lease.reserve(mode)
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
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var received = false
    private var blankFrames = 0
    @Volatile private var cancelled = false
    private var writing = false
    private var receiverRegistered = false
    private var width = 0
    private var height = 0
    private var dpi = 0
    private var sourceWidth = 0
    private var sourceHeight = 0
    private val screenOff = object: BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            fail("หยุดแคปภาพ: หน้าจอล็อก")
        }
    }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!received) fail("หยุดแคปภาพ: ถอนสิทธิ์")
        }
        override fun onCapturedContentResize(width: Int, height: Int) {
            // Do not start another virtual display on a single-use token.
            // A changed orientation while capturing is deliberately cancelled.
            // Some OEMs report app-content bounds excluding system insets
            // rather than display pixels. Reject orientation flips here and
            // actual display-size changes in captureFrame.
            if (this@ScreenCaptureService.width > 0 && width > 0 && height > 0 &&
                ((width > height) != (this@ScreenCaptureService.width > this@ScreenCaptureService.height))) {
                fail("หน้าจอหมุนระหว่างแคป กรุณาลองใหม่")
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(intent?.action == ACTION_STOP) {
            if(leaseToken != 0L) fail("หยุดแคปภาพแล้ว") else stopSelf()
            return START_NOT_STICKY
        }
        if(leaseToken != 0L) return START_NOT_STICKY
        val token = intent?.getLongExtra(EXTRA_LEASE,0L) ?: 0L
        val mode = lease.claimMode(token) ?: run { stopSelf(); return START_NOT_STICKY }
        leaseToken = token
        captureMode = mode
        try {
            createNotification()
            CaptureStore.setStatus(this,if (captureMode == CaptureMode.DEBUG) "กำลังแคปภาพ Debug…" else "กำลังแคปภาพ…")
            blockedReason()?.let { fail(it); return START_NOT_STICKY }
            if (!receiverRegistered) {
                val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
                if(Build.VERSION.SDK_INT >= 33) registerReceiver(screenOff,filter,Context.RECEIVER_NOT_EXPORTED)
                else @Suppress("DEPRECATION") registerReceiver(screenOff,filter)
                receiverRegistered = true
            }
            val result = intent?.getIntExtra(EXTRA_RESULT,Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
            val data = if(Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA,Intent::class.java)
                else @Suppress("DEPRECATION") intent?.getParcelableExtra<Intent>(EXTRA_DATA)
            if(result != Activity.RESULT_OK || data == null) { fail("ไม่พบสิทธิ์แคปภาพ"); return START_NOT_STICKY }
            projection = requireNotNull(getSystemService(MediaProjectionManager::class.java)).getMediaProjection(result,data)
            projection?.registerCallback(callback,main)
            FloatingOverlayService.suspendForCapture(this)
            // Both modes hide overlay while the OS consent/task is visible.
            // Debug then re-shows the actual W/plot surfaces under the held
            // lease, before creating a VirtualDisplay. No painted-in frames.
            main.postDelayed({
                if (cancelled || leaseToken == 0L) return@postDelayed
                blockedReason()?.let { fail(it); return@postDelayed }
                if (captureMode == CaptureMode.DEBUG) {
                    if (!FloatingOverlayService.showForDebugCapture(this)) {
                        fail("แสดงหน้าต่าง Debug ไม่สำเร็จ ไม่บันทึกภาพ")
                        return@postDelayed
                    }
                    main.postDelayed({ beginFrame() },650)
                } else beginFrame()
            },650)
            main.postDelayed({ if(!received) fail(if (blankFrames > 0)
                "ภาพว่างหรือมืดมาก ไม่บันทึกภาพ; ตรวจสิทธิ์และลองใหม่"
                else "แคปภาพไม่สำเร็จหรือหน้าจอไม่ได้อนุญาต") },6500)
        } catch(e: Exception) { fail("เปิดการแคปภาพไม่สำเร็จ") }
        return START_NOT_STICKY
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
        val ratio = min(1.0,2560.0/max(d.widthPixels,d.heightPixels))
        width = (d.widthPixels*ratio).roundToInt().coerceAtLeast(1)
        height = (d.heightPixels*ratio).roundToInt().coerceAtLeast(1)
        dpi = d.densityDpi
    }
    private fun debugReady(): Boolean = captureMode != CaptureMode.DEBUG ||
        FloatingOverlayService.isDebugCaptureReady(this)
    private fun beginFrame() {
        if(cancelled || !active) return
        blockedReason()?.let { fail(it); return }
        if (!debugReady()) {
            fail("หน้าต่างและกรอบ Debug ยังไม่พร้อม ไม่บันทึกภาพ")
            return
        }
        try {
            metrics()
            val r = ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2)
            reader = r
            r.setOnImageAvailableListener({ captureFrame(it) },main)
            display = projection?.createVirtualDisplay("WutFlow single frame",width,height,dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,r.surface,null,null)
            check(display != null)
        } catch(e: Exception) { fail("สร้างจอแคปภาพไม่สำเร็จ") }
    }
    private fun captureFrame(source: ImageReader) {
        if(received || cancelled) { runCatching { source.acquireLatestImage()?.close() }; return }
        blockedReason()?.let { fail(it); return }
        if (!debugReady()) { fail("หน้าต่าง Debug หายระหว่างแคป ไม่บันทึกภาพ"); return }
        val metrics = runCatching { realMetrics() }.getOrNull()
        if (metrics == null || sourceWidth != metrics.widthPixels || sourceHeight != metrics.heightPixels) {
            fail("ขนาดหน้าจอเปลี่ยนระหว่างแคป กรุณาลองใหม่"); return
        }
        val image = try { source.acquireLatestImage() } catch(e: Exception) { null } ?: return
        var bitmap: Bitmap? = null
        var readFailed = false
        try {
            val plane = image.planes[0]
            plane.buffer.rewind()
            if (!FrameSample.visibleRgba(plane.buffer,width,height,plane.rowStride,plane.pixelStride)) {
                blankFrames++
                return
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
        if (readFailed) { bitmap?.recycle(); fail("อ่านภาพไม่สำเร็จหรือหน่วยความจำไม่พอ"); return }
        val frame = bitmap ?: return
        if(cancelled) { frame.recycle(); return }
        received = true
        // Release projection and display before disk compression. The key/lock
        // receiver stays active until saving has ended.
        releaseProjection()
        writing = true
        writer.execute {
            var file: java.io.File? = null
            val error = runCatching {
                if(!cancelled && blockedReason() == null) file = CaptureStore(this).prepareCapture(frame,captureMode)
            }.exceptionOrNull()
            frame.recycle()
            main.post {
                writing = false
                val blocked = blockedReason()
                if(cancelled || blocked != null) {
                    file?.let { CaptureStore(this).discardPreparedCapture(it) }
                    if(!cancelled && blocked != null) CaptureStore.setStatus(this,blocked)
                }
                else if(error != null) CaptureStore.setStatus(this,error.message ?: "บันทึกภาพไม่สำเร็จ")
                else if(file != null) {
                    val prepared = file!!
                    runCatching { CaptureStore(this).publishCapture(prepared) }
                        .onSuccess { CaptureStore.setStatus(this,if(captureMode == CaptureMode.DEBUG)
                            "แคปภาพ Debug แล้ว ${width}×${height} (ไม่ใช้วิเคราะห์)" else "แคปภาพแล้ว ${width}×${height}") }
                        .onFailure {
                            CaptureStore(this).discardPreparedCapture(prepared)
                            CaptureStore.setStatus(this,it.message ?: "บันทึกภาพไม่สำเร็จ")
                        }
                }
                else CaptureStore.setStatus(this,"ยกเลิกการบันทึกภาพ")
                if(!cancelled) Toast.makeText(this,CaptureStore.status(this),Toast.LENGTH_SHORT).show()
                stopSelf()
            }
        }
    }
    private fun createNotification() {
        val nm = requireNotNull(getSystemService(NotificationManager::class.java))
        nm.createNotificationChannel(NotificationChannel(CHANNEL,"WutFlow Capture",NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this,1,Intent(this,ScreenCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this,CHANNEL)
            .setContentTitle(if(captureMode == CaptureMode.DEBUG) "WutFlow • Debug Capture" else "WutFlow • Screen Capture")
            .setContentText("กำลังแคปภาพครั้งเดียวตามสิทธิ์ที่อนุญาต")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true).addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_menu_close_clear_cancel),"หยุด",stop).build())
            .build()
        if(Build.VERSION.SDK_INT >= 29) startForeground(NOTICE_ID,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTICE_ID,notification)
    }
    private fun fail(message: String) {
        if(cancelled) return
        cancelled = true
        CaptureStore.setStatus(this,message)
        releaseProjection()
        if(!writing) stopSelf()
    }
    private fun releaseProjection() {
        val r = reader; reader = null
        val d = display; display = null
        val p = projection; projection = null
        runCatching { r?.setOnImageAvailableListener(null,null) }
        runCatching { d?.release() }
        runCatching { r?.close() }
        runCatching { p?.unregisterCallback(callback) }
        runCatching { p?.stop() }
    }
    override fun onDestroy() {
        if(!received || writing) cancelled = true
        if(leaseToken != 0L && cancelled && CaptureStore.status(this).startsWith("กำลัง")) CaptureStore.setStatus(this,"หยุดแคปภาพแล้ว")
        releaseProjection()
        if (lease.releaseActive(leaseToken)) FloatingOverlayService.restoreAfterCapture(this)
        leaseToken = 0L
        if(receiverRegistered) { unregisterReceiver(screenOff); receiverRegistered = false }
        writer.shutdown()
        // Do not remove the writer's final callback; it deletes output if
        // capture was cancelled or stopped while compression was in progress.
        if(!writing) main.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
