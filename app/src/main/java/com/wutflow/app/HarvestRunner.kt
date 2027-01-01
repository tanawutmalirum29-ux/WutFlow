package com.wutflow.app

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import org.json.JSONObject
import org.json.JSONArray

internal enum class HarvestMode { SCAN, WHEAT_LOOP, PLANTING, SELLING, LAYOUT_AUDIT }
internal class HarvestRequest(val area: HarvestArea, val thai: Boolean,
                              val mode: HarvestMode, val autoHarvest:Boolean=true, val autoPlant:Boolean=true, val targetSlot:String?=null,
                              val planting: PlantingBook? = null, val record: Boolean = false, val autoSell:Boolean=false) {
    init {
        // Legacy calibrated and fixed-coordinate profiles must never reach a live session.
        require(area == HarvestArea.screen || area == HarvestArea.center)
    }

    val trace=RecordingTrace(record)
    var paused = false
        set(value) {
            if (field == value) return
            field = value
            if(record)trace.event("pause",plotNumber,JSONObject().put("paused",value))
            planting?.onEdit?.invoke()
        }
    var plotNumber: Int? = null
    var wakeAt: Long? = null
    var waitReason: String? = null
    var focus: String? = null
    var progress: String? = null
    var scanJournalToken:Int?=null
    var scanFrames = 0
    var scanChecks = 0
    var scanCount = 0

}

