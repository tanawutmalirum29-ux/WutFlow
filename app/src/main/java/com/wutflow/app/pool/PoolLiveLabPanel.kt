package com.wutflow.app.pool

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.wutflow.app.OverlayPanelViews
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** A private, picture-only lab. The controller exposes result revisions
 * without depending on touch coordinates. Phase 04 can share the profile
 * commands; the normal game tracker and recording remain untouched. */
internal class PoolLiveLabPanel(
    context:Context,private val ui:OverlayPanelViews,private val edits:PoolLiveEdits,
    private val save:(PoolPhysicsProfile,(Boolean)->Unit)->Unit,private val startCapture:()->Unit,
    private val replayIndex:(Int)->JSONArray,private val replayShot:(String,PoolPhysicsProfile,PoolPhysicsProfile)->JSONObject?,
    private val applyDevice:(PoolPhysicsProfile,(Boolean)->Unit)->Unit={_,done->done(false)},
    private val deviceValues:Map<String,Double> = emptyMap(),
    private val followGlobal:(String,(Boolean)->Unit)->Unit={_,done->done(false)},
    private val captureEnabled:()->Boolean={false}, private val setCapture:(Boolean)->Unit={}
):LinearLayout(context) {
    private val worker=Executors.newSingleThreadExecutor()
    private val core=PoolLivePreview()
    private val main=Handler(Looper.getMainLooper())
    private val freshness=PoolLabFreshness(android.os.SystemClock::elapsedRealtime)
    private val expireLive=Runnable {
        if(!closed&&!frozen&&!freshness.current(false)){frame=null;lastInput=null;request()}
    }
    @Volatile private var closed=false
    @Volatile private var remoteEnabled=false
    @Volatile private var lastResult:LivePreviewResult?=null
    @Volatile private var lastResultRevision=-1L
    private data class BoardObservation(val json:String,val receivedMs:Long,val stationary:Boolean)
    @Volatile private var observedBoard:BoardObservation?=null
    private fun boardJson(f:FocusFrame,stationary:Boolean,issue:String,powerPct:Int):JSONObject {
        val d=f.detection
        return JSONObject().put("frameId","elapsed:${f.ms}:${f.index}").put("capturedMs",f.ms)
            .put("source","ANDROID_GAME_CAPTURE").put("units","H").put("stationary",stationary)
            .put("issue",issue).put("complete",d.ready&&!d.missingBlockers&&issue=="OK")
            .put("tablePx",JSONArray(listOf(d.table.l,d.table.t,d.table.r,d.table.b)))
            .put("pockets",JSONArray(d.pockets.map{JSONArray(listOf(it.x,it.y))}))
            .put("balls",JSONArray(d.balls.filterNot{it.remembered}.map{b->
                JSONObject().put("number",b.number?.takeIf{b.confidence>=.74}?:JSONObject.NULL)
                    .put("displayNumber",b.displayNumber?:JSONObject.NULL)
                    .put("x",b.center.x).put("y",b.center.y).put("radius",b.radius).put("confidence",b.confidence)
            }))
            .put("cueAngle",d.ui.cueAngle?.takeIf{it.isFinite()}?:JSONObject.NULL).put("aimAngle",d.ui.aimAngle?.takeIf{it.isFinite()}?:JSONObject.NULL)
            .put("power",d.ui.power?.takeIf{it.isFinite()}?:JSONObject.NULL)
            .put("powerPct",powerPct).put("aimDeg",PoolFocus.previewHeading(d)?.takeIf{it.isFinite()}?:JSONObject.NULL)
            .put("spin",d.ui.spin?.takeIf{it.x.isFinite()&&it.y.isFinite()}?.let{JSONArray(listOf(it.x,it.y))}?:JSONObject.NULL)
    }
    fun observeBoard(f:FocusFrame?,stationary:Boolean,issue:FrameIssue,powerPct:Int) {
        if(closed||!remoteEnabled)return
        if(f==null||issue==FrameIssue.OVERLAY){observedBoard=null;return}
        val now=android.os.SystemClock.elapsedRealtime()
        if(observedBoard?.let{it.stationary==stationary&&now-it.receivedMs<60}==true)return
        observedBoard=BoardObservation(boardJson(f,stationary,issue.name,powerPct).toString(),now,stationary)
    }
    fun remoteBoard():JSONObject? {
        if(closed)return null
        remoteEnabled=true
        val b=observedBoard?:return null
        val age=android.os.SystemClock.elapsedRealtime()-b.receivedMs
        if(age !in 0..1500)return null
        return JSONObject(b.json).put("ageMs",age)
    }
    private var busy=false
    private var serial=0L
    private var pending=false
    @Volatile private var frozen=false
    @Volatile private var frame:FocusFrame?=null
    private var percent=50
    private var lastInput:Detection?=null
    private var lastLiveAt=0L
    private val delay=Runnable { dispatch() }
    private val resultText=ui.note("รอภาพโต๊ะที่นิ่ง")
    private val profileText=ui.note("",true)
    private val valueInfo=ui.note("")
    private val recommendationText=ui.note("เปิดโต๊ะเต็ม แล้วยิงเพื่อเก็บข้อมูล • จะตรวจช็อตล่าสุดอัตโนมัติ")
    private val shotStatus=ui.note("กำลังอ่านรายการช็อตในเครื่อง…",true)
    private var lastAutoShot:String?=null
    private var autoScanScheduled=false
    fun requestLatestEvidence(){main.postDelayed({if(!closed&&isAttachedToWindow)autoEvidence()},250)}
    private fun autoEvidence() {
        if(closed||autoScanScheduled||evidenceBusy)return
        autoScanScheduled=true
        evidenceWorker.execute {
            val id=runCatching{replayIndex(1).optJSONObject(0)?.optString("shot_id") ?: "EMPTY"}.getOrDefault("UNAVAILABLE")
            main.post {
                autoScanScheduled=false
                if(!closed && isAttachedToWindow && id!=lastAutoShot) {
                    lastAutoShot=id;evidence(true)
                }
            }
        }
    }
    private var recommendation:FormulaSuggestion?=null
    private var evidenceForDigest:String?=null
    private var evidenceSummary:String?=null
    private lateinit var trySuggestion:View
    private lateinit var minus:View
    private lateinit var plus:View
    private var evidenceBusy=false
    private val evidenceWorker=Executors.newSingleThreadExecutor()
    private val evidenceBoard=FormulaReplayBoard(context)
    private val board=LiveCompareBoard(context)
    private val field=EditText(context).apply {
        inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        setTextColor(Color.WHITE);textSize=16f;setSingleLine(true)
        contentDescription="ค่าฟิสิกส์ทดลอง"
    }
    private val params=Spinner(context)
    private val groups=Spinner(context)
    private var groupParams=PoolParameter.writable
    private var current=groupParams.first()
    private lateinit var apply:View
    private lateinit var undo:View
    private lateinit var redo:View
    private lateinit var restore:View
    private lateinit var saveButton:View
    private lateinit var reset:View
    private lateinit var freeze:android.widget.Button
    private val groupNames=listOf("ค่าที่ปรับได้","ทั้งหมด")+PoolGroup.entries.map { it.thaiName() }
    private fun add(v:View,h:Int=-2) { addView(v,LayoutParams(-1,h).apply { topMargin=dp(4) }) }
    private fun dp(v:Int)=(resources.displayMetrics.density*v).toInt()
    private fun row(vararg views:View) { add(LinearLayout(context).apply {
        orientation=HORIZONTAL
        views.forEach { addView(it,LayoutParams(0,-2,1f).apply { marginEnd=dp(2) }) }
    }) }
    private fun button(text:String,action:()->Unit)=ui.button(text,OverlayPanelViews.SURFACE,action)
    private fun adapter(labels:List<String>)=object:ArrayAdapter<String>(context,android.R.layout.simple_spinner_item,labels){
        init{setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)}
        override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup):View =
            super.getView(position,convertView,parent).also{(it as? android.widget.TextView)?.setTextColor(Color.WHITE)}
        override fun getDropDownView(position:Int,convertView:View?,parent:android.view.ViewGroup):View =
            super.getDropDownView(position,convertView,parent).also{
                (it as? android.widget.TextView)?.setTextColor(Color.WHITE);it.setBackgroundColor(OverlayPanelViews.SURFACE)
            }
    }
        .apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
    private fun formatValue(v:Double)=java.math.BigDecimal.valueOf(v).setScale(5,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    private fun selectOne(p:PoolParameter) {
        current=p
        val before=p.value(edits.base.model)
        val v=p.value(edits.snapshot().model)
        valueInfo.text="${p.thaiName()} • ${p.thaiUnit()}\nเดิม ${formatValue(before)} · ทดลอง ${formatValue(v)}"+
            (p.range?.let { "\nช่วง ${it.start}–${it.endInclusive}" } ?: " · อ่านอย่างเดียว")+"\n"+p.adjustmentHint()
        field.isEnabled=p.editable
        field.setText(formatValue(v))
        apply.isEnabled=p.editable
        minus.isEnabled=p.editable;plus.isEnabled=p.editable
        recommendation=null
        trySuggestion.isEnabled=false
    }
    private fun step(direction:Int) {
        val v=current.stepped(current.value(edits.snapshot().model),direction)?:return
        edits.set(current.id,v);refresh();request()
    }
    private fun evidence(suggest:Boolean) {
        if(evidenceBusy)return
        val p=current
        val candidate=edits.snapshot().profile
        val revision=edits.revision()
        evidenceBusy=true
        recommendation=null;trySuggestion.isEnabled=false
        if(suggest)recommendationText.text="กำลังตรวจช็อตจริงเพื่อหาแนวทางปรับค่า…"
        else recommendationText.text="กำลังทดสอบช็อตจริงล่าสุด…"
        shotStatus.text="กำลังตรวจข้อมูลช็อตจริง…"
        evidenceWorker.execute {
            val answer=runCatching {
                val index=replayIndex(if(suggest)16 else 1)
                val ids=(0 until index.length()).map{index.getJSONObject(it)}
                val count=ids.size;val snapshots=ids.count{it.optBoolean("has_snapshot")}
                main.post{if(!closed)shotStatus.text="พบ $count ช็อต • มีภาพคำนวณก่อนยิง $snapshots ช็อต"}
                if(suggest) {
                    val result=PoolFormulaAdvisor.suggestAny(p,candidate,ids,replayShot)
                    Triple(result.first,result.second,null)
                } else {
                    val latest=ids.firstOrNull()
                    val r=latest?.let { replayShot(it.getString("shot_id"),edits.base.profile,candidate) }
                    Triple(null,PoolFormulaAdvisor.replayText(r),r)
                }
            }
            main.post {
                evidenceBusy=false
                if(closed)return@post
                if(edits.revision()!=revision || current!=p) {
                    recommendationText.text="ค่าเปลี่ยนระหว่างคำนวณ • กรุณาทดสอบใหม่"
                    return@post
                }
                answer.onSuccess { (proposal,label,replay) ->
                    recommendation=proposal;recommendationText.text=label
                    shotStatus.text=shotStatus.text.toString()+if(proposal!=null)" • มีค่าที่แนะนำ" else if(suggest)" • ยังไม่มีค่าที่แนะนำ (ดูเหตุผลด้านล่าง)" else " • ทวนผลล่าสุดแล้ว"
                    if(!suggest) { evidenceSummary=label;evidenceForDigest=candidate.digest }
                    trySuggestion.isEnabled=proposal!=null
                    evidenceBoard.set(replay)
                }.onFailure { recommendationText.text="อ่านข้อมูลช็อตจริงไม่ได้ • ลองใหม่" }
            }
        }
    }
    private fun refresh() {
        val p=edits.snapshot().profile
        profileText.text="WP ${p.model.version} · สูตร ${p.model.formulaVersion ?: "ในแอป"} · revision ${p.revision}\nสีฟ้าเดิม / สีส้มทดลอง · ${PoolParameter.writable.size}/${PoolParameter.entries.size} ค่าแก้ได้"
        undo.isEnabled=edits.canUndo;redo.isEnabled=edits.canRedo
        restore.isEnabled=edits.hasSaved&&!closed
        saveButton.isEnabled=p.origin==PhysicsOrigin.EXPERIMENT
        reset.isEnabled=p.origin==PhysicsOrigin.EXPERIMENT
        selectOne(current)
    }
    init {
        orientation=VERTICAL
        isFocusableInTouchMode=true
        add(ui.note("ปรับสูตรฟิสิกส์ • ทดลอง A/B ก่อนใช้ค่าในเครื่อง",true))
        add(profileText)
        add(android.widget.CheckBox(context).apply {
            text="เก็บตัวเลขช็อตในเครื่องเท่านั้น (ไม่อัด/ไม่ส่ง)"
            setTextColor(Color.WHITE);isChecked=captureEnabled()
            setOnCheckedChangeListener { _,on->setCapture(on) }
        })
        add(shotStatus)
        add(board,dp(132)); add(resultText)
        freeze=button("พักภาพ") {
            synchronized(this) {
                if(!frozen && (frame==null||!freshness.current(false))) { resultText.text="ยังไม่มีภาพที่นิ่งใหม่ให้พัก";return@button }
                frozen=!frozen
                freeze.text=if(frozen)"กลับภาพสด" else "พักภาพ"
                if(!frozen) { freshness.invalidate();frame=null;lastInput=null;request() }
                else if(frame!=null)request()
            }
        }
        row(freeze,button("กลับโต๊ะ • ยิงเก็บข้อมูล",startCapture))
        groups.adapter=adapter(groupNames)
        params.adapter=adapter(groupParams.map { it.thaiName() })
        add(groups);add(params);add(valueInfo)
        apply=button("ปรับและทำนาย") {
            val value=field.text.toString().trim().toDoubleOrNull()
            if(value==null) resultText.text="ใส่ตัวเลขให้ถูกต้อง"
            else try {
                if(field.text.toString().trim()!=formatValue(current.value(edits.snapshot().model)))edits.set(current.id,value)
                refresh(); request()
            }
            catch(e:IllegalArgumentException) { resultText.text="ค่าไม่อยู่ในช่วงที่รองรับ" }
        }
        minus=button("−"){step(-1)}.apply{contentDescription="ลดค่า"}
        plus=button("+"){step(1)}.apply{contentDescription="เพิ่มค่า"}
        row(minus,field,plus,apply)
        row(button("AI แนะนำค่า"){evidence(true)},button("ทดสอบกับช็อตจริงล่าสุด"){evidence(false)})
        add(recommendationText)
        add(evidenceBoard,dp(132))
        trySuggestion=button("ใช้ค่าที่แนะนำในชุดทดลอง") {
            val next=recommendation?:return@button
            if(next.sourceDigest==edits.snapshot().profile.digest) {
                edits.set(next.parameter.id,next.value);refresh();request()
                evidenceSummary=next.evidence;evidenceForDigest=edits.snapshot().profile.digest
                recommendationText.text="ปรับ ${next.parameter.thaiName()} เป็น ${next.value} ในชุดทดลองแล้ว • ยังไม่ได้เปลี่ยนสูตรจริง • กด AI แนะนำค่า อีกครั้งเพื่อจูนต่อ\n"+next.evidence
            }
        }
        add(trySuggestion)
        undo=button("ย้อนค่า"){ edits.undo();refresh();request() }
        redo=button("ทำซ้ำ"){ edits.redo();refresh();request() }
        reset=button("คืนเดิม"){ edits.reset();refresh();request() }
        row(undo,redo,reset)
        restore=button("โหลดทดลอง"){ edits.resumeSaved();refresh();request() }
        saveButton=button("เก็บชุดทดลอง") {
            val profile=edits.snapshot().profile
            saveButton.isEnabled=false
            save(profile) { ok ->
                if(!closed) {
                    if(ok)edits.saved(profile)
                    refresh();resultText.text=if(ok)"เก็บชุดทดลองในเครื่องแล้ว ไม่ทับค่าจริง" else "บันทึกไม่ได้ หรือค่าฐานเปลี่ยน"
                }
            }
        }
        row(restore,saveButton)
        add(button("ใช้ค่าที่แก้ในเครื่องนี้") {
            val p=edits.snapshot().profile
            if(p.origin!=PhysicsOrigin.EXPERIMENT) {
                recommendationText.text="ยังไม่มีค่าที่แก้จากสูตรเดิม";return@button
            }
            applyDevice(p) { ok ->
                if(!closed)recommendationText.text=if(ok)"ใช้เฉพาะค่าที่แก้ในเครื่องนี้แล้ว • สูตรคงเหลือจะตาม GitHub • มีผลช็อตถัดไปเมื่อโต๊ะนิ่ง" else "ฐานสูตรเปลี่ยน • เปิดหน้าปรับสูตรใหม่ก่อน"
            }
        })
        add(button("ให้ค่าที่เลือกกลับไปตาม GitHub") {
            val id=current.id
            if(!current.editable)return@button
            followGlobal(id){ok->if(!closed)recommendationText.text=if(ok)"ยกเลิกค่าของเครื่องสำหรับ $id แล้ว • เปิดหน้าปรับสูตรใหม่เพื่อดูฐานล่าสุด" else "ยังคืนค่าไม่ได้"}
        })
        add(button("คัดลอกสูตรที่ปรับล่าสุดทั้งหมด (JSON)") {
            val p=edits.snapshot().profile
            val values=JSONObject();val changes=JSONObject()
            for(v in PoolParameter.entries) {
                val value=v.value(p.model);values.put(v.id,value)
                if(v.editable && value.toBits()!=v.value(edits.base.model).toBits())changes.put(v.id,value)
            }
            val out=JSONObject().put("schema",1).put("kind","wp-physics-formula-export").put("game","pool")
                .put("appCode",p.appCode).put("modelVersion",p.model.version).put("formulaVersion",p.model.formulaVersion ?: JSONObject.NULL).put("dynamics",p.dynamics)
                .put("origin",p.origin.name).put("revision",p.revision).put("digest",p.digest)
                .put("baseDigest",edits.base.profile.digest).put("originalDigest",edits.original.digest)
                .put("effectiveValues",values).put("editedValues",changes).put("deviceOverrides",JSONObject(deviceValues)).put("units",p.units)
                .put("practice",PoolShotReplayInput.modelJson(p.model).opt("practice"))
                .put("evidenceStatus",if(evidenceForDigest==p.digest)"local_replay_or_advice" else "untested_current_revision")
                .put("evidenceSummary",if(evidenceForDigest==p.digest)evidenceSummary else JSONObject.NULL)
                .put("warning","ชุดทดลอง • ใช้ในเครื่องได้เมื่อกดปุ่มยืนยันเท่านั้น")
            val clipboard=context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("WP physics formula",out.toString(2)))
            recommendationText.text="คัดลอกสูตรล่าสุด ${PoolParameter.entries.size} ค่า (แก้ ${changes.length()} ค่า) พร้อมหลักฐานที่มีแล้ว • วาง JSON ส่งให้ผู้พัฒนาหรือเก็บไว้ได้"
        })
        groups.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                groupParams=when(position) {
                    0 -> PoolParameter.writable
                    1 -> PoolParameter.entries.toList()
                    else -> PoolParameter.entries.filter { it.group==PoolGroup.entries[position-2] }
                }
                params.adapter=adapter(groupParams.map { it.thaiName()+if(it.editable) "" else " • อ่าน" })
                selectOne(groupParams.first())
            }
        }
        params.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                groupParams.getOrNull(position)?.let(::selectOne)
            }
        }
        refresh()
        if(edits.rejectedSave)resultText.text="ชุดทดลองเก่าไม่เข้ากับค่าปัจจุบัน • ไม่เปิดใช้อัตโนมัติ"
        requestFocus()
    }
    // Opening from a confirmed view intentionally keeps a frozen snapshot.
    // The user can return to live input; old positions are never used for control.
    @Synchronized fun initialSnapshot(snapshot:FocusFrame?,power:Int,freezeInitial:Boolean=true) {
        if(snapshot==null || !LivePreviewInput.readable(snapshot.detection))return
        frame=snapshot;lastInput=snapshot.detection;percent=power;frozen=freezeInitial
        if(!frozen)freshness.observe()
        freeze.text=if(frozen)"กลับภาพสด" else "พักภาพ";request()
    }
    /** Only a newly confirmed rest image can replace the live input.
     * Missing frames invalidate the live result, not an explicitly frozen image. */
    @Synchronized fun offer(next:FocusFrame?,power:Int) {
        if(closed || frozen)return
        if(next==null) {
            freshness.invalidate();main.removeCallbacks(expireLive)
            if(frame!=null){frame=null;lastInput=null;request()}
            return
        }
        val d=next.detection
        if(!LivePreviewInput.readable(d)) { offer(null,power);return }
        val now=android.os.SystemClock.elapsedRealtime()
        if(lastInput==d && percent==power && frame!=null){
            freshness.observe();main.removeCallbacks(expireLive);main.postDelayed(expireLive,1501L)
            if(lastResult==null&&!busy&&!pending)request()
            return
        }
        if(frame!=null && now-lastLiveAt<300L){
            // A different observed table invalidates the old preview even
            // during live throttling; don't present the old path as current.
            freshness.invalidate();lastResult=null;lastResultRevision=-1;serial++
            if(isAttachedToWindow)board.showInput(null)
            resultText.text="ภาพเปลี่ยน • รออ่านภาพใหม่"
            return
        }
        lastLiveAt=now
        freshness.observe();main.removeCallbacks(expireLive);main.postDelayed(expireLive,1501L)
        frame=next;lastInput=d;percent=power;request()
    }
    private fun request() {
        serial++;pending=true;lastResult=null;lastResultRevision=-1
        if(isAttachedToWindow)board.showInput(frame)
        resultText.text=if(frame==null)"รอภาพโต๊ะที่นิ่ง • แถบแรงซ้าย" else "กำลังคำนวณชุดค่าใหม่…"
        main.removeCallbacks(delay)
        main.postDelayed(delay,90)
    }
    private fun dispatch() {
        if(closed||busy||!pending||(!isAttachedToWindow&&!remoteEnabled))return
        pending=false
        val f=frame?.takeIf{freshness.current(frozen)} ?: return
        val input=LivePreviewInput(f,percent)
        val (selected,revision)=synchronized(edits.lab){edits.snapshot() to edits.revision()}
        val ticket=serial
        busy=true
        worker.execute {
            val response=runCatching { core.calculate(input,edits.base,selected) }
            main.post {
                busy=false
                if(closed)return@post
                if(ticket==serial && edits.revision()==revision && freshness.current(frozen) && (isAttachedToWindow||remoteEnabled)) {
                    val result=response.getOrNull()
                    lastResult=result;lastResultRevision=revision
                    if(isAttachedToWindow)board.set(result)
                    resultText.text=if(result?.complete==true)
                        "${if(frozen) "ภาพพัก" else "ภาพสด"} #${input.id} · แรง ${input.percent}% · rev ${selected.profile.revision}\nคำทำนาย A/B จากภาพเดียวกัน ยังไม่ใช่ผลยิงจริง"
                    else "ยังทำนายครบไม่ได้ • ตรวจภาพใหม่"
                }
                if(pending)dispatch()
            }
        }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if(!closed && frame!=null)request()
        main.postDelayed({if(!closed && isAttachedToWindow)autoEvidence()},250)
    }
    override fun onDetachedFromWindow() {
        board.set(null)
        if(!remoteEnabled){serial++;pending=false;lastResult=null;lastResultRevision=-1;main.removeCallbacks(delay)
            if(!frozen){freshness.invalidate();frame=null;lastInput=null}}
        super.onDetachedFromWindow()
    }
    fun hasRemoteWork()=remoteEnabled
    fun remoteChanged() {
        if(closed)return
        remoteEnabled=true
        main.post { if(!closed && remoteEnabled){refresh();request()} }
    }
    /** Binder reads only the completed result for its exact command token.
     * No waits for a fresh video frame, stale ACK, or fabricated paths. */
    fun remotePreview(revision:Long):JSONObject? {
        if(closed)return null
        remoteEnabled=true
        val r=lastResult?.takeIf { freshness.current(frozen) && lastResultRevision==revision && it.profile.digest==edits.snapshot().profile.digest && it.input.frame===frame }
        if(r==null){main.post { if(!closed&&remoteEnabled&&!busy&&!pending)request() };return null}
        fun plan(p:BoardPlan?)=p?.let { JSONObject().put("complete",!it.contactOnly).put("lines",JSONArray(it.lines.map { line ->
            JSONObject().put("index",line.index).put("cue",line.cue).put("potted",line.potted)
                .put("points",JSONArray(line.points.map { v->JSONArray(listOf(v.x,v.y)) }))
        })) }
        val d=r.input.frame.detection
        return JSONObject().put("frameId","elapsed:${r.input.frame.ms}:${r.input.id}")
            .put("snapshotId","elapsed:${r.input.frame.ms}:${r.input.id}").put("frozen",frozen)
            .put("units","H").put("powerPct",r.input.percent)
            .put("tablePx",JSONArray(listOf(d.table.l,d.table.t,d.table.r,d.table.b)))
            .put("aimDeg",PoolFocus.previewHeading(d)?.takeIf{it.isFinite()}?:JSONObject.NULL)
            .put("board",boardJson(r.input.frame,true,"OK",r.input.percent))
            .put("complete",r.complete).put("profileDigest",r.profile.digest)
            .put("original",plan(r.original)?:JSONObject.NULL).put("experimental",plan(r.experimental)?:JSONObject.NULL)
    }
    @Synchronized fun remoteFreeze(value:Boolean):JSONObject? {
        if(closed)return null
        remoteEnabled=true
        val f=frame
        if(value&&(f==null||!freshness.current(frozen)))return null
        frozen=value
        if(!value){freshness.invalidate();frame=null;lastInput=null;lastResult=null;lastResultRevision=-1}
        main.post {
            if(!closed&&remoteEnabled){freeze.text=if(frozen)"กลับภาพสด" else "พักภาพ";request()}
        }
        return JSONObject().put("frozen",value).put("snapshotId",if(value&&f!=null)"elapsed:${f.ms}:${f.index}" else JSONObject.NULL)
            .put("frameId",if(value&&f!=null)"elapsed:${f.ms}:${f.index}" else JSONObject.NULL)
    }
    fun stopRemote() {
        remoteEnabled=false;observedBoard=null
        main.post { if(!closed&&!remoteEnabled&&!isAttachedToWindow) {
            serial++;pending=false;lastResult=null;lastResultRevision=-1;main.removeCallbacks(delay)
            if(!frozen){freshness.invalidate();frame=null;lastInput=null}
        } }
    }
    fun close() { closed=true;remoteEnabled=false;lastResult=null;serial++;main.removeCallbacksAndMessages(null);worker.shutdownNow();evidenceWorker.shutdownNow();board.set(null);frame=null;lastInput=null }
}

