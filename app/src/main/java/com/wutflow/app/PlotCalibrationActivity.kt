package com.wutflow.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** User-authored static reference calibration. All playback is a painted path
 * on this Activity's canvas. Never dispatches Android gestures or touches another app.
 */
class PlotCalibrationActivity : Activity(){
    private val green=Color.rgb(30,121,83)
    private val ink=Color.rgb(16,38,33)
    private val cream=Color.rgb(241,246,242)
    private val pale=Color.rgb(216,238,226)
    private val subtle=Color.rgb(78,106,94)
    private val white=Color.WHITE
    private val worker=Executors.newSingleThreadExecutor()
    private val handler=Handler(Looper.getMainLooper())
    private lateinit var captures:CaptureStore
    private lateinit var storage:CalibrationStore
    private var book=CalibrationBook()
    private var viewportId:String?=null
    private var groupId:String?=null
    private var bitmap:Bitmap?=null
    private var bitmapId:String?=null
    private var loadToken=0
    private var selecting=false
    private var thai=true
    private var mode=CalibrationCanvas.Mode.QUAD
    private var status=""
    private var statusView:TextView?=null
    private var canvasView:CalibrationCanvas?=null
    private var scroll:ScrollView?=null
    private var playback=false
    private var playbackStart=0L
    private var playbackGeneration=0

