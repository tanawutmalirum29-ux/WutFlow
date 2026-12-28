package com.wutflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import kotlin.math.roundToInt

internal interface LiveRunner {
    fun start()
    fun receive(bitmap: Bitmap, displayWidth: Int, displayHeight: Int)
    fun close()
}

/** Main thread only. Detaching a review invalidates frames requested with the panel visible. */
internal class VisionRun(val task: VisionTask) {
    var report: VisionReport? = null
    var prompt = task==VisionTask.TEACH
    var revision = 0
    var paused = false
        set(value) {
            if (field!=value) revision++
            field = value
        }
}

/** A small session cache shares work across stable crops. Invalidate on re-teaching or model switch. */
internal class LiveRecognition {
    private data class Entry(val box: ObjectBox, val look: Appearance, val matches: Neighbors)
    private val recent = ArrayList<Entry>()
    private var index: VectorIndex? = null

    fun identify(frame: HarvestFrame, objects: List<Detection>): List<Detection> {
        val current = VisionBrain.state?.live ?: return objects
        if (current.samples.isEmpty()) return objects
        if (index!==current) {
            recent.clear()
            index = current
        }
        var budget = 2
        return objects.map { obj ->
            if (obj.label!=null) return@map obj
            val match = recent.firstOrNull { it.box.iou(obj.box)>.65 && it.look.distance(obj.look)<1.5 }?.matches ?: run {
                if (budget--<=0) return@map obj
                val found = VisionBrain.matchLive(frame,obj.box.crop(frame)) ?: return@map obj
                if (recent.size>=48) recent.removeAt(0)
                recent += Entry(obj.box,obj.look,found)
                found
            }
            val name = match.best?.copy(state="")
            obj.copy(label=name, score=if (name==null) 0 else (match.choices.first().cosine*100).roundToInt(),
                suggestions=match.choices.map { it.label.copy(state="") })
        }
    }
}

/** Read-only branch of MediaProjection. No access to a gesture planner, saved route or field grid. */
internal class VisionRunner(private val app: Context, private val owner: HarvestRequest,
                            private val capture: ()->Unit, private val stop: (String)->Unit) : LiveRunner {
    private val session = requireNotNull(owner.vision)
    private val main = Handler(Looper.getMainLooper())
    private val power = app.getSystemService(PowerManager::class.java)
    private val worker = ObjectAtlasStore.queue
    private val recognition = LiveRecognition()
    private var agent: VisionAgent? = null
    private var revision = -1
    private var closed = false
    private var started = false
    private var startup = 0
    private var requested = 0L
    private var bounds: Rect? = null
    private var saved: ObjectAtlas? = null
    private var lastWrite = 0L
    private fun tr(th: String,en: String) = if (owner.thai) th else en
    private val lost = tr("หยุดแล้ว • เปิด Hay Day ให้อยู่ด้านหน้า","Stopped. Bring Hay Day to the front.")
    private val timeout = Runnable { fail(tr("ไม่ได้รับภาพใหม่ • หยุดแล้ว","No fresh image. Stopped.")) }
    private fun active() = !closed && FloatingOverlayService.harvestRequest()===owner
    private fun fail(message: String) { if (!closed) stop(message) }

    override fun start() {
        HarvestAccess.onLost = { fail(lost) }
        HarvestAccess.onWindowChange = { if (started && !HarvestAccess.foreground()) fail(lost) }
        next(500)
    }

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        HarvestAccess.onLost = null
        HarvestAccess.onWindowChange = null
        val finalAtlas = session.report?.atlas
        if (finalAtlas!=null && finalAtlas.keys.isNotEmpty() && finalAtlas!=saved) {
            worker.execute { runCatching { ObjectAtlasStore(app).use { it.save(finalAtlas) } } }
        }
    }

    private fun next(delay: Long) {
        main.removeCallbacks(timeout)
        main.postDelayed({
            if (!active()) { fail(lost); return@postDelayed }
            if (!HarvestAccess.foreground()) {
                if (!started && ++startup<10) next(250) else fail(lost)
                return@postDelayed
            }
            started = true
            if (session.paused) { next(300); return@postDelayed }
            if (revision!=session.revision) {
                revision = session.revision
                agent = null
                next(280)
                return@postDelayed
            }
            bounds = FloatingOverlayService.bubbleBounds()
            if (bounds==null) { next(200); return@postDelayed }
            requested = SystemClock.elapsedRealtime()
            main.postDelayed(timeout,4500)
            capture()
        },delay)
    }

    override fun receive(bitmap: Bitmap, displayWidth: Int, displayHeight: Int) {
        if (!active() || !HarvestAccess.foreground() || displayWidth<=displayHeight) {
            bitmap.recycle()
            fail(lost)
            return
        }
        val w = bitmap.width
        val h = bitmap.height
        val rect = requireNotNull(bounds)
        if (revision!=session.revision || session.paused || rect!=FloatingOverlayService.bubbleBounds()) {
            bitmap.recycle()
            next(250)
            return
        }
        val mask = FrameMask(rect.left*w/displayWidth-12,rect.top*h/displayHeight-12,
            rect.right*w/displayWidth+12,rect.bottom*h/displayHeight+12)
        val warm = Build.VERSION.SDK_INT>=29 && power.currentThermalStatus>=PowerManager.THERMAL_STATUS_MODERATE
        val prior = session.report?.atlas
        worker.execute {
            val result = runCatching {
                val pixels = IntArray(w*h)
                bitmap.getPixels(pixels,0,w,0,0,w,h)
                val engine = agent ?: VisionAgent(prior ?: ObjectAtlasStore(app).use { it.load() },
                    session.task,recognition::identify).also { agent=it }
                engine.observe(HarvestFrame(w,h,pixels),mask,requested,System.currentTimeMillis(),warm) to engine.delay(warm)
            }
            bitmap.recycle()
            main.post {
                if (!active() || !HarvestAccess.foreground()) { fail(lost); return@post }
                if (revision!=session.revision || session.paused) { next(250); return@post }
                val (report,delay) = result.getOrElse {
                    fail(tr("อ่านภาพหรือแผนที่ไม่ได้ • หยุดแล้ว","Image or map unavailable. Stopped."))
                    return@post
                }
                val now = SystemClock.elapsedRealtime()
                if (now-requested>2000) {
                    agent = null
                    session.report = prior?.let { VisionReport(Fix.CHECKING,it) }
                    next(500)
                    return@post
                }
                session.report = report
                FloatingOverlayService.visionFrame(owner)
                val atlas = report.atlas
                if (atlas.keys.isNotEmpty() && atlas!=saved && (saved==null || now-lastWrite>=2000)) {
                    lastWrite = now
                    saved = atlas
                    worker.execute {
                        runCatching { ObjectAtlasStore(app).use { it.save(atlas) } }.onFailure {
                            main.post { fail(tr("บันทึกแผนที่ไม่ได้","Could not save the map")) }
                        }
                    }
                }
                next((delay-(now-requested)).coerceAtLeast(80))
            }
        }
    }
}