/** Render the exact observed table crop once, not a reconstructed game or
 * an injected overlay. Both paths use the same coordinate transform. */
private class LiveCompareBoard(context:Context):View(context) {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var result:LivePreviewResult?=null
    private var shown:FocusFrame?=null
    private var crop:Bitmap?=null
    fun showInput(next:FocusFrame?) {
        result=null
        if(next!==shown) {
            crop?.recycle();crop=null;shown=next
            next?.let { f ->
                val t=f.detection.table
                if(t.l>=0&&t.t>=0&&t.r<=f.pixels.w&&t.b<=f.pixels.h&&t.w>0&&t.h>0)
                    crop=Bitmap.createBitmap(f.pixels.rgb,t.t*f.pixels.w+t.l,f.pixels.w,t.w,t.h,Bitmap.Config.ARGB_8888)
            }
        }
        invalidate()
    }
    fun set(next:LivePreviewResult?) {
        showInput(next?.input?.frame)
        result=next;invalidate()
    }
    override fun onDraw(canvas:Canvas) {
        val bitmap=crop ?: return
        val scale=minOf(width.toFloat()/bitmap.width,height.toFloat()/bitmap.height)
        val w=bitmap.width*scale;val h=bitmap.height*scale
        val area=RectF((width-w)/2,(height-h)/2,(width+w)/2,(height+h)/2)
        pen.style=Paint.Style.FILL;pen.pathEffect=null
        canvas.drawBitmap(bitmap,null,area,pen)
        val r=result ?: return
        canvas.save();canvas.clipRect(area)
        fun draw(plan:BoardPlan?,color:Int,dashed:Boolean) {
            pen.color=color;pen.strokeWidth=2*resources.displayMetrics.density
            pen.style=Paint.Style.STROKE
            pen.pathEffect=if(dashed)DashPathEffect(floatArrayOf(8f,5f),0f) else null
            fun x(p:V)=area.left+(p.x*w/2).toFloat()
            fun y(p:V)=area.top+(p.y*h).toFloat()
            for(line in plan?.lines.orEmpty()) {
                for((a,b) in line.points.zipWithNext())canvas.drawLine(x(a),y(a),x(b),y(b),pen)
                line.points.lastOrNull()?.let { canvas.drawCircle(x(it),y(it),4f,pen) }
            }
        }
        draw(r.original,Color.CYAN,true)
        draw(r.experimental,0xffffb33b.toInt(),false)
        canvas.restore()
    }
}