    private fun tr(th:String,en:String)=if(thai)th else en
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    override fun onCreate(saved:Bundle?){
        super.onCreate(saved)
        thai=intent.getBooleanExtra("thai",true)
        captures=CaptureStore(applicationContext);storage=CalibrationStore(applicationContext)
        viewportId=saved?.getString("viewport");groupId=saved?.getString("group")
        if(viewportId==null)viewportId=intent.getStringExtra("viewportId")
        if(groupId==null)groupId=intent.getStringExtra("groupId")
        reloadBook()
        render(false)
    }
    override fun onResume(){
        super.onResume()
        // Pick up groups measured by the live overlay while this editor was away.
        if(!selecting){reloadBook();render();loadReference()}
    }
    override fun onPause(){stopPlayback(false);super.onPause()}
    override fun onSaveInstanceState(out:Bundle){
        out.putString("viewport",viewportId);out.putString("group",groupId);super.onSaveInstanceState(out)
    }
    override fun onDestroy(){
        loadToken++;playbackGeneration++;handler.removeCallbacksAndMessages(null);worker.shutdownNow()
        bitmap?.recycle();bitmap=null;super.onDestroy()
    }
    private fun view()=book.viewports.firstOrNull{it.id==viewportId}
    private fun group()=view()?.groups?.firstOrNull{it.id==groupId}
    private fun reloadBook(){
        runCatching{storage.load()}.onSuccess{book=it;normalizeSelection()}
            .onFailure{status=tr("โหลดข้อมูลสอบเทียบไม่สำเร็จ — ไม่เขียนทับข้อมูลเดิม","Unable to load calibration; original data untouched")}
    }
    private fun normalizeSelection(){
        if(view()==null)viewportId=book.viewports.firstOrNull()?.id
        if(group()==null)groupId=view()?.groups?.firstOrNull()?.id
    }
    private fun mutate(change:(CalibrationBook)->CalibrationBook):Boolean{
        if(playback)stopPlayback(false)
        return runCatching{storage.update(change)}.fold({
            book=it;normalizeSelection();notice(tr("บันทึกในเครื่องแล้ว","Saved locally"));true
        },{
            notice(tr("บันทึกไม่สำเร็จ: ข้อมูลหรือขีดจำกัดไม่ถูกต้อง","Save rejected: invalid data or capacity limit"))
            Toast.makeText(this,status,Toast.LENGTH_LONG).show();false
        })
    }
    private fun editView(id:String,transform:(CalibrationViewport)->CalibrationViewport):Boolean{
        val ok=mutate{b->b.copy(viewports=b.viewports.map{v->if(v.id==id)transform(v)else v})}
        render();return ok
    }
    private fun commitGroup(g:CalibrationGroup){
        val v=view()?:return
        editView(v.id){it.copy(groups=it.groups.map{old->if(old.id==g.id)g else old})}
    }
    private fun notice(s:String){status=s;statusView?.text=s}
    private fun shape(c:Int,r:Int=12)=GradientDrawable().apply{setColor(c);cornerRadius=dp(r).toFloat()}
    private fun col()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun label(s:String,size:Float=14f,c:Int=ink,bold:Boolean=false)=TextView(this).apply{
        text=s;textSize=size;setTextColor(c);if(bold)setTypeface(typeface,Typeface.BOLD);setLineSpacing(dp(2).toFloat(),1f)
    }
    private fun LinearLayout.block(v:View,gap:Int=6){addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(gap)})}
    private fun LinearLayout.cell(v:View,last:Boolean=false,weight:Float=1f){addView(v,LinearLayout.LayoutParams(0,-2,weight).apply{if(!last)marginEnd=dp(5)})}
    private fun button(s:String,primary:Boolean=false,enabled:Boolean=true,action:()->Unit)=Button(this).apply{
        text=s;isAllCaps=false;minHeight=dp(48);minimumHeight=dp(48);minWidth=0;minimumWidth=0;textSize=12f
        setPadding(dp(6),dp(8),dp(6),dp(8));background=shape(if(primary)green else pale,8)
        setTextColor(if(primary)white else ink);isEnabled=enabled;alpha=if(enabled)1f else .4f;setOnClickListener{action()}
    }
    private fun controls(parent:LinearLayout,vararg v:View){val r=row();v.forEachIndexed{i,b->r.cell(b,i==v.lastIndex)};parent.block(r)}
    private fun card(p:LinearLayout,title:String,body:LinearLayout.()->Unit){
        val c=col().apply{background=shape(white);setPadding(dp(12),dp(12),dp(12),dp(12));block(label(title,17f,green,true));body()}
        p.block(c,10)
    }
    private fun render(keep:Boolean=true){
        val y=if(keep)scroll?.scrollY?:0 else 0
        val root=col().apply{
            setBackgroundColor(cream)
            setOnApplyWindowInsetsListener{v,i->
                if(Build.VERSION.SDK_INT>=30){val b=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout());v.setPadding(b.left,b.top,b.right,b.bottom)}
                else {@Suppress("DEPRECATION") v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)}
                i
            }
        }
        val header=col().apply{
            setPadding(dp(12),dp(10),dp(12),dp(10));setBackgroundColor(ink)
            block(label(tr("สอบเทียบแปลง","Plot calibration"),23f,white,true),3)
            block(label(tr("ภาพอ้างอิง · มุม 4 จุด · เส้นทางทดลองในแอป","Reference image · four corners · local path preview"),12f,white),3)
            block(button(tr("ย้อนกลับ","Back")){finish()},0)
        }
        root.block(header,0)
        val frame=ScrollView(this).apply{isFillViewport=true};scroll=frame
        val content=col().apply{setPadding(dp(10),dp(8),dp(10),dp(12))}
        viewportControls(content)
        val v=view();val g=group()
        canvasView=null
        if(v!=null){
            groupControls(content,v)
            if(g!=null)editor(content,v,g)
        }
        card(content,tr("สถานะ","Status")){
            statusView=label(status.ifBlank{tr("ข้อมูลพิกัดอยู่ในเครื่องเท่านั้น ไม่ส่งการแตะไปยังเกม","Coordinate data stays on-device; no game input")},13f,subtle);block(statusView!!,0)
        }
        frame.addView(content,android.widget.FrameLayout.LayoutParams(-1,-2));root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root);root.requestApplyInsets();frame.post{frame.scrollTo(0,y)}
    }
    private fun viewportControls(p:LinearLayout){
        card(p,tr("1 · มุมมองภาพอ้างอิง","1 · Reference viewports")){
            block(label(tr("ปรับซูม/เลื่อนในเกมด้วยตัวเอง แล้วจับภาพใหม่ต่อมุมมอง พิกัดเก็บตามขนาดภาพจริง ไม่ใช้ข้ามซูมหรือความละเอียดโดยอัตโนมัติ","Manually pan/zoom in the game, then save a separate capture for each viewport. Coordinates are never reused across zoom or resolution automatically."),13f,subtle))
            val v=view()
            if(v==null)block(label(tr("ยังไม่มีมุมมองที่บันทึก","No saved viewports")))
            else{
                val index=book.viewports.indexOfFirst{it.id==v.id}
                controls(this,button("‹",enabled=index>0&&!playback){chooseViewport(index-1)},
                    label((index+1).toString()+"/"+book.viewports.size+" · "+v.name,14f,green,true).apply{gravity=Gravity.CENTER},
                    button("›",enabled=index<book.viewports.lastIndex&&!playback){chooseViewport(index+1)})
                block(label("${v.width} × ${v.height} px · "+String.format(Locale.ROOT,"%.3f",v.width.toDouble()/v.height)+
                    " · "+(v.zoomNote.ifBlank{tr("ซูมไม่ระบุ","Zoom note not set")}),13f))
                block(label(v.referenceId?.let{if(bitmapId==it && bitmap!=null)tr("มีภาพอ้างอิง","Reference loaded")else tr("รอโหลดภาพหรือภาพหาย","Reference loading or missing")}
                    ?:tr("มุมมองวัดสด — ยังไม่ผูกภาพอ้างอิง","Live measurement — no reference attached"),13f,subtle))
                controls(this,button(tr("ชื่อ/ซูม","Rename/zoom"),enabled=!playback){viewportDetails(v)},
                    button(tr("ผูกภาพขนาดตรงกัน","Attach matching image"),enabled=!playback){pickImage(v)})
                controls(this,button(tr("เลื่อนลำดับขึ้น","Move earlier"),enabled=index>0&&!playback){moveViewport(index,-1)},
                    button(tr("เลื่อนลำดับลง","Move later"),enabled=index<book.viewports.lastIndex&&!playback){moveViewport(index,1)},
                    button(tr("ลบมุมมอง","Delete view"),enabled=!playback){deleteViewport(v)})
            }
            block(button(tr("+ ภาพ/มุมมองใหม่","New viewport from capture"),true,!playback&&!selecting){pickImage(null)})
            block(button(tr("เปิด Capture Studio","Open Capture Studio"),enabled=!playback&&!selecting){startActivity(Intent(this@PlotCalibrationActivity,CaptureStudioActivity::class.java))})
            block(button(tr("แชร์ / นำเข้าโปรไฟล์","Share / import profiles"),enabled=!playback&&!selecting){
                startActivity(Intent(this@PlotCalibrationActivity,ProfileTransferActivity::class.java).putExtra("thai",thai))
            },0)
        }
    }
    private fun chooseViewport(index:Int){
        stopPlayback(false);viewportId=book.viewports.getOrNull(index)?.id;groupId=null;normalizeSelection()
        mode=CalibrationCanvas.Mode.QUAD;render(false);loadReference()
    }
    private fun moveViewport(index:Int,delta:Int){
        if(mutate{b->val list=b.viewports.toMutableList();if(index in list.indices&&index+delta in list.indices){list.add(index+delta,list.removeAt(index))};b.copy(viewports=list)})render()
    }
    private fun viewportDetails(v:CalibrationViewport){
        val box=col().apply{setPadding(dp(16),dp(6),dp(16),dp(6))}
        val name=EditText(this).apply{setText(v.name);setSingleLine(true)}
        val zoom=EditText(this).apply{setText(v.zoomNote);hint=tr("เช่น ซูมออกสุด","e.g. maximum zoom out");setSingleLine(true)}
        box.block(label(tr("ชื่อมุมมอง","Viewport name")));box.block(name);box.block(label(tr("หมายเหตุซูม","Manual zoom note")));box.block(zoom)
        val dialog=AlertDialog.Builder(this).setTitle(tr("รายละเอียดมุมมอง","Viewport details")).setView(box)
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).create()
        dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val n=name.text.toString().trim();val z=zoom.text.toString().trim()
            if(n.isBlank()||n.length>64)name.error=tr("ชื่อ 1–64 ตัวอักษร","Name 1–64 characters")
            else if(z.length>80)zoom.error=tr("ไม่เกิน 80 ตัวอักษร","Maximum 80 characters")
            else{dialog.dismiss();editView(v.id){it.copy(name=n,zoomNote=z)}}
        }};dialog.show()
    }
    private fun deleteViewport(v:CalibrationViewport){
        AlertDialog.Builder(this).setTitle(tr("ลบมุมมองและกลุ่ม?","Delete viewport and groups?"))
            .setMessage(tr("ไฟล์ภาพจาก Capture Studio จะไม่ถูกลบ","Original capture will not be deleted"))
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->
                mutate{b->b.copy(viewports=b.viewports.filter{it.id!=v.id})};render();loadReference()
            }.show()
    }
    private fun pickImage(attach:CalibrationViewport?){
        if(selecting)return
        selecting=true;val token=++loadToken;render()
        worker.execute{
            val files=runCatching{captures.captureFiles()}.getOrElse{emptyList()}
            runOnUiThread{
                if(token!=loadToken||isDestroyed)return@runOnUiThread
                selecting=false;render()
                if(files.isEmpty()){notice(tr("ยังไม่มีภาพจาก Capture Studio","No saved Capture Studio images"));return@runOnUiThread}
                AlertDialog.Builder(this).setTitle(tr("เลือกภาพอ้างอิง","Choose reference PNG"))
                    .setItems(files.map{DateFormat.getDateTimeInstance().format(Date(it.lastModified()))+" · "+it.name.takeLast(12)}.toTypedArray()){_,i->
                        readChosen(files[i],attach)
                    }.show()
            }
        }
    }
    private data class Loaded(val image:Bitmap,val width:Int,val height:Int)
    private fun decode(file:File):Loaded?{
        val original=captures.decodeCapture(file)?:return null
        val width=original.width;val height=original.height
        val ratio=min(1.0,1280.0/maxOf(width,height))
        val small=if(ratio==1.0)original else Bitmap.createScaledBitmap(original,
            (width*ratio).roundToInt().coerceAtLeast(1),(height*ratio).roundToInt().coerceAtLeast(1),true)
        if(small!==original)original.recycle()
        return Loaded(small,width,height)
    }
    private fun readChosen(file:File,attach:CalibrationViewport?){
        val token=++loadToken;selecting=true;render()
        worker.execute{
            val loaded=runCatching{decode(file)}.getOrNull()
            runOnUiThread{
                if(token!=loadToken||isDestroyed){loaded?.image?.recycle();return@runOnUiThread}
                selecting=false
                if(loaded==null){render();notice(tr("โหลดภาพไม่ได้","Could not decode capture"));return@runOnUiThread}
                if(attach!=null&&(attach.width!=loaded.width||attach.height!=loaded.height)){
                    loaded.image.recycle();render()
                    notice(tr("ขนาดภาพไม่ตรงกับพิกัดเดิม กรุณาสร้างมุมมองใหม่ ห้ามปรับพิกัดอัตโนมัติ","Dimensions differ from the calibrated viewport. Create a new viewport; no automatic rescaling."))
                    return@runOnUiThread
                }
                val id=attach?.id?:UUID.randomUUID().toString()
                val ok=mutate{b->
                    if(attach==null)b.copy(viewports=b.viewports+CalibrationViewport(id,tr("มุมมอง ","Viewport ")+(b.viewports.size+1),
                        file.name,loaded.width,loaded.height))
                    else b.copy(viewports=b.viewports.map{v->if(v.id==id)v.copy(referenceId=file.name)else v})
                }
                if(ok){viewportId=id;normalizeSelection();replaceBitmap(loaded.image,file.name);mode=CalibrationCanvas.Mode.QUAD}
                else loaded.image.recycle()
                render(false)
            }
        }
    }
    private fun replaceBitmap(new:Bitmap?,id:String?){
        canvasView?.reference=null
        bitmap?.let{if(it!==new&&!it.isRecycled)it.recycle()};bitmap=new;bitmapId=id
    }
    private fun loadReference(){
        val v=view()
        if(v?.referenceId==null){replaceBitmap(null,null);return}
        if(bitmapId==v.referenceId&&bitmap!=null)return
        val token=++loadToken
        replaceBitmap(null,null);render()
        worker.execute{
            val file=captures.captureFiles().firstOrNull{it.name==v.referenceId}
            val loaded=file?.let{runCatching{decode(it)}.getOrNull()}
            runOnUiThread{
                if(token!=loadToken||isDestroyed){loaded?.image?.recycle();return@runOnUiThread}
                if(loaded!=null&&loaded.width==v.width&&loaded.height==v.height)replaceBitmap(loaded.image,v.referenceId)
                else{loaded?.image?.recycle();notice(tr("ไม่พบภาพอ้างอิงหรือขนาดเปลี่ยน — ไม่ปรับพิกัดอัตโนมัติ","Missing/mismatched reference; coordinates not automatically rescaled"))}
                render()
            }
        }
    }

    private fun groupControls(p:LinearLayout,v:CalibrationViewport){
        card(p,tr("2 · กลุ่มแปลง","2 · Plot groups")){
            val current=group();val index=v.groups.indexOfFirst{it.id==current?.id}
            if(current==null)block(label(tr("เริ่มจากแปลงเล็ก 1 แปลงก่อน","Start with a single small plot")))
            else{
                controls(this,button("‹",enabled=index>0&&!playback){chooseGroup(v,index-1)},
                    label((index+1).toString()+"/"+v.groups.size+" · "+current.name,14f,green,true).apply{gravity=Gravity.CENTER},
                    button("›",enabled=index<v.groups.lastIndex&&!playback){chooseGroup(v,index+1)})
                controls(this,button(tr("เปลี่ยนชื่อ","Rename"),enabled=!playback){renameGroup(current)},
                    button(tr("ขึ้นลำดับ","Move up"),enabled=index>0&&!playback){moveGroup(v,index,-1)},
                    button(tr("ลงลำดับ","Move down"),enabled=index<v.groups.lastIndex&&!playback){moveGroup(v,index,1)})
                block(button(tr("ลบกลุ่มนี้","Delete group"),enabled=!playback){
                    AlertDialog.Builder(this@PlotCalibrationActivity).setTitle(tr("ลบกลุ่มแปลง?","Delete plot group?"))
                        .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->
                            editView(v.id){it.copy(groups=it.groups.filter{g->g.id!=current.id})}
                        }.show()
                })
            }
            block(button(tr("+ เพิ่มกลุ่มแปลงเล็ก","Add small plot group"),true,!playback){
                val id=UUID.randomUUID().toString()
                val small=CalibrationQuad(listOf(CalibrationPoint(430_000,410_000),CalibrationPoint(570_000,410_000),
                    CalibrationPoint(570_000,590_000),CalibrationPoint(430_000,590_000)))
                if(mutate{b->b.copy(viewports=b.viewports.map{
                    if(it.id==v.id)it.copy(groups=it.groups+CalibrationGroup(id,tr("กลุ่ม ","Group ")+(it.groups.size+1),small,rows=1,columns=1))else it
                })}){groupId=id;mode=CalibrationCanvas.Mode.QUAD;render()}
            },0)
        }
    }
    private fun chooseGroup(v:CalibrationViewport,i:Int){
        groupId=v.groups.getOrNull(i)?.id;mode=CalibrationCanvas.Mode.QUAD;render()
    }
    private fun renameGroup(g:CalibrationGroup){
        val input=EditText(this).apply{setText(g.name);setSingleLine(true)}
        val dialog=AlertDialog.Builder(this).setTitle(tr("ชื่อกลุ่ม","Group name")).setView(input)
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).create()
        dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val s=input.text.toString().trim();if(s.isBlank()||s.length>64)input.error=tr("ชื่อ 1–64 ตัว","Name 1–64 characters")
            else{dialog.dismiss();commitGroup(g.copy(name=s))}
        }};dialog.show()
    }
    private fun moveGroup(v:CalibrationViewport,index:Int,delta:Int){
        editView(v.id){val list=it.groups.toMutableList();if(index in list.indices&&index+delta in list.indices)list.add(index+delta,list.removeAt(index));it.copy(groups=list)}
    }
    private fun editor(p:LinearLayout,v:CalibrationViewport,g:CalibrationGroup){
        card(p,tr("3 · วัดมุมและจุดสำคัญ","3 · Measure corners and points")){
            block(label(tr("จับมุม 1–4 ลากทีละมุม หรือจับในสี่เหลี่ยมเพื่อย้ายทั้งหมด รูปร่างต้องนูนและไม่ไขว้กัน","Drag corners 1–4 independently, or drag inside the shape to move it. The quad must remain convex and uncrossed."),13f,subtle))
            controls(this,button(tr("แก้มุม","Corners"),mode==CalibrationCanvas.Mode.QUAD,!playback){setMode(CalibrationCanvas.Mode.QUAD)},
                button(tr("จุดแปลงแรก","First plot"),mode==CalibrationCanvas.Mode.FIRST,!playback){setMode(CalibrationCanvas.Mode.FIRST)},
                button(tr("จุดเลือกพืช","Crop choice"),mode==CalibrationCanvas.Mode.CROP,!playback){setMode(CalibrationCanvas.Mode.CROP)})
            controls(this,button(tr("บันทึกลากมือ","Record drag"),mode==CalibrationCanvas.Mode.RECORD,!playback){setMode(CalibrationCanvas.Mode.RECORD)},
                button(tr("ดูเส้นทาง","View path"),mode==CalibrationCanvas.Mode.VIEW,!playback){setMode(CalibrationCanvas.Mode.VIEW)})
            val cv=CalibrationCanvas(this@PlotCalibrationActivity).apply{
                viewport=v;group=g;reference=bitmap.takeIf{bitmapId==v.referenceId};editMode=if(playback)CalibrationCanvas.Mode.VIEW else mode
                onCommit={changed->commitGroup(changed)}
                onNotice={notice(it)}
                thai=this@PlotCalibrationActivity.thai
            }
            canvasView=cv
            val tall=if(resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE)330 else 255
            addView(cv,LinearLayout.LayoutParams(-1,dp(tall)))
            block(label(tr("จุดแปลงแรก ","First plot ")+(g.firstPlot?.let{pixel(it,v)}?:tr("ยังไม่กำหนด","Unset"))+
                tr(" • จุดเลือกพืช "," • Crop choice ")+(g.cropChoice?.let{pixel(it,v)}?:tr("ยังไม่กำหนด","Unset")),12f,subtle))
            block(button(tr("คัดลอกพิกัดวัด (px)","Copy measured coordinates"),enabled=!playback){copyMeasurement(v,g)},0)
        }
        card(p,tr("4 · เส้นทางในกลุ่มแปลง","4 · Plot path")){
            block(label(tr("กำหนดแถว/คอลัมน์เพื่อปรับระยะ และเลือกมุม/ทิศเริ่มต้น จุดที่สร้างทั้งหมดอยู่ในรูปสี่เหลี่ยม","Change row/column counts to adjust spacing; choose start corner and axis. Generated points stay inside the quad."),13f,subtle))
            controls(this,button(tr("แถว ","Rows ")+g.rows,enabled=!playback){gridDialog(g)},
                button(tr("คอลัมน์ ","Cols ")+g.columns,enabled=!playback){gridDialog(g)},
                button(tr("มุมเริ่ม ","Start ")+(g.startCorner+1),enabled=!playback){commitGroup(clearPath(g.copy(startCorner=(g.startCorner+1)%4)))})
            controls(this,button(if(g.axis==CalibrationAxis.ROWS)tr("วิ่งตามแถว","Rows axis")else tr("วิ่งตามคอลัมน์","Columns axis"),enabled=!playback){
                commitGroup(clearPath(g.copy(axis=if(g.axis==CalibrationAxis.ROWS)CalibrationAxis.COLUMNS else CalibrationAxis.ROWS)))
            },button(tr("สร้างเส้นงู","Generate snake"),true,!playback){
                val path=CalibrationGeometry.serpentine(g);mode=CalibrationCanvas.Mode.VIEW
                commitGroup(g.copy(path=path,pathKind=CalibrationPathKind.SERPENTINE))
            })
            block(label(spacing(v,g)+" · "+g.pathKind.name+" · "+g.path.size+tr(" จุด"," points"),13f,subtle))
            controls(this,button(tr("เล่นตัวอย่างในแอป","Playback preview"),true,!playback&&g.path.isNotEmpty()){play(g)},
                button(tr("หยุด","Stop"),enabled=playback){stopPlayback(true)})
            block(button(tr("ล้างเส้นทาง","Clear path"),enabled=!playback&&g.path.isNotEmpty()){commitGroup(clearPath(g))},0)
            block(label(tr("การเล่นเส้นทางเป็นจุดวาดใน WutFlow เท่านั้น ไม่ได้ส่งการแตะหรือการลากออกไปยังเกม","Playback paints points inside WutFlow only. It never sends taps or drags to the game."),12f,subtle),0)
        }
    }
    private fun clearPath(g:CalibrationGroup)=g.copy(path=emptyList(),pathKind=CalibrationPathKind.NONE)
    private fun setMode(next:CalibrationCanvas.Mode){mode=next;render()}
    private fun pixel(p:CalibrationPoint,v:CalibrationViewport)=
        "("+((p.x.toDouble()/CalibrationGeometry.SCALE*v.width).roundToInt().coerceIn(0,v.width-1))+", "+
            ((p.y.toDouble()/CalibrationGeometry.SCALE*v.height).roundToInt().coerceIn(0,v.height-1))+")"
    private fun spacing(v:CalibrationViewport,g:CalibrationGroup):String{
        val q=g.quad.corners
        fun distance(a:CalibrationPoint,b:CalibrationPoint)=hypot((a.x-b.x).toDouble()*v.width/CalibrationGeometry.SCALE,(a.y-b.y).toDouble()*v.height/CalibrationGeometry.SCALE)
        val x=((distance(q[0],q[1])+distance(q[3],q[2]))/2/g.columns)
        val y=((distance(q[0],q[3])+distance(q[1],q[2]))/2/g.rows)
        return tr("ระยะเฉลี่ย ","Approx spacing ")+String.format(Locale.ROOT,"%.1f × %.1f px",x,y)
    }
    private fun copyMeasurement(v:CalibrationViewport,g:CalibrationGroup){
        val text=buildString{
            append("WutFlow · ${v.name} · ${v.width}×${v.height}px\nReference: ${v.referenceId?:"LIVE (unbound)"}\nGroup: ${g.name}\n")
            g.quad.corners.forEachIndexed{i,p->append("Corner ${i+1}: ${pixel(p,v)} / normalized ${p.x},${p.y}\n")}
            append("First plot: ${g.firstPlot?.let{pixel(it,v)}?:"unset"}\nCrop choice: ${g.cropChoice?.let{pixel(it,v)}?:"unset"}\n")
            append("Path: ${g.pathKind} / ${g.path.size} points")
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("WutFlow measurement",text))
        notice(tr("คัดลอกพิกัดแล้ว","Coordinates copied"))
    }
    private fun gridDialog(g:CalibrationGroup){
        val box=col();val rows=EditText(this).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText(g.rows.toString())}
        val cols=EditText(this).apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText(g.columns.toString())}
        box.setPadding(dp(14),dp(4),dp(14),dp(4));box.block(label(tr("แถว 1–20","Rows 1–20")));box.block(rows)
        box.block(label(tr("คอลัมน์ 1–20","Columns 1–20")));box.block(cols)
        val dialog=AlertDialog.Builder(this).setTitle(tr("ระยะตาราง","Grid spacing")).setView(box)
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).create()
        dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val r=rows.text.toString().toIntOrNull();val c=cols.text.toString().toIntOrNull()
            if(r==null||r !in 1..20)rows.error="1–20"
            else if(c==null||c !in 1..20||r*c>CalibrationGeometry.MAX_GRID_POINTS)cols.error=tr("ไม่เกิน 144 จุดรวม","Maximum 144 grid points")
            else{dialog.dismiss();commitGroup(clearPath(g.copy(rows=r,columns=c)))}
        }};dialog.show()
    }
    private fun play(g:CalibrationGroup){
        if(g.path.isEmpty())return
        playback=true;mode=CalibrationCanvas.Mode.VIEW;playbackStart=SystemClock.uptimeMillis();val token=++playbackGeneration;render()
        fun tick(){
            if(!playback||token!=playbackGeneration||isDestroyed)return
            val elapsed=(SystemClock.uptimeMillis()-playbackStart).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            canvasView?.playbackMs=elapsed;canvasView?.invalidate()
            if(elapsed>=g.path.last().elapsedMs){
                playback=false;notice(tr("เล่นตัวอย่างเสร็จแล้ว — ไม่มีการแตะเกม","Preview ended — no game input"));render()
            }else handler.postDelayed({tick()},16L)
        }
        tick()
    }
    private fun stopPlayback(redraw:Boolean){
        playback=false;playbackGeneration++;handler.removeCallbacksAndMessages(null)
        if(redraw){notice(tr("หยุดเล่นตัวอย่างแล้ว","Preview stopped"));render()}
    }
}

