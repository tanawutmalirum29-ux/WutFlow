package com.wutflow.app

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
    private lateinit var body:LinearLayout
    private lateinit var status:TextView
    private fun dp(x:Int)=(resources.displayMetrics.density*x).toInt()
    private fun label(text:String,size:Float=15f)=TextView(this).apply {
        this.text=text;textSize=size;setTextColor(Color.rgb(20,57,49));setPadding(0,dp(8),0,dp(8))
        body.addView(this)
    }
    private fun button(text:String,enabled:Boolean=true,action:()->Unit) {
        body.addView(Button(this).apply {this.text=text;isAllCaps=false;isEnabled=enabled;setOnClickListener {action()} })
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(20))}
        setContentView(ScrollView(this).apply {addView(body);setBackgroundColor(Color.rgb(239,247,240))})
        render()
    }
    override fun onResume(){super.onResume();if(::body.isInitialized && !saving)render()}
    private fun render(){
        body.removeAllViews()
        button(tr("‹ กลับ","‹ Back")){finish()}
        label(tr("ผังฟาร์มมาตรฐาน","Standard farm layout"),24f)
        val n=ScanLayoutJournal.count()
        label(tr("รอบสแกน ","Scan session ")+ScanLayoutJournal.sessionId()+if(ScanLayoutJournal.isScanning())tr(" • กำลังสแกน"," • scanning") else tr(" • หยุดแล้ว"," • stopped"),13f)
        label(tr("เก็บได้ ","Collected ")+n+tr(" มุม • "," views • ")+ScanLayoutJournal.objectCount()+tr(" รายการ"," observations"))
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
        label(tr("ข้อมูลตำแหน่ง กรอบ และเวกเตอร์จากสิ่งที่เห็นจริง ไม่ส่งรูปเต็มหรือข้อมูลบัญชี และไม่อัปโหลดเอง",
            "Only observed geometry, boxes and vectors; no full screen, account data or automatic upload."),13f)
        val template=VisionBrain.farmTemplate()
        label(tr("ต้นแบบ ","Template ")+template.version+" • "+template.points.size+tr(" จุดอ้างอิง"," landmarks"))
        label(when(ScanLayoutJournal.lastRegistration()) {
            "multi_anchor"->tr("ผังตรงกับหลายจุดอ้างอิง • ระบุหมายเลขแปลงได้","Multiple anchors align • plot numbering verified")
            "tracked"->tr("ผังต่อเนื่องจากมุมก่อนหน้า","Layout tracked from previous view")
            "single_anchor_estimate"->tr("พบจุดอ้างอิงเดียว • ตำแหน่งข้างเคียงยังเป็นการประมาณ","One anchor • neighboring positions are estimates")
            else->tr("ยังไม่ยืนยันผัง • จัดตามแผนภาพแล้วสแกน","Layout unresolved • arrange as shown and scan")
        },13f)
        label(tr("ผังหลักมีหมายเลขแปลงถาวร 1–8 ชนิดพืชเปลี่ยนได้ หากผังยังไม่แน่ใจจะไม่แสดงหมายเลข ต้องเห็นภาพจริงก่อนขึ้นกรอบเขียว",
            "Permanent plot numbers 1–8; crop species can change. Uncertain slots stay unnumbered. Visual confirmation is required."))
        body.addView(Sketch(this,template),LinearLayout.LayoutParams(-1,dp(240)))
        label(tr("ส่วนเริ่มต้นของฟาร์ม • ชนิดพืชในแปลงเปลี่ยนได้","Starter region • crop species can change."),13f)
        button(tr("ล้างข้อมูลสแกนใน RAM","Clear scan observations"),!saving && n>0){
            android.app.AlertDialog.Builder(this).setMessage(tr("ล้างข้อมูลรอบนี้หรือไม่ ไฟล์ที่ส่งออกแล้วไม่ถูกลบ","Clear this session? Exported files remain."))
                .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->ScanLayoutJournal.clear();render()}.show()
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
