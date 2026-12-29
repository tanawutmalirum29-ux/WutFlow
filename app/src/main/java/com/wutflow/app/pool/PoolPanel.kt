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
    private val store: PoolStore,
    private val update: (Detection?,String)->Unit
) {
    private val main=Handler(Looper.getMainLooper())
    private var tracker: PoolTracker?=null
    @Volatile private var closed=false
    private var misses=0

    fun receive(frame: Bitmap,stamp: Long,next: (Long)->Unit) {
        GameSession.poolWorker.execute {
            val result=runCatching {
                if (closed) { frame.recycle(); return@execute }
                val w=frame.width
                val h=frame.height
                val pixels=IntArray(w*h)
                frame.getPixels(pixels,0,w,0,0,w,h)
                val t=tracker ?: PoolTracker(BuildConfig.VERSION_NAME,store.model()).also { tracker=it }
                val item=t.feed(Pixels(w,h,pixels),stamp,System.currentTimeMillis())
                if (item!=null) store.saveObserved(item)
                Triple(t.confirmed,t.status,t.moving)
            }
            frame.recycle()
            main.post {
                if (closed) return@post
                result.fold({ (d,status,moving) ->
                    update(d,status)
                    misses=if (d==null) misses+1 else 0
                    next(when {
                        misses>=25 -> -1L
                        moving -> 55L
                        d?.ready!=true -> 175L
                        else -> 350L
                    })
                }, { next(-1L) })
            }
        }
    }

    fun close() {
        if (closed) return
        closed=true
        GameSession.poolWorker.execute {
            runCatching { tracker?.finish(true)?.let { store.saveObserved(it) } }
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
            val color=palette[if (b.id>8) b.id-8 else b.id] or Color.BLACK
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
            val label=when (b.id) { 0 -> "ขาว"; else -> b.id.toString() }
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
    private enum class Page { HOME, DETECTION, PHYSICS, PATHS, STATS, HISTORY, SEND, MODEL }
    private val main=Handler(Looper.getMainLooper())
    private val prefs=context.getSharedPreferences("pool-settings",Context.MODE_PRIVATE)
    private val store=PoolStore(context)
    private val power=context.getSystemService(PowerManager::class.java)
    private var page=Page.HOME
    private var enabled=false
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
            val r=store.progress().report()
            store.comparison()?.let { r.put("comparison",it) }
            val counts="ในเครื่อง ${store.count("local")} • รอส่ง ${store.count("queued")} • คลังรับเข้าคิว ${store.count("received")}"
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
            redraw()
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
        if (closed || !training || !enabled) return
        val token=iteration
        val learn=prefs.getBoolean("adapt",true)
        background({ store.experiment(learn) }) { (e,r) ->
            if (token!=iteration) return@background
            latest=e
            detection=e.detection
            report=r
            message("ฝึก #${r.getInt("total")} • ขั้น ${r.getInt("stage")} • Δ ${e.errors.final.rounded()}")
            if (page==Page.PATHS || page==Page.PHYSICS) redraw()
            val warm=Build.VERSION.SDK_INT>=29 && (power?.currentThermalStatus ?: 0)>=PowerManager.THERMAL_STATUS_MODERATE
            main.postDelayed(runNext,if (warm) 4800L else 950L)
        }
    }
    private fun observe() {
        if (observer!=null) {
            endObservation("หยุดสังเกตแล้ว")
            ScreenCaptureService.stopSession(context)
            return
        }
        stopTraining()
        detection=null
        observer=PoolObserver(store) { d,text -> detection=d; message(text) }
        message("รอสิทธิ์อ่านหน้าจอ")
        requestCapture()
    }
    fun endObservation(reason: String) {
        observer?.close()
        observer=null
        message(reason)
        redraw()
    }
    fun detach() { statusLabel=null }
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
                action(if (enabled) "ปิด AI" else "เปิด AI",accent=true) {
                    enabled=!enabled
                    if (!enabled) {
                        stopTraining()
                        if (observer!=null) observe()
                        detection=null
                        latest=null
                    }
                    message(if (enabled) "เลือกสังเกตหรือฝึกในเครื่อง" else "ปิด AI แล้ว")
                    redraw()
                }
                action(if (observer!=null) "หยุดสังเกต" else "สังเกตและเรียนรู้",enabled && !training) { observe() }
                action(if (training) "หยุดฝึก" else "ทดลองในสนามฝึก",enabled && observer==null) {
                    if (training) { stopTraining(); message("หยุดฝึก • เก็บรอบที่เสร็จแล้ว") }
                    else { training=true; message("กำลังฝึกในสนามจำลอง"); experiment() }
                    redraw()
                }
                action("วิเคราะห์ฟิสิกส์") { show(Page.PHYSICS) }
                action("แสดงผลการตรวจจับวัตถุ") { show(Page.DETECTION) }
                action("แสดงเส้นทางในระบบจำลอง") { show(Page.PATHS) }
                action("สถิติการเรียนรู้") { show(Page.STATS) }
                action("ประวัติการทดลอง") { show(Page.HISTORY) }
                action("ส่งข้อมูลไป GitHub",!training && observer==null) { show(Page.SEND) }
                action("ตั้งค่าโมเดล") { show(Page.MODEL) }
            }
            Page.DETECTION -> {
                val d=detection
                if (d==null) note("รอผลที่ยืนยันได้จากการสังเกตหรือสนามฝึก")
                else {
                    diagram(d.known,d.pockets)
                    note("หลุม ${d.pockets.size}/6 • มั่นใจ ${(d.confidence*100).toInt()}%\n"+
                        d.balls.joinToString("  ") { "${it.number ?: "?"} (${(it.center.x/2).rounded()}, ${it.center.y.rounded()})" })
                    val u=d.ui
                    if (!d.ready) note("? หมายถึงยังระบุลูกไม่ได้ • รอภาพเพิ่ม")
                    note("วงสัมผัส ${u.contact?.xy() ?: "–"} • แถบแรง ${if (u.meter!=null || u.power!=null) "พบ" else "–"}")
                    note("คิว ${u.cueAngle ?: "–"}° • เล็ง ${u.aimAngle ?: "–"}°\nแรง ${u.power?.rounded() ?: "–"} • สปิน ${u.spin?.vector() ?: "–"}")
                }
            }
            Page.PHYSICS,Page.PATHS -> {
                val trial=latest
                if (trial==null) note("เปิด AI แล้วเลือกทดลองในสนามฝึกเพื่อเปรียบเทียบเส้นทาง")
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
                    "ทดลอง ${report.optInt("total",0)} • ใช้ฝึกได้ ${report.optInt("usable",0)} • ทบทวน ${report.optInt("failed",0)}")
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
                note(summary)
                note("ส่งตัวเลข เวลา ภาพจำลอง และคลิปเงียบที่สร้างจากตำแหน่งลูกในชุดนี้ไป WutFlow-Learning ผ่านคิวเดียวกับวิดีโอ Hay Day ลองใหม่เมื่อออนไลน์ ไม่ส่งภาพหน้าจอจริง")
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
