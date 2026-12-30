package com.wutflow.app

import com.wutflow.app.WutStyle.actionStyle
import com.wutflow.app.WutStyle.toolbar

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Export only on explicit file creation, then the user chooses a share target. */
class LayoutMemoryActivity:Activity() {
    private val thai by lazy {getSharedPreferences("MainActivity",MODE_PRIVATE).getBoolean("thai",true)}
    private fun tr(th:String,en:String)=if(thai)th else en
    private var saving=false
    private var selectedFrame=-1
    private var reviewSession=-1
    private var showReference=false
    private var showDetails=false
    private var showAuditDetails=false
    private var auditSaving=false
    private lateinit var body:LinearLayout
    private lateinit var status:TextView
    private fun dp(x:Int)=(resources.displayMetrics.density*x).toInt()
    private fun label(text:String,size:Float=15f)=TextView(this).apply {
        this.text=text;textSize=size;if (size >= 18f) typeface = android.graphics.Typeface.DEFAULT_BOLD;setTextColor(WutStyle.ink);setPadding(0,dp(8),0,dp(8))
        body.addView(this)
    }
    private fun button(text:String,enabled:Boolean=true,action:()->Unit) {
        body.addView(Button(this).apply {
            this.text = text
            actionStyle(primary = true)
            isEnabled = enabled
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(6) })
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(20))}
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(body)
            setBackgroundColor(WutStyle.canvas)
        })
        render()
    }
    override fun onResume(){super.onResume();if(::body.isInitialized && !saving)render()}
    private fun render(){
        body.removeAllViews()
        body.addView(toolbar(tr("ผังฟาร์มมาตรฐาน","Standard farm layout"), tr("กลับ","Back")))
        renderAudit()
        val review=ScanLayoutJournal.review()
        if(reviewSession!=review.session){reviewSession=review.session;selectedFrame=-1;showDetails=false}
        val n=review.frames.size
        label(tr("รอบสแกน ","Scan session ")+ScanLayoutJournal.sessionId()+if(ScanLayoutJournal.isScanning())tr(" • กำลังสแกน"," • scanning") else tr(" • หยุดแล้ว"," • stopped"),13f)
        label(tr("เก็บได้ ","Collected ")+n+tr(" มุม • "," views • ")+review.count+tr(" รายการ"," observations"))
        label(tr("ข้อมูลตำแหน่ง กรอบ และเวกเตอร์จากสิ่งที่เห็นจริง ไม่ส่งรูปเต็มหรือข้อมูลบัญชี และไม่อัปโหลดเอง",
            "Only observed geometry, boxes and vectors; no full screen, account data or automatic upload."),13f)
        val template=VisionBrain.farmTemplate()
        val names=VisionBrain.state?.reviewLive?.labels?.associate{it.id to it.name(thai)}.orEmpty()
        label(tr("ผังที่ AI พบจริงในรอบนี้","Observed farm this session"),20f)
        if(n==0){
            label(tr("ยังไม่มีสิ่งที่พบ • ไม่แสดงผังถาวรแทนผลสแกน","No observations yet • template is not scan data"))
        }else{
            val aligned=review.aligned
            val matched=aligned.mapNotNull{it.slot}.toSet()
            label(tr("ยืนยันพิกัด ", "Registered ")+review.registered+"/"+n+tr(" มุม • ", " views • ")+
                matched.size+"/"+template.points.size+tr(" จุดอ้างอิงที่พบจริง", " observed landmarks"),14f)
            if(aligned.isNotEmpty()){
                body.addView(ObservedSketch(this,aligned,names,null,thai),LinearLayout.LayoutParams(-1,dp(210)))
                val notSeen=template.points.filter{it.slot !in matched}.map{it.name}
                if(notSeen.isNotEmpty())label(tr("ยังไม่พบในผังที่ยืนยัน: ","Not yet located: ")+notSeen.joinToString(", "),13f)
            }else label(tr("ยังจัดตำแหน่งบนผังรวมไม่ได้ • ดูภาพสแกนแต่ละมุมด้านล่าง","No reliable joint map yet • inspect each actual view below"),13f)
            val ix=if(selectedFrame<0)n-1 else selectedFrame.coerceIn(0,n-1)
            val f=review.frames[ix]
            label(tr("มุมที่ ","View ")+(ix+1)+"/"+n+" • "+f.hits.size+tr(" รายการ", " observations")+
                " • "+when(f.registration){
                    "multi_anchor"->tr("ผังยืนยันแล้ว","registered")
                    "tracked"->tr("ติดตามจากมุมก่อน","tracked")
                    "single_anchor_estimate"->tr("จุดเดียว • ยังไม่ยืนยัน","one anchor • uncertain")
                    else->tr("ยังไม่ยืนยันผัง","unregistered")
                },15f)
            body.addView(LinearLayout(this).apply{
                orientation=LinearLayout.HORIZONTAL
                addView(Button(context).apply{actionStyle();text=tr("‹ มุมก่อน","‹ Previous");isEnabled=ix>0;setOnClickListener{selectedFrame=ix-1;render()}},LinearLayout.LayoutParams(0,-2,1f))
                addView(Button(context).apply{actionStyle();text=tr("มุมถัดไป ›","Next ›");isEnabled=ix<n-1;setOnClickListener{selectedFrame=ix+1;render()}},LinearLayout.LayoutParams(0,-2,1f))
            })
            body.addView(ObservedSketch(this,f.hits,names,f,thai),LinearLayout.LayoutParams(-1,dp(200)))
            button(if(showDetails)tr("ซ่อนรายการมุมนี้","Hide view details") else tr("ดูรายการและคะแนนมุมนี้","View names and scores")){showDetails=!showDetails;render()}
            if(showDetails)for(hit in f.hits)label(hit.title(names,thai)+" • "+String.format(java.util.Locale.US,"%.3f",hit.confidence)+
                if(hit.slot==null)tr(" • ไม่ทราบช่อง"," • unregistered slot") else " • "+hit.slot,13f)
        }
        button(tr("รีเฟรชจาก RAM","Refresh observations")){render()}
        status=label(tr("ส่งออกผลของรอบล่าสุดเท่านั้น • เริ่มใหม่หรือปิด W ล้างผลเก่า","Export this session only • new scan or Close W clears old results"),13f)
        ScanExportStore.lastSaved?.let { status.text=savedText(it) }
        button(tr("ส่งออก JSON • บันทึกและแชร์","Export JSON • save and share"),!saving) {
            if(ScanLayoutJournal.isScanning()){
                status.text=tr("หยุดสแกนก่อนส่งออก","Stop scanning before exporting")
            } else if(ScanLayoutJournal.count()==0){
                status.text=tr("ยังไม่มีข้อมูล • เปิด W สแกนทั้งจอแล้วหยุดก่อน","No observations. Scan the game and stop first.")
                android.widget.Toast.makeText(this,status.text,android.widget.Toast.LENGTH_LONG).show()
            } else exportNow()
        }
        button(tr("แชร์ไฟล์ที่บันทึกแล้ว","Share saved file"),!saving && ScanExportStore.lastSaved!=null){
            ScanExportStore.lastSaved?.let(::share)
        }
        label(tr("ผังถาวรสำหรับเทียบเท่านั้น","Permanent reference only"),20f)
        label(tr("ต้นแบบ ","Template ")+template.version+" • "+template.points.size+tr(" จุดอ้างอิง"," landmarks"),13f)
        button(if(showReference)tr("ซ่อนผังถาวร","Hide reference") else tr("แสดงผังถาวรเพื่อเทียบ","Show permanent reference")){showReference=!showReference;render()}
        if(showReference)body.addView(Sketch(this,template),LinearLayout.LayoutParams(-1,dp(240)))
        label(tr("สีเขียว = พบตำแหน่งตรงผัง • สีส้ม = พบภาพแต่ยังไม่ยืนยันช่อง • ผังถาวรไม่ถูกส่งออก",
            "Green = verified slot • amber = observed without a slot • template is never exported."),13f)
        button(tr("ล้างข้อมูลสแกนใน RAM","Clear scan observations"),!saving && n>0){
            android.app.AlertDialog.Builder(this).setMessage(tr("ล้างข้อมูลรอบนี้หรือไม่ ไฟล์ที่ส่งออกแล้วไม่ถูกลบ","Clear this session? Exported files remain."))
                .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->ScanLayoutJournal.clear();render()}.show()
        }
    }
    private fun auditStatus(code:String)=when(code){
        "FOUND"->tr("พบจริง","Verified")
        "VISIBLE_NOT_RECOGNIZED"->tr("เห็นตำแหน่ง แต่ยังอ่านไม่ได้","In view, unrecognized")
        "VISUAL_UNREGISTERED"->tr("พบประเภท แต่ระบุจุดไม่ได้","Type seen, slot unknown")
        "UNLOCATED"->tr("หาตำแหน่งไม่พบ","Unlocated")
        "SAME_VIEW"->tr("ยังไม่มีมุมใหม่","No distinct view")
        "INTERRUPTED"->tr("หยุดก่อนยืนยัน","Interrupted")
        else->tr("ยังไม่ได้ตรวจ","Not checked")
    }
    private fun renderAudit(){
        val audit=LayoutAuditStore.read(this)?:return
        label(tr("รายงานสำรวจผังอัตโนมัติ","Automatic layout audit"),20f)
        val slots=audit.optJSONArray("slots")?:return
        val twoViews=(0 until slots.length()).count{slots.getJSONObject(it).optInt("distinct_confirmed_views")>=2}
        val names=VisionBrain.state?.reviewLive?.labels?.associate{it.id to it.name(thai)}.orEmpty()
        label(tr("พบจริง ","Verified ")+audit.optInt("found_slots")+"/"+audit.optInt("total_slots")+
            " • "+tr("ยืนยันสองมุม ","Two views ")+twoViews+
            " • "+tr("ลาก ","Pans ")+audit.optInt("pans")+" • "+tr("ซูม ","Zooms ")+audit.optInt("zooms"),14f)
        if(audit.has("verified_pans"))label(tr("ยืนยันการลาก ","Verified pans ")+audit.optInt("verified_pans")+
            "/"+audit.optInt("pans")+" • "+tr("ยืนยันการซูม ","Verified zooms ")+audit.optInt("verified_zooms")+
            "/"+audit.optInt("zooms")+" • "+tr("ปฏิเสธแนวซูม ","Rejected zoom plans ")+audit.optInt("rejected_zoom_preflights"),12f)
        label(tr("AI ","AI ")+audit.optString("ai_version")+" • "+tr("ผัง ","Layout ")+audit.optString("layout_version")+
            " • "+(if(audit.optString("finished_reason")=="COMPLETE")tr("ตรวจจบรอบ","Complete") else tr("หยุดก่อนจบ","Stopped early")),13f)
        label(tr("คะแนนเป็นความคล้ายจากภาพ ไม่ใช่เปอร์เซ็นต์ความแม่นยำ • ไม่พบไม่ได้แปลว่าไม่มีอยู่จริง",
            "Similarity is not accuracy; an unmatched item is not necessarily absent."),12f)
        button(if(showAuditDetails)tr("ซ่อนรายละเอียด","Hide details") else tr("ดูผลทุกจุดและทุกมุม","View each slot and view")){
            showAuditDetails=!showAuditDetails;render()
        }
        if(showAuditDetails)for(i in 0 until slots.length()){
            val s=slots.getJSONObject(i)
            label(s.optString("name")+" • "+if(s.optBoolean("found"))tr("พบจริง","Verified") else tr("ยังไม่ยืนยัน","Unconfirmed"),15f)
            val views=s.optJSONArray("views")?:continue
            for(j in 0 until views.length()){
                val v=views.getJSONObject(j);val pose=v.optJSONObject("pose");val score=v.optDouble("visual_similarity",Double.NaN)
                val ms=v.optLong("elapsed_ms");val time="%02d:%02d".format(ms/60000,ms/1000%60)
                val scale=pose?.optDouble("scale_px_per_layout_unit")?.takeIf{it.isFinite()}
                val tiles=v.optJSONArray("tiles")
                val knownTiles=if(tiles!=null)(0 until tiles.length()).count{tiles.optString(it)!="UNKNOWN"}else 0
                val outline=v.optJSONObject("field_outline")
                val outlineText=if(outline!=null) " • "+tr("พบขอบแปลง • ยังไม่ยืนยันชนิด/สถานะพืช","Bed edges seen; crop/state unverified") else ""
                val guess=v.optString("model_top_id","")
                val guessScore=v.optDouble("model_top_similarity",Double.NaN)
                val guessText=if(guess.isNotBlank() && guess!="null" && guessScore.isFinite())
                    " • "+tr("โมเดลทาย ","Model top ")+(names[guess]?:guess)+" "+String.format(java.util.Locale.US,"%.3f",guessScore)
                    else ""
                label(time+" • "+(if(v.optString("pass")=="DETAIL")tr("มุมที่ 2","View 2")else tr("มุมแรก","View 1"))+
                    " • "+auditStatus(v.optString("status"))+
                    (if(score.isFinite())" • "+String.format(java.util.Locale.US,"%.3f",score) else "")+
                    (scale?.let{" • "+tr("สเกล ","Scale ")+it.toInt()+"px"}?:"")+
                    (if(tiles!=null&&tiles.length()>0)" • "+tr("อ่านสถานะ ","Cells read ")+knownTiles+"/"+tiles.length()else "")+
                    outlineText+guessText,12f)
            }
        }
        button(tr("ส่งออกรายงานสำรวจ JSON","Export audit JSON"),!auditSaving){
            auditSaving=true;render()
            val payload=audit.toString(2);val app=applicationContext
            Thread{
                val result=runCatching{ScanExportStore.save(app,payload,session=-1,audit=true)}
                runOnUiThread{
                    auditSaving=false
                    if(isFinishing||isDestroyed)return@runOnUiThread
                    render()
                    result.onSuccess{saved->android.widget.Toast.makeText(this,savedText(saved),android.widget.Toast.LENGTH_LONG).show();share(saved)}
                        .onFailure{android.widget.Toast.makeText(this,tr("บันทึกรายงานไม่ได้","Could not save report"),android.widget.Toast.LENGTH_LONG).show()}
                }
            }.start()
        }
    }
    private fun savedText(saved:SavedScanExport)=tr("บันทึกไฟล์แล้ว: ","Saved file: ")+saved.name+
        if(saved.inDownloads)" • Download/WutFlow" else tr(" • พร้อมแชร์"," • ready to share")
    private fun share(saved:SavedScanExport){
        runCatching { startActivity(Intent.createChooser(ScanExportStore.share(saved),tr("ส่งข้อมูลให้ผู้พัฒนา","Share with developer"))) }
            .onFailure {status.text=savedText(saved)+"\n"+tr("เปิดเมนูแชร์ไม่ได้ แต่ไฟล์ถูกสร้างแล้ว","Share could not open; file was created.")}
    }
    private fun exportNow(){
        if(saving)return
        val snapshot=ScanLayoutJournal.snapshot() ?: return
        saving=true;render();status.text=tr("กำลังสร้างไฟล์ JSON…","Creating JSON…")
        val app=applicationContext
        Thread {
            val result=runCatching { ScanExportStore.save(app,snapshot.payload,snapshot.session) }
            runOnUiThread {
                saving=false
                if(isFinishing || isDestroyed)return@runOnUiThread
                render()
                result.onSuccess {saved->
                    status.text=savedText(saved)
                    android.widget.Toast.makeText(this,status.text,android.widget.Toast.LENGTH_LONG).show()
                    if(snapshot.session==ScanLayoutJournal.sessionId())share(saved)
                    else status.text=tr("ไฟล์รอบเดิมบันทึกแล้ว • เริ่มรอบใหม่อยู่","Previous session saved • a new session is active")
                }.onFailure {status.text=tr("ส่งออกไม่สำเร็จ • ตรวจพื้นที่จัดเก็บแล้วลองใหม่","Export failed. Check storage and retry.")}
            }
        }.start()
    }
    private class ObservedSketch(context:android.content.Context,val hits:List<ReviewHit>,
                                 val names:Map<String,String>,val frame:ReviewFrame?,val thai:Boolean):View(context){
        private val p=Paint(Paint.ANTI_ALIAS_FLAG)
        private data class Item(val hit:ReviewHit,val x:Double,val y:Double,val w:Double,val h:Double)
        override fun onDraw(c:Canvas){
            super.onDraw(c)
            c.drawColor(Color.rgb(221,234,222))
            if(hits.isEmpty())return
            val items=if(frame!=null)hits.map{Item(it,it.x*frame.width,it.y*frame.height,it.w*frame.width,it.h*frame.height)}
                else hits.filter{it.aligned}.map{Item(it,it.farmX!!-it.farmW!!/2,it.farmY!!-it.farmH!!/2,it.farmW!!,it.farmH!!)}
            if(items.isEmpty())return
            val minX=if(frame!=null)0.0 else items.minOf{it.x}
            val minY=if(frame!=null)0.0 else items.minOf{it.y}
            val maxX=if(frame!=null)frame.width.toDouble() else items.maxOf{it.x+it.w}
            val maxY=if(frame!=null)frame.height.toDouble() else items.maxOf{it.y+it.h}
            val s=minOf((width-20.0)/(maxX-minX).coerceAtLeast(.01),(height-20.0)/(maxY-minY).coerceAtLeast(.01))
            if(s<=0)return
            val ox=(width-(maxX-minX)*s)/2-minX*s
            val oy=(height-(maxY-minY)*s)/2-minY*s
            for(a in items){
                val left=(ox+a.x*s).toFloat();val top=(oy+a.y*s).toFloat()
                val right=(ox+(a.x+a.w)*s).toFloat();val bottom=(oy+(a.y+a.h)*s).toFloat()
                p.color=if(a.hit.slot!=null)Color.rgb(43,137,91) else Color.rgb(187,122,35)
                p.style=Paint.Style.FILL;p.alpha=80;c.drawRect(left,top,right,bottom,p)
                p.alpha=255;p.style=Paint.Style.STROKE;p.strokeWidth=2f;c.drawRect(left,top,right,bottom,p)
                p.style=Paint.Style.FILL;p.textAlign=Paint.Align.CENTER;p.textSize=13f*resources.displayMetrics.scaledDensity
                val title=a.hit.title(names,thai)
                val maxWidth=(right-left-4).coerceAtLeast(10f)
                if(p.measureText(title)>maxWidth)p.textSize=(p.textSize*maxWidth/p.measureText(title)).coerceAtLeast(9f)
                c.drawText(title,(left+right)/2,((top+bottom)/2-(p.ascent()+p.descent())/2),p)
            }
        }
    }
    private class Sketch(context:android.content.Context,val template:FarmLayoutTemplate):View(context){
        private val p=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c:Canvas){
            super.onDraw(c)
            val minX=template.points.minOf{it.x-it.w/2};val maxX=template.points.maxOf{it.x+it.w/2}
            val minY=template.points.minOf{it.y-it.h/2};val maxY=template.points.maxOf{it.y+it.h/2}
            val s=minOf((width-20.0)/(maxX-minX),(height-20.0)/(maxY-minY)).coerceAtLeast(1.0)
            val ox=(width-(maxX-minX)*s)/2-minX*s;val oy=(height-(maxY-minY)*s)/2-minY*s
            for(point in template.points){
                val x=(ox+point.x*s).toFloat();val y=(oy+point.y*s).toFloat()
                val hw=(point.w*s*.38).toFloat();val hh=(point.h*s*.38).toFloat()
                p.color=if(point.field)Color.rgb(213,169,77) else if(point.id=="animal.chicken")Color.rgb(181,112,76) else Color.rgb(71,143,108)
                c.drawRoundRect(RectF(x-hw,y-hh,x+hw,y+hh),8f,8f,p)
                p.color=Color.WHITE;p.textAlign=Paint.Align.CENTER;p.textSize=(s*.17).toFloat().coerceIn(11f,25f)
                c.drawText(point.name,x,y-(p.ascent()+p.descent())/2,p)
            }
        }
    }
}
