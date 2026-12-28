package com.wutflow.app

import com.wutflow.app.WutStyle.actionStyle
import com.wutflow.app.WutStyle.information
import com.wutflow.app.WutStyle.toolbar

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors

/** Explicit check/download followed by the system installer. All network and
 * archive verification runs off the main thread. No silent installation. */
class AppUpdateActivity:Activity() {
    private val thai by lazy{getSharedPreferences("MainActivity",MODE_PRIVATE).getBoolean("thai",true)}
    private fun tr(th:String,en:String)=if(thai)th else en
    private lateinit var body:LinearLayout
    private var available:AppUpdate?=null
    private var downloaded:AppUpdates.Downloaded?=null
    private var busy=false
    private var message=""
    private var percent:Int?=null
    private lateinit var status:TextView
    private lateinit var progress:ProgressBar
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun label(value:String,size:Float=15f)=TextView(this).apply{
        text=value;textSize=size;setTextColor(WutStyle.ink);setPadding(0,dp(8),0,dp(8));body.addView(this)
    }
    private fun button(value:String,enabled:Boolean=true,action:()->Unit){
        body.addView(Button(this).apply {
            this.text = value
            actionStyle(primary = true)
            isEnabled = enabled
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(6) })
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(12),dp(16),dp(20))}
        setContentView(ScrollView(this).apply{
            addView(body);setBackgroundColor(WutStyle.canvas)
            setOnApplyWindowInsetsListener{v,i->
                @Suppress("DEPRECATION")
                v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom);i
            }
        })
        if (BuildConfig.DEBUG) render() else restoreDownload()
    }

    private fun restoreDownload() {
        busy = true
        message = tr("กำลังตรวจไฟล์อัปเดตที่เก็บไว้…","Checking saved update…")
        render()
        val app = applicationContext
        worker.execute {
            val restored = runCatching { AppUpdates.staged(app) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                downloaded = restored
                available = restored?.info
                busy = false
                message = if (restored == null) "" else tr("ตรวจไฟล์ที่เก็บไว้แล้ว • พร้อมติดตั้ง","Saved update verified • ready to install")
                render()
            }
        }
    }

    override fun onResume(){super.onResume();if(::body.isInitialized && !busy)render()}
    private fun render(){
        body.removeAllViews()
        body.addView(toolbar(tr("อัปเดตแอป WutFlow","Update WutFlow app"), tr("กลับ","Back")))
        label(tr("รุ่นที่ติดตั้ง ","Installed version ")+BuildConfig.VERSION_NAME).information()
        label(tr("ดาวน์โหลดจาก GitHub ทางการในแอป ตรวจ SHA-256 และลายเซ็นก่อนเปิดตัวติดตั้ง Android ข้อมูลเดิมไม่ถูกลบ",
            "Download from the official GitHub release in the app. Verify checksum and signer before Android installation. Existing data is retained."),13f)
        status=label(message.ifEmpty{tr("กดตรวจรุ่นล่าสุด","Check the latest version")},15f).information()
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{
            max=100;isIndeterminate=percent==null;this.progress=percent?:0
            visibility=if(busy)android.view.View.VISIBLE else android.view.View.GONE
        };body.addView(progress,LinearLayout.LayoutParams(-1,dp(10)))
        button(tr("ตรวจอัปเดตแอป","Check app update"),!busy){checkLatest()}
        available?.let{next->
            label(tr("รุ่นใหม่ ","New version ")+next.version)
            if(downloaded==null)button(tr("ดาวน์โหลด APK ","Download APK ")+next.version,!busy && !BuildConfig.DEBUG){download(next)}
            else button(tr("ติดตั้งรุ่น ","Install version ")+next.version,!busy){install()}
            if (!BuildConfig.DEBUG) button(tr("เปิดรุ่นนี้บน GitHub","Open release on GitHub"),!busy) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW,AppUpdates.releasePage(next))) }
                    .onFailure { status.text = tr("เปิดเบราว์เซอร์ไม่ได้","Could not open browser") }
            }
        }
        if(BuildConfig.DEBUG)label(tr("รุ่นทดสอบไม่อนุญาตติดตั้ง APK ทางการทับลายเซ็นทดสอบ","Debug build cannot install over a different signer."),13f)
        label(tr("เมื่อติดตั้ง ระบบ Android จะขอให้ยืนยันเอง • AI อัปเดตแยกได้จากความจำ AI หรือหน้าต่าง W",
            "Android asks you to confirm installation. AI updates separately from AI memory or floating W."),13f)
    }
    private fun checkLatest(){
        if(busy)return
        busy=true;percent=null;message=tr("กำลังตรวจรุ่น…","Checking version…");render()
        worker.execute{
            val res=runCatching{AppUpdates.latest()}
            runOnUiThread{
                if(isFinishing||isDestroyed)return@runOnUiThread
                busy=false
                res.onSuccess{next->
                    if(AppUpdates.newer(next,BuildConfig.VERSION_CODE.toLong(),BuildConfig.VERSION_NAME)){
                        if(available!=next){downloaded=null;available=next}
                        message=tr("พบรุ่นใหม่ ","New version available ")+next.version
                    }else{available=null;downloaded=null;message=tr("แอปเป็นรุ่นล่าสุดแล้ว","App is up to date")}
                }.onFailure{message=tr("ตรวจรุ่นไม่สำเร็จ • ลองใหม่","Could not check version. Retry.")}
                render()
            }
        }
    }
    private fun download(next:AppUpdate){
        if(busy)return
        busy=true;percent=null;message=tr("กำลังดาวน์โหลด…","Downloading…");render()
        val app=applicationContext
        worker.execute{
            val result=runCatching{AppUpdates.download(app,next){pct->
                runOnUiThread{
                    if(isFinishing||isDestroyed)return@runOnUiThread
                    percent=pct;progress.isIndeterminate=pct==null;progress.progress=pct?:0
                    status.text=tr("กำลังดาวน์โหลด ","Downloading ")+(pct?.let{"$it%"}?:"")
                }
            }}
            runOnUiThread{
                if(isFinishing||isDestroyed)return@runOnUiThread
                busy=false
                result.onSuccess{downloaded=it;message=tr("ตรวจไฟล์และลายเซ็นแล้ว • พร้อมติดตั้ง","Checksum and signer verified • ready to install")}
                    .onFailure {
                        downloaded = null
                        message = when (it) {
                            is SecurityException -> tr("SHA-256 หรือลายเซ็นไม่ตรง • ยกเลิกการติดตั้ง","Checksum or signer mismatch • installation blocked")
                            is IOException -> tr("ดาวน์โหลดไม่ครบ • ตรวจเน็ตและพื้นที่ว่าง แล้วกดดาวน์โหลดเพื่อลองต่อ","Check network and storage, then tap download to resume.")
                            else -> tr("ตรวจไฟล์อัปเดตไม่สำเร็จ • ยังไม่ติดตั้ง","Could not verify this update • not installed")
                        }
                    }
                render()
            }
        }
    }
    private fun install(){
        val update=downloaded?:return
        if(busy)return
        if(!packageManager.canRequestPackageInstalls()){
            message=tr("อนุญาตติดตั้งแอปจาก WutFlow แล้วกลับมากดติดตั้งอีกครั้ง",
                "Allow installation from WutFlow, then return and tap Install again.")
            render()
            runCatching{startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+packageName)))}
                .onFailure{status.text=tr("เปิดการตั้งค่าไม่สำเร็จ","Could not open settings")}
            return
        }
        busy=true;percent=null;message=tr("ตรวจไฟล์ก่อนติดตั้ง…","Verifying before install…");render()
        val app=applicationContext
        worker.execute{
            val result=runCatching { AppUpdates.installIntent(app,update) }
            runOnUiThread{
                if(isFinishing||isDestroyed)return@runOnUiThread
                busy=false
                result.onSuccess { installer ->
                    message=tr("ยืนยันการติดตั้งในหน้าต่าง Android","Confirm installation in Android")
                    render()
                    runCatching { startActivity(installer) }
                        .onFailure { status.text=tr("เปิดตัวติดตั้งไม่ได้ • ลองใหม่","Could not open installer. Retry.") }
                }.onFailure {
                    downloaded = null
                    message = when (it) {
                        is FileNotFoundException -> tr("ไม่พบไฟล์ที่เก็บไว้ • กดดาวน์โหลดอีกครั้ง","Saved file missing • download again")
                        is SecurityException -> tr("SHA-256 หรือลายเซ็นไม่ตรง • ยกเลิกการติดตั้ง","Checksum or signer mismatch • installation blocked")
                        else -> tr("อ่าน APK ไม่ได้หรือรุ่นไม่ตรง • ยังไม่ติดตั้ง","Unreadable APK or wrong version • not installed")
                    }
                    render()
                }
            }
        }
    }
    companion object{private val worker=Executors.newSingleThreadExecutor()}
}
