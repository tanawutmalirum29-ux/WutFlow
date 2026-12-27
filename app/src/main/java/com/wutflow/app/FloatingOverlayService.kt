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
import kotlin.math.roundToInt

/**
 * User-started native overlay. The farm picker only consumes a touch when explicitly armed.
 */
class FloatingOverlayService : Service() {
    private val handler = Handler(Looper.getMainLooper())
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
    private var metricsView: TextView? = null
    private var livePlot: LivePlotOverlay? = null
    private var farmOverlay: FarmOverlay? = null
    private var farmViewport: LivePlotViewport? = null
    private var picking = false
    private var group: Set<FarmCell>? = null
    private var selectedCell: FarmCell? = null
    private var pendingEdit: FarmCell? = null
    private var draft = FarmObject(Place.PLOT)
    private var showGuides = false
    private var requiresLabel = false
    private var registryPage = -1
    private val farmWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var savedFarm: FarmPlan? = null
    private var saving = false
    private var stagedFarm: FarmPlan? = null
    private var opening = true
    private var wizard = false
    private var intro = false
    private var farChecked = false
    private var lastSurvey = 0L
    private var mini: SurveyMap? = null
    private var wheatPage = -1
    private var publication: Button? = null
    private var reviewMove: Button? = null
    private var showDirection = false
    private val mapClock = object : Runnable {
        override fun run() {
            if (stopping || !mapping || !expanded || plotReadout == null) return
            updateMapStatus()
            handler.postDelayed(this,400)
        }
    }
    private var lastMapFrame = 0L
    private var lastDrift = 0L
    private val mapping get() = harvest?.mode == HarvestMode.MAP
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
    private var pendingLaunchToken = 0L
    private var cpuTime = 0L
    private var wallTime = 0L
    private val ink = Color.rgb(16, 38, 33)
    private val green = Color.rgb(30, 121, 83)
    private val cream = Color.rgb(232, 246, 237)
    private val light = Color.rgb(181, 220, 197)
    private val red = Color.rgb(170, 43, 38)

    private var debugMode = false
    private var showMapDetail = false
    private var choosing = false
    private var harvest: HarvestRequest? = null
    private var result: String? = null
    private var session: GeneralSession? = null
    private val thai get() = appPrefs.getBoolean("thai", true)
    private val repeatHarvest get() = preferences.getBoolean("repeat_harvest", true)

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
            val plan = savedFarm
            if (opening && foreground && !debugMode && !expanded && livePlot==null && !intro &&
                harvest==null && !captureHidden && !ScreenCaptureService.active &&
                !ScreenCaptureService.captureInProgress && session?.active!=true &&
                plan?.restorable==true && preferences.getBoolean("resume_farm",true) &&
                resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE &&
                HarvestAccess.foreground()) {
                opening = false
                lockFarm(plan)
            }
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        captureHidden = captureGate.isSuspended()
        active = this
        if (VisionBrain.state == null) VisionBrain.refresh(applicationContext)
        pendingEdit = nextEdit
        nextEdit = null
        farmWorker.execute {
            val plan = runCatching { FarmStore(this).use { it.load() } }.getOrNull()
            val staged = runCatching { FarmStore(this,FarmStore.DRAFT).use { it.load() } }.getOrNull()
            handler.post {
                if (!stopping && (plan!=null || staged!=null)) {
                    savedFarm = plan
                    stagedFarm = staged?.takeUnless { it.mapId==plan?.mapId }
                    if (expanded && !captureHidden && livePlot == null && harvest == null) showOverlay()
                }
            }
        }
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
            if (intent == null || debugMode != appPrefs.getBoolean(DEBUG_MODE, false)) {
                emergencyStop()
                return START_NOT_STICKY
            }
            if (!debugMode) {
                session = GeneralSession(applicationContext) {
                    if (!stopping && expanded && !captureHidden) showOverlay()
                }.also { it.resume() }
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
            notifyState()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (harvest != null) stopHarvest(tr("หน้าจอเปลี่ยน • หยุดแล้ว", "Screen changed. Stopped."))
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
        session?.destroy()
        session = null
        farmWorker.shutdown()
        super.onDestroy()
    }

    private fun tooHot() = Build.VERSION.SDK_INT >= 29 &&
        power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

    private fun emergencyStop() {
        if (stopping) return
        stopping = true
        handler.removeCallbacksAndMessages(null)
        livePlot?.hide()
        livePlot = null
        detachWindow()
        stopCapture()
        stopSelf()
    }

    // Explicit component in this app. Capture service releases its MediaProjection on destruction.
    private fun stopCapture() {
        clearFarm()
        harvest = null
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
        farmOverlay?.hide()
        livePlot?.hide()
        detachWindow()
    }

