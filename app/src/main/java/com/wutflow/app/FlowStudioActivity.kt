package com.wutflow.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future

class FlowStudioActivity : Activity() {
    private val green = Color.rgb(30,121,83)
    private val ink = Color.rgb(16,38,33)
    private val cream = Color.rgb(241,246,242)
    private val pale = Color.rgb(216,238,226)
    private val white = Color.WHITE
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var future: Future<*>? = null
    private var generation = 0
    private var busy = false
    private var runContinuous = false
    private var farm = FarmState()
    private var gesture: GestureTrace? = null
    private var machine: FlowMachine? = null
    private var cursor: FlowCursor? = null
    private var detection: DetectionSession? = null
    private var profile = newProfile("Workflow")
    private var thai = true
    private var status = ""
    private var scroll: ScrollView? = null
    private var statusView: TextView? = null
    private var sandboxView: TextView? = null
    private var pad: GesturePad? = null
    private var editor: EditText? = null
    private lateinit var templates: CaptureStore

    private fun newProfile(name: String) = FlowProfile(UUID.randomUUID().toString(), name)
    private fun tr(th: String,en: String) = if(thai) th else en
    private fun dp(n: Int) = (n*resources.displayMetrics.density+.5f).toInt()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        thai = intent.getBooleanExtra("thai",true)
        templates = CaptureStore(applicationContext)
        profile = savedInstanceState?.getString("draft")?.let(FlowJson::decode) ?: newProfile(tr("ลำดับงานใหม่","New workflow"))
        render(false)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        syncName()
        if (FlowCompiler.validate(profile).valid) outState.putString("draft",FlowJson.encode(profile))
        super.onSaveInstanceState(outState)
    }
    override fun onPause() {
        if (busy) cancel(tr("หยุดเมื่อออกจากหน้าสตูดิโอ","Stopped when leaving Studio"))
        super.onPause()
    }
    override fun onDestroy() {
        generation++; handler.removeCallbacksAndMessages(null); future?.cancel(true); worker.shutdownNow()
        super.onDestroy()
    }
    private fun shape(color: Int, radius: Int = 12) = GradientDrawable().apply { setColor(color); cornerRadius=dp(radius).toFloat() }
    private fun col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    private fun label(s: String, size: Float = 14f, color: Int = ink) = TextView(this).apply { text=s;textSize=size;setTextColor(color);setLineSpacing(dp(2).toFloat(),1f) }
    private fun LinearLayout.block(v:View, gap:Int=6) { addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(gap)}) }
    private fun LinearLayout.cell(v:View,last:Boolean=false) { addView(v,LinearLayout.LayoutParams(0,-2,1f).apply{if(!last) marginEnd=dp(5)}) }
    private fun button(s:String, primary:Boolean=false, enabled:Boolean=true, clicked:()->Unit) = Button(this).apply {
        text=s;isAllCaps=false;textSize=12f;minimumHeight=dp(48);minHeight=dp(48);minimumWidth=0;minWidth=0
        background=shape(if(primary)green else pale,8);setTextColor(if(primary)white else ink)
        setPadding(dp(6),dp(8),dp(6),dp(8));isEnabled=enabled;alpha=if(enabled)1f else .45f;setOnClickListener{clicked()}
    }
    private fun controls(parent:LinearLayout, buttons: List<View>) {
        val line=row();buttons.forEachIndexed { i,b -> line.cell(b,i==buttons.lastIndex) };parent.block(line)
    }
    private fun card(parent:LinearLayout,title:String,content:LinearLayout.()->Unit) {
        val c=col().apply { background=shape(white);setPadding(dp(12),dp(12),dp(12),dp(12));block(label(title,18f,green));content() }
        parent.block(c,10)
    }
    private fun syncName() { editor?.let { profile=profile.copy(name=it.text.toString().trim()) } }
    private fun notice(s:String) {status=s;statusView?.text=s}
    private fun render(keepScroll:Boolean=true) {
        syncName()
        val y=if(keepScroll)scroll?.scrollY?:0 else 0
        val root=col().apply {
            setBackgroundColor(cream)
            setOnApplyWindowInsetsListener{ v,i ->
                if(Build.VERSION.SDK_INT>=30) {
                    val b=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    v.setPadding(b.left,b.top,b.right,b.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)
                };i
            }
        }
        val header=col().apply {
            setBackgroundColor(ink);setPadding(dp(14),dp(10),dp(14),dp(10))
            block(label("Flow Studio",23f,white),1)
            block(label(tr("ตัวแก้ไขลำดับ • ในเครื่องเท่านั้น","Workflow editor • local only"),12f,white),3)
            block(button(tr("กลับหน้าหลัก","Back")) { if(busy) cancel("STOPPED");finish() },0)
        }
        root.block(header,0)
        val frame=ScrollView(this).apply{isFillViewport=true};scroll=frame
        val content=col().apply{setPadding(dp(12),dp(10),dp(12),dp(12))}
        card(content,tr("โปรไฟล์","Profile")) {
            val field=EditText(this@FlowStudioActivity).apply {
                setText(profile.name);setSingleLine(true);hint=tr("ชื่อโปรไฟล์","Profile name")
                isEnabled=!busy;filters=arrayOf(android.text.InputFilter.LengthFilter(48))
            };editor=field;block(field)
            block(label(tr("โหมด: ","Mode: ") + modeName(profile.mode),14f))
            controls(this,listOf(button(tr("เปลี่ยนโหมด","Switch mode"),enabled=!busy){ switchMode() },
                button(tr("บันทึก","Save"),true,!busy){saveProfile()},
                button(tr("คลังโปรไฟล์","Library"),enabled=!busy){library()}))
            controls(this,listOf(button(tr("นำเข้า JSON","Import JSON"),enabled=!busy){importProfile()},
                button(tr("ส่งออก JSON","Export JSON"),enabled=!busy){exportProfile()}))
            block(label(tr("สตูดิโอใช้ภาพที่บันทึกในเครื่องล่าสุดเพื่ออ่านผลเท่านั้น ไม่ใช่การแตะเกมจริง",
                "Detection uses the latest saved local capture only; no real-game gestures."),12f),0)
        }
        card(content,tr("ลำดับขั้นตอน","Ordered nodes")) {
            block(label(tr("แก้ไข / เลื่อนขึ้นลง / ลบ • กลุ่มสามารถเพิ่มขั้นย่อยได้","Edit / move / delete • add child nodes inside groups"),12f))
            renderNodes(this,profile.nodes,emptyList(),0)
            block(button(tr("+ เพิ่มขั้น","Add node"),true,!busy){chooseNew(emptyList())},0)
        }
        card(content,tr("ควบคุมการทำงาน","Execution")) {
            statusView=label(status.ifBlank{tr("พร้อม","Ready")},14f,green);block(statusView!!)
            controls(this,listOf(button(tr("Dry run","Dry run"),enabled=!busy){preview()},
                button(tr("ทีละขั้น","Step"),enabled=!busy){run(false)},
                button(tr("รัน","Run"),true,!busy){run(true)}))
            controls(this,listOf(button(tr("หยุดทันที","Stop"),enabled=busy){cancel(tr("หยุดแล้ว","Stopped"))},
                button(tr("เริ่มสถานะใหม่","Reset session"),enabled=!busy){
                    farm=FarmState();gesture=null;invalidateCursor();status="";render()
                }))
            sandboxView=label(sandboxStatus(),13f);block(sandboxView!!)
            if(profile.mode==FlowMode.SANDBOX) {
                block(label(tr("พื้นที่ทดสอบ Tap/Swipe ในแอปเท่านั้น","Local tap/swipe demonstration pad"),12f))
                pad=GesturePad(this@FlowStudioActivity).apply{trace=gesture;contentDescription=tr("พื้นที่แสดงพิกัดจำลอง","Virtual coordinate preview")}
                addView(pad,LinearLayout.LayoutParams(-1,dp(120)))
            }else pad=null
        }
        frame.addView(content,android.widget.FrameLayout.LayoutParams(-1,-2));root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root);root.requestApplyInsets();frame.post{frame.scrollTo(0,y)}
    }
    private fun modeName(mode:FlowMode)=if(mode==FlowMode.SANDBOX)tr("ฟาร์มจำลอง","Sandbox")else tr("อ่านอย่างเดียว","Observe only")
    private fun switchMode(){
        syncName();val next=profile.copy(mode=if(profile.mode==FlowMode.SANDBOX)FlowMode.OBSERVE_ONLY else FlowMode.SANDBOX)
        applyProfile(next)
    }
    private fun applyProfile(next:FlowProfile):Boolean {
        if(busy)return false
        val check=FlowCompiler.validate(next)
        if(!check.valid){notice(check.message.orEmpty());Toast.makeText(this,status,Toast.LENGTH_LONG).show();return false}
        // Clear old editor reference before rendering a new profile/name.
        profile=next;editor=null;editorChanged();render();return true
    }
    private fun editorChanged(){ invalidateCursor();status="" }
    private fun invalidateCursor(){machine=null;cursor=null;detection=null}
    private fun nested(nodes:List<FlowNode>,path:List<Int>,change:(List<FlowNode>)->List<FlowNode>):List<FlowNode>{
        if(path.isEmpty())return change(nodes)
        val at=path.first()
        return nodes.mapIndexed { index,node ->
            if(index!=at)node else when(node){
                is FlowNode.If -> node.copy(children=nested(node.children,path.drop(1),change))
                is FlowNode.Repeat -> node.copy(children=nested(node.children,path.drop(1),change))
                else -> node
            }
        }
    }
    private fun mutate(path:List<Int>,change:(List<FlowNode>)->List<FlowNode>){
        syncName();applyProfile(profile.copy(nodes=nested(profile.nodes,path,change)))
    }
    private fun renderNodes(parent:LinearLayout,nodes:List<FlowNode>,path:List<Int>,depth:Int){
        nodes.forEachIndexed{ i,node ->
            val item=col().apply {
                background=shape(if(depth%2==0)cream else pale,8)
                setPadding(dp(8),dp(7),dp(8),dp(7))
                block(label("${(path+i).joinToString("."){(it+1).toString()}}  ${nodeLabel(node)}",14f))
                controls(this,listOf(button(tr("แก้ไข","Edit"),enabled=!busy){
                    editNode(node){next->mutate(path){xs->xs.mapIndexed{j,x->if(i==j)next else x}}}
                },button("↑",enabled=!busy&&i>0){mutate(path){xs->xs.toMutableList().apply{add(i-1,removeAt(i))}}},
                    button("↓",enabled=!busy&&i<nodes.lastIndex){mutate(path){xs->xs.toMutableList().apply{add(i+1,removeAt(i))}}},
                    button(tr("ลบ","Delete"),enabled=!busy){mutate(path){xs->xs.filterIndexed{j,_->j!=i}}}))
                val children=when(node){is FlowNode.If->node.children;is FlowNode.Repeat->node.children;else->null}
                if(children!=null){
                    renderNodes(this,children,path+i,depth+1)
                    block(button(tr("+ ขั้นย่อย","Add child"),enabled=!busy){chooseNew(path+i)},0)
                }
            };parent.block(item,7)
        }
    }
    private fun farmLabel(a:FarmAction)=when(a){
        FarmAction.PLANT->tr("ปลูกข้าว","Plant")
        FarmAction.WAIT->tr("เดินรอบฟาร์ม","Farm turn")
        FarmAction.HARVEST->tr("เก็บเกี่ยว","Harvest")
        FarmAction.MAKE_FEED->tr("ผลิตอาหาร","Make feed")
        FarmAction.FEED_HEN->tr("ให้อาหารไก่","Feed hen")
        FarmAction.COLLECT_EGG->tr("เก็บไข่","Collect egg")
        FarmAction.SELL_EGG->tr("ขายไข่","Sell egg")
    }
    private fun factLabel(f:FarmFact)=when(f){
        FarmFact.STORAGE_FREE->tr("คลังมีที่ว่าง","Storage has space")
        FarmFact.CROP_READY->tr("พืชพร้อมเก็บ","Crop ready")
        FarmFact.FEED_AVAILABLE->tr("มีอาหารสัตว์","Feed available")
        FarmFact.EGG_READY->tr("ไข่พร้อมเก็บ","Egg ready")
        FarmFact.HEN_HUNGRY->tr("ไก่หิว","Hen hungry")
    }
    private fun predicateLabel(p:FlowPredicate)=when(p){
        is FlowPredicate.Farm->factLabel(p.fact)+" = "+if(p.expected)tr("ใช่","Yes")else tr("ไม่ใช่","No")
        is FlowPredicate.Template->p.templateId+" = "+if(p.expected)tr("พบ","Found")else tr("ไม่พบ","Not found")
    }
    private fun nodeLabel(n:FlowNode)=when(n){
        is FlowNode.Action->farmLabel(n.action)
        is FlowNode.Wait->tr("รอ ","Wait ")+n.milliseconds+" ms"
        is FlowNode.Tap->"Tap (${n.x}, ${n.y})"
        is FlowNode.Swipe->"Swipe (${n.x}, ${n.y}) → (${n.endX}, ${n.endY}) · ${n.milliseconds} ms"
        is FlowNode.Detect->tr("ตรวจเทมเพลต ","Detect ")+n.templateId
        is FlowNode.If->tr("ถ้า ","If ")+predicateLabel(n.predicate)
        is FlowNode.Repeat->tr("ทำซ้ำ ","Repeat ")+n.times
    }
    private fun chooseNew(path:List<Int>){
        val candidates=mutableListOf<FlowNode>(FlowNode.Wait(500),FlowNode.Detect("template"))
        if(profile.mode==FlowMode.SANDBOX)candidates.addAll(0,listOf(FlowNode.Action(FarmAction.PLANT),FlowNode.Tap(500,500),FlowNode.Swipe(200,500,800,500,300)))
        if(path.size<FlowLimits.MAX_DEPTH)candidates.addAll(listOf(
            FlowNode.If(if(profile.mode==FlowMode.SANDBOX)FlowPredicate.Farm(FarmFact.CROP_READY)else FlowPredicate.Template("template"),emptyList()),
            FlowNode.Repeat(2,emptyList())))
        AlertDialog.Builder(this).setTitle(tr("เลือกประเภทขั้น","Choose node type"))
            .setItems(candidates.map{nodeLabel(it)}.toTypedArray()){_,which->editNode(candidates[which]){n->mutate(path){it+n}}}.show()
    }
    private fun editNode(node:FlowNode,done:(FlowNode)->Unit){
        when(node){
            is FlowNode.Action->AlertDialog.Builder(this).setTitle(tr("งานในฟาร์มจำลอง","Sandbox action"))
                .setItems(FarmAction.entries.map(::farmLabel).toTypedArray()){_,i->done(FlowNode.Action(FarmAction.entries[i]))}.show()
            is FlowNode.Wait->numbers(listOf("ms"),listOf(node.milliseconds),listOf(100..10_000)){done(FlowNode.Wait(it[0]))}
            is FlowNode.Tap->numbers(listOf("X 0..1000","Y 0..1000"),listOf(node.x,node.y),List(2){0..1000}){done(FlowNode.Tap(it[0],it[1]))}
            is FlowNode.Swipe->numbers(listOf("X","Y","End X","End Y","ms"),listOf(node.x,node.y,node.endX,node.endY,node.milliseconds),List(4){0..1000}+listOf(100..2000)){
                done(FlowNode.Swipe(it[0],it[1],it[2],it[3],it[4]))
            }
            is FlowNode.Detect->chooseTemplate{done(FlowNode.Detect(it))}
            is FlowNode.Repeat->numbers(listOf(tr("จำนวนครั้ง","Repetitions")),listOf(node.times),listOf(1..5)){done(node.copy(times=it[0]))}
            is FlowNode.If->choosePredicate{done(node.copy(predicate=it))}
        }
    }
    private fun numbers(names:List<String>,values:List<Int>,ranges:List<IntRange>,done:(List<Int>)->Unit){
        val box=col().apply{setPadding(dp(18),dp(4),dp(18),dp(4))}
        val fields=names.mapIndexed{i,name->EditText(this).apply{
            hint=name;inputType=InputType.TYPE_CLASS_NUMBER;setText(values[i].toString());box.block(label(name,12f));box.block(this)
        }}
        val dialog=AlertDialog.Builder(this).setTitle(tr("ตั้งค่า","Parameters")).setView(box)
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).create()
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val nums=fields.map{it.text.toString().toIntOrNull()}
                val bad=nums.indices.firstOrNull{nums[it]==null||nums[it]!! !in ranges[it]}
                if(bad!=null)fields[bad].error="${ranges[bad].first} – ${ranges[bad].last}"
                else{dialog.dismiss();done(nums.map{it!!})}
            }
        };dialog.show()
    }
    private fun chooseTemplate(done:(String)->Unit){
        // File-backed template list and image matching remain off the UI thread.
        val g=generation
        worker.execute{
            val available=runCatching{templates.templates()}.getOrElse{emptyList()}
            runOnUiThread {
                if(g!=generation||isFinishing||isDestroyed||busy)return@runOnUiThread
                if(available.isEmpty()){Toast.makeText(this,tr("ยังไม่มีเทมเพลตจาก Capture Studio","No Capture Studio templates yet"),Toast.LENGTH_LONG).show();return@runOnUiThread}
                AlertDialog.Builder(this).setTitle(tr("เลือกเทมเพลต","Choose template"))
                    .setItems(available.map{it.profile+" · "+it.name}.toTypedArray()){_,i->done(available[i].id)}.show()
            }
        }
    }
    private fun choosePredicate(done:(FlowPredicate)->Unit){
        fun truth(foundLabel:String,absentLabel:String,accept:(Boolean)->Unit){
            AlertDialog.Builder(this).setTitle(tr("เงื่อนไขที่ต้องการ","Expected condition")).setItems(arrayOf(foundLabel,absentLabel)){_,i->accept(i==0)}.show()
        }
        if(profile.mode==FlowMode.OBSERVE_ONLY){
            chooseTemplate{id->truth(tr("พบ","Found"),tr("ไม่พบ","Not found")){v->done(FlowPredicate.Template(id,v))}}
            return
        }
        AlertDialog.Builder(this).setTitle(tr("ชนิดข้อมูล","Condition source"))
            .setItems(arrayOf(tr("ข้อมูลฟาร์มจำลอง","Sandbox fact"),tr("ภาพเทมเพลตที่บันทึก","Saved template"))){_,i->
                if(i==0)AlertDialog.Builder(this).setTitle(tr("เลือกข้อมูล","Choose fact"))
                    .setItems(FarmFact.entries.map(::factLabel).toTypedArray()){_,j->truth(tr("ใช่","Yes"),tr("ไม่ใช่","No")){v->done(FlowPredicate.Farm(FarmFact.entries[j],v))}}.show()
                else chooseTemplate{id->truth(tr("พบ","Found"),tr("ไม่พบ","Not found")){v->done(FlowPredicate.Template(id,v))}}
            }.show()
    }

    private fun prefs()=getSharedPreferences("flow_profile_library_v1",Context.MODE_PRIVATE)
    private fun allProfiles()=prefs().all.entries.mapNotNull { (_,value)->(value as? String)?.let(FlowJson::decode) }.sortedBy{it.name.lowercase()}
    private fun saveProfile(){
        syncName()
        val data=runCatching{FlowJson.encode(profile)}.getOrNull()
        if(data==null){notice(tr("โปรไฟล์ไม่ถูกต้อง","Invalid profile"));return}
        if(!prefs().contains(profile.id)&&allProfiles().size>=FlowLimits.MAX_PROFILES){notice(tr("คลังเต็ม 24 โปรไฟล์","Library full (24 profiles)"));return}
        prefs().edit().putString(profile.id,data).apply();notice(tr("บันทึกแล้ว","Saved"))
    }
    private fun library(){
        syncName();val entries=allProfiles();val captions=listOf(tr("+ สร้างใหม่","Create new"))+entries.map{it.name+" · "+modeName(it.mode)}
        AlertDialog.Builder(this).setTitle(tr("คลังโปรไฟล์ในเครื่อง","Local profile library"))
            .setItems(captions.toTypedArray()){_,i->
                if(i==0){applyProfile(newProfile(tr("ลำดับงานใหม่","New workflow")));return@setItems}
                val selected=entries[i-1]
                AlertDialog.Builder(this).setTitle(selected.name).setItems(arrayOf(tr("โหลด","Load"),tr("ทำสำเนา","Duplicate"),tr("ลบ","Delete"))){_,j->
                    when(j){
                        0->applyProfile(selected)
                        1->applyProfile(selected.copy(id=UUID.randomUUID().toString(),name=(selected.name+" copy").take(48)))
                        else->AlertDialog.Builder(this).setTitle(tr("ลบโปรไฟล์นี้หรือไม่?","Delete this profile?"))
                            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->
                                prefs().edit().remove(selected.id).apply();notice(tr("ลบจากคลังแล้ว","Removed from library"))
                            }.show()
                    }
                }.show()
            }.show()
    }
    private fun importProfile(){
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE);type="application/json"
        },IMPORT)
    }
    private fun exportProfile(){
        syncName();if(!FlowCompiler.validate(profile).valid){notice(tr("โปรไฟล์ไม่ถูกต้อง","Invalid profile"));return}
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
            addCategory(Intent.CATEGORY_OPENABLE);type="application/json";putExtra(Intent.EXTRA_TITLE,"wutflow-profile.json")
        },EXPORT)
    }
    @Deprecated("Uses Storage Access Framework on API 26+ without storage permission")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(resultCode!=RESULT_OK)return
        val uri=data?.data?:return
        if(requestCode==IMPORT){
            worker.execute{
                val incoming=runCatching{
                    contentResolver.openInputStream(uri)?.use{input->
                        val b=ByteArrayOutputStream();val chunk=ByteArray(4096)
                        while(true){val n=input.read(chunk);if(n<0)break;if(b.size()+n>FlowLimits.MAX_PROFILE_BYTES)error("Profile too large");b.write(chunk,0,n)}
                        FlowJson.decode(b.toString(Charsets.UTF_8.name()))
                    }
                }.getOrNull()
                runOnUiThread{
                    if(isFinishing||isDestroyed)return@runOnUiThread
                    if(incoming==null)notice(tr("ไฟล์ไม่ถูกต้องหรือเกินขีดจำกัด","Invalid or oversized file"))
                    else{
                        // Import is a new draft, never silently overwrites an existing saved profile ID.
                        applyProfile(incoming.copy(id=UUID.randomUUID().toString()))
                        notice(tr("นำเข้าแล้ว — กดบันทึกเพื่อเก็บในคลัง","Imported — save to keep in library"))
                    }
                }
            }
        }else if(requestCode==EXPORT){
            val snapshot=profile
            worker.execute{
                val result=runCatching{
                    contentResolver.openOutputStream(uri)?.use{it.write(FlowJson.encode(snapshot).toByteArray(Charsets.UTF_8))}
                        ?:error("Unable to write")
                }
                runOnUiThread{if(!isDestroyed)notice(if(result.isSuccess)tr("ส่งออกแล้ว","Exported")else tr("ส่งออกไม่สำเร็จ","Export failed"))}
            }
        }
    }

    private inner class DetectionSession {
        private var capture:File?=null
        private var initialized=false
        private val cache=mutableMapOf<String,Boolean?>()
        fun detect(id:String):Boolean?{
            if(!initialized){capture=runCatching{templates.lastCapture()}.getOrNull();initialized=true}
            if(cache.containsKey(id))return cache[id]
            val result=capture?.takeIf{it.isFile}?.let{file->runCatching{templates.match(id,file)?.found}.getOrNull()}
            cache[id]=result
            return result
        }
    }
    private fun sandboxStatus()=tr("ฟาร์มจำลอง: ข้าว ","Sandbox: wheat ")+farm.wheat+
        tr(" • อาหาร "," • feed ")+farm.feed+tr(" • ไข่ "," • eggs ")+farm.eggs+tr(" • เหรียญ "," • coins ")+farm.coins
    private fun statusText(c:FlowCursor,total:Int)=tr("ขั้น ","Steps ")+c.executed+"/"+total+
        " · "+c.status.name+" · "+c.lastMessage
    private fun preview(){
        syncName();val validation=FlowCompiler.validate(profile)
        if(!validation.valid){notice(validation.message.orEmpty());return}
        val engine=FlowMachine(profile);val localFarm=farm;val localGesture=gesture
        val d=DetectionSession();busy=true;generation++;val token=generation;render()
        future=worker.submit{
            val result=engine.preview(engine.initial(localFarm,localGesture),d::detect){Thread.currentThread().isInterrupted}
            runOnUiThread{
                if(token!=generation||isDestroyed)return@runOnUiThread
                busy=false;status=tr("Dry run, ฟาร์มไม่เปลี่ยน: ","Dry run, farm unchanged: ")+statusText(result,engine.instructionCount);render()
            }
        }
    }
    private fun run(continuous:Boolean){
        syncName();val validation=FlowCompiler.validate(profile)
        if(!validation.valid){notice(validation.message.orEmpty());return}
        if(machine==null||cursor?.status!=FlowStatus.RUNNING){
            machine=FlowMachine(profile);cursor=machine!!.initial(farm,gesture);detection=DetectionSession()
        }
        busy=true;runContinuous=continuous;generation++;render();advance(generation)
    }
    private fun advance(token:Int){
        if(token!=generation||!busy||isDestroyed)return
        val engine=machine?:return
        val current=cursor?:return
        val d=detection?:return
        if(current.status!=FlowStatus.RUNNING){finishRun(engine,current);return}
        future=worker.submit{
            val next=engine.step(current,d::detect)
            runOnUiThread{
                if(token!=generation||isDestroyed||!busy)return@runOnUiThread
                cursor=next;farm=next.farm;gesture=next.gesture
                notice(statusText(next,engine.instructionCount));sandboxView?.text=sandboxStatus();pad?.trace=gesture;pad?.invalidate()
                val after=Runnable{
                    if(token!=generation||!busy)return@Runnable
                    if(runContinuous&&next.status==FlowStatus.RUNNING)advance(token)else finishRun(engine,next)
                }
                // A user can stop during each wait; no sleeps on the UI thread.
                handler.postDelayed(after,next.waitMs.toLong().coerceAtLeast(if(runContinuous)100L else 0L))
            }
        }
    }
    private fun finishRun(engine:FlowMachine,next:FlowCursor){
        busy=false;status=statusText(next,engine.instructionCount);render()
    }
    private fun cancel(message:String){
        generation++;handler.removeCallbacksAndMessages(null);future?.cancel(true);busy=false
        cursor=cursor?.let{machine?.stop(it)};invalidateCursor();notice(message);render()
    }
    private class GesturePad(context:Context):View(context){
        var trace:GestureTrace?=null
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas);canvas.drawColor(Color.rgb(16,38,33))
            paint.color=Color.rgb(54,88,73);paint.strokeWidth=1f
            for(i in 1..3){canvas.drawLine(width*i/4f,0f,width*i/4f,height.toFloat(),paint);canvas.drawLine(0f,height*i/4f,width.toFloat(),height*i/4f,paint)}
            val t=trace?:return;val x=t.x/1000f*width;val y=t.y/1000f*height
            val ex=t.endX/1000f*width;val ey=t.endY/1000f*height
            paint.color=Color.rgb(245,201,121);paint.strokeWidth=4f
            if(t.swipe)canvas.drawLine(x,y,ex,ey,paint)
            canvas.drawCircle(x,y,9f,paint);if(t.swipe)canvas.drawCircle(ex,ey,9f,paint)
        }
    }
    companion object {private const val IMPORT=8101;private const val EXPORT=8102}
}
