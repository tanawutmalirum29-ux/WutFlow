package com.wutflow.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal enum class HarvestMode { SCAN, WHEAT_LOOP }
internal class HarvestRequest(val area: HarvestArea, val thai: Boolean,
                              val mode: HarvestMode, val autoHarvest:Boolean=true, val autoPlant:Boolean=true, val targetSlot:String?=null) {
    init {
        // Legacy calibrated and fixed-coordinate profiles must never reach a live session.
        require(area == HarvestArea.screen || area == HarvestArea.center)
    }

    var focus: String? = null
    var progress: String? = null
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
    private val screenScanner = ScreenObjectScan(VisionBrain::screenScan,propose=VisionBrain::proposalBoxes,aiVersion=VisionBrain::activeVersion,layout=VisionBrain::layoutBoxes,template=VisionBrain::farmTemplate)
    private val production = WheatProductionCycle(request.autoHarvest,request.autoPlant)
    private var selectedBed=false
    private var navigating=true
    private val template=VisionBrain.farmTemplate()
    private val target=template.points.firstOrNull{it.field&&it.slot==request.targetSlot}
    private var navigationFrames=0
    private var cropWaitStarted=0L
    private var pans=0
    private var panReference:HarvestFrame?=null
    private var panVector:OverlayPoint?=null
    private var panWait=0
    private var lastFound:WheatBedChoice?=null
    private data class Analysis(val frame:HarvestFrame,val nav:WheatMapNavigator.Step?,val step:WheatProductionCycle.Step?)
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

    /** Dedicated selected-field action: no legacy grid or map writes. Read-only map registration guides camera navigation.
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
                val f=HarvestFrame(fw,fh,pixels)
                if(navigating){
                    val point=target ?: error("No map slot")
                    val prior=panReference
                    val vector=panVector
                    if(prior!=null && vector!=null){
                        val motion=ScreenCameraMotion.estimate(prior,f,mask)
                        if(motion==null || motion.dx*vector.x+motion.dy*vector.y<=0){
                            if(++panWait>=8)error("Camera did not move as expected")
                            return@runCatching Analysis(f,WheatMapNavigator.Step.Inspect,null)
                        }
                        panReference=null;panVector=null;panWait=0
                    }
                    val matches=screenScanner.observe(f,mask)
                    val fit=WheatMapNavigator.readyFit(template,matches,f)
                    val choices=production.choices(f,mask).filter{!selectedBed||!it.sowing}
                    Analysis(f,WheatMapNavigator.decide(f,mask,point,fit,choices,matches),null)
                }else Analysis(f,null,production.inspect(f,mask,SystemClock.elapsedRealtime()))
            }
            bitmap.recycle()
            main.post{
                if(!valid() || request.mode!=HarvestMode.WHEAT_LOOP || !HarvestAccess.foreground()){end(lost);return@post}
                if(outcome.isFailure || SystemClock.elapsedRealtime()-taken>(if(navigating)1800L else 1100L)){end(tr("ภาพไม่ชัดหรือไม่ทัน • ไม่ส่งคำสั่งซ้ำ","Frame incomplete or stale. No repeated gesture."));return@post}
                val read=outcome.getOrThrow()
                if(read.nav!=null){
                    when(val nav=requireNotNull(read.nav)){
                        WheatMapNavigator.Step.WaitForCrop->{
                            lastFound=null
                            if(cropWaitStarted==0L)cropWaitStarted=SystemClock.elapsedRealtime()
                            if(SystemClock.elapsedRealtime()-cropWaitStarted>180_000L)end(tr("แปลงที่เลือกยังไม่พร้อม • ไม่ลงมือผิดพืช","Selected bed not ready. No crop gesture."))
                            else{FloatingOverlayService.wheatProgress(request,tr("รอข้าวสุก","Wait for crop"));next(5000)}
                        }
                        WheatMapNavigator.Step.Inspect->{
                            lastFound=null
                            if(++navigationFrames>=72)end(tr("หาตำแหน่งแปลงจากผังไม่ได้ • ตรวจจุดอ้างอิงและสภาพแปลง","Could not verify the mapped bed and landmarks"))
                            else next(260)
                        }
                        is WheatMapNavigator.Step.Found->{
                            val prior=lastFound;lastFound=nav.choice
                            if(prior==null||prior.sowing!=nav.choice.sowing||!prior.field.stable(nav.choice.field)){
                                if(++navigationFrames>=72)end(changed)else next(260)
                            }else{
                                if(!selectedBed){production.select(nav.choice,read.frame);selectedBed=true}
                                else production.returnToBed(nav.choice,read.frame,SystemClock.elapsedRealtime())
                                navigating=false;navigationFrames=0;pans=0;lastFound=null;cropWaitStarted=0L
                                FloatingOverlayService.wheatProgress(request,tr("พบแปลง","Found bed"));next(240)
                            }
                        }
                        is WheatMapNavigator.Step.Pan->{
                            lastFound=null
                            if(++pans>8){end(tr("เลื่อนไม่ถึงแปลงตามผัง • หยุดแล้ว","Map navigation limit reached"));return@post}
                            panReference=read.frame;panVector=OverlayPoint(nav.points.last().x-nav.points.first().x,nav.points.last().y-nav.points.first().y)
                            dispatchPan(nav.points,fw,fh,displayWidth,displayHeight)
                        }
                    }
                    return@post
                }
                when(val step=requireNotNull(read.step)){
                    WheatProductionCycle.Step.InspectAgain->next(240)
                    is WheatProductionCycle.Step.Growing->waitForGrowth(step.remainingMs)
                    is WheatProductionCycle.Step.Action->dispatchVisible(step.points,step.sowing,fw,fh,displayWidth,displayHeight)
                    is WheatProductionCycle.Step.Stop->end(when(step.reason){
                        "harvested"->tr("เกี่ยวข้าวสำเร็จ • ดินว่าง 12/12 ช่อง","Wheat harvested • 12/12 empty tiles verified")
                        "tool"->tr("ยังยืนยันเคียวไม่ได้ • ไม่ลากผิดจุด","Sickle not verified. No drag.")
                        "ripe_field"->tr("แปลงเดิมยังไม่สุกครบหรือพ้นจอ • หยุดแล้ว","Locked bed not ripe or not visible. Stopped.")
                        "harvest_unverified"->tr("ลากเกี่ยวแล้ว • ยืนยันดินว่าง ${step.verified}/12 ช่อง ไม่ปลูกทับ","Harvest drag • ${step.verified}/12 verified; no sowing.")
                        "planted"->tr("ปลูกข้าวสำเร็จ • ต้นอ่อน 12/12 ช่อง","Wheat planted • 12/12 shoots verified")
                        "seed"->tr("ยังยืนยันเมล็ดข้าวหน้าแรกไม่ได้ • ไม่ลากผิดเมล็ด","Wheat seed not verified. No drag.")
                        "field","no_bed"->tr("ไม่พบแปลงเดิมที่ว่างครบ • หยุดแล้ว","Locked bed is not completely empty. Stopped.")
                        "unchanged"->tr("แปลงไม่เปลี่ยน • ไม่ลากซ้ำ","Bed unchanged. No repeat drag.")
                        "unverified"->tr("ลากแล้ว • ยืนยันต้นอ่อน ${step.verified}/12 ช่อง ไม่ลากซ้ำ","Dragged • ${step.verified}/12 shoots verified; no repeat.")
                        else->changed
                    })
                }
            }
        }
    }

    private fun dispatchPan(points:List<OverlayPoint>,fw:Int,fh:Int,dw:Int,dh:Int){
        val path=points.map{p->OverlayPoint((p.x.toDouble()*dw/fw).roundToInt(),(p.y.toDouble()*dh/fh).roundToInt())}
        val controls=FloatingOverlayService.bubbleBounds()
        if(path.size!=2||controls==null||path.any{it.x !in 1 until dw||it.y !in 1 until dh||controls.contains(it.x,it.y)}||
            Rect.intersects(controls,Rect(minOf(path[0].x,path[1].x),minOf(path[0].y,path[1].y),maxOf(path[0].x,path[1].x)+1,maxOf(path[0].y,path[1].y)+1))){
            end(tr("W บังเส้นทางเลื่อนกล้อง","Move W clear of camera path"));return
        }
        main.removeCallbacks(timeout);main.postDelayed(timeout,4500)
        FloatingOverlayService.wheatProgress(request,tr("เลื่อนหาแปลง","Find plot"))
        if(!valid()||!HarvestAccess.perform(path,durationMs=650L){ok->
            if(valid()){if(ok)next(650)else end(tr("เลื่อนกล้องถูกยกเลิก","Camera drag cancelled"))}
        })end(lost)
    }

    private fun waitForGrowth(remaining:Long){
        main.removeCallbacks(timeout)
        val until=SystemClock.elapsedRealtime()+remaining
        fun tick(){
            if(!valid() || !HarvestAccess.foreground()){end(lost);return}
            val left=until-SystemClock.elapsedRealtime()
            if(left<=0){navigating=true;navigationFrames=0;pans=0;lastFound=null;cropWaitStarted=0L;FloatingOverlayService.wheatProgress(request,tr("หาแปลงเดิม","Find same bed"));next(0);return}
            val sec=(left+999)/1000
            FloatingOverlayService.wheatProgress(request,"%d:%02d".format(sec/60,sec%60))
            main.postDelayed({tick()},minOf(1000L,left))
        }
        tick()
    }

    private fun dispatchVisible(points:List<OverlayPoint>,sowing:Boolean,fw:Int,fh:Int,dw:Int,dh:Int){
        val tap=points.size==1
        val path=points.map{p->OverlayPoint((p.x.toDouble()*dw/fw).roundToInt(),(p.y.toDouble()*dh/fh).roundToInt())}
        val controls=FloatingOverlayService.bubbleBounds()
        if((!tap && path.size!=13) || controls==null || path.any{p->p.x !in 1 until dw || p.y !in 1 until dh || controls.contains(p.x,p.y)} ||
            path.zipWithNext().any{(a,b)->Rect.intersects(controls,Rect(minOf(a.x,b.x),minOf(a.y,b.y),maxOf(a.x,b.x)+1,maxOf(a.y,b.y)+1))}){
            end(tr("ย้าย W ให้พ้นเครื่องมือและแปลงแล้วลองใหม่","Move W away from the tool and plot."));return
        }
        main.removeCallbacks(timeout);main.postDelayed(timeout,4500)
        FloatingOverlayService.wheatProgress(request,if(tap)tr("เปิดเครื่องมือ","Open tool")else tr("กำลังลาก","Dragging"))
        if(!valid() || !HarvestAccess.perform(path,durationMs=2000L){ok->
            if(valid()){if(ok){production.gestureCompleted(points.size,sowing,SystemClock.elapsedRealtime());FloatingOverlayService.wheatProgress(request,if(tap)tr("ตรวจเครื่องมือ","Check tool")else tr("ตรวจผล","Verify"));next(if(tap)360 else 720)}
                else end(tr("การแตะหรือลากถูกยกเลิก","Gesture cancelled"))}
        })end(lost)
    }

    fun receive(bitmap: Bitmap, displayWidth: Int, displayHeight: Int) {
        if (!valid() || !HarvestAccess.foreground()) { bitmap.recycle(); end(lost); return }
        if (displayWidth <= displayHeight || (width > 0 && (width != displayWidth || height != displayHeight))) {
            bitmap.recycle();end(tr("เปิดเกมแนวนอน","Use landscape."));return
        }
        width=displayWidth;height=displayHeight
        val taken=SystemClock.elapsedRealtime()
        if(request.mode==HarvestMode.SCAN)receiveScan(bitmap,displayWidth,displayHeight,taken)
        else receiveVisibleWheat(bitmap,displayWidth,displayHeight,taken)
    }
}