/** Replay of measured trajectory versus two physics traces, not the current table. */
private class FormulaReplayBoard(context:Context): View(context) {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
    private var record:JSONObject?=null
    init { visibility=GONE }
    fun set(value:JSONObject?) {
        record=value?.takeIf{it.has("observed")&&it.has("a")&&it.has("b")}
        visibility=if(record==null)GONE else VISIBLE;invalidate()
    }
    override fun onDraw(canvas:Canvas) {
        val r=record?:return
        val w=minOf(width.toFloat(),height*2f);val h=w/2
        val x=(width-w)/2;val y=(height-h)/2
        pen.style=Paint.Style.FILL;pen.color=0xff0c3426.toInt();canvas.drawRect(x,y,x+w,y+h,pen)
        pen.style=Paint.Style.STROKE;pen.strokeWidth=2f
        fun lines(rows:JSONArray?,color:Int) {
            if(rows==null)return
            pen.color=color
            val previous=mutableMapOf<Int,Pair<Float,Float>>()
            for(i in 0 until rows.length()) {
                val a=rows.getJSONArray(i)
                val id=a.getInt(1)
                val point=Pair(x+w*a.getDouble(2).toFloat(),y+h*a.getDouble(3).toFloat())
                previous[id]?.let{canvas.drawLine(it.first,it.second,point.first,point.second,pen)}
                previous[id]=point
            }
            previous.values.forEach{canvas.drawCircle(it.first,it.second,4f,pen)}
        }
        lines(r.optJSONObject("a")?.optJSONObject("trace")?.optJSONArray("path"),Color.CYAN)
        lines(r.optJSONObject("b")?.optJSONObject("trace")?.optJSONArray("path"),0xffffb33b.toInt())
        val observed=r.optJSONObject("observed")
        val segments=observed?.optJSONArray("segments")
        if(segments!=null) for(i in 0 until segments.length())
            lines(segments.getJSONObject(i).optJSONArray("samples"),Color.GREEN)
        pen.color=Color.GREEN
        observed?.optJSONArray("stops")?.let { stops->
            for(i in 0 until stops.length()) {
                val a=stops.getJSONArray(i)
                canvas.drawCircle(x+w*a.getDouble(1).toFloat(),y+h*a.getDouble(2).toFloat(),5f,pen)
            }
        }
    }
}
