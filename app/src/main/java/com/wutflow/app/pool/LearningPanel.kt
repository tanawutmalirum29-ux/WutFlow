package com.wutflow.app.pool

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import com.wutflow.app.GameSession
import com.wutflow.app.OverlayPanelViews
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date

internal fun studyFreeBytes(context:Context)=android.os.StatFs(context.filesDir.absolutePath).availableBytes
internal fun studyResourceProblem(context:Context):String? {
    if (Build.VERSION.SDK_INT>=29 && (context.getSystemService(PowerManager::class.java)?.currentThermalStatus
            ?: 0)>=PowerManager.THERMAL_STATUS_SEVERE) return "เครื่องร้อน • พักให้เย็นก่อนฝึกต่อ"
    val info=ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
    if (info.lowMemory) return "หน่วยความจำต่ำ • ปิดแอปอื่น"
    return if (studyFreeBytes(context)<128L*1024*1024) "พื้นที่ว่างต่ำกว่า 128 MB • คืนพื้นที่ก่อน" else null
}

private fun verdict(o:JSONObject?)=when (o?.optString("status")) {
    "PASS" -> "ผ่านด้านจุดหยุด"
    "REGRESSION" -> "ถดถอย"
    "COVERAGE" -> "ประเมินไม่ครบ • มีช็อตที่งด"
    "INCOMPLETE" -> "ยังมีรอบพัก • ฝึกต่อให้จบก่อน"
    else -> "หลักฐานยังไม่พอ"
}
private fun timeLabel(ms:Long)="${ms/3600000} ชม. ${ms/60000%60} นาที ${ms/1000%60} วิ."
private fun Double?.hLabel()=this?.let { "%.4f H".format(it) } ?: "ยังประเมินไม่ได้"