    private fun restoreCapture() {
        if (stopping || !captureHidden || captureGate.isSuspended()) return
        handler.removeCallbacks(recoverPendingLaunch)
        pendingLaunchToken = 0L
        captureHidden = false
        debugCaptureVisible = false
        if (harvest != null && !ScreenCaptureService.active) {
            clearFarm()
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
        metricsView = null
        handler.removeCallbacks(mapClock)
        plotReadout = null
        mini = null
        publication = null
        reviewMove = null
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
        minHeight = dp(48)
        minimumHeight = dp(48)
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
            row.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) marginStart = dp(4)
            })
        addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
    }

    private fun showOverlay() {
        if (!foreground || stopping || (!debugCaptureVisible && (captureHidden || captureGate.isSuspended()))) return
        try {
            val activeRequest = harvest
            if (activeRequest?.mode == HarvestMode.LEARN) {
                // A confirmed reference must contain no controls, handles or grid lines.
                farmOverlay?.hide()
                livePlot?.hide()
                detachWindow()
                activeRequest.cleanAfter = SystemClock.elapsedRealtime()+320
                activeRequest.wake?.invoke()
                return
            }
            if (mapping) {
                val request = requireNotNull(harvest)
                val view = farmOverlay ?: FarmOverlay(overlayContext, windowManager,
                    requireNotNull(farmViewport), thai, ::onCellPicked).also { farmOverlay = it }
                view.update(requireNotNull(request.farm), request.reading, request.detected, request.emptySoil, request.survey)
                view.preview(selectedCell?.let { it to draft },group.orEmpty())
                val grid = !request.preview && request.scanning==0 && (showGuides || picking || selectedCell!=null)
                if (grid!=request.gridVisible) request.cleanAfter = SystemClock.elapsedRealtime()+320
                request.gridVisible = grid
                if (request.gridVisible) view.show(picking) else view.hide()
            } else farmOverlay?.hide()
            if (harvest == null) livePlot?.show(allowDragging = !debugCaptureVisible)
            replaceWindow()
            if (mapping && expanded && plotReadout != null) handler.postDelayed(mapClock,400)
            if (expanded || picking || showGuides || harvest?.mode != HarvestMode.MAP) harvest?.wake?.invoke()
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
        val panelHeight = when {
            !expanded -> listOf(48,56,64)[scale]
            debugMode || mapping || livePlot != null -> 520
            choosing -> 348
            savedFarm != null || stagedFarm != null -> 520
            (session?.selected as? QuickProfile.Harvest)?.area?.centers?.isNotEmpty() == true -> 472
            else -> 424
        }
        val height = min(screenHeight,dp(panelHeight))
        val bounds = OverlayBounds(screenWidth, screenHeight, width, height)
        var p = position()
        if (!expanded && preferences.getBoolean("dock", false)) p = bounds.dock(p)
        val point = bounds.project(p)
        val layout = WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            (if (mapping && expanded && selectedCell != null && enteringName) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                (if (mapping && !expanded && !picking) WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0) or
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
            refreshMetrics()
            refreshPlotReadout()
        } catch (_: RuntimeException) {
            emergencyStop()
        }
    }

    private fun buildBubble(): View {
        val running = harvest != null && !mapping
        val edit = livePlot != null && !mapping && !running && !debugMode
        return button(if (running) "■" else if (edit) tr("W\nปรับ","W\nEdit") else "W", if (running) red else ink) {
            if (running) stopHarvest(tr("หยุดแล้ว", "Stopped"))
            else {
                expanded = true
                harvest?.scanning = 0
                val multi = group
                if (multi != null) {
                    val selection = FarmObject.group(multi)
                    val plan = harvest?.farm
                    if (selection != null && plan != null && (plan.places.containsKey(selection.first) ||
                            plan.put(selection.first,selection.second) == null)) {
                        result = tr("เลือกทับจุดเดิม • แตะจุดเดิมเพื่อแก้ไข","Selection overlaps a saved item. Edit that item instead.")
                    } else if (selection != null) {
                        selectedCell = selection.first
                        draft = selection.second
                        identify(selection.first)
                    }
                    group = null
                }
                picking = false
                selectTarget = false
                choosing = false
                showOverlay()
            }
        }.apply {
            textSize = if (mapping || edit) 13f else 23f
            background = rounded(if (running) red else ink, 40)
            contentDescription = if (running) tr("WutFlow หยุดทำงาน", "WutFlow stop")
                else tr("WutFlow เปิดแผงควบคุม ลากเพื่อย้าย", "WutFlow open controls, drag to move")
            dragHandle(this)
        }
    }

    private fun stopHarvest(reason: String) {
        updateFieldPosition(harvest)
        result = reason
        expanded = true
        stopCapture()
        showOverlay()
    }

    private fun startHarvest(profile: QuickProfile.Harvest, mode: HarvestMode = HarvestMode.AUTO, farm: FarmPlan? = null,
                             preview: Boolean = false) {
        opening = false
        if (harvest != null || (mode == HarvestMode.MAP) != (farm != null)) return
        if (mode != HarvestMode.PLANT && mode != HarvestMode.MAP && debugMode != (mode != HarvestMode.AUTO)) return
        if (mode == HarvestMode.PLANT && profile.area.centers.isEmpty()) return
        result = when {
            mode != HarvestMode.INSPECT && !HarvestAccess.connected -> tr("เปิดการช่วยเหลือพิเศษให้ WutFlow ก่อน", "Enable WutFlow in Accessibility settings first.")
            mode != HarvestMode.INSPECT && !HarvestAccess.foreground() -> tr("เปิด Hay Day ก่อน • ทำงานในเกมเท่านั้น", "Open Hay Day first. Only available in-game.")
            resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE ->
                tr("หมุนเกมเป็นแนวนอน", "Switch to landscape.")
            ScreenCaptureService.active || ScreenCaptureService.captureInProgress ->
                tr("รอให้การจับภาพเดิมหยุดก่อน", "Wait for the previous capture to stop.")
            else -> null
        }
        if (result != null) { showOverlay(); return }
        harvest = HarvestRequest(profile.area, mode == HarvestMode.AUTO && repeatHarvest, thai, mode, farm)
        if (mode==HarvestMode.MAP && farm!=null) harvest?.apply {
            this.preview = preview
            staging = !preview && farm.mapId!=savedFarm?.mapId
            restoring = !preview && (!staging || farm.mapId==stagedFarm?.mapId)
            if (!restoring && !preview) boardHint = livePlot?.board
            activeUntil = SystemClock.elapsedRealtime()+6500L
        }
        livePlot?.showDetected(emptySet())
        expanded = false
        openOwn(CaptureConsentActivity::class.java, live = true)
        if (!captureHidden) {
            clearFarm()
            harvest = null
            expanded = true
            result = tr("เปิดหน้าขอสิทธิ์ไม่ได้", "Could not open screen consent.")
            showOverlay()
        }
    }

    private fun profileName(profile: QuickProfile) = when (profile) {
        is QuickProfile.Harvest -> profile.area.title(thai)
        is QuickProfile.Observe -> tr("ภาพล่าสุด • ", "Last image • ") + profile.flow.name
        is QuickProfile.Inspect -> tr("ภาพล่าสุด • ", "Last image • ") + (profile.name ?: "Hay Day")
    }

    private fun toggle(title: String, checked: Boolean, change: (Boolean) -> Unit) =
        android.widget.Switch(overlayContext).apply {
            minHeight = dp(48)
            minimumHeight = dp(48)
            text = title
            setTextColor(cream)
            textSize = 14f
            setPadding(dp(7),0,dp(7),0)
            background = rounded(Color.rgb(34,65,56))
            isChecked = checked
            setOnCheckedChangeListener { _, value -> change(value) }
        }

    private fun buildGeneral(content: LinearLayout) {
        val panel = session ?: return
        if (intro) {
            content.addView(text(tr("1 / 7  ตรวจหน้าฟาร์ม","1 / 7  Check farm view"),16f,light))
            content.addView(text(tr("เปิดฟาร์มแนวนอน ปิดเมนูและร้านค้า เลื่อนให้เห็นป้ายกับแปลงดิน เลือกซูมที่ต้องการแล้วหยุดภาพไว้",
                "Open your farm in landscape. Close menus, show the board and a plot, choose a zoom and hold still.")))
            content.line(button(tr("ตรวจจอและค้นหาป้าย","Check screen and find board")) { startSetup() })
            content.addView(text(result ?: tr("Android จะขอแชร์จอเพื่ออ่านภาพ คุณเป็นผู้เลื่อนและซูมเกมเอง",
                "Allow Android screen sharing. You control all game movement."),12f,light))
            content.line(button(tr("ตั้งค่าสิทธิ์","Permissions")) { openMain() },
                button(tr("ยกเลิก","Cancel"),red) { intro=false; result=null; showOverlay() })
            return
        }
        if (choosing) {
            content.line(button(tr("‹ กลับ", "‹ Back")) { choosing = false; showOverlay() })
            for (profile in panel.profiles) {
                val selected = profile == panel.selected
                content.line(button(profileName(profile), if (selected) green else Color.rgb(42,75,65)) {
                    choosing = false
                    result = null
                    if (profile == panel.selected) showOverlay() else panel.select(profile)
                })
            }
            return
        }
        val profile = panel.selected
        if (!panel.active && !panel.loading) {
            addSavedFarm(content)
            content.line(button(if (savedFarm==null) tr("ตั้งค่าฟาร์มครั้งแรก","First farm setup")
                else tr("ตั้งค่าผังใหม่แยกจากผังเดิม","Set up a separate draft"),Color.rgb(16,95,146)) {
                opening=false; intro=true; result=null; showOverlay()
            })
            content.line(button(tr("วางผังฟาร์ม", "Map farm")) { beginField() },
                button(tr("ครอบป้าย", "Frame board"), Color.rgb(16,95,146)) { beginField(boardFirst = true) })
        }
        content.line(button(profileName(profile) + "   ▾") {
            choosing = true
            showOverlay()
        }.apply {
            isEnabled = !panel.loading && !panel.active
            contentDescription = tr("เลือกโปรไฟล์", "Choose a profile") + " • " + profileName(profile)
        })
        if (profile is QuickProfile.Harvest) {
            content.line(toggle(tr("เก็บเกี่ยวอัตโนมัติ", "Auto harvest"), harvest != null) {
                if (it) startHarvest(profile) else stopHarvest(tr("หยุดแล้ว", "Stopped"))
            }.apply { isEnabled = !panel.loading })
            content.line(toggle(tr("เก็บต่อเนื่อง", "Keep harvesting"), repeatHarvest) {
                preferences.edit().putBoolean("repeat_harvest",it).apply()
            })
            if (profile.area.centers.isNotEmpty()) {
                content.line(button(tr("ตรวจปลูก • ข้าวสาลี", "Check & sow wheat"),green) {
                    startHarvest(profile,HarvestMode.PLANT)
                }.apply { isEnabled = !panel.loading })
            }
        } else {
            content.line(toggle(tr("ตรวจภาพที่บันทึกไว้", "Inspect saved image"), panel.active) {
                if (it) panel.startLocal() else { panel.pause(); showOverlay() }
            })
        }
        content.addView(text(result ?: panel.status(thai), 12f, light).apply {
            setPadding(dp(3),dp(6),dp(3),0)
        })
        if (savedFarm!=null) content.line(toggle(tr("กู้ผังเมื่อเปิด W","Restore when W starts"),
            preferences.getBoolean("resume_farm",true)) { preferences.edit().putBoolean("resume_farm",it).apply() })
        if (profile is QuickProfile.Harvest && !HarvestAccess.connected) {
            content.line(button(tr("ตั้งค่าสิทธิ์", "Permissions")) { openMain() },
                button(tr("ปิด W", "Close W"),red) { emergencyStop() })
        } else content.line(button(tr("ปิด W", "Close W"),red) { emergencyStop() })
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
        if (mapping) {
            buildFarmControls(content)
        } else if (!debugMode && livePlot == null) {
            buildGeneral(content)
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
            result?.let { content.addView(text(it, 13f,light)) }
            content.addView(text("Debug  ·  " + tr("เครื่องมือจับภาพ", "Capture tools"), 14f, light))
            content.line(button(tr("หยุดฉุกเฉิน / ปิดลอย", "Emergency stop / close overlay"), red) { emergencyStop() })
            content.line(button(tr("Debug • กรอบแปลงเดียว", "Debug • single plot frame")) { beginPlotCalibration() },
                button(tr("กรอบแปลงใหญ่", "Field grid")) { beginField() })
            addSavedFarm(content)
            content.line(button(tr("ความจำ AI","AI memory")) { openOwn(VisionMemoryActivity::class.java) },
                button(tr("เทียบซูม 2 ภาพ","Compare zoom")) { openOwn(ZoomCheckActivity::class.java) })
            content.line(button(tr("แคปปกติ • ซ่อน W", "Capture clean • hide W")) { openOwn(CaptureConsentActivity::class.java) },
                button(tr("แคป Debug • ติด W", "Capture debug • show W")) { openOwn(CaptureConsentActivity::class.java, debug = true) })
            content.line(button(tr("หยุดสิทธิ์แคปภาพ", "End capture session")) { ScreenCaptureService.stopSession(this) })
            content.line(button(tr("คลังภาพ / ROI", "Image library / ROI")) { openOwn(CaptureStudioActivity::class.java) },
                button("Flow Studio") { openOwn(FlowStudioActivity::class.java) })
            content.line(button(tr("แอปหลัก", "Main app")) { openMain() },
                button("Hay Day") { openOwn(HayDayProfileActivity::class.java) })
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

    private fun addSavedFarm(content: LinearLayout) {
        savedFarm?.let { saved ->
            content.line(button(tr("เปิดผังเดิมและหาตำแหน่ง", "Open and locate saved farm")) { lockFarm(saved) })
            if (!saved.restorable) content.addView(text(tr("หลักฐานเดิมไม่พอ • สร้างร่างใหม่เพื่อเพิ่มป้ายหรือสองอาคาร",
                "Insufficient anchors. Set up a draft with a board or two buildings."),12f,light))
        }
        stagedFarm?.takeIf { it.restorable }?.let { plan ->
            content.line(button(tr("สอนต่อจากร่าง","Resume draft")) { lockFarm(plan) })
        }
    }

    private fun startSetup() {
        val frame = LivePlotOverlay(overlayContext,windowManager,::refreshPlotReadout)
        if (!frame.beginGrid()) {
            result=tr("เปิดเกมแนวนอนก่อน","Use landscape first")
            showOverlay()
            return
        }
        val v=frame.measurement().viewport
        lockFarm(FarmPlan(requireNotNull(frame.field()),v.displayWidth.toDouble()/v.displayHeight),preview=true)
    }

    private fun useZoom(manual: Boolean) {
        val reading = harvest?.reading
        if (!cameraReady() || reading==null) {
            result=tr("ปิดหน้าต่างบังแล้วรอภาพนิ่ง","Clear the view and hold still")
            updateMapStatus()
            return
        }
        val board=reading.visible
        stopCapture()
        intro=false
        wizard=true
        farChecked=false
        expanded=true
        val editor=LivePlotOverlay(overlayContext,windowManager,::refreshPlotReadout)
        livePlot=editor
        if (!manual && board!=null) editor.returnToBoard(board) else editor.editBoard()
        result=null
        showOverlay()
    }

    private fun lockFarm(farm: FarmPlan, preview: Boolean = false) {
        val viewport = (livePlot ?: LivePlotOverlay(overlayContext, windowManager, {})).measurement().viewport
        val grid = farm.field
        val data = LivePlotMeasurement(viewport, grid.outer, grid.rows, grid.columns)
        if (!data.valid || !farm.usable || abs(viewport.displayWidth.toDouble()/viewport.displayHeight/farm.aspect-1) > .04) {
            result = tr("ตรวจขนาดช่องและสัดส่วนจอแนวนอน", "Check the cell size and landscape aspect ratio.")
            showOverlay()
            return
        }
        farmViewport = viewport
        showGuides = false
        startHarvest(QuickProfile.Harvest(data.area().copy(aspect = farm.aspect)), HarvestMode.MAP, farm,preview)
    }

    private fun clearFarm() {
        harvest?.let { persistSurvey(it,force=true) }
        lastSurvey=0L
        wheatPage = -1
        showDirection = false
        farmOverlay?.hide()
        farmOverlay = null
        farmViewport = null
        lastMapFrame = 0L
        registryPage = -1
        group = null
        selectedCell = null
        picking = false
        showGuides = false
        showMapDetail = false
    }

    private fun updateFieldPosition(request: HarvestRequest?) {
        val editor = livePlot ?: return
        val grid = editor.field() ?: return
        val state = request?.reading ?: return
        val pose = state.pose
        // Never clamp an off-screen or unverified field back onto unrelated on-screen cells.
        if (state.pendingBoard != null) {
            editor.returnToBoard(state.pendingBoard)
            return
        }
        if (!state.stable || !state.calibrated || pose == null || !editor.restore(grid.copy(seed = pose.project(grid.seed)))) {
            editor.hide()
            livePlot = null
        } else editor.clearBoard()
    }

    private fun cameraReady() = harvest?.reading?.ready == true && harvest?.verification?.blocked != true &&
        SystemClock.elapsedRealtime() - lastMapFrame < 800 && HarvestAccess.foreground()

    private fun onCellPicked(cell: FarmCell?) {
        if (!mapping || !picking || stopping) return
        val multi = group
        if (multi != null && cell != null && cameraReady()) {
            group = if (cell in multi) multi-cell else if (multi.size < 512) multi+cell else multi
            farmOverlay?.preview(null,group.orEmpty())
            updateMapStatus()
            return
        }
        group = null
        picking = false
        if (cell != null && cameraReady()) editObject(cell) else selectedCell = null
        if (selectedCell != null && harvest?.farm?.places?.containsKey(selectedCell) == false)
            identify(requireNotNull(selectedCell))
        result = if (selectedCell == null) tr("ยกเลิกการเลือกช่องแล้ว", "Cell selection cancelled") else null
        expanded = true
        showOverlay()
    }

    private fun editObject(cell: FarmCell) {
        val farm = harvest?.farm ?: return
        val origin = farm.owner(cell) ?: cell
        enteringName = false
        selectedCell = origin
        draft = farm.places[origin] ?: FarmObject(Place.PLOT)
        harvest?.recognition = null
        requiresLabel = false
        registryPage = -1
        result = null
    }

    private fun identify(cell: FarmCell) {
        val request = harvest ?: return
        if (!mapping) return
        request.recognition = null
        enteringName = false
        request.recognizing = draft
        request.learning = cell
        request.mode = HarvestMode.LEARN
        requiresLabel = true
        expanded = false
    }

    private fun setPlace(cell: FarmCell, item: FarmObject?, compareOnly: Boolean = false, moveFrom: FarmCell? = null) {
        val request = harvest ?: return
        val plan = request.farm ?: return
        val updated = if (moveFrom == null) plan.put(cell,item) else
            if (cell in plan.places || moveFrom !in plan.places) null else plan.put(moveFrom,null)?.put(cell,item)
        when {
            saving -> result = tr("กำลังบันทึก…","Saving…")
            request.learned != null -> result = tr("กดบันทึกผังอีกครั้งก่อนแก้จุดอื่น","Retry saving before editing another mark.")
            item != null && requiresLabel -> result = tr("เลือกชนิดก่อนยืนยัน","Choose a type before confirming")
            updated == null -> result = tr("ทับสิ่งของอื่นหรือเกินขอบเขต", "Overlapping items or map limit")
            !cameraReady() -> result = tr("รอภาพนิ่งก่อนจำขอบ", "Wait for a steady view")
            item != null && item.cells(cell).any {
                !CalibrationGeometry.valid(requireNotNull(request.reading?.pose).project(updated.field.cell(it.col,it.row)))
            } ->
                result = tr("เลื่อนให้เห็นขอบครบทุกด้าน", "Bring the entire footprint into view")
            else -> {
                selectedCell = null
                if (!compareOnly) {
                    request.checked = false
                    request.proposal = null
                }
                if (item != null) {
                    request.relocating = moveFrom
                    request.compareOnly = compareOnly
                    request.pendingFarm = updated
                    request.learning = cell
                    request.focus = null
                    request.mode = HarvestMode.LEARN
                    expanded = false
                } else {
                    request.farm = updated
                    saveFarm(request)
                }
            }
        }
        showOverlay()
    }

    private fun persistSurvey(owner: HarvestRequest,force: Boolean=false) {
        if (owner.preview || saving || (!force && lastMapFrame-lastSurvey<5000)) return
        val farm=owner.farm ?: return
        val snapshot=owner.memory
        if (snapshot.explored.isEmpty()) return
        val staged=owner.staging
        val saved=(if (staged) stagedFarm else savedFarm)?.takeIf { it.mapId==farm.mapId } ?: return
        if (saved.survey===snapshot) return
        val name=owner.database
        lastSurvey=lastMapFrame
        farmWorker.execute {
            val ok=runCatching { FarmStore(this,name).use { it.saveSurvey(saved,snapshot) } }.getOrDefault(false)
            handler.post {
                if (stopping) return@post
                if (ok) {
                    if (staged && stagedFarm===saved) stagedFarm=saved.copy(survey=snapshot)
                    if (!staged && savedFarm===saved) savedFarm=saved.copy(survey=snapshot)
                } else if (harvest===owner) result=tr("บันทึกการสำรวจไม่สำเร็จ","Survey save failed")
            }
        }
    }

    private fun saveFarm(owner: HarvestRequest, note: String? = null, publish: Boolean=false) {
        if (saving) return
        val farm = owner.farm ?: return
        if (owner.preview || !cameraReady() || (publish && (!owner.staging || !owner.checked || owner.learned!=null))) {
            result=tr("รอกล้องนิ่งและยืนยันตำแหน่งก่อนบันทึก","Wait for a verified, steady position")
            updateMapStatus()
            return
        }
        if (owner.boardHint != null && owner.reading?.reference == null) {
            result = tr("รอยืนยันขอบป้ายก่อนบันทึก","Verify the board before saving.")
            updateMapStatus()
            return
        }
        val plan = farm.copy(board=owner.reading?.reference ?: farm.board,survey=SurveyCodec.restrict(farm,owner.memory))
        val name = owner.database
        val staged = owner.staging
        if (!staged && savedFarm?.restorable==true && !plan.restorable) {
            owner.farm=savedFarm
            owner.learned=null
            result=tr("คงผังเดิมไว้ • เพิ่มจุดอ้างอิงก่อนลบหรือแก้จุดนี้","Keep enough landmarks before editing this anchor")
            updateMapStatus()
            return
        }
        val learned = owner.learned
        val comparison = owner.compareOnly
        owner.compareOnly = false
        saving = true
        result = tr("กำลังบันทึก…","Saving…")
        updateMapStatus()
        farmWorker.execute {
            val ok = runCatching {
                FarmStore(this,name).use { db ->
                    if (publish) FarmStore(this).use { it.publish(plan,db) }
                    else if (comparison) db.saveComparison(plan,requireNotNull(learned))
                    else db.save(plan,learned)
                }
            }.isSuccess
            handler.post {
                if (stopping) return@post
                saving = false
                if (owner.learned === learned && (ok || comparison)) owner.learned = null
                if (ok && !comparison) {
                    if (staged && !publish) stagedFarm = plan else savedFarm = plan
                    if (publish) {
                        stagedFarm=null
                        owner.staging=false
                        wizard=false
                        livePlot?.hide()
                        livePlot=null
                    }
                }
                if (owner === harvest && mapping && selectedCell == null && registryPage < 0) {
                    val status = when {
                        !ok -> tr("บันทึกไม่สำเร็จ • ลองบันทึกอีกครั้ง", "Could not save. Retry saving.")
                        publish -> tr("ตั้งค่าเสร็จแล้ว • จะกู้ผังนี้เมื่อเปิด W","Setup complete. W will restore this map.")
                        staged -> tr("เก็บร่างในเครื่องแล้ว","Draft saved locally")
                        !plan.restorable -> tr("บันทึกตำแหน่งแล้ว • ต้องเพิ่มจุดอ้างอิงเพื่อเปิดใหม่",
                            "Saved locations. Add a landmark to reopen.")
                        else -> tr("บันทึกผังแล้ว","Map saved")
                    }
                    result = listOfNotNull(note,status).joinToString(" • ")
                    if (ok && publish) showOverlay() else updateMapStatus()
                }
            }
        }
    }

    private var enteringName = false

    private fun objectEditor(content: LinearLayout, cell: FarmCell) {
        val kind = draft.kind
        val title = (if (requiresLabel) tr("เลือกชนิด","Select type") else draft.label.name(thai)) + "  ${draft.columns}×${draft.rows}  ·  X ${cell.col}  Y ${cell.row}"
        content.addView(text(title + "  ·  " + draft.count + tr(" ช่อง"," cells"),14f,light))
        content.addView(text(result ?: tr("เลือกชนิดด้านล่าง • เริ่มจากช่องบนสุด ขยายตามลูกศร",
            "Choose a type below. Start at the top cell and grow along the arrows."),12f,cream))
        if (harvest?.farm?.places?.containsKey(cell) == true) {
            content.line(button(tr("ค้นหาตำแหน่งบนผัง","Find on farm")) {
                harvest?.proposal = null
                showGuides=false
                harvest?.target = cell
                harvest?.hint = null
                selectedCell = null
                result = null
                expanded = false
                showOverlay()
            })
        }
        val visit=harvest?.memory?.visits?.get(draft.uid)
        val score=harvest?.recognition?.options?.firstOrNull { it.identity==draft.label }?.similarity
        val kindScore=score?.let { "$it/100" } ?: if (harvest?.farm?.places?.containsKey(cell)==true)
            tr("ผู้ใช้ยืนยัน","user confirmed") else "?"
        content.addView(text(tr("ชนิด ","Type ")+kindScore+tr(" · ตำแหน่ง "," · Position ")+
            (visit?.positionScore?.let { "$it/100" } ?: "?")+(visit?.let { " · "+stamp(it.seen) } ?: ""),12f,light))
        content.line(button(tr("ทิศทาง ","Orientation ")+(draft.rotation*90)+"°  ↻") {
            draft=draft.copy(rotation=(draft.rotation+1)%4)
            showOverlay()
        })
        val recognition = harvest?.recognition
        fun choose(id: Identity) {
            enteringName = false
            draft = draft.copy(kind=id.kind,identity=id,anchor=null)
            requiresLabel = false
            result = null
            showOverlay()
        }
        if (!requiresLabel) {
            val identity = draft.label
            content.addView(text(identity.id+" · "+identity.category,12f,light))
            if (identity.states.isNotEmpty()) {
                val state = identity.state.ifEmpty { tr("ระบุสถานะ","Set state") }
                content.line(button(tr("สถานะ • ","State • ") + state + "  ›") {
                    val values = listOf("")+identity.states
                    choose(identity.copy(state=values[(values.indexOf(identity.state)+1)%values.size]))
                })
            }
        }
        if (enteringName) {
            val input = android.widget.EditText(this).apply {
                setSingleLine()
                hint = tr("ชื่อวัตถุ","Object name")
                setTextColor(light)
                setHintTextColor(cream)
                filters = arrayOf(android.text.InputFilter.LengthFilter(60))
            }
            content.addView(input)
            content.line(button(tr("ใช้ชื่อนี้","Use name")) {
                val name = input.text.toString().trim()
                if (name.isNotEmpty() && name.none(Char::isISOControl)) {
                    val base = if (requiresLabel) Identity.local(Place.OTHER) else draft.label
                    choose(base.copy(id="custom."+java.util.UUID.randomUUID(),th=name,en=name))
                }
            },button(tr("ยกเลิก","Cancel")) { enteringName = false; showOverlay() })
            return
        }
        if (debugMode && recognition?.candidates?.isNotEmpty() == true) {
            val scores = text(recognition.candidates.joinToString("\n") {
                it.label.name(thai)+" · cosine "+String.format(java.util.Locale.US,"%.3f",it.cosine)
            },12f,cream)
            scores.visibility = View.GONE
            content.line(button(tr("ดู / ซ่อนคะแนน AI","Show / hide AI scores"),ink) {
                scores.visibility = if (scores.visibility == View.GONE) View.VISIBLE else View.GONE
            })
            content.addView(scores)
        }
        content.line(button(tr("ตั้งชื่อเอง","Custom name")) { enteringName = true; showOverlay() })
        for (candidate in recognition?.candidates.orEmpty()) {
            val id = candidate.label
            content.line(button("AI · "+id.name(thai)+"  "+id.state,
                if (draft.label.id == id.id && !requiresLabel) green else ink) { choose(id) })
        }
        for (option in recognition?.options.orEmpty()) {
            val id = option.identity
            if (recognition?.candidates?.any { it.label.id == id.id } == true) continue
            content.line(button(id.name(thai)+"  "+id.state,
                if (draft.label.id == id.id && !requiresLabel) green else ink) { choose(id) })
        }
        fun resize(x: Int,y: Int) {
            harvest?.recognition = null
            draft = draft.copy(columns=(draft.columns+x).coerceIn(1,20),rows=(draft.rows+y).coerceIn(1,20),anchor=null)
            result = null
            showOverlay()
        }
        if (draft.shape.isEmpty()) content.line(button("↘ −") { resize(-1,0) }, button("↘ +") { resize(1,0) },
            button("↙ −") { resize(0,-1) }, button("↙ +") { resize(0,1) })
        content.line(button(tr("ตรวจชื่อจากภาพ","Identify selection")) { identify(cell); showOverlay() })
        if (draft.anchor?.usable == true) content.line(button(tr("เทียบภาพใหม่ • เก็บภาพอ้างอิงเดิม", "Compare without replacing")) {
            setPlace(cell,draft,compareOnly=true)
        })
        content.line(button(if (kind.weight == 0) tr("ยืนยัน • สอนจำแนกภาพ","Confirm • teach category")
            else tr("ยืนยัน • จำขอบและบันทึกภาพ", "Confirm • learn and save crops")) { setPlace(cell,draft) })
        content.addView(text(tr("W จะซ่อนชั่วคราว เก็บเฉพาะภาพจุดนี้ 3–5 ภาพในเครื่อง",
            "W hides briefly. Only 3–5 cropped views of this object are saved locally."),12f,light))
        content.line(button(tr("ล้างจุด","Remove"),red) { setPlace(cell,null) },
            button(tr("ยกเลิก","Cancel")) { selectedCell = null; result = null; showOverlay() })
        for (row in recognition?.known.orEmpty().chunked(2)) {
            content.line(*row.map { id -> button(id.name(thai),ink) { choose(id) } }.toTypedArray())
        }
        for (row in Place.entries.chunked(3)) {
            content.line(*row.map { place ->
                button(tr(place.th,place.en), if (place == kind) green else Color.rgb(42,75,65)) {
                    requiresLabel = false
                    draft = draft.copy(kind=place,anchor=null,identity=null)
                    result = null
                    showOverlay()
                }
            }.toTypedArray())
        }
    }

    private fun listObjects(content: LinearLayout, farm: FarmPlan) {
        content.line(button(tr("‹ กลับผัง","‹ Back to map")) { registryPage = -1; showOverlay() })
        val items = farm.places.entries.toList()
        if (items.isEmpty()) content.addView(text(tr("ยังไม่มีสิ่งของ", "No objects yet")))
        for ((cell,item) in items.drop(registryPage*8).take(8)) {
            val label = item.label.name(thai) + "  ${item.columns}×${item.rows}  ·  X ${cell.col}  Y ${cell.row}"
            content.line(button(label + if (item.anchor?.usable == true) "  ✓" else "") { editObject(cell); showOverlay() })
        }
        content.line(button("‹") { registryPage--; showOverlay() }.apply { isEnabled = registryPage>0 },
            button("›") { registryPage++; showOverlay() }.apply { isEnabled = (registryPage+1)*8<items.size })
    }

    private fun buildFarmControls(content: LinearLayout) {
        val request = harvest ?: return
        val farm = request.farm ?: return
        if (request.preview) {
            content.addView(text(tr("2 / 7  ยืนยันระยะซูม","2 / 7  Confirm zoom"),16f,light))
            plotReadout = text("",13f).also { content.addView(it) }
            content.addView(text(tr("เมื่อภาพนิ่ง ใช้ระยะนี้เป็น 100% และคงภาพเดิมจนล็อกกริด ให้ป้ายอยู่นอกแผง W",
                "Hold this view through grid alignment. Keep the board clear of W."),12f,light))
            content.line(button(tr("ใช้ระยะนี้ 100% • ดูกรอบป้าย","Set 100% and review board")) { useZoom(false) })
            content.line(button(tr("ปรับกรอบเอง","Manual frame")) { useZoom(true) },
                button(tr("ยกเลิก","Cancel"),red) { stopHarvest(tr("ยกเลิกแล้ว","Cancelled")) })
            return
        }
        if (wheatPage>=0) { wheatList(content,farm,request); return }
        val target = request.target
        val item = farm.places[target]
        if (target != null && item != null) {
            content.addView(text(item.label.name(thai)+"  X ${target.col}  Y ${target.row}",15f,light))
            plotReadout = text("",13f).also { content.addView(it) }
            content.line(button(tr("ยืนยันตำแหน่งที่ย้าย","Confirm moved location")) {
                val hint = request.hint
                if (hint?.moved == true && hint.expected == target && cameraReady() && request.verification?.blocked != true)
                    setPlace(requireNotNull(hint.cell),item.copy(anchor=null),moveFrom=target)
                else {
                    result = tr("ต้องเห็นขอบที่จุดใหม่และจุดอ้างอิงอื่นก่อน","Verify the new edges and an independent landmark first")
                    updateMapStatus()
                }
            })
            content.line(button(tr("จบการค้นหา","End search")) {
                request.target = null
                request.hint = null
                result = null
                showOverlay()
            })
            content.addView(text(tr("ย่อแผงแล้วลากภาพตามลูกศร • เปิดแผงเพื่อยืนยันก่อนบันทึกจุดใหม่",
                "Minimize and drag the scene as indicated. Confirm any change here."),12f,light))
            return
        }
        if (registryPage >= 0) { listObjects(content,farm); return }
        selectedCell?.let { objectEditor(content,it); return }
        content.addView(text((if (request.staging) tr("6 / 7  สำรวจและสอน","6 / 7  Explore and teach")
            else tr("ผังฟาร์ม • อ่านภาพ","Farm · Read only")) + "  ·  ${farm.field.columns}×${farm.field.rows}  ·  " +
            farm.places.size + tr(" จุด", " marks"), 14f, light))
        plotReadout = text("", 13f).also { content.addView(it) }
        reviewMove=button(tr("ตรวจจุดที่อาจย้าย","Review possible move"),Color.rgb(147,89,20)) {
            val proposal=request.proposal ?: return@button
            request.target=proposal.expected
            request.hint=null
            request.proposal=null
            showGuides=false
            result=null
            showOverlay()
        }.also { content.addView(it) }
        mini=SurveyMap(overlayContext).also { content.addView(it,LinearLayout.LayoutParams(-1,dp(106))) }
        if (request.staging) {
            content.addView(text(tr("เก็บป้ายหรือสอนอาคารต่างกัน 2 จุด ย่อ W แล้วเลื่อนเล็กน้อย ให้ยังเห็นจุดอ้างอิง รอภาพนิ่งเพื่อลองกู้ผัง",
                "Keep the board or teach two distinct buildings. Minimize and pan a little with anchors in view. Hold still to test recovery."),12f,light))
            publication=button(tr("7 / 7  ยืนยันใช้ร่างนี้แทนผังเดิม","7 / 7  Confirm and use this draft")) {
                saveFarm(request,publish=true)
            }.also { content.line(it) }
        }
        content.line(button(tr("ตรวจข้าวรายช่อง","Scan wheat")) {
            showGuides=false
            request.survey=null
            request.scanning=1
            request.activeUntil=SystemClock.elapsedRealtime()+8000L
            request.cleanAfter=SystemClock.elapsedRealtime()+320
            result=null
            expanded=false
            showOverlay()
            request.wake?.invoke()
        },button(tr("บัญชีแปลง","Plot history")) { wheatPage=0; showOverlay() })
        content.line(button(tr("ระบุจุด • แตะ 1 ช่อง", "Mark a cell")) {
            if (cameraReady()) {
                picking = true
                expanded = false
                result = null
            } else result = tr("รอให้ภาพนิ่งและเห็นกริดก่อน", "Wait for a steady grid.")
            showOverlay()
        },button(tr("เลือกหลายช่อง", "Pick cells")) {
            if (cameraReady()) {
                picking = true
                group = emptySet()
                expanded = false
                result = null
            } else result = tr("รอภาพนิ่งแล้วลองใหม่","Wait for a steady grid")
            showOverlay()
        })
        content.line(button(if (showGuides) tr("ซ่อนกริด","Hide grid")
            else tr("แสดงกริด","Show grid")) { showGuides = !showGuides; showOverlay() },
            button(if (showDirection) tr("ปิดคำแนะนำ","Stop hints") else tr("นำสำรวจ","Guide me")) {
                showDirection=!showDirection
                if (showDirection) { expanded=false; showGuides=false }
                showOverlay()
            })
        content.line(button(tr("บันทึกผัง","Save map")) { saveFarm(request) },
            button(if (showMapDetail) tr("ซ่อนรายละเอียด","Hide details")
                else tr("ซูมและขอบเขต","Zoom and bounds"),Color.rgb(42,75,65)) {
                showMapDetail = !showMapDetail
                showOverlay()
            })
        content.line(button(tr("รายการสิ่งของ","Objects")) { registryPage = 0; showOverlay() },
            button(tr("ปลดล็อก","Unlock"),red) { stopHarvest(tr("ปลดล็อกแล้ว", "Unlocked")) })
        content.addView(text(tr("ฟ้าแสดงพื้นที่สำรวจ กรอบขาวคือกล้อง • ซ่อนกริดเพื่ออ่านข้าว สีทองสุก เขียวกำลังโต น้ำตาลดินว่าง • ย่อ W แล้วเลื่อนเอง",
            "Blue surveyed, white camera. Hide grid for wheat. Gold ripe, green growing, brown empty. Minimize W and pan manually."),12f,light))
        content.line(button(tr("หยุดฉุกเฉิน / ปิดลอย", "Emergency stop / close overlay"), red) { emergencyStop() })
    }

    private fun stamp(time: Long)=java.text.SimpleDateFormat("dd/MM HH:mm:ss",java.util.Locale.US).format(java.util.Date(time))

    private fun wheatList(content: LinearLayout,farm: FarmPlan,request: HarvestRequest) {
        content.line(button(tr("‹ กลับผัง","‹ Back to map")) { wheatPage=-1; showOverlay() })
        val cells=farm.wheatCells
        content.addView(text(tr("ประวัติ ณ เวลาเปิดหน้านี้ • ","Snapshot of history · ")+cells.size+tr(" ช่อง"," cells"),13f,light))
        val scan=request.survey
        for (cell in cells.drop(wheatPage*8).take(8)) {
            val record=request.memory.crops[cell]
            val state=when(record?.state) {
                WheatVisualState.READY -> tr("สุก","Ripe")
                WheatVisualState.GROWING -> tr("โต","Growing")
                WheatVisualState.EMPTY -> tr("ว่าง","Empty")
                else -> "?"
            }
            val view=when {
                scan==null -> tr("ประวัติ","History")
                cell in scan.outside -> tr("นอกจอ","Offscreen")
                cell in scan.obscured -> tr("บัง","Masked")
                cell in scan.current -> tr("ตรวจแล้ว","Seen")
                else -> "?"
            }
            content.addView(text("X "+cell.col+"  Y "+cell.row+"  ·  $view  ·  "+state+
                (record?.let { " "+it.score+"/100  "+stamp(it.observed) } ?: " —"),12f))
        }
        content.line(button("‹") { wheatPage--; showOverlay() }.apply { isEnabled=wheatPage>0 },
            button("›") { wheatPage++; showOverlay() }.apply { isEnabled=(wheatPage+1)*8<cells.size })
    }

    private fun ownerCanPublish(request: HarvestRequest) = request.learned==null &&
        (request.reading?.reference!=null || request.farm?.restorable==true)

    private fun updateMapStatus() {
        val request = harvest ?: return
        val farm = request.farm ?: return
        val view = farmViewport ?: return
        val state = request.reading
        farmOverlay?.update(farm,state,request.detected,request.emptySoil,request.survey)
        val ready=state?.ready==true && request.verification?.blocked!=true
        mini?.update(farm,request.memory,state?.pose?.takeIf { ready },request.survey)
        reviewMove?.visibility=if (request.proposal!=null && ready) View.VISIBLE else View.GONE
        publication?.isEnabled = request.checked && stagedFarm?.mapId==farm.mapId && !saving &&
            ownerCanPublish(request) && cameraReady()
        val pose = state?.pose
        val zoom = pose?.let { String.format(java.util.Locale.US,"%.1f%%",it.scale*100) } ?: "?"
        if (!expanded) {
            val label = when {
                group != null -> "✓ " + group.orEmpty().size
                picking -> tr("แตะช่อง","Pick")
                state?.calibrated != true -> "?"
                !state.stable -> "…"
                else -> zoom
            }
            val bubble = currentView as? Button ?: return
            val hint = request.hint?.takeIf { ready }
            val title = if (hint != null) when {
                hint.moved -> "W\n?"
                hint.cell != null -> "W\n✓"
                else -> "W\n"+(if (hint.dx>0) "→" else if (hint.dx<0) "←" else "")+
                    (if (hint.dy>0) "↓" else if (hint.dy<0) "↑" else "")
            } else if (request.proposal!=null && ready && !picking) "W\n!"
            else if (showDirection && ready && !picking) "W\n"+request.survey?.direction.orEmpty()
            else if (debugMode || showGuides || picking || !ready || request.staging || state?.zoomOK!=true)
                "W\n$label" else "W"
            if (bubble.text.toString() != title) bubble.text = title
            bubble.setTextColor(if (state?.zoomOK == true) Color.WHITE else Color.rgb(255,189,103))
            return
        }
        fun size(b: BoardFrame) = "${(b.width*view.displayWidth).roundToInt()}×${(b.height*view.displayHeight).roundToInt()}"
        val message = when {
            state == null -> tr("รอภาพเกม…", "Waiting for game…")
            state.blocked -> tr("ปิดเมนูหรือรอโหลดจบ • พักการบันทึก","Close menus or wait for loading. Writes paused.")
            state.level == CalibrationLevel.PENDING -> tr("รอยืนยัน • ให้เห็นป้ายหรืออาคารอีกแห่ง","Pending. Show the board or another building.")
            state.level == CalibrationLevel.CONFLICT -> tr("จุดอ้างอิงขัดกัน • รอยืนยัน","Landmarks disagree. Waiting.")
            pose == null -> tr("หาตำแหน่งอยู่ • ให้เห็นป้ายหรือสองจุดที่จำไว้", "Locating. Show the board or two landmarks.")
            state.pendingBoard != null -> tr("รอตรวจขอบป้าย", "Waiting for board rails")
            !state.calibrated -> tr("ความมั่นใจต่ำ • กลับไปที่จุดอ้างอิง", "Low confidence. Return to a landmark.")
            !state.stable -> tr("กล้องกำลังขยับ", "Camera moving")
            state.visible != null && !state.boardMatched -> tr("ยืนยันกรอบป้ายไม่ได้", "Unconfirmed board size")
            !state.zoomOK && state.scaleSafe -> tr("ปรับกริดตามซูมแล้ว", "Grid scaled to zoom")
            !state.zoomOK -> if (pose.scale > 1) tr("ซูมเกมออก", "Zoom out") else tr("ซูมเกมเข้า", "Zoom in")
            pose.area(request.area) == null -> tr("แปลงพ้นจอบางส่วนหรือทั้งหมด", "Field partly or fully off screen")
            else -> tr("กล้องนิ่ง", "Steady")
        }
        if (request.preview) {
            plotReadout?.text=listOfNotNull(message,if (ready && state?.visible!=null)
                tr("พบป้าย • ตรวจกรอบในขั้นถัดไป","Board found. Review its outline next.")
                else tr("ถ้าไม่พบป้าย จะเปิดกรอบให้ปรับเอง","If absent, adjust the board manually."),result).joinToString("\n")
            return
        }
        val ref = state?.reference
        val board = when {
            ref == null && request.boardHint != null -> tr("ยังไม่ยืนยันป้าย • เลื่อนป้ายเข้าในกรอบฟ้า หรือปลดล็อกเพื่อปรับกรอบ", "Board unverified. Bring it inside the blue frame or unlock to adjust.")
            ref == null -> tr("ยังไม่พบป้าย • จำขอบไว้ ", "No board • stored anchors ") + farm.landmarks.size
            state.boardMatched && state.visible != null ->
                tr("ป้าย ", "Board ") + size(state.visible) + tr(" • เป้า ", " • Target ") + size(ref) + " px"
            else -> tr("เป้าป้าย ", "Board target ") + size(ref) + " px" +
                tr(" • จุดเทียบ ", " • Matches ") + state.matches
        }
        val shift = state?.lastMove?.report(view.displayWidth,view.displayHeight,thai,tap=false)
        val score = state?.let { tr("ความมั่นใจ ", "Confidence ") + it.confidence + "/100  ·  " +
            tr("จุดอ้างอิง ","Anchors ") + it.anchors }
        val since = if (lastMapFrame == 0L) null else {
            val seconds = (SystemClock.elapsedRealtime()-lastMapFrame)/1000.0
            val error = state?.errorFraction?.let { String.format(java.util.Locale.US,"%.1f px",it*view.displayWidth) } ?: "—"
            tr("คลาดเคลื่อน ", "Fit error ") + error + "  ·  " +
                String.format(java.util.Locale.US,"%.1f",seconds) + tr(" วิที่แล้ว"," s ago")
        }
        val detail = showMapDetail || request.target != null
        val explanation = if (detail && state?.boardMatched == true && state.visible != null)
            tr("ป้าย • ฟ้าทึบ = ที่วัดได้  ประเหลือง = 100%","Board • cyan = measured, dashed yellow = 100%")
            else null
        val base=request.memory.rails?.let {
            tr("ฐานป้าย ","Board base ")+String.format(java.util.Locale.US,"X %.1f  Y %.1f",it.col,it.row)
        }
        val coords = pose?.takeIf { ready }?.let {
            val (x,y) = farm.coordinates(CalibrationPoint(500000,500000),it)
            String.format(java.util.Locale.US,"X %.1f   Y %.1f",x,y)
        }
        val fit=state?.fitCells?.let { tr("ค่าคงเหลือ ","Fit ")+String.format(java.util.Locale.US,"%.3f",it)+tr(" ช่อง"," cells") }
        val coverage=tr("สำรวจ ","Seen ")+request.memory.explored.size+tr(" ช่อง"," cells")+
            (if (state?.closure==true) tr(" · พบที่เดิม"," · Revisited") else "")
        val guidance=if (request.staging) {
            if (request.checked) tr("กู้ผังจากอีกมุมผ่านแล้ว","Reopen check passed")
            else tr("รอตรวจจากอีกมุม","Waiting for a second view")
        } else null
        val scale=when {
            !ready -> null
            state.zoomOK -> tr("ใกล้ 100%","Near 100%")
            else -> if (requireNotNull(state.pose).scale>1) tr("ซูมออกเพื่อคืน 100%","Zoom out to 100%")
                else tr("ซูมเข้าเพื่อคืน 100%","Zoom in to 100%")
        }
        val scan=if (request.gridVisible) tr("ซ่อนกริดเพื่ออ่านข้าว","Hide grid to read crops")
            else request.survey?.takeIf { ready }?.summary(thai)
        val timing=request.timing
        val latency=tr("พบครั้งแรก ","First fix ")+(timing.firstFix ?: "—")+
            tr(" · กู้ล่าสุด "," · Last recovery ")+(timing.recovered ?: "—")+" ms"
        val move = request.proposal?.takeIf { ready }?.let { proposal ->
            farm.places[proposal.expected]?.label?.name(thai)?.let { it+" · "+proposal.message(thai) }
        }
        val warning = request.verification?.takeIf { it.blocked || detail }?.report(thai)
        plotReadout?.text = listOfNotNull("$zoom  ·  $message",move,request.hint?.takeIf { ready }?.message(thai),warning,
            listOfNotNull(coords,scale).joinToString(" · ").takeIf { it.isNotEmpty() },coverage,scan,guidance,result,
            base.takeIf { detail },fit.takeIf { detail },timing.report().takeIf { detail },latency.takeIf { detail },
            score.takeIf { detail },board.takeIf { detail || (request.boardHint != null && ref == null) },explanation,since.takeIf { detail },shift.takeIf { detail }).joinToString("\n")
    }

    private fun beginField(boardFirst: Boolean = false) {
        wizard=false
        farChecked=false
        opening=false
        if (livePlot != null || harvest != null) return
        expanded = !debugMode || boardFirst
        selectTarget = false
        result = null
        try {
            val frame = LivePlotOverlay(overlayContext, windowManager, ::refreshPlotReadout)
            livePlot = frame
            if (!frame.beginGrid()) result = tr("ปรับมุมช่องให้พอดีก่อน", "Adjust the tile first")
            if (boardFirst) frame.editBoard()
            showOverlay()
        } catch (_: RuntimeException) {
            closePlotCalibration()
            openFailed()
        }
    }

    private fun testField(mode: HarvestMode) {
        val data = livePlot?.measurement() ?: return
        if (!data.valid) {
            result = tr("ปรับมุมแปลงก่อนทดสอบ", "Adjust the corners first")
            showOverlay()
            return
        }
        startHarvest(QuickProfile.Harvest(data.area()), mode)
    }

    private fun adjustField(edge: Int, delta: Int) {
        val ok = livePlot?.resize(edge,delta) == true
        result = if (ok) null else tr("ถึงขอบจอหรือขีดจำกัดของกรอบแล้ว", "Screen edge or grid limit reached")
        refreshPlotReadout()
    }

    private fun buildPlotControls(content: LinearLayout) {
        val field = livePlot ?: return
        val large = field.tiled
        if (wizard) content.addView(text(when {
            field.editingBoard -> tr("3 / 7  ตรวจกรอบที่ซูม 100%","3 / 7  Check rails at 100%")
            !large -> tr("4 / 7  ทาบดินหนึ่งช่อง","4 / 7  Match one plot")
            else -> tr("5 / 7  ตรวจมุมไกลของกริด","5 / 7  Verify a distant corner")
        },14f,light))
        if (field.editingBoard) {
            content.addView(text(tr("ครอบขอบสีทองของป้าย", "Fit the gold board rails"), 15f, light))
            plotReadout = text("", 14f).also { content.addView(it) }
            content.addView(text(tr("จุดซ้ายใช้ลากย้าย จุดขวาใช้ย่อขยาย ให้กรอบฟ้าแนบขอบป้ายโดยไม่รวมขาตั้ง",
                "Drag the left pins to move and the right pins to resize. Match the blue outline to the sign, excluding its legs.")))
            content.line(button("− 5%") { field.resizeBoard(1/1.05) },
                button("+ 5%") { field.resizeBoard(1.05) })
            content.line(button(tr("ใช้กรอบป้ายนี้", "Use this board frame")) {
                field.finishBoard(true)
                if (wizard) field.single()
                result = tr("วางกริดให้ตรงแล้วล็อก • ให้ป้ายอยู่ในกรอบ", "Align the grid and lock with the board in its frame.")
                showOverlay()
            })
            if (wizard) content.line(button(tr("ไม่มีป้าย • จะสอนสองอาคาร","No board · teach two buildings")) {
                field.clearBoard(); field.single(); showOverlay()
            })
            content.line(button(tr("ยกเลิก", "Cancel")) { if (wizard) closePlotCalibration() else { field.finishBoard(false); showOverlay() } },
                button(tr("ค้นหาป้ายอัตโนมัติ", "Auto board")) { field.clearBoard(); result = null; showOverlay() })
            return
        }
        content.addView(text(if (large) tr("แปลงใหญ่ • ลากจุดเพื่อย้ายทั้งผืน", "Field • drag any pin to move")
            else tr("แปลงเล็ก • ลากจุด 1–4 ให้ตรงมุม", "Plot • align pins 1–4"), 14f, light))
        plotReadout = text("", 13f).also { content.addView(it) }
        if (!debugMode) content.line(button(tr("ย่อเพื่อขยับกริด","Minimize to move")) {
            expanded = false; showOverlay()
        },button(tr("ปิดกรอบ", "Close frame")) { closePlotCalibration() })
        if (ScreenCaptureService.active) {
            content.line(button(tr("หยุดสิทธิ์แคปภาพ", "End capture session")) { ScreenCaptureService.stopSession(this) })
        }
        if (debugMode) content.line(button(tr("ตรวจภาพสด", "Scan only")) { testField(HarvestMode.INSPECT) },
            button(tr("เก็บจริง 1 รอบ", "Harvest once"),Color.rgb(153,82,16)) { testField(HarvestMode.ONE_PASS) })
        if (large && (!debugMode || field.board != null)) content.line(button(
            if (field.board == null) tr("ครอบป้าย", "Frame board") else tr("ปรับกรอบป้าย • ", "Board frame • ") + field.boardSize(),
            Color.rgb(16,95,146)) { field.editBoard(); result = null; showOverlay() })
        if (large) {
            if (wizard) content.line(toggle(tr("ตรวจแนวช่องไกลแล้ว","Distant tile aligned"),farChecked) { farChecked=it })
            content.line(button(if (savedFarm == null) tr("ล็อกผังกับเกม", "Lock farm grid")
                else tr("ล็อกเป็นร่างใหม่", "Lock as a new draft")) {
                if (wizard && !farChecked) {
                    result=tr("ตรวจช่องไกลแล้วเปิดสวิตช์ยืนยัน","Verify a distant tile and confirm")
                    refreshPlotReadout()
                    return@button
                }
                val data = field.measurement()
                val grid = field.field() ?: return@button
                lockFarm(FarmPlan(grid, data.viewport.displayWidth.toDouble()/data.viewport.displayHeight))
            })
            if (debugMode) content.line(button(tr("ตรวจปลูก • ข้าวสาลี", "Check & sow wheat"),green) { testField(HarvestMode.PLANT) })
            content.line(button(tr("− ย่อกริด", "− Grid")) { scaleGrid(1/1.025) },
                button(tr("+ ขยายกริด", "+ Grid")) { scaleGrid(1.025) })
            if (debugMode && field.board == null) content.line(button(tr("ครอบป้าย", "Frame board")) {
                field.editBoard(); result = null; showOverlay()
            })
            val edges = listOf("↖", "↗", "↘", "↙")
            for (edge in listOf(0,2)) {
                content.line(button(edges[edge]+" −") { adjustField(edge,-1) },
                    button(edges[edge]+" +") { adjustField(edge,1) },
                    button(edges[edge+1]+" −") { adjustField(edge+1,-1) },
                    button(edges[edge+1]+" +") { adjustField(edge+1,1) })
            }
            content.line(button(tr("ปรับแปลงต้นแบบ", "Adjust seed plot")) {
                result = null; field.single(); showOverlay()
            })
        } else {
            content.line(button(tr("ต่อเป็นแปลงใหญ่", "Build field grid")) {
                result = if (field.beginGrid()) null else tr("กรอบไม่พอดีจอ", "Invalid grid")
                showOverlay()
            })
        }
        if (debugMode) content.line(button(tr("คัดลอก JSON", "Copy JSON")) { copyPlot() },
            button(tr("บันทึก", "Save")) { savePlot() }.also { plotSaveButton = it })
        val reset = button(tr("รีเซ็ตกรอบ", "Reset frame")) { result = null; field.reset(); showOverlay() }
        if (debugMode) content.line(reset,button(tr("ปิดกรอบ", "Close frame")) { closePlotCalibration() })
        else content.line(reset)
        if (debugMode) content.line(button(tr("แคปปกติ • ซ่อนกรอบ", "Capture clean • hide frame")) { openOwn(CaptureConsentActivity::class.java) },
            button(tr("แคป Debug • ติด W/กรอบ", "Capture debug • show W/frame")) { openOwn(CaptureConsentActivity::class.java, debug = true) })
        if (debugMode) content.addView(text(tr("ตรวจภาพสดไม่แตะ • เขียวคือข้าวสุก ฟ้าคือดินว่าง • เก็บจริงและตรวจปลูกจะแตะและลากในเกม ย้าย W ให้พ้นแปลง", "Scan only shows ripe wheat in green and empty soil in blue. Harvest and sow send real gestures. Move W clear."), 12f, light))
        content.line(button(tr("หยุดฉุกเฉิน / ปิดลอย", "Emergency stop / close overlay"), red) { emergencyStop() })
    }

    private fun scaleGrid(factor: Double) {
        result = if (livePlot?.scale(factor) == true) null else
            tr("ถึงขอบจอหรือช่องเล็กเกินไป", "Grid edge or minimum cell size reached")
        refreshPlotReadout()
    }

    private fun refreshPlotReadout() {
        if (mapping) { updateMapStatus(); return }
        val editor = livePlot ?: return
        if (editor.editingBoard) {
            plotReadout?.text = editor.boardSize()
            return
        }
        val measurement = editor.measurement()
        val detail = if (livePlot?.tiled == true)
            "${measurement.columns} × ${measurement.rows}  ·  ${measurement.rows*measurement.columns}" +
                tr(" ช่อง", " cells") + "  •  ${measurement.width}×${measurement.height}px"
        else "${measurement.width}×${measurement.height}px  •  ${measurement.left}, ${measurement.top}"
        plotReadout?.text = detail + (result?.let { "\n" + it } ?: "")
        plotSaveButton?.isEnabled = measurement.valid
    }

    private fun beginPlotCalibration() {
        if (livePlot != null) return
        result = null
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
        wizard=false
        intro=false
        result = null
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
        val groupId = UUID.randomUUID().toString()
        val name = tr("แปลง ", "Field ") + "${measurement.columns}×${measurement.rows} • ${measurement.left},${measurement.top}"
        val target = preferences.getString("target_label", "").orEmpty().take(20)
        val viewport = CalibrationViewport(
            id = id,
            name = ("Live plot " + (if (target.isEmpty()) "" else target + " ") +
                measurement.viewport.displayWidth + "×" + measurement.viewport.displayHeight).take(48),
            referenceId = null,
            width = measurement.viewport.displayWidth,
            height = measurement.viewport.displayHeight,
            groups = listOf(measurement.group(groupId,name))
        )
        val saved = runCatching {
            val store = CalibrationStore(this)
            store.update { book -> book.copy(viewports = book.viewports + viewport) }
            store.load().viewports.any { it.id == id }
        }.getOrDefault(false)
        if (saved && viewport.width > viewport.height)
            appPrefs.edit().putString("quick_profile","harvest-$groupId").apply()
        Toast.makeText(this, if (saved) tr("บันทึกแล้ว • " + name, "Saved • " + name)
            else tr("บันทึกไม่สำเร็จ ตรวจพื้นที่ในคลัง Calibration", "Could not save. Check space in Calibration library."), Toast.LENGTH_SHORT).show()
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

    private fun openOwn(screen: Class<out android.app.Activity>, debug: Boolean = false, live: Boolean = false) {
        val intent = Intent(this,screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (screen == FlowStudioActivity::class.java || screen == HayDayProfileActivity::class.java)
            intent.putExtra("thai", appPrefs.getBoolean("thai", true))
        val capture = screen == CaptureConsentActivity::class.java
        var token = 0L
        if (capture) {
            if (!live && ScreenCaptureService.requestShot(this,if(debug) CaptureMode.DEBUG else CaptureMode.NORMAL)) return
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
                .putExtra(EXTRA_CONSENT_TOKEN, token)
        }
        try {
            startActivity(intent)
            if (screen == ZoomCheckActivity::class.java || screen == VisionMemoryActivity::class.java) {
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
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && mapping) {
                // Wake idle sampling on the first touch. No touch positions or paths are collected.
                harvest?.let { it.activeUntil = SystemClock.elapsedRealtime()+1300; it.wake?.invoke() }
                return@setOnTouchListener false
            }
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
        internal fun harvestRequest(): HarvestRequest? = active?.takeUnless { it.stopping }?.harvest
        internal fun harvestEnded(request: HarvestRequest, reason: String?) {
            val service = active ?: return
            if (service.stopping || service.harvest !== request) return
            service.updateFieldPosition(request)
            service.clearFarm()
            service.harvest = null
            service.expanded = true
            service.livePlot?.showDetected(request.detected,request.emptySoil)
            service.result = listOfNotNull(reason ?: service.tr("หยุดแล้ว", "Stopped"), request.focus).joinToString("\n")
            service.showOverlay()
        }
        internal fun interactingWithFarm() = active?.let { it.expanded || it.picking || it.showGuides } == true
        internal fun mapFrame(request: HarvestRequest) {
            active?.takeIf { !it.stopping && it.harvest === request }?.apply {
                lastMapFrame = SystemClock.elapsedRealtime()
                val current = request.reading
                val view = farmViewport
                if (current?.ready == true && !request.preview && !request.staging && view != null && current.corrections.isNotEmpty() &&
                    lastMapFrame-lastDrift >= 2500) {
                    val data = current.corrections.mapValues { (_,d) ->
                        Drift(System.currentTimeMillis(),(d.x+(d.scale-1)/2)*view.displayWidth,
                            (d.y+(d.scale-1)/2)*view.displayHeight,requireNotNull(current.pose).scale)
                    }
                    lastDrift = lastMapFrame
                    farmWorker.execute { runCatching { FarmStore(applicationContext).use { it.log(data) } } }
                }
                if (mapping) {
                    val reading = request.reading
                    val edit = pendingEdit
                    if (edit != null && reading?.stable == true && reading.calibrated && request.farm?.places?.containsKey(edit) == true) {
                        pendingEdit = null
                        editObject(edit)
                        expanded = true
                        showOverlay()
                    }
                    if (request.preview) {
                        if (!expanded && (reading?.ready==true || request.timing.frames==5)) {
                            expanded=true
                            showOverlay()
                        }
                    } else if (request.scanning>0) {
                        if (request.survey!=null && reading?.ready==true) request.scanning++
                        if (request.scanning>=3 || request.activeUntil<=lastMapFrame) {
                            if (request.scanning<3) result=tr("ยังยืนยันข้าวไม่ได้ ลองอีกครั้ง","Incomplete scan. Retry.")
                            request.scanning=0
                            expanded=true
                            showOverlay()
                        }
                    }
                    if (!request.preview && !saving && reading?.ready==true && request.verification?.blocked!=true) {
                        if (request.staging && stagedFarm?.mapId!=request.farm?.mapId && request.learned==null &&
                            (reading.boardMatched || request.farm?.restorable==true)) saveFarm(request)
                        else if (request.survey!=null) persistSurvey(request)
                    }
                    updateMapStatus()
                }
            }
        }
        internal fun mapTaskEnded(request: HarvestRequest, reason: String) {
            active?.takeIf { !it.stopping && it.harvest === request }?.apply {
                if (selectedCell != null && requiresLabel) request.recognition?.selected?.let { id ->
                    draft = draft.copy(kind=id.kind,identity=id,anchor=null)
                    requiresLabel = false
                }
                result = listOfNotNull(reason,request.focus).joinToString("\n")
                if (request.autoSave) {
                    request.autoSave = false
                    saveFarm(request, reason)
                }
                expanded = true
                showOverlay()
            }
        }
        internal fun bubbleBounds(): android.graphics.Rect? {
            val view = active?.currentView ?: return null
            if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return null
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            return android.graphics.Rect(location[0],location[1],location[0]+view.width,location[1]+view.height)
        }

        private var nextEdit: FarmCell? = null

        internal fun refreshFarm(plan: FarmPlan) {
            val service = active ?: return
            service.savedFarm = plan
            if (service.expanded && service.harvest == null) service.showOverlay()
        }

        internal fun prepareFarm(context: Context,plan: FarmPlan?,cell: FarmCell?): Boolean {
            if (ScreenCaptureService.captureInProgress) return false
            val service = active
            if (service == null) {
                nextEdit = cell
                return start(context,context.getSharedPreferences("MainActivity",MODE_PRIVATE).getBoolean(DEBUG_MODE,false))
            }
            if (service.stopping || service.harvest != null) return false
            service.livePlot?.hide()
            service.livePlot = null
            service.savedFarm = plan
            service.pendingEdit = cell
            service.expanded = false
            service.showOverlay()
            return true
        }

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
        fun start(context: Context, debug: Boolean): Boolean {
            if (!hasPermission(context)) return false
            return try {
                context.startForegroundService(Intent(context, FloatingOverlayService::class.java).apply {
                    putExtra(DEBUG_MODE, debug)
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
