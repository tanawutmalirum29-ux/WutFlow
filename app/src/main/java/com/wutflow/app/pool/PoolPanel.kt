package com.wutflow.app.pool

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.SeekBar
import android.widget.Toast
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.PowerManager
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ProgressBar
import androidx.core.content.edit
import com.wutflow.app.R
import com.wutflow.app.BuildConfig
import com.wutflow.app.GameSession
import com.wutflow.app.OverlayPanelViews
import com.wutflow.app.ScreenCaptureService
import org.json.JSONObject

/** One owner per MediaProjection grant, with a bounded capture queue. */
internal class PoolObserver(
    private val context:Context,
    private val store: PoolStore,
    val share:Boolean,
    val practice:PowerPractice,
    private val update: (Detection?,String)->Unit
) {
    private val main=Handler(Looper.getMainLooper())
    val images=FocusHistory()
    private val guide=PoolGuideWindow(context)
    private val routes=RouteHistory()
    private val ink=GuideMask()
    private val preferences=context.getSharedPreferences("pool-settings",Context.MODE_PRIVATE)
    private var generation=0
    private var tracker: PoolTracker?=null
    private val expertSession=java.util.UUID.randomUUID().toString()
    private var expert:PoolExpertModel?=null
    private var clips=if (share) PoolScreenClip(context,store,settings=JSONObject()
        .put("target_pct",practice.target).put("live_route",preferences.getBoolean("live-route",true))) else null
    private var history:PullHistory?=null
    private var powerHistory:PowerHistory?=null
    private fun untracked(plan:PowerPlan)=PoolData.base(BuildConfig.VERSION_NAME,store.model(),
        "observation",plan.frameW,plan.frameH,System.currentTimeMillis())
    private fun interrupt() {
        val item=tracker?.finish(true)
        practice.interrupt(item,::untracked)?.let(::save)
        item?.let(::save)
    }
    private var lastStroke=""
    private fun save(record:JSONObject) {
        store.saveObserved(record,share=false,linked=share,expertSession=expertSession)
        if(record.has("physics_examples")) expert=store.physicsExpert()
        clips?.shot(record)
        if (record.has("power_action")) powerHistory=store.powerHistory()
        record.optJSONObject("stroke")?.let {
            history=store.pulls()
            lastStroke="ดึง ${(it.getDouble("pull")*100).toInt()}% • ความเร็ว ${it.opt("speed") ?: "–"} • ระยะ ${it.opt("travel") ?: "–"}"
        }
    }
    @Volatile private var closed=false
    // Expose the same observed status already shown in the panel for the
    // device smoke test to synchronize with actual fresh frames.
    @Volatile var observationStatus:String="รอภาพโต๊ะ"
        private set
    var failure:String?=null
        private set
    private var captured=0L
    private var overlayFrames=0L
    private var unreadable=0L
    private var partial=0L

    fun receive(frame: Bitmap,stamp: Long,blank:Boolean=false,screenW:Int=frame.width,screenH:Int=frame.height,next: (Long)->Unit) {
        // Already handed-off samples must drain before the close task.
        if (closed) { frame.recycle(); return }
        val capturedAt=System.currentTimeMillis()
        // ImageReader timestamps can use monotonic or elapsed time. Never
        // disguise a queued old frame as a freshly observed control.
        val elapsed=SystemClock.elapsedRealtime()
        val age=minOf(kotlin.math.abs(elapsed-stamp),kotlin.math.abs(System.nanoTime()/1_000_000-stamp))
        val capturedTick=elapsed-age
        val epoch=generation
        val visible=guide.recent
        GameSession.poolWorker.execute {
            val result=runCatching {
                val w=frame.width
                val h=frame.height
                val pixels=IntArray(w*h)
                frame.getPixels(pixels,0,w,0,0,w,h)
                val image=Pixels(w,h,pixels)
                val wall=capturedAt
                val t=tracker ?: PoolTracker(BuildConfig.VERSION_NAME,store.model(),expert={ expert ?: store.physicsExpert().also { expert=it } }) { history }.also { tracker=it }
                var item:JSONObject?=null
                val begin=System.nanoTime()
                ink.clean(image,visible)
                val audit=try {
                    item=t.feed(image,stamp,wall,blank)
                    t.audit
                } catch (e:Exception) {
                    // The clip belongs to the capture session, even when
                    // vision throws. Discard the interrupted tracking state.
                    tracker=null
                    FrameAudit().apply { issue=FrameIssue.DETECTOR }
                }
                val d=if (blank || tracker==null) null else t.latest
                val evidence=if (blank) FrameAudit().apply { issue=FrameIssue.BLANK } else audit
                val focus=tracker?.focus(item)
                val drawing=routes.update(d,w,h,stamp,focus,t.trackKeys,t.moving,t.rollGuides)
                ink.restore(image)
                val us=(System.nanoTime()-begin)/1000L
                val decision=if (clips!=null) tracker?.decision(us,item,focus) else null
                practice.let { session ->
                    val stats=powerHistory ?: store.powerHistory().also { powerHistory=it }
                    session.frame(d,t.gauge.takeIf { d!=null },t.confirmed!=null,t.moving,stamp,capturedTick,
                        w,h,screenW,screenH,stats,decision,item,::untracked)?.let(::save)
                }
                clips?.append(image,stamp,wall,d,evidence,decision)
                val sample=d?.let { FocusFrame(image,it,focus,captured,stamp,drawing) }
                captured++
                if (evidence.issue==FrameIssue.OVERLAY) overlayFrames++
                else if (d==null) unreadable++ else if (evidence.issue!=FrameIssue.OK) partial++
                item?.let(::save)
                val stats=history ?: store.pulls().also { history=it }
                val estimate=d?.ui?.pull?.let { stats.estimate(it) }
                val progress=if (share) "บันทึก $captured เฟรม • บางส่วน $partial • อ่านไม่ได้ $unreadable • หน้าผลเกม $overlayFrames" else null
                val detail=if (evidence.issue==FrameIssue.OVERLAY) "หน้าผลเกม • รอโต๊ะ"
                    else if (d==null) "หลักฐานไม่พอ • ${evidence.issue.label} • กำลังตรวจเพิ่ม" else t.status
                Triple(sample,listOfNotNull(detail,progress,estimate,lastStroke.takeIf { it.isNotEmpty() }).joinToString("\n"),t.moving)
            }
            frame.recycle()
            main.post {
                if (closed) return@post
                result.fold({ (sample,status,moving) ->
                    if (epoch!=generation || com.wutflow.app.FloatingOverlayService.poolPaused()) {
                        guide.hide()
                        next(200L)
                        return@post
                    }
                    images.update(sample,moving)
                    val show=preferences.getBoolean("live-route",true)
                    val drawn=guide.update(sample?.guide?.takeIf { show })
                    val d=sample?.detection
                    observationStatus=if (drawn) status else "แสดงวิถีบนจอไม่ได้ • ตรวจขนาดภาพและสิทธิ์หน้าต่างลอย"
                    update(d,observationStatus)
                    next(when {
                        moving -> 35L
                        d==null -> 200L
                        d.ui.meter!=null -> 35L
                        !d.ready -> 175L
                        // Allow for compositor refresh and detection inside the
                        // 500 ms continuity window even on a still table.
                        else -> 120L
                    })
                }, {
                    failure="อ่านหรือบันทึกภาพไม่ได้ • ตรวจพื้นที่ว่างและตัวเข้ารหัส"
                    next(-1L)
                })
            }
        }
    }

    fun mark(frame:Long,kind:String,point:V?) {
        if (!share || closed) return
        GameSession.poolWorker.execute { clips?.mark(frame,kind,point) }
    }

    fun flush() {
        if (closed) return
        generation++
        guide.hide()
        images.pause()
        GameSession.poolWorker.execute {
            routes.reset()
            runCatching { interrupt() }
            tracker=null
        }
    }

    fun close(done:(PoolClipOffer?)->Unit={}) {
        if (closed) return
        closed=true
        guide.hide()
        images.reset()
        GameSession.poolWorker.execute {
            routes.reset()
            runCatching { interrupt() }
            runCatching { clips?.close() }.onFailure {
                runCatching { store.transfer("บันทึกคลิปไม่สำเร็จ • ตรวจพื้นที่ว่างและตัวเข้ารหัส",-1) }
            }
            val finished=clips?.offer
            clips=null
            tracker=null
            main.post { done(finished) }
        }
    }
}

