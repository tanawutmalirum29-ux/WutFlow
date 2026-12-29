package com.wutflow.app

import com.wutflow.app.WutStyle.actionStyle
import com.wutflow.app.WutStyle.toolbar

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Deliberate image review, not a live gesture or farm-action authorizer. */
class AIReviewActivity : Activity() {
    private val worker=Executors.newSingleThreadExecutor()
    private lateinit var body:LinearLayout
    private lateinit var root:LinearLayout
    private lateinit var imageColumn:LinearLayout
    private lateinit var holder:LinearLayout
    private lateinit var gallery:Spinner
    private lateinit var status:TextView
    private lateinit var syncStatus:TextView
    private lateinit var yes:Button
    private lateinit var correct:Button
    private lateinit var discard:Button
    private lateinit var change:Button
    private lateinit var erase:Button
    private var frame:HarvestFrame?=null
    private var image:VisionCropView?=null
    private var files=emptyList<File>()
    private var selectedFile:File?=null
    private var suggestions=emptyList<ScanMatch>()
    private var guess:Identity?=null
    private var reviewed=0
    private var syncBusy=false
    private var busy=false
    private var generation=0
    private var dead=false
    private var initialFile:String?=null
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    private fun row()=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
    private fun text(value:String,size:Float=14f)=TextView(this).apply { text=value;textSize=size;setTextColor(WutStyle.ink);setPadding(dp(6),dp(4),dp(6),dp(4)) }
    private fun btn(value:String,task:()->Unit) = Button(this).apply {
        text = value
        textSize = 13f
        actionStyle()
        setOnClickListener { task() }
    }
    private fun addRow(vararg buttons:Button) {
        body.addView(row().apply {
            buttons.forEach { addView(it,LinearLayout.LayoutParams(0,-2,1f).apply {
                setMargins(dp(2),dp(3),dp(2),dp(3))
            }) }
        })
    }
    private fun openLiveMenu() {
        if (!FloatingOverlayService.hasPermission(this)) {
            status.setText(R.string.live_overlay_permission)
            runCatching { startActivity(FloatingOverlayService.permissionIntent(this)) }
            return
        }
        val debug = getSharedPreferences("MainActivity",MODE_PRIVATE).getBoolean(FloatingOverlayService.DEBUG_MODE,false)
        if (!FloatingOverlayService.start(this,debug,liveMenu = true)) {
            status.setText(R.string.live_overlay_error)
            return
        }
        status.setText(R.string.live_overlay_instructions)
        if (!debug) packageManager.getLaunchIntentForPackage(HarvestAccess.GAME)?.let { game ->
            runCatching { startActivity(game) }
        }
    }

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        initialFile=intent.getStringExtra("capture")
        body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(8),dp(5),dp(8),dp(6));setBackgroundColor(WutStyle.canvas);fitsSystemWindows=true}
        root=LinearLayout(this).apply {fitsSystemWindows=true;setBackgroundColor(WutStyle.canvas)}
        imageColumn=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        setContentView(root)
        body.addView(toolbar("สอน AI • ตรวจแล้วก่อนบันทึก", "กลับ"))
        addRow(btn("เปิด W สอนสด",::openLiveMenu).actionStyle(primary = true),
            btn("เลือกภาพในเครื่อง"){pick()},btn("ความจำ AI"){startActivity(Intent(this,VisionMemoryActivity::class.java))})
        gallery=Spinner(this)
        imageColumn.addView(gallery)
        gallery.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent:android.widget.AdapterView<*>?)=Unit
            override fun onItemSelected(parent:android.widget.AdapterView<*>?,v:View?,position:Int,id:Long) { files.getOrNull(position-1)?.let { if(it!=selectedFile)load(it) } }
        }
        holder=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(WutStyle.ink)}
        imageColumn.addView(holder,LinearLayout.LayoutParams(-1,0,1f))
        status=text("เลือกภาพปกติจากคลัง หรือเลือกภาพจากเครื่อง")
        body.addView(status)
        yes=btn("✓ ถูกต้อง • บันทึก"){guess?.let { save(it) }}
        correct=btn("แก้ชื่อ / สอนใหม่"){chooseLabel()}
        discard=btn("× ไม่ใช่ / ลบทิ้ง"){discard()}
        yes.actionStyle(primary = true)
        discard.actionStyle(danger = true)
        addRow(yes,correct,discard)
        change=btn("สแกนภาพใหม่"){frame?.let{scan(it)}}
        erase=btn("ลบภาพต้นฉบับ"){eraseImage()}
        erase.actionStyle(danger = true)
        addRow(change,erase,btn("แคปใหม่"){if(!ScreenCaptureService.requestShot(this))startActivity(Intent(this,CaptureConsentActivity::class.java));finish()})
        syncStatus=text("คลังกลาง: เก็บในเครื่อง")
        body.addView(syncStatus)
        addRow(btn("ตั้งค่าการส่งความรู้"){configure()},btn("ซิงก์ที่ค้าง"){sync()})
        arrange();refreshGallery();refreshSync();controls()
    }
    private fun arrange(){
        (body.parent as? android.view.ViewGroup)?.removeView(body)
        root.removeAllViews()
        val landscape=resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
        root.orientation=if(landscape)LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if(landscape){
            root.addView(imageColumn,LinearLayout.LayoutParams(0,-1,1.35f))
            val scroll=android.widget.ScrollView(this).apply{isFillViewport=true;addView(body)}
            root.addView(scroll,LinearLayout.LayoutParams(0,-1,1f))
        } else {
            root.addView(imageColumn,LinearLayout.LayoutParams(-1,0,1f))
            val controls = android.widget.ScrollView(this).apply { addView(body) }
            // Keep the image reachable even with large system font sizes.
            root.addView(controls, LinearLayout.LayoutParams(-1, 0, 1.25f))
        }
    }
    override fun onConfigurationChanged(newConfig:android.content.res.Configuration){
        super.onConfigurationChanged(newConfig)
        (body.parent as? android.view.ViewGroup)?.removeView(body)
        arrange()
    }
    override fun onResume(){ super.onResume();if(::syncStatus.isInitialized){refreshSync();if(ReviewInbox(this).enabled())sync()} }
    private fun controls(){
        val box=image?.box();val valid=box!=null && box.width>=12 && box.height>=12
        yes.isEnabled=!busy && valid && guess!=null;correct.isEnabled=!busy && valid;discard.isEnabled=!busy && valid
        change.isEnabled=!busy && frame!=null;erase.isEnabled=!busy && selectedFile!=null;gallery.isEnabled=!busy
        image?.isEnabled=!busy
    }
    private fun refreshGallery(){
        files=CaptureStore(this).captureFiles()
        gallery.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,listOf("เลือกภาพจากคลัง")+files.map{DateFormat.getDateTimeInstance().format(Date(it.lastModified()))})
        val target=files.indexOfFirst { it.name==initialFile }.takeIf { it>=0 } ?: files.indexOf(selectedFile).takeIf{it>=0} ?: (if(files.isNotEmpty()) 0 else -1)
        initialFile=null
        gallery.setSelection(target+1)
        if(target>=0 && files[target]!=selectedFile)load(files[target])
    }
    private fun load(file:File){
        if(busy)return
        selectedFile=file
        image?.release();image=null;holder.removeAllViews();frame=null;guess=null
        val id=++generation;busy=true;status.text="กำลังเปิดภาพ…";controls()
        worker.execute {
            val result=runCatching { require(CaptureMode.analysisEligible(file.name));file.inputStream().use(::readObject) }
            runOnUiThread { if(dead || id!=generation)return@runOnUiThread;busy=false;result.onSuccess(::showImage).onFailure{status.text="อ่านภาพไม่ได้";controls()} }
        }
    }
    private fun pick(){if(busy)return;startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*").putExtra(Intent.EXTRA_LOCAL_ONLY,true),42)}
    @Deprecated("document result") override fun onActivityResult(request:Int,result:Int,data:Intent?){
        super.onActivityResult(request,result,data)
        val uri=data?.data ?: return
        if(request!=42 || result!=RESULT_OK || uri.scheme!="content" || busy)return
        selectedFile=null;gallery.setSelection(0);image?.release();image=null;holder.removeAllViews();frame=null;guess=null;val id=++generation;busy=true;controls();status.text="กำลังเปิดภาพ…"
        worker.execute {
            val read=runCatching{requireNotNull(contentResolver.openInputStream(uri)).use(::readObject)}
            runOnUiThread{if(dead || id!=generation)return@runOnUiThread;busy=false;read.onSuccess(::showImage).onFailure{status.text="อ่านภาพไม่ได้";controls()}}
        }
    }
    private fun showImage(value:HarvestFrame){
        image?.release();holder.removeAllViews();frame=value;reviewed=0;guess=null
        image=VisionCropView(this,value).apply {changed={box->if(box!=null && box.width>=12 && box.height>=12)predict(box) else {guess=null;controls()}};contentDescription="ภาพและกรอบ AI"}
        holder.addView(image,LinearLayout.LayoutParams(-1,-1));scan(value)
    }
    private fun scan(value:HarvestFrame){
        if(busy)return;busy=true;guess=null;image?.clear();suggestions=emptyList();image?.reviewMatches=emptyList();reviewed=0;controls();status.text="AI กำลังทายวัตถุทั้งภาพ…"
        val id=++generation
        VisionBrain.task(this,{_,_->ReviewImageScan.scan(value)}){ result->runOnUiThread {
            if(dead || id!=generation)return@runOnUiThread
            busy=false;result.onSuccess { suggestions=it;image?.reviewMatches=it;status.text="AI เสนอ ${it.size} กรอบ • แตะกรอบหรือวาดกรอบเพิ่ม แล้วตรวจชื่อ" }
                .onFailure { status.text="AI อ่านภาพไม่สำเร็จ • ลากกรอบเพื่อทดสอบได้" }
            controls();refreshSync();sync()
        }}
    }
    private fun predict(box:CropRegion){
        if(busy)return
        val f=frame ?: return;val crop=runCatching { ReviewImageScan.crop(f,box) }.getOrNull() ?: return
        busy=true;guess=null;controls();status.text="AI กำลังทายกรอบที่เลือก…";val id=++generation
        VisionBrain.task(this,{_,state->ReviewImageScan.guess(crop,state)}){ result->runOnUiThread{
            if(dead || id!=generation)return@runOnUiThread
            busy=false;result.onSuccess{n->guess=(n.best ?: n.choices.firstOrNull()?.label)?.let(TeachingLabels::normalize)
                val top=n.choices.firstOrNull();status.text=if(top==null)"AI ยังไม่รู้จัก • บอกชื่อที่ถูกต้องได้" else
                    "${if(n.best==null)"AI ไม่แน่ใจ" else "AI ทาย"}: ${top.label.name(true)} · ${String.format(Locale.US,"%.3f",top.cosine)}\nตรวจชื่อและกรอบก่อนยืนยัน"
            }.onFailure{status.text="ทายไม่สำเร็จ • เลือกชื่อเองได้"};controls()
        }}
    }
    private fun chooseLabel(){
        if(busy || image?.box()==null)return
        val labels=TeachingLabels.options((VisionBrain.state?.reviewIndex?.samples.orEmpty().map{it.label}+ReviewImageScan.ovenCorrections).sortedBy{it.name(true)},listOfNotNull(guess))
        val options=labels.map{TeachingLabels.optionName(it,true)}.toMutableList().apply{add("+ ชื่อใหม่ (เฉพาะที่รู้จริง)")}
        AlertDialog.Builder(this).setTitle("เลือกชื่อที่ถูกต้อง").setItems(options.toTypedArray()){_,i->
            if(i<labels.size) {
                val label=labels[i]
                if(TeachingLabels.hasContext(label)) AlertDialog.Builder(this).setTitle(TeachingLabels.canonicalName(label,true))
                    .setItems(arrayOf("ผลโตในแปลง","ไอคอนสินค้า")){_,which -> save(TeachingLabels.context(label,which==1))}
                    .setNegativeButton("ยกเลิก",null).show()
                else save(label)
            } else {
                val input=EditText(this).apply{hint="ชื่อวัตถุ";setSingleLine()}
                AlertDialog.Builder(this).setTitle("สอนชื่อใหม่").setView(input).setNegativeButton("ยกเลิก",null).setPositiveButton("ยืนยัน"){_,_->
                    runCatching{ReviewImageScan.custom(input.text.toString())}.onSuccess(::save).onFailure{status.text="กรุณาใส่ชื่อที่ถูกต้อง (1–70 ตัวอักษร)"}
                }.show()
            }
        }.setNegativeButton("ยกเลิก",null).show()
    }
    private fun save(label:Identity){
        if(busy)return;val f=frame ?: return;val box=image?.box() ?: return
        // A crop of a single object, never the complete source screenshot.
        if(box.width.toLong()*box.height>=f.w.toLong()*f.h*.85){status.text="กรอบใหญ่เกินไป • เลือกเฉพาะวัตถุ ไม่ส่งทั้งหน้าจอ";return}
        val crop=runCatching{ReviewImageScan.forStorage(ReviewImageScan.crop(f,box))}.getOrNull() ?: run { status.text="กรอบไม่เหมาะกับการบันทึก • เลือกวัตถุใหม่"; return }
        busy=true;controls();status.text="กำลังบันทึกตัวอย่างที่ยืนยัน…";val id=++generation
        VisionBrain.task(this,{app,state->
            FarmStore(app).use{VisionStore(it).teachPhoto(app.filesDir,crop,label,state.release,reviewed=true)}
            VisionBrain.load(app)
        }){result->runOnUiThread{
            if(dead || id!=generation)return@runOnUiThread
            busy=false;result.onSuccess{reviewed++;remove(box);status.text="บันทึก ${label.name(true)} แล้ว • ยืนยันรูปอื่นต่อได้ ($reviewed)";sync()}
                .onFailure{status.text="ภาพซ้ำ ไม่ชัด หรือบันทึกไม่ได้ • ยังไม่เพิ่มความรู้"};controls();refreshSync()
        }}
    }
    private fun discard(){if(busy)return;image?.box()?.let{remove(it);status.text="ทิ้งกรอบนี้แล้ว • ไม่บันทึกและไม่ส่งคลัง"};controls()}
    private fun remove(box:CropRegion){
        val b=ScanBox(box.x,box.y,box.width,box.height)
        suggestions=suggestions.filterNot{it.box.sameObject(b)};image?.reviewMatches=suggestions;image?.clear();guess=null
    }
    private fun eraseImage(){val file=selectedFile ?: return;if(busy)return
        AlertDialog.Builder(this).setTitle("ลบภาพต้นฉบับนี้?").setMessage("ตัวอย่างที่ยืนยันไว้แล้วจะยังอยู่").setNegativeButton("ยกเลิก",null).setPositiveButton("ลบ"){_,_->
            CaptureStore(this).deleteCapture(file);selectedFile=null;image?.release();image=null;holder.removeAllViews();frame=null;guess=null;suggestions=emptyList();refreshGallery();controls()
        }.show()
    }
    private fun refreshSync(){
        val inbox=ReviewInbox(this);val rows=VisionBrain.state?.personal.orEmpty();val(a,b)=inbox.count(rows)
        syncStatus.text=if(syncBusy)"คลังกลาง: กำลังส่ง…" else if(!inbox.enabled())"คลังกลาง: ปิดส่ง • เก็บในเครื่อง $a" else "คลังกลาง: รับเข้าคิว $b/$a • ค้าง ${a-b}"
    }
    private fun configure(){
        if(syncBusy)return
        val inbox=ReviewInbox(this)
        AlertDialog.Builder(this).setTitle("ส่งความรู้ที่ยืนยันให้คลังกลาง")
            .setMessage("ไม่ต้องมีบัญชี ไม่ต้องล็อกอิน และไม่ต้องใส่รหัส ส่งเฉพาะภาพตัด ชื่อ และเวกเตอร์ของตัวอย่างที่คุณยืนยันเองไปยังคลังส่วนตัวเพื่อให้ผู้ดูแลตรวจสอบ ไม่ส่งภาพเต็มจอหรือพิกัด การปิดส่งจะหยุดส่งครั้งถัดไป แต่ไม่ลบข้อมูลที่ส่งแล้ว")
            .setNegativeButton("ยกเลิก",null)
            .setNeutralButton("ปิดส่ง"){_,_->inbox.setEnabled(false);refreshSync()}
            .setPositiveButton("อนุญาตส่งและซิงก์"){_,_->inbox.setEnabled(true);refreshSync();sync()}.show()
    }
    private fun sync(){
        if(syncBusy)return
        val inbox=ReviewInbox(this);if(!inbox.enabled()){refreshSync();return}
        val state=VisionBrain.state ?: run {
            syncBusy=true;refreshSync();VisionBrain.task(this,{_,s->s}){r->runOnUiThread{if(!dead){syncBusy=false;if(r.isSuccess)sync() else syncStatus.text="อ่านความจำ AI ไม่สำเร็จ"}}};return
        };val rows=state.personal.filter{it.reviewedPhoto};val key=state.release.key;val version=state.release.version
        syncBusy=true;refreshSync()
        worker.execute{val result=runCatching{inbox.sync(rows,key,version)};runOnUiThread{if(dead)return@runOnUiThread;syncBusy=false;refreshSync();result.onFailure{syncStatus.text="คลังกลาง: ส่งไม่สำเร็จ • ยังอยู่ในเครื่อง กดซิงก์ใหม่"};if(result.getOrDefault(0)>0 && inbox.count(VisionBrain.state?.personal.orEmpty()).let{it.first>it.second})sync()}}
    }
    override fun onDestroy(){dead=true;generation++;image?.release();image=null;worker.shutdown();super.onDestroy()}
}
