package com.wutflow.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

internal class HarvestRequest(val area: HarvestArea, val repeat: Boolean, val thai: Boolean)

/** Exactly one capture or gesture at a time. Reject completions belonging to a stopped session. */
internal class HarvestRunner(
    private val request: HarvestRequest,
    private val capture: () -> Unit,
    private val stop: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val cycle = HarvestCycle(request.repeat)
    private var closed = false
    private var started = false
    private var startupPolls = 0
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
            if (!HarvestAccess.foreground()) {
                if (!started && ++startupPolls < 10) next(250) else end(lost)
                return@postDelayed
            }
            started = true
            main.postDelayed(timeout, 4000)
            capture()
        },delay)
    }

    fun receive(bitmap: Bitmap, displayWidth: Int, displayHeight: Int) {
        if (!valid() || !HarvestAccess.foreground()) { bitmap.recycle(); end(lost); return }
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
                HarvestVision.inspect(HarvestFrame(fw,fh,pixels),request.area)
            }
            bitmap.recycle()
            main.post {
                if (!valid()) { end(lost); return@post }
                if (result.isFailure || SystemClock.elapsedRealtime()-taken > 1100L) {
                    end(tr("ตรวจภาพไม่ทัน • หยุดแล้ว", "Stale frame. Stopped."))
                    return@post
                }
                when (val step = cycle.inspect(result.getOrNull(),fh)) {
                    HarvestCycle.Step.Scan -> next(1250)
                    HarvestCycle.Step.Confirm -> next(230)
                    is HarvestCycle.Step.Stop -> end(when (step.reason) {
                        "done" -> tr("จบรอบเก็บเกี่ยว", "Harvest pass complete")
                        "tool" -> tr("ไม่พบเคียว • แตะแปลงข้าวสุกแล้วเปิดใหม่", "No sickle. Select ripe wheat and retry.")
                        "unchanged" -> tr("แปลงไม่เปลี่ยน • ตรวจพื้นที่ในยุ้งฉางและตำแหน่งเคียว", "Field unchanged. Check silo space and sickle position.")
                        else -> changed
                    })
                    is HarvestCycle.Step.Touch -> {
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
                                if (ok) next(if (path.size == 1) 450 else 800)
                                else end(tr("การแตะถูกยกเลิก", "Gesture cancelled"))
                            }
                        }) end(lost)
                    }
                }
            }
        }
    }
}
