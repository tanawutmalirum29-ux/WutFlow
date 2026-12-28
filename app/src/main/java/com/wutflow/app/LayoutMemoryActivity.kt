package com.wutflow.app

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.net.Uri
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
    private var saved:Uri?=null
    private var pending:String?=null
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
    override fun onResume(){super.onResume();if(::body.isInitialized && pending==null)render()}
    private fun render(){
        body.removeAllViews()
        button(tr("‹ กลับ","‹ Back")){finish()}
        label(tr("ผังฟาร์มมาตรฐาน","Standard farm layout"),24f)
        val template=VisionBrain.farmTemplate()
        label(tr("ต้นแบบ ","Template ")+template.version+" • "+template.points.size+tr(" จุดอ้างอิง"," landmarks"))
        label(tr("จัดผังให้ตรงต้นแบบ: เล้าไก่สามอันติดกัน เตาอบข้างแถวเล้า และแปลงตามภาพ ผู้ช่วยผังจะใช้เฉพาะตำแหน่งที่ตรวจความสอดคล้องแล้ว สิ่งที่คาดว่าจะอยู่ข้าง ๆ ยังต้องเห็นภาพจริงก่อนขึ้นกรอบเขียว",
            "Match this layout: three adjacent coops, bakery and crop beds. Location hints need geometric support and visual verification before a green box appears."))
        body.addView(Sketch(this,template),LinearLayout.LayoutParams(-1,dp(260)))
        label(tr("ผังนี้เป็นส่วนเริ่มต้นที่ตรวจแล้ว ไม่ใช่ผังฟาร์มทุกส่วน • ชนิดพืชเปลี่ยนได้",
            "This is a verified starter region, not the complete farm. Crop species can change."),13f)
        label(tr("ส่งออกข้อมูลจากการสแกน","Export scan observations"),20f)
        val n=ScanLayoutJournal.count()
        label(when(ScanLayoutJournal.lastRegistration()) {
            "multi_anchor"->tr("ผังตรงกับหลายจุดอ้างอิง","Multiple anchors align")
            "single_anchor_estimate"->tr("พบจุดอ้างอิงเดียว • ตำแหน่งข้างเคียงยังเป็นการประมาณ","One anchor • neighboring positions are estimates")
            else->tr("ยังไม่ยืนยันผัง • จัดตามแผนภาพแล้วสแกน","Layout unresolved • arrange as shown and scan")
        },13f)
        label(tr("ภาพตำแหน่งที่แตกต่าง ","Distinct views ")+n+" • "+ScanLayoutJournal.objectCount()+tr(" รายการ"," observations"))
        status=label(tr("กดสแกนทั้งจอแล้วค่อย ๆ เลื่อนให้เห็นสิ่งต่าง ๆ หยุดสแกน จากนั้นเปิดหน้านี้เพื่อส่งออก JSON; ไม่มีภาพเต็มจอ รหัสบัญชี หรือการส่งอัตโนมัติ ข้อมูลยังไม่ได้ยืนยันโดยมนุษย์",
            "Scan and slowly pan, then stop and export JSON here. No full screenshots, account data or automatic upload. Observations require human review."),13f)
        button(tr("สร้างไฟล์ข้อมูลสแกน JSON","Create scan JSON"),n>0){
            pending=ScanLayoutJournal.export()
            runCatching { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE,"WutFlow-layout-observations.json"),41) }
                .onFailure {pending=null;status.text=tr("เปิดตัวเลือกไฟล์ไม่ได้","File picker unavailable")}
        }
        button(tr("แชร์ไฟล์ที่ส่งออก","Share exported file"),saved!=null){
            val uri=saved?:return@button
            val intent=Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM,uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { startActivity(Intent.createChooser(intent,tr("ส่งข้อมูลให้ผู้พัฒนา","Share with developer"))) }
                .onFailure {status.text=tr("แชร์ไม่ได้ เลือกไฟล์จากตัวจัดการไฟล์","Share unavailable; use file manager")}
        }
        button(tr("ล้างข้อมูลสแกนใน RAM","Clear scan observations"),n>0){
            android.app.AlertDialog.Builder(this).setMessage(tr("ล้างข้อมูลรอบนี้หรือไม่ ไฟล์ที่ส่งออกแล้วไม่ถูกลบ","Clear this session? Exported files remain."))
                .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->ScanLayoutJournal.begin();render()}.show()
        }
    }
    @Deprecated("Activity document picker callback")
    override fun onActivityResult(request:Int,result:Int,data:Intent?){
        super.onActivityResult(request,result,data)
        if(request!=41)return
        val payload=pending;pending=null
        val uri=data?.data
        if(result!=RESULT_OK || uri==null || uri.scheme!="content" || payload==null)return
        runCatching { requireNotNull(contentResolver.openOutputStream(uri,"w")).use{it.write(payload.toByteArray(Charsets.UTF_8))} }
            .onSuccess {saved=uri;render();status.text=tr("บันทึกแล้ว กดแชร์และส่งไฟล์เข้าห้องแชต","Saved. Share the file to your conversation.")}
            .onFailure {status.text=tr("บันทึกไฟล์ไม่สำเร็จ","Could not save file")}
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
