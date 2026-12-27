package com.wutflow.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Only app-private anchor crops. This screen never opens MediaProjection or sends gestures. */
class AnchorLibraryActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val thai by lazy { getSharedPreferences("MainActivity",MODE_PRIVATE).getBoolean("thai",true) }
    private fun tr(th: String,en: String) = if (thai) th else en
    private fun dp(n: Int) = (resources.displayMetrics.density*n).roundToInt()
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private var generation = 0
    private var selected: FarmCell? = null
    private val ink = Color.rgb(16,47,40)
    private val green = Color.rgb(22,104,78)
    private val red = Color.rgb(160,51,40)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16),dp(12),dp(16),dp(24))
        }
        scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(238,247,239))
            addView(body)
            setOnApplyWindowInsetsListener { view, insets ->
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,insets.systemWindowInsetBottom)
                insets
            }
        }
        setContentView(scroll)
    }

    override fun onResume() { super.onResume(); load(selected) }
    override fun onDestroy() { generation++; worker.shutdownNow(); super.onDestroy() }

    private fun add(v: View,height: Int = -2) {
        body.addView(v,LinearLayout.LayoutParams(-1,height).apply { topMargin = dp(7) })
    }

    private fun label(value: String,size: Float = 15f): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(ink)
        setPadding(dp(4),dp(3),dp(4),dp(3))
    }.also { add(it) }

    private fun button(value: String, color: Int = green, action: () -> Unit) {
        add(Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(dp(10),dp(9),dp(10),dp(9))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(color) }
            setOnClickListener { action() }
        })
    }

    private fun notifyUser(value: String) = Toast.makeText(this,value,Toast.LENGTH_LONG).show()
    private fun name(cell: FarmCell,obj: FarmObject) = tr(obj.kind.th,obj.kind.en) +
        "  ·  X ${cell.col}  Y ${cell.row}  ·  ${obj.columns}×${obj.rows}  ·  ${obj.count}" + tr(" ช่อง"," cells")

    private data class Record(val plan: FarmPlan?,val folder: File?,val history: List<Drift>)

    private fun load(cell: FarmCell?) {
        selected = cell
        val token = ++generation
        worker.execute {
            val result = runCatching {
                FarmStore(this).use { db ->
                    val plan = db.load()
                    val key = plan?.places?.get(cell)?.anchor?.key
                    Record(plan,key?.let(db::directory),key?.let(db::history).orEmpty())
                }
            }
            runOnUiThread {
                if (token != generation || isFinishing) return@runOnUiThread
                body.removeAllViews()
                scroll.scrollTo(0,0)
                val record = result.getOrNull()
                val plan = record?.plan
                val entry = plan?.places?.get(cell)
                if (entry != null && cell != null) {
                    button(tr("‹ คลังภาพอ้างอิง","‹ Anchor library"),ink) { load(null) }
                    label(name(cell,entry),19f)
                    detail(cell,entry,record,token)
                } else {
                    selected = null
                    label(tr("คลังภาพอ้างอิง","Farm anchor library"),23f)
                    button(tr("+ เพิ่มจุดอ้างอิงในเกม","+ Add a landmark in game")) { openFarm(plan,null) }
                    if (result.isFailure) label(tr("อ่านฐานข้อมูลไม่ได้","Could not open database"))
                    else if (plan?.places.isNullOrEmpty()) label(tr("เลือกช่องใน W แล้วกดยืนยันเพื่อเรียนรู้ภาพ",
                        "Choose cells in W and confirm to learn a landmark."))
                    else {
                        label(tr("คุณภาพคำนวณจากจำนวนจุดขอบที่คงที่","Quality is based on stable edge points."))
                        for ((origin,item) in plan.places) {
                            val score = item.anchor?.let { tr("คุณภาพ ","Quality ") + it.quality + "/100" }
                                ?: tr("ตำแหน่งเท่านั้น","Location only")
                            button(name(origin,item)+"\n"+score,ink) { load(origin) }
                        }
                    }
                    button(tr("กลับ","Back")) { finish() }
                }
            }
        }
    }

    private fun openFarm(plan: FarmPlan?,cell: FarmCell?) {
        if (!FloatingOverlayService.hasPermission(this)) {
            startActivity(FloatingOverlayService.permissionIntent(this))
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(HarvestAccess.GAME)
        if (launch == null) { notifyUser(tr("ไม่พบ Hay Day","Hay Day is unavailable")); return }
        if (!FloatingOverlayService.prepareFarm(this,plan,cell)) {
            notifyUser(tr("หยุดการจับภาพเดิมก่อนเปิดผัง","End the current capture first."))
            return
        }
        notifyUser(if (plan?.restorable == true) tr("แตะ W แล้วเปิดผังที่บันทึก ให้เห็นป้ายหรืออาคารเดิม",
            "Tap W and open the saved map. Show a known landmark.")
            else tr("แตะ W แล้วเลือกวางผังฟาร์ม","Open W and choose Map farm."))
        startActivity(launch)
    }

    private fun update(cell: FarmCell,prior: FarmObject,next: FarmObject?) {
        val token = ++generation
        worker.execute {
            val result = runCatching {
                FarmStore(this).use { store ->
                    val plan = requireNotNull(store.load())
                    val current = requireNotNull(plan.places[cell])
                    require(current.anchor?.key == prior.anchor?.key)
                    requireNotNull(plan.put(cell,next)).also { store.save(it) }
                }
            }
            runOnUiThread {
                if (token != generation || isFinishing) return@runOnUiThread
                if (result.isSuccess) FloatingOverlayService.refreshFarm(result.getOrThrow())
                else notifyUser(tr("ผังเปลี่ยนหรือบันทึกไม่สำเร็จ","Map changed or save failed"))
                load(if (next == null) null else cell)
            }
        }
    }

    private fun detail(cell: FarmCell,item: FarmObject,record: Record,token: Int) {
        button(tr("แคปใหม่ในเกม","Recapture in game")) { openFarm(record.plan,cell) }
        button(tr("ลบจุดอ้างอิง","Remove landmark"),red) {
            AlertDialog.Builder(this).setMessage(tr("ลบจุดนี้ ภาพทั้งหมดและประวัติของจุดนี้หรือไม่",
                "Remove this item, its crops and its history?"))
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(android.R.string.ok) { _,_ -> update(cell,item,null) }.show()
        }
        val anchor = item.anchor ?: return
        val root = record.folder ?: return
        worker.execute {
            val data = runCatching {
                val slots = root.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }
                val first = slots.first()
                val last = slots.last()
                fun read(file: File) = requireNotNull(BitmapFactory.decodeFile(file.absolutePath))
                val original = read(File(first,"original.png"))
                val recent = read(File(root,"latest.png").takeIf { it.isFile } ?: File(last,"original.png"))
                val pairs = listOf(tr("ต้นฉบับ","Original") to original,
                    tr("กริดและมุม","Grid and corners") to read(File(first,"grid_overlay.png")),
                    tr("ขอบ","Edges") to read(File(first,"edges.png")),
                    tr("ภาพล่าสุดที่ยืนยัน","Latest confirmed crop") to recent,
                    tr("ความต่างจากภาพแรก","Difference from first crop") to difference(original,recent))
                val meta = JSONObject(File(last,"anchor.json").readText()).getJSONObject("reference")
                val origin = meta.getJSONArray("contextOrigin")
                Triple(pairs,read(File(last,"context.png")),OverlayPoint(origin.getInt(0),origin.getInt(1)))
            }
            runOnUiThread {
                if (token != generation || isFinishing) return@runOnUiThread
                if (data.isFailure) { label(tr("อ่านภาพไม่ได้ • ลองแคปใหม่","Missing crops. Recapture in game.")); return@runOnUiThread }
                val (pairs,context,origin) = data.getOrThrow()
                val mask = MaskView(context,anchor,origin)
                if (!anchor.usable) {
                    label(tr("ขอบไม่พอสำหรับอ้างอิง • ลองเลือกพื้นที่กว้างขึ้น","Photos only • select a larger area to learn edges."))
                    add(mask,dp(252))
                } else {
                    label(tr("พื้นที่รอบข้าง • แตะจุดเพื่อรวม/ตัดออก สีเขียวคือจุดที่ใช้เทียบ",
                        "Context • tap a point to include or exclude it. Green points are active."))
                    add(mask,dp(252))
                    button(tr("บันทึกพื้นที่ตรวจ","Save mask")) {
                        val changed = anchor.mask(mask.keep)
                        if (changed == null) notifyUser(tr("เลือกอย่างน้อย 6 จุดกระจายตามขอบ","Choose at least six spread-out points."))
                        else update(cell,item,item.copy(anchor=changed))
                    }
                    button(tr("คืนพื้นที่อัตโนมัติ","Restore automatic mask"),ink) {
                        mask.keep = anchor.automatic
                        mask.invalidate()
                    }
                }
                for ((title,image) in pairs) {
                    label(title,17f)
                    add(ImageView(this).apply {
                        setImageBitmap(image)
                        contentDescription = title
                        setBackgroundColor(ink)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    },dp(184))
                }
                label(tr("ประวัติการปรับพิกัด","Camera correction history"),18f)
                if (record.history.isEmpty()) label(tr("ยังไม่มีผลเทียบ","No observations yet"))
                for (entry in record.history) label(DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.MEDIUM)
                    .format(Date(entry.time)) + String.format(Locale.US,"  Δx %.1f  Δy %.1f px  %.1f%%",entry.dx,entry.dy,entry.zoom*100),13f)
            }
        }
    }

    private fun difference(first: Bitmap,last: Bitmap): Bitmap {
        val w = first.width
        val h = first.height
        val other = Bitmap.createScaledBitmap(last,w,h,true)
        val a = IntArray(w*h)
        val b = IntArray(w*h)
        first.getPixels(a,0,w,0,0,w,h)
        other.getPixels(b,0,w,0,0,w,h)
        for (i in a.indices) {
            val error = (abs(Color.red(a[i])-Color.red(b[i]))+abs(Color.green(a[i])-Color.green(b[i]))+
                abs(Color.blue(a[i])-Color.blue(b[i]))).coerceAtMost(255)
            a[i] = Color.rgb(error,error/2,0)
        }
        return Bitmap.createBitmap(a,w,h,Bitmap.Config.ARGB_8888)
    }

    @SuppressLint("ViewConstructor","ClickableViewAccessibility")
    private inner class MaskView(val image: Bitmap,val anchor: VisualAnchor,val origin: OverlayPoint) :
        View(this@AnchorLibraryActivity) {
        var keep = anchor.enabled
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val scale get() = minOf(width.toFloat()/image.width,height.toFloat()/image.height)
        private fun x(p: Feature) = (p.x-origin.x-image.width/2f)*scale+width/2f
        private fun y(p: Feature) = (p.y-origin.y-image.height/2f)*scale+height/2f
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(ink)
            canvas.save()
            canvas.translate((width-image.width*scale)/2,(height-image.height*scale)/2)
            canvas.scale(scale,scale)
            canvas.drawBitmap(image,0f,0f,null)
            canvas.restore()
            for ((i,p) in anchor.candidates.points.withIndex()) {
                paint.color = if (i in keep) Color.GREEN else Color.RED
                canvas.drawCircle(x(p),y(p),dp(4).toFloat(),paint)
            }
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                val points = anchor.candidates.points
                fun distance(i: Int) = hypot(event.x-x(points[i]), event.y-y(points[i]))
                val i = points.indices.minByOrNull { distance(it) } ?: return true
                if (distance(i) <= dp(16)) {
                    keep = if (i in keep) keep-i else keep+i
                    invalidate()
                }
            }
            return true
        }
    }
}
