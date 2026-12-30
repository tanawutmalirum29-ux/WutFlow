package com.wutflow.app.pool

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.graphics.Path
import android.graphics.Rect
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.wutflow.app.FloatingOverlayService
import com.wutflow.app.Game
import com.wutflow.app.GameSession
import com.wutflow.app.ScreenCaptureService
import java.lang.ref.WeakReference

/** Dedicated WP permission. No imported actions, arbitrary paths, timers,
 * remote instructions or WF services can initiate a gesture here. */
class PoolPowerAccess : AccessibilityService() {
    override fun onServiceConnected() { service=WeakReference(this) }
    override fun onAccessibilityEvent(event:AccessibilityEvent?) = Unit
    override fun onInterrupt() {
        FloatingOverlayService.poolObserver()?.lab?.stop("สิทธิ์ควบคุมหยุดทำงาน")
        inFlight?.invoke()
    }
    override fun onDestroy() {
        if (service.get()===this) service.clear()
        onInterrupt()
        super.onDestroy()
    }

    private var inFlight:(()->Unit)?=null

    @Suppress("DEPRECATION")
    private fun foreground(owner:PoolObserver,w:Int,h:Int):Rect? {
        if (GameSession.switching || Game.selected(this)!=Game.POOL || !ScreenCaptureService.active ||
            FloatingOverlayService.poolObserver()!==owner || FloatingOverlayService.poolPaused() ||
            getSystemService(PowerManager::class.java)?.isInteractive!=true ||
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked!=false) return null
        val root=rootInActiveWindow ?: return null
        if (root.packageName?.toString()!=Game.POOL.packageName) return null
        val window=Rect().also { root.getBoundsInScreen(it) }
        val screen=DisplayMetrics()
        requireNotNull(getSystemService(WindowManager::class.java)).defaultDisplay.getRealMetrics(screen)
        if (screen.widthPixels!=w || screen.heightPixels!=h || window.width()<w*.88 || window.height()<h*.82)
            return null
        owner.lab?.let { if (!it.running || !offline(this)) return null }
        return window
    }
    private fun permitted(owner:PoolObserver,p:PowerPlan)=foreground(owner,p.screenW,p.screenH)?.let {
        it.contains(p.x,p.y) && it.contains(p.x,p.endY)
    }==true

    private fun act(owner:PoolObserver,action:LabAction,button:Rect,strip:Rect):Boolean {
        val lab=owner.lab ?: return false
        val s=action.screen
        if (inFlight!=null || !lab.claim(action,SystemClock.elapsedRealtime())) return false
        val window=foreground(owner,s.sw,s.sh) ?: return false
        fun clear(a:V,b:V):Boolean {
            val r=Rect(minOf(a.x,b.x).toInt()-3,minOf(a.y,b.y).toInt()-3,
                maxOf(a.x,b.x).toInt()+4,maxOf(a.y,b.y).toInt()+4)
            return window.contains(r) && !Rect.intersects(r,button) && !Rect.intersects(r,strip)
        }
        val drag=when (action) {
            is LabAction.Shoot -> {
                val p=action.plan
                if (!lab.settings.allowsPower(p.target) || p.endY-p.y>p.spanPx*lab.settings.cap/100 ||
                    !clear(V(p.x.toDouble(),p.y.toDouble()),V(p.x.toDouble(),p.endY.toDouble())) ||
                    owner.practice.currentPlan()!==p || owner.practice.begin(SystemClock.elapsedRealtime())!==p) return false
                if (pull(owner,owner.practice,p)) return true
                owner.practice.released(p,SystemClock.elapsedRealtime(),false)
                return false
            }
            is LabAction.Rotate -> action.path
            is LabAction.Spin -> LabDrag(action.point,action.point)
        }
        val a=s.project(drag.from)
        val b=s.project(drag.to)
        if (!clear(a,b) || (a-b).length()>s.sh*.4 || !lab.running ||
            SystemClock.elapsedRealtime()-action.time !in 0..200) return false
        val path=Path().apply {
            moveTo(a.x.toFloat(),a.y.toFloat())
            if (a!=b) lineTo(b.x.toFloat(),b.y.toFloat())
        }
        val stroke=GestureDescription.StrokeDescription(path,0,if (a==b) 65L else 160L)
        val gesture=GestureDescription.Builder().addStroke(stroke).build()
        inFlight={ lab.stop("คำสั่งถูกยกเลิก") }
        val sent=runCatching { dispatchGesture(gesture,object:GestureResultCallback() {
            private fun finish(ok:Boolean) {
                inFlight=null
                lab.delivered(ok && runCatching { foreground(owner,s.sw,s.sh)!=null }.getOrDefault(false),
                    SystemClock.elapsedRealtime())
            }
            override fun onCompleted(gestureDescription:GestureDescription?)=finish(true)
            override fun onCancelled(gestureDescription:GestureDescription?)=finish(false)
        },null) }.getOrDefault(false)
        if (!sent) inFlight=null
        return sent
    }

