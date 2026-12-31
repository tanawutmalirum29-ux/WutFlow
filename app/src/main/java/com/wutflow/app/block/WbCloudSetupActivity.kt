package com.wutflow.app.block

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.wutflow.app.OverlayPanelViews

/** Dedicated WB credential opt-in. No plaintext token logging, storage or
 * saved-state; Android secure window is outside the approved game capture. */
class WbCloudSetupActivity:Activity(){
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val ui=OverlayPanelViews(this){true}
        val body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(32,48,32,48)}
        setContentView(ScrollView(this).apply{setBackgroundColor(OverlayPanelViews.INK);addView(body)})
        val status=ui.note(WbCloudQueue.status(this),true)
        body.addView(status)
        body.addView(ui.note("เชื่อมครั้งเดียว • ส่งเฉพาะรูปบล็อกที่คุณยืนยัน หน้ากากช่อง และข้อมูลทดลองกระดานแบบตัวเลขและภาพตัดเฉพาะกระดาน/ถาดในเหตุการณ์ที่ต้องตรวจเมื่อรหัสมีสิทธิ์ • ไม่ส่งภาพทั้งจอ คะแนน หรือข้อมูลบัญชีเกม"))
        body.addView(ui.note("Cloud จำกัด 256 รูปร่างและ 4,096 ข้อมูลทดลองและ 256 ภาพหลักฐานต่อบัญชี • ถ้าเต็มข้อมูลอยู่ในเครื่อง • ไม่มี API แบบเสียเงินจากแอป"))
        val token=EditText(this).apply{
            hint="รหัสเชื่อม WB";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled=false;setTextColor(android.graphics.Color.WHITE)
            setHintTextColor(android.graphics.Color.LTGRAY)
        }
        body.addView(token)
        val button=ui.button("เปิดการซิงก์ Cloud WB",OverlayPanelViews.ACCENT){
            val value=token.text.toString().trim()
            token.text.clear()
            status.text="กำลังตรวจสิทธิ์…"
            WbCloudQueue.connect(applicationContext,value){ok->
                if(!isDestroyed)status.text=if(ok)WbCloudQueue.status(this) else WbCloudQueue.pairingError?:"เชื่อมไม่ได้ • ตรวจรหัสและเครือข่าย"
            }
        }
        body.addView(button)
        body.addView(ui.button("ลองส่งรายการที่ต้องตรวจใหม่",OverlayPanelViews.SURFACE){
            WbCloudQueue.retryBlocked(applicationContext){if(!isDestroyed)status.text=WbCloudQueue.status(this)}
        })
        body.addView(ui.button("หยุดการซิงก์ (เก็บข้อมูลทั้งหมด)",OverlayPanelViews.SURFACE){
            WbCloudQueue.disconnect(applicationContext);status.text=WbCloudQueue.status(this)
        })
        body.addView(ui.button("กลับ",OverlayPanelViews.SURFACE){finish()})
    }
}