/** Offline drawing for the WP lab. */
private class Diagram(context: Context,private val balls: List<Ball>,private val holes: List<V>,
                      private val run: Run?=null) : View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale=minOf(width/2f,height.toFloat())*.91f
        canvas.translate(width/2f-scale,height/2f-scale*.5f)
        canvas.save()
        canvas.scale(scale,scale)
        paint.color=0xff116968.toInt()
        canvas.drawRect(0f,0f,2f,1f,paint)
        paint.color=0xff080b1d.toInt()
        for (h in holes) canvas.drawCircle(h.x.toFloat(),h.y.toFloat(),.046f,paint)
        fun path(trace: Trace,color: Int,stroke: Float) {
            paint.color=color
            paint.strokeWidth=stroke
            for (points in trace.path.groupBy { it.id }.values) {
                for ((a,b) in points.zipWithNext()) {
                    canvas.drawLine(a.p.x.toFloat(),a.p.y.toFloat(),b.p.x.toFloat(),b.p.y.toFloat(),paint)
                }
            }
        }
        run?.let { path(it.forecast,OverlayPanelViews.ACCENT,.016f); path(it.observed,Color.CYAN,.007f) }
        // Draw text in device pixels. Very small font sizes under the table
        // transform can collapse the two digits of 10–15 onto each other.
        canvas.restore()
        val palette=intArrayOf(0xffffff,0xffcf47,0x559fff,0xf75454,0xb07df3,
            0xff822e,0x55d585,0x97362b,0x10111a)
        paint.textSize=maxOf(10*resources.displayMetrics.density,.056f*scale)
        paint.textAlign=Paint.Align.CENTER
        paint.isFakeBoldText=true
        for (b in balls) {
            val color=if (b.id<0) Color.GRAY else palette[if (b.id>8) b.id-8 else b.id] or Color.BLACK
            val x=b.p.x.toFloat()*scale
            val y=b.p.y.toFloat()*scale
            val radius=b.radius.toFloat()*scale
            paint.color=if (b.id>8) Color.WHITE else color
            canvas.drawCircle(x,y,radius,paint)
            if (b.id>8) {
                canvas.save()
                canvas.clipRect(x-radius,y-radius*.43f,x+radius,y+radius*.43f)
                paint.color=color
                canvas.drawCircle(x,y,radius,paint)
                canvas.restore()
            }
            val label=when (b.id) { -1 -> "?"; 0 -> "ขาว"; else -> b.id.toString() }
            val baseline=if (y>paint.textSize+radius) y-radius-3f else y+radius+paint.textSize
            paint.color=Color.WHITE
            canvas.drawText(label,x,baseline,paint)
        }
    }
}

