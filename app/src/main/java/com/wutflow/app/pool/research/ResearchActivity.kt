package com.wutflow.app.pool.research

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.*
import com.wutflow.app.CaptureConsentActivity
import com.wutflow.app.Game
import com.wutflow.app.OverlayPanelViews
import com.wutflow.app.ScreenCaptureService
import com.wutflow.app.WutStyle
import com.wutflow.app.WutStyle.actionStyle
import com.wutflow.app.WutStyle.information
import com.wutflow.app.WutStyle.px
import com.wutflow.app.WutStyle.toolbar
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

class ResearchActivity:Activity() {
    companion object {
        private val io=Executors.newSingleThreadExecutor()
        private const val SAVE=420
    }
    private val main=Handler(Looper.getMainLooper())
    private lateinit var body:LinearLayout
    private lateinit var device:TextView
    private lateinit var live:TextView
    private lateinit var result:TextView
    private lateinit var note:TextView
    private lateinit var start:Button
    private lateinit var stop:Button
    private lateinit var export:Button
    private lateinit var evidence:Button
    private lateinit var include:CheckBox
    private val idleButtons=mutableListOf<View>()
    private var busy=false
    private var scan:JSONObject?=null
    private var current:File?=null
    private var selectedVideo=false
    private var loadingSession:String?=null
    private var exportId:String?=null
    private var exportVideo=false
    private val poll=object:Runnable {
        override fun run() {
            val running=ResearchCapture.active
            val idle=!busy && !running && !ResearchCapture.finalizing
            for (view in idleButtons) view.isEnabled=idle
            start.isEnabled=idle && scan?.optString("status")=="VISIBLE" &&
                !ScreenCaptureService.active && !ScreenCaptureService.captureInProgress
            stop.isEnabled=running
            export.isEnabled=idle && (current!=null || scan!=null)
            evidence.isEnabled=idle && current!=null
            include.isEnabled=idle && selectedVideo
            live.text=(ResearchCapture.status.ifBlank { "พร้อมตรวจ • ไม่มีการบันทึก" })+
                "\nพื้นที่ว่าง ${filesDir.usableSpace/1048576} MiB"
            val last=ResearchCapture.latest
            if (idle && exportId==null && last!=null && last!=loadingSession) {
                loadingSession=last
                load(File(DeviceAudit.root(this@ResearchActivity),last))
            }
            main.postDelayed(this,750)
        }
    }
    private fun add(v:View) { body.addView(v,LinearLayout.LayoutParams(-1,-2).apply { topMargin=px(8) }) }
    private fun label(value:String)=TextView(this).apply { textSize=15f; text=value; information(); add(this) }
    private fun button(title:String,primary:Boolean=false,action:()->Unit)=Button(this).apply {
        text=title
        actionStyle(primary)
        setOnClickListener { action() }
        add(this)
        idleButtons+=this
    }
    private fun picker(values:List<String>)=Spinner(this).apply {
        adapter=ArrayAdapter(context,android.R.layout.simple_spinner_dropdown_item,values)
        minimumHeight=px(48)
        add(this)
        idleButtons+=this
    }
    private fun <T> task(text:String,work:()->T,done:(T)->Unit) {
        if (busy) return
        busy=true
        note.text=text
        io.execute {
            val value=runCatching { work() }
            main.post {
                if (!isDestroyed && !isFinishing) {
                    busy=false
                    note.text=""
                    value.onSuccess(done).onFailure { note.text="ไม่สำเร็จ • ${it.javaClass.simpleName}" }
                }
            }
        }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        exportId=savedInstanceState?.getString("export")
        exportVideo=savedInstanceState?.getBoolean("video")==true
        body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        val page=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(WutStyle.canvas)
            setOnApplyWindowInsetsListener { v,i ->
                @Suppress("DEPRECATION")
                v.setPadding(px(14)+i.systemWindowInsetLeft,px(8)+i.systemWindowInsetTop,
                    px(14)+i.systemWindowInsetRight,px(10)+i.systemWindowInsetBottom)
                i
            }
        }
        page.addView(toolbar("Physics Research","กลับ","WP • สนามฝึกที่ได้รับอนุญาต"))
        note=TextView(this).apply { setTextColor(WutStyle.rose) }
        page.addView(note)
        page.addView(ScrollView(this).apply { addView(body) },LinearLayout.LayoutParams(-1,0,1f))
        setContentView(page)
        live=label("")
        stop=button("Stop Research") { if (ResearchCapture.active) ScreenCaptureService.stopSession(this) }
        device=label("กำลังตรวจแพ็กเกจ")
        button("หลักฐานไฟล์และข้อจำกัด") {
            val snapshot=scan ?: return@button
            val value=TextView(this).apply {
                setTextIsSelectable(true)
                setPadding(px(16),px(8),px(16),px(8))
                setTextColor(WutStyle.ink)
                text=fileDetails(snapshot)
            }
            AlertDialog.Builder(this).setTitle("APK • Native Libraries")
                .setView(ScrollView(this).apply { addView(value) }).setPositiveButton("ปิด",null).show()
        }
        label("เลือก FPS เป้าหมาย • นับเฉพาะภาพจริง\nเปิดโต๊ะฝึกแนวนอนก่อนเริ่ม เลือกแชร์เฉพาะเกมถ้าระบบรองรับ ปิดแชตและการแจ้งเตือน หยุดจากการแจ้งเตือน WP หรือกลับมาหน้านี้")
        val fps=picker(listOf("30 FPS","60 FPS","90 FPS","120 FPS"))
        label("กำหนดชุดข้อมูลก่อนเริ่ม • แยกทั้งเซสชัน เลือกเงื่อนไขเดียว ทำซ้ำจากจุดเดิม 5 ครั้ง หรือ 10 ครั้งเมื่อแรงสูง ชนเฉี่ยว หรือชิ่งหลายครั้ง")
        val role=picker(listOf("TRAIN","VALIDATION"))
        val test=picker(Protocol.conditions)
        val record=OverlayPanelViews(this) { true }.recordingCheckbox(DeviceAudit.settings(this)) {}
        record.setTextColor(WutStyle.ink)
        add(record)
        idleButtons+=record
        start=button("Start Research",true) {
            val snapshot=scan ?: return@button
            if (busy || Game.selected(this)!=Game.POOL || ResearchCapture.finalizing ||
                ScreenCaptureService.captureInProgress || ScreenCaptureService.active) return@button
            val settings=RunSettings(listOf(30,60,90,120)[fps.selectedItemPosition],record.isChecked,
                test.selectedItem.toString(),role.selectedItem.toString())
            ResearchCapture.pending=ResearchRequest(snapshot,settings)
            startActivity(Intent(this,CaptureConsentActivity::class.java).putExtra(CaptureConsentActivity.EXTRA_RESEARCH,true))
        }
        result=label("ยังไม่มีเซสชัน • ส่งออกผลตรวจไฟล์อย่างเดียวได้")
        button("ประวัติเซสชัน") {
            task("กำลังอ่านประวัติ",{ sessions() }) { list ->
                val titles=list.map { (file,s) ->
                    DateFormat.getDateTimeInstance().format(Date(s.getLong("started_wall_ms")))+
                        " • ${s.getString("dataset")} • ${s.getString("condition")} • ${file.name.take(6)}"
                }
                AlertDialog.Builder(this).setTitle("เลือกหลักฐานในเครื่อง")
                    .setItems(titles.toTypedArray()) { _,i -> load(list[i].first) }.show()
            }
        }
        evidence=button("View Evidence") { current?.let { showEvidence(it) } }
        button("เทียบโปรไฟล์ WP ปัจจุบันแบบ Offline") {
            val dir=current ?: return@button
            task("กำลังทวนจุดหยุดลูกขาว",{
                ResearchSession.evaluate(dir,dir.readJson("summary.json"),requireNotNull(ResearchCapture.profile(applicationContext)))
            }) { load(dir) }
        }
        include=CheckBox(this).apply {
            text="ตรวจภาพแล้ว ไม่มีข้อมูลส่วนบุคคล • แนบ capture.mp4"
            setTextColor(WutStyle.ink)
        }
        add(include)
        export=button("Export Full Report",true) {
            if (current!=null) save(requireNotNull(current),include.isChecked && selectedVideo)
            else staticReport()
        }
        button("ส่งออกเฉพาะผลตรวจ APK") { staticReport() }
        button("ตรวจ APK และ Native Libraries อีกครั้ง") { inspect(true) }
        button("ลบเซสชันที่เลือกจากเครื่อง") {
            val dir=current ?: return@button
            AlertDialog.Builder(this).setMessage("ลบวิดีโอและข้อมูล ${dir.name.take(6)} ถาวร?")
                .setNegativeButton("ยกเลิก",null).setPositiveButton("ลบ") { _,_ ->
                    task("กำลังลบ",{ check(dir.deleteRecursively()) }) {
                        current=null
                        selectedVideo=false
                        include.isChecked=false
                        result.text="ลบแล้ว"
                    }
                }.show()
        }
        if (exportId==null) inspect(false)
    }

    private fun fileDetails(data:JSONObject)=buildString {
        appendLine("ขนาดและ CRC ตรวจเทียบกับสารบัญ ZIP เท่านั้น อ่าน ELF ไม่ได้หรือ entropy สูงยังสรุปว่าเข้ารหัสไม่ได้")
        appendLine("ไม่มีการเรียกใช้โค้ดเกมหรือขอสิทธิ์อ่านหน่วยความจำ")
        val files=data.optJSONArray("archives") ?: return@buildString
        fun show(o:JSONObject) {
            appendLine("${o.getLong("size")} bytes • ${o.opt("entropy_bits_per_byte")} bits/byte")
            appendLine("SHA-256 ${o.getString("sha256")}")
            appendLine("Header ${o.getString("header_hex").take(32)}")
        }
        for (i in 0 until files.length()) {
            val apk=files.getJSONObject(i)
            appendLine("\n${apk.getString("apk")} • ${apk.getString("integrity")} ${apk.optString("error")}")
            apk.optJSONObject("file")?.let { show(it) }
            val libs=apk.getJSONArray("libraries")
            for (j in 0 until libs.length()) {
                val lib=libs.getJSONObject(j)
                appendLine("\n${lib.getString("entry")}")
                show(lib)
                appendLine(lib.getJSONObject("format").toString())
                if (lib.has("matches_reported_size_only")) appendLine(
                    if (lib.getBoolean("matches_reported_size_only")) "ขนาดตรง 81,720,512 ไบต์ • ยังไม่ยืนยันว่าเป็นไฟล์เดียวกัน"
                    else "ขนาดต่างจากรายงานเดิม")
            }
        }
        appendLine(data.optJSONObject("comparison")?.toString(2) ?: "ยังไม่มีผลตรวจครบสองรุ่น")
    }

    private fun sessions()=DeviceAudit.root(this).listFiles().orEmpty().mapNotNull { dir ->
        if (!dir.isDirectory) null else runCatching { dir to dir.readJson("summary.json") }.getOrNull()
    }.sortedByDescending { it.second.optLong("started_wall_ms") }

    private fun inspect(force:Boolean) {
        task("ตรวจ SHA-256 และ CRC ของ APK",{
            val data=DeviceAudit.inspect(applicationContext,force)
            val last=if (current==null) sessions().firstOrNull()?.first else null
            data to last
        }) { (data,last) ->
            scan=data
            val files=data.optJSONArray("archives") ?: JSONArray()
            var libs=0
            var unknown=0
            for (i in 0 until files.length()) {
                val items=files.getJSONObject(i).getJSONArray("libraries")
                libs+=items.length()
                for (j in 0 until items.length())
                    if (items.getJSONObject(j).getJSONObject("format").getString("elf")!="HEADER_AND_TABLE_BOUNDS_OK") unknown++
            }
            val version=if (data.optString("status")=="VISIBLE") "${data.optString("version")} (${data.optLong("code")})" else "ไม่พบแพ็กเกจหรือไม่มีสิทธิ์"
            device.text="8 Ball Pool • $version • ${if (data.optBoolean("version_match")) "ตรงรุ่น" else "เป้าหมาย 56.36.3 (4100)"}"+
                "\nAPK ${files.length()} • CRC ${if (data.optBoolean("complete")) "ผ่าน" else "ตรวจไม่ครบหรือไม่ผ่าน"} • .so $libs • ELF ไม่ยืนยัน $unknown"+
                "\nRoot ${DeviceAudit.rootStatus()} • จอ ${DeviceAudit.refreshRate(this) ?: "–"} Hz"+
                "\nใช้ภาพที่อนุญาต • ไม่ขอ Root • FPS เกมและค่าภายในยังไม่ทราบ"
            if (last!=null) load(last)
        }
    }

    private fun load(dir:File) {
        task("กำลังอ่านรายงาน",{
            val summary=dir.readJson("summary.json")
            val values=dir.readJson("physics_parameters.json")
            val report=dir.readJson("offline_validation.json")
            val profiles=JSONArray(File(dir,"profile_history.json").readText())
            buildString {
                appendLine("${dir.name.take(6)} • ${summary.getString("dataset")} • ${summary.getString("condition")} • ${summary.getString("end_reason")}")
                appendLine(describe(summary))
                appendLine("วิดีโอ ${if (summary.optBoolean("video_verified")) "ตรวจเวลาแล้ว" else "ไม่มีที่ยืนยันได้"}")
                appendLine("เทียบ Offline ${report.getInt("compared")} • ข้าม ${report.getInt("excluded")}")
                for (i in maxOf(0,profiles.length()-3) until profiles.length()) {
                    val item=profiles.getJSONObject(i)
                    appendLine("WP ${item.getJSONObject("profile").getString("version")} • คลาดเฉลี่ย ${item.getJSONObject("endpoint_error_H").opt("mean") ?: "–"} H")
                }
                val repeat=report.getJSONArray("additional_training")
                if (repeat.length()>0) appendLine("ควรทำซ้ำ ${repeat.getJSONObject(0).getString("bin")}")
                val unknown=mutableListOf<String>()
                for (key in values.keys()) {
                    val v=values.getJSONObject(key)
                    if (v.getString("source")=="UNKNOWN") { unknown+=key; continue }
                    val value=v.optDouble("mean").takeIf { it.isFinite() }?.let { "%.4f".format(it) } ?: "ดูรายกลุ่มใน ZIP"
                    val sd=v.optDouble("error_margin").takeIf { it.isFinite() }?.let { "%.4f".format(it) } ?: "–"
                    appendLine("$key • ${v.getString("source")}\n$value ± $sd SD • n=${v.getLong("sample_count")} • คะแนน ${"%.2f".format(v.getDouble("confidence"))}")
                }
                append("ยังไม่ทราบ (${unknown.size}) • ${unknown.joinToString()}")
            } to summary.optBoolean("video_verified")
        }) { (text,video) ->
            current=dir
            selectedVideo=video
            include.isChecked=false
            result.text=text
        }
    }

    private fun staticReport() {
        val snapshot=scan ?: return
        task("เตรียมรายงานไฟล์",{
            val dir=File(cacheDir,"wp-static-${UUID.randomUUID()}")
            val log=ResearchLog(dir)
            DeviceAudit.snapshot(applicationContext,dir,snapshot,false)
            ResearchSession(log,RunSettings(30,false,"free","TRAIN"),0,0).finish(false,"STATIC_ONLY",null)
            dir
        }) { save(it,false) }
    }

    private fun save(dir:File,video:Boolean) {
        exportId=dir.name
        exportVideo=video
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/zip").putExtra(Intent.EXTRA_TITLE,"WP-Research-Report.zip"),SAVE)
    }
    override fun onSaveInstanceState(state:Bundle) {
        super.onSaveInstanceState(state)
        state.putString("export",exportId)
        state.putBoolean("video",exportVideo)
    }
    @Deprecated("Activity result for minSdk 26")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode!=SAVE) return
        val id=exportId ?: return
        exportId=null
        val temp=id.startsWith("wp-static-")
        val dir=File(if (temp) cacheDir else DeviceAudit.root(this),id)
        val uri=data?.data
        val video=exportVideo
        if (resultCode!=RESULT_OK || uri==null) {
            if (temp) io.execute { dir.deleteRecursively() }
            if (scan==null) inspect(false)
            return
        }
        task("กำลังสร้าง ZIP",{
            try {
                requireNotNull(contentResolver.openOutputStream(uri,"w")).use { ResearchExport.write(dir,it,video) }
            } finally { if (temp) dir.deleteRecursively() }
        }) { if (scan==null) inspect(false) else note.text="ส่งออก ZIP แล้ว" }
    }
    private fun showEvidence(dir:File) {
        task("กำลังอ่านเหตุการณ์",{
            val start=dir.readJson("summary.json").optLong("video_start_us",0L)
            val events=listOf(Stream.HIT,Stream.BANK,Stream.SHOTS).flatMap { stream ->
                ResearchLog.rows(dir,stream).take(200).map {
                    val event=JSONObject(it)
                    event.getLong("t_us") to event.getString("kind")
                }.toList()
            }.sortedBy { it.first }
            start to events
        }) { (offset,events) ->
            val panel=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
            val video=VideoView(this)
            if (selectedVideo) {
                panel.addView(video,LinearLayout.LayoutParams(-1,resources.displayMetrics.heightPixels/2))
                video.setMediaController(MediaController(this).apply { setAnchorView(video) })
                video.setVideoPath(File(dir,"capture.mp4").absolutePath)
                video.start()
            }
            val choices=Spinner(this)
            choices.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,
                listOf("เลือกเวลา • 200 รายการแรกต่อประเภท")+events.map { "${it.second} • ${it.first/1000} ms" })
            choices.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent:AdapterView<*>?)=Unit
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                    if (position>0 && selectedVideo) {
                        video.seekTo(((events[position-1].first-offset)/1000-500).coerceAtLeast(0).toInt())
                        video.start()
                    }
                }
            }
            panel.addView(choices)
            AlertDialog.Builder(this).setView(panel).setPositiveButton("ปิด",null)
                .setOnDismissListener { video.stopPlayback() }.show()
        }
    }
    override fun onResume() { super.onResume(); main.post(poll) }
    override fun onPause() { main.removeCallbacks(poll); super.onPause() }
}