    private fun pull(owner:PoolObserver,session:PowerPractice,p:PowerPlan):Boolean {
        if (inFlight!=null || !permitted(owner,p) ||
            SystemClock.elapsedRealtime()-p.capturedAt !in 0..200) return false
        val path=Path().apply { moveTo(p.x.toFloat(),p.y.toFloat()); lineTo(p.x.toFloat(),p.endY.toFloat()) }
        val stroke=GestureDescription.StrokeDescription(path,0,p.dragMs,true)
        var cancelled=false
        inFlight={ cancelled=true }
        fun finish(ok:Boolean) {
            inFlight=null
            session.released(p,SystemClock.elapsedRealtime(),ok && !cancelled)
            owner.lab?.delivered(ok && !cancelled,SystemClock.elapsedRealtime())
        }
        fun send(s:GestureDescription.StrokeDescription,done:()->Unit) {
            val sent=runCatching {
                dispatchGesture(GestureDescription.Builder().addStroke(s).build(),object:GestureResultCallback() {
                    override fun onCancelled(gestureDescription:GestureDescription?)=finish(false)
                    override fun onCompleted(gestureDescription:GestureDescription?)=done()
                },null)
            }.getOrDefault(false)
            if (!sent) finish(false)
        }
        send(stroke) {
            // Finish the existing pointer only. Never issue another DOWN.
            // If ownership has changed, release immediately and discard it.
            if (!runCatching { permitted(owner,p) }.getOrDefault(false)) cancelled=true
            session.held(p,SystemClock.elapsedRealtime())
            val end=Path().apply { moveTo(p.x.toFloat(),p.endY.toFloat()) }
            val up=stroke.continueStroke(end,0,if (cancelled) 1L else p.holdMs,false)
            send(up) { finish(runCatching { permitted(owner,p) }.getOrDefault(false)) }
        }
        return true
    }

    companion object {
        private var service=WeakReference<PoolPowerAccess>(null)
        internal val connected get()=service.get()!=null
        @Suppress("DEPRECATION")
        internal fun offline(context:Context)=runCatching {
            val cm=requireNotNull(context.getSystemService(ConnectivityManager::class.java))
            cm.activeNetwork==null && cm.allNetworks.none {
                cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)!=false
            }
        }.getOrDefault(false)
        internal fun perform(owner:PoolObserver,action:LabAction,button:Rect,strip:Rect) {
            if (!runCatching { service.get()?.act(owner,action,button,strip)==true }.getOrDefault(false))
                owner.lab?.stop("ตรวจจอ สิทธิ์ หรือมีแถบบัง")
        }
        /** Null means the one authorised attempt was dispatched. */
        internal fun trigger(owner:PoolObserver,button:Rect,strip:Rect):String? {
            if (owner.lab!=null) return "กำลังเล่นอัตโนมัติ"
            val session=owner.practice
            val current=service.get() ?: return "เปิดสิทธิ์ WutFlow • WP ฝึกแรง"
            if (current.inFlight!=null) return "รอช็อตนี้จบก่อน"
            val plan=session.begin(SystemClock.elapsedRealtime()) ?: return session.hint()
            val path=Rect(plan.x-1,plan.y,plan.x+2,plan.endY+1)
            val reason=when {
                Rect.intersects(button,path) || Rect.intersects(strip,path) -> "ย้าย W และแถบ WP ให้พ้นแถบแรงซ้าย"
                !runCatching { current.pull(owner,session,plan) }.getOrDefault(false) -> "เปิด 8 Ball Pool เต็มจอแล้วแตะ W อีกครั้ง"
                else -> null
            }
            if (reason!=null) session.released(plan,SystemClock.elapsedRealtime(),false)
            return reason
        }
    }
}