internal class PoolPanel(
    private val context: Context,private val ui: OverlayPanelViews,
    private val redraw: ()->Unit,private val expand:()->Unit,private val resume:()->Unit,
    private val requestCapture: ()->Unit
) {
    private enum class Page { HOME, MORE, PRACTICE, POWER, RESULTS, DETECTION, PHYSICS, PATHS, STATS, HISTORY, SEND, MODEL, VIDEO }
    private val main=Handler(Looper.getMainLooper())
    private val prefs=context.getSharedPreferences("pool-settings",Context.MODE_PRIVATE)
    private val store=PoolStore(context)
    private val power=context.getSystemService(PowerManager::class.java)
    private var page=Page.HOME
    private var sharePractice=false
    private var videoOffer:PoolClipOffer?=null
    private var videoSending=false
    private var videoStatus:TextView?=null
    private var finishingClip=false
    private val videoPoll=object:Runnable {
        override fun run() {
            val offer=videoOffer ?: return
            if(closed || page!=Page.VIDEO || !videoSending) return
            background({ store.screenStatus(offer.id) }) { state ->
                if(videoOffer!=offer || !videoSending) return@background
                val live=PoolTransfer.current?.takeIf { it.screenId==offer.id }
                if(state=="received" || state=="stored") {
                    videoSending=false
                    videoOffer=null
                    page=Page.HOME
                    message("ส่งคลิปพร้อมรายงานเข้าคิวคลังส่วนตัวแล้ว")
                    redraw()
                } else {
                    videoStatus?.text=live?.display()?.tag ?: "กำลังเตรียมส่ง • รอเครือข่าย"
                    main.postDelayed(this,300L)
                }
            }
        }
    }
    private fun sendClip(offer:PoolClipOffer) {
        if(videoSending) return
        videoSending=true
        redraw()
        background({ store.confirmScreen(offer.id);PoolUploadJob.schedule(context) }) {
            main.removeCallbacks(videoPoll)
            main.post(videoPoll)
        }
    }
    private fun stopClip(offer:PoolClipOffer) {
        videoSending=false
        PoolTransfer.current?.cancelScreen(offer.id)
        background({ store.pauseScreen(offer.id) }) {
            PoolTransfer.current?.cancelScreen(offer.id)
            message("หยุดส่ง • คลิปยังอยู่ใน WutFlow")
            redraw()
        }
    }
    private var targetPct=prefs.getInt("target-pct",50).coerceIn(1,100)
    private val shotWindow=PoolShotWindow(context)
    private var monitor:TextView?=null
    private var mini:FocusMini?=null
    private var reviewing:FocusFrame?=null

    fun reviewWindow(resume:()->Unit):View? {
        val frame=reviewing ?: return null
        val owner=observer ?: return null
        fun leave() { reviewing=null; redraw() }
        fun read() { reviewing=null; resume() }
        return focusReview(context,ui,frame,owner.share,::leave,::read) { kind,point ->
            owner.mark(frame.index,kind,point)
            read()
        }
    }
    private var transferLabel:TextView?=null
    private var uploadLabel:TextView?=null
    private var uploadBar:ProgressBar?=null
    private var shortUpload:String?=null
    private var compact="กำลังรอโต๊ะ"
    // Read only the latest in-memory counter. No network, SQLite writes,
    // panel rebuild or retained stream of 64 KiB progress callbacks.
    private val updateUpload=object:Runnable {
        override fun run() {
            if (closed || monitor==null && uploadLabel==null) return
            val live=PoolTransfer.current?.takeIf { it.visible() }
            val d=live?.display()
            val label=uploadLabel
            if (label!=null) {
                val text=d?.detail.orEmpty()
                if (label.text.toString()!=text) label.text=text
                label.visibility=if (d==null) View.GONE else View.VISIBLE
                uploadBar?.apply {
                    visibility=if (d?.percent==null) View.GONE else View.VISIBLE
                    progress=d?.percent ?: 0
                }
            }
            if (shortUpload!=d?.tag) {
                shortUpload=d?.tag
                monitor?.text=stripText()
            }
            main.postDelayed(this,if(live==null) 400L else 150L)
        }
    }
    private var detail=""
    private fun stripText():String {
        val line=shortUpload ?: if (observer?.share==true) "● กำลังบันทึก" else "ในเครื่อง"
        return "$compact\n$line • $detail"
    }

    private fun access() {
        if (PoolPowerAccess.connected) {
            if (observer!=null) resume() else redraw()
            return
        }
        Toast.makeText(context,"เปิด WutFlow • WP ฝึกแรง แล้วกลับเข้าเกม",Toast.LENGTH_LONG).show()
        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
            message("ไปที่การช่วยเหลือพิเศษ → WutFlow • WP ฝึกแรง")
        }
    }

    fun mountShot(width:Int,height:Int,strip:View) {
        val owner=observer ?: return
        shotWindow.attach(width,height,strip) { button,bar ->
            if (observer!==owner || closed) return@attach
            if (!PoolPowerAccess.connected) {
                // Pause the projection before leaving for Android Settings.
                page=Page.HOME
                expand()
                access()
                return@attach
            }
            val reason=PoolPowerAccess.trigger(owner,button,bar)
            if (reason!=null) Toast.makeText(context,reason,Toast.LENGTH_SHORT).show()
            shotWindow.refresh(false)
        }
    }
    private fun watchUpload() {
        main.removeCallbacks(updateUpload)
        updateUpload.run()
    }
    private var origin=""
    private var lastIssue=""
    private val poll=object:Runnable {
        override fun run() {
            if (closed || transferLabel==null) return
            background({ store.delivery() }) {
                summary=it
                transferLabel?.let { label ->
                    if (label.text.toString()!=summary) label.text=summary
                    main.removeCallbacks(this)
                    main.postDelayed(this,1500)
                }
            }
        }
    }
    fun bindMonitor(label:TextView):View {
        monitor=label
        watchUpload()
        label.text=stripText()
        if (!prefs.getBoolean("focus-mini",true)) return label
        // Keep the existing input and drag target across the whole strip.
        val dp=context.resources.displayMetrics.density
        label.setPadding((46*dp).toInt(),0,(4*dp).toInt(),0)
        return android.widget.FrameLayout(context).apply {
            addView(label,android.widget.FrameLayout.LayoutParams(-1,-1))
            val preview=FocusMini(context)
            mini=preview
            addView(preview,android.widget.FrameLayout.LayoutParams((38*dp).toInt(),(19*dp).toInt(),
                android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START).apply {
                marginStart=(5*dp).toInt()
            })
        }
    }
    private var training=false
    private var iteration=0
    private var status=""
    private var statusLabel: TextView?=null
    private var closed=false
    private var detection: Detection?=null
    private var latest: Experiment?=null
    private var report=JSONObject()
    private var version="…"
    private var official="…"
    private var availableUpdate:String?=null
    private var updateBusy=false
    private var updateStatus="ตรวจสอบรุ่น WP จากช่องอัปเดตโดยตรง"
    private var history=listOf<String>()
    private var lastId=0L
    private var summary=""
    private var confirmReady=false
    var observer: PoolObserver?=null
        private set
    val pageId get() = "pool-"+page.name
    val homeHeightDp:Int? get() {
        if (page!=Page.HOME || training) return null
        val needsAccess=!PoolPowerAccess.connected
        val extra=if (observer==null && status.isNotBlank()) 54 else 0
        val base=if (observer==null) 258 else 214
        return base+extra+if (needsAccess) 53 else 0
    }

    init { refresh() }

    private fun message(value: String) {
        status=value
        statusLabel?.text=value
    }
    private fun <T> background(work: ()->T,done: (T)->Unit) {
        GameSession.poolWorker.execute {
            val result=runCatching(work)
            main.post {
                if (!closed) result.fold(done,{
                    training=false
                    message("ทำรายการไม่สำเร็จ • ตรวจพื้นที่ว่างแล้วลองใหม่")
                    redraw()
                })
            }
        }
    }
    private data class Snapshot(val report: JSONObject,val version: String,val official:String,val history: List<String>,
                                val last: Long,val counts: String)
    private fun refresh() {
        confirmReady=false
        background({
            val r=store.progress().report().put("meter",store.pulls().summary())
            r.put("power_stats",store.powerHistory().summary()).put("last_power",store.lastPower())
                .put("expert",store.physicsExpertSummary())
            store.comparison()?.let { r.put("comparison",it) }
            store.screenResult()?.let { r.put("screen_result",it) }
            val counts=store.delivery()
            if (store.receipts().isNotEmpty()) PoolUploadJob.schedule(context,true)
            if (store.count("queued")>0) PoolUploadJob.schedule(context)
            Snapshot(r,store.model().version,store.officialVersion(),store.history(),store.lastId(),counts)
        }) {
            report=it.report
            version=it.version
            official=it.official
            history=it.history
            lastId=it.last
            summary=it.counts
            confirmReady=true
            if (page in listOf(Page.SEND,Page.HISTORY,Page.STATS,Page.MODEL)) redraw()
        }
    }
    private fun remoteUpdate(install:Boolean) {
        if(closed || updateBusy || training || observer!=null)return
        val next=availableUpdate
        if(install && next==null)return
        updateBusy=true
        updateStatus=if(install) "กำลังดาวน์โหลด ตรวจลายเซ็น และทดสอบโมเดล…" else "กำลังตรวจสอบรุ่น WP…"
        redraw()
        GameSession.poolWorker.execute {
            val result=runCatching {
                val remote=PoolUpdates(context.applicationContext)
                if(install) {
                    check(remote.install(store,requireNotNull(next)))
                    null
                } else remote.available(store)
            }
            main.post {
                if(closed)return@post
                updateBusy=false
                result.fold({available->
                    availableUpdate=available
                    updateStatus=if(install) "อัปเดตโมเดล WP สำเร็จ"
                        else if(available==null) "ใช้รุ่นทางการล่าสุดแล้ว" else "พบรุ่น WP $available"
                    if(install){
                        latest=null
                        detection=null
                    }
                },{
                    availableUpdate=null
                    updateStatus=if(install) "คงโมเดลเดิม • ตรวจลายเซ็นหรือผลทดสอบไม่ผ่าน"
                        else "ตรวจสอบ WP ไม่สำเร็จ • ลองใหม่เมื่อเชื่อมต่อ"
                })
                refresh()
                redraw()
            }
        }
    }

    private fun rollbackModel() {
        if(closed || updateBusy || training || observer!=null)return
        updateBusy=true
        availableUpdate=null
        redraw()
        GameSession.poolWorker.execute {
            val result=runCatching{store.rollback()}
            main.post {
                if(closed)return@post
                updateBusy=false
                updateStatus=if(result.getOrDefault(false)) "ย้อนรุ่น WP แล้ว" else "ยังไม่มีรุ่นก่อนหน้า"
                latest=null;detection=null
                refresh()
                redraw()
            }
        }
    }

    private fun show(next: Page) {
        page=next
        if (next in listOf(Page.HISTORY,Page.SEND,Page.MODEL,Page.STATS)) refresh()
        redraw()
    }

    private fun stopTraining() {
        training=false
        iteration++
        main.removeCallbacks(runNext)
    }
    private val runNext=Runnable { experiment() }
    private fun experiment() {
        if (closed || !training) return
        val token=iteration
        val learn=prefs.getBoolean("adapt",true)
        val share=sharePractice
        background({
            store.experiment(learn,share).also { if (share) PoolUploadJob.schedule(context) }
        }) { (e,r) ->
            if (token!=iteration) return@background
            latest=e
            detection=e.detection
            report=r
            origin="สนามฝึก"
            lastIssue=""
            val stage=r.getInt("stage")
            message("ฝึก #${r.getInt("total")} • ถัดไป $stage/10 ${PoolCourse.lessons[stage-1]}\n"+
                "Δ ${e.errors.final.rounded()} • ${if (share) "ส่งทุกครั้ง" else "ในเครื่อง"}")
            val warm=Build.VERSION.SDK_INT>=29 && (power?.currentThermalStatus ?: 0)>=PowerManager.THERMAL_STATUS_MODERATE
            main.postDelayed(runNext,if (warm) 4800L else 950L)
        }
    }
    private fun observe(share:Boolean=false) {
        if (observer!=null) {
            endObservation("หยุดบันทึกแล้ว")
            ScreenCaptureService.stopSession(context)
            return
        }
        stopTraining()
        detection=null
        page=Page.HOME
        origin="ภาพหน้าจอล่าสุด"
        lastIssue=""
        val practice=PowerPractice(targetPct)
        detail="รอโต๊ะ"
        compact=if (PoolPowerAccess.connected) practice.label() else "แตะ W เปิดสิทธิ์"
        observer=PoolObserver(context.applicationContext,store,share,practice) { d,text ->
            if (d!=null) {
                detection=d
                origin="ภาพหน้าจอล่าสุด"
                lastIssue=""
            } else {
                origin="ภาพก่อนหน้าที่อ่านได้"
                lastIssue=text.substringBefore("\n")
            }
            val sample=observer?.images?.current
            mini?.update(sample)
            shotWindow.refresh(practice.available())
            val line=if (PoolPowerAccess.connected) practice.label() else "แตะ W เปิดสิทธิ์ • เป้า ${practice.target}%"
            val info=when {
                d==null -> "รอโต๊ะ"
                else -> "บนโต๊ะ ${d.balls.size} • หลุม ${d.pockets.size}/6"
            }
            if (compact!=line || detail!=info) {
                compact=line
                detail=info
                monitor?.text=stripText()
            }
            message(line+"\n"+text)
        }
        message("รอสิทธิ์อ่านหน้าจอ")
        requestCapture()
    }
    fun endObservation(reason: String) {
        reviewing=null
        val owner=observer
        if(owner==null) return
        observer=null
        finishingClip=owner.share
        message(if(finishingClip) "กำลังบันทึกวิดีโอและรายงาน…" else reason)
        owner.close { offer ->
            if(closed) return@close
            finishingClip=false
            if(offer!=null) {
                videoOffer=offer
                page=Page.VIDEO
                expand()
            } else { message(if(owner.share) "ไม่มีวิดีโอที่บันทึกสำเร็จ • ไม่ส่งข้อมูล" else reason);redraw() }
        }
        redraw()
    }
    fun detach() {
        statusLabel=null
        monitor=null
        shotWindow.detach()
        mini?.update(null)
        mini=null
        transferLabel=null
        uploadLabel=null
        uploadBar=null
        videoStatus=null
        shortUpload=null
        main.removeCallbacks(updateUpload)
        main.removeCallbacks(poll)
    }
    fun close() {
        if (closed) return
        closed=true
        stopTraining()
        observer?.close()
        observer=null
        main.removeCallbacksAndMessages(null)
        detach()
        latest=null
        detection=null
        reviewing=null
        GameSession.poolWorker.execute { store.close() }
    }

    fun body(): LinearLayout {
        observer?.flush()
        val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        fun add(view: View,height: Int=-2) {
            body.addView(view,LinearLayout.LayoutParams(-1,height).apply {
                topMargin=(5*context.resources.displayMetrics.density).toInt()
            })
        }
        fun note(text: String) = add(ui.note(text))
        fun action(name: String,active: Boolean=true,accent: Boolean=false,click: ()->Unit) {
            val color=if (accent) OverlayPanelViews.ACCENT else OverlayPanelViews.SURFACE
            add(ui.button(name,color,click).apply { isEnabled=active && !updateBusy })
        }
        fun diagram(balls: List<Ball>,holes: List<V>,run: Run?=null) =
            add(Diagram(context,balls,holes,run),(144*context.resources.displayMetrics.density).toInt())
        if (page==Page.SEND) {
            add(ui.note("",true).also { uploadLabel=it })
            add(ProgressBar(context,null,android.R.attr.progressBarStyleHorizontal).also {
                it.max=100
                it.isIndeterminate=false
                uploadBar=it
            })
            watchUpload()
        }
        fun pair(left:String,first:()->Unit,right:String,second:()->Unit,primary:Boolean=false) {
            add(LinearLayout(context).apply {
                val gap=(5*context.resources.displayMetrics.density).toInt()
                addView(ui.button(left,if (primary) OverlayPanelViews.ACCENT else OverlayPanelViews.SURFACE,first)
                    .apply { isEnabled=!updateBusy },LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=gap })
                addView(ui.button(right,OverlayPanelViews.SURFACE,second).apply { isEnabled=!updateBusy },
                    LinearLayout.LayoutParams(0,-2,1f))
            })
        }
        if (page!=Page.HOME && page!=Page.VIDEO) action("‹ เมนู WP") { show(Page.HOME) }
        if (page!=Page.HOME && page!=Page.POWER && page!=Page.VIDEO && status.isNotBlank()) {
            add(ui.note(status,true).also { statusLabel=it })
        }
        when (page) {
            Page.HOME -> {
                val owner=observer
                when {
                    training -> action("หยุดฝึก",accent=true) { stopTraining(); message("หยุดฝึกแล้ว"); redraw() }
                    finishingClip -> action("กำลังบันทึกวิดีโอและรายงาน…",active=false) {}
                    owner==null -> action("บันทึกคลิป",accent=true) { observe(true) }
                    else -> pair("กลับไปยิง",resume,"หยุด",{ observe() },true)
                }
                if (!training) {
                    pair("แรง $targetPct%",{ show(Page.POWER) },"เพิ่มเติม",{ show(Page.MORE) })
                    if (!PoolPowerAccess.connected) action("เปิดสิทธิ์ W") { access() }
                    note(if (owner==null)
                        "เล็งเอง • แตะ W ยิง • ลาก W ย้าย\nบันทึกทั้งจอและรายงาน • เลือกส่งหลังหยุดเท่านั้น ใช้ในสนามฝึกเท่านั้น"
                    else if (owner.share) "พักการบันทึกภาพ • แตะ W ยิง • ลาก W ย้าย"
                    else "พักการอ่านในเครื่อง • แตะ W ยิง • ลาก W ย้าย")
                }
                if (owner==null && status.isNotBlank()) add(ui.note(status,true).also { statusLabel=it })
            }
            Page.MORE -> {
                if (observer==null) action("บันทึกในเครื่อง") { observe(false) }
                observer?.let { owner ->
                    fun inspect(frame:FocusFrame?) {
                        if (frame==null) message("ไม่มีภาพโต๊ะที่อ่านได้ • ย่อแผงเพื่อรับภาพใหม่")
                        else { reviewing=frame; redraw() }
                    }
                    action("ตรวจเส้นบนภาพล่าสุด") { inspect(owner.images.current) }
                    action("ตรวจภาพก่อนลูกเคลื่อน") { inspect(owner.images.before) }
                }
                action("คลิปล่าสุดที่ยังไม่ส่ง") {
                    background({ store.lastScreenOffer(context) }) { offer ->
                        if(offer==null) message("ไม่มีคลิปที่ยังไม่ส่ง")
                        else { videoOffer=offer;show(Page.VIDEO) }
                    }
                }
                action("คิวส่ง • Cloudflare") { show(Page.SEND) }
                if (observer==null) action("สนามจำลอง") { show(Page.PRACTICE) }
                action("ผลการเรียนรู้") { show(Page.RESULTS) }
                action("ตั้งค่า") { show(Page.MODEL) }
            }
            Page.PRACTICE -> {
                fun start(share:Boolean) {
                    sharePractice=share
                    training=true
                    message("กำลังฝึกในสนามจำลอง")
                    experiment()
                    redraw()
                }
                if (training) action("หยุดฝึก",accent=true) {
                    stopTraining(); message("หยุดฝึก • เก็บรอบที่เสร็จแล้ว"); redraw()
                } else {
                    action("เริ่มฝึก",accent=true) { start(false) }
                    action("ฝึกและส่งทุกครั้ง") { start(true) }
                    note("ส่งทุกครั้ง • ส่งผลจำลองทุกบท รวมรอบผิด ไป Cloudflare R2 ส่วนตัวจนหยุดฝึก")
                }
                action("วิเคราะห์ฟิสิกส์") { show(Page.PHYSICS) }
                action("เส้นทางจำลอง") { show(Page.PATHS) }
            }
            Page.POWER -> {
                var selected=targetPct
                val target=ui.note(context.getString(R.string.pool_target_pct,selected),true)
                add(target)
                val slider=SeekBar(context).apply {
                    min=1
                    max=100
                    progress=selected
                    contentDescription="เลือกแรง 1 ถึง 100 เปอร์เซ็นต์"
                    setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(bar:SeekBar,value:Int,user:Boolean) {
                            selected=value
                            target.text=context.getString(R.string.pool_target_pct,value)
                        }
                        override fun onStartTrackingTouch(bar:SeekBar) = Unit
                        override fun onStopTrackingTouch(bar:SeekBar) = Unit
                    })
                }
                add(LinearLayout(context).apply {
                    for (pct in listOf(25,50,75,100)) addView(ui.button("$pct%",OverlayPanelViews.SURFACE) {
                        slider.progress=pct
                    },LinearLayout.LayoutParams(0,-2,1f))
                })
                add(LinearLayout(context).apply {
                    addView(ui.button("−1",OverlayPanelViews.SURFACE) { slider.progress-- },LinearLayout.LayoutParams(0,-2,1f))
                    addView(slider,LinearLayout.LayoutParams(0,-1,3f))
                    addView(ui.button("+1",OverlayPanelViews.SURFACE) { slider.progress++ },LinearLayout.LayoutParams(0,-2,1f))
                })
                action(if (observer==null) "ใช้แรงนี้" else "ใช้แรงนี้แล้วกลับเกม",accent=true) {
                    val pct=selected
                    targetPct=pct
                    prefs.edit { putInt("target-pct",pct) }
                    val owner=observer
                    if (owner==null) show(Page.HOME)
                    else {
                        // Already paused. Preserve consent, upload queue and session ID.
                        GameSession.poolWorker.execute { owner.practice.select(pct) }
                        page=Page.HOME
                        compact="เป้า $pct% • วัด –"
                        resume()
                    }
                }
            }
            Page.RESULTS -> {
                action("ผลตรวจจับล่าสุด") { show(Page.DETECTION) }
                action("สถิติการเรียนรู้") { show(Page.STATS) }
                action("ประวัติการทดลอง") { show(Page.HISTORY) }
                action("วิเคราะห์ฟิสิกส์") { show(Page.PHYSICS) }
                action("ส่งข้อมูลไป Cloudflare") { show(Page.SEND) }
            }
            Page.DETECTION -> {
                val d=detection
                if (lastIssue.isNotEmpty()) note(lastIssue)
                if (d==null) note("ยังไม่มีภาพโต๊ะที่ตรวจได้")
                else {
                    note("$origin • ${d.table.w} × ${d.table.h} px\nบนโต๊ะ ${d.balls.size} ลูก • ระบุได้ ${d.known.size} • หลุม ${d.pockets.size}/6")
                    if (origin!="สนามฝึก") {
                        val s=d.surround
                        note("รางขวา ${s.tray ?: "–"} • ไอคอนบนซ้าย ${s.leftGroup ?: "–"} ขวา ${s.rightGroup ?: "–"}\n"+
                            "ไอคอนกลุ่มไม่นับเพิ่ม • – ยังอ่านไม่ได้")
                        if (d.countConflict) note("จำนวนลูกยังไม่สอดคล้องกัน • รอตรวจจากภาพถัดไป")
                    }
                    diagram(d.balls.map { Ball(it.number ?: -1,it.center,it.radius) },d.pockets)
                    val u=d.ui
                    note("คะแนนต่ำสุด ${(d.confidence*100).toInt()}% • ? ยังระบุไม่ได้\n"+
                        d.balls.joinToString("  ") { "${it.number ?: "?"} ${(it.confidence*100).toInt()}%" })
                    note("ดึงไม้ซ้าย ${u.pull?.let { "${(it*100).toInt()}%" } ?: "รอจุดพักและปลายไม้"} • แรงจากมาตรวัด ${u.power?.let { "%.1f%%".format(it*100) } ?: "–"}\n"+
                        "คิว ${u.cueAngle ?: "–"}° • เล็ง ${u.aimAngle ?: "–"}°\nวงสัมผัส ${u.contact?.xy() ?: "–"} • สปิน ${u.spin?.vector() ?: "–"}")
                    note("ระยะดึงเทียบช่วงไม้ที่เห็น ผลการวิ่งเป็นเท่าความสูงโต๊ะ ความเร็วเป็นความสูงโต๊ะต่อวินาที")
                }
            }
            Page.PHYSICS,Page.PATHS -> {
                val trial=latest
                if (trial==null) note("เลือกเพิ่มเติม → สนามจำลอง เพื่อเปรียบเทียบเส้นทาง")
                else for ((index,r) in trial.runs.withIndex()) {
                    note("จังหวะ ${index+1} • ทอง คาดการณ์ / ฟ้า ผลจำลอง")
                    diagram(r.start,PoolPhysics.pockets,r)
                    if (page==Page.PHYSICS) {
                        note("มุม ${r.action.angle.rounded()}° • แรง ${r.action.power.rounded()}\n"+
                            "สปิน ${r.action.spin.vector()} • หยุด ${r.observed.duration} ms\n"+
                            "ชน ${r.observed.events.count { it.kind==Impact.BALL }} • ขอบ ${r.observed.events.count { it.kind==Impact.CUSHION }} • ลงหลุม ${r.observed.potted}\n"+
                            "คลาดเคลื่อนสุดท้าย ${trial.errors.final.rounded()} เท่าความสูงโต๊ะ")
                    }
                }
            }
            Page.STATS -> {
                val stage=report.optInt("stage",1)
                note("สนามจำลอง • ขั้น $stage/10\n${PoolCourse.lessons[stage-1]}\n"+
                    "ทดลอง ${report.optInt("total",0)} • ผ่านเกณฑ์ใหม่ ${report.optInt("usable",0)} • ทบทวน ${report.optInt("failed",0)}")
                note(report.optString("expert","WP Expert • รอหลักฐานเกมจริง"))
                note(report.optString("screen_result","คำทายจากจอจริง • รอสอบเทียบไม้ซ้ายและแนวเล็ง"))
                note(report.optString("meter","กำลังอ่านสถิติไม้ซ้าย"))
                note("ฝึกแรงบนจอ • หน่วยระยะเป็นความสูงโต๊ะ ความเร็วต่อวินาที\n"+
                    report.optString("last_power","ยังไม่มีช็อต")+"\n"+report.optString("power_stats",""))
                fun metric(key: String)=report.opt(key)?.toString() ?: "ยังไม่มีข้อมูล"
                note("ตรวจลูก ${metric("detection_accuracy")}\nคลาดเคลื่อนเฉลี่ย\n"+
                    "มุม ${metric("angle_deg")}° • แรง ${metric("power")}\nสะท้อน ${metric("rail_deg")}° • ตำแหน่ง ${metric("final")}")
                note("แนะนำฝึกขั้น $stage กลุ่ม ${report.optInt("recommend_bin",0)+1}")
                report.optJSONObject("comparison")?.let {
                    note("ผลทดสอบ Δ ${it.getString("old")} → ${it.getString("new")}\n${it.getDouble("old_error")} → ${it.getDouble("new_error")}")
                }
            }
            Page.HISTORY -> note(history.joinToString("\n").ifEmpty { "ยังไม่มีประวัติ" })
            Page.SEND -> {
                add(ui.note(summary).also { transferLabel=it })
                main.post(poll)
                note("คิวส่งข้อมูลสนามฝึก • คลิปเต็มจอและรายงานส่งเป็นชุดเดียวจากหน้าหลังหยุดบันทึก ไม่สร้างคลิปจำลองจากช็อตที่อยู่ในคลิปจริง")
                action("ยืนยันส่งชุดนี้",confirmReady && lastId>0,true) {
                    val upTo=lastId
                    confirmReady=false
                    redraw()
                    background({ store.confirm(upTo); PoolUploadJob.schedule(context) }) {
                        message("บันทึกคิวในเครื่องแล้ว • รอใบรับ")
                        refresh()
                    }
                }
            }
            Page.VIDEO -> {
                val offer=videoOffer
                if(offer==null) action("กลับเมนู WP") { show(Page.HOME) }
                else {
                    add(ui.note("บันทึกวิดีโอสำเร็จแล้ว",true))
                    note("ระยะเวลา "+com.wutflow.app.plantingTime(offer.duration)+" • "+"%.1f".format(offer.bytes/1048576.0)+" MB")
                    note("ส่งคลิปนี้พร้อมการตั้งค่าและบันทึกการตรวจ/คำสั่ง AI ไปคลัง Cloudflare R2 ส่วนตัวหรือไม่? ไม่มีการส่งเอง")
                    add(ui.note(if(videoSending) "กำลังส่ง…" else "เลือกส่งเฉพาะคลิปที่เพิ่งบันทึก").also { videoStatus=it })
                    if(videoSending) {
                        action("หยุดส่ง") { stopClip(offer) }
                        main.removeCallbacks(videoPoll)
                        main.post(videoPoll)
                    } else {
                        action("ส่งคลิปนี้",accent=true) { sendClip(offer) }
                        action("ไม่ส่ง") { videoOffer=null;show(Page.HOME) }
                    }
                }
            }
            Page.MODEL -> {
                note("WP $version • CPU • รุ่นทางการ $official • ตั้งค่าแยกจาก WF")
                val live=prefs.getBoolean("live-route",true)
                action(if (live) "ซ่อนวิถีลูกเป้าบนโต๊ะ" else "แสดงวิถีลูกเป้าบนโต๊ะ") {
                    prefs.edit().putBoolean("live-route",!live).apply()
                    redraw()
                }
                note("ประ = ทิศ • ข้าวหลามตัด = จุดชน • วง = จุดหยุดตามแรง • กากบาท = คาดว่าลงหลุม • ประมาณ = ยังไม่สอบเทียบความเร็ว")
                val showMini=prefs.getBoolean("focus-mini",true)
                action(if (showMini) "ซ่อนแนวในแถบ WP" else "แสดงแนวในแถบ WP") {
                    prefs.edit().putBoolean("focus-mini",!showMini).apply()
                    redraw()
                }
                note(updateStatus)
                val idle=!training && observer==null
                if(!idle)note("หยุดฝึกหรือหยุดสังเกตก่อนอัปเดต")
                action("ตรวจสอบอัปเดต WP",idle){remoteUpdate(false)}
                availableUpdate?.let{next->action("ดาวน์โหลด WP $next",idle,true){remoteUpdate(true)}}
                action("ย้อนกลับรุ่นก่อนหน้า",idle){rollbackModel()}
                action("ส่งข้อมูลไป Cloudflare") { show(Page.SEND) }
                note("หากต้องการนำเข้าไฟล์เอง ให้ปิด WP แล้วใช้หน้าหลัก")
                val adapt=prefs.getBoolean("adapt",true)
                action(if (adapt) "ปิดการปรับค่าจากสนามฝึก" else "เปิดการปรับค่าจากสนามฝึก") {
                    prefs.edit().putBoolean("adapt",!adapt).apply()
                    redraw()
                }
            }
        }
        return body
    }
}