internal class LearningPanel(private val context:Context,private val ui:OverlayPanelViews,
    private val prefs:SharedPreferences,private val repo:LearningStore,private val redraw:()->Unit,
    private val access:()->Unit,private val launch:(LearningSession,LabSettings)->Unit) {
    private enum class Tab { START, REPORT, SHOT, MODELS }
    private val main=Handler(Looper.getMainLooper())
    private var closed=false
    var busy=false
        private set
    private var tab=Tab.START
    private var offset=0
    private var stats:StudyStats?=null
    private var shot:StudyEntry?=null
    private var cards=listOf<StudyCard>()
    private var original=PoolCourse.baseline
    private var options=StudyOptions()
    private var message=""
    private var confirm:String?=null
    private var sort=0
    private var page=0
    private var captured=false
    fun close() { closed=true }
    private fun <T> work(action:()->T,done:(T)->Unit) {
        if (busy || closed) return
        busy=true
        redraw()
        GameSession.poolWorker.execute {
            val value=runCatching(action)
            main.post {
                busy=false
                if (closed) {
                    val started=(value.getOrNull() as? Pair<*,*>)?.first as? LearningSession
                    if (started!=null) GameSession.poolWorker.execute { started.close("PAUSED","ปิดแผง") }
                    return@post
                }
                value.fold(done) {
                    message="ทำรายการไม่ได้ • ตรวจข้อมูลรุ่น พื้นที่ว่าง และรอบที่ยังไม่จบ"
                    redraw()
                }
            }
        }
    }
    fun load(reason:String?=null) {
        if (captured) { tab=Tab.REPORT; captured=false }
        if (reason!=null) message=reason
        work({
            val warning=repo.recover()
            Triple(repo.stats(offset),repo.shelf.cards(),repo.store.original()) to warning
        }) { (loaded,warning) ->
            val (summary,models,source)=loaded
            if (warning!=null) message=warning
            stats=summary
            cards=models
            original=source
            if (cards.none { it.model.id==options.candidateId }) options=options.copy(candidateId=null,role=StudyRole.TRAIN)
            redraw()
        }
    }
    private fun change(next:Tab) { tab=next; confirm=null; message=""; redraw() }
    fun openSolo(manual:Boolean=false) {
        options=options.copy(role=StudyRole.TRAIN,drill=StudyDrill.SOLO,minutes=0,spin=false,
            manualSolo=manual,lockedPower=if (manual) SoloPractice.MIN_POWER else null)
        change(Tab.START)
        load()
    }
    private fun start(resume:String?) {
        val problem=poolAutoStartProblem(PoolPowerAccess.connected,
            context.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE)
            ?: studyResourceProblem(context)
        if (problem!=null) { message=problem;redraw();return }
        work({ repo.start(options,resume) }) {
            captured=true
            message=""
            offset=0
            launch(it.first,it.second)
        }
    }
    private fun train(parent:String?) {
        work({ repo.shelf.train(original,parent) }) { result ->
            if (result!=null) options=options.copy(candidateId=result.id)
            load(result?.let { "เก็บ ${it.name} เป็นรุ่นทดลอง • รอตรวจแยก" }
                ?: "ยังไม่มีชุดใหม่ • ต้องมีความเร็วช่วงต้น 12 ช็อต จากอย่างน้อย 3 กลุ่ม TRAIN และค่าที่เปลี่ยนได้")
        }
    }
    private fun chart(points:List<Double>)=object:View(context) {
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=OverlayPanelViews.ACCENT;strokeWidth=3f }
        override fun onDraw(canvas:Canvas) {
            val top=maxOf(.01,points.max())
            var last=0f
            val step=(width-12f)/maxOf(1,points.size-1)
            for ((i,error) in points.withIndex()) {
                val y=height-6f-(height-12f)*(error/top).toFloat()
                if (i>0) canvas.drawLine(6f+(i-1)*step,last,6f+i*step,y,pen)
                canvas.drawCircle(6f+i*step,y,3f,pen)
                last=y
            }
        }
    }
    fun body():View {
        val layout=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        fun add(v:View,h:Int=-2) { layout.addView(v,LinearLayout.LayoutParams(-1,h).apply { topMargin=8 }) }
        fun note(s:String,focus:Boolean=false)=add(ui.note(s,focus))
        fun button(s:String,focus:Boolean=false,action:()->Unit)=add(ui.button(s,
            if (focus) OverlayPanelViews.ACCENT else OverlayPanelViews.SURFACE,action))
        fun row(a:String,one:()->Unit,b:String,two:()->Unit) {
            val line=LinearLayout(context)
            for ((title,fn) in listOf(a to one,b to two)) line.addView(ui.button(title,OverlayPanelViews.SURFACE,fn),
                LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=5 })
            add(line)
        }
        note("WP • ห้องฝึก AI",true)
        if (busy) { note("กำลังตรวจข้อมูลในเครื่อง…"); return layout }
        if (message.isNotBlank()) note(message,true)
        val s=stats
        if (s==null) { button("อ่านข้อมูลในเครื่อง") { load() }; return layout }
        if (tab!=Tab.START) button("‹ ตั้งค่าห้องฝึก") { change(Tab.START) }
        if (tab!=Tab.SHOT) {
            note("ทดลอง ${s.attempts} • ใช้ได้ ${s.usable} ช็อต • ตรวจแล้ว ${s.checked} รุ่น\n"+
                "ผลต่าง TEST อิสระ ${s.delta.hLabel()}\nฝึก ${timeLabel(s.active)} • พัก ${timeLabel(s.paused)}")
            s.practice?.let { state ->
                note("TRAIN • ผู้ชนะ ${state.winner.id.take(8)} • เลื่อน ${state.generation} • ย้อน ${state.rejected} ครั้ง"+
                    "\nทดลอง ${state.candidate?.id?.take(8) ?: "รอข้อมูล"} • ทำนาย ${state.shadow.optInt("pairs")} คู่ • ยิงจริง ${state.live.optInt("pairs")} คู่")
                if (tab==Tab.REPORT) {
                    note("ตัวคุม TRAIN • ${state.winner.model.k.values()}\nรุ่นแม่ ${state.winner.parent ?: "–"}")
                    state.decision?.let { d -> note("ล่าสุด ${d.optString("event")} • ${d.optString("reason")} • ช็อต ${d.optInt("shot")}") }
                }
            }
            if (s.lastReason.isNotBlank()) note(s.lastReason)
            if (s.attempts>0 && s.usable==0) note(studyHint(s.reasons.keys.firstOrNull() ?: "NO_MOTION"),true)
        }
        when (tab) {
            Tab.START -> {
                row("หลักฐานรายช็อต",{change(Tab.REPORT)},"รุ่นและสำรอง",{change(Tab.MODELS)})
                note("WP Original ${original.version} • ตรวจได้ในเครื่อง\nรุ่นตรวจแยกที่เลือก ${cards.firstOrNull { it.selected && it.model.original==original }?.model?.name ?: "Original"}")
                val candidates=cards.filter { it.model.original==original }
                val candidate=candidates.firstOrNull { it.model.id==options.candidateId }
                if (candidates.isNotEmpty()) button("เลือกรุ่นสำหรับ VALIDATION / TEST • ${candidate?.model?.name ?: "Original"}") {
                    val next=(candidates.indexOf(candidate)+1)%(candidates.size+1)
                    options=options.copy(candidateId=candidates.getOrNull(next)?.model?.id,role=StudyRole.TRAIN)
                    redraw()
                }
                val roles=buildList {
                    add(StudyRole.TRAIN)
                    if (candidate!=null && candidate.validation==null) add(StudyRole.VALIDATION)
                    if (candidate?.validation?.optString("status")=="PASS" && candidate.test==null) add(StudyRole.TEST)
                }
                if (options.role !in roles) options=options.copy(role=StudyRole.TRAIN)
                if (roles.size>1) button("ชุดข้อมูล • ${options.role}") {
                    options=options.copy(role=roles[(roles.indexOf(options.role)+1)%roles.size]);redraw()
                } else note("TRAIN • ฝึกต่อจากผู้ชนะในเครื่อง เปลี่ยนรุ่นเฉพาะสนามฝึก")
                if (options.role!=StudyRole.TRAIN) options=options.copy(drill=StudyDrill.GAME,manualSolo=false,lockedPower=null)
                else button("รูปแบบฝึก • ${options.drill.title}",options.drill!=StudyDrill.GAME) {
                    val modes=StudyDrill.entries
                    val next=modes[(options.drill.ordinal+1)%modes.size]
                    options=options.copy(drill=next,manualSolo=false,spin=next==StudyDrill.SPIN ||
                        options.spin && next in listOf(StudyDrill.AUTO,StudyDrill.GAME))
                    redraw()
                }
                if (options.drill==StudyDrill.SOLO) {
                    row(if (options.manualSolo) "ยิงอัตโนมัติ" else "✓ ยิงอัตโนมัติ",{
                        options=options.copy(manualSolo=false);redraw()
                    },if (options.manualSolo) "✓ กด W ยิงเอง" else "กด W ยิงเอง",{
                        options=options.copy(manualSolo=true,lockedPower=options.lockedPower ?: 10);redraw()
                    })
                    if (options.manualSolo) note("คุณวางขาว หมุนไม้ และแตะ W สีเขียวครั้งละช็อต • AI ทายก่อนยิงและบันทึกผล • สปินกลาง",true)
                    else if (options.lockedPower==null) note("เริ่ม 10% • AI ไล่แรงและทวนระยะที่พลาด • ลูกขาวเดียว สปินกลาง",true)
                    else note("AI ยิงตามแรงที่ล็อกตั้งแต่ช็อตแรก • ลูกขาวเดียว สปินกลาง",true)
                }
                if (options.role==StudyRole.TRAIN && !options.manualSolo) {
                    row(if (options.lockedPower==null) "✓ แรงไม่เกิน" else "แรงไม่เกิน",{
                        options=options.copy(lockedPower=null);redraw()
                    },if (options.lockedPower!=null) "✓ ล็อกแรง" else "ล็อกแรง",{
                        options=options.copy(lockedPower=options.lockedPower ?: 10);redraw()
                    })
                }
                val locked=options.lockedPower
                fun duration() {
                    val m=listOf(0,5,15,30,60,240,480,1440)
                    options=options.copy(minutes=m[(m.indexOf(options.minutes)+1)%m.size]);redraw()
                }
                val time=if (options.minutes==0) "จนกดหยุด" else "${options.minutes} นาที"
                if (locked==null) row(time,::duration,"แรง ≤ ${options.cap}%",{
                    options=options.copy(cap=if (options.cap>=100) 20 else options.cap+10);redraw()
                }) else {
                    fun title(pct:Int)="ล็อกแรง $pct% ทุกช็อต"
                    val value=ui.note(title(locked),true)
                    add(value)
                    val slider=SeekBar(context).apply {
                        min=SoloPractice.MIN_POWER
                        max=100
                        progress=locked
                        contentDescription="แรงที่ล็อก 10 ถึง 100 เปอร์เซ็นต์"
                        setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(bar:SeekBar,v:Int,user:Boolean) {
                                options=options.copy(lockedPower=v)
                                value.text=title(v)
                            }
                            override fun onStartTrackingTouch(bar:SeekBar)=Unit
                            override fun onStopTrackingTouch(bar:SeekBar)=Unit
                        })
                    }
                    add(slider)
                    row("− 1%",{slider.incrementProgressBy(-1)},"+ 1%",{slider.incrementProgressBy(1)})
                    button(time,action=::duration)
                }
                row(if (options.spin) "สปินหลายทิศ" else "สปินกลาง",{
                    if (options.drill in listOf(StudyDrill.GAME,StudyDrill.AUTO)) {
                        options=options.copy(spin=!options.spin);redraw()
                    } else { message="สปินกำหนดตามโจทย์ • เลือกบอทจัดโจทย์เพื่อสลับสปิน";redraw() }
                },"โควตา ${options.quotaMb} MB",{
                    options=options.copy(quotaMb=if (options.quotaMb==2048) 256 else options.quotaMb*2);redraw()
                })
                if (options.drill==StudyDrill.GAME) note("เล่นตามโต๊ะจริง • เปิดให้เห็นปุ่มสามเหลี่ยม 15 ลูกตอนหมดโต๊ะ")
                else if (options.manualSolo) note("วางขาวลูกเดียว • ไม่มีการจัดโต๊ะหรือยิงอัตโนมัติ • บันทึกทุกช็อตในเครื่องแม้ปิดอัดคลิป")
                else if (options.drill==StudyDrill.SOLO) note("ตั้งมุมเอง • เปิดแถบจัดโต๊ะไว้เพื่อให้ AI ย้ายขาวเมื่อวิถีเสี่ยงหรือยิงคู่")
                else note("บอทจัดลูกและตรวจจุดวางเองทุกช็อต • เปิดเครื่องมือจัดลูกค้างไว้ • โต๊ะเดิมอาจถูกล้าง • ใช้เฉพาะ TRAIN",true)
                note("แตะแถบ WP เพื่อพัก • ใช้ ■ หยุดทันที")
                add(ui.recordingCheckbox(prefs) {})
                val consent=CheckBox(context).apply {
                    setText(com.wutflow.app.R.string.wp_practice_consent)
                    setTextColor(Color.WHITE)
                }
                add(consent)
                val editConsent=CheckBox(context).apply {
                    setText(com.wutflow.app.R.string.wp_drill_consent)
                    setTextColor(Color.WHITE)
                }
                if (options.role==StudyRole.TRAIN && !options.manualSolo || s.pending!=null && !s.pendingManual) add(editConsent)
                if (options.drill==StudyDrill.GAME && options.role==StudyRole.TRAIN)
                    note("อนุญาตจัดลูกเพื่อสลับรุ่นยิงโจทย์ซ้ำเมื่อทำนายผ่าน • ถ้าไม่ติ๊กจะเล่นต่อโดยไม่จัดโจทย์")
                fun confirmed(id:String?) {
                    val mode=if (id==null) options.drill else s.pendingDrill
                    val manual=if (id==null) options.manualSolo else s.pendingManual
                    if (!manual && mode!=StudyDrill.GAME && !editConsent.isChecked) {
                        message="ยืนยันการจัดลูกอัตโนมัติก่อนเริ่มรอบจัดโจทย์"
                        redraw()
                    } else if (consent.isChecked) {
                        options=options.copy(compareInGame=editConsent.isChecked)
                        start(id)
                    }
                    else { message="กรุณายืนยันสนามฝึกครั้งนี้ก่อนเริ่ม";redraw() }
                }
                if (!PoolPowerAccess.connected) button("เปิดสิทธิ์ W",true,access)
                button(if (options.manualSolo) "เริ่มบันทึก • กด W ยิงเอง" else "เริ่มฝึก • ${options.role}",true) { confirmed(null) }
                if (s.pending!=null) {
                    val mode=if (s.pendingManual) "กด W ยิงเอง" else "อัตโนมัติ"
                    val power=s.pendingPower?.let { " • ล็อก $it%" }.orEmpty()
                    note("ฝึกต่อ • ${s.pendingDrill.title} • $mode$power • ใช้รุ่นและเวลาที่เหลือจากจุดพักเดิม")
                    button("ยืนยันสนามและฝึกต่อ") { confirmed(s.pending) }
                    button("จบรอบที่พักไว้") { work({ repo.finishPaused(s.pending) }) { load("ปิดรอบแล้ว") } }
                }
            }
            Tab.REPORT -> {
                button("บันทึกผลยิงลูกเปล่าทุกครั้ง • JSONL") {
                    context.startActivity(Intent(context,StudyTransferActivity::class.java)
                        .putExtra("solo_export",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                button("รุ่น • เปรียบเทียบ • ส่งออก") { change(Tab.MODELS) }
                note(StudyTopic.entries.joinToString(" • ") { "${it.title} ${s.topics[it.key()] ?: 0}" })
                note("รวมช็อตไม่ซ้ำ • ตัด ${s.attempts-s.usable}/${s.attempts} • ${s.runs} กลุ่ม")
                s.reasons.entries.take(4).forEach { (r,n)->note("$n • ${studyHint(r)}") }
                if (s.curve.isNotEmpty()) {
                    note("คลาดจุดหยุดขาว TRAIN ล่าสุด ${s.curve.size} ช็อต • สูงสุด ${s.curve.max().hLabel()}")
                    add(chart(s.curve),(84*context.resources.displayMetrics.density).toInt())
                }
                note("เก็บตัวเลขในเครื่อง ${s.bytes/1024} KB • ว่าง ${studyFreeBytes(context)/1048576} MB\n"+
                    (studyResourceProblem(context) ?: "ยังไม่พบคำเตือนทรัพยากร")+
                    "\nวันเวลาพักข้ามการเปิดแอปอ้างอิงนาฬิกาเครื่อง")
                note("เก็บ TEST แยก • ไม่แสดงข้อสอบรายช็อต")
                s.experiments?.let { results ->
                    note(if (results.optString("scope")=="WITHIN_TRAIN")
                        "เทียบใน TRAIN • กัน 4 ตัวอย่างท้ายไว้ดูความคลาด • ไม่ใช่ผล TEST"
                    else "การทดลองจาก TRAIN • แยกกลุ่มท้ายไว้เทียบ • ไม่มีสิทธิ์คุมโต๊ะ",true)
                    for (effect in StudyEffect.entries) {
                        val result=results.optJSONObject(effect.name) ?: continue
                        val fits=result.optJSONArray("fits")?.objects()?.takeLast(3).orEmpty()
                        note("${effect.title} • ${result.optInt("samples")} ตัวอย่าง ${result.optInt("groups")} กลุ่ม"+
                            if (fits.isEmpty()) "\nต้องมี 4 กลุ่มขึ้นไปและค่าป้อนหลายระดับ" else
                            "\nทวน ${result.optInt("holdout_n")} ช็อต • คลาดเฉลี่ยเป้าหมาย ≤ ${effect.goal} ${effect.unit}")
                        for (fit in fits) {
                            val family=fit.getString("family")
                            val cpu=fit.optLong("cpu_ns",-1L).takeIf { it>=0 }?.div(1000)
                            note("$family • ฝึก ${fit.getInt("n")} • คลาด ${fit.getDouble("mae")} ${effect.unit}"+
                                "\nถึงเป้าที่ ${result.opt(family+"_n") ?: "ยังไม่ถึง"} • เวลา ${fit.getLong("wall_ns")/1000} µs"+
                                "\nCPU ${cpu ?: "–"} µs • น้ำหนัก ${fit.getInt("weight_bytes")} B • Δ ฮีป ${fit.getLong("heap_delta_bytes")} B")
                        }
                    }
                    note("Δ ฮีปวัดทั้งโปรเซสก่อนและหลังฝึก อาจติดลบเมื่อระบบคืนหน่วยความจำ")
                }
                s.telemetry?.let { t ->
                    note("รอบล่าสุด • ${t.optLong("frames")} เฟรม • ภาพขาด ${t.optLong("gaps")} ช่วง\n"+
                        "อ่านไม่ได้ ${t.optLong("unreadable")} • หน่วง P50/P95 ${t.opt("p50_ms") ?: "–"}/${t.opt("p95_ms") ?: "–"} ms\n"+
                        "ความร้อน Android ${t.opt("thermal") ?: "ไม่ทราบ"} • ฮีป ${t.opt("heap_mb") ?: "–"} MB\n"+
                        "CPU ของแอป ${t.opt("cpu_ms") ?: "–"} ms • คิวค้าง ${s.queue} รายการ")
                }
                if (s.recent.isEmpty()) note("ยังไม่มีรายการในหน้านี้")
                for ((id,label) in s.recent) button("${id.take(7)} • $label") {
                    work({repo.entry(id)}) { shot=it;change(Tab.SHOT) }
                }
                if (offset>0) button("ใหม่กว่า") { offset-=10;load() }
                if (s.recent.size==10) button("เก่ากว่า") { offset+=10;load() }
            }
            Tab.SHOT -> {
                button("‹ หลักฐานรายช็อต") { change(Tab.REPORT) }
                val entry=requireNotNull(shot)
                val before=entry.before
                val after=entry.after
                note("${entry.id}\n${entry.events.joinToString(" → ")}")
                if (before.has("shooter")) {
                    note("ตัวคุม ${before.getString("shooter")} • ${before.getString("partition")}")
                    note("สำเร็จ ${after?.opt("success") ?: "–"} • ฟาวล์ ${after?.opt("foul") ?: "–"} • ขาวตก ${after?.opt("scratch") ?: "–"}")
                }
                if (before.optString("kind")=="SETUP") {
                    note("จัดโจทย์ • ${before.optString("operation")} • ไม่นับเป็นช็อต")
                    note("ตำแหน่งที่กำหนดบนผ้า ${before.opt("layout")}\nจาก ${before.opt("from")} ไป ${before.opt("to")} px")
                    note("อ่านได้หลังจัด ${after?.opt("observed") ?: "ยังยืนยันไม่ได้"}")
                    return layout
                }
                note("ล็อก ${before.optLong("lock_ms")} ms • ${before.optString("lesson","จัดโต๊ะ")}\n"+
                    "คาด ${before.opt("cue_stop") ?: "–"} • วัด ${after?.opt("actual_stop") ?: "–"}\n"+
                    "แรง ${before.opt("target_pct") ?: "–"} → ${after?.opt("measured_pct") ?: "–"}% • Δ ${after?.opt("power_delta_pp") ?: "–"} จุด\n"+
                    "คลาด ${after?.opt("error_h") ?: "–"} H / ${after?.opt("error_px") ?: "–"} px")
                if (after?.optBoolean("solo_endpoint")==true)
                    note("ยืนยันจุดหยุด • ใช้ปรับระยะเท่านั้น • ไม่นับชิ่งหรือใช้เลื่อนรุ่น")
                after?.optJSONObject("topics")?.let { topics ->
                    for (t in StudyTopic.entries) note("${t.title} • ${studyHint(topics.optString(t.key()))}")
                }
                note("ตำแหน่งก่อนสั่ง • x และ y เป็นสัดส่วนของผ้า\n${before.opt("observations")}")
                note("แผน ${before.opt("controls")}\nผลวัด ${after?.opt("after") ?: "ไม่พบผลยืนยัน"}")
                note("ทวนหลังแทงด้วยอินพุตที่วัดได้ • ${after?.optJSONObject("replay_measured")?.opt("error_h") ?: "–"} H")
                note("เหตุการณ์วัด ${after?.opt("events") ?: "–"}\nเฟรมขาด ${after?.opt("gaps_ms") ?: "–"}")
                val samples=after?.optJSONArray("samples")
                if (samples!=null && samples.length()>0) {
                    page=page.coerceIn(0,(samples.length()-1)/10)
                    note("เวลาและรหัสติดตาม • หน้า ${page+1}\n"+(page*10 until minOf(samples.length(),page*10+10))
                        .joinToString("\n") { samples.get(it).toString() })
                    if (page>0) button("ย้อน 10 เฟรม") {page--;redraw()}
                    if ((page+1)*10<samples.length()) button("อีก 10 เฟรม") {page++;redraw()}
                }
            }
            Tab.MODELS -> {
                note("ชุดตรวจแยกจาก TRAIN อัตโนมัติ • ต้นทาง ${original.version} • ปรับเฉพาะความเร็วเริ่มต้น")
                button("ฝึกเป็นชุดจาก Original",true) { train(null) }
                button("ย้อนรุ่นที่ใช้ในห้องฝึก") { work({ repo.shelf.rollback() }) { load("คืนค่าตัวเลือกรุ่นแล้ว") } }
                button("สำรอง • คืนสำเนา • คิวส่วนตัว") {
                    context.startActivity(Intent(context,StudyTransferActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                if (cards.isEmpty()) note("ยังไม่มีรุ่นทดลอง • เก็บ TRAIN 12 ช็อตที่วัดความเร็วได้ จากอย่างน้อย 3 กลุ่ม")
                val order=listOf("ล่าสุด","เวลาฝึก","จำนวนช็อต")
                if (cards.size>1) button("เรียงตาม ${order[sort]}") { sort=(sort+1)%order.size;redraw() }
                val sorted=when (sort) {
                    1 -> cards.sortedByDescending { it.model.history.optLong("active_ms") }
                    2 -> cards.sortedByDescending { it.model.history.optInt("shots") }
                    else -> cards
                }
                for (card in sorted) {
                    val model=card.model
                    val id=model.id
                    val h=model.history
                    note(model.name+(if (card.selected) " • ใช้งาน" else "")+(if (card.best) " • ดีที่สุด" else "")+
                        (if (card.latest) " • ล่าสุด" else ""),true)
                    note("${DateFormat.getDateTimeInstance().format(Date(h.getLong("created")))}\n"+
                        "${h.getInt("shots")} ช็อต • ${h.getInt("groups")} กลุ่ม • ${timeLabel(h.getLong("active_ms"))}\n"+
                        "ความเร็ว ${parseModel(h.getJSONObject("source")).k.speed} → ${model.model.k.speed} H/s")
                    val comparison=h.optJSONObject("curve_comparison")
                    val steps=comparison?.optJSONArray("steps")
                    if (steps!=null && steps.length()>0) {
                        val step=steps.getJSONObject(steps.length()-1)
                        note("ทดลองโมเดลเส้นโค้ง • ชุดพัฒนา TRAIN เท่านั้น\n"+
                            "ถึงค่าเฉลี่ยคลาด ≤ 0.05 H/s • เส้นตรง ${comparison.opt("linear_n") ?: "ยังไม่ถึง"} / โค้ง ${comparison.opt("curve_n") ?: "ยังไม่ถึง"} ช็อต\n"+
                            "คลาด ${step.opt("linear")} / ${step.opt("curve")} H/s • เวลาเพิ่ม ${step.opt("extra_fit_us")} µs")
                    } else note("เทียบความเร็วในการเรียน • ต้องมี TRAIN อย่างน้อย 4 กลุ่มและแรงหลายระดับ")
                    val pairs=card.validation?.optJSONArray("cases")?.objects()?.filter {
                        it.has("candidate_error_h") && it.has("curve_error_h")
                    }.orEmpty()
                    if (pairs.isNotEmpty()) note("ทวน VALIDATION ${pairs.size} คู่ • จุดหยุดขาวเฉลี่ย\n"+
                        "เส้นตรง ${pairs.map { it.getDouble("candidate_error_h") }.average().hLabel()} / "+
                        "โค้ง ${pairs.map { it.getDouble("curve_error_h") }.average().hLabel()}")
                    for (role in listOf(StudyRole.VALIDATION,StudyRole.TEST)) {
                        val r=if (role==StudyRole.TEST) card.test else card.validation
                        if (r!=null) {
                            note("$role • ${verdict(r)}\n${r.optInt("pairs")} คู่ • ${r.optInt("groups")} กลุ่ม • Δ ${r.opt("gain_h") ?: "–"} H\n95% ${r.opt("ci95") ?: "–"}"+
                                "\nเทียบ Original ${r.opt("original_gain_h") ?: "–"} H • ตัด ${r.optInt("attempts")-r.optInt("pairs")} ช็อต"+
                                "\nมัธยฐาน / P95 จุดหยุดขาว ${r.opt("median_h") ?: "–"} / ${r.opt("p95_h") ?: "–"} H"+
                                "\nคุณภาพการเลือกช็อตยังประเมินไม่ได้")
                        }
                        else if (role==StudyRole.VALIDATION || card.validation?.optString("status")=="PASS") {
                            note("รอ $role • เลือกรุ่นและชุดก่อนเริ่ม เก็บอย่างน้อย 12 ช็อต 3 กลุ่ม การเปิดผลจะล็อกชุด")
                            button("ตรวจ $role ที่เก็บไว้") {
                                work({ repo.shelf.judge(id,role) }) { result -> load(verdict(result)) }
                            }
                        }
                    }
                    if (card.validation?.optString("status")=="PASS" && card.test?.optString("status")!="REGRESSION" && model.original==original)
                        button(if (card.selected) "ใช้ Original" else "เลือกใช้เฉพาะในห้องฝึก") {
                            work({repo.shelf.select(id.takeUnless { card.selected })}) { load() }
                        }
                    row(if (card.pinned) "ถอนหมุด" else "ปักหมุด",{ work({repo.shelf.pin(id,!card.pinned)}) {load()} },
                        "แยกสายฝึก",{ train(id) })
                    button("ส่งออกเพื่อเสนอรุ่นหลัก • ZIP ในเครื่อง") {
                        work({
                            val f=StudyPackage.write(File(context.filesDir,"wp-lab"),card)
                            f to StudyPackage.digest(f.readBytes())
                        }) { (f,digest) ->
                            message="เก็บแล้ว • ${f.absolutePath}\nSHA-256 $digest\nยังไม่ได้ส่ง • เปิดคิวส่วนตัวเพื่อยืนยัน"
                            redraw()
                        }
                    }
                    if (!card.protected) button(if (confirm==id) "ยืนยันลบรุ่นนี้" else "ลบรุ่น") {
                        if (confirm!=id) { confirm=id;redraw() }
                        else work({repo.shelf.remove(id)}) {load("ลบรุ่นแล้ว")}
                    }
                }
            }
        }
        return layout
    }
}
