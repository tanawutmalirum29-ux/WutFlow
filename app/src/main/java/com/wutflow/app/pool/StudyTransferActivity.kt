package com.wutflow.app.pool

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.wutflow.app.OverlayPanelViews
import java.io.File
import java.util.concurrent.Executors

/** File access is through a user-chosen Android document. Credentials
 * never enter a model, log, clip, persistent queue or saved view state. */
class StudyTransferActivity:Activity() {
    private val io=Executors.newSingleThreadExecutor()
    private val ui by lazy { OverlayPanelViews(this) { true } }
    private val store by lazy { PoolStore(applicationContext) }
    private lateinit var body:LinearLayout
    private var saving:File?=null
    private var busy=false
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(32,64,32,96) }
        setContentView(ScrollView(this).apply { setBackgroundColor(OverlayPanelViews.INK);addView(body) })
        refresh()
    }
    override fun onDestroy() {
        io.execute { store.close() }
        io.shutdown()
        super.onDestroy()
    }
    private fun row(view:View) { body.addView(view,LinearLayout.LayoutParams(-1,-2).apply { topMargin=12 }) }
    private fun note(s:String) { row(ui.note(s)) }
    private fun action(title:String,fn:()->Unit) { row(ui.button(title,OverlayPanelViews.SURFACE,fn)) }
    private fun confirm(text:String,fn:()->Unit) {
        AlertDialog.Builder(this).setMessage(text).setNegativeButton("ยกเลิก",null)
            .setPositiveButton("ยืนยัน") { _,_->fn() }.show()
    }
    private fun refresh(job:()->String={""}) {
        if (busy) return
        busy=true
        body.removeAllViews()
        note("กำลังตรวจไฟล์และใบรับ…")
        io.execute {
            val result=runCatching {
                val m=runCatching(job).getOrElse { "ทำรายการไม่ได้ • ตรวจสิทธิ์ ไฟล์ รุ่นแอป และเครือข่าย" }
                val list=StudyCloud.list(store.writableDatabase)
                val files=File(filesDir,"wp-lab").listFiles()?.filter { it.extension=="zip" }?.sortedByDescending { it.lastModified() }.orEmpty()
                val auto=StudyCloud.owner?.let { StudyShelf(store.writableDatabase).pointer("auto-$it") }!=null
                val names=files.map { it to it.nameWithoutExtension.takeLast(36) }
                val display:()->Unit={ show(m,list,names,auto) }
                display
            }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    busy=false
                    body.removeAllViews()
                    result.fold({ it() },{ note("เปิดคิวไม่ได้ • ตรวจพื้นที่ว่าง");action("ลองใหม่"){refresh()} })
                }
            }
        }
    }
    private fun input(hint:String,secret:Boolean=false)=EditText(this).apply {
        this.hint=hint
        isSaveEnabled=false
        inputType=InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setTextColor(Color.WHITE)
        setHintTextColor(Color.LTGRAY)
        row(this)
    }
    private fun restore(action:(File)->Unit):String {
        val file=File.createTempFile("wp-",".partial",cacheDir)
        try {
            action(file)
            val model=StudyPackage.read(file)
            StudyShelf(store.writableDatabase).restore(model)
            return "คืน ${model.name} เป็นรุ่นทดลองแล้ว • ตรวจแยกก่อนใช้"
        } finally { file.delete() }
    }
    @Suppress("DEPRECATION")
    private fun show(message:String,list:List<StudyUpload>,files:List<Pair<File,String>>,auto:Boolean) {
        row(ui.note("WP • สำรองและส่งตรวจ",true))
        if (message.isNotEmpty()) note(message)
        action("กลับห้องฝึก") { finish() }
        action("คืนสำเนาจาก ZIP ในเครื่อง") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip")
                .addCategory(Intent.CATEGORY_OPENABLE),2)
        }
        if (StudyCloud.owner==null) {
            note("Cloud ปิดอยู่ • ใช้สิทธิ์เจ้าของ WP จากผู้ดูแลระบบเท่านั้น เก็บสิทธิ์ในหน่วยความจำจนตัดการเชื่อมต่อหรือปิดโปรเซส")
            val token=input("รหัสสิทธิ์ WP ส่วนตัว",true)
            action("เชื่อมคลังส่วนตัว") {
                val value=token.text.toString().trim()
                token.text.clear()
                refresh { StudyCloud.connect(value); "เชื่อมต่อแล้ว" }
            }
        } else {
            note("คลังส่วนตัว ${StudyCloud.owner} • การส่งตัวเลข สำรอง และส่งตรวจแยกกัน")
            action(if (auto) "ถอนสิทธิ์ส่งตัวเลขและยกเลิกค้างส่ง" else "เปิดส่งตัวเลข TRAIN ใหม่หลังหยุด") {
                confirm(if (auto) "ยกเลิกข้อมูลตัวเลขที่ยังไม่ส่ง" else "ส่งเฉพาะแรง ความเร็ว ค่าคลาด และรหัสนิรนามของข้อมูลใหม่เมื่อหยุดฝึก ไม่มีภาพ") {
                    refresh { StudyCloud.automatic(store.writableDatabase,!auto); "เปลี่ยนสิทธิ์แล้ว" }
                }
            }
            action("ตัดการเชื่อมต่อและยกเลิกค้างส่ง") {
                refresh { StudyCloud.automatic(store.writableDatabase,false);StudyCloud.disconnect(store.writableDatabase);"ตัดการเชื่อมต่อแล้ว" }
            }
            val code=input("รหัสสำเนาใน Cloud")
            action("ดาวน์โหลดและตรวจสำเนา") {
                val id=code.text.toString().trim()
                refresh { restore { StudyCloud.download(id,it) } }
            }
            action("อ่านคิวอีกครั้ง") { refresh() }
            for (item in list) {
                note("${item.purpose} • ${item.status}\n${item.id}\n${item.hash}\n${item.error.orEmpty()}\n${item.receipt.orEmpty()}")
                if (item.status=="PENDING" || item.status=="QUEUED") {
                    action("ลองส่งซ้ำด้วยรหัสเดิม") { refresh { StudyCloud.send(store.writableDatabase,item);"ตรวจใบรับด้านล่าง" } }
                    action("ยกเลิกค้างส่ง") { refresh { StudyCloud.cancel(store.writableDatabase,item);"หยุดส่งซ้ำแล้ว" } }
                }
            }
        }
        if (files.isEmpty()) note("ยังไม่มี ZIP • ส่งออกจากหน้ารุ่นก่อน")
        for ((file,id) in files) {
            note("รหัส $id\n${file.name}")
            action("บันทึกสำเนาไปยัง…") {
                saving=file
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,file.name),1)
            }
            if (StudyCloud.owner!=null) for ((scope,title) in listOf("backup" to "สำรองส่วนตัว","proposal" to "ส่งคิวตรวจส่วนตัว")) {
                action(title) {
                    confirm("$title • $id\nไม่มีสื่อ การส่งตรวจไม่มีผลต่อรุ่นทางการ") {
                        refresh {
                            val db=store.writableDatabase
                            val item=StudyCloud.enqueue(db,file,scope,id)
                            StudyCloud.send(db,item)
                            "ดูใบรับและสถานะของ $id ในคิว"
                        }
                    }
                }
            }
        }
    }
    @Deprecated("Activity document picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        val uri=data?.data?.takeIf { resultCode==RESULT_OK } ?: return
        when (requestCode) {
            1 -> {
                val file=saving ?: return
                refresh {
                    StudyPackage.read(file)
                    requireNotNull(contentResolver.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out) } }
                    "บันทึก ${file.name} แล้ว"
                }
            }
            2 -> refresh {
                restore { f -> f.writeBytes(requireNotNull(contentResolver.openInputStream(uri)).use { StudyPackage.bounded(it) }) }
            }
        }
    }
}