/** Exact frame-to-view letterbox transform; touch recording is local canvas only. */
private class CalibrationCanvas(context:Context):View(context){
    enum class Mode{QUAD,FIRST,CROP,RECORD,VIEW}
    var viewport:CalibrationViewport?=null
    var group:CalibrationGroup?=null
    var reference:Bitmap?=null
    var editMode=Mode.QUAD
    var thai=true
    var onCommit:(CalibrationGroup)->Unit={}
    var onNotice:(String)->Unit={}
    var playbackMs:Int?=null
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val frame=RectF()
    private var dragCorner=-1
    private var dragBody=false
    private var original:CalibrationGroup?=null
    private var origin:CalibrationPoint?=null
    private var recorded=mutableListOf<CalibrationSample>()
    private var recordInvalid=false
    private var recordStart=0L
    private fun tr(th:String,en:String)=if(thai)th else en
    private fun geometry():Boolean{
        val v=viewport?:return false
        if(width<=0||height<=0)return false
        val ratio=min(width.toFloat()/v.width,height.toFloat()/v.height)
        val w=v.width*ratio;val h=v.height*ratio
        frame.set((width-w)/2,(height-h)/2,(width+w)/2,(height+h)/2)
        return frame.width()>0&&frame.height()>0
    }
    private fun x(p:CalibrationPoint)=frame.left+frame.width()*p.x/CalibrationGeometry.SCALE
    private fun y(p:CalibrationPoint)=frame.top+frame.height()*p.y/CalibrationGeometry.SCALE
    private fun point(x:Float,y:Float,clamp:Boolean=false):CalibrationPoint?{
        if(!geometry())return null
        if(!clamp&&(x<frame.left||x>frame.right||y<frame.top||y>frame.bottom))return null
        return CalibrationPoint(((x-frame.left)/frame.width()*CalibrationGeometry.SCALE).roundToInt().coerceIn(0,CalibrationGeometry.SCALE),
            ((y-frame.top)/frame.height()*CalibrationGeometry.SCALE).roundToInt().coerceIn(0,CalibrationGeometry.SCALE))
    }
    private fun density()=resources.displayMetrics.density
    override fun onDraw(c:Canvas){
        super.onDraw(c);c.drawColor(Color.rgb(14,30,25));if(!geometry())return
        paint.style=Paint.Style.FILL;paint.color=Color.rgb(31,58,46);c.drawRect(frame,paint)
        reference?.takeUnless{it.isRecycled}?.let{c.drawBitmap(it,null,frame,paint)}
        val g=group?:return
        val q=g.quad.corners
        val outline=Path().apply{moveTo(x(q[0]),y(q[0]));q.drop(1).forEach{lineTo(x(it),y(it))};close()}
        paint.color=Color.argb(60,255,205,65);paint.style=Paint.Style.FILL;c.drawPath(outline,paint)
        paint.style=Paint.Style.STROKE;paint.color=Color.rgb(255,208,70);paint.strokeWidth=2.5f*density();c.drawPath(outline,paint)
        if (g.rows*g.columns > 1) {
            paint.strokeWidth = density()
            paint.color = Color.rgb(94,245,189)
            fun line(a: Int, b: Int, t: Float, c1: Int, d: Int) {
                fun lerp(v: Float, w: Float) = v+(w-v)*t
                c.drawLine(lerp(x(q[a]),x(q[b])),lerp(y(q[a]),y(q[b])),
                    lerp(x(q[c1]),x(q[d])),lerp(y(q[c1]),y(q[d])),paint)
            }
            for (i in 1 until g.columns) line(0,1,i.toFloat()/g.columns,3,2)
            for (i in 1 until g.rows) line(0,3,i.toFloat()/g.rows,1,2)
        }
        paint.style=Paint.Style.FILL
        q.forEachIndexed{i,p->
            paint.color=Color.rgb(255,208,70);c.drawCircle(x(p),y(p),10f*density(),paint)
            paint.color=Color.BLACK;paint.textSize=11f*density();paint.textAlign=Paint.Align.CENTER;c.drawText((i+1).toString(),x(p),y(p)+4*density(),paint)
        }
        fun pin(p:CalibrationPoint?,color:Int,label:String){
            if(p==null)return
            paint.color=color;c.drawCircle(x(p),y(p),7*density(),paint);paint.color=whiteColor
            paint.textSize=10*density();paint.textAlign=Paint.Align.LEFT;c.drawText(label,x(p)+8*density(),y(p)-4*density(),paint)
        }
        pin(g.firstPlot,Color.rgb(80,225,135),"1st")
        pin(g.cropChoice,Color.rgb(205,105,255),"Crop")
        val samples=if(recorded.isNotEmpty())recorded else g.path
        if(samples.isNotEmpty()){
            val path=Path().apply{moveTo(x(samples[0].point),y(samples[0].point));samples.drop(1).forEach{lineTo(x(it.point),y(it.point))}}
            paint.style=Paint.Style.STROKE;paint.strokeWidth=2.5f*density();paint.color=Color.rgb(57,204,240);c.drawPath(path,paint)
            paint.style=Paint.Style.FILL
            samples.forEach{p->c.drawCircle(x(p.point),y(p.point),2.5f*density(),paint)}
            playbackMs?.let{ms->
                val end=samples.indexOfFirst{it.elapsedMs>=ms}
                val target=when{
                    end<=0->if(end==-1)samples.last().point else samples.first().point
                    else->{val a=samples[end-1];val b=samples[end];val t=((ms-a.elapsedMs).toDouble()/(b.elapsedMs-a.elapsedMs).coerceAtLeast(1)).coerceIn(0.0,1.0)
                        CalibrationPoint((a.point.x+(b.point.x-a.point.x)*t).roundToInt(),(a.point.y+(b.point.y-a.point.y)*t).roundToInt())}
                }
                paint.color=whiteColor;c.drawCircle(x(target),y(target),8*density(),paint)
            }
        }
    }
    private fun changedQuad(g:CalibrationGroup,q:CalibrationQuad)=g.copy(quad=q,
        firstPlot=g.firstPlot?.takeIf{CalibrationGeometry.contains(q,it)},path=emptyList(),pathKind=CalibrationPathKind.NONE)
    private fun append(px:Float,py:Float,time:Long){
        val p=point(px,py)
        val elapsed=time-recordStart
        if(p==null||elapsed !in 0L..CalibrationGeometry.MAX_PATH_MS.toLong()||recorded.size>=CalibrationGeometry.MAX_SAMPLES){recordInvalid=true;return}
        if(recordInvalid)return
        val sample=CalibrationSample(p,elapsed.toInt())
        if(recorded.lastOrNull()!=sample)recorded.add(sample)
    }
    override fun performClick():Boolean{super.performClick();return true}
    override fun onTouchEvent(e:MotionEvent):Boolean{
        val g=group?:return false
        if(editMode==Mode.VIEW)return false
        when(e.actionMasked){
            MotionEvent.ACTION_DOWN->{
                val p=point(e.x,e.y)?:return false
                parent.requestDisallowInterceptTouchEvent(true)
                original=g;origin=p;dragCorner=-1;dragBody=false
                if(editMode==Mode.QUAD){
                    val nearest=g.quad.corners.indices.minByOrNull{i->hypot((x(g.quad.corners[i])-e.x).toDouble(),(y(g.quad.corners[i])-e.y).toDouble())}?:0
                    val c=g.quad.corners[nearest]
                    if(hypot((x(c)-e.x).toDouble(),(y(c)-e.y).toDouble())<=24*density())dragCorner=nearest
                    else if(CalibrationGeometry.contains(g.quad,p))dragBody=true
                }else if(editMode==Mode.RECORD){recorded=mutableListOf();recordInvalid=false;recordStart=e.eventTime;append(e.x,e.y,e.eventTime);invalidate()}
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN->{
                if(editMode==Mode.RECORD)recordInvalid=true
                return true
            }
            MotionEvent.ACTION_MOVE->{
                if(editMode==Mode.QUAD){
                    val p=point(e.x,e.y,true)?:return true;val base=original?:return true
                    val q=when{
                        dragCorner>=0->CalibrationGeometry.corner(base.quad,dragCorner,p)
                        dragBody->{val start=origin?:return true;CalibrationGeometry.translate(base.quad,p.x-start.x,p.y-start.y)}
                        else->base.quad
                    }
                    group=if(q==base.quad)base else changedQuad(base,q);invalidate()
                }else if(editMode==Mode.RECORD){
                    for(i in 0 until e.historySize)append(e.getHistoricalX(i),e.getHistoricalY(i),e.getHistoricalEventTime(i))
                    append(e.x,e.y,e.eventTime);invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP->{
                performClick();parent.requestDisallowInterceptTouchEvent(false)
                when(editMode){
                    Mode.QUAD->{val curr=group?:g;if(curr!=original)onCommit(curr)}
                    Mode.FIRST->{val p=point(e.x,e.y);if(p!=null&&CalibrationGeometry.contains(g.quad,p))
                        onCommit(g.copy(firstPlot=p,path=emptyList(),pathKind=CalibrationPathKind.NONE))
                        else onNotice(tr("เลือกจุดภายในแปลง","Choose a point inside the plot"))}
                    Mode.CROP->{point(e.x,e.y)?.let{onCommit(g.copy(cropChoice=it))}}
                    Mode.RECORD->{
                        append(e.x,e.y,e.eventTime)
                        if(recordInvalid||recorded.size<2||recorded.none{CalibrationGeometry.contains(g.quad,it.point)})
                            onNotice(tr("บันทึกไม่สำเร็จ: ลากภายในภาพ ผ่านแปลง ไม่เกิน 30 วิ / 512 จุด","Recording rejected: stay in frame, pass through plot, max 30 s / 512 points"))
                        else onCommit(g.copy(path=recorded.toList(),pathKind=CalibrationPathKind.MANUAL))
                        recorded.clear();invalidate()
                    }
                    Mode.VIEW->Unit
                }
                original=null;origin=null;return true
            }
            MotionEvent.ACTION_CANCEL->{parent.requestDisallowInterceptTouchEvent(false);original?.let{group=it};recorded.clear();original=null;invalidate();return true}
        }
        return true
    }
    companion object{private val whiteColor=Color.WHITE}
}
