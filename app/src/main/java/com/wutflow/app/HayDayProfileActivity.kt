package com.wutflow.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Read-only game profile. */
class HayDayProfileActivity : Activity() {
    private val green=Color.rgb(30,121,83)
    private val ink=Color.rgb(16,38,33)
    private val subtle=Color.rgb(78,106,94)
    private val cream=Color.rgb(241,246,242)
    private val pale=Color.rgb(216,238,226)
    private val white=Color.WHITE
    private val handler=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var future:Future<*>?=null
    private lateinit var store:CaptureStore
    private var thai=true
    private var imagePage=false
    private var generation=0
    private var busy=false
    private var plotEditor=0
    private var configurations=List(6){WheatTemplateSet()}
    private var catalog:List<CaptureTemplate> = emptyList()
    private var image:File?=null
    private var analyses:List<WheatPlotAnalysis>?=null
    private var status=""
    private var statusView:TextView?=null
    private var scroll:ScrollView?=null

    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        thai=intent.getBooleanExtra("thai",true)
        store=CaptureStore(applicationContext)
        configurations=PortableHayDaySettings.snapshot(this)
        savedInstanceState?.let{b->
            imagePage=b.getBoolean("imagePage")
            plotEditor=b.getInt("plotEditor").coerceIn(0,5)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) { navigateBack() }
        }
        render(false)
    }
    override fun onResume(){
        super.onResume()
        val current=PortableHayDaySettings.snapshot(this)
        if(!busy && current!=configurations){
            configurations=current;analyses=null;status=""
        }
        if(imagePage&&!busy)refreshCatalog()
    }
    override fun onPause(){
        if(busy)stop(tr("หยุดเมื่อออกจากหน้า","Stopped on leaving profile"),false)
        super.onPause()
    }
    override fun onDestroy(){
        generation++;handler.removeCallbacksAndMessages(null);future?.cancel(true);worker.shutdownNow()
        super.onDestroy()
    }
    override fun onSaveInstanceState(out:Bundle){
        out.putBoolean("imagePage",imagePage);out.putInt("plotEditor",plotEditor)
        super.onSaveInstanceState(out)
    }
    private fun navigateBack() { if(imagePage) showImagePage(false) else finish() }
    // Legacy fallback is used only on pre-33; Android 13+ registers the
    // actual predictive-back callback above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Legacy Android 8–12 back navigation")
    override fun onBackPressed(){navigateBack()}
    private fun tr(th:String,en:String)=if(thai)th else en
    private fun dp(n:Int)=(resources.displayMetrics.density*n+.5f).toInt()
    private fun shape(c:Int,r:Int=12)=GradientDrawable().apply{setColor(c);cornerRadius=dp(r).toFloat()}
    private fun col()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun label(s:String,size:Float=14f,c:Int=ink,bold:Boolean=false)=TextView(this).apply{
        text=s;textSize=size;setTextColor(c);if(bold)setTypeface(typeface,Typeface.BOLD);setLineSpacing(dp(2).toFloat(),1f)
    }
    private fun LinearLayout.block(v:View,gap:Int=6){addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(gap)})}
    private fun LinearLayout.cell(v:View,last:Boolean=false,weight:Float=1f){addView(v,LinearLayout.LayoutParams(0,-2,weight).apply{if(!last)marginEnd=dp(5)})}
    private fun button(s:String,primary:Boolean=false,enabled:Boolean=true,action:()->Unit)=Button(this).apply{
        text=s;isAllCaps=false;minHeight=dp(48);minimumHeight=dp(48);minWidth=0;minimumWidth=0;textSize=13f
        setPadding(dp(8),dp(8),dp(8),dp(8));background=shape(if(primary)green else pale,10)
        setTextColor(if(primary)white else ink);isEnabled=enabled;alpha=if(enabled)1f else .45f;setOnClickListener{action()}
    }
    private fun controls(parent:LinearLayout,vararg views:View){val r=row();views.forEachIndexed{i,v->r.cell(v,i==views.lastIndex)};parent.block(r)}
    private fun card(parent:LinearLayout,title:String,content:LinearLayout.()->Unit){
        val c=col().apply{background=shape(white);setPadding(dp(12),dp(12),dp(12),dp(12));block(label(title,18f,green,true));content()}
        parent.block(c,10)
    }
    private fun notice(s:String){status=s;statusView?.text=s}
    private fun showImagePage(show:Boolean){
        if(busy)stop(tr("หยุดแล้ว","Stopped"),false)
        imagePage=show;status="";render(false);if(show)refreshCatalog()
    }
    private fun render(keepScroll:Boolean=true){
        val y=if(keepScroll)scroll?.scrollY?:0 else 0
        val root=col().apply{
            setBackgroundColor(cream)
            setOnApplyWindowInsetsListener{v,i->
                if(Build.VERSION.SDK_INT>=30){val b=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout());v.setPadding(b.left,b.top,b.right,b.bottom)}
                else {@Suppress("DEPRECATION") v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)}
                i
            }
        }
        val header=col().apply{
            setBackgroundColor(ink);setPadding(dp(14),dp(10),dp(14),dp(10))
            block(label(if(imagePage)tr("Hay Day • อ่านภาพ","Hay Day • saved image")else "Hay Day",23f,white,true),2)
            block(button(tr("ย้อนกลับ","Back")){navigateBack()},0)
        }
        root.block(header,0)
        val frame=ScrollView(this).apply{isFillViewport=true};scroll=frame
        val content=col().apply{setPadding(dp(12),dp(10),dp(12),dp(18))}
        statusView=null
        if(imagePage)imageMode(content)else menu(content)
        frame.addView(content,android.widget.FrameLayout.LayoutParams(-1,-2));root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root);root.requestApplyInsets();frame.post{frame.scrollTo(0,y)}
    }
    private fun menu(p:LinearLayout){
        p.block(label(tr("เลือกฟีเจอร์","Choose a feature"),23f,ink,true))
        card(p,tr("ข้าวสาลี","Wheat")){
            block(label(tr("ตั้งค่าภาพพร้อมเก็บ กำลังโต และแปลงว่าง เพื่ออ่านภาพล่าสุดในโหมดทั่วไป",
                "Set ready, growing and empty plot templates to inspect the last image in General."),14f))
            block(button(tr("วิเคราะห์ภาพ Hay Day ที่บันทึกไว้","Inspect saved Hay Day image"),true){showImagePage(true)})
            block(button(tr("ตั้งค่ากรอบแปลง / Calibration","Plot calibration")) {
                startActivity(Intent(this@HayDayProfileActivity,PlotCalibrationActivity::class.java).putExtra("thai",thai))
            })
            block(button(tr("แชร์ / นำเข้าโปรไฟล์","Share / import profiles")) {
                startActivity(Intent(this@HayDayProfileActivity,ProfileTransferActivity::class.java).putExtra("thai",thai))
            },0)
        }
    }

    private fun stop(reason:String,redraw:Boolean=true){
        generation++;handler.removeCallbacksAndMessages(null);future?.cancel(true);future=null;busy=false
        notice(reason);if(redraw&&!isDestroyed)render()
    }
    private fun saveConfiguration(index:Int,set:WheatTemplateSet){
        configurations=configurations.mapIndexed{i,old->if(i==index)set else old}
        wheatPreferences().edit().apply{
            HayDayWheatInspector.knownStates.forEach{s->putString("${index}_${s.name}",set.idFor(s))}
        }.apply()
        analyses=null;status="";render()
    }
    private fun infos()=catalog.wheatInfo()
    private fun refreshCatalog(){
        val token=generation
        worker.execute{
            val templates=runCatching{store.templates()}.getOrElse{emptyList()}
            val missing=image?.isFile==false
            runOnUiThread{
                if(token==generation&&!busy&&imagePage&&!isDestroyed){
                    if(missing || catalog!=templates){analyses=null;status=""}
                    if(missing)image=null
                    catalog=templates;render()
                }
            }
        }
    }
    private fun refreshFromStudio(){
        startActivity(Intent(this,CaptureStudioActivity::class.java))
    }
    private fun imageMode(p:LinearLayout){
        p.block(label(tr("อ่านภาพเท่านั้น • ไม่ควบคุมเกม","Read-only • no game input"),13f,green,true))
        card(p,tr("1 · ภาพนิ่งในเครื่อง","1 · Saved local image")){
            block(label(image?.let{DateFormat.getDateTimeInstance().format(Date(it.lastModified()))}
                ?:tr("ยังไม่ได้เลือกภาพ","No image selected"),14f,ink,true))
            controls(this,button(tr("ใช้ภาพล่าสุด","Use latest"),enabled=!busy){selectImage(true)},
                button(tr("เลือกภาพ","Choose image"),enabled=!busy){selectImage(false)})
            block(button(tr("เปิด Capture Studio","Open Capture Studio"),enabled=!busy){refreshFromStudio()},0)
        }
        card(p,tr("2 · กำหนดเทมเพลตแต่ละแปลง","2 · Plot-specific templates")){
            block(label(tr("สร้างเทมเพลต 3 สถานะใน Capture Studio: พร้อมเก็บ / กำลังโต / ว่าง แต่ละแปลงต้องใช้ ROI แคบตำแหน่งเดียวกันทั้งสาม และแปลงอื่นไม่ทับกัน ใช้โปรไฟล์เดียวกัน","Create three templates in Capture Studio: ready, growing, and empty. Use the same narrow search ROI for all three states of each plot. Different plots must not overlap; use one profile."),13f,subtle))
            controls(this,button("‹",enabled=!busy&&plotEditor>0){plotEditor--;render()},
                label(tr("แปลง ","Plot ")+(plotEditor+1)+"/6",17f,green,true).apply{gravity=Gravity.CENTER},
                button("›",enabled=!busy&&plotEditor<5){plotEditor++;render()})
            val current=configurations[plotEditor]
            HayDayWheatInspector.knownStates.forEach{visual->
                val id=current.idFor(visual)
                val t=catalog.firstOrNull{it.id==id}
                block(label(visualName(visual)+" · "+(t?.let{it.profile+" / "+it.name}
                    ?:if(id==null)tr("ยังไม่เลือก","Unassigned")else tr("ไม่พบเทมเพลต","Missing template")),13f))
                block(button(tr("เลือกเทมเพลต","Assign template"),enabled=!busy){chooseTemplate(plotEditor,visual)},4)
            }
            val error=HayDayWheatInspector.validate(current,infos())
            block(label(if(error==null)tr("ROI และชุดเทมเพลตพร้อมตรวจ","Template and ROI checks passed")else unknownName(error),13f,subtle),0)
        }
        card(p,tr("3 · วิเคราะห์และแนะนำ","3 · Analyze and advise")){
            statusView=label(status.ifBlank{tr("เลือกภาพและตั้งค่าเทมเพลตก่อน","Select an image and configure templates first")},14f,green,true)
            block(statusView!!)
            controls(this,button(tr("วิเคราะห์ 6 แปลง","Analyze six plots"),true,!busy){analyze()},
                button(tr("หยุด","Stop"),enabled=busy){stop(tr("ยกเลิกการวิเคราะห์","Analysis cancelled"))})
            block(label(tr("คะแนนคือความคล้ายภาพ ไม่ใช่ความน่าจะเป็น ภาพเก่า มุมหรือซูมเปลี่ยนควรจับภาพใหม่ และตรวจคลัง/เมล็ดเองเสมอ","Scores are visual similarity, not probabilities. Recapture if angle/zoom/layout changed and always verify storage and seed yourself."),12f,subtle))
            analyses?.forEachIndexed{i,a->
                block(label(tr("แปลง ","Plot ")+(i+1)+" · "+visualName(a.state),15f,if(a.state==WheatVisualState.UNKNOWN)subtle else green,true),2)
                block(label(a.reason?.let(::unknownName)?:adviceName(a.recommendation),13f),2)
                if(a.evidence.isNotEmpty())block(label(a.evidence.joinToString(" · "){e->
                    visualName(e.state)+" "+String.format(Locale.ROOT,"%.0f%%",e.score*100)
                },12f,subtle),8)
            }
        }
    }
    private fun selectImage(latest:Boolean){
        if(busy)return
        val token=generation
        worker.execute{
            val files=runCatching{store.captureFiles()}.getOrElse{emptyList()}
            runOnUiThread{
                if(token!=generation||busy||!imagePage||isDestroyed)return@runOnUiThread
                if(files.isEmpty()){notice(tr("ยังไม่มีภาพใน Capture Studio","No saved captures"));return@runOnUiThread}
                if(latest){image=files.first();analyses=null;status="";render();return@runOnUiThread}
                AlertDialog.Builder(this).setTitle(tr("เลือกภาพ","Select capture"))
                    .setItems(files.map{DateFormat.getDateTimeInstance().format(Date(it.lastModified()))+" · "+it.name.takeLast(12)}.toTypedArray()){_,i->
                        image=files[i];analyses=null;status="";render()
                    }.show()
            }
        }
    }
    private fun chooseTemplate(index:Int,state:WheatVisualState){
        val options=catalog
        val names=listOf(tr("ล้างการเลือก","Clear assignment"))+options.map{it.profile+" · "+it.name}
        AlertDialog.Builder(this).setTitle(visualName(state)).setItems(names.toTypedArray()){_,i->
            saveConfiguration(index,configurations[index].assign(state,options.getOrNull(i-1)?.id))
        }.show()
    }
    private fun analyze(){
        if(busy)return
        val snapshot=image
        if(snapshot==null||!snapshot.isFile){
            analyses=List(6){HayDayWheatInspector.unknown(WheatUnknownReason.NO_IMAGE)}
            status=tr("ไม่มีภาพที่เลือก","No selected image");render();return
        }
        busy=true;generation++;val token=generation;val sets=configurations.toList()
        analyses=null;status=tr("กำลังวิเคราะห์","Analyzing");render()
        future=worker.submit{
            val all=runCatching{store.templates()}.getOrElse{emptyList()}
            val results=store.inspectWheat(snapshot,sets,all){ count ->
                runOnUiThread{if(token==generation&&busy&&!isDestroyed)notice(tr("ตรวจแล้ว ","Analyzed ")+count+"/6")}
            }
            runOnUiThread{
                if(token!=generation||isDestroyed)return@runOnUiThread
                catalog=all;analyses=results.toList();busy=false
                status=tr("เสร็จ • อ่านอย่างเดียว","Done • read-only")+" · "+results.count{it.state!=WheatVisualState.UNKNOWN}+"/6"
                render()
            }
        }
    }
    private fun visualName(s:WheatVisualState)=when(s){
        WheatVisualState.READY->tr("พร้อมเก็บ","Ready")
        WheatVisualState.GROWING->tr("กำลังโต","Growing")
        WheatVisualState.EMPTY->tr("ว่าง","Empty")
        WheatVisualState.UNKNOWN->tr("ไม่ทราบ","Unknown")
    }
    private fun adviceName(a:WheatRecommendation)=when(a){
        WheatRecommendation.CHECK_STORAGE_AND_HARVEST_REPLANT->tr("ตรวจคลัง แล้วเก็บเกี่ยวและปลูกใหม่ด้วยตัวเอง","Verify storage, then manually harvest and replant")
        WheatRecommendation.WAIT->tr("รอพืชโต ไม่ต้องแตะ","Wait; leave the growing crop alone")
        WheatRecommendation.CHECK_SEED_AND_PLANT->tr("ตรวจเมล็ด แล้วปลูกด้วยตัวเอง","Verify seed, then manually plant")
        WheatRecommendation.OBSERVE_AGAIN->tr("ตรวจภาพใหม่ ยังไม่ควรทำงาน","Observe again; do not act yet")
    }
    private fun unknownName(r:WheatUnknownReason)=when(r){
        WheatUnknownReason.MISSING_TEMPLATE->tr("ยังเลือกเทมเพลตไม่ครบ 3 สถานะ","Missing one or more of three templates")
        WheatUnknownReason.DUPLICATE_TEMPLATE->tr("ใช้เทมเพลตซ้ำกันระหว่างสถานะ","Same template assigned to different states")
        WheatUnknownReason.INVALID_ROI->tr("ROI กว้างหรือไม่ตรงกันในแปลงนี้","ROI too broad or inconsistent for this plot")
        WheatUnknownReason.DIFFERENT_PROFILE->tr("เทมเพลตอยู่คนละโปรไฟล์","Templates belong to different profiles")
        WheatUnknownReason.OVERLAPPING_PLOTS->tr("ROI ของหลายแปลงทับกัน","Plot ROIs overlap")
        WheatUnknownReason.NO_IMAGE->tr("ไม่มีภาพนิ่งที่เลือก","No selected saved image")
        WheatUnknownReason.MATCH_UNAVAILABLE->tr("ไม่สามารถตรวจครบสามสถานะ","Cannot evaluate all three states")
        WheatUnknownReason.NO_MATCH->tr("ไม่มีเทมเพลตผ่านเกณฑ์","No template met its threshold")
        WheatUnknownReason.CONFLICT->tr("พบหลายสถานะพร้อมกัน","Multiple states matched")
        WheatUnknownReason.LOW_MARGIN->tr("คะแนนใกล้กันเกินไป","Scores too close")
    }
}
