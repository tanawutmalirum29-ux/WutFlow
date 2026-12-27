package com.wutflow.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** General mode runs one selected profile at a time. Only a user-started crop timer outlives the UI. */
internal class GeneralSession(
    private val context: Context,
    private val redraw: () -> Unit,
    private val updateStatus: () -> Unit
) {
    private val prefs = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var task: Future<*>? = null
    private var generation = 0
    private var detections: Map<String, Boolean?>? = null
    private var results: List<WheatPlotAnalysis>? = null
    private var inspecting = false
    private var stopped = false
    var loading = true
        private set
    var profiles = QuickProfile.defaults
        private set
    var selected: QuickProfile = profiles.first()
        private set
    val active get() = inspecting ||
        FloatingOverlayService.currentTimer() != null

    private val tick = object : Runnable {
        override fun run() {
            if (FloatingOverlayService.currentTimer() != null) handler.postDelayed(this, 500)
            updateStatus()
        }
    }

    private fun loadProfiles(): List<QuickProfile> {
        val images = runCatching { context.imageProfiles(CaptureStore(context)) }.getOrDefault(emptyList())
        return QuickProfile.defaults + images
    }

    fun resume() {
        loading = true
        val token = ++generation
        task = worker.submit {
            val available = loadProfiles()
            handler.post {
                if (generation != token) return@post
                profiles = available
                val timer = FloatingOverlayService.currentTimer()
                val key = prefs.getString("quick_profile", null)
                val restored = timer?.let { QuickProfile.Timer(it.crop) }
                    ?: profiles.find { it.id == key } ?: profiles.first()
                if (selected != restored) reset()
                selected = restored
                loading = false
                overlayChanged()
            }
        }
    }

    fun overlayChanged() {
        handler.removeCallbacks(tick)
        FloatingOverlayService.currentTimer()?.let {
            selected = QuickProfile.Timer(it.crop)
            handler.post(tick)
        }
        redraw()
    }

    private fun reset() {
        detections = null
        results = null
        stopped = false
    }

    fun select(profile: QuickProfile) {
        if (loading || active || profile == selected) return
        reset()
        selected = profile
        prefs.edit().putString("quick_profile", profile.id).apply()
        redraw()
    }

    fun startLocal() {
        if (loading || active) return
        reset()
        val profile = selected
        if (profile is QuickProfile.Timer) return
        inspecting = true
        val token = ++generation
        task = worker.submit {
            val found = mutableMapOf<String, Boolean?>()
            val plots = runCatching {
                val store = CaptureStore(context)
                val catalog = store.templates()
                val file = store.lastCapture() ?: error("Missing image")
                check(profile in context.imageProfiles(store, catalog, file))
                when (profile) {
                    is QuickProfile.Inspect -> store.inspectWheat(file, profile.sets, catalog)
                    is QuickProfile.Observe -> {
                        val frame = store.analysisFrame(file) ?: error("Missing frame")
                        val byId = catalog.associateBy { it.id }
                        val machine = FlowMachine(profile.flow)
                        var cursor = machine.initial()
                        while (cursor.status == FlowStatus.RUNNING && !Thread.currentThread().isInterrupted) {
                            cursor = machine.step(cursor) { id ->
                                if (id !in found) found[id] = store.matchFrame(byId.getValue(id), frame)?.found
                                found[id]
                            }
                            if (cursor.waitMs > 0) Thread.sleep(cursor.waitMs.toLong())
                        }
                        if (cursor.status == FlowStatus.UNKNOWN) found.clear()
                        emptyList()
                    }
                    is QuickProfile.Timer -> error("Timer has its own service")
                }
            }.getOrElse { found.clear(); emptyList() }
            handler.post {
                if (generation != token) return@post
                results = plots
                detections = found
                inspecting = false
                redraw()
            }
        }
        redraw()
    }

    fun pause() {
        generation++
        task?.cancel(true)
        handler.removeCallbacksAndMessages(null)
        if (inspecting) stopped = true
        inspecting = false
    }

    fun destroy() {
        pause()
        worker.shutdownNow()
    }

    fun status(thai: Boolean): String {
        fun tr(th: String, en: String) = if (thai) th else en
        if (loading) return tr("กำลังโหลดโปรไฟล์…", "Loading profiles…")
        if (stopped) return tr("หยุดแล้ว", "Stopped")
        return when (val profile = selected) {
            is QuickProfile.Timer -> {
                val timer = FloatingOverlayService.currentTimer()
                val now = SystemClock.elapsedRealtime()
                when {
                    timer == null && !FloatingOverlayService.hasPermission(context) ->
                        tr("ครั้งแรก ให้สิทธิ์แสดงเหนือแอปอื่น แล้วกลับมาเพื่อเริ่มจับเวลา",
                            "First time? Allow display over other apps, then return to start the timer.")
                    timer == null -> tr("กดเปิดหลังปลูกเพื่อจับเวลาบนจอ • ไม่แตะเกม",
                        "Turn on after planting for a floating timer. No game input.")
                    timer.remainingSeconds(now) == 0L -> tr("ครบเวลาแล้ว ลองเช็กแปลงในเกม", "Time is up. Check your field.")
                    else -> profile.crop.label(thai) + "  ·  " + timer.display(now) +
                        tr("  •  หยุดเมื่อล็อกจอ", "  •  Stops on lock")
                }
            }
            is QuickProfile.Observe -> {
                val report = detections
                when {
                    inspecting -> tr("กำลังตรวจภาพ…", "Inspecting image…")
                    report == null -> tr("ตรวจภาพล่าสุดในเครื่อง 1 ครั้ง", "Check the latest saved image once.")
                    report.isEmpty() -> tr("ตรวจไม่ครบ กรุณาตรวจภาพและเทมเพลต", "Inconclusive. Check image and templates.")
                    else -> tr("พบภาพที่ตรงกัน ", "Matched ") + "${report.values.count { it == true }}/${report.size}"
                }
            }
            is QuickProfile.Inspect -> {
                val report = results
                when {
                    inspecting -> tr("กำลังตรวจภาพ…", "Inspecting image…")
                    report == null -> tr("อ่านภาพที่บันทึกไว้เท่านั้น • ไม่แตะเกม", "Saved image only. No game input.")
                    report.isEmpty() -> tr("ภาพหรือโปรไฟล์เปลี่ยนแล้ว กรุณาเลือกใหม่", "Image or profile changed. Select again.")
                    else -> report.mapIndexedNotNull { i, result ->
                        if (profile.sets[i] == WheatTemplateSet()) return@mapIndexedNotNull null
                        "${i + 1} " + when (result.state) {
                            WheatVisualState.READY -> tr("พร้อมเก็บ", "ready")
                            WheatVisualState.GROWING -> tr("กำลังโต", "growing")
                            WheatVisualState.EMPTY -> tr("ว่าง", "empty")
                            WheatVisualState.UNKNOWN -> tr("ไม่ชัด", "unclear")
                        }
                    }.joinToString("  ·  ")
                }
            }
        }
    }
}
