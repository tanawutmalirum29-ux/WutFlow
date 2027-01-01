package com.wutflow.app.pool.bridge

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/** One explicit owner approval for an existing paired device. Launch with
 * startActivityForResult from official WutBrowser. No account/sign-in. */
class WpRemoteConsentActivity:Activity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        val caller=callingPackage
        if(caller!=WpCaller.PACKAGE||!runCatching{WpCaller.verified(this,packageManager.getPackageUid(caller!!,0))}.getOrDefault(false)){
            setResult(RESULT_CANCELED);finish();return
        }
        val session=intent.getStringExtra("sessionId").orEmpty()
        val device=intent.getStringExtra("deviceId").orEmpty()
        if(!WpWire.id(session)||!WpWire.id(device)){finish();return}
        if(!WpRemoteNotice.available(this)){
            AlertDialog.Builder(this).setMessage("ต้องเปิดการแจ้งเตือน WutFlow เพื่อให้เจ้าของหยุดการควบคุมได้").setPositiveButton("ตกลง"){_,_->finish()}.setOnCancelListener{finish()}.show()
            return
        }
        val dialog=AlertDialog.Builder(this).setTitle("อนุญาต WP Live Lab")
            .setMessage("WutBrowser • เครื่องจับคู่ $device\nดูข้อมูลหรือแก้ค่าทดลองเท่านั้น ไม่สั่งยิงเกม สิทธิ์สูงสุด 30 นาที หยุดได้จากการแจ้งเตือน")
            .setPositiveButton("แก้ค่าทดลอง"){_,_->approve(session,device,WpScope.EXPERIMENT)}
            .setNeutralButton("ดูข้อมูลเท่านั้น"){_,_->approve(session,device,WpScope.READ)}
            .setNegativeButton("ปฏิเสธ"){_,_->finish()}.setOnCancelListener{finish()}.show()
        for(button in listOf(AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL)){
            dialog.getButton(button).filterTouchesWhenObscured=true
            dialog.getButton(button).setOnTouchListener { _, event -> event.flags and 2 != 0 }
        }
    }
    private fun approve(session:String,device:String,scope:WpScope){
        if(!WpRemoteNotice.available(this)){finish();return}
        val grant=WpBridgeRuntime.bridge.grant(session,device,scope)
        if(!WpRemoteNotice.show(this,grant)){WpBridgeRuntime.bridge.revoke();finish();return}
        setResult(RESULT_OK,Intent().putExtra("sessionId",session).putExtra("deviceId",device).putExtra("scope",scope.name))
        finish()
    }
}
internal object WpRemoteNotice {
    private const val CHANNEL="wp_remote_lab"
    private const val ID=45104
    private var context:Context?=null
    private var currentSession:String?=null
    private val handler=Handler(Looper.getMainLooper())
    fun available(c:Context):Boolean{
        val nm=c.getSystemService(NotificationManager::class.java)?:return false
        nm.createNotificationChannel(NotificationChannel(CHANNEL,"WP Live Lab",NotificationManager.IMPORTANCE_LOW))
        return nm.areNotificationsEnabled()&&(nm.getNotificationChannel(CHANNEL)?.importance?:NotificationManager.IMPORTANCE_NONE)!=NotificationManager.IMPORTANCE_NONE
    }
    @Synchronized fun show(c:Context,g:WpGrant):Boolean = runCatching {
        context=c.applicationContext;currentSession=g.session
        val stop=PendingIntent.getBroadcast(c,ID,Intent(c,WpBridgeStopReceiver::class.java).putExtra("generation",g.generation),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification=Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_close_clear_cancel)
            .setContentTitle("WP Live Lab • ${g.scope.name}").setContentText("เครื่อง ${g.device} • แตะเพื่อหยุด")
            .setContentIntent(stop).setOngoing(true).addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(c,android.R.drawable.ic_menu_close_clear_cancel),"หยุด",stop).build()).build()
        requireNotNull(c.getSystemService(NotificationManager::class.java)).notify(ID,notification)
        handler.postDelayed({if(WpBridgeRuntime.bridge.current()?.generation==g.generation)WpBridgeRuntime.bridge.revoke()},30*60_000L)
        true
    }.getOrDefault(false)
    @Synchronized fun clear(session:String){
        if(currentSession==session){context?.getSystemService(NotificationManager::class.java)?.cancel(ID);currentSession=null}
    }
}
class WpBridgeStopReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(WpBridgeRuntime.bridge.current()?.generation==intent.getLongExtra("generation",-1L))WpBridgeRuntime.stopByOwner(context)
    }
}
