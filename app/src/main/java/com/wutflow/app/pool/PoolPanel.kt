package com.wutflow.app.pool

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.wutflow.app.BuildConfig
import com.wutflow.app.GameSession
import com.wutflow.app.OverlayPanelViews
import com.wutflow.app.ScreenCaptureService
import org.json.JSONObject

/** One owner per MediaProjection grant, with at most one outstanding bitmap. */
internal class PoolObserver(
    private val context:Context,
    private val store: PoolStore,
    val share:Boolean,
    private val update: (Detection?,String)->Unit
) {
    private val main=Handler(Looper.getMainLooper())
    private var tracker: PoolTracker?=null
    private var clips=if (share) PoolScreenClip(context,store) else null
    private var history:PullHistory?=null
    private var lastStroke=""
    private fun save(record:JSONObject) {
        store.saveObserved(record,share)
        if (share) PoolUploadJob.schedule(context)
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
    private var misses=0

    fun receive(frame: Bitmap,stamp: Long,next: (Long)->Unit) {
        GameSession.poolWorker.execute {
            val result=runCatching {
                if (closed) { frame.recycle(); return@execute }
                val w=frame.width
                val h=frame.height
                val pixels=IntArray(w*h)
                frame.getPixels(pixels,0,w,0,0,w,h)
                val t=tracker ?: PoolTracker(BuildConfig.VERSION_NAME,store.model()) { history }.also { tracker=it }
                val image=Pixels(w,h,pixels)
                val wall=System.currentTimeMillis()
                val item=t.feed(image,stamp,wall)
                if (item!=null) save(item)
                val d=t.latest
                clips?.append(image,stamp,wall,d)
                val stats=history ?: store.pulls().also { history=it }
                val estimate=d?.ui?.pull?.let { stats.estimate(it) }
                Triple(d,listOfNotNull(t.status,estimate,lastStroke.takeIf { it.isNotEmpty() }).joinToString("\n"),t.moving)
            }
            frame.recycle()
            main.post {
                if (closed) return@post
                result.fold({ (d,status,moving) ->
                    observationStatus=status
                    update(d,status)
                    misses=if (d==null) misses+1 else 0
                    next(when {
                        misses>=25 -> -1L
                        moving || d?.ui?.meter!=null -> 35L
                        d?.ready!=true -> 175L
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

    fun close() {
        if (closed) return
        closed=true
        GameSession.poolWorker.execute {
            runCatching { tracker?.finish(true)?.let(::save) }
            runCatching { clips?.close() }.onFailure {
                runCatching { store.transfer("บันทึกคลิปไม่สำเร็จ • ตรวจพื้นที่ว่างและตัวเข้ารหัส",-1) }
            }
            clips=null
            tracker=null
        }
    }
}

/** Read-only drawing inside the WP panel. No guide is projected over a live game. */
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
    private val redraw: ()->Unit,private val requestCapture: ()->Unit
) {
    private enum class Page { HOME, CONSENT, PRACTICE, RESULTS, DETECTION, PHYSICS, PATHS, STATS, HISTORY, SEND, MODEL }
    private val main=Handler(Looper.getMainLooper())
    private val prefs=context.getSharedPreferences("pool-settings",Context.MODE_PRIVATE)
    private val store=PoolStore(context)
    private val power=context.getSystemService(PowerManager::class.java)
    private var page=Page.HOME
    private var sharePractice=false
    private var monitor:TextView?=null
    private var transferLabel:TextView?=null
    private var compact="กำลังรอโต๊ะ"
    private var origin=""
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
    fun bindMonitor(label:TextView) {
        monitor=label
        label.text=compact
    }
    private var training=false
    private var iteration=0
    private var status="พร้อมฝึก • ไม่แตะเกม"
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
            val stage=r.getInt("stage")
            message("ฝึก #${r.getInt("total")} • ถัดไป $stage/10 ${PoolCourse.lessons[stage-1]}\n"+
                "Δ ${e.errors.final.rounded()} • ${if (share) "ส่งทุกครั้ง" else "ในเครื่อง"}")
            val warm=Build.VERSION.SDK_INT>=29 && (power?.currentThermalStatus ?: 0)>=PowerManager.THERMAL_STATUS_MODERATE
            main.postDelayed(runNext,if (warm) 4800L else 950L)
        }
    }
    private fun observe(share:Boolean=false) {
        if (observer!=null) {
            endObservation("หยุดสังเกตแล้ว")
            ScreenCaptureService.stopSession(context)
            return
        }
        stopTraining()
        detection=null
        page=Page.HOME
        origin="ภาพหน้าจอล่าสุด"
        compact=if (share) "● ส่งทั้งจอ • รอโต๊ะ" else "WP • รอโต๊ะ"
        observer=PoolObserver(context.applicationContext,store,share) { d,text ->
            if (d!=null) detection=d
            val pull=d?.ui?.pull?.let { " • ดึง ${(it*100).toInt()}%" }.orEmpty()
            val counts=if (d==null) "รอโต๊ะ" else "ลูก ${d.balls.size}/16 • หลุม ${d.pockets.size}/6"
            val line=(if (share) "● ส่งทั้งจอ" else "WP")+pull+" • "+counts
            if (compact!=line) { compact=line; monitor?.text=line }
            message(counts+pull+"\n"+text)
        }
        message("รอสิทธิ์อ่านหน้าจอ")
        requestCapture()
    }
    fun endObservation(reason: String) {
        observer?.close()
        observer=null
        message(reason)
        redraw()
    }
    fun detach() {
        statusLabel=null
        monitor=null
        transferLabel=null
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
        GameSession.poolWorker.execute { store.close() }
    }

    fun body(): LinearLayout {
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
        add(ui.note(status,true).also { statusLabel=it })
        if (page!=Page.HOME) action("‹ เมนู WP") { show(Page.HOME) }
        when (page) {
            Page.HOME -> {
                action(if (observer!=null || training) "หยุด" else "เริ่ม",accent=true) {
                    when {
                        observer!=null -> observe()
                        training -> { stopTraining(); message("หยุดฝึกแล้ว"); redraw() }
                        else -> show(Page.CONSENT)
                    }
                }
                action("สนามฝึก",observer==null) { show(Page.PRACTICE) }
                action("ผลการเรียนรู้") { show(Page.RESULTS) }
                action("ตั้งค่า") { show(Page.MODEL) }
            }
            Page.CONSENT -> {
                note("อ่านทั้งจอ • ไม้ซ้าย ลูกขาว หลุม แนวเล็ง และสปิน\nเปิดเกมก่อนเริ่ม ย่อแผงเพื่ออ่านภาพ ขยายเพื่อพัก")
                action("สังเกตในเครื่อง") { observe(false) }
                note("ส่งทั้งหมดจะบันทึกภาพเต็มจอแบบไม่มีเสียง รวมสิ่งที่เห็น เช่น การแจ้งเตือน และส่ง MP4 กับ JSON ทุกช่วงไปคลังส่วนตัว WutFlow-Learning ของผู้พัฒนา เฉพาะเซสชันนี้")
                action("เริ่มและส่งทั้งหมด",accent=true) { observe(true) }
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
                    note("ส่งทุกครั้ง • ส่งผลจำลองทุกบท รวมรอบผิด ไป WutFlow-Learning ส่วนตัวจนหยุดฝึก")
                }
                action("วิเคราะห์ฟิสิกส์") { show(Page.PHYSICS) }
                action("เส้นทางจำลอง") { show(Page.PATHS) }
            }
            Page.RESULTS -> {
                action("ผลตรวจจับล่าสุด") { show(Page.DETECTION) }
                action("สถิติการเรียนรู้") { show(Page.STATS) }
                action("ประวัติการทดลอง") { show(Page.HISTORY) }
                action("วิเคราะห์ฟิสิกส์") { show(Page.PHYSICS) }
                action("ส่งข้อมูลไป GitHub") { show(Page.SEND) }
            }
            Page.DETECTION -> {
                val d=detection
                if (d==null) note("ยังไม่มีภาพโต๊ะที่ตรวจได้")
                else {
                    note("$origin • ${d.table.w} × ${d.table.h} px\nลูก ${d.balls.size}/16 • ระบุได้ ${d.known.size} • หลุม ${d.pockets.size}/6")
                    diagram(d.balls.map { Ball(it.number ?: -1,it.center,it.radius) },d.pockets)
                    val u=d.ui
                    note("คะแนนต่ำสุด ${(d.confidence*100).toInt()}% • ? ยังระบุไม่ได้\n"+
                        d.balls.joinToString("  ") { "${it.number ?: "?"} ${(it.confidence*100).toInt()}%" })
                    note("ดึงไม้ซ้าย ${u.pull?.let { "${(it*100).toInt()}%" } ?: "รอจุดพักและปลายไม้"} • แรงจากมาตรวัด ${u.power?.rounded() ?: "–"}\n"+
                        "คิว ${u.cueAngle ?: "–"}° • เล็ง ${u.aimAngle ?: "–"}°\nวงสัมผัส ${u.contact?.xy() ?: "–"} • สปิน ${u.spin?.vector() ?: "–"}")
                    note("ระยะดึงเทียบช่วงไม้ที่เห็น ผลการวิ่งเป็นเท่าความสูงโต๊ะ ความเร็วเป็นความสูงโต๊ะต่อวินาที")
                }
            }
            Page.PHYSICS,Page.PATHS -> {
                val trial=latest
                if (trial==null) note("เริ่มฝึกในสนามฝึกเพื่อเปรียบเทียบเส้นทาง")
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
                note(report.optString("screen_result","คำทายจากจอจริง • รอสอบเทียบไม้ซ้ายและแนวเล็ง"))
                note(report.optString("meter","กำลังอ่านสถิติไม้ซ้าย"))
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
                main.postDelayed(poll,1500)
                note("ส่งรายการในเครื่องถึงรอบนี้ รวมรอบผิด ทั้งข้อมูลตัวเลขและภาพจำลองเข้า WutFlow-Learning ส่วนตัว คลิปเต็มจอส่งเฉพาะเมื่อเลือกเริ่มและส่งทั้งหมด")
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
            Page.MODEL -> {
                note("WP $version • CPU • รุ่นทางการ $official • ตั้งค่าแยกจาก WF")
                note(updateStatus)
                val idle=!training && observer==null
                if(!idle)note("หยุดฝึกหรือหยุดสังเกตก่อนอัปเดต")
                action("ตรวจสอบอัปเดต WP",idle){remoteUpdate(false)}
                availableUpdate?.let{next->action("ดาวน์โหลด WP $next",idle,true){remoteUpdate(true)}}
                action("ย้อนกลับรุ่นก่อนหน้า",idle){rollbackModel()}
                action("ส่งข้อมูลไป GitHub") { show(Page.SEND) }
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
