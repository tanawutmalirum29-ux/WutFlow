package com.wutflow.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors

/** Read-only diagnostic. Keep a sparse reference scene, no file paths, screenshots or farm state. */
class ZoomCheckActivity : Activity() {
    private val thai by lazy { getSharedPreferences("MainActivity",MODE_PRIVATE).getBoolean("thai",true) }
    private fun tr(th: String,en: String) = if (thai) th else en
    private fun dp(n: Int) = (n*resources.displayMetrics.density+.5f).toInt()
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var hint: TextView
    private lateinit var image: FrameLayout
    private lateinit var choose: Button
    private var view: VisionCropView? = null
    private var scene: Scene? = null
    private var reference: CropRegion? = null
    private var motion: Motion? = null
    private fun say(message: String,warning: Boolean=false) {
        hint.setTextColor(if (warning) Color.rgb(153,54,12) else Color.rgb(19,69,54))
        hint.text = message
        (hint.parent as ScrollView).scrollTo(0,0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12),dp(8),dp(12),dp(8))
        }
        val outer = FrameLayout(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.rgb(241,246,242))
            addView(root,-1,-1)
        }
        setContentView(outer)
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun action(title: String,primary: Boolean=false,click: ()->Unit) = Button(this).apply {
            isAllCaps = false
            text = title
            minHeight = dp(48)
            setTextColor(if (primary) Color.WHITE else Color.rgb(16,58,42))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (primary) Color.rgb(19,109,83) else Color.rgb(216,238,226))
            }
            setOnClickListener { click() }
        }
        bar.addView(action(tr("กลับ","Back")) { finish() })
        bar.addView(TextView(this).apply {
            text = tr("เทียบซูมจาก 2 ภาพ","Compare zoom")
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(19,69,54))
        },LinearLayout.LayoutParams(0,-2,1f))
        root.addView(bar)
        hint = TextView(this).apply { textSize=15f; setPadding(0,dp(6),0,dp(6)) }
        root.addView(ScrollView(this).apply { addView(hint) },-1,dp(86))
        image = FrameLayout(this).apply { setBackgroundColor(Color.rgb(19,43,38)) }
        root.addView(image,LinearLayout.LayoutParams(-1,0,1f))
        choose = action("",true) {
            val next = view?.box()
            if (view != null && reference == null && (next == null || minOf(next.width,next.height) < 24)) {
                say(tr("ลากกรอบรอบจุดอ้างอิงขนาดใหญ่ก่อน","Outline a large landmark first."),true)
                return@action
            }
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_LOCAL_ONLY,true).setType("image/*")
            runCatching { startActivityForResult(intent,1) }
                .onFailure { say(tr("เปิดตัวเลือกภาพไม่ได้","Cannot open the image picker."),true) }
        }
        val footer = LinearLayout(this)
        footer.addView(action(tr("เริ่มใหม่","Reset")) { if (choose.isEnabled) reset() })
        footer.addView(choose,LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(8) })
        root.addView(footer,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) })
        reset()
    }

    private fun reset() {
        image.removeAllViews()
        view?.release()
        view = null
        reference = null
        scene = null
        motion = null
        choose.text = tr("เลือกภาพแรก • 100%","Choose first image • 100%")
        say(tr("ใช้ภาพเกมเต็มจอ 2 ภาพจากเครื่องเดียวกัน มีป้ายหรืออาคารเดียวกันทั้งสองภาพ เครื่องมือนี้ไม่เปลี่ยนผัง",
            "Use two full game screenshots from the same device showing the same landmark. This does not change the map."))
        image.addView(TextView(this).apply {
            text = tr("ลากกรอบรอบจุดเดิมทั้งสองภาพ\nเลือกขอบที่นิ่งและเห็นครบทุกด้าน",
                "Trace the same landmark in both images.\nUse stable, fully visible edges.")
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        },-1,-1)
    }

    @Deprecated("Document picker callback")
    override fun onActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        val uri = data?.data ?: return
        if (requestCode != 1 || resultCode != RESULT_OK || uri.scheme != "content") return
        val first = scene
        val box = reference ?: view?.box()
        choose.isEnabled = false
        view?.isEnabled = false
        say(tr("กำลังตรวจภาพในเครื่อง…","Checking on device…"))
        worker.execute {
            val result = runCatching {
                val frame = requireNotNull(contentResolver.openInputStream(uri)).use(::readObject)
                require(frame.w >= 120 && frame.h >= 120)
                if (first != null) require(first.w == frame.w && first.h == frame.h && box != null)
                val sample = Scene.from(frame,null,null)
                Triple(frame,sample,first?.match(sample))
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                choose.isEnabled = true
                view?.isEnabled = true
                result.onSuccess { (frame,current,matched) ->
                    if (first == null) scene = current
                    reference = box
                    motion = matched
                    image.removeAllViews()
                    view?.release()
                    view = VisionCropView(this,frame).also {
                        it.reference = box
                        it.changed = ::report
                        image.addView(it,-1,-1)
                    }
                    choose.text = if (box == null) tr("เลือกภาพที่สอง","Choose second image")
                        else tr("เปลี่ยนภาพที่สอง","Replace second image")
                    report(null)
                }.onFailure {
                    say(tr("เลือกภาพที่อ่านได้ ขนาดและแนวจอเดียวกันทั้งสองภาพ","Use readable images with matching dimensions and orientation."),true)
                }
            }
        }
    }

    private fun report(box: CropRegion?) {
        val first = reference
        if (box == null) {
            say(if (first == null) tr("ภาพแรก • ลากกรอบชิดขอบป้ายหรืออาคาร แล้วเลือกภาพที่สอง",
                "First image • outline a board or building, then choose image two.")
            else tr("ภาพสอง • ลากกรอบฟ้ารอบจุดเดิม เส้นประเหลืองเท่าขนาดภาพแรก",
                "Second image • trace the same landmark in cyan. Yellow dashes show the original size."))
            return
        }
        fun size(b: CropRegion) = "${b.width}×${b.height}"
        if (first == null) {
            say(size(box)+" px • "+tr("ขนาดอ้างอิง 100% ลากใหม่เพื่อแก้กรอบได้","100% reference. Drag again to adjust."))
            return
        }
        val base = requireNotNull(scene)
        val result = ZoomComparison.compare(first,box,base.w,base.h,motion)
        val reason = when (result.reason) {
            ZoomComparison.Reason.SMALL -> tr("กรอบเล็กไป เลือกจุดที่ใหญ่ขึ้น","Use a larger landmark.")
            ZoomComparison.Reason.ASPECT -> tr("สัดส่วนไม่ตรง ลากกรอบให้ชิดขอบเดิม","Shape changed. Trace the same edges.")
            ZoomComparison.Reason.RANGE -> tr("ขนาดต่างกันมากเกินไป","Scale difference too large.")
            ZoomComparison.Reason.INCONSISTENT -> tr("ขัดกับจุดภาพ ตรวจว่าเป็นจุดเดิม","Scene disagrees. Check the landmark.")
            ZoomComparison.Reason.MANUAL -> tr("วัดจากกรอบเท่านั้น ยังจับคู่ฉากไม่ได้","Manual estimate only. No scene match.")
            ZoomComparison.Reason.MATCH -> tr("ตรงกับการเทียบฉาก ","Scene agrees • matches ")+result.votes+tr(" จุด","")
        }
        val ratio = result.ratio?.let { String.format(Locale.US,"≈ %.1f%% • ",it*100) }.orEmpty()
        say(ratio+size(first)+" → "+size(box)+" px\n"+reason,result.reason != ZoomComparison.Reason.MATCH)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        view?.release()
        super.onDestroy()
    }
}
