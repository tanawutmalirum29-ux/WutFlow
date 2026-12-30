package com.wutflow.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/** No external intent, imported file, or saved flow can dispatch gestures. */
class HarvestAccess : AccessibilityService() {
    override fun onServiceConnected() { instance = WeakReference(this) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.packageName?.toString() != GAME)
            onWindowChange?.invoke()
    }

    override fun onInterrupt() { onLost?.invoke() }
    override fun onDestroy() {
        if (instance.get() === this) {
            instance.clear()
            onLost?.invoke()
        }
        super.onDestroy()
    }

    // Only check the window owner and bounds. Never traverse child nodes or collect text.
    private fun inGame(): Boolean = runCatching {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != GAME) return false
        val rect = Rect()
        root.getBoundsInScreen(rect)
        val screen = resources.displayMetrics
        rect.width() >= screen.widthPixels * .88 && rect.height() >= screen.heightPixels * .82
    }.getOrDefault(false)

    companion object {
        const val GAME = "com.supercell.hayday"
        // Capture the device timing once per gesture so the recorded duration
        // is the exact one used by both simultaneously-starting strokes.
        internal fun pinchTiming():CameraGestureTiming.PinchTiming {
            val hz=runCatching{instance.get()?.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate}.getOrNull()
            return CameraGestureTiming.pinchTiming(Build.VERSION.SDK_INT,hz)
        }
        private var instance = WeakReference<HarvestAccess>(null)
        val connected get() = instance.get() != null
        internal var onWindowChange: (() -> Unit)? = null
        internal var onLost: (() -> Unit)? = null
        internal fun foreground() = instance.get()?.inGame() == true

        // Used only to keep an already paused map session while W owns keyboard focus.
        // This never grants permission to capture, analyze a frame or send a gesture.
        internal fun ownWindow(): Boolean {
            val service = instance.get() ?: return false
            return runCatching { service.rootInActiveWindow?.packageName?.toString() == service.packageName }
                .getOrDefault(false)
        }

        internal fun pinch(gesture:Pinch,timing:CameraGestureTiming.PinchTiming=pinchTiming(),finished:(Boolean)->Unit):Boolean {
            val service = instance.get() ?: return false
            if (!service.inGame()) return false
            val builder = GestureDescription.Builder()
            for ((a,b) in listOf(gesture.first,gesture.second)) {
                if (a == b) return false
                val path = Path().apply {
                    moveTo(a.x.toFloat(),a.y.toFloat())
                    lineTo(b.x.toFloat(),b.y.toFloat())
                }
                builder.addStroke(GestureDescription.StrokeDescription(path,0L,timing.durationMs))
            }
            return runCatching {
                service.dispatchGesture(builder.build(), object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) = finished(true)
                    override fun onCancelled(gestureDescription: GestureDescription?) = finished(false)
                }, null)
            }.getOrDefault(false)
        }

        /** Camera-only immediate straight swipe, separate from the 650ms+
         * minimum for deliberately held crop/stock drags. No leading tap,
         * wait, zero-length leg or continued stroke. */
        internal fun pan(points:List<OverlayPoint>,displayHeight:Int,finished:(Boolean)->Unit):Boolean {
            val service=instance.get()?:return false
            if(points.size!=2 || points[0]==points[1] || !service.inGame() || displayHeight<=0)return false
            val (a,b)=points
            val path=Path().apply{
                moveTo(a.x.toFloat(),a.y.toFloat())
                lineTo(b.x.toFloat(),b.y.toFloat())
            }
            val gesture=GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path,0L,CameraGestureTiming.panMs(points,displayHeight))).build()
            return runCatching{
                service.dispatchGesture(gesture,object:GestureResultCallback(){
                    override fun onCompleted(gestureDescription:GestureDescription?)=finished(true)
                    override fun onCancelled(gestureDescription:GestureDescription?)=finished(false)
                },null)
            }.getOrDefault(false)
        }

        internal fun perform(points: List<OverlayPoint>, durationMs:Long?=null, finished: (Boolean) -> Unit): Boolean {
            val service = instance.get() ?: return false
            if (points.isEmpty() || points.size > 26 || !service.inGame()) return false
            val path = Path().apply {
                moveTo(points.first().x.toFloat(),points.first().y.toFloat())
                for (point in points.drop(1)) lineTo(point.x.toFloat(), point.y.toFloat())
            }
            val duration = if (points.size == 1) 74L else durationMs?.coerceIn(650L,2600L) ?: (points.size*88L).coerceIn(650L,1950L)
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path,0L,duration)).build()
            return runCatching {
                service.dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) = finished(true)
                    override fun onCancelled(gestureDescription: GestureDescription?) = finished(false)
                }, null)
            }.getOrDefault(false)
        }
    }
}
