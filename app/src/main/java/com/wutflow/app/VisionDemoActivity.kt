package com.wutflow.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Interactive offline replay. No capture, accessibility, personal samples or real atlas. */
class VisionDemoActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val farm = FarmSimulation()
    private var agent = VisionAgent(ObjectAtlas(),VisionTask.SURVEY)
    private var simulatedTime = 0L
    private var report: VisionReport? = null
    private var pan = 0
    private var zoom = 100
    private var hidden = false
    private var harvested = false
    private var busy = false
    private val thai by lazy { intent.getBooleanExtra("thai",true) }
    private val ink = Color.rgb(17,49,41)
    private val green = Color.rgb(23,113,81)
    private lateinit var preview: FrameLayout
    private lateinit var status: TextView
    private lateinit var items: TextView
    private fun tr(th: String,en: String) = if (thai) th else en
    private fun dp(v: Int) = (v*resources.displayMetrics.density).roundToInt()
    private fun label(value: String, size: Float=15f) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(ink)
        setPadding(dp(4),dp(5),dp(4),dp(5))
    }
    private fun button(value: String, click: ()->Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 14f
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        setTextColor(Color.WHITE)
        setPadding(dp(3),dp(3),dp(3),dp(3))
        background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(green) }
        setOnClickListener { if (!busy) click() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(241,246,242))
            fitsSystemWindows = true
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val side = dp(maxOf(12,(resources.configuration.screenWidthDp-600)/2))
            setPadding(side,dp(12),side,dp(24))
        }
        fun row(vararg buttons: Button) {
            val line = LinearLayout(this)
            for (b in buttons) line.addView(b,LinearLayout.LayoutParams(0,-2,1f).apply { setMargins(dp(3),dp(3),dp(3),dp(3)) })
            body.addView(line)
        }
        body.addView(label(tr("ฟาร์มจำลอง","Farm simulation"),23f).apply { setTypeface(typeface,Typeface.BOLD) })
        body.addView(label(tr("ทดสอบจากพิกเซลในเครื่อง • ไม่ใช้เกม ไม่บันทึกลงแผนที่จริง",
            "Local pixel test · no game or changes to your map"),14f))
        preview = FrameLayout(this)
        body.addView(preview,LinearLayout.LayoutParams(-1,dp(minOf(325,(resources.configuration.screenWidthDp-24)*9/16))))
        status = label("")
        status.gravity = Gravity.CENTER
        body.addView(status)
        row(button("←") { pan=(pan-1).coerceAtLeast(-2); scan() }.apply { contentDescription=tr("เลื่อนซ้าย","Pan left") },
            button("− 5%") { zoom=(zoom-5).coerceAtLeast(90); scan() },
            button("+ 5%") { zoom=(zoom+5).coerceAtMost(115); scan() },
            button("→") { pan=(pan+1).coerceAtMost(2); scan() }.apply { contentDescription=tr("เลื่อนขวา","Pan right") })
        row(button(tr("บัง / แสดงแปลง","Hide / show plot")) { hidden=!hidden; scan() },
            button(tr("ข้าวสุก / ดินว่าง","Ripe / empty")) { harvested=!harvested; hidden=false; scan() })
        row(button(tr("โหลดแผนที่ซ้ำ","Reload map")) { scan(reload=true) },
            button(tr("คืนมุมกล้อง","Recenter")) { zoom=100; pan=0; scan() })
        items = label("")
        body.addView(items)
        body.addView(label(tr("เทียบหมายเลขก่อนและหลังเปลี่ยนมุม สีม่วงเป็นวัตถุที่ตั้งใจให้ระบบไม่รู้จัก",
            "Compare IDs before and after moving. The purple object is deliberately unknown."),14f))
        row(button(tr("‹ กลับ","‹ Back")) { finish() })
        root.addView(body)
        setContentView(root)
        scan()
    }

    private fun scan(reload: Boolean=false) {
        busy = true
        status.text = tr("กำลังตรวจภาพ…","Checking pixels…")
        val scale = zoom/100.0
        val pose = FarmPose((1-scale)/2+pan*.055,(1-scale)/2,scale)
        val prior = report?.atlas
        worker.execute {
            if (reload && prior!=null) agent = VisionAgent(AtlasCodec.decode(AtlasCodec.encode(prior)),VisionTask.SURVEY)
            fun read(): VisionReport {
                simulatedTime+=1600
                val frame = farm.render(pose,hidden,harvested)
                return agent.observe(frame,null,simulatedTime,simulatedTime)
            }
            read()
            val result = read()
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                busy = false
                report = result
                preview.removeAllViews()
                preview.addView(VisionPreview(this,result.atlas,result.scan,result.image))
                val viewStatus = tr("ซูม $zoom% · จำไว้ ","Zoom $zoom% · Saved ")+result.atlas.objects.size+"\n"+
                    (result.scan?.summary(thai) ?: tr("ยังระบุตำแหน่งไม่ได้","Not localized"))
                status.text = viewStatus
                items.text = result.scan?.objects.orEmpty().joinToString("\n") { it.title(thai) }
            }
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
