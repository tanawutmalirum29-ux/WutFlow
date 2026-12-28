package com.wutflow.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class HarvestMode { AUTO, INSPECT, ONE_PASS, PLANT, WHEAT_TASK, MAP, LEARN, SCAN }
internal class HarvestRequest(val area: HarvestArea, val repeat: Boolean, val thai: Boolean,
                              var mode: HarvestMode = HarvestMode.AUTO, var farm: FarmPlan? = null) {
    var restoring = false
    var staging = false
    var initializing = false
    var checked = false
    var relock = 0
    var showAfterFix = false
    var scanning = 0
    var survey: SurveyFrame? = null
    var memory = farm?.survey ?: SurveySnapshot()
    val timing = FrameTimes()
    val database get() = if (staging) FarmStore.DRAFT else "farm.db"
    val nameEdit = NameEditPause()
    var recognizing: FarmObject? = null
    var recognition: Recognition? = null
    var gridVisible = false
    var boardHint: BoardFrame? = null
    var target: FarmCell? = null
    var hint: LocationHint? = null
    var proposal: LocationHint? = null
    var relocating: FarmCell? = null
    var learning: FarmCell? = null
    var autoSave = false
    var compareOnly = false
    var activeUntil = 0L
    var pendingFarm: FarmPlan? = null
    var learned: LearnedObject? = null
    var cleanAfter = 0L
    var wake: (() -> Unit)? = null
    var reading: FarmReading? = null
    var verification: Verification? = null
    var focus: String? = null
    var scanJournalToken:Int?=null
    var scanFrames = 0
    var scanChecks = 0
    var scanCount = 0
    var detected: Set<Int> = emptySet()
    var emptySoil: Set<Int> = emptySet()
}

/** Exactly one capture or gesture at a time. Reject completions belonging to a stopped session. */
internal class HarvestRunner(
    private val request: HarvestRequest,
    private val capture: () -> Unit,
    private val stop: (String) -> Unit,
    private val hybrid: HybridVision = HybridVision(),
    private val selection: SmartSelection? = null
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val search = MapSearch()
    private val audit = MoveAudit()
    private var tracker = FarmTracker(request.farm?.board,request.restoring,request.boardHint,request.memory.keys,
        useBoard = request.farm == null || request.farm?.board != null || request.boardHint != null)
    private val alignment = AlignmentLearning()
    private var setupFrames = 0
    private var lastRelock = 0
    private val survey = WorldSurvey(request.memory)
    private val check = MapCheck()
    private val training = FarmLearning()
    private val screenScanner = ScreenObjectScan(VisionBrain::screenScan,propose=VisionBrain::proposalBoxes,aiVersion=VisionBrain::activeVersion,layout=VisionBrain::layoutBoxes,template=VisionBrain::farmTemplate)
    private val cadence = FrameCadence()
    private var requestedAt = 0L
    private var focus = FocusGuard()
    private var cycle = HarvestCycle(request.repeat)
    private var plantCycle = PlantCycle()
    private val visibleWheat = VisibleWheatCycle()
    private var capturedMode = request.mode
    private val readOnly = request.mode == HarvestMode.INSPECT && request.farm == null
    private var closed = false
    private var started = false
    private var startupPolls = 0
    private var frames = 0
    private var lateScanFrames=0
    private var journalToken:Int?=null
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

    private fun finish(message: String) {
        if (request.farm == null) { end(message); return }
        // Return to passive tracking in the same projection. Starting another task is explicit.
        request.mode = HarvestMode.MAP
        request.learning = null
        request.relocating = null
        request.pendingFarm = null
        training.reset()
        frames = 0
        before = 0
        swept = false
        cycle = HarvestCycle(false)
        plantCycle = PlantCycle()
        focus = FocusGuard()
        FloatingOverlayService.mapTaskEnded(request, message)
        next(150)
    }

    private fun pausedForName(at: Long) = request.mode==HarvestMode.MAP && request.nameEdit.paused(at)

    fun start() {
        if(request.mode==HarvestMode.SCAN) {
            journalToken=request.scanJournalToken ?: ScanLayoutJournal.begin()
            request.scanJournalToken=journalToken
        }
        if (readOnly) { next(650); return }
        HarvestAccess.onLost = { end(lost) }
        HarvestAccess.onWindowChange = {
            if (started && !HarvestAccess.foreground() &&
                !(pausedForName(SystemClock.elapsedRealtime()) && HarvestAccess.ownWindow())) end(lost)
        }
        // Wait for Android to close the projection consent sheet before acquiring pixels.
        next(450)
    }

    fun close() {
        if (closed) return
        closed = true
        if(request.mode==HarvestMode.SCAN)ScanLayoutJournal.seal(journalToken)
        request.wake = null
        HarvestAccess.onLost = null
        HarvestAccess.onWindowChange = null
        main.removeCallbacksAndMessages(null)
        worker.execute { hybrid.neural?.close() }
        worker.shutdown()
    }

    private fun next(delay: Long) {
        main.removeCallbacks(timeout)
        val pending = Runnable {
            request.wake = null
            if (!valid()) { end(lost); return@Runnable }
            if (pausedForName(SystemClock.elapsedRealtime())) {
                if (HarvestAccess.foreground() || HarvestAccess.ownWindow()) next(200) else end(lost)
                return@Runnable
            }
            if (!readOnly && !HarvestAccess.foreground()) {
                if (!started && ++startupPolls < 10) next(250) else end(lost)
                return@Runnable
            }
            started = true
            main.postDelayed(timeout, 4000)
            capturedMode = request.mode
            requestedAt = SystemClock.elapsedRealtime()
            // Keep displayed scan annotations visible across captures. The
            // read-only scanner masks its own thin outlines and rejects a moved
            // camera before it can use a contaminated frame.
            capture()
        }
        if (request.mode == HarvestMode.MAP) request.wake = {
            main.removeCallbacks(pending)
            next(110)
        }
        main.postDelayed(pending,delay)
    }

    private data class Analysis(val reading: FarmReading?, val area: HarvestArea?,
                                val patch: WheatPatch?, val soil: PlantScan?,
                                val sample: LearnedObject? = null, val verification: Verification? = null,
                                val recognition: Recognition? = null,val hint: LocationHint? = null,
                                val survey: SurveyFrame? = null,val verified: Boolean = false,
                                val initial: FarmPlan? = null, val keys: List<SceneKey>? = null)

    private fun learn(sample: LearnedObject?) {
        val updated = requireNotNull(request.pendingFarm)
        val cell = requireNotNull(request.learning)
        val old = request.farm?.places?.get(request.relocating ?: cell)?.anchor
        if (sample == null && ++frames < 12) { next(230); return }
        val supported = request.reading?.let { it.anchors > 0 || it.recentAnchor || it.closure } == true
        if (sample == null || (old?.usable == true && (!sample.anchor.usable || !supported))) {
            request.compareOnly = false
            finish(tr("ยังยืนยันภาพไม่ได้ • เก็บผังและภาพเดิมไว้", "Cannot verify view. Previous map and images retained."))
            return
        }
        if (request.compareOnly) {
            request.learned = sample
            request.autoSave = true
            finish(tr("ตรวจภาพใหม่แล้ว • คงจุดอ้างอิงเดิมไว้","New comparison • original anchor unchanged"))
            return
        }
        val item = updated.places.getValue(cell)
        request.autoSave = true
        request.learned = sample
        request.farm = requireNotNull(updated.put(cell,item.copy(anchor=sample.anchor)))
        request.target = null
        request.hint = null
        finish(if (item.kind.weight == 0) tr("เก็บตัวอย่างจำแนกภาพแล้ว","Classification samples saved")
            else if (!sample.anchor.usable) tr("เก็บภาพแล้ว • ขอบไม่พอสำหรับอ้างอิง","Photos only • insufficient stable edges")
            else tr("จำขอบแล้ว ","Learned edges • ") + sample.pictures.size + tr(" ภาพ"," images"))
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
                if(!valid() || request.mode!=HarvestMode.WHEAT_TASK || !HarvestAccess.foreground()){end(lost);return@post}
                if(outcome.isFailure || SystemClock.elapsedRealtime()-taken>1100){end(tr("ภาพไม่ชัดหรือไม่ทัน • ไม่ส่งคำสั่งซ้ำ","Frame incomplete or stale. No repeated gesture."));return@post}
                when(val step=outcome.getOrThrow()){
                    VisibleWheatCycle.Step.Wait->next(240)
                    is VisibleWheatCycle.Step.Stop->end(when(step.reason){
                        "planted"->tr("ปลูกข้าวสำเร็จ • ยืนยันต้นอ่อน 12/12 ช่อง","Wheat planted • 12/12 shoots verified")
                        "seed"->tr("ยังยืนยันเมล็ดข้าวไม่ได้ • เปิดหน้าแรกของเมนูเมล็ด","Wheat seed not verified. Open seed page 1.")
                        "field"->tr("ไม่พบแปลงว่าง 4×3 ที่เลือกครบ • แตะแปลงว่างให้เมล็ดแสดง","No complete selected 4×3 empty field. Open its seed picker.")
                        "unchanged"->tr("ดินยังว่าง • ไม่ปลูกซ้ำ","Soil unchanged. No repeat drag.")
                        "unverified"->tr("ลากแล้ว • ยืนยันต้นอ่อน ${step.planted}/12 ช่อง ไม่ลากซ้ำ","Dragged • ${step.planted}/12 shoots verified; no repeat.")
                        else->changed
                    })
                    is VisibleWheatCycle.Step.Drag->{
                        val path=step.points.map{p->OverlayPoint((p.x.toDouble()*displayWidth/fw).roundToInt(),(p.y.toDouble()*displayHeight/fh).roundToInt())}
                        val controls=FloatingOverlayService.bubbleBounds()
                        if(path.size!=13 || controls==null || path.any{p->p.x !in 1 until displayWidth || p.y !in 1 until displayHeight || controls.contains(p.x,p.y)} ||
                            path.zipWithNext().any{(a,b)->Rect.intersects(controls,Rect(minOf(a.x,b.x),minOf(a.y,b.y),maxOf(a.x,b.x)+1,maxOf(a.y,b.y)+1))}){
                            end(tr("ย้าย W ให้พ้นเมล็ดและแปลงแล้วลองใหม่","Move W away from the seed and plot."));return@post}
                        if(!valid() || !HarvestAccess.perform(path,durationMs=2000L){ok->
                            if(valid()){if(ok)next(720)else end(tr("การลากถูกยกเลิก","Drag cancelled"))}
                        })end(lost)
                    }
                }
            }
        }
    }

    fun receive(bitmap: Bitmap, displayWidth: Int, displayHeight: Int) {
        if (valid() && pausedForName(requestedAt)) { bitmap.recycle(); next(200); return }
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
        val mode = request.mode
        if (mode != capturedMode || (mode == HarvestMode.LEARN && requestedAt < request.cleanAfter)) {
            // A frame requested before dismissing the map controls is not a clean field scan.
            bitmap.recycle()
            next(150)
            return
        }
        if (mode == HarvestMode.WHEAT_TASK) {
            receiveVisibleWheat(bitmap,displayWidth,displayHeight,taken)
            return
        }
        if (mode == HarvestMode.SCAN) {
            receiveScan(bitmap,displayWidth,displayHeight,taken)
            return
        }
        val pending = request.pendingFarm
        val comparison = request.compareOnly
        val movingFrom = request.relocating
        val cell = request.learning
        val registry = request.farm
        if (registry!=null && mode!=HarvestMode.MAP && mode!=HarvestMode.LEARN) {
            bitmap.recycle()
            end(tr("ผังนี้ใช้เพื่ออ่านภาพเท่านั้น","This map is read-only."))
            return
        }
        val verify = request.staging && !request.checked
        val relock = request.relock
        val keysForReset = request.memory.keys
        val initializing = request.initializing
        val clean = requestedAt >= request.cleanAfter && !initializing
        val identifying = request.recognizing
        val target = request.target
        val review = !request.staging && request.proposal==null
        val drawn = registry.takeIf { mode == HarvestMode.MAP && request.gridVisible }
        val planting = mode == HarvestMode.PLANT
        val inspect = mode == HarvestMode.INSPECT
        val bubble = FloatingOverlayService.bubbleBounds()
        worker.execute {
            val fw = bitmap.width
            val fh = bitmap.height
            val result = runCatching {
                if (lastRelock != relock && registry!=null) {
                    tracker = FarmTracker(registry.board,restoring=true,initialKeys=keysForReset,useBoard=registry.board!=null)
                    lastRelock=relock
                    check.pause()
                    survey.pause()
                    audit.reset()
                }
                val pixels = IntArray(fw*fh)
                val game = registry?.game ?: GameBounds.FULL
                val clip = game.pixels(fw,fh)
                bitmap.getPixels(pixels,clip.y*fw+clip.x,fw,clip.x,clip.y,clip.width,clip.height)
                val frame = HarvestFrame(fw,fh,pixels)
                val mask = game.mask(fw,fh,bubble?.let { FrameMask(it.left*fw/displayWidth-10, it.top*fh/displayHeight-10,
                    it.right*fw/displayWidth+10, it.bottom*fh/displayHeight+10) })
                val background = if (target != null) registry?.put(target,null) else registry
                val reading = if (readOnly) null else if (registry!=null && FarmScreen.obscured(frame,mask)) {
                    tracker.interrupt()
                    training.reset()
                    FarmReading(null,registry.board,null,false,0,false,confidence=0,
                        blocked=true,level=CalibrationLevel.LOST)
                } else tracker.read(frame, mask, drawn, background,
                    acting = mode != HarvestMode.MAP && mode != HarvestMode.LEARN && !inspect)
                if (initializing && registry != null && reading != null) {
                    val learned = if (bubble==null && drawn==null) alignment.observe(registry,frame,mask,reading) else null
                    val initial = learned?.let {
                        val base = registry.copy(alignment=it)
                        tracker.remember(base,requireNotNull(reading.pose),frame,mask)
                        base.copy(survey=base.survey.copy(keys=tracker.keyframes))
                    }
                    return@runCatching Analysis(reading,null,null,null,initial=initial)
                }
                val area = if (readOnly) request.area else reading?.pose?.area(request.area)
                val choice = if (identifying != null && mode == HarvestMode.LEARN && bubble == null)
                    selection?.inspect(frame,requireNotNull(reading),requireNotNull(registry),requireNotNull(cell),identifying,hybrid.extra,hybrid.neural,SystemClock.elapsedRealtime())
                    else null
                val captured = if (mode == HarvestMode.LEARN && bubble == null && identifying == null)
                    training.observe(frame,requireNotNull(reading),requireNotNull(pending),requireNotNull(cell),displayWidth,displayHeight) else null
                // A weak re-teach must leave the last confirmed anchor untouched. New objects
                // have no prior label, so they still learn from one explicit confirmation.
                val sample = captured?.takeIf { learned ->
                    val old = registry?.places?.get(movingFrom ?: learned.cell)
                    val geometry = learned.pictures.last().geometry
                    val expected = geometry.item.label
                    if (old?.anchor == null || comparison) true
                    else if (VisionBrain.state?.live?.labels?.any { it.id == expected.id } == true)
                        VisionBrain.inspect(frame,geometry,expected.ground)?.best?.id == expected.id
                    else true
                }
                if (captured != null && sample == null) training.reset()
                val replacing = registry?.places?.get(movingFrom ?: cell)?.anchor?.usable == true
                val supported = reading?.let { it.anchors > 0 || it.recentAnchor || it.closure } == true
                val keys = if (sample != null && pending != null && !comparison &&
                    (!replacing || (sample.anchor.usable && supported))) {
                    tracker.remember(pending,sample.anchor.pose,frame,mask)
                    tracker.keyframes
                } else null
                val ready = mode != HarvestMode.MAP && mode != HarvestMode.LEARN && area != null &&
                    (reading == null || (reading.stable && reading.calibrated && reading.scaleSafe && !reading.frozen))
                val soil = if (ready && (planting || inspect)) PlantVision.inspect(frame,requireNotNull(area)) else null
                val patch = if (ready && !planting) HarvestVision.inspect(frame,requireNotNull(area)) else null
                // One immutable frame for pose, pixel tests and object classification.
                val verification = if (registry != null && reading != null && drawn == null && (ready || mode == HarvestMode.MAP))
                    hybrid.verify(registry,frame,reading,SystemClock.elapsedRealtime(),mode,
                        patch?.indices.orEmpty(),soil?.empty.orEmpty(),mask) else null
                val hint = if (mode == HarvestMode.MAP && target != null && registry != null && reading != null)
                    search.observe(registry,target,frame,reading,mask,displayWidth,displayHeight) else null
                val scan = clean && mode==HarvestMode.MAP && drawn==null && target==null &&
                    reading?.ready==true && verification?.blocked!=true
                val observation = if (scan && registry!=null)
                    survey.observe(registry,reading,frame,mask,System.currentTimeMillis(),tracker.keyframes)
                else { survey.pause(); null }
                val passed = if (verify && observation!=null && registry!=null && reading!=null)
                    check.verify(registry,reading,frame,mask) else { check.pause(); false }
                val proposal=if (review && observation!=null && reading!=null && registry!=null)
                    audit.review(registry,reading,frame,mask,SystemClock.elapsedRealtime())
                else { audit.reset(); null }
                Analysis(reading,area,patch,soil,sample,verification,choice,hint ?: proposal,observation,passed,keys=keys)
            }
            bitmap.recycle()
            main.post {
                if (valid() && pausedForName(requestedAt)) { next(200); return@post }
                if (!valid() || (!readOnly && !HarvestAccess.foreground())) { end(lost); return@post }
                if (result.isFailure || SystemClock.elapsedRealtime()-taken > 1100L) {
                    end(tr("ตรวจภาพไม่ทัน • หยุดแล้ว", "Stale frame. Stopped."))
                    return@post
                }
                if (relock!=request.relock || mode!=request.mode || registry!==request.farm || target!=request.target ||
                    (registry!=null && mode==HarvestMode.MAP && (drawn!=null)!=request.gridVisible)) {
                    next(150)
                    return@post
                }
                val analysis = result.getOrThrow()
                val (reading,area,patch,soil,sample,verification,choice,hint,observation,passed) = analysis
                if (reading != null) {
                    if (initializing) {
                        val initial = analysis.initial
                        if (initial == null) {
                            if (++setupFrames >= 16) end(tr("ยืนยันภาพไม่ได้ • ปิดเมนู ตรวจกรอบ แล้วลองใหม่",
                                "Unable to lock. Close menus, check the outlines and retry."))
                            else next(200)
                            return@post
                        }
                        request.initializing = false
                        request.farm = initial
                        request.memory = initial.survey
                    }
                    analysis.keys?.let { request.memory = request.memory.copy(keys=it) }
                    request.reading = reading
                    val now = SystemClock.elapsedRealtime()
                    request.timing.record(now,now-requestedAt,reading.ready)
                    if (passed) request.checked = true
                    if (observation!=null) {
                        request.survey = observation
                        request.memory = observation.memory
                    } else if (!reading.ready || verification?.blocked==true || mode!=HarvestMode.MAP ||
                        request.survey?.let { System.currentTimeMillis()-it.time>5000L } == true) request.survey = null
                    if (mode==HarvestMode.MAP) {
                        if (target!=null) request.hint=hint
                        else if (hint?.moved==true && review) request.proposal=hint
                    }
                    if (request.mode == mode) request.verification = verification
                    if (request.farm != null) FloatingOverlayService.mapFrame(request,initializing)
                    if (!valid()) return@post
                    // The user may have started an action while the last overlay frame was in flight.
                    if (mode != request.mode) { next(140); return@post }
                    if (mode == HarvestMode.MAP) {
                        next(cadence.delay(reading,SystemClock.elapsedRealtime()-requestedAt,
                            FloatingOverlayService.interactingWithFarm() || SystemClock.elapsedRealtime() < request.activeUntil,
                            liveGrid=request.gridVisible && request.farm?.alignment!=null))
                        return@post
                    }
                    if (mode == HarvestMode.LEARN) {
                        if (identifying != null) {
                            if (choice == null && ++frames < 7) { next(220); return@post }
                            request.recognition = choice
                            request.recognizing = null
                            finish(when {
                                choice == null -> tr("ให้เห็นครบทุกช่องแล้วลองใหม่","Show all cells and retry")
                                choice.conflict -> tr("ผลตรวจขัดแย้ง • ตรวจภาพและเลือกเอง","Conflicting results • review manually")
                                choice.selected != null -> tr("ตรวจพบ • ยืนยันก่อนบันทึก","Review the suggestion before saving")
                                choice.candidates.isEmpty() -> tr("ยังไม่รู้จัก • ตั้งชื่อหรือเลือกชนิด","Unknown • name or select a type")
                                else -> tr("ยังไม่แน่ใจ • เลือกจากรายการ","Uncertain • select a candidate")
                            })
                            return@post
                        }
                        learn(sample)
                        return@post
                    }
                    if (verification?.decision == Decision.DEFER) { next(170); return@post }
                    if (verification?.blocked == true && !inspect) {
                        finish(verification.report(request.thai) + tr(" • หยุดแล้ว"," • Stopped"))
                        return@post
                    }
                    val status = focus.check(reading,area)
                    focus.lastShift?.let { request.focus = it.report(width,height,request.thai) }
                    if (status != FocusGuard.Result.READY) {
                        when (status) {
                            FocusGuard.Result.WAIT -> next(125)
                            FocusGuard.Result.ZOOM -> finish(tr("ซูมต่างจากตอนล็อก • ปรับให้ตรงป้าย", "Zoom changed. Match the board."))
                            FocusGuard.Result.CLIPPED -> finish(tr("กรอบพ้นจอ • เลื่อนให้เห็นทั้งแปลง", "Bring the entire field into view."))
                            else -> finish(if (reading.frozen) tr("ภาพค้าง • หยุดส่งคำสั่ง", "Frozen image. Stopped.")
                                else tr("ยืนยันตำแหน่งไม่ได้ • หยุดแล้ว", "Camera position uncertain. Stopped."))
                        }
                        return@post
                    }
                    focus.movement?.let {
                        cycle.relocate(it,fw,fh)
                        if (soil != null) plantCycle.relocate(soil.points)
                    }
                }
                request.detected = patch?.indices.orEmpty()
                request.emptySoil = soil?.empty.orEmpty()
                val count = if (planting) request.emptySoil.size else request.detected.size
                val total = request.area.centers.size
                val summary = tr("ข้าวสุก ", "Ripe ") + count + "/" + total +
                    if (patch?.sickle != null) tr(" • พบเคียว", " • Sickle visible") else tr(" • ไม่พบเคียว", " • No sickle")
                if (request.mode == HarvestMode.INSPECT) {
                    // A read-only test returns here, before the gesture planner is consulted.
                    finish(summary + tr(" • ดินว่าง ", " • Empty ") + request.emptySoil.size +
                        tr(" • ไม่ได้แตะ", " • No touch") + (verification?.let { "\n"+it.report(request.thai) } ?: ""))
                    return@post
                }
                if (request.mode == HarvestMode.ONE_PASS && (++frames > 12 || (patch == null && frames == 1))) {
                    finish(summary + tr(" • ไม่พบแปลงที่พร้อม", " • No stable field"))
                    return@post
                }
                when (val step = if (planting) plantCycle.inspect(requireNotNull(soil)) else cycle.inspect(patch,fh)) {
                    HarvestCycle.Step.Scan -> next(1250)
                    HarvestCycle.Step.Confirm -> next(230)
                    is HarvestCycle.Step.Stop -> finish(when (step.reason) {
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
                        val controls = FloatingOverlayService.bubbleBounds()
                        if (controls == null || path.any { it.x !in 1 until width || it.y !in 1 until height ||
                                controls.contains(it.x,it.y) } || path.zipWithNext().any { (a,b) ->
                                Rect.intersects(controls,Rect(minOf(a.x,b.x),minOf(a.y,b.y),maxOf(a.x,b.x)+1,maxOf(a.y,b.y)+1))
                            }) {
                            end(tr("ย้าย W ให้พ้นแปลงแล้วเปิดใหม่", "Move W away from the field and retry."))
                            return@post
                        }
                        if (request.farm!=null || !valid() || !HarvestAccess.perform(path) { ok ->
                            if (valid()) {
                                if (ok) {
                                    if (path.size > 1) swept = true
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
