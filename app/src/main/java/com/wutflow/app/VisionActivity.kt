package com.wutflow.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** The bundled engine is usable at first launch. Only the repair action contacts Google. */
class VisionActivity : Activity() {
    private val thai by lazy { getSharedPreferences("MainActivity",MODE_PRIVATE).getBoolean("thai",true) }
    private fun tr(th: String,en: String) = if (thai) th else en
    private fun dp(n: Int) = (n*resources.displayMetrics.density).roundToInt()
    private val ink = Color.rgb(16,48,39)
    private val green = Color.rgb(23,104,76)
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var body: LinearLayout
    private lateinit var message: TextView
    private lateinit var status: TextView
    private lateinit var totals: TextView
    private lateinit var toggle: Button
    private lateinit var labels: TextView
    private lateinit var remove: Button
    private lateinit var clear: Button
    private val controls = mutableListOf<Button>()
    private var busy = false

    private fun label(title: String, scale: Float=15f, bold: Boolean=false): TextView =
        TextView(this).apply {
            text = title
            textSize = scale
            if (bold) setTypeface(typeface,Typeface.BOLD)
            setTextColor(ink)
            setPadding(dp(4),dp(7),dp(4),dp(6))
        }.also { body.addView(it) }

    private fun button(title: String,color: Int=green,action: ()->Unit): Button {
        val view = Button(this).apply {
            text = title
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(color); cornerRadius = dp(12).toFloat() }
            setOnClickListener { if (!busy) action() }
        }
        body.addView(view,LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(7) })
        controls += view
        return view
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20),dp(16),dp(20),dp(28))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(238,247,239))
            addView(body)
            setOnApplyWindowInsetsListener { view,insets ->
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,insets.systemWindowInsetBottom)
                insets
            }
        })
        label("WutFlow Vision   ·   ${MobileVision.VERSION}",23f,true)
        label("MobileNetV3 Small   ·   4.12 MB",17f,true)
        status = label("",16f,true)
        totals = label("")
        message = label("",14f)
        toggle = button("") {
            MobileVision.enable(this,!MobileVision.enabled(this))
            refresh()
        }
        button(tr("ดาวน์โหลดโมเดลซ้ำจาก Google","Download model again from Google"),ink) {
            task {
                var last = -1
                MobileVision.download(this) { pct ->
                    if (pct != last) {
                        last = pct
                        runOnUiThread { if (!isDestroyed) message.text = tr("ดาวน์โหลด ","Downloading ")+"$pct%" }
                    }
                }
                tr("ดาวน์โหลดและตรวจ SHA-256 ผ่านแล้ว","Download verified with SHA-256.")
            }
        }
        remove = button(tr("ลบสำเนาดาวน์โหลด • ใช้รุ่นใน APK","Delete download and use bundled model"),ink) {
            task { check(MobileVision.local(this).delete()); tr("ใช้โมเดลใน APK แล้ว","Using bundled model.") }
        }
        label(tr("แตะ W → วางผังฟาร์ม → ล็อกผังกับเกม → ระบุจุด เลือกชื่อแล้วยืนยัน ครั้งถัดไป AI จะเทียบกับตัวอย่างที่จำไว้",
            "In W, map and lock the grid. Mark a cell, select a name and confirm to teach an example."))
        label(tr("ความจำวัตถุ","Object memory"),18f,true)
        labels = label("")
        button(tr("สร้างเวกเตอร์ใหม่จากภาพที่ยืนยัน","Rebuild vectors from confirmed images")) {
            task {
                check(MobileVision.enabled(this))
                FarmStore(this).use { db -> db.load()?.let { db.index(it,force=true) } }
                tr("ประมวลผลภาพในเครื่องแล้ว","Processed local samples.")
            }
        }
        button(tr("ส่งออกความจำส่วนตัว .wfai","Export personal memory .wfai")) {
            AlertDialog.Builder(this).setMessage(tr("ส่งออกชื่อ สถานะ และเวกเตอร์ทุกจุดที่สอน โดยไม่มีภาพหรือพิกัด ตรวจชื่อส่วนตัวก่อนแชร์",
                "Export all taught names, states and vectors without images or coordinates. Check private names before sharing."))
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(android.R.string.ok) { _,_ ->
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                        .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"WutFlow-Vision.wfai"),21)
                }.show()
        }
        button(tr("นำเข้าความจำจากอีกเครื่อง","Import memory from another device")) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),22)
        }
        clear = button(tr("ลบเฉพาะความจำที่นำเข้า","Clear imported memory only"),ink) {
            AlertDialog.Builder(this).setMessage(tr("ลบเวกเตอร์ทั้งหมดที่เคยนำเข้าหรือไม่","Remove all imported vectors?"))
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(android.R.string.ok) { _,_ ->
                    task { check(VectorMemory.imported(this).delete()); tr("ลบแล้ว","Removed.") }
                }.show()
        }
        label(tr("คะแนนความคล้ายใช้เสนอชื่อ ต้องตรวจภาพและยืนยันพิกัดแยกกัน ภาพและผังฟาร์มอยู่บนเครื่อง",
            "Similarity suggests a label. Camera position is checked separately. Farm images stay on device."),14f)
        label("Google MediaPipe Image Embedder • MobileNetV3 Small v1 • 224 × 224 RGB • Float32 • 1,024",13f)
        button(tr("กลับ","Back"),ink) { finish() }
        refresh()
    }

    @Deprecated("Activity result for standalone Activity")
    override fun onActivityResult(code: Int,result: Int,data: Intent?) {
        super.onActivityResult(code,result,data)
        if (result != RESULT_OK) return
        val uri = data?.data ?: return
        if (code == 21) task {
            val samples = FarmStore(this).use { db -> db.load()?.let { db.memory(it) }.orEmpty() }
            if (samples.isEmpty()) return@task tr("ยังไม่มีตัวอย่างให้ส่งออก","No taught vectors to export.")
            val bytes = VectorMemory.pack(samples)
            requireNotNull(contentResolver.openOutputStream(uri,"wt")).use { it.write(bytes) }
            tr("ส่งออกแล้ว","Export complete.")
        } else if (code == 22) task {
            requireNotNull(contentResolver.openInputStream(uri)).use { VectorMemory.install(this,it) }
            tr("นำเข้าความจำแล้ว","Imported memory.")
        }
    }

    private fun refresh() = task { "" }

    private fun task(operation: ()->String) {
        if (busy) return
        busy = true
        controls.forEach { it.isEnabled = false }
        message.text = tr("กำลังตรวจสอบ…","Checking…")
        val on = MobileVision.enabled(this)
        worker.execute {
            val info = runCatching { operation() }.getOrElse {
                tr("ไม่สำเร็จ ตรวจไฟล์ เวอร์ชันโมเดล หรือการเชื่อมต่อ","Check the file, model version or connection.")
            }
            val ready = on && runCatching { MobileVision.open(this).use { } }.isSuccess
            val local = runCatching { FarmStore(this).use { db ->
                val plan = db.load()
                if (plan != null && ready) db.index(plan)
                plan?.let { db.memory(it) }.orEmpty()
            } }
            val personal = local.getOrDefault(emptyList())
            val file = VectorMemory.imported(this)
            val imported = runCatching { file.inputStream().use(VectorMemory::read) }.getOrDefault(emptyList())
            val bundled = runCatching { VectorMemory.shipped(this) }.getOrDefault(emptyList())
            val names = (personal+imported+bundled).map { it.label.name(thai) }.distinct().sorted()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy = false
                controls.forEach { it.isEnabled = true }
                toggle.text = if (on) tr("ปิดการใช้ AI","Disable AI") else tr("เปิดการใช้ AI","Enable AI")
                remove.visibility = if (MobileVision.local(this).exists()) android.view.View.VISIBLE else android.view.View.GONE
                clear.visibility = if (file.exists()) android.view.View.VISIBLE else android.view.View.GONE
                status.text = when {
                    !on -> tr("ปิด AI • ใช้กริดและพิกเซล","AI off • grid and pixel checks available")
                    !ready -> tr("เปิดโมเดลไม่ได้","Model unavailable")
                    else -> tr("พร้อมใช้ออฟไลน์ • มีโมเดลใน APK","Offline ready • model included in APK")
                }
                totals.text = tr("เวกเตอร์ส่วนตัว ","Personal vectors ")+personal.size +
                    tr("   ·   นำเข้า ","   ·   Imported ")+imported.size+tr("   ·   ส่วนกลาง ","   ·   Bundled ")+bundled.size
                labels.text = if (names.isEmpty()) tr("เริ่มจากยืนยันตัวอย่างแรกในผังฟาร์ม","Confirm an example on the map to start.")
                    else names.joinToString("  ·  ")
                message.text = if (local.isFailure) tr("ตรวจคลังส่วนตัวไม่สำเร็จ","Cannot read personal memory.")
                    else info
                message.visibility = if (message.text.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
            }
        }
    }
    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
}