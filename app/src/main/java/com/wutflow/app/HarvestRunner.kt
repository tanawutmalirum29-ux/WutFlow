package com.wutflow.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class HarvestMode { AUTO, INSPECT, ONE_PASS, PLANT }
internal class HarvestRequest(val area: HarvestArea, val repeat: Boolean, val thai: Boolean,
                              val mode: HarvestMode = HarvestMode.AUTO) {
    var detected: Set<Int> = emptySet()
    var emptySoil: Set<Int> = emptySet()
}

/** Exactly one capture or gesture at a time. Reject completions belonging to a stopped session. */
internal class HarvestRunner(
    private val request: HarvestRequest,
    private val capture: () -> Unit,
    private val stop: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val cycle = HarvestCycle(request.repeat)
    private val planting = request.mode == HarvestMode.PLANT
    private val plantCycle = PlantCycle()
    private val readOnly = request.mode == HarvestMode.INSPECT
    private var closed = false
    private var started = false
    private var startupPolls = 0
    private var frames = 0
    private var before = 0
    private var swept = false
    private var width = 0
    private var height = 0
    private fun tr(th: String, en: String) = if (request.thai) th else en
    private fun valid() = !closed && FloatingOverlayService.harvestRequest() === request
    private val lost = tr("หยุดแล้ว • เปิด Hay Day ให้อยู่ด้านหน้า", "Stopped. Bring Hay Day to the front.")
    private val changed = tr("หน้าจอเปลี่ยน • หยุดแล้ว", "Screen changed. Stopped.")
    private val timeout = Runnable { end(tr("หยุดแล้ว • ไม่ได้รับภาพหรือผลการแตะ", "No frame or gesture response. Stopped.")) }
    private fun end(message: String) {
        if (closed) return
        close()
        stop(message)
    }

    fun start() {
        if (readOnly) { next(650); return }
        HarvestAccess.onLost = { end(lost) }
        HarvestAccess.onWindowChange = {
            if (started && !HarvestAccess.foreground()) end(lost)
        }
        // Wait for Android to close the projection consent sheet before acquiring pixels.
        next(450)
    }

    fun close() {
        if (closed) return
        closed = true
        HarvestAccess.onLost = null
        HarvestAccess.onWindowChange = null
        main.removeCallbacksAndMessages(null)
        worker.shutdownNow()
    }

    private fun next(delay: Long) {
        main.removeCallbacks(timeout)
        main.postDelayed({
            if (!valid()) { end(lost); return@postDelayed }
            if (!readOnly && !HarvestAccess.foreground()) {
                if (!started && ++startupPolls < 10) next(250) else end(lost)
                return@postDelayed
            }
            started = true
            main.postDelayed(timeout, 4000)
            capture()
        },delay)
    }

    fun receive(bitmap: Bitmap, displayWidth: Int, displayHeight: Int) {
        if (!valid() || (!readOnly && !HarvestAccess.foreground())) { bitmap.recycle(); end(lost); return }
        if (displayWidth <= displayHeight || (width > 0 && (width != displayWidth || height != displayHeight)) ||
            request.area.aspect?.let { abs(displayWidth.toDouble()/displayHeight/it - 1) > .04 } == true) {
            bitmap.recycle()
            end(tr("เปิดเกมแนวนอนให้ตรงกับโปรไฟล์", "Use landscape and match the profile aspect ratio."))
            return
        }
        width = displayWidth
        height = displayHeight
        val taken = SystemClock.elapsedRealtime()
        worker.execute {
            val fw = bitmap.width
            val fh = bitmap.height
            val result = runCatching {
                val pixels = IntArray(fw*fh)
                bitmap.getPixels(pixels,0,fw,0,0,fw,fh)
                val frame = HarvestFrame(fw,fh,pixels)
                val soil = if (planting || readOnly) PlantVision.inspect(frame,request.area) else null
                val patch = if (planting) null else HarvestVision.inspect(frame,request.area)
                patch to soil
            }
            bitmap.recycle()
            main.post {
                if (!valid()) { end(lost); return@post }
                if (result.isFailure || SystemClock.elapsedRealtime()-taken > 1100L) {
                    end(tr("ตรวจภาพไม่ทัน • หยุดแล้ว", "Stale frame. Stopped."))
                    return@post
                }
                val (patch,soil) = result.getOrThrow()
                request.detected = patch?.indices.orEmpty()
                request.emptySoil = soil?.empty.orEmpty()
                val count = if (planting) request.emptySoil.size else request.detected.size
                val total = request.area.centers.size
                val summary = tr("ข้าวสุก ", "Ripe ") + count + "/" + total +
                    if (patch?.sickle != null) tr(" • พบเคียว", " • Sickle visible") else tr(" • ไม่พบเคียว", " • No sickle")
                if (request.mode == HarvestMode.INSPECT) {
                    // A read-only test returns here, before the gesture planner is consulted.
                    end(summary + tr(" • ดินว่าง ", " • Empty ") + request.emptySoil.size +
                        tr(" • ไม่ได้แตะ", " • No touch"))
                    return@post
                }
                if (request.mode == HarvestMode.ONE_PASS && (++frames > 12 || (patch == null && frames == 1))) {
                    end(summary + tr(" • ไม่พบแปลงที่พร้อม", " • No stable field"))
                    return@post
                }
                when (val step = if (planting) plantCycle.inspect(requireNotNull(soil)) else cycle.inspect(patch,fh)) {
                    HarvestCycle.Step.Scan -> next(1250)
                    HarvestCycle.Step.Confirm -> next(230)
                    is HarvestCycle.Step.Stop -> end(when (step.reason) {
                        "done" -> if (swept && total > 0) tr("ลากแล้ว • ข้าวสุก ", "Dragged • Ripe ") +
                            before + " → " + count + "/" + total else tr("จบรอบเก็บเกี่ยว", "Harvest pass complete")
                        "planted" -> tr("ลากปลูกแล้ว • ดินว่าง ", "Sowing drag • Empty ") + before + " → " + count + "/" + total
                        "seed" -> tr("ยืนยันเมล็ดข้าวสาลีไม่ได้ • เปิดเมนูหน้าแรกแล้วลองใหม่", "Wheat seed not confirmed. Open the first seed page and retry.")
                        "no_soil" -> tr("ไม่พบร่องดินว่างในกรอบ • ไม่ได้แตะ", "No empty tilled plots in the grid. No touch.")
                        "partial" -> tr("ยังมีช่องว่างหลังลาก • ตรวจเมล็ดและกรอบ", "Some plots are still empty. Check seeds and alignment.")
                        "soil_unchanged" -> tr("ดินยังว่าง • ตรวจเมล็ดและแนวกรอบ", "Soil unchanged. Check seeds and grid alignment.")
                        "tool" -> tr("ไม่พบเคียว • แตะแปลงข้าวสุกแล้วเปิดใหม่", "No sickle. Select ripe wheat and retry.")
                        "unchanged" -> tr("แปลงไม่เปลี่ยน • ตรวจพื้นที่ในยุ้งฉางและตำแหน่งเคียว", "Field unchanged. Check silo space and sickle position.")
                        else -> changed
                    })
                    is HarvestCycle.Step.Touch -> {
                        if (!swept && (planting || step.points.size > 1)) before = maxOf(before,count)
                        val path = step.points.map { OverlayPoint(
                            (it.x.toDouble()*width/fw).roundToInt(),(it.y.toDouble()*height/fh).roundToInt()) }
                        val bubble = FloatingOverlayService.bubbleBounds()
                        if (bubble == null || path.any { it.x !in 1 until width || it.y !in 1 until height ||
                                bubble.contains(it.x,it.y) } || path.zipWithNext().any { (a,b) ->
                                Rect.intersects(bubble,Rect(minOf(a.x,b.x),minOf(a.y,b.y),maxOf(a.x,b.x)+1,maxOf(a.y,b.y)+1))
                            }) {
                            end(tr("ย้าย W ให้พ้นแปลงแล้วเปิดใหม่", "Move W away from the field and retry."))
                            return@post
                        }
                        if (!valid() || !HarvestAccess.perform(path) { ok ->
                            if (valid()) {
                                if (ok) {
                                    if (path.size > 1) swept = true
                                    next(if (path.size == 1) 450 else 800)
                                }
                                else end(tr("การแตะถูกยกเลิก", "Gesture cancelled"))
                            }
                        }) end(lost)
                    }
                }
            }
        }
    }
}
