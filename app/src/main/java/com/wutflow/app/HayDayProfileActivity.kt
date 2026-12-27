package com.wutflow.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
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

/** First selectable game profile. Simulator and saved-image advice are deliberately separate. */
class HayDayProfileActivity : Activity() {
    private val green=Color.rgb(30,121,83)
    private val ink=Color.rgb(16,38,33)
    private val subtle=Color.rgb(78,106,94)
    private val cream=Color.rgb(241,246,242)
    private val pale=Color.rgb(216,238,226)
    private val yellow=Color.rgb(255,240,211)
    private val white=Color.WHITE
    private val handler=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var future:Future<*>?=null
    private lateinit var store:CaptureStore
    private var thai=true
    private var page=0
    private var farm=demoFarm()
    private var selected=(0..5).toSet()
    private var cycle:WheatCycle?=null
    private var preview:WheatCycle?=null
    private var running=false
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
        page=if(intent.getBooleanExtra("openHayDay",false))1 else 0
        store=CaptureStore(applicationContext)
        restoreConfigurations()
        savedInstanceState?.let{b->
            page=b.getInt("page",page).coerceIn(0,3)
            plotEditor=b.getInt("plotEditor").coerceIn(0,5)
            val plots=b.getStringArrayList("plots")?.mapNotNull{raw->Plot.entries.firstOrNull{it.name==raw}}
            if(plots?.size==6){
                farm=FarmState(plots=plots,wheat=b.getInt("wheat"),feed=b.getInt("feed"),eggs=b.getInt("eggs"),
                    henFed=b.getBoolean("henFed"),henEggReady=b.getBoolean("henEggReady"),coins=b.getInt("coins"),turns=b.getInt("turns"))
            }
            selected=b.getIntArray("selected")?.filter{it in 0..5}?.toSet()?:selected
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
        if(!busy)restoreConfigurations()
        if(page==3&&!busy)refreshCatalog()
    }
    override fun onPause(){
        if(running||busy)stop(tr("หยุดเมื่อออกจากหน้า","Stopped on leaving profile"),false)
        super.onPause()
    }
    override fun onDestroy(){
        generation++;handler.removeCallbacksAndMessages(null);future?.cancel(true);worker.shutdownNow()
        super.onDestroy()
    }
    override fun onSaveInstanceState(out:Bundle){
        out.putInt("page",page);out.putInt("plotEditor",plotEditor)
        out.putStringArrayList("plots",ArrayList(farm.plots.map{it.name}))
        out.putInt("wheat",farm.wheat);out.putInt("feed",farm.feed);out.putInt("eggs",farm.eggs)
        out.putBoolean("henFed",farm.henFed);out.putBoolean("henEggReady",farm.henEggReady)
        out.putInt("coins",farm.coins);out.putInt("turns",farm.turns);out.putIntArray("selected",selected.toIntArray())
        super.onSaveInstanceState(out)
    }
    private fun navigateBack() { if(page==0) finish() else go(if(page==1)0 else 1) }
    // Legacy fallback is used only on pre-33; Android 13+ registers the
    // actual predictive-back callback above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Legacy Android 8–12 back navigation")
    override fun onBackPressed(){navigateBack()}
    private fun demoFarm()=FarmState(plots=listOf(Plot.READY,Plot.GROWING,Plot.EMPTY,Plot.READY,Plot.READY,Plot.EMPTY),wheat=6)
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
    private fun go(p:Int){
        if(running||busy)stop(tr("หยุดแล้ว","Stopped"),false)
        page=p;status="";render(false);if(p==3)refreshCatalog()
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
            block(label(when(page){0->tr("เลือกเกม","Choose a game");1->"Hay Day";2->tr("Hay Day • ฟาร์มจำลอง","Hay Day • sandbox");else->tr("Hay Day • อ่านภาพ","Hay Day • saved image")},23f,white,true),2)
            block(label(tr("WutFlow · โปรไฟล์ 01","WutFlow · Profile 01"),12f,white),4)
            block(button(tr("ย้อนกลับ","Back")){if(page==0)finish()else go(if(page==1)0 else 1)},0)
        }
        root.block(header,0)
        val frame=ScrollView(this).apply{isFillViewport=true};scroll=frame
        val content=col().apply{setPadding(dp(12),dp(10),dp(12),dp(18))}
        statusView=null
        when(page){0->games(content);1->menu(content);2->simulator(content);else->imageMode(content)}
        frame.addView(content,android.widget.FrameLayout.LayoutParams(-1,-2));root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root);root.requestApplyInsets();frame.post{frame.scrollTo(0,y)}
    }
    private fun games(p:LinearLayout){
        p.block(label(tr("เกมที่รองรับ","Available game profiles"),23f,ink,true))
        card(p,"Hay Day"){
            block(label(tr("โปรไฟล์แรก • เก็บเกี่ยวและปลูกข้าวสาลีตามแปลง","First profile • wheat harvest and replant by plot"),14f))
            block(label(tr("โหมดจำลองรันอัตโนมัติ / โหมดภาพจริงให้คำแนะนำ","Automated sandbox / read-only image recommendations"),12f,subtle))
            block(button(tr("เลือก Hay Day","Select Hay Day"),true){go(1)},0)
        }
        p.block(label(tr("เกมอื่นเพิ่มเติมได้ภายหลัง ยังไม่รองรับการควบคุมเกมจริง","Other profiles can be added later. External game control is not enabled."),13f,subtle))
    }
    private fun menu(p:LinearLayout){
        p.block(label(tr("เลือกฟีเจอร์","Choose a feature"),23f,ink,true))
        card(p,tr("01 · เก็บเกี่ยว / ปลูกข้าวสาลี","01 · Harvest / replant wheat")){
            block(label(tr("แปลงโตเต็มที่: เก็บแล้วปลูกใหม่ • แปลงว่าง: ปลูก • กำลังโต: ข้าม","Ready: harvest then replant • Empty: plant • Growing: skip"),14f))
            block(button(tr("ทดลองอัตโนมัติในฟาร์มจำลอง","Automated local sandbox"),true){go(2)})
            block(button(tr("วิเคราะห์ภาพ Hay Day ที่บันทึกไว้","Inspect saved Hay Day image")){go(3)})
            block(button(tr("ตั้งค่ากรอบแปลง / Calibration","Plot calibration")) {
                startActivity(Intent(this@HayDayProfileActivity,PlotCalibrationActivity::class.java).putExtra("thai",thai))
            })
            block(button(tr("แชร์ / นำเข้าโปรไฟล์","Share / import profiles")) {
                startActivity(Intent(this@HayDayProfileActivity,ProfileTransferActivity::class.java).putExtra("thai",thai))
            },0)
        }
        card(p,tr("ขอบเขตการใช้งาน","Execution boundary")){
            block(label(tr("ระบบอัตโนมัติทำงานกับฟาร์มจำลองใน WutFlow เท่านั้น ภาพเกมจริงใช้ตรวจและแนะนำให้คุณลงมือเอง ไม่ส่งการสัมผัสไปยังเกม","Automation runs in WutFlow's sandbox only. Actual game images are inspected for manual recommendations. No gestures are sent to Hay Day."),14f),0)
        }
    }
    private fun simulator(p:LinearLayout){
        card(p,tr("สถานะฟาร์มจำลอง","Sandbox farm")){
            block(label(tr("ข้าวสาลี ","Wheat ")+farm.wheat+tr(" • คลัง "," • Storage ")+farm.occupied+"/"+farm.capacity+tr(" • รอบ "," • Turn ")+farm.turns,17f,green,true))
            block(label(tr("เลือกแปลงที่จะทำรอบเดียว ระบบไม่รอพืชโตและไม่เริ่มรอบใหม่เอง","Select plots for one cycle. The runner never waits for crops or restarts itself."),13f,subtle))
            farm.plots.forEachIndexed{i,plot->
                val l=row()
                l.cell(label(tr("แปลง ","Plot ")+(i+1)+" · "+plotName(plot),14f,ink,true),weight=1.7f)
                l.cell(button(if(i in selected)tr("เลือกแล้ว ✓","Selected ✓")else tr("เลือก","Select"),i in selected,!running){
                    selected=if(i in selected)selected-i else selected+i;preview=null;render()
                },true)
                block(l)
            }
            controls(this,button(tr("เลือกทั้งหมด","Select all"),enabled=!running){selected=farm.plots.indices.toSet();preview=null;render()},
                button(tr("ไม่เลือก","Clear"),enabled=!running){selected=emptySet();preview=null;render()})
            controls(this,button(tr("ทดลองไม่เปลี่ยน","Preview"),enabled=!running&&selected.isNotEmpty()){
                preview=HayDayWheatCycle.preview(farm,selected);cycle=null;status=tr("ผลทดลอง — ฟาร์มยังไม่เปลี่ยน","Preview — farm unchanged");render()
            },button(tr("รัน 1 รอบ","Run one cycle"),true,!running&&selected.isNotEmpty()){startRun()})
            controls(this,button(tr("หยุดทันที","Stop"),enabled=running){stop(tr("หยุดแล้ว","Stopped"))},
                button(tr("เดินรอบเวลา","Next turn"),enabled=!running){farm=FarmEngine.act(farm,FarmAction.WAIT).state;cycle=null;preview=null;status="";render()})
            block(button(tr("เริ่มตัวอย่างใหม่","Reset example"),enabled=!running){farm=demoFarm();selected=farm.plots.indices.toSet();cycle=null;preview=null;status="";render()})
            statusView=label(status.ifBlank{tr("พร้อม","Ready")},14f,green,true);block(statusView!!)
        }
        val shown=preview?:cycle
        if(shown!=null)card(p,tr("ผลแต่ละแปลง","Plot results")){
            block(label((if(preview!=null)tr("ทดลอง • ","Preview • ")else "")+runStatus(shown.status)+" · "+shown.cursor+"/"+shown.selected.size,14f,green,true))
            shown.results.forEach{result->
                block(label(tr("แปลง ","Plot ")+(result.plotIndex+1)+" · "+outcomeName(result.outcome)+
                    " · "+result.wheatBefore+" → "+result.wheatAfter,13f))
            }
            if(shown.status==WheatRunStatus.BLOCKED)block(label(tr("หยุดเมื่อพบปัญหา แก้พื้นที่คลังหรือเมล็ดก่อนเริ่มใหม่","Stopped on a resource constraint. Resolve storage or seed before running again."),13f,subtle))
        }
    }
    private fun startRun(){
        cycle=HayDayWheatCycle.start(farm,selected);preview=null
        running=cycle?.status==WheatRunStatus.RUNNING;generation++
        status=tr("กำลังทำรอบเดียว","Running one cycle");render()
        val token=generation
        if(running)handler.postDelayed({runStep(token)},300L)
    }
    private fun runStep(token:Int){
        if(token!=generation||!running||isDestroyed)return
        val next=HayDayWheatCycle.step(cycle?:return)
        cycle=next;farm=next.farm;running=next.status==WheatRunStatus.RUNNING
        status=runStatus(next.status)+" · "+next.cursor+"/"+next.selected.size
        render()
        if(running)handler.postDelayed({runStep(token)},400L)
    }
    private fun stop(reason:String,redraw:Boolean=true){
        generation++;handler.removeCallbacksAndMessages(null);future?.cancel(true);future=null
        cycle=cycle?.let(HayDayWheatCycle::stop);running=false;busy=false
        notice(reason);if(redraw&&!isDestroyed)render()
    }
    private fun runStatus(s:WheatRunStatus)=when(s){
        WheatRunStatus.RUNNING->tr("กำลังทำงาน","Running")
        WheatRunStatus.COMPLETE->tr("เสร็จครบหนึ่งรอบ","Cycle completed")
        WheatRunStatus.BLOCKED->tr("หยุด: ทรัพยากรไม่พอ","Blocked: insufficient resources")
        WheatRunStatus.STOPPED->tr("ยกเลิกแล้ว","Stopped")
    }
    private fun plotName(p:Plot)=when(p){Plot.READY->tr("พร้อมเก็บ","Ready");Plot.EMPTY->tr("ว่าง","Empty");Plot.GROWING->tr("กำลังโต","Growing")}
    private fun outcomeName(o:WheatOutcome)=when(o){
        WheatOutcome.HARVESTED_AND_REPLANTED->tr("เก็บแล้วปลูกใหม่","Harvested and replanted")
        WheatOutcome.PLANTED_EMPTY->tr("ปลูกแปลงว่าง","Planted empty plot")
        WheatOutcome.SKIPPED_GROWING->tr("ข้ามแปลงกำลังโต","Skipped growing plot")
        WheatOutcome.BLOCKED_STORAGE->tr("คลังไม่พอเก็บเกี่ยว","Storage full")
        WheatOutcome.BLOCKED_SEED->tr("ไม่มีเมล็ด","No seed")
    }

    private fun prefs()=getSharedPreferences("hayday_wheat_templates_v1",Context.MODE_PRIVATE)
    private fun restoreConfigurations(){
        configurations=List(6){i->WheatTemplateSet(prefs().getString("${i}_READY",null),
            prefs().getString("${i}_GROWING",null),prefs().getString("${i}_EMPTY",null))}
    }
    private fun saveConfiguration(index:Int,set:WheatTemplateSet){
        configurations=configurations.mapIndexed{i,old->if(i==index)set else old}
        prefs().edit().apply{
            HayDayWheatInspector.knownStates.forEach{s->putString("${index}_${s.name}",set.idFor(s))}
        }.apply()
        analyses=null;render()
    }
    private fun infos()=catalog.associate{it.id to WheatTemplateInfo(it.id,it.profile,it.threshold,it.roi)}
    private fun refreshCatalog(){
        val token=generation
        worker.execute{
            val templates=runCatching{store.templates()}.getOrElse{emptyList()}
            runOnUiThread{if(token==generation&&!busy&&page==3&&!isDestroyed){catalog=templates;render()}}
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
                if(token!=generation||busy||page!=3||isDestroyed)return@runOnUiThread
                if(files.isEmpty()){notice(tr("ยังไม่มีภาพใน Capture Studio","No saved captures"));return@runOnUiThread}
                if(latest){image=files.first();analyses=null;render();return@runOnUiThread}
                AlertDialog.Builder(this).setTitle(tr("เลือกภาพ","Select capture"))
                    .setItems(files.map{DateFormat.getDateTimeInstance().format(Date(it.lastModified()))+" · "+it.name.takeLast(12)}.toTypedArray()){_,i->
                        image=files[i];analyses=null;render()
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
            val info=all.associate{it.id to WheatTemplateInfo(it.id,it.profile,it.threshold,it.roi)}
            val overlap=HayDayWheatInspector.overlappingSlots(sets,info)
            val results=mutableListOf<WheatPlotAnalysis>()
            for((index,set) in sets.withIndex()){
                if(Thread.currentThread().isInterrupted)return@submit
                val error=HayDayWheatInspector.validate(set,info)
                val result=when{
                    !snapshot.isFile->HayDayWheatInspector.unknown(WheatUnknownReason.NO_IMAGE)
                    error!=null->HayDayWheatInspector.unknown(error)
                    index in overlap->HayDayWheatInspector.unknown(WheatUnknownReason.OVERLAPPING_PLOTS)
                    else->{
                        val evidence=mutableListOf<WheatEvidence>()
                        for(state in HayDayWheatInspector.knownStates){
                            if(Thread.currentThread().isInterrupted)return@submit
                            val id=set.idFor(state)?:continue
                            val match=runCatching{store.match(id,snapshot)}.getOrNull()?:continue
                            evidence+=WheatEvidence(state,match.score,info.getValue(id).threshold,match.found)
                        }
                        HayDayWheatInspector.classify(evidence)
                    }
                }
                results+=result
                runOnUiThread{if(token==generation&&busy&&!isDestroyed)notice(tr("ตรวจแล้ว ","Analyzed ")+(index+1)+"/6")}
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
