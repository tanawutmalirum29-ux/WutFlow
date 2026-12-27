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
    private val run = OverlaySandboxRun()
    private var results: List<WheatPlotAnalysis>? = null
    private var inspecting = false
    private var stopped = false
    var loading = true
        private set
    var profiles = QuickProfile.defaults
        private set
    var selected: QuickProfile = profiles.first()
        private set
    val active get() = inspecting || run.status == OverlayRunStatus.RUNNING ||
        FloatingOverlayService.currentTimer() != null

    private val tick = object : Runnable {
        override fun run() {
            if (run.status == OverlayRunStatus.RUNNING) {
                run.tick()
                if (run.status != OverlayRunStatus.RUNNING) {
                    redraw()
                    return
                }
                handler.postDelayed(this, 750)
            } else if (FloatingOverlayService.currentTimer() != null) {
                handler.postDelayed(this, 500)
            }
            updateStatus()
        }
    }

    private fun loadProfiles(): List<QuickProfile> {
        val plan = WorkflowPlan.decode(prefs.getString("saved_workflow", "").orEmpty())
        val library = context.getSharedPreferences("flow_profile_library_v1", Context.MODE_PRIVATE)
            .all.mapNotNull { (id, data) -> (data as? String)?.let(FlowJson::decode)?.takeIf { it.id == id } }
            .sortedBy { it.name.lowercase() }
        val saved = QuickProfile.saved(plan, library)
        val image = runCatching {
            val store = CaptureStore(context)
            val sets = context.wheatSets()
            val file = store.lastCapture()
            if (file != null && HayDayWheatInspector.ready(sets, store.templates().wheatInfo()))
                QuickProfile.Inspect(file.name, file.lastModified(), sets)
            else null
        }.getOrNull()
        return QuickProfile.defaults + listOfNotNull(image) + saved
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
        run.clearFinished()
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
        when (val profile = selected) {
            is QuickProfile.Timer -> return
            is QuickProfile.Sandbox -> {
                if (run.start(profile.plan)) handler.postDelayed(tick, 500)
            }
            is QuickProfile.Inspect -> {
                inspecting = true
                val token = ++generation
                task = worker.submit {
                    val outcome = runCatching {
                        val store = CaptureStore(context)
                        val file = store.lastCapture()
                        val catalog = store.templates()
                        if (file == null || file.name != profile.captureName || context.wheatSets() != profile.sets ||
                            !HayDayWheatInspector.ready(profile.sets, catalog.wheatInfo())) emptyList()
                        else store.inspectWheat(file, profile.sets, catalog)
                    }.getOrDefault(emptyList())
                    handler.post {
                        if (generation != token) return@post
                        results = outcome
                        inspecting = false
                        redraw()
                    }
                }
            }
        }
        redraw()
    }

    fun pause() {
        generation++
        task?.cancel(true)
        handler.removeCallbacksAndMessages(null)
        if (inspecting || run.status == OverlayRunStatus.RUNNING) stopped = true
        inspecting = false
        run.stop()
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
                    timer == null -> tr("กดเปิดหลังปลูกเพื่อจับเวลาบนจอ • ไม่แตะเกม",
                        "Turn on after planting for a floating timer. No game input.")
                    timer.remainingSeconds(now) == 0L -> tr("ครบเวลาแล้ว ลองเช็กแปลงในเกม", "Time is up. Check your field.")
                    else -> profile.crop.label(thai) + "  ·  " + timer.display(now) +
                        tr("  •  หยุดเมื่อล็อกจอ", "  •  Stops on lock")
                }
            }
            is QuickProfile.Sandbox -> when (run.status) {
                OverlayRunStatus.RUNNING -> tr("กำลังจำลอง ", "Running ") + "${run.completed}/${run.plan.actions.size}" +
                    tr("  •  ข้าว ", "  •  Wheat ") + run.farm.wheat
                OverlayRunStatus.COMPLETE -> tr("เสร็จแล้ว", "Done") +
                    tr("  •  ข้าว ", "  •  Wheat ") + run.farm.wheat +
                    tr("  •  ไข่ ", "  •  Eggs ") + run.farm.eggs +
                    tr("  •  เหรียญ ", "  •  Coins ") + run.farm.coins
                OverlayRunStatus.FAILED -> tr("ทำขั้นตอนต่อไปไม่ได้", "Could not complete the next step")
                else -> tr("จำลองในแอป 1 รอบ • หยุดเมื่อออกจากหน้า", "One local cycle. Stops when leaving this screen.")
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
