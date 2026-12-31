package com.wutflow.app.pool

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.*
import java.util.concurrent.Executors

/** One-time scoped upload pairing, not an account login. */
class WpShotSetupActivity:Activity() {
    private val io=Executors.newSingleThreadExecutor()
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(32,64,32,32) }
        root.addView(TextView(this).apply { text="เชื่อมคลัง GitHub ส่วนตัว WP ครั้งเดียว • ไม่ต้องล็อกอิน GitHub ในแอป" })
        val field=EditText(this).apply {
            hint="รหัสส่งคลิป WP";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled=false;importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val status=TextView(this)
        val button=Button(this).apply { text="เชื่อมสิทธิ์" }
        root.addView(field);root.addView(button);root.addView(status)
        setContentView(root)
        button.setOnClickListener {
            val code=field.text.toString().trim();field.text.clear();button.isEnabled=false
            io.execute {
                val ok=runCatching { WpShotInbox.connect(applicationContext,code) }.isSuccess
                runOnUiThread {
                    if(ok){Toast.makeText(this,"เชื่อมแล้ว • กลับเข้าเกมแล้วเปิดส่งอัตโนมัติ",Toast.LENGTH_LONG).show();finish()}
                    else { status.text="ยังเชื่อมไม่ได้ • ตรวจรหัสและเน็ต";button.isEnabled=true }
                }
            }
        }
    }
    override fun onDestroy(){io.shutdown();super.onDestroy()}
}
