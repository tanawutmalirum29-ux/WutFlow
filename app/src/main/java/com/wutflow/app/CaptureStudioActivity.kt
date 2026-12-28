package com.wutflow.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** Gallery and sample editor. All inputs operate on a user-approved saved
 * image; matching never secretly captures a frame or sends screen gestures.
 */
class CaptureStudioActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var store: CaptureStore
    private lateinit var preview: CapturePreview
    private lateinit var gallery: Spinner
    private lateinit var templates: Spinner
    private lateinit var name: EditText
    private lateinit var profile: EditText
    private lateinit var threshold: EditText
    private lateinit var status: TextView
    private var files = emptyList<File>()
    private var objects = emptyList<CaptureTemplate>()
    private var selected: File? = null
    @Volatile private var generation = 0
    private var busy = false
    @Volatile private var dead = false
    private val ink = Color.rgb(16,38,33)
    private var crop = NormalizedRoi.FULL
    private var roi = NormalizedRoi.FULL
    private fun dp(n:Int) = (n*resources.displayMetrics.density+.5f).toInt()
    private fun line(s: String, size: Float = 15f) = TextView(this).apply {
        text=s; textSize=size; setTextColor(ink); setPadding(dp(4),dp(7),dp(4),dp(7))
    }
    private fun field(hintText: String, initial: String) = EditText(this).apply {
        hint=hintText; setText(initial); setSingleLine(); setTextColor(ink)
    }
    private fun button(label: String, primary: Boolean = false, destructive: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        minimumWidth = 0
        minWidth = 0
        minHeight = dp(48)
        setTextColor(when {
            destructive -> Color.rgb(143, 37, 31)
            primary -> Color.WHITE
            else -> ink
        })
        backgroundTintList = ColorStateList.valueOf(when {
            destructive -> Color.rgb(255, 229, 224)
            primary -> Color.rgb(30, 121, 83)
            else -> Color.rgb(216, 238, 226)
        })
        setOnClickListener { click() }
    }
    private fun toast(s:String) = Toast.makeText(this,s,Toast.LENGTH_SHORT).show()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store=CaptureStore(this)
        val root = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(12),dp(12),dp(12),dp(24)); setBackgroundColor(0xfff1f6f2.toInt()) }
        val scroller = ScrollView(this).apply {
            fitsSystemWindows = true
            isFillViewport = true
            addView(root)
        }
        setContentView(scroller)
        root.addView(line("Screen Capture Studio",23f))
        root.addView(line("แคปปกติจะซ่อน W และกรอบเพื่อใช้ตรวจภาพ แคป Debug จะเก็บทั้งสองอย่างไว้ดูตำแหน่ง ภาพทั้งหมดเก็บในเครื่อง"))
        val actions = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        fun actionSize() = LinearLayout.LayoutParams(0, -2, 1f)
        actions.addView(button("กลับ") { finish() }, actionSize())
        actions.addView(button("แคปหน้าจอ", primary = true) {
            // Return to the prior screen after consent; the W overlay is the
            // recommended entrypoint for capturing a different application.
            if (!ScreenCaptureService.requestShot(this)) startActivity(Intent(this,CaptureConsentActivity::class.java))
            finish()
        }, actionSize())
        actions.addView(button("รีเฟรช") { loadGallery() }, actionSize())
        root.addView(actions)
        root.addView(button("หยุดสิทธิ์แคปภาพ") { ScreenCaptureService.stopSession(this) })
        status=line(CaptureStore.status(this))
        root.addView(status)
        gallery=Spinner(this)
        root.addView(line("คลังภาพที่อนุญาต"))
        root.addView(gallery)
        root.addView(button("สอน AI • ให้ทายก่อน",primary=true) {
            val i=Intent(this,AIReviewActivity::class.java)
            selected?.takeIf{CaptureMode.analysisEligible(it.name)}?.let { i.putExtra("capture",it.name) }
            startActivity(i)
        })
        root.addView(line("ด้านล่างเป็นเทมเพลตเก่า แยกจากความจำ AI"))
        gallery.onItemSelectedListener=object: android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent:android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent:android.widget.AdapterView<*>?,v:View?,position:Int,id:Long) { selectCapture(files.getOrNull(position)) }
        }
        preview=CapturePreview(this) { bounds, search ->
            if(search) roi=bounds else crop=bounds
            status.text=if(search) "ตั้งพื้นที่ค้นหาแล้ว" else "เลือกกรอบวัตถุแล้ว"
        }
        root.addView(preview,LinearLayout.LayoutParams(-1,dp(270)))
        root.addView(line("ลากกรอบวัตถุ / ใช้สองนิ้วซูม · กรอบส้ม = วัตถุ, ฟ้า = พื้นที่ค้นหา, เขียว = ผลทดสอบ"))
        val tools = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        tools.addView(button("เลือกวัตถุ") { preview.searchMode=false; status.text="ลากกรอบวัตถุ" },LinearLayout.LayoutParams(0,-2,1f))
        tools.addView(button("พื้นที่ค้นหา") { preview.searchMode=true; status.text="ลากกรอบพื้นที่ค้นหา" },LinearLayout.LayoutParams(0,-2,1f))
        tools.addView(button("รีเซ็ต") {
            crop=NormalizedRoi.FULL;roi=NormalizedRoi.FULL;preview.resetSelection()
        },LinearLayout.LayoutParams(0,-2,1f))
        root.addView(tools)
        root.addView(button("ลบภาพต้นฉบับที่เลือก", destructive = true) {
            val file=selected ?: return@button
            if(busy) return@button
            AlertDialog.Builder(this).setTitle("ลบภาพนี้?")
                .setMessage("ตัวอย่างวัตถุที่บันทึกไว้แยกกันแล้วจะไม่ถูกลบ")
                .setNegativeButton("ยกเลิก",null).setPositiveButton("ลบ") { _,_ ->
                    store.deleteCapture(file); loadGallery()
                }.show()
        })
        profile=field("ชื่อโปรไฟล์","Hay Day");name=field("ชื่อวัตถุ","");threshold=field("ความมั่นใจ 50–100%","95")
        threshold.inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        root.addView(line("โปรไฟล์"));root.addView(profile)
        root.addView(line("วัตถุ (ชื่อและโปรไฟล์เดิม = เพิ่มตัวอย่าง)"));root.addView(name)
        root.addView(line("ความมั่นใจขั้นต่ำ (%)"));root.addView(threshold)
        root.addView(button("บันทึกตัวอย่างวัตถุ", primary = true) {
            val file=selected ?: return@button toast("กรุณาเลือกภาพ")
            if(CaptureMode.isDebugFilename(file.name)) return@button toast("กรุณาเลือกภาพปกติ ไม่ใช่ Debug")
            val n=name.text.toString().trim();val p=profile.text.toString().trim();val th=threshold.text.toString().toDoubleOrNull()?.div(100)
            if(n.isBlank() || p.isBlank() || th == null || th !in .5..1.0) return@button toast("ตรวจชื่อ โปรไฟล์ และค่า 50–100%")
            val c=crop; val r=roi
            runJob("กำลังบันทึกตัวอย่าง…",{ store.saveTemplate(file,n,p,c,r,th) }) { result ->
                loadTemplates(result.id);status.text="บันทึก ${result.name} (${result.variants.size} ภาพ)"
            }
        })
        templates=Spinner(this)
        root.addView(line("คลังวัตถุในโปรไฟล์"));root.addView(templates)
        root.addView(button("ทดสอบตรวจจับในภาพที่เลือก", primary = true) {
            val file=selected ?: return@button toast("กรุณาเลือกภาพ")
            if(CaptureMode.isDebugFilename(file.name)) return@button toast("กรุณาเลือกภาพปกติ ไม่ใช่ Debug")
            val obj=objects.getOrNull(templates.selectedItemPosition) ?: return@button toast("กรุณาเลือกวัตถุ")
            val g=generation
            runJob("ทดสอบ Template Matching…",{ store.match(obj.id,file) }) { result ->
                if(g != generation) return@runJob
                preview.matchBounds=result?.takeIf { it.found }?.bounds
                status.text=when {
                    result == null -> "ไม่สามารถประเมินภาพได้ (UNKNOWN)"
                    result.found -> "พบ ${obj.name}: ${"%.1f".format(result.score*100)}%"
                    else -> "ไม่มั่นใจ: ${"%.1f".format(result.score*100)}% (UNKNOWN)"
                }
            }
        })
        root.addView(button("ลบวัตถุ/ตัวอย่างที่เลือก", destructive = true) {
            if(busy) return@button
            val obj=objects.getOrNull(templates.selectedItemPosition) ?: return@button
            AlertDialog.Builder(this).setTitle("ลบ ${obj.name}?").setMessage("ลบตัวอย่างทุกภาพของวัตถุ")
                .setNegativeButton("ยกเลิก",null).setPositiveButton("ลบ") { _,_ ->
                    store.deleteTemplate(obj.id); loadTemplates()
                }.show()
        })
        loadGallery()
        loadTemplates()
    }
    private fun loadGallery() {
        if(busy) return
        val old=selected
        files=store.captureFiles(includeDebug=true)
        gallery.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,
            files.map { (if(CaptureMode.isDebugFilename(it.name)) "DEBUG · " else "") +
                DateFormat.getDateTimeInstance().format(Date(it.lastModified())) })
        if(files.isEmpty()) selectCapture(null)
        else gallery.setSelection(files.indexOf(old).coerceAtLeast(0))
        status.text=CaptureStore.status(this)
    }
    private fun loadTemplates(id:String?=null) {
        objects=runCatching { store.templates() }.getOrElse { toast("ข้อมูลคลังวัตถุอ่านไม่ได้"); emptyList() }
        templates.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,
            objects.map { "${it.profile} • ${it.name} (${it.variants.size})" })
        if(id != null) templates.setSelection(objects.indexOfFirst { it.id == id }.coerceAtLeast(0))
    }
    private fun selectCapture(file:File?) {
        selected=file; generation++
        crop=NormalizedRoi.FULL;roi=NormalizedRoi.FULL
        preview.resetSelection()
        preview.replaceBitmap(null)
        if(file == null) return
        if(CaptureMode.isDebugFilename(file.name)) status.text="DEBUG · ตรวจ UI/กรอบเท่านั้น ไม่ใช้สร้างเทมเพลตหรือวิเคราะห์"
        val expected=generation
        worker.execute {
            if (dead || expected != generation) return@execute
            val image=runCatching { store.decodeCapture(file,1280) }.getOrNull()
            runOnUiThread {
                if(dead || expected != generation) image?.recycle()
                else {
                    preview.replaceBitmap(image)
                    if (image == null) status.text="อ่านภาพไม่ได้ อาจถูกลบหรือไฟล์เสีย"
                }
            }
        }
    }
    private fun <T> runJob(message:String, job:()->T, onDone:(T)->Unit) {
        if(busy) return
        busy=true;status.text=message
        worker.execute {
            val result=runCatching(job)
            runOnUiThread {
                busy=false
                if(!dead) result.onSuccess(onDone).onFailure { status.text=it.message ?: "งานไม่สำเร็จ" }
            }
        }
    }
    override fun onDestroy() {
        dead=true
        if(::preview.isInitialized) preview.replaceBitmap(null)
        worker.shutdown()
        super.onDestroy()
    }
}

