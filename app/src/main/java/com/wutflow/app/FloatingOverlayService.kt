package com.wutflow.app

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min

/**
 * User-started native overlay. Only the small window consumes touches. All workflow
 * execution here is the local farm sandbox, never the foreground app.
 */
class FloatingOverlayService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val run = OverlaySandboxRun()
    private val preferences by lazy { getSharedPreferences("floating_overlay", MODE_PRIVATE) }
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
    private var currentView: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var geometry: OverlayBounds? = null
    private var statusView: TextView? = null
    private var metricsView: TextView? = null
    private var startButton: Button? = null
    private var pauseButton: Button? = null
    private var stopButton: Button? = null
    private var profileButton: Button? = null
    private var livePlot: LivePlotOverlay? = null
    private var plotReadout: TextView? = null
    private var plotSaveButton: Button? = null
    private var expanded = false
    private var selectTarget = false
    private var captureHidden = false
    // Only the explicit debug capture owner can show read-only surfaces under a held lease.
    private var debugCaptureVisible = false
    private var foreground = false
    @Volatile private var stopping = false
    private var registered = false
    private var profile = 0
    private var pendingLaunchToken = 0L
    private var cpuTime = 0L
    private var wallTime = 0L
    private val ink = Color.rgb(16, 38, 33)
    private val green = Color.rgb(30, 121, 83)
    private val cream = Color.rgb(232, 246, 237)
    private val light = Color.rgb(181, 220, 197)
    private val red = Color.rgb(170, 43, 38)

    // A timer owns the entire window for this session. It never builds Debug controls.
    private var timer: CropTimer? = null
    private val timerTick = object : Runnable {
        override fun run() {
            if (stopping) return
            val clock = timer ?: return
            refreshTimer(clock)
            val now = SystemClock.elapsedRealtime()
            if (clock.remainingSeconds(now) > 0L) {
                handler.postDelayed(this, 1000L - (now - clock.startedMs) % 1000L)
            } else {
                // Leave the check mark visible briefly, then release the foreground service.
                handler.postDelayed({ emergencyStop() }, 30_000L)
            }
        }
    }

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
            if (expanded && !captureHidden) refreshMetrics()
            handler.postDelayed(this, 2000)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (stopping || captureHidden || run.status != OverlayRunStatus.RUNNING) return
            if (!hasPermission(this@FloatingOverlayService) || !power.isInteractive ||
                keyguard.isKeyguardLocked || tooHot()) {
                emergencyStop()
                return
            }
            run.tick()
            refreshStatus()
            if (run.status == OverlayRunStatus.RUNNING)
                handler.postDelayed(this, if (expanded) 750L else 1500L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        captureHidden = captureGate.isSuspended()
        active = this
        profile = preferences.getInt("profile", 0).coerceIn(0, 2)
    }

    /** Register guards only after satisfying the foreground service start deadline. */
    private fun registerGuards() {
        if (registered) return
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(lockReceiver, filter, RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(lockReceiver, filter)
        }
        registered = true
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
            val cropName = intent?.getStringExtra(EXTRA_CROP)
            val crop = Crop.entries.firstOrNull { it.name == cropName }
            // Drop late starts after a mode change, including a pending permission round trip.
            if ((crop == null) != appPrefs.getBoolean(DEBUG_MODE, false) ||
                (cropName != null && crop == null)) {
                emergencyStop()
                return START_NOT_STICKY
            }
            timer = crop?.let { CropTimer(it, SystemClock.elapsedRealtime()) }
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
        if (captureGate.isSuspended()) suspendCapture()
        else if (captureHidden && pendingLaunchToken == 0L) restoreCapture()
        else if (currentView == null && !captureHidden) showOverlay()
        handler.removeCallbacks(guard)
        if (!stopping) {
            handler.post(guard)
            if (timer != null) {
                handler.removeCallbacks(timerTick)
                handler.post(timerTick)
            }
            notifyState()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!stopping && !captureHidden) {
            try { livePlot?.rebuild(); showOverlay() }
            catch (_: RuntimeException) { emergencyStop() }
        }
    }

    override fun onDestroy() {
        stopping = true
        if (active === this) {
            active = null
            notifyState()
        }
        run.stop()
        handler.removeCallbacksAndMessages(null)
        livePlot?.hide()
        livePlot = null
        detachWindow()
        stopCapture()
        if (registered) runCatching { unregisterReceiver(lockReceiver) }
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
        run.stop()
        handler.removeCallbacksAndMessages(null)
        livePlot?.hide()
        livePlot = null
        detachWindow()
        stopCapture()
        stopSelf()
    }

    // Explicit component in this app. Capture service releases its MediaProjection on destruction.
    private fun stopCapture() {
        captureGate.invalidateConsent()
        runCatching { ScreenCaptureService.cancelPendingConsent(this) }
        try {
            stopService(Intent(this, ScreenCaptureService::class.java))
        } catch (_: RuntimeException) { /* already stopped or unavailable */ }
    }

    private fun suspendCapture() {
        handler.removeCallbacks(recoverPendingLaunch)
        pendingLaunchToken = 0L
        if (stopping || (captureHidden && !debugCaptureVisible)) return
        captureHidden = true
        debugCaptureVisible = false
        run.pause()
        handler.removeCallbacks(ticker)
        livePlot?.hide()
        detachWindow()
    }

    private fun restoreCapture() {
        if (stopping || !captureHidden || captureGate.isSuspended()) return
        handler.removeCallbacks(recoverPendingLaunch)
        pendingLaunchToken = 0L
        captureHidden = false
        debugCaptureVisible = false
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
    private fun orientationKey() = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        "landscape" else "portrait"
    private fun position(): OverlayPosition {
        val key = orientationKey()
        val other = if (key == "portrait") "landscape" else "portrait"
        return OverlayPosition(
            preferences.getFloat(key + "_x", preferences.getFloat(other + "_x", .92f)),
            preferences.getFloat(key + "_y", preferences.getFloat(other + "_y", .42f))).safe()
    }
    private fun savePosition(p: OverlayPosition) {
        val key = orientationKey()
        preferences.edit().putFloat(key + "_x", p.x).putFloat(key + "_y", p.y).apply()
    }

    private fun safeScreen(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1) to
                (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getMetrics(metrics)
        return metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
    }

    private fun detachWindow() {
        currentView?.let { view ->
            try { windowManager.removeViewImmediate(view) } catch (_: RuntimeException) { /* already removed */ }
        }
        currentView = null
        params = null
        geometry = null
        statusView = null
        metricsView = null
        startButton = null
        pauseButton = null
        stopButton = null
        profileButton = null
        plotReadout = null
        plotSaveButton = null
    }

    private fun rounded(color: Int, radius: Int = 10) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun text(value: String, size: Float = 13f, color: Int = cream) = TextView(overlayContext).apply {
        text = value
        textSize = size
        setTextColor(color)
        includeFontPadding = true
    }

    private fun button(value: String, color: Int = green, action: () -> Unit) = Button(overlayContext).apply {
        text = value
        isAllCaps = false
        setTextColor(Color.WHITE)
        textSize = 12f
        setTypeface(typeface, Typeface.BOLD)
        minHeight = dp(44)
        minimumHeight = dp(44)
        minWidth = 0
        minimumWidth = 0
        maxLines = 2
        setPadding(dp(3), dp(3), dp(3), dp(3))
        background = rounded(color)
        setOnClickListener { action() }
    }

    private fun column() = LinearLayout(overlayContext).apply { orientation = LinearLayout.VERTICAL }
    private fun LinearLayout.line(vararg views: View) {
        val row = LinearLayout(overlayContext).apply { orientation = LinearLayout.HORIZONTAL }
        for ((index, v) in views.withIndex())
            row.addView(v, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                if (index > 0) marginStart = dp(4)
            })
        addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
    }

    private fun showOverlay() {
        if (!foreground || stopping || (!debugCaptureVisible && (captureHidden || captureGate.isSuspended()))) return
        try {
            livePlot?.show(allowDragging = !debugCaptureVisible)
            replaceWindow()
        } catch (_: RuntimeException) {
            emergencyStop()
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun replaceWindow() {
        detachWindow()
        val (screenWidth, screenHeight) = safeScreen()
        val scale = preferences.getInt("size", 1).coerceIn(0, 2)
        val width = min(screenWidth, dp(if (expanded) listOf(236, 280, 320)[scale] else listOf(48, 56, 64)[scale]))
        val height = min(screenHeight, dp(if (expanded) (if (timer == null) 520 else 210) else listOf(48, 56, 64)[scale]))
        val bounds = OverlayBounds(screenWidth, screenHeight, width, height)
        var p = position()
        if (!expanded && preferences.getBoolean("dock", false)) p = bounds.dock(p)
        val point = bounds.project(p)
        val layout = WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                (if (debugCaptureVisible) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
            PixelFormat.TRANSLUCENT).apply {
            // Drag coordinates are physical screen x/y, even on RTL devices.
            gravity = Gravity.TOP or Gravity.LEFT
            title = "WutFlow Floating"
            x = point.x
            y = point.y
            alpha = listOf(.65f, .8f, 1f)[preferences.getInt("alpha", 2).coerceIn(0, 2)]
        }
        // Actual bounds match the visible controls. No transparent fullscreen overlay.
        val view = if (expanded) buildPanel() else buildBubble()
        params = layout
        geometry = bounds
        currentView = view
        try {
            windowManager.addView(view, layout)
            timer?.let { refreshTimer(it) } ?: refreshStatus()
            refreshMetrics()
            refreshPlotReadout()
        } catch (_: RuntimeException) {
            emergencyStop()
        }
    }

    private fun buildBubble(): View = button("W", ink) {
        expanded = true
        selectTarget = false
        showOverlay()
    }.apply {
        textSize = if (timer != null) 14f else 23f
        background = rounded(ink, 40)
        contentDescription = tr("WutFlow เปิดแผงควบคุม ลากเพื่อย้าย", "WutFlow open controls; drag to move")
        dragHandle(this)
    }

    private fun buildPanel(): View {
        val main = column().apply {
            setPadding(dp(9), dp(7), dp(9), dp(9))
            background = rounded(ink, 14)
        }
        val bar = button(tr("WutFlow • ลากย้าย / แตะย่อ", "WutFlow • drag / tap to minimize"), ink) {
            expanded = false
            selectTarget = false
            showOverlay()
        }
        dragHandle(bar)
        main.addView(bar, LinearLayout.LayoutParams(-1, dp(40)))
        val scroll = ScrollView(overlayContext).apply { isFillViewport = false; clipToPadding = false }
        val content = column()
        val clock = timer
        if (clock != null) {
            content.addView(text("Hay Day  ·  " + clock.crop.label(appPrefs.getBoolean("thai", true)), 15f, light))
            statusView = text("", 20f).also { content.addView(it) }
            content.addView(text(tr("เช็กแปลงและเก็บเกี่ยวเอง", "Check the field and harvest manually")))
            content.line(button(tr("ปิดใช้งาน", "Turn off"), red) { emergencyStop() })
        } else if (selectTarget) {
            content.addView(text(tr("เลือกแอปเป้าหมายด้วยตัวเอง", "Choose a target app explicitly"), 14f))
            content.line(button(tr("กลับ", "Back")) { selectTarget = false; showOverlay() })
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val apps = packageManager.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .distinctBy { it.activityInfo.packageName }
                .sortedBy { it.loadLabel(packageManager).toString().lowercase() }
            for (app in apps) {
                val target = app.activityInfo.packageName
                val label = app.loadLabel(packageManager).toString().take(64)
                content.line(button(label + "\n" + target) {
                    preferences.edit().putString("target", target).putString("target_label", label).apply()
                    selectTarget = false; showOverlay()
                }.apply { contentDescription = label + ", " + target })
            }
            if (apps.isEmpty()) content.addView(text(tr("ไม่พบแอปที่เปิดจากหน้าหลักได้", "No launchable apps found")))
        } else if (livePlot != null) {
            buildPlotControls(content)
        } else {
            content.addView(text(tr("ทดลองคำสั่งในฟาร์มจำลองเท่านั้น", "Commands run only in a separate sandbox"), 13f, light))
            val state = text("", 13f)
            statusView = state
            content.addView(state)
            val p = button(profileLabel()) {
                if (!run.clearFinished()) return@button
                profile = (profile + 1) % 3
                preferences.edit().putInt("profile", profile).apply()
                refreshStatus()
            }
            profileButton = p
            content.line(p)
            val start = button(tr("เริ่ม", "Start")) { startRun() }
            val pause = button(tr("พัก", "Pause")) { run.pause(); handler.removeCallbacks(ticker); refreshStatus() }
            val stop = button(tr("หยุด", "Stop")) { run.stop(); handler.removeCallbacks(ticker); refreshStatus() }
            startButton = start
            pauseButton = pause
            stopButton = stop
            content.line(start, pause, stop)
            content.line(button(tr("หยุดฉุกเฉิน / ปิดลอย", "Emergency stop / close overlay"), red) { emergencyStop() })
            content.line(button(tr("แคปปกติ • ซ่อน W", "Capture clean • hide W")) { openOwn("CaptureConsentActivity") },
                button(tr("แคป Debug • ติด W", "Capture debug • show W")) { openOwn("CaptureConsentActivity", debug = true) })
            content.line(button(tr("หยุดสิทธิ์แคปภาพ", "End capture session")) { ScreenCaptureService.stopSession(this) })
            content.line(button(tr("ตรวจภาพ / ROI", "Image / ROI studio")) { openOwn("CaptureStudioActivity") })
            content.line(button(tr("คลังภาพ", "Image library")) { openOwn("CaptureStudioActivity") },
                button("Flow Studio") { openOwn("FlowStudioActivity") })
            content.line(button(tr("Debug • กรอบแปลงเดียว", "Debug • single plot frame")) { beginPlotCalibration() })
            content.line(button(tr("แอปหลัก", "Main app")) { openMain() },
                button(tr("เมนูเกม", "Game menu")) { openOwn("HayDayProfileActivity") })
            // An uninstalled or disabled target must not leave an unusable Return button.
            val targetLabel = selectedTargetLabel()
            content.line(button(tr("เลือกแอปเป้าหมาย", "Choose target")) { selectTarget = true; showOverlay() },
                button(tr("กลับแอป", "Return to app") + if (targetLabel.isNotEmpty()) "\n" + targetLabel.take(20) else "") { launchTarget() }
                    .apply { isEnabled = targetLabel.isNotEmpty() })
            content.addView(text(tr("การแสดงผล • บันทึกตำแหน่งแยกตามแนวจอ", "Appearance • position saved per orientation"), 12f, light))
            content.line(button(tr("ขนาด", "Size") + " " + (preferences.getInt("size", 1) + 1)) {
                preferences.edit().putInt("size", (preferences.getInt("size", 1) + 1) % 3).apply()
                showOverlay()
            }, button(tr("ความทึบ", "Opacity") + " " + listOf(65,80,100)[preferences.getInt("alpha", 2).coerceIn(0,2)] + "%") {
                preferences.edit().putInt("alpha", (preferences.getInt("alpha", 2) + 1) % 3).apply()
                showOverlay()
            })
            val dock = preferences.getBoolean("dock", false)
            val metrics = preferences.getBoolean("metrics", false)
            content.line(button(tr("ชิดขอบ", "Dock") + if (dock) " ✓" else " —") {
                preferences.edit().putBoolean("dock", !dock).apply(); showOverlay()
            }, button("CPU / RAM" + if (metrics) " ✓" else " —") {
                preferences.edit().putBoolean("metrics", !metrics).apply(); showOverlay()
            })
            if (metrics) {
                metricsView = text("", 11f, light).also { content.addView(it) }
                cpuTime = Process.getElapsedCpuTime()
                wallTime = SystemClock.elapsedRealtime()
            }
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(-1, -2))
        main.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return main
    }

    private fun refreshTimer(clock: CropTimer) {
        val now = SystemClock.elapsedRealtime()
        val done = clock.remainingSeconds(now) == 0L
        val remaining = if (done) tr("ครบเวลาแล้ว", "Time is up") else clock.display(now)
        statusView?.text = remaining
        (currentView as? Button)?.apply {
            text = if (done) "✓" else remaining
            contentDescription = "WutFlow " + clock.crop.label(appPrefs.getBoolean("thai", true)) +
                " • " + remaining + tr(" แตะเพื่อเปิดแผง", " Tap to open controls")
            if (done) background = rounded(green, 40)
        }
    }

    private fun buildPlotControls(content: LinearLayout) {
        content.addView(text(tr("DEBUG • วัดกรอบแปลงเดียว", "DEBUG • measure one plot"), 14f, light))
        content.addView(text(tr("ลากจุด 1–4 ให้ปลายเส้นตรงกับมุมแปลงจริง แตะ W เพื่ออ่านค่า หรือย่อ W เพื่อขยับกรอบ", "Drag corners 1–4 so the line ends match the plot. Minimize W to adjust, open W to read values."), 12f))
        plotReadout = text("", 13f).also { content.addView(it) }
        content.line(button(tr("คัดลอก JSON", "Copy JSON")) { copyPlot() },
            button(tr("บันทึก", "Save")) { savePlot() }.also { plotSaveButton = it })
        content.line(button(tr("รีเซ็ตกรอบ", "Reset frame")) { livePlot?.reset() },
            button(tr("ปิดกรอบ", "Close frame")) { closePlotCalibration() })
        content.line(button(tr("แคปปกติ • ซ่อนกรอบ", "Capture clean • hide frame")) { openOwn("CaptureConsentActivity") },
            button(tr("แคป Debug • ติด W/กรอบ", "Capture debug • show W/frame")) { openOwn("CaptureConsentActivity", debug = true) })
        content.addView(text(tr("กรอบไม่ส่งคำสั่งเข้าเกม หลังบันทึกให้เลื่อนจอเองและรีเซ็ตหากต้องการวัดแปลงถัดไป", "The frame sends no game input. To measure another plot, pan manually and reset."), 12f, light))
        content.line(button(tr("หยุดฉุกเฉิน / ปิดลอย", "Emergency stop / close overlay"), red) { emergencyStop() })
    }

    private fun refreshPlotReadout() {
        val measurement = livePlot?.measurement() ?: return
        plotReadout?.text = measurement.description(appPrefs.getBoolean("thai", true))
        plotSaveButton?.isEnabled = measurement.valid
    }

    private fun beginPlotCalibration() {
        if (livePlot != null) return
        val packageId = preferences.getString("target", "").orEmpty()
        val launch = try { packageManager.getLaunchIntentForPackage(packageId) }
            catch (_: RuntimeException) { null }
        if (launch == null) {
            clearTarget()
            selectTarget = true
            showOverlay()
            Toast.makeText(this, tr("เลือกแอปเป้าหมายก่อน แล้วเปิด Debug", "Choose the target app, then open Debug"), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            // Only this explicit user action launches an app. No gesture injection.
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            run.pause()
            handler.removeCallbacks(ticker)
            expanded = false
            selectTarget = false
            livePlot = LivePlotOverlay(overlayContext, windowManager, ::refreshPlotReadout)
            showOverlay()
        } catch (_: RuntimeException) {
            livePlot?.hide()
            livePlot = null
            openFailed()
            showOverlay()
        }
    }

    private fun closePlotCalibration() {
        livePlot?.hide()
        livePlot = null
        showOverlay()
    }

    private fun copyPlot() {
        val measurement = livePlot?.measurement() ?: return
        try {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("WutFlow plot geometry", measurement.json()))
            Toast.makeText(this, tr("คัดลอกค่า px และพิกัดแล้ว", "Pixel and normalized coordinates copied"), Toast.LENGTH_SHORT).show()
        } catch (_: RuntimeException) {
            Toast.makeText(this, tr("คัดลอกไม่ได้ กรุณาลองใหม่", "Could not copy. Try again."), Toast.LENGTH_SHORT).show()
        }
    }

    private fun savePlot() {
        val measurement = livePlot?.measurement() ?: return
        if (!measurement.valid) return
        val id = UUID.randomUUID().toString()
        val target = preferences.getString("target_label", "").orEmpty().take(40)
        val viewport = CalibrationViewport(
            id = id,
            name = ("Live plot " + (if (target.isEmpty()) "" else target + " ") +
                measurement.viewport.displayWidth + "×" + measurement.viewport.displayHeight).take(48),
            referenceId = null,
            width = measurement.viewport.displayWidth,
            height = measurement.viewport.displayHeight,
            groups = listOf(CalibrationGroup(UUID.randomUUID().toString(), "Plot 1", measurement.quad, rows = 1, columns = 1))
        )
        val saved = runCatching {
            val store = CalibrationStore(this)
            store.update { book -> book.copy(viewports = book.viewports + viewport) }
            store.load().viewports.any { it.id == id }
        }.getOrDefault(false)
        Toast.makeText(this, if (saved) tr("บันทึกกรอบแปลงแล้ว • ไม่มีภาพแนบ", "Plot saved • no screenshot attached")
            else tr("บันทึกไม่สำเร็จ ตรวจพื้นที่ในคลัง Calibration", "Could not save. Check space in Calibration library."), Toast.LENGTH_SHORT).show()
    }

    private fun profileLabel() = when (profile) {
        0 -> tr("โปรไฟล์: ตัวอย่างฟาร์ม", "Profile: demo farm")
        1 -> tr("โปรไฟล์: ลำดับ P0 ที่บันทึก", "Profile: saved P0 sandbox plan")
        else -> tr("โปรไฟล์: Hay Day • อ่านอย่างเดียว", "Profile: Hay Day • read-only")
    }

    private fun startRun() {
        if (profile == 2) { openOwn("HayDayProfileActivity", directHayDay = true); return }
        if (run.status == OverlayRunStatus.PAUSED) {
            run.resume()
        } else {
            val plan = if (profile == 0) WorkflowPlan(listOf(FarmAction.PLANT, FarmAction.WAIT, FarmAction.HARVEST))
                else WorkflowPlan.decode(appPrefs.getString("saved_workflow", "").orEmpty())
            if (plan == null || plan.actions.isEmpty()) {
                Toast.makeText(this, tr("บันทึกลำดับ P0 ในหน้าฟาร์มจำลองก่อน", "Save a P0 plan on the farm sandbox page first"), Toast.LENGTH_SHORT).show()
                return
            }
            if (!run.start(plan)) return
        }
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        refreshStatus()
    }

    private fun refreshStatus() {
        val running = run.status == OverlayRunStatus.RUNNING
        val paused = run.status == OverlayRunStatus.PAUSED
        val state = when (run.status) {
            OverlayRunStatus.IDLE -> tr("พร้อม", "Ready")
            OverlayRunStatus.RUNNING -> tr("กำลังทดลอง", "Sandbox running")
            OverlayRunStatus.PAUSED -> tr("พัก", "Paused")
            OverlayRunStatus.STOPPED -> tr("หยุดแล้ว", "Stopped")
            OverlayRunStatus.COMPLETE -> tr("เสร็จสิ้น", "Finished")
            OverlayRunStatus.FAILED -> tr("หยุด: ขั้นตอนไม่สำเร็จ", "Stopped at failed step")
        }
        val next = run.plan.actions.getOrNull(run.completed)?.name.orEmpty()
        statusView?.text = if (profile == 2) tr("โหมดคำแนะนำ • ไม่มีการแตะเกม", "Advice only • no game touches")
            else state + " • " + run.completed + "/" + run.plan.actions.size +
                if (running || paused) " • " + next else run.failure?.let { " • " + it.name }.orEmpty()
        startButton?.text = if (profile == 2) tr("เปิดโปรไฟล์", "Open profile")
            else if (paused) tr("ทำต่อ", "Resume") else tr("เริ่ม", "Start")
        startButton?.isEnabled = !running
        pauseButton?.isEnabled = running
        stopButton?.isEnabled = running || paused
        profileButton?.isEnabled = !running && !paused
        profileButton?.text = profileLabel()
    }

    private fun refreshMetrics() {
        val label = metricsView ?: return
        val now = SystemClock.elapsedRealtime()
        val processCpu = Process.getElapsedCpuTime()
        val elapsed = now - wallTime
        if (elapsed < 500L) {
            label.text = tr("กำลังวัด CPU / RAM…", "Measuring CPU / RAM…")
            return
        }
        val usage = ((processCpu - cpuTime) * 100L / elapsed).coerceAtLeast(0L)
        cpuTime = processCpu
        wallTime = now
        label.text = tr("CPU โปรเซส (เทียบ 1 คอร์): ", "Process CPU (one-core scale): ") + usage + "%" +
            "\n" + tr("RAM โปรเซส PSS: ", "Process RAM PSS: ") + Debug.getPss() / 1024 + " MB" +
            "\n" + tr("วิเคราะห์ภาพต่อเนื่อง: ปิด • จับภาพครั้งเดียวเมื่อสั่ง", "Continuous image analysis: off • capture on demand")
    }

    private fun openMain(page: Int = -1) {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (page >= 0) intent.putExtra(EXTRA_PAGE, page)
        try { startActivity(intent) } catch (_: RuntimeException) { openFailed() }
        expanded = false
        selectTarget = false
        showOverlay()
    }

    private fun openOwn(name: String, directHayDay: Boolean = false, debug: Boolean = false) {
        val intent = Intent().setClassName(packageName, packageName + "." + name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (name == "FlowStudioActivity" || name == "HayDayProfileActivity")
            intent.putExtra("thai", appPrefs.getBoolean("thai", true))
        if (name == "HayDayProfileActivity") intent.putExtra("openHayDay", directHayDay)
        val capture = name == "CaptureConsentActivity"
        var token = 0L
        if (capture) {
            if (ScreenCaptureService.requestShot(this,if(debug) CaptureMode.DEBUG else CaptureMode.NORMAL)) return
            if (ScreenCaptureService.captureInProgress) {
                Toast.makeText(this, tr("กำลังขอสิทธิ์หรือแคปภาพอยู่", "Consent or capture already in progress"), Toast.LENGTH_SHORT).show()
                return
            }
            token = captureGate.requestConsent() ?: return
            // Distinct short-lived task preserves the underlying foreground app.
            intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                .putExtra(CaptureConsentActivity.EXTRA_FROM_OVERLAY, true)
                .putExtra(CaptureConsentActivity.EXTRA_DEBUG_CAPTURE, debug)
                .putExtra(EXTRA_CONSENT_TOKEN, token)
        }
        try {
            startActivity(intent)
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
            val bounds = geometry ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    originX = current.x; originY = current.y
                    dragged = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX; val dy = event.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) dragged = true
                    if (dragged) {
                        val point = bounds.clamp(originX + dx.toInt(), originY + dy.toInt())
                        current.x = point.x; current.y = point.y
                        updateLayout(current)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragged) {
                        var p = bounds.normalize(OverlayPoint(current.x, current.y), position())
                        if (!expanded && preferences.getBoolean("dock", false)) p = bounds.dock(p)
                        savePosition(p)
                        val point = bounds.project(p)
                        current.x = point.x; current.y = point.y
                        updateLayout(current)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                    true
                }
                else -> true
            }
        }
    }

    private fun updateLayout(layout: WindowManager.LayoutParams) {
        currentView?.let {
            try { windowManager.updateViewLayout(it, layout) } catch (_: RuntimeException) { emergencyStop() }
        }
    }

    companion object {
        const val DEBUG_MODE = "debug_mode"
        private const val EXTRA_CROP = "timer_crop"
        // Registered only while the activity is resumed. All access is on the main looper.
        private val listeners = mutableSetOf<() -> Unit>()
        fun observe(listener: () -> Unit) { listeners.add(listener) }
        fun unobserve(listener: () -> Unit) { listeners.remove(listener) }
        private fun notifyState() { listeners.toList().forEach { it() } }
        fun currentTimer(): CropTimer? = active?.takeUnless { it.stopping }?.timer

        private const val CHANNEL = "wutflow_overlay"
        private const val NOTIFICATION_ID = 1201
        private const val ACTION_EMERGENCY = "com.wutflow.app.overlay.EMERGENCY"
        const val EXTRA_PAGE = "com.wutflow.app.overlay.PAGE"
        const val EXTRA_CONSENT_TOKEN = "com.wutflow.app.overlay.CONSENT_TOKEN"
        private val captureGate = OverlayCaptureGate()
        @Volatile private var active: FloatingOverlayService? = null

        fun hasPermission(context: Context): Boolean = Settings.canDrawOverlays(context)
        fun permissionIntent(context: Context) = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + context.packageName))
        fun start(context: Context, crop: Crop? = null): Boolean {
            if (!hasPermission(context)) return false
            return try {
                context.startForegroundService(Intent(context, FloatingOverlayService::class.java).apply {
                    if (crop != null) putExtra(EXTRA_CROP, crop.name)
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
                service.currentView?.isAttachedToWindow == true && service.livePlot?.isAttached() != false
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
