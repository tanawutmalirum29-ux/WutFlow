package com.wutflow.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class HarvestMode { AUTO, SCAN, WHEAT_TASK, WHEAT_HARVEST }
internal class HarvestRequest(val area: HarvestArea, val repeat: Boolean, val thai: Boolean,
                              val mode: HarvestMode = HarvestMode.AUTO) {
    init {
        // Legacy calibrated and fixed-coordinate profiles must never reach a live session.
        require(area == HarvestArea.screen || area == HarvestArea.center)
    }

    var focus: String? = null
    var scanJournalToken:Int?=null
    var scanFrames = 0
    var scanChecks = 0
    var scanCount = 0

}

/** Exactly one capture or gesture at a time. Reject completions belonging to a stopped session. */
internal class HarvestRunner(
    private val request: HarvestRequest,
    private val capture: () -> Unit,
    private val stop: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val tracker = FarmTracker()
    private val screenScanner = ScreenObjectScan(VisionBrain::screenScan,propose=VisionBrain::proposalBoxes,aiVersion=VisionBrain::activeVersion,layout=VisionBrain::layoutBoxes,template=VisionBrain::farmTemplate)
    private val focus = FocusGuard()
    private val cycle = HarvestCycle(request.repeat)
    private val visibleWheat = VisibleWheatCycle(request.mode==HarvestMode.WHEAT_HARVEST)
    private var closed = false
    private var started = false
    private var startupPolls = 0
    private var lateScanFrames=0
    private var journalToken:Int?=null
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
        if(request.mode==HarvestMode.SCAN) {
            journalToken=request.scanJournalToken ?: ScanLayoutJournal.begin()
            request.scanJournalToken=journalToken
        }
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
        if(request.mode==HarvestMode.SCAN)ScanLayoutJournal.seal(journalToken)
        HarvestAccess.onLost = null
        HarvestAccess.onWindowChange = null
        main.removeCallbacksAndMessages(null)
        worker.shutdown()
    }

    private fun next(delay: Long) {
        main.removeCallbacks(timeout)
        val pending = Runnable {
            if (!valid()) { end(lost); return@Runnable }
            if (!HarvestAccess.foreground()) {
                if (!started && ++startupPolls < 10) next(250) else end(lost)
                return@Runnable
            }
            started = true
            main.postDelayed(timeout, 4000)
            // Keep displayed scan annotations visible across captures. The
            // read-only scanner masks its own thin outlines and rejects a moved
            // camera before it can use a contaminated frame.
            capture()
        }
        main.postDelayed(pending,delay)
    }

    /** Explicit separate path: no farm tracker, planner or gesture injection. */
    private fun receiveScan(bitmap: Bitmap,displayWidth: Int,displayHeight: Int,taken: Long) {
        val fw=bitmap.width;val fh=bitmap.height
        val bubble=FloatingOverlayService.bubbleBounds()
        val mask=bubble?.let {
            val x=(it.left.toDouble()*fw/displayWidth).roundToInt()
            val y=(it.top.toDouble()*fh/displayHeight).roundToInt()
            val right=(it.right.toDouble()*fw/displayWidth).roundToInt()
            val bottom=(it.bottom.toDouble()*fh/displayHeight).roundToInt()
            ScanBox(x,y,right-x,bottom-y)
        }
        worker.execute {
            val result=runCatching {
                val pixels=IntArray(fw*fh)
                bitmap.getPixels(pixels,0,fw,0,0,fw,fh)
                screenScanner.observe(HarvestFrame(fw,fh,pixels),mask,annotationsVisible=true) { tracked ->
                    main.post {
                        if(valid() && request.mode==HarvestMode.SCAN && HarvestAccess.foreground() &&
                            SystemClock.elapsedRealtime()-taken<600L) {
                            request.scanCount=tracked.size
                            FloatingOverlayService.scanFrame(request,tracked,fw,fh,displayWidth,displayHeight)
                        }
                    }
                }.also { matches ->
                    val current=VisionBrain.state
                    ScanLayoutJournal.record(matches,fw,fh,current?.release?.version,current?.release?.key,VisionBrain.farmTemplate(),journalToken,screenScanner.registration)
                }
            }
            bitmap.recycle()
            main.post {
                if(!valid() || request.mode!=HarvestMode.SCAN || !HarvestAccess.foreground()) { end(lost);return@post }
                if(result.isFailure) {
                    FloatingOverlayService.hideScanAnnotations(request)
                    end(tr("ตรวจภาพไม่ทัน • หยุดแล้ว","Scan frame too old. Stopped."))
                    return@post
                }
                // An isolated slow frame cannot stop read-only scanning or leave stale boxes.
                if(SystemClock.elapsedRealtime()-taken>850L) {
                    if(++lateScanFrames>=3) FloatingOverlayService.hideScanAnnotations(request)
                    next(35)
                    return@post
                }
                lateScanFrames=0
                val matches=result.getOrThrow()
                request.scanFrames++
                request.scanChecks+=screenScanner.lastChecked
                request.scanCount=matches.size
                FloatingOverlayService.scanFrame(request,matches,fw,fh,displayWidth,displayHeight)
                next(if(screenScanner.lastMoving) 35 else 80)
            }
        }
    }

    /** Dedicated selected-field action: no legacy grid, map writes or model inference required.
     * Every gesture is tied to a fresh, positively verified frame and the foreground game. */
    private fun receiveVisibleWheat(bitmap:Bitmap,displayWidth:Int,displayHeight:Int,taken:Long){
        val fw=bitmap.width;val fh=bitmap.height
        val bubble=FloatingOverlayService.bubbleBounds()
        val mask=bubble?.let{b->
            val x=(b.left.toDouble()*fw/displayWidth).roundToInt();val y=(b.top.toDouble()*fh/displayHeight).roundToInt()
            val r=(b.right.toDouble()*fw/displayWidth).roundToInt();val bottom=(b.bottom.toDouble()*fh/displayHeight).roundToInt()
            ScanBox(x,y,r-x,bottom-y)
        }
        worker.execute{
            val outcome=runCatching{
                val pixels=IntArray(fw*fh);bitmap.getPixels(pixels,0,fw,0,0,fw,fh)
                visibleWheat.inspect(HarvestFrame(fw,fh,pixels),mask)
            }
            bitmap.recycle()
            main.post{
                if(!valid() || request.mode !in setOf(HarvestMode.WHEAT_TASK,HarvestMode.WHEAT_HARVEST) || !HarvestAccess.foreground()){end(lost);return@post}
                if(outcome.isFailure || SystemClock.elapsedRealtime()-taken>1100){end(tr("ภาพไม่ชัดหรือไม่ทัน • ไม่ส่งคำสั่งซ้ำ","Frame incomplete or stale. No repeated gesture."));return@post}
                when(val step=outcome.getOrThrow()){
                    VisibleWheatCycle.Step.Wait->next(240)
                    is VisibleWheatCycle.Step.Stop->end(when(step.reason){
                        "harvested"->tr("เกี่ยวข้าวสำเร็จ • ยืนยันดินว่าง 12/12 ช่อง","Wheat harvested • 12/12 empty tiles verified")
                        "tool"->tr("ยังยืนยันเคียวไม่ได้ • แตะแปลงข้าวสุกให้เคียวแสดง","Sickle not verified. Open the ripe-wheat picker.")
                        "ripe_field"->tr("ไม่พบข้าวสุกครบแปลง 4×3 • ไม่ได้แตะ","No complete ripe 4×3 wheat bed. No touch.")
                        "harvest_unverified"->tr("ลากเกี่ยวแล้ว • ยืนยันดินว่าง ${step.planted}/12 ช่อง ไม่ลากซ้ำ","Harvest drag • ${step.planted}/12 empty tiles verified; no repeat.")
                        "planted"->tr("ปลูกข้าวสำเร็จ • ยืนยันต้นอ่อน 12/12 ช่อง","Wheat planted • 12/12 shoots verified")
                        "seed"->tr("ยังยืนยันเมล็ดข้าวไม่ได้ • เปิดหน้าแรกของเมนูเมล็ด","Wheat seed not verified. Open seed page 1.")
                        "field"->tr("ไม่พบแปลงว่าง 4×3 ที่เลือกครบ • แตะแปลงว่างให้เมล็ดแสดง","No complete selected 4×3 empty field. Open its seed picker.")
                        "unchanged"->if(request.mode==HarvestMode.WHEAT_HARVEST)tr("ข้าวยังสุก • ไม่เกี่ยวซ้ำ","Wheat unchanged. No repeat drag.")else tr("ดินยังว่าง • ไม่ปลูกซ้ำ","Soil unchanged. No repeat drag.")
                        "unverified"->tr("ลากแล้ว • ยืนยันต้นอ่อน ${step.planted}/12 ช่อง ไม่ลากซ้ำ","Dragged • ${step.planted}/12 shoots verified; no repeat.")
                        else->changed
                    })
                    is VisibleWheatCycle.Step.Drag->{
                        val path=step.points.map{p->OverlayPoint((p.x.toDouble()*displayWidth/fw).roundToInt(),(p.y.toDouble()*displayHeight/fh).roundToInt())}
                        val controls=FloatingOverlayService.bubbleBounds()
                        if(path.size!=13 || controls==null || path.any{p->p.x !in 1 until displayWidth || p.y !in 1 until displayHeight || controls.contains(p.x,p.y)} ||
                            path.zipWithNext().any{(a,b)->Rect.intersects(controls,Rect(minOf(a.x,b.x),minOf(a.y,b.y),maxOf(a.x,b.x)+1,maxOf(a.y,b.y)+1))}){
                            end(tr("ย้าย W ให้พ้นเครื่องมือและแปลงแล้วลองใหม่","Move W away from the tool and plot."));return@post}
                        if(!valid() || !HarvestAccess.perform(path,durationMs=2000L){ok->
                            if(valid()){if(ok)next(720)else end(tr("การลากถูกยกเลิก","Drag cancelled"))}
                        })end(lost)
                    }
                }
            }
        }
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
        if(request.mode in setOf(HarvestMode.WHEAT_TASK,HarvestMode.WHEAT_HARVEST)){
            receiveVisibleWheat(bitmap,displayWidth,displayHeight,taken);return
        }
        if (request.mode == HarvestMode.SCAN) {
            receiveScan(bitmap,displayWidth,displayHeight,taken)
            return
        }
        val bubble = FloatingOverlayService.bubbleBounds()
        worker.execute {
            val fw = bitmap.width
            val fh = bitmap.height
            val result = runCatching {
                val pixels = IntArray(fw*fh)
                bitmap.getPixels(pixels,0,fw,0,0,fw,fh)
                val frame = HarvestFrame(fw,fh,pixels)
                val mask = GameBounds.FULL.mask(fw,fh,bubble?.let { FrameMask(it.left*fw/displayWidth-10, it.top*fh/displayHeight-10,
                    it.right*fw/displayWidth+10, it.bottom*fh/displayHeight+10) })
                val reading = tracker.read(frame, mask, acting = true)
                val area = reading.pose?.area(request.area)
                val patch = if (reading.ready && area != null) HarvestVision.inspect(frame,area) else null
                Triple(reading, area, patch)
            }
            bitmap.recycle()
            main.post {
                if (!valid() || !HarvestAccess.foreground()) { end(lost); return@post }
                if (result.isFailure || SystemClock.elapsedRealtime()-taken > 1100L) {
                    end(tr("ตรวจภาพไม่ทัน • หยุดแล้ว", "Stale frame. Stopped."))
                    return@post
                }
                val (reading, area, patch) = result.getOrThrow()
                val status = focus.check(reading,area)
                focus.lastShift?.let { request.focus = it.report(width,height,request.thai) }
                if (status != FocusGuard.Result.READY) {
                    when (status) {
                        FocusGuard.Result.WAIT -> next(125)
                        FocusGuard.Result.ZOOM -> end(tr("ซูมต่างจากตอนล็อก • ปรับให้ตรงป้าย", "Zoom changed. Match the board."))
                        FocusGuard.Result.CLIPPED -> end(tr("กรอบพ้นจอ • เลื่อนให้เห็นทั้งแปลง", "Bring the entire field into view."))
                        else -> end(if (reading.frozen) tr("ภาพค้าง • หยุดส่งคำสั่ง", "Frozen image. Stopped.")
                            else tr("ยืนยันตำแหน่งไม่ได้ • หยุดแล้ว", "Camera position uncertain. Stopped."))
                    }
                    return@post
                }
                focus.movement?.let {
                    cycle.relocate(it,fw,fh)
                }
                when (val step = cycle.inspect(patch,fh)) {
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
                        val controls = FloatingOverlayService.bubbleBounds()
                        if (controls == null || path.any { it.x !in 1 until width || it.y !in 1 until height ||
                                controls.contains(it.x,it.y) } || path.zipWithNext().any { (a,b) ->
                                Rect.intersects(controls,Rect(minOf(a.x,b.x),minOf(a.y,b.y),maxOf(a.x,b.x)+1,maxOf(a.y,b.y)+1))
                            }) {
                            end(tr("ย้าย W ให้พ้นแปลงแล้วเปิดใหม่", "Move W away from the field and retry."))
                            return@post
                        }
                        if (request.mode != HarvestMode.AUTO || !valid() || !HarvestAccess.perform(path) { ok ->
                            if (valid()) {
                                if (ok) {
                                    focus.afterGesture(tap = path.size == 1)
                                    next(if (path.size == 1) 210 else 650)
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