/** Exactly one capture or gesture at a time. Reject completions belonging to a stopped session. */
internal class HarvestRunner(
    private val context: Context,
    private val request: HarvestRequest,
    private val capture: () -> Unit,
    private val stop: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val screenScanner = ScreenObjectScan(VisionBrain::screenScan,propose=VisionBrain::proposalBoxes,aiVersion=VisionBrain::activeVersion,layout=VisionBrain::layoutBoxes,template=VisionBrain::farmTemplate)
    private var production = WheatProductionCycle(request.autoHarvest,request.autoPlant)
    private var selectedBed=false
    private var navigating=true
    private val template=VisionBrain.farmTemplate()
    private val cameraCalibration=CameraPanCalibration()
    private val moveGuard = FarmMoveGuard()
    private val auditModelVersion=if(request.mode==HarvestMode.LAYOUT_AUDIT)VisionBrain.activeVersion() else null
    private val audit=if(request.mode==HarvestMode.LAYOUT_AUDIT)LayoutAudit(template,BuildConfig.VERSION_NAME,
        auditModelVersion,cameraCalibration,
        { frame,mask->screenScanner.observe(frame,mask,navigating=true) },
        VisionBrain::auditScan,{view->request.trace.event("layout_audit_view",null,view)}) else null
    private var auditReason="STOPPED"
    private data class ZoomCheck(val pinch: Pinch, val fw: Int, val fh: Int, val requested: Long,
                                 val shop: ShopVisit.Step.Act?, val owner: ShopVisit?, val plot: PlantingVisit?,
                                 val auditStep: LayoutAudit.Step.Zoom? = null)
    private var zoomCheck: ZoomCheck? = null
    private var sampleAfterZoom = false
    private val target=template.points.firstOrNull{it.field&&it.slot==request.targetSlot}
    private var navigationFrames=0
    private var cropWaitStarted=0L
    private var search=target?.let{WheatSearch(template,it,cameraCalibration)}
    private var lastFound:WheatBedChoice?=null
    private data class Analysis(val frame:HarvestFrame,val nav:WheatSearch.Reading?,val step:WheatProductionCycle.Step?)
    private var closed = false
    private var started = false
    private var startupPolls = 0
    private var lateScanFrames=0
    private var journalToken:Int?=null
    // Snapshot the actual W bounds before requesting a frame. A drag during
    // acquisition invalidates the image; the previous mask is also excluded
    // for the first frame after a move so old W pixels cannot look like motion.
    private var sampledBounds: android.graphics.Rect? = null
    private var previousBounds: android.graphics.Rect? = null
    private var frameMask: android.graphics.Rect? = null
    private var width = 0
    private var height = 0
    private fun tr(th: String, en: String) = if (request.thai) th else en
    private fun valid() = !closed && FloatingOverlayService.harvestRequest() === request
    private val lost = tr("หยุดแล้ว • เปิด Hay Day ให้อยู่ด้านหน้า", "Stopped. Bring Hay Day to the front.")
    private val changed = tr("หน้าจอเปลี่ยน • หยุดแล้ว", "Screen changed. Stopped.")
    private val timeout = Runnable { end(tr("หยุดแล้ว • ไม่ได้รับภาพหรือผลการแตะ", "No frame or gesture response. Stopped.")) }
    private fun end(message: String) {
        if (closed) return
        request.trace.event("stop",request.plotNumber,JSONObject().put("reason",message))
        if(auditReason=="STOPPED")auditReason=message
        close()
        stop(message)
    }

    private val slots = template.points.filter { it.field }.associateBy { it.slot }
    private val beganAt = System.currentTimeMillis()
    private val unseen = slots.keys.toMutableSet()
    private var location: LayoutPoint? = null
    private var visit: PlantingVisit? = null
    private var dragCompletedAt = 0L
    private var shopVisit: ShopVisit? = null
    private var shopDue = beganAt
    private var shopWaitReason: String? = null
    private val shopEnabled get()=request.mode==HarvestMode.SELLING || request.mode==HarvestMode.PLANTING && request.autoSell
    private val shopPrefs=context.getSharedPreferences("roadside_sale_v1",Context.MODE_PRIVATE)
    private fun adReadyAt()=shopPrefs.getLong("next_free_ad_ms",0L)
    private fun reserveAd(until:Long) = shopPrefs.edit().putLong("next_free_ad_ms",maxOf(adReadyAt(),until)).commit()

    private val recoveryHistory by lazy { ActiveVisionStore.history(context) }
    private var sleeping = false
    private val wake = Runnable {
        sleeping = false
        next(0)
    }

    fun start() {
        if(request.record)request.trace.settings(request.traceSettings())
        request.planting?.let { book ->
            book.onError = { end(tr("บันทึกแผนไม่ได้ • หยุดแล้ว", "Could not save plan. Stopped.")) }
            book.onEdit = {
                // A frame already in flight can finish, but its old visit can no longer act.
                visit?.let { unseen.add(it.point.slot) }
                visit = null
                if (sleeping) {
                    main.removeCallbacks(wake)
                    sleeping = false
                    next(100)
                }
            }
        }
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
        request.planting?.let { it.onEdit = null; it.onError = null }
        visit = null
        shopVisit = null
        zoomCheck = null
        FloatingOverlayService.hideScanAnnotations(request)
        FloatingOverlayService.restoreVisionFrame(request)
        FloatingOverlayService.restorePerformance(request)
        if(request.mode==HarvestMode.SCAN)ScanLayoutJournal.seal(journalToken)
        audit?.let { session->
            val report=session.finish(SystemClock.elapsedRealtime(),auditReason)
            val saved=runCatching{LayoutAuditStore.save(context,report)}.isSuccess
            request.focus=tr("พบจริง ","Verified ")+report.optInt("found_slots")+"/"+report.optInt("total_slots")+
                if(saved)tr(" • ดูรายงานในหน้าผัง"," • See layout audit report") else tr(" • บันทึกรายงานไม่ได้"," • Report save failed")
            // Small summary plus all per-slot view events already recorded
            // on the whole-screen clip clock. Never upload without consent.
            request.trace.event("layout_audit_finished",null,JSONObject()
                .put("found_slots",report.optInt("found_slots")).put("total_slots",report.optInt("total_slots"))
                .put("pans",report.optInt("pans")).put("zooms",report.optInt("zooms"))
                .put("verified_pans",report.optInt("verified_pans")).put("verified_zooms",report.optInt("verified_zooms"))
                .put("rejected_zoom_preflights",report.optInt("rejected_zoom_preflights"))
                .put("finished_reason",report.optString("finished_reason")).put("saved",saved))
            val slots=report.getJSONArray("slots")
            for(i in 0 until slots.length()){
                val entry=slots.getJSONObject(i)
                request.trace.event("layout_audit_slot",null,entry)
            }
        }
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
            if (FloatingOverlayService.controlsBusy(request)) { next(140); return@Runnable }
            if (request.mode in setOf(HarvestMode.PLANTING,HarvestMode.SELLING) && !selectWork()) return@Runnable
            main.postDelayed(timeout, 4000)
            // Unlike a read-only scan, a frame used for a gesture must contain
            // no guide pixels. Recheck ownership after the compositor delay.
            val hideGuide=request.mode!=HarvestMode.SCAN && FloatingOverlayService.prepareWheatCapture(request)
            val hidePerformance=!ScreenCaptureService.cleanObservation && FloatingOverlayService.suspendPerformance(request)
            if (hideGuide || hidePerformance) main.postDelayed({ sampleGame() }, 80)
            else sampleGame()
        }
        main.postDelayed(pending,delay)
    }

    // W remains visible: its measured bounds are excluded from every vision
    // and tool check. It is never treated as the underlying game pixels.
    private val sampleExpiry = Runnable {
        end(tr("อ่านภาพใต้ W ไม่สำเร็จ • หยุดแล้ว", "Clean frame timed out. Stopped."))
    }

    private fun sampleGame() {
        if (!valid() || !HarvestAccess.foreground()) return end(lost)
        fun retry() {
            FloatingOverlayService.restoreVisionFrame(request)
            FloatingOverlayService.restorePerformance(request)
            next(130)
        }
        if (request.mode in setOf(HarvestMode.PLANTING,HarvestMode.SELLING) && visit == null && shopVisit == null) return retry()
        val accepted = FloatingOverlayService.prepareVisionFrame(request) {
            if (!valid() || !HarvestAccess.foreground()) end(lost)
            else if (FloatingOverlayService.controlsBusy(request) || request.mode in setOf(HarvestMode.PLANTING,HarvestMode.SELLING) && visit == null && shopVisit == null) {
                main.removeCallbacks(sampleExpiry)
                retry()
            } else {
                val bounds=FloatingOverlayService.bubbleBounds()
                if(bounds==null) { main.removeCallbacks(sampleExpiry);retry() }
                else { sampledBounds=android.graphics.Rect(bounds);capture() }
            }
        }
        if (accepted) main.postDelayed(sampleExpiry, 800L)
        else retry()
    }

    private fun controlsInFrame(fw:Int,fh:Int,dw:Int,dh:Int): ScanBox? {
        val r = frameMask ?: return null
        val x = (r.left.toDouble()*fw/dw).toInt()
        val y = (r.top.toDouble()*fh/dh).toInt()
        return ScanBox(x, y, (r.right.toDouble()*fw/dw).toInt()-x+2,
            (r.bottom.toDouble()*fh/dh).toInt()-y+2)
    }

    /** Explicit separate path: no farm tracker, planner or gesture injection. */
    private fun receiveScan(bitmap: Bitmap,displayWidth: Int,displayHeight: Int,taken: Long,cleanWindow:Boolean) {
        val fw=bitmap.width;val fh=bitmap.height
        val mask=if(cleanWindow)null else controlsInFrame(fw,fh,displayWidth,displayHeight)
        worker.execute {
            val result=runCatching {
                val pixels=IntArray(fw*fh)
                bitmap.getPixels(pixels,0,fw,0,0,fw,fh)
                screenScanner.observe(HarvestFrame(fw,fh,pixels),mask,annotationsVisible=!cleanWindow) { tracked ->
                    main.post {
                        if(valid() && request.mode==HarvestMode.SCAN && HarvestAccess.foreground() &&
                            SystemClock.elapsedRealtime()-taken<600L) {
                            request.scanCount=tracked.size
                            FloatingOverlayService.scanFrame(request,tracked,fw,fh,displayWidth,displayHeight)
                        }
                    }
                }.also { matches ->
                    val current=VisionBrain.state
                    runCatching{ScanLearningCollector.consider(context,screenScanner,matches,mask,fw,fh)}
                    runCatching{ReviewSyncScheduler.request(context,current)}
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
                if(request.record)request.trace.event("scan",null,JSONObject()
                    .put("frame",request.scanFrames).put("checked",screenScanner.lastChecked)
                    .put("matches",JSONArray(matches.take(30).map{m->JSONObject().put("id",m.label.id)
                        .put("state",m.label.state).put("slot",m.layoutPoint?.slot ?: JSONObject.NULL)
                        .put("score",(m.score*1000).roundToInt()/1000.0)
                        .put("box",JSONArray(listOf(m.box.x,m.box.y,m.box.w,m.box.h)))}))
                    .put("width",fw).put("height",fh),sample=true)
                FloatingOverlayService.scanFrame(request,matches,fw,fh,displayWidth,displayHeight)
                next(if(screenScanner.lastMoving || screenScanner.remaining>0) 35 else 80)
            }
        }
    }

    private fun guide(message:String,fw:Int,fh:Int,dw:Int,dh:Int,
                      reading:WheatSearch.Reading?=null,path:List<OverlayPoint> = emptyList()){
        if(request.record && reading!=null)
            request.trace.event("navigation",request.plotNumber,ReadingTrace(reading),sample=path.isEmpty())
        val name=tr("แปลง","Plot")+" "+(request.plotNumber ?: target?.number?:"–")
        val status="$name  ·  #${request.scanFrames}  ·  $message"
        FloatingOverlayService.wheatProgress(request,message)
        FloatingOverlayService.wheatFrame(request,WheatGuide(status,reading.takeIf { path.isEmpty() },path,showStatus=false),fw,fh,dw,dh)
    }

    private fun navigationDelay(status: WheatSearch.Status, fallback: Long) = when (status) {
        WheatSearch.Status.CHECK_PAN, WheatSearch.Status.RELOCALIZE -> 75L
        WheatSearch.Status.LANDMARKS, WheatSearch.Status.SCANNING -> 90L
        else -> fallback
    }

    private fun describe(read:WheatSearch.Reading):String {
        if (read.recoveryReason=="PAN_EVIDENCE_DISAGREES") return if (read.status == WheatSearch.Status.CHECK_PAN)
            tr("ภาพยังยืนยันการเลื่อนไม่ได้ • ตรวจซ้ำ", "Camera measurement uncertain; rechecking")
            else tr("ยืนยันการเลื่อนไม่ได้ • หยุด", "Camera movement unverified; stopped")
        if (read.recoveryReason=="ZOOM_UNVERIFIED") return tr("ซูมแล้วภาพไม่เปลี่ยน • หยุดซูม","Zoom unverified. Stopped zooming.")
        if (read.recoveryReason=="NO_SAFE_PINCH") return tr("ไม่พบพื้นฟาร์มปลอดภัย • ข้ามซูม","No safe farm surface. Zoom skipped.")
        val action=when(read.status){
            WheatSearch.Status.SCANNING->tr("กำลังสแกนหาจุดอ้างอิง","Scanning for landmarks")
            WheatSearch.Status.LANDMARKS->tr("กำลังเทียบผัง","Matching layout")
            WheatSearch.Status.NO_GRASS->tr("ยังไม่พบจุดปลอดภัยให้ลากจอ","No safe camera drag start")
            WheatSearch.Status.ZOOM_IN->tr("ซูมเข้า","Zoom in")
            WheatSearch.Status.ZOOM_OUT->tr("ซูมออก","Zoom out")
            WheatSearch.Status.RELOCALIZE->tr("กำลังวัดตำแหน่งใหม่","Rechecking pose")
            WheatSearch.Status.SEARCH_PAN->tr("ลากหาจุดอ้างอิง","Dragging to find landmarks")
            WheatSearch.Status.TARGET_PAN->tr("ลากไปหาแปลง","Dragging toward plot")
            WheatSearch.Status.CHECK_PAN->tr("กำลังตรวจว่าจอขยับ","Checking camera movement")
            WheatSearch.Status.DISMISS_PICKER->tr("ปิดเมนูเมล็ดที่เปิดค้าง","Dismiss open seed menu")
            WheatSearch.Status.CHECK_PICKER->tr("ตรวจว่าเมนูปิดแล้ว","Checking picker closed")
            WheatSearch.Status.PICKER_BLOCKED->tr("เมนูปิดไม่ได้อย่างปลอดภัย • หยุดแล้ว","Picker cannot be closed safely. Stopped.")
            WheatSearch.Status.NO_MOTION->tr("ลากแล้วแต่ไม่พบการเลื่อนจอ • หยุดแล้ว","No camera movement detected. Stopped.")
            WheatSearch.Status.WRONG_WAY->tr("จอขยับไม่ตรงกับที่ลาก • หยุดแล้ว","Unexpected camera movement. Stopped.")
            WheatSearch.Status.LIMIT->tr("เลื่อนถึงขีดจำกัด • ยังยืนยันแปลงไม่ได้","Search limit reached. Plot unconfirmed.")
            WheatSearch.Status.VERIFY_BED->tr("กำลังยืนยันแปลง","Verifying plot")
            WheatSearch.Status.NOT_READY->tr("พบแปลง • รอช่องพร้อม","Plot found • waiting for tiles")
            WheatSearch.Status.UNREADABLE->if(read.selected==null)
                tr("เจอตำแหน่งตามผัง • กำลังตรวจขอบแปลง","Layout matched • verifying plot edges")
                else tr("พบแปลง • อ่านได้ ","Plot found • read ")+read.selected.tiles.count{it!=WheatTile.UNKNOWN}+"/"+read.selected.field.tileCount
        }
        val moved=read.motion?.let{tr("จอขยับแล้ว","Pan verified")+" (${it.dx}, ${it.dy})"}
        val fit=if(read.anchors>0)tr("อ้างอิง ","Anchors ")+read.anchors else null
        val direction = if (read.step is WheatMapNavigator.Step.Pan) read.goal?.let {
            tr("กล้อง ","Camera ") + it.arrow() + tr(" ลาก "," Drag ") + it.arrow(true)
        } else null
        return listOfNotNull(moved,action,direction,fit).joinToString("  ·  ")
    }

    /** Dedicated selected-field action: no legacy grid or map writes. Read-only map registration guides camera navigation.
     * Every gesture is tied to a fresh, positively verified frame and the foreground game. */
    private fun receiveVisibleWheat(bitmap:Bitmap,displayWidth:Int,displayHeight:Int,taken:Long){
        val fw=bitmap.width;val fh=bitmap.height
        val controls = controlsInFrame(fw,fh,displayWidth,displayHeight)
        request.scanFrames++
        val scanning=if(navigating)tr("กำลังสแกน","Scanning") else request.progress ?: tr("ตรวจแปลง","Inspecting")
        guide(scanning,fw,fh,displayWidth,displayHeight)
        worker.execute{
            val outcome=runCatching{
                val f=checkedFrame(bitmap,controls) ?: return@execute
                if(navigating){
                    val picker=CameraPanSafety.picker(f,controls)
                    val checking=if(picker==null)search?.checkRecovery(f,controls) else null
                    val matches=if(picker==null && checking==null)screenScanner.observe(f,controls,expectedDrag=search?.expectedDrag,
                        confirming=lastFound!=null,navigating=true) else emptyList()
                    // Never train from an opened picker while navigating.
                    if(picker==null && checking==null){
                        runCatching{ScanLearningCollector.consider(context,screenScanner,matches,controls,fw,fh)}
                        runCatching{ReviewSyncScheduler.request(context)}
                    }
                    val reading=checking ?: requireNotNull(search).observe(f,controls,matches,picker=picker,
                        controls=controls,reference=lastFound?.field){ visible ->
                        production.choices(f,controls,visible)
                    }
                    Analysis(f,reading,null)
                }else Analysis(f,null,production.inspect(f,controls,SystemClock.elapsedRealtime()))
            }
            bitmap.recycle()
            main.post{
                if(!valid() || request.mode!=HarvestMode.WHEAT_LOOP || !HarvestAccess.foreground()){end(lost);return@post}
                if(outcome.isFailure || SystemClock.elapsedRealtime()-taken>(if(navigating)1800L else 1100L)){end(tr("ภาพไม่ชัดหรือไม่ทัน • ไม่ส่งคำสั่งซ้ำ","Frame incomplete or stale. No repeated gesture."));return@post}
                val read=outcome.getOrThrow()
                val report=read.nav
                if(report!=null){
                    val status=describe(report)
                    val nav=report.step
                    val path=(nav as? WheatMapNavigator.Step.Pan)?.points.orEmpty()
                    // Never leave stationary boxes behind once the map starts moving.
                    guide(status,fw,fh,displayWidth,displayHeight,report,path)
                    if(!valid())return@post
                    when(report.status){
                        WheatSearch.Status.NO_GRASS,WheatSearch.Status.NO_MOTION,WheatSearch.Status.WRONG_WAY,WheatSearch.Status.LIMIT,WheatSearch.Status.PICKER_BLOCKED->{
                            end(status);return@post
                        }
                        else->Unit
                    }
                    when(nav){
                        WheatMapNavigator.Step.WaitForCrop->{
                            lastFound=null
                            if(report.status==WheatSearch.Status.UNREADABLE){
                                if(selectedBed && request.autoHarvest){
                                    // The crop may be covered or still growing. Retain
                                    // the selected plot and recheck; no blind gesture.
                                    FloatingOverlayService.wheatProgress(request,tr("รอตรวจแปลงเดิม","Waiting for same bed"))
                                    next(5000)
                                }else if(++navigationFrames>=40)end(tr("ยังอ่านแปลงไม่ครบ • ตรวจขนาดและสิ่งบัง","Check zoom and obstructions. Plot unclear."))
                                else next(220)
                            }else{
                                if(cropWaitStarted==0L)cropWaitStarted=SystemClock.elapsedRealtime()
                                if(!request.autoHarvest && SystemClock.elapsedRealtime()-cropWaitStarted>180_000L)end(tr("แปลงที่เลือกยังไม่พร้อม","Selected bed not ready."))
                                else{FloatingOverlayService.wheatProgress(request,tr("รอแปลง","Waiting"));next(5000)}
                            }
                        }
                        WheatMapNavigator.Step.Inspect->{
                            lastFound=null
                            FloatingOverlayService.wheatProgress(request,status)
                            if(++navigationFrames>=32){
                                if(report.status==WheatSearch.Status.NO_GRASS)end(status)
                                else end(tr("จุดอ้างอิงไม่พอ • ให้เห็นแปลงและเล้าไก่หรือเครื่องผลิตในจอ","Show plots and coops or machines together."))
                            }else next(navigationDelay(report.status,180))
                        }
                        is WheatMapNavigator.Step.Found->{
                            val prior=lastFound;lastFound=nav.choice
                            if(prior==null||prior.sowing!=nav.choice.sowing||!prior.field.stable(nav.choice.field)){
                                if(++navigationFrames>=40)end(changed)else next(45)
                            }else{
                                if(!selectedBed){production.select(nav.choice,read.frame);selectedBed=true}
                                else production.returnToBed(nav.choice,read.frame,SystemClock.elapsedRealtime())
                                navigating=false;navigationFrames=0;lastFound=null;cropWaitStarted=0L
                                FloatingOverlayService.wheatProgress(request,tr("พบแปลง","Found bed"));next(220)
                            }
                        }
                        is WheatMapNavigator.Step.Zoom->{
                            lastFound = null
                            dispatchZoom(nav.pinch,fw,fh)
                        }
                        is WheatMapNavigator.Step.Pan->{
                            lastFound=null
                            dispatchPan(nav.points,fw,fh,displayWidth,displayHeight)
                        }
                        is WheatMapNavigator.Step.Dismiss->{
                            lastFound=null
                            dispatchPan(listOf(nav.point),fw,fh,displayWidth,displayHeight,dismiss=true)
                        }
                    }
                    return@post
                }
                when(val step=requireNotNull(read.step)){
                    WheatProductionCycle.Step.InspectAgain->next(240)
                    is WheatProductionCycle.Step.Growing->waitForGrowth(step.remainingMs)
                    is WheatProductionCycle.Step.Action->dispatchVisible(step.points,step.sowing,fw,fh,displayWidth,displayHeight)
                    is WheatProductionCycle.Step.Stop->end(when(step.reason){
                        "harvested"->tr("เกี่ยวข้าวสำเร็จ • ดินว่าง ${step.verified}/${production.tileCount ?: step.verified} ช่อง","Wheat harvested • ${step.verified}/${production.tileCount ?: step.verified} empty tiles verified")
                        "tool"->tr("ยังยืนยันเคียวไม่ได้ • ไม่ลากผิดจุด","Sickle not verified. No drag.")
                        "ripe_field"->tr("แปลงเดิมยังไม่สุกครบหรือพ้นจอ • หยุดแล้ว","Locked bed not ripe or not visible. Stopped.")
                        "harvest_unverified"->tr("ลากเกี่ยวแล้ว • ยืนยันดินว่าง ${step.verified}/${production.tileCount ?: target?.wheatShape?.tileCount ?: 12} ช่อง ไม่ปลูกทับ","Harvest drag • ${step.verified}/${production.tileCount ?: target?.wheatShape?.tileCount ?: 12} verified; no sowing.")
                        "planted"->tr("ปลูกข้าวสำเร็จ • ไม่พบช่องว่าง ${step.verified}/${production.tileCount ?: step.verified} ช่อง","Wheat planted • ${step.verified}/${production.tileCount ?: step.verified} tiles without visible vacancies")
                        "seed"->tr("ยังยืนยันเมล็ดข้าวหน้าแรกไม่ได้ • ไม่ลากผิดเมล็ด","Wheat seed not verified. No drag.")
                        "field","no_bed"->tr("ไม่พบแปลงเดิมที่ว่างครบ • หยุดแล้ว","Locked bed is not completely empty. Stopped.")
                        "unchanged"->tr("แปลงไม่เปลี่ยน • ไม่ลากซ้ำ","Bed unchanged. No repeat drag.")
                        "unverified"->tr("ลากแล้ว • ยืนยันไม่พบช่องว่าง ${step.verified}/${production.tileCount ?: target?.wheatShape?.tileCount ?: 12} ช่อง ไม่ลากซ้ำ","Dragged • ${step.verified}/${production.tileCount ?: target?.wheatShape?.tileCount ?: 12} tiles without visible vacancies; no repeat.")
                        else->changed
                    })
                }
            }
        }
    }

    private fun screenPath(points: List<OverlayPoint>, fw:Int, fh:Int, dw:Int, dh:Int) = points.map {
        OverlayPoint((it.x.toDouble()*dw/fw).roundToInt(),(it.y.toDouble()*dh/fh).roundToInt())
    }

    /** Vision and touches both exclude W's visible bounds. If a
     * finger or W is in the way, discard the unsent action and reacquire the
     * field and tool on fresh frames after the user moves or minimizes W. */
    private fun waitForControls(paths: List<List<OverlayPoint>>): Boolean {
        fun blocked(): Boolean {
            val r = FloatingOverlayService.bubbleBounds() ?: return true
            return FloatingOverlayService.controlsBusy(request) ||
                ControlPaths.intersects(ScanBox(r.left,r.top,r.width(),r.height()), paths)
        }
        if (!blocked()) return false
        main.removeCallbacks(timeout)
        val interrupted = visit
        if (interrupted != null) {
            unseen += interrupted.point.slot
            visit = null
        } else if (request.mode == HarvestMode.WHEAT_LOOP) {
            if (!navigating) {
                // No input for this proposed step was dispatched.
                production = WheatProductionCycle(request.autoHarvest, request.autoPlant)
                selectedBed = false
            }
            navigating = true
            search = target?.let { WheatSearch(template,it,cameraCalibration) }
            navigationFrames = 0
            lastFound = null
            cropWaitStarted = 0L
        }
        FloatingOverlayService.hideScanAnnotations(request)
        FloatingOverlayService.wheatProgress(request,tr("ย้าย W", "Move W"))
        fun reconsider() {
            if (!valid() || !HarvestAccess.foreground()) end(lost)
            else if (!request.paused && blocked()) main.postDelayed({ reconsider() }, 250)
            else {
                screenScanner.resetCamera()
                next(120)
            }
        }
        main.postDelayed({ reconsider() }, 250)
        return true
    }

    /** Veto a lifted object before classification or scheduler decisions. */
    private fun checkedFrame(bitmap: Bitmap, mask: ScanBox?): HarvestFrame? {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w*h)
        bitmap.getPixels(pixels,0,w,0,0,w,h)
        val f = HarvestFrame(w,h,pixels)
        val stop = moveGuard.observe(f,mask) ?: return f
        bitmap.recycle()
        main.post {
            if (valid()) {
                if (request.record) request.trace.event("camera_blocked",request.plotNumber,JSONObject().put("reason",stop.name))
                end(tr("พบสัญญาณย้ายของ • หยุดแล้ว ตรวจฟาร์มก่อนเริ่มใหม่",
                    "Possible object move. Stopped. Check the farm before restarting."))
            }
        }
        return null
    }

    private fun dispatchZoom(pinch: Pinch, fw:Int, fh:Int, shop: ShopVisit.Step.Act? = null,
                             auditStep:LayoutAudit.Step.Zoom?=null) {
        zoomCheck = ZoomCheck(pinch,fw,fh,SystemClock.elapsedRealtime(),shop,shopVisit,visit,auditStep)
        next(0)
    }

    /** A slow recognition pass may outlive the view it analyzed. Check both
     * strokes again right before dispatch. The first post-zoom capture is
     * a cheap reference for the following ordinary frame, before any action. */
    private fun verifyCamera(bitmap: Bitmap, dw: Int, dh: Int, taken: Long) {
        val check = zoomCheck
        zoomCheck = null
        sampleAfterZoom = false
        val mask = controlsInFrame(bitmap.width,bitmap.height,dw,dh)
        worker.execute {
            val clear = runCatching {
                val f = checkedFrame(bitmap,mask) ?: return@execute
                check == null || (check.fw == f.w && check.fh == f.h && moveGuard.stillClear(f,mask,check.pinch))
            }.getOrDefault(false)
            bitmap.recycle()
            main.post {
                if (!valid() || !HarvestAccess.foreground()) { end(lost); return@post }
                if (check == null && clear) { next(130); return@post }
                val now = SystemClock.elapsedRealtime()
                val blockedReason=when {
                    check==null -> "NO_ZOOM_CHECK"
                    check.owner !== shopVisit || check.plot !== visit || request.paused -> "OWNER_CHANGED_OR_PAUSED"
                    !clear -> "CORRIDOR_BLOCKED"
                    now-taken>300 -> "FRESH_CAPTURE_EXPIRED"
                    now-check.requested>1100 -> "PLAN_EXPIRED"
                    else -> null
                }
                if (blockedReason != null) {
                    if(request.record)request.trace.event("zoom_preflight_rejected",request.plotNumber,JSONObject()
                        .put("reason",blockedReason).put("fresh_age_ms",now-taken)
                        .put("plan_age_ms",check?.let{now-it.requested}?:JSONObject.NULL)
                        .put("first",check?.pinch?.first?.let{JSONArray(it.map{p->JSONArray(listOf(p.x,p.y))})}?:JSONObject.NULL)
                        .put("second",check?.pinch?.second?.let{JSONArray(it.map{p->JSONArray(listOf(p.x,p.y))})}?:JSONObject.NULL))
                    // Audit has no game actions to repeat. A failed *preflight*
                    // is not a completed gesture or evidence that the scene is
                    // unsafe forever. Replan on a fresh frame, with a bounded
                    // budget and a different corridor after a visual veto.
                    if(check?.auditStep!=null && blockedReason!="OWNER_CHANGED_OR_PAUSED"){
                        audit?.preflightRejected(check.auditStep,blockedReason)
                        next(120);return@post
                    }
                    // No gesture was dispatched: reset the navigator's
                    // anticipated motion and reacquire on the next capture.
                    // A bounded search failure returns the plot to its queue.
                    val replan=check!=null && check.shop==null && blockedReason!="OWNER_CHANGED_OR_PAUSED" &&
                        (check.plot?.zoomPreflightRejected(check.pinch,blockedReason)==true ||
                            (request.mode==HarvestMode.WHEAT_LOOP && search?.preflightRejected(check.pinch,blockedReason)==true))
                    if(replan){
                        screenScanner.resetCamera()
                        FloatingOverlayService.wheatProgress(request,tr("หาแนวซูมใหม่","Find another zoom path"))
                        next(120);return@post
                    }
                    end(tr("ภาพเปลี่ยนหรือแนวซูมไม่ว่าง • หยุดแล้ว","View changed or zoom path obstructed. Stopped."))
                    return@post
                }
                sendZoom(requireNotNull(check),dw,dh)
            }
        }
    }

    private fun sendZoom(check: ZoomCheck, dw: Int, dh: Int) {
        val (pinch,fw,fh) = check
        val gesture = Pinch(screenPath(pinch.first,fw,fh,dw,dh), screenPath(pinch.second,fw,fh,dw,dh),pinch.enlarge,pinch.terrain)
        if ((gesture.first+gesture.second).any { it.x !in 1 until dw || it.y !in 1 until dh }) return end(changed)
        if (waitForControls(listOf(gesture.first, gesture.second))) return
        main.removeCallbacks(timeout)
        main.postDelayed(timeout,4500)
        FloatingOverlayService.wheatProgress(request,if(pinch.enlarge)tr("ซูมเข้า","Zoom in") else tr("ซูมออก","Zoom out"))
        val timing=HarvestAccess.pinchTiming()
        val shop = check.shop
        if(request.record)request.trace.event(if (shop == null) "zoom" else "shop_action",if(shop==null)request.plotNumber else null,
            pathTrace(gesture.first,dw,dh).apply { if (shop != null) put("action",shop.kind.name) }
                .put("lawn_verified",!pinch.terrain).put("terrain_verified",pinch.terrain).put("second",JSONArray(gesture.second.map{JSONArray(listOf(it.x,it.y))}))
                .put("enlarge",pinch.enlarge).put("duration_ms",timing.durationMs).put("start_dwell_ms",0)
                .put("android_sdk",timing.sdk).put("estimated_sample_ms",timing.sampleMs?:JSONObject.NULL)
                .put("refresh_hz",timing.refreshHz?.toDouble()?:JSONObject.NULL))
        FloatingOverlayService.suspendPerformanceGesture(request,gesture.first+gesture.second)
        screenScanner.resetCamera()
        if (!valid() || !HarvestAccess.pinch(gesture,timing) { ok ->
            if (request.record) {
                request.trace.event(if(shop==null)"gesture_result" else "shop_gesture_result",
                    if(shop==null)request.plotNumber else null, JSONObject().put("action",shop?.kind?.name ?: "zoom").put("ok",ok))
            }
            FloatingOverlayService.restorePerformance(request)
            if (valid()) {
                if (!ok) end(tr("การซูมถูกยกเลิก","Zoom cancelled"))
                else {
                    if (shop != null) check.owner?.completed(shop,System.currentTimeMillis())
                    check.auditStep?.let{audit?.completed(it)}
                    moveGuard.afterZoom()
                    sampleAfterZoom = true
                    next(150)
                }
            }
        }) end(lost)
    }

    private fun dispatchPan(points:List<OverlayPoint>,fw:Int,fh:Int,dw:Int,dh:Int,dismiss:Boolean=false,
                            onComplete:(()->Unit)?=null){
        val path = screenPath(points,fw,fh,dw,dh)
        if (path.size != (if (dismiss) 1 else 2) || path.any { it.x !in 1 until dw || it.y !in 1 until dh })
            return end(changed)
        if (waitForControls(listOf(path))) return
        main.removeCallbacks(timeout);main.postDelayed(timeout,4500)
        FloatingOverlayService.wheatProgress(request,if(dismiss)tr("ปิดเมนู","Close menu") else tr("เลื่อน","Pan"))
        if(!dismiss && path[0]==path[1])return end(changed)
        if(request.record)request.trace.event(if(dismiss)"dismiss_picker" else "pan",request.plotNumber,pathTrace(path,dw,dh)
            .put("analysis_width",fw).put("analysis_height",fh).put("camera_gain",cameraCalibration.gain)
            .put("duration_ms",if(dismiss)74L else CameraGestureTiming.panMs(path,dh)).put("start_dwell_ms",0))
        FloatingOverlayService.suspendPerformanceGesture(request,path)
        if(!valid())return end(lost)
        val done:(Boolean)->Unit={ok->
            if(request.record)request.trace.event("gesture_result",request.plotNumber,JSONObject().put("action",if(dismiss)"dismiss_picker" else "pan").put("ok",ok))
            FloatingOverlayService.restorePerformance(request)
            if(valid()){
                if(ok){
                    onComplete?.invoke()
                    guide(if(dismiss)tr("ตรวจว่าเมนูปิดแล้ว","Checking picker closed") else tr("ตรวจภาพหลังลาก","Checking after drag"),fw,fh,dw,dh)
                    next(500)
                }else end(tr("เลื่อนกล้องถูกยกเลิก","Camera drag cancelled"))
            }
        }
        val accepted=if(dismiss)HarvestAccess.perform(path,finished=done)else HarvestAccess.pan(path,dh,done)
        if(!accepted)end(lost)
    }

    private fun waitForGrowth(remaining:Long){
        FloatingOverlayService.hideScanAnnotations(request)
        main.removeCallbacks(timeout)
        val until=SystemClock.elapsedRealtime()+remaining
        fun tick(){
            if(!valid() || !HarvestAccess.foreground()){end(lost);return}
            val left=until-SystemClock.elapsedRealtime()
            if(left<=0){navigating=true;navigationFrames=0;search=target?.let{WheatSearch(template,it,cameraCalibration)};lastFound=null;cropWaitStarted=0L;FloatingOverlayService.wheatProgress(request,tr("หาแปลงเดิม","Find same bed"));next(0);return}
            val sec=(left+999)/1000
            FloatingOverlayService.wheatProgress(request,"%d:%02d".format(sec/60,sec%60))
            main.postDelayed({tick()},minOf(1000L,left))
        }
        tick()
    }

    private fun dispatchSeedPage(step:PlantingVisit.Step.ChangeSeedPage,fw:Int,fh:Int,dw:Int,dh:Int) {
        val path=screenPath(listOf(step.point),fw,fh,dw,dh)
        if(path.size!=1 || path.any{it.x !in 1 until dw || it.y !in 1 until dh})return end(changed)
        if(waitForControls(listOf(path)))return
        main.removeCallbacks(timeout);main.postDelayed(timeout,4500)
        FloatingOverlayService.wheatProgress(request,tr("ย้อนหน้าเมล็ด","Previous seed page"))
        if(request.record)request.trace.event("seed_page_back",request.plotNumber,pathTrace(path,dw,dh).put("from",step.from))
        FloatingOverlayService.suspendPerformanceGesture(request,path)
        if(!valid() || !HarvestAccess.perform(path,durationMs=80L){ok->
            if(request.record)request.trace.event("gesture_result",request.plotNumber,JSONObject().put("action","seed_page_back").put("ok",ok))
            FloatingOverlayService.restorePerformance(request)
            if(valid()) {
                if(ok)next(380) else end(tr("เปลี่ยนหน้าเมล็ดไม่ได้","Seed page change cancelled"))
            }
        })end(lost)
    }

    private fun dispatchVisible(points:List<OverlayPoint>,sowing:Boolean,fw:Int,fh:Int,dw:Int,dh:Int,authorizedTiles:Int?=null,centerRetrace:Boolean=false){
        val tap=points.size==1
        val path = screenPath(points,fw,fh,dw,dh)
        val tiles = if (request.mode == HarvestMode.PLANTING) visit?.point?.wheatShape?.tileCount else production.tileCount
        val cropPath=path.drop(1)
        val allowRetrace=tiles==4 && (if(request.mode==HarvestMode.PLANTING)centerRetrace else production.centerRetrace)
        // Only the three-arm T may revisit its measured center. Do not accept
        // more than four distinct cells or more than two revisits.
        val exactT=allowRetrace && cropPath.distinct().size==4 && cropPath.size in 4..6 &&
            cropPath.groupingBy{it}.eachCount().count{it.value>1}<=1
        val validRoute=tap || (tiles != null && if(request.mode==HarvestMode.PLANTING && sowing){
            authorizedTiles!=null && authorizedTiles in 1..tiles &&
                cropPath.distinct().size==authorizedTiles && (path.size==authorizedTiles+1 || exactT)
        } else cropPath.distinct().size == tiles && (sowing || path.size == tiles + 1 || exactT))
        if (!validRoute || path.any { it.x !in 1 until dw || it.y !in 1 until dh }) return end(changed)
        if (waitForControls(listOf(path))) return
        main.removeCallbacks(timeout);main.postDelayed(timeout,4500)
        val message=if(tap)tr("เปิดเครื่องมือ","Open tool") else if(sowing)tr("ลากปลูก","Sowing") else tr("ลากเกี่ยว","Harvesting")
        FloatingOverlayService.wheatProgress(request,message)
        guide(message,fw,fh,dw,dh,path=points)
        val action=if(tap)"open_tool" else if(sowing)"sow" else "harvest"
        if(request.record)request.trace.event(action,request.plotNumber,pathTrace(path,dw,dh).put("sowing",sowing))
        FloatingOverlayService.suspendPerformanceGesture(request,path)
        // A completed harvest must not be mistaken for completion of the
        // following sow. Reset before submitting every new full drag.
        if(!tap && request.mode==HarvestMode.PLANTING)dragCompletedAt=0L
        if(!valid() || !HarvestAccess.perform(path,durationMs=2000L){ok->
            if(request.record)request.trace.event("gesture_result",request.plotNumber,JSONObject().put("action",action).put("ok",ok))
            FloatingOverlayService.restorePerformance(request)
            if(valid()){if(ok){
                if (request.mode == HarvestMode.PLANTING) {
                    if (!tap) {
                        dragCompletedAt = System.currentTimeMillis()
                        if(sowing)visit?.point?.let { point ->
                            request.planting?.let{book->
                                val saved=book.plan(point)
                                if(saved.phase==PlotPhase.SOWING)
                                    book.save(saved.awaitSowCheck(dragCompletedAt,dragCompletedAt),
                                        tr("รอยืนยันทุกช่อง","Verify every planted tile"))
                            }
                        }
                    }
                } else production.gestureCompleted(points.size,sowing,SystemClock.elapsedRealtime())
                val immediateSow=request.mode==HarvestMode.PLANTING && !tap && !sowing
                val check=if(tap)tr("ตรวจเครื่องมือ","Check tool")else if(immediateSow)
                    tr("เตรียมปลูกต่อ","Prepare next planting") else tr("ตรวจผล","Verify")
                FloatingOverlayService.wheatProgress(request,check)
                guide(check,fw,fh,dw,dh)
                next(if(tap)360 else if(immediateSow)140 else 720)}
                else {
                    val waiting=if(request.mode==HarvestMode.WHEAT_LOOP && sowing && HarvestAccess.foreground())production.sowingFailed(SystemClock.elapsedRealtime()) else null
                    if(waiting!=null)waitForGrowth(waiting.remainingMs)
                    else end(tr("การแตะหรือลากถูกยกเลิก","Gesture cancelled"))
                }}
        })end(lost)
    }

    /** Only one visit owns the game. Shop returns after a short interval while
     * the crop scheduler continues through its existing queue and growth timers. */
    private fun selectWork():Boolean {
        if(visit!=null)return true
        val now=System.currentTimeMillis()
        shopVisit?.let{active->
            // Crops have priority. Finish any already-dispatched shop action,
            // close the verified modal and board, then return to the plot queue.
            if(request.mode==HarvestMode.PLANTING){
                val book=requireNotNull(request.planting)
                if(book.ready&&!book.failed){
                    val plans=slots.values.map(book::plan)
                    if(!PlantingQueue.shopAllowed(plans) || PlantingQueue.choose(now,plans,slots,location,unseen,beganAt).choice!=null)
                        active.requestYield()
                }
            }
            return true
        }
        if(request.paused){sleeping=true;FloatingOverlayService.wheatProgress(request,tr("พัก","Paused"));return false}
        if(VisionBrain.farmTemplate()!=template){end(tr("ตรวจผังใหม่ก่อนทำงาน","Layout changed"));return false}
        if(request.mode==HarvestMode.SELLING){
            if(now>=shopDue)return startShopVisit()
            sleepUntil(shopDue,now);return false
        }
        // Combined mode first asks the existing planting scheduler. Only when
        // it has no eligible plot may the shop take over the single screen.
        return selectVisit()
    }
    private fun startShopVisit():Boolean {
        request.plotNumber=null;request.wakeAt=null;request.waitReason=null;shopWaitReason=null;screenScanner.resetCamera()
        shopVisit=ShopVisit(template,::adReadyAt,cameraCalibration,panReport={ result ->
            if(request.record) request.trace.event("shop_camera_result",null,JSONObject().apply {
                when(result) {
                    is ShopPanVerifier.Result.Confirmed -> put("result","CONFIRMED").put("motion",JSONArray(listOf(result.motion.dx,result.motion.dy)))
                        .put("extended",result.extended)
                    ShopPanVerifier.Result.Stationary -> put("result","STATIONARY")
                    ShopPanVerifier.Result.Unverified -> put("result","UNVERIFIED")
                    ShopPanVerifier.Result.Waiting -> put("result","WAITING")
                }
            })
        }){ frame,mask,delta->screenScanner.observe(frame,mask,expectedDrag=delta) }
        FloatingOverlayService.wheatProgress(request,tr("หาร้านริมทาง","Find roadside shop"))
        if(request.record)request.trace.event("shop_visit",null,JSONObject().put("reserve",ShopVision.RESERVE).put("price","regular"))
        return true
    }
    private fun sleepUntil(until:Long,now:Long){
        request.wakeAt=until;request.waitReason=shopWaitReason.takeIf{until==shopDue && shopEnabled};sleeping=true
        FloatingOverlayService.hideScanAnnotations(request)
        FloatingOverlayService.wheatProgress(request,request.waitReason ?: plantingTime(until-now))
        main.removeCallbacks(wake);main.postDelayed(wake,(until-now).coerceIn(1L,1_800_000L))
    }
    /** No camera frames, model calls or polling loop during a growth wait. */
    private fun selectVisit(): Boolean {
        val book = requireNotNull(request.planting)
        if (book.failed || !book.ready || VisionBrain.farmTemplate() != template) {
            end(tr("ตรวจแผนและยืนยันผังใหม่", "Check plans and confirm the layout"))
            return false
        }
        if (visit != null) return true
        request.plotNumber = null
        request.wakeAt = null
        request.waitReason = null
        if (request.paused) {
            sleeping = true
            FloatingOverlayService.hideScanAnnotations(request)
            FloatingOverlayService.wheatProgress(request, tr("พัก", "Paused"))
            return false
        }
        val now = System.currentTimeMillis()
        val plans=slots.values.map(book::plan)
        val decision = PlantingQueue.choose(now, plans, slots, location, unseen, beganAt)
        val choice = decision.choice
        if (choice == null) {
            val allowShop=shopEnabled && PlantingQueue.shopAllowed(plans)
            if(allowShop&&now>=shopDue)return startShopVisit()
            val until = listOfNotNull(decision.wakeAt,shopDue.takeIf{allowShop}).minOrNull()
            FloatingOverlayService.hideScanAnnotations(request)
            if (until == null) {
                end(tr("ไม่มีงานที่พร้อม • ดูสถานะแต่ละแปลง", "No eligible work. Check plot status."))
                return false
            }
            sleepUntil(until,now)
            return false
        }
        val point = choice.point
        val plan = book.plan(point)
        val reason = when {
            choice.urgent -> tr("รอนานสุด", "longest wait")
            unseen.contains(point.slot) -> tr("ตรวจเมื่อเริ่ม", "initial check")
            plan.phase == PlotPhase.EMPTY -> tr("ดินว่าง", "empty")
            plan.due > 0 && now >= plan.due -> tr("ถึงเวลาตรวจ", "due for inspection")
            else -> tr("ตรวจซ้ำ", "recheck")
        }
        book.log(tr("เลือกแปลง ", "Selected plot ") + point.number + " • " + reason)
        unseen.remove(point.slot)
        request.plotNumber = point.number
        if(request.record)request.trace.event("select_plot",point.number,JSONObject().put("slot",point.slot).put("reason",reason)
            .put("phase",plan.phase.name).put("planned_crop",plan.crop.key))
        dragCompletedAt = 0
        visit = PlantingVisit(template, point, plan, scan = { frame, mask, delta, confirming ->
            screenScanner.observe(frame, mask, expectedDrag = delta, confirming = confirming,navigating=true)
        }, trace={observation,field->
            if(request.record)request.trace.event("crop_observation",point.number,JSONObject()
                .put("state",observation.state.name).put("crop",observation.crop?.id ?: JSONObject.NULL)
                .put("score",observation.score ?: JSONObject.NULL).put("tile_count",field.tileCount),sample=true)
        },traceCheck=if(request.record) { type,ok,page,votes ->
            val details=JSONObject().put("ok",ok).put("count",votes)
            if(type.startsWith("seed_") && page!=null)details.put("page",page)
            request.trace.event(type,point.number,details,sample=!(ok && (type=="verify_sow" || type=="verify_harvest" || type.startsWith("maturity_"))))
        } else null,recovery=ActiveVision.Session(recoveryHistory){outcome->
            if(request.record)request.trace.event("active_vision_result",point.number,JSONObject()
                .put("problem",outcome.problem.name).put("method",outcome.method.name)
                .put("dx",outcome.dx).put("dy",outcome.dy).put("zoom",outcome.zoom).put("pinch_ratio",outcome.zoomRatio)
                .put("before",outcome.before).put("after",outcome.after)
                .put("elapsed_ms",outcome.elapsedMs).put("success",outcome.success))
        },cameraCalibration=cameraCalibration)
        FloatingOverlayService.wheatProgress(request, tr("หาแปลง", "Find"))
        return true
    }

    private fun receivePlanting(bitmap: Bitmap, dw: Int, dh: Int, taken: Long) {
        val active = visit
        if (active == null) { bitmap.recycle(); next(100); return }
        val book = requireNotNull(request.planting)
        val fw = bitmap.width
        val fh = bitmap.height
        val controls = controlsInFrame(fw,fh,dw,dh)
        val completed = dragCompletedAt
        request.scanFrames++
        worker.execute {
            val startedAnalysis=SystemClock.elapsedRealtime()
            val confirming=active.confirming
            val result = runCatching {
                val f = checkedFrame(bitmap,controls) ?: return@execute
                active.inspect(f, controls, System.currentTimeMillis(), taken, completed, controls)
            }
            if(request.record)request.trace.event("vision_cycle",active.point.number,JSONObject()
                .put("analysis_ms",SystemClock.elapsedRealtime()-startedAnalysis)
                .put("frame_age_ms",SystemClock.elapsedRealtime()-taken)
                .put("confirming",confirming),sample=true)
            bitmap.recycle()
            main.post {
                if (!valid() || !HarvestAccess.foreground()) { end(lost); return@post }
                if (visit !== active) { next(100); return@post }
                val step = result.getOrNull()
                val name = tr("แปลง ", "Plot ") + active.point.number + " • "
                fun finish(outcome: PlantingVisit.Step.End) {
                    val plan = outcome.plan
                    visit = null
                    location = active.point.takeIf { outcome.reached }
                    if(request.record)request.trace.event("plot_result",active.point.number,JSONObject()
                        .put("phase",plan.phase.name).put("crop",plan.current?.id ?: JSONObject.NULL)
                        .put("score",plan.similarity ?: JSONObject.NULL).put("halt",outcome.halt).put("reached",outcome.reached))
                    outcome.navigationFailure?.let { failure ->
                        if(request.record)request.trace.event("navigation_failure",active.point.number,ReadingTrace(failure))
                    }
                    val message = name + (outcome.navigationFailure?.let(::describe) ?: plan.phase.title(request.thai))
                    book.save(plan, message) {
                        if (!valid()) return@save
                        if (outcome.halt) end(message + tr(" • ตรวจหน้าจอเกม", " • Check game screen"))
                        else next(150)
                    }
                    FloatingOverlayService.hideScanAnnotations(request)
                    FloatingOverlayService.wheatProgress(request, tr("จัดคิว", "Queue"))
                }
                fun stale() {
                    val p = book.plan(active.point)
                    val reason = if (p.phase in setOf(PlotPhase.SOWING, PlotPhase.HARVESTING))
                        PlotPhase.CONFIRM else PlotPhase.UNCLEAR
                    val now=System.currentTimeMillis()
                    finish(PlantingVisit.Step.End(if(p.phase==PlotPhase.SOWING)
                        p.awaitSowCheck(now,dragCompletedAt.takeIf{it>0}?:p.plantedAt)
                        else if(p.phase==PlotPhase.HARVESTING)p.awaitHarvestCheck(now)
                        else p.failed(reason,now), false))
                }
                if (step == null || SystemClock.elapsedRealtime() - taken > 1800L) {
                    stale()
                    return@post
                }
                when (step) {
                    is PlantingVisit.Step.Navigate -> {
                        val nav = step.reading.step
                        val path = (nav as? WheatMapNavigator.Step.Pan)?.points.orEmpty()
                        guide(describe(step.reading), fw, fh, dw, dh, step.reading, path)
                        if (!valid() || visit !== active) return@post
                        when (nav) {
                            is WheatMapNavigator.Step.Zoom -> dispatchZoom(nav.pinch,fw,fh)
                            is WheatMapNavigator.Step.Pan -> dispatchPan(path, fw, fh, dw, dh)
                            is WheatMapNavigator.Step.Dismiss -> dispatchPan(listOf(nav.point), fw, fh, dw, dh, true)
                            else -> next(if (active.confirming) 45 else navigationDelay(step.reading.status,200))
                        }
                    }
                    is PlantingVisit.Step.Recover -> {
                        if(SystemClock.elapsedRealtime()-taken>1100L){stale();return@post}
                        val move=step.move
                        FloatingOverlayService.hideScanAnnotations(request)
                        FloatingOverlayService.wheatProgress(request,tr("ปรับมุมมอง","Recover view")+" • "+move.method.name)
                        if(request.record)request.trace.event("active_vision",active.point.number,JSONObject()
                            .put("problem",move.problem.name).put("method",move.method.name))
                        // Any physical recovery invalidates object tracks. The
                        // next frame registers the real camera, not the intent.
                        screenScanner.resetCamera()
                        when(move.method){
                            ActiveVision.Method.PAN -> dispatchPan(move.path,fw,fh,dw,dh)
                            ActiveVision.Method.ZOOM_IN,ActiveVision.Method.ZOOM_OUT ->
                                dispatchZoom(requireNotNull(move.pinch),fw,fh)
                            ActiveVision.Method.WAIT -> next(300)
                            ActiveVision.Method.RELOCALIZE -> next(180)
                        }
                    }
                    PlantingVisit.Step.Again -> next(if (active.confirming) 55 else 230)
                    PlantingVisit.Step.Dim -> {
                        screenScanner.resetCamera()
                        FloatingOverlayService.hideScanAnnotations(request)
                        FloatingOverlayService.wheatProgress(request, tr("รอภาพเกม", "Waiting for game"))
                        next(300)
                    }
                    is PlantingVisit.Step.ChangeSeedPage -> {
                        if(SystemClock.elapsedRealtime()-taken>1100L)stale()
                        else dispatchSeedPage(step,fw,fh,dw,dh)
                    }
                    is PlantingVisit.Step.End -> finish(step)
                    is PlantingVisit.Step.Open, is PlantingVisit.Step.Drag -> {
                        val drag = step as? PlantingVisit.Step.Drag
                        val open = step as? PlantingVisit.Step.Open
                        val state = drag?.checkpoint ?: requireNotNull(open).plan
                        val path = drag?.route ?: listOf(requireNotNull(open).point)
                        val sow = drag?.sow ?: requireNotNull(open).sow
                        val crop = state.current?.let { it.title(request.thai) + " • " }.orEmpty()
                        if (waitForControls(listOf(screenPath(path,fw,fh,dw,dh)))) return@post
                        book.save(state, name + crop + state.phase.title(request.thai)) {
                            if (!valid() || !HarvestAccess.foreground()) { end(lost); return@save }
                            if (visit !== active) { next(100); return@save }
                            if (SystemClock.elapsedRealtime() - taken > 1100L) stale()
                            else dispatchVisible(path, sow, fw, fh, dw, dh,drag?.route?.drop(1)?.distinct()?.size,drag?.centerRetrace==true)
                        }
                    }
                }
            }
        }
    }

    private fun receiveShop(bitmap:Bitmap,dw:Int,dh:Int,taken:Long){
        val active=shopVisit ?: run{bitmap.recycle();next(100);return}
        val fw=bitmap.width;val fh=bitmap.height;val mask=controlsInFrame(fw,fh,dw,dh)
        request.scanFrames++
        worker.execute{
            val read=runCatching{
                val f=checkedFrame(bitmap,mask) ?: return@execute
                active.inspect(f,mask,System.currentTimeMillis())
            }
            bitmap.recycle()
            main.post{
                if(!valid()||!HarvestAccess.foreground()){end(lost);return@post}
                if(shopVisit!==active){next(100);return@post}
                if(SystemClock.elapsedRealtime()-taken>1800L){next(200);return@post}
                val step=read.getOrNull()?:run{end(tr("อ่านหน้าร้านไม่ได้ • หยุด","Shop image unreadable"));return@post}
                when(step){
                    is ShopVisit.Step.Again->{FloatingOverlayService.wheatProgress(request,step.status);next(120)}
                    is ShopVisit.Step.End->{
                        active.nextAdAt?.let{if(!reserveAd(it)){end(tr("บันทึกเวลาโฆษณาไม่ได้","Could not save ad time"));return@post}}
                        if(request.record)request.trace.event("shop_result",null,JSONObject().put("status",step.message).put("recheck_ms",step.recheckMs).put("halt",step.halt).put("needs_view",step.needsView))
                        shopVisit=null;shopDue=System.currentTimeMillis()+step.recheckMs;location=null;screenScanner.resetCamera()
                        shopWaitReason=step.message.takeIf{step.needsView}
                        FloatingOverlayService.wheatProgress(request,step.message)
                        if(step.halt || step.needsView && request.mode==HarvestMode.SELLING)end(step.message) else next(160)
                    }
                    is ShopVisit.Step.Act->{
                        if(SystemClock.elapsedRealtime()-taken>1100L){next(140);return@post}
                        step.pinch?.let { dispatchZoom(it,fw,fh,step); return@post }
                        val path=screenPath(step.path,fw,fh,dw,dh)
                        val routes=listOf(path)
                        if(routes.flatten().any{it.x !in 1 until dw||it.y !in 1 until dh}){end(changed);return@post}
                        if(waitForControls(routes))return@post
                        if(step.markCooldown){
                            val now=System.currentTimeMillis()
                            if(now<adReadyAt()){next(200);return@post}
                            // Persist before dispatch. A failed app/network response must
                            // never turn a second tap into a premium advertisement.
                            if(!reserveAd(now+ShopVision.FREE_AD_MS)){end(tr("บันทึกเวลาโฆษณาไม่ได้ • ไม่กด","Ad time not saved; no tap"));return@post}
                        }
                        main.removeCallbacks(timeout);main.postDelayed(timeout,4500)
                        val shopStatus=when(step.kind){
                            ShopVisit.Kind.COLLECT->tr("รับเงิน","Collect coins")
                            ShopVisit.Kind.OPEN_EMPTY,ShopVisit.Kind.SILO,ShopVisit.Kind.INVENTORY_TOP,ShopVisit.Kind.FIRST_ITEM->tr("ตรวจสินค้าชิ้นแรก","Check first silo item")
                            ShopVisit.Kind.DECREASE_QUANTITY,ShopVisit.Kind.SELL->tr("วางขาย","List goods")
                            ShopVisit.Kind.OPEN_AD,ShopVisit.Kind.FREE_PAPER,ShopVisit.Kind.CREATE_AD->tr("โฆษณาฟรี","Free advertisement")
                            ShopVisit.Kind.CLOSE_NEW,ShopVisit.Kind.CLOSE_EDIT,ShopVisit.Kind.CLOSE_BOARD->tr("ปิดหน้าร้าน","Close shop")
                            ShopVisit.Kind.RESET_LEFT,ShopVisit.Kind.NEXT_PAGE->tr("เลื่อนหน้าร้าน","Shop page")
                            else->tr("หาร้านริมทาง","Find roadside shop")
                        };FloatingOverlayService.wheatProgress(request,shopStatus)
                        if(request.record)request.trace.event("shop_action",null,pathTrace(routes.flatten(),dw,dh).put("action",step.kind.name)
                            .apply{
                                if(step.kind==ShopVisit.Kind.FIND_PAN && path.size==2 && path[0]!=path[1])
                                    put("duration_ms",CameraGestureTiming.panMs(path,dh)).put("start_dwell_ms",0)
                            })
                        FloatingOverlayService.suspendPerformanceGesture(request,routes.flatten())
                        val done:(Boolean)->Unit={ok->
                            FloatingOverlayService.restorePerformance(request)
                            if(valid()&&shopVisit===active){
                                if(request.record)request.trace.event("shop_gesture_result",null,JSONObject().put("action",step.kind.name).put("ok",ok))
                                if(!ok)end(tr("คำสั่งร้านถูกยกเลิก • ไม่กดซ้ำ","Shop gesture cancelled; no repeat"))
                                else {active.completed(step,System.currentTimeMillis());if(step.kind==ShopVisit.Kind.OPEN_SHOP)screenScanner.resetCamera();next(500)}
                            }
                        }
                        val accepted=when{
                            step.kind==ShopVisit.Kind.FIND_PAN->HarvestAccess.pan(path,dh,done)
                            else->HarvestAccess.perform(path,durationMs=650L,finished=done)
                        }
                        if(!accepted){FloatingOverlayService.restorePerformance(request);end(lost)}
                    }
                }
            }
        }
    }
    private fun receiveAudit(bitmap:Bitmap,dw:Int,dh:Int,taken:Long) {
        val session=audit?:run{bitmap.recycle();end("Audit unavailable");return}
        if(VisionBrain.farmTemplate()!=template || VisionBrain.activeVersion()!=auditModelVersion){
            bitmap.recycle();end(tr("AI หรือผังเปลี่ยน • หยุดสำรวจ","AI or layout changed; audit stopped"));return
        }
        val fw=bitmap.width;val fh=bitmap.height;val mask=controlsInFrame(fw,fh,dw,dh)
        worker.execute {
            val result=runCatching{
                val f=checkedFrame(bitmap,mask)?:return@execute
                session.inspect(f,mask,SystemClock.elapsedRealtime())
            }
            bitmap.recycle()
            main.post {
                if(!valid() || !HarvestAccess.foreground()){end(lost);return@post}
                val step=result.getOrNull()?:run{end(tr("ตรวจผังไม่ได้","Audit failed"));return@post}
                request.scanFrames++;request.scanCount=session.found
                // Same fresh capture and camera permission gates as production;
                // this branch can dispatch ONLY a two-point pan or pinch.
                when(step){
                    is LayoutAudit.Step.Finish->{
                        auditReason=step.reason
                        end(if(step.reason=="COMPLETE")tr("ตรวจผังเสร็จแล้ว","Layout audit complete")
                            else tr("หยุดสำรวจเพื่อความปลอดภัย","Audit stopped safely"))
                    }
                    is LayoutAudit.Step.Again->{FloatingOverlayService.wheatProgress(request,step.status);next(90)}
                    is LayoutAudit.Step.Pan->{
                        if(SystemClock.elapsedRealtime()-taken>1100L){next(120);return@post}
                        if(step.path.size!=2 || step.path[0]==step.path[1]){end(changed);return@post}
                        dispatchPan(step.path,fw,fh,dw,dh,onComplete={session.completed(step);screenScanner.resetCamera()})
                    }
                    is LayoutAudit.Step.Zoom->{
                        if(SystemClock.elapsedRealtime()-taken>1100L){next(120);return@post}
                        dispatchZoom(step.pinch,fw,fh,auditStep=step)
                    }
                }
            }
        }
    }
    fun receive(bitmap: Bitmap, displayWidth: Int, displayHeight: Int,cleanWindow:Boolean=false) {
        main.removeCallbacks(sampleExpiry)
        FloatingOverlayService.restoreVisionFrame(request)
        if(!cleanWindow)FloatingOverlayService.restorePerformance(request)
        if (!valid() || !HarvestAccess.foreground()) { bitmap.recycle(); end(lost); return }
        if (displayWidth <= displayHeight || (width > 0 && (width != displayWidth || height != displayHeight))) {
            bitmap.recycle();end(tr("เปิดเกมแนวนอน","Use landscape."));return
        }
        val bounds=sampledBounds
        sampledBounds=null
        if(bounds==null || bounds!=FloatingOverlayService.bubbleBounds() || FloatingOverlayService.controlsBusy(request)) {
            bitmap.recycle();next(140);return
        }
        frameMask=android.graphics.Rect(bounds).apply { previousBounds?.let { union(it) } }
        previousBounds=android.graphics.Rect(bounds)
        width=displayWidth;height=displayHeight
        val taken=SystemClock.elapsedRealtime()
        if(request.mode==HarvestMode.SCAN)receiveScan(bitmap,displayWidth,displayHeight,taken,cleanWindow)
        else if(zoomCheck!=null || sampleAfterZoom)verifyCamera(bitmap,displayWidth,displayHeight,taken)
        else if(request.mode==HarvestMode.LAYOUT_AUDIT)receiveAudit(bitmap,displayWidth,displayHeight,taken)
        else if(shopVisit!=null || request.mode==HarvestMode.SELLING)receiveShop(bitmap,displayWidth,displayHeight,taken)
        else if (request.mode == HarvestMode.PLANTING) receivePlanting(bitmap, displayWidth, displayHeight, taken)
        else receiveVisibleWheat(bitmap,displayWidth,displayHeight,taken)
    }
}