private class CapturePreview(context: android.content.Context,
                             private val onSelect:(NormalizedRoi,Boolean)->Unit) : View(context) {
    private var bitmap: Bitmap?=null
    private val p=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var zoom=1f
    private var panX=0f
    private var panY=0f
    private var crop=NormalizedRoi.FULL
    private var roi=NormalizedRoi.FULL
    private var startX=0f
    private var startY=0f
    private var dragging=false
    private var multiTouch=false
    var searchMode=false
    var matchBounds:NormalizedRoi?=null
        set(value) { field=value; invalidate() }
    private val detector=ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { multiTouch=true;dragging=false;return true }
        override fun onScale(d:ScaleGestureDetector): Boolean {
            val before=pictureRect()
            val px=((d.focusX-before.left)/before.width()).coerceIn(0f,1f)
            val py=((d.focusY-before.top)/before.height()).coerceIn(0f,1f)
            zoom=(zoom*d.scaleFactor).coerceIn(1f,4f)
            val after=pictureRect()
            panX+=d.focusX-(after.left+px*after.width())
            panY+=d.focusY-(after.top+py*after.height())
            val clamp=pictureRect()
            panX=panX.coerceIn(-max(0f,(clamp.width()-width)/2),max(0f,(clamp.width()-width)/2))
            panY=panY.coerceIn(-max(0f,(clamp.height()-height)/2),max(0f,(clamp.height()-height)/2))
            invalidate();return true
        }
    })
    fun replaceBitmap(b:Bitmap?) {
        bitmap?.takeIf { it !== b }?.recycle()
        bitmap=b;zoom=1f;panX=0f;panY=0f;invalidate()
    }
    fun resetSelection() { crop=NormalizedRoi.FULL;roi=NormalizedRoi.FULL;matchBounds=null;zoom=1f;panX=0f;panY=0f;invalidate() }
    private fun pictureRect():RectF {
        val b=bitmap ?: return RectF(0f,0f,width.toFloat().coerceAtLeast(1f),height.toFloat().coerceAtLeast(1f))
        val scale=min(width.toFloat()/b.width,height.toFloat()/b.height)*zoom
        val w=b.width*scale;val h=b.height*scale
        val x=(width-w)/2+panX;val y=(height-h)/2+panY
        return RectF(x,y,x+w,y+h)
    }
    private fun outline(c:Canvas, r:RectF, bounds:NormalizedRoi, color:Int) {
        p.color=color;p.style=Paint.Style.STROKE;p.strokeWidth=3f
        c.drawRect(r.left+(bounds.left*r.width()).toFloat(), r.top+(bounds.top*r.height()).toFloat(),
            r.left+(bounds.right*r.width()).toFloat(),r.top+(bounds.bottom*r.height()).toFloat(),p)
        p.style=Paint.Style.FILL
    }
    override fun onDraw(c:Canvas) {
        c.drawColor(0xff142520.toInt())
        val b=bitmap ?: return
        val r=pictureRect()
        c.drawBitmap(b,null,r,p)
        outline(c,r,crop,0xffffa52b.toInt());outline(c,r,roi,0xff54b4ff.toInt())
        matchBounds?.let { outline(c,r,it,0xff40ff84.toInt()) }
    }
    private fun normalized(x:Float,y:Float):Pair<Double,Double> {
        val r=pictureRect()
        return ((x-r.left)/r.width()).coerceIn(0f,1f).toDouble() to
            ((y-r.top)/r.height()).coerceIn(0f,1f).toDouble()
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(bitmap == null) return false
        parent.requestDisallowInterceptTouchEvent(true)
        detector.onTouchEvent(event)
        if(event.pointerCount>1) { multiTouch=true; dragging=false;return true }
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { multiTouch=false;dragging=true;startX=event.x;startY=event.y }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if(dragging && !multiTouch) {
                    val a=normalized(startX,startY);val b=normalized(event.x,event.y)
                    val bounds=NormalizedRoi(min(a.first,b.first),min(a.second,b.second),max(a.first,b.first),max(a.second,b.second))
                    if(bounds.valid()) {
                        if(searchMode) roi=bounds else crop=bounds
                        if(event.actionMasked==MotionEvent.ACTION_UP) onSelect(bounds,searchMode)
                        invalidate()
                    }
                }
                if(event.actionMasked==MotionEvent.ACTION_UP) { dragging=false;parent.requestDisallowInterceptTouchEvent(false);performClick() }
            }
            MotionEvent.ACTION_CANCEL -> { dragging=false;multiTouch=false;parent.requestDisallowInterceptTouchEvent(false) }
        }
        return true
    }
    override fun performClick():Boolean { super.performClick();return true }
}
