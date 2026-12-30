package com.wutflow.app.pool

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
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
 * aiming input or WF services can initiate a gesture here. */
class PoolPowerAccess : AccessibilityService() {
    override fun onServiceConnected() { service=WeakReference(this) }
    override fun onAccessibilityEvent(event:AccessibilityEvent?) = Unit
    override fun onInterrupt() { inFlight?.invoke() }
    override fun onDestroy() {
        if (service.get()===this) service.clear()
        inFlight?.invoke()
        super.onDestroy()
    }

    private var inFlight:(()->Unit)?=null

    @Suppress("DEPRECATION")
    private fun permitted(owner:PoolObserver,p:PowerPlan):Boolean {
        if (GameSession.switching || Game.selected(this)!=Game.POOL || !ScreenCaptureService.active ||
            FloatingOverlayService.poolObserver()!==owner || FloatingOverlayService.poolPaused() ||
            getSystemService(PowerManager::class.java)?.isInteractive!=true ||
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked!=false) return false
        val root=rootInActiveWindow ?: return false
        if (root.packageName?.toString()!=Game.POOL.packageName) return false
        val window=Rect().also { root.getBoundsInScreen(it) }
        val screen=DisplayMetrics()
        requireNotNull(getSystemService(WindowManager::class.java)).defaultDisplay.getRealMetrics(screen)
        return screen.widthPixels==p.screenW && screen.heightPixels==p.screenH &&
            window.width()>=p.screenW*.88 && window.height()>=p.screenH*.82 &&
            window.contains(p.x,p.y) && window.contains(p.x,p.endY)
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
        /** Null means the one authorised attempt was dispatched. */
        internal fun trigger(owner:PoolObserver,button:Rect,strip:Rect):String? {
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
