package com.wutflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

internal class VisionPanel(private val context: Context, private val thai: Boolean,
                          private val redraw: ()->Unit, private val start: (VisionTask)->Unit,
                          private val stop: ()->Unit, private val close: ()->Unit,
                          private val settings: ()->Unit, private val memory: ()->Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val mint = Color.rgb(120,233,185)
    private val green = Color.rgb(24,115,83)
    private val slate = Color.rgb(43,76,68)
    private val red = Color.rgb(160,53,45)
    private val date = SimpleDateFormat("dd/MM HH:mm:ss",Locale.US)
    private var atlas: ObjectAtlas? = null
    private var page = 0
    private var confirmReset = false
    private var loading = false
    private var notice: String? = null
    private var teaching = -1
    private var selected: Identity? = null
    private var saving = false
    private var revision = -1

    private fun tr(th: String,en: String) = if (thai) th else en
    private fun dp(v: Int) = (context.resources.displayMetrics.density*v).roundToInt()
    private fun LinearLayout.label(value: String, title: Boolean=false) {
        addView(TextView(context).apply {
            text = value
            textSize = if (title) 16f else 13f
            setTextColor(if (title) mint else Color.rgb(227,246,238))
            if (title) setTypeface(typeface,Typeface.BOLD)
            setPadding(dp(4),dp(6),dp(4),dp(4))
        })
    }

    private fun action(value: String, color: Int=slate, click: ()->Unit) = Button(context).apply {
        text = value
        textSize = 13f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(46)
        minimumHeight = dp(46)
        setTextColor(Color.WHITE)
        setPadding(dp(4),dp(4),dp(4),dp(4))
        background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(color) }
        setOnClickListener { click() }
    }

    private fun LinearLayout.row(vararg buttons: Button) {
        val line = LinearLayout(context)
        for ((i,b) in buttons.withIndex()) line.addView(b,LinearLayout.LayoutParams(0,-2,1f).apply {
            if (i>0) marginStart = dp(5)
        })
        addView(line,LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(5) })
    }

    fun bubble(run: VisionRun): String = when (run.report?.fix) {
        Fix.BLOCKED, Fix.PRODUCTION_MENU, Fix.LOCATING -> "W ?"
        Fix.FIELD_MENU -> run.report?.controls?.page?.let { "W $it/5" } ?: "W …"
        Fix.TRACKED -> "W · ${run.report?.scan?.objects?.size}"
        else -> "W …"
    }

    private fun loadAtlas(reset: Boolean=false) {
        if (loading) return
        loading = true
        confirmReset = false
        notice = null
        redraw()
        ObjectAtlasStore.queue.execute {
            val result = runCatching {
                ObjectAtlasStore(context).use {
                    if (reset) it.reset()
                    it.load()
                }
            }
            handler.post {
                loading = false
                page = 0
                atlas = result.getOrNull() ?: ObjectAtlas().also {
                    notice = tr("อ่านแผนที่ไม่ได้","Cannot load map")
                }
                redraw()
            }
        }
    }

    private fun LinearLayout.map(data: ObjectAtlas,live: Boolean) {
        val total = data.objects.size
        row(action(tr("‹ กลับ","‹ Back")) { atlas=null; confirmReset=false; notice=null; redraw() })
        label(tr("ตำแหน่งสิ่งของ · $total","Object map · $total"),true)
        notice?.let { label(it) }
        if (total==0) label(tr("ยังไม่มีสิ่งของที่บันทึกไว้","No saved objects"))
        if (total>0) addView(VisionPreview(context,data),LinearLayout.LayoutParams(-1,dp(160)))
        if (total>=ObjectAtlas.LIMIT) label(tr("แผนที่เต็มแล้ว","Map full"))
        val sorted = data.objects.sortedByDescending { it.seen }
        val start = page*8
        for (item in sorted.drop(start).take(8)) {
            val name = item.label?.visionName(thai) ?: tr("ไม่รู้จัก","Unknown")
            val nearby = data.neighbors(item).joinToString { "#$it" }
            label("#${item.id}  $name · ${date.format(Date(item.seen))}\n"+
                tr("ใกล้ ","Near ")+nearby+tr(" · ย้าย "," · Moves ")+item.moves.size)
        }
        if (total>8) row(action("‹") { if (page>0) { page--; redraw() } },
            action("›") { if (start+8<total) { page++; redraw() } })
        if (!live && (data.keys.isNotEmpty() || notice!=null)) {
            if (confirmReset) {
                label(tr("ลบตำแหน่งและจุดอ้างอิงทั้งหมดของ Vision? ตัวอย่างที่สอนยังอยู่",
                    "Erase all Vision positions and camera references? Confirmed samples are kept."))
                row(action(tr("ยืนยันล้าง","Erase"),red) { loadAtlas(true) },
                    action(tr("ยกเลิก","Cancel")) { confirmReset=false; redraw() })
            } else row(action(tr("ล้างแผนที่ Vision","Clear Vision map"),red) { confirmReset=true; redraw() })
        }
    }

    private fun LinearLayout.teach(report: VisionReport, unknown: List<Detection>) {
        val target = unknown[teaching]
        val frame = requireNotNull(report.image).cut(target.box)
        label(tr("ยังไม่รู้จัก","Unknown")+" · ${teaching+1}/${unknown.size}",true)
        addView(ImageView(context).apply {
            setImageBitmap(Bitmap.createBitmap(frame.rgb,frame.w,frame.h,Bitmap.Config.ARGB_8888))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = tr("ภาพตัดที่รอยืนยัน","Crop awaiting confirmation")
        },LinearLayout.LayoutParams(-1,dp(112)))
        if (saving) { label(tr("กำลังบันทึก…","Saving…")); return }
        notice?.let { label(it) }
        row(action(tr("‹ กลับ","‹ Back")) { teaching=-1; selected=null; redraw() },
            action(tr("ยังไม่รู้จัก","Skip")) { teaching=(teaching+1)%unknown.size; selected=null; redraw() })
        val choice = selected
        if (choice!=null) {
            label(choice.name(thai),true)
            label(tr("บันทึกภาพตัดนี้เป็นตัวอย่างในเครื่อง","Save this exact crop on this device"))
            row(action(tr("ยืนยันและสอน AI","Confirm & teach"),green) {
                saving = true
                redraw()
                VisionBrain.task(context,{ app,state ->
                    FarmStore(app).use { VisionStore(it).teachLive(app.filesDir,frame,choice,state.release) }
                    VisionBrain.load(app)
                }) { result ->
                    handler.post {
                        saving = false
                        selected = null
                        teaching = -1
                        notice = if (result.isSuccess) tr("บันทึกแล้ว • ย่อ W เพื่อตรวจใหม่","Saved · minimize W to rescan")
                            else tr("บันทึกไม่ได้ • ตรวจภาพซ้ำหรือภาพเบลอ","Could not save. Check duplicate or blurred crop.")
                        redraw()
                    }
                }
            })
            row(action(tr("เลือกใหม่","Change type")) { selected=null; redraw() })
            return
        }
        val state = VisionBrain.state
        val types = (target.suggestions+state?.release?.global?.labels.orEmpty()+
            state?.live?.labels.orEmpty()+listOf(Place.TREE,Place.HOUSE,Place.MACHINE,Place.OTHER).map(Identity::local))
            .distinctBy { it.id }.filter { it.kind!=Place.MENU }.take(48)
        label(tr("เลือกชนิดเมื่อเห็นชัดเท่านั้น","Select a type only if certain"))
        for (pair in types.chunked(2)) row(*pair.map { type ->
            action(type.name(thai)) { selected=type.copy(state=""); redraw() }
        }.toTypedArray())
    }

    fun render(content: LinearLayout, run: VisionRun?, result: String?) = with(content) {
        if (revision!=(run?.revision ?: -1)) {
            revision=run?.revision ?: -1
            atlas=null
            teaching=-1
            selected=null
            notice=null
        }
        if (run!=null) row(action(tr("หยุดการทำงาน","Stop scanning"),red,stop))
        if (loading) { label(tr("กำลังอ่านแผนที่…","Loading map…")); return@with }
        atlas?.let { map(it,run!=null); return@with }
        label("WutFlow Vision",true)
        if (run==null) {
            label(result ?: tr("อ่านภาพในเครื่อง · ไม่แตะเกม","On-device vision · no game input"))
            row(action(tr("ข้าวสาลี","Wheat"),green) { start(VisionTask.WHEAT) },
                action(tr("สำรวจฟาร์ม","Survey farm"),green) { start(VisionTask.SURVEY) })
            row(action(tr("สอน AI","Teach AI")) { start(VisionTask.TEACH) },
                action(tr("ตำแหน่งสิ่งของ","Object map")) { loadAtlas() })
            label(tr("เลือกงานแล้วรอให้ W แสดงจำนวน แตะ W เพื่อดูกรอบหรือยืนยันสิ่งที่ยังไม่รู้จัก",
                "Choose a task and wait for a count. Tap W to review boxes or teach unknown objects."))
            row(action(tr("ความจำ AI","AI memory"),slate,memory),
                action(tr("ตั้งค่าสิทธิ์","Permissions"),slate,settings))
            row(action(tr("ปิด W","Close W"),red,close))
            return@with
        }
        val report = run.report
        val status = when (report?.fix) {
            Fix.FIELD_MENU -> requireNotNull(report.controls).text(thai)+
                tr(" • ปิดเมนูเพื่อสำรวจต่อ"," · Close it to resume")
            Fix.PRODUCTION_MENU -> (report.menu?.visionName(thai) ?: tr("พบเมนูผลิต","Production menu"))+
                tr(" • ปิดเมนูเพื่อสำรวจต่อ"," · Close it to resume")
            Fix.BLOCKED -> tr("ภาพถูกบัง • ปิดเมนู","View blocked · close menus")
            Fix.LOCATING -> tr("ยังระบุตำแหน่งไม่ได้ • กลับไปมุมที่เคยเห็น","Position unknown · revisit a known view")
            Fix.TRACKED -> tr("พบตำแหน่ง","Located")+" · ${(requireNotNull(report.pose).scale*100).roundToInt()}% · ${date.format(Date(report.time))}"
            else -> tr("รอภาพนิ่งเพื่อตรวจซ้ำ","Hold still for verification")
        }
        label(status+"\n"+tr("พักภาพอยู่ • แตะหัวแผงเพื่ออ่านต่อ","Paused · tap header to resume"))
        val scan = report?.scan
        val unknown = scan?.objects.orEmpty().filter { it.label==null }
        if (run.prompt && unknown.isNotEmpty()) {
            run.prompt = false
            teaching = 0
        }
        if (teaching in unknown.indices && report!=null) { teach(report,unknown); return@with }
        notice?.let { label(it) }
        if (scan!=null) {
            label(scan.summary(thai))
            val fit = String.format(Locale.US,"%.1f px",report.error)
            label(tr("จุดตรงกัน ${report.matches} · คลาดเฉลี่ย $fit","Matched points ${report.matches} · Mean error $fit"))
            if (run.task==VisionTask.WHEAT) {
                label(when (scan.recommendation()) {
                    WheatRecommendation.CHECK_STORAGE_AND_HARVEST_REPLANT ->
                        tr("ตรวจที่ว่างในยุ้งฉางก่อนเก็บ","Check silo space before harvesting")
                    WheatRecommendation.CHECK_SEED_AND_PLANT ->
                        tr("ตรวจเมล็ดพันธุ์ก่อนปลูก","Check available seeds before planting")
                    WheatRecommendation.WAIT -> tr("รอให้ข้าวสุกแล้วตรวจซ้ำ","Wait for ripening and rescan")
                    WheatRecommendation.OBSERVE_AGAIN -> tr("เลื่อนให้เห็นแปลงชัดแล้วตรวจซ้ำ","Show a clear plot and rescan")
                })
                label((if (scan.sickle) tr("พบเคียว","Sickle visible") else tr("ไม่พบเคียว","Sickle not verified"))+
                    (if (scan.seed) tr(" · พบเมล็ดข้าวสาลี"," · Wheat seed visible") else tr(" · ไม่พบเมล็ด"," · Seed not verified")))
            }
            addView(VisionPreview(context,report.atlas,scan,report.image),LinearLayout.LayoutParams(-1,dp(160)))
        }
        if (unknown.isNotEmpty()) row(action(tr("สอน AI","Teach AI")+" · ${unknown.size}",green) { teaching=0; redraw() })
        if (report!=null) row(action(tr("ตำแหน่งสิ่งของ","Object map")) { atlas=report.atlas; page=0; redraw() })
        for (obj in scan?.objects.orEmpty()) label(obj.title(thai))
    }
}
