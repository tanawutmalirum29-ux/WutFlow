package com.wutflow.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/** No external intent, imported file, or saved flow can dispatch gestures. */
class HarvestAccess : AccessibilityService() {
    override fun onServiceConnected() {
        instance = WeakReference(this); wgWindowEpoch++;wbObservationIdentity.invalidate();wbGestureIdentity.invalidate()
        // Window metadata (owner/geometry only) lets WG reject taps intercepted
        // by a foreign overlay or payment window. No child text is collected.
        runCatching { serviceInfo=serviceInfo.apply {
            flags=flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            eventTypes=eventTypes or AccessibilityEvent.TYPE_WINDOWS_CHANGED
        } }
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if(event?.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event?.eventType==AccessibilityEvent.TYPE_WINDOWS_CHANGED){
            wgWindowEpoch++
            // Do not let the app's own non-touchable ghost create a new
            // read-only session identity. Re-validate actual game ownership
            // and higher foreign windows after every window event while WB
            // observation is active. Strict gesture epoch remains unchanged.
            if(wbObservationIdentity.active){
                val sender=event?.packageName?.toString()
                // Explicit foreign foreground transitions invalidate even
                // if the window has vanished by the next sample.
                if(event?.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                    sender!=null && sender!=packageName && sender!=Game.BLOCK.packageName)
                    wbObservationIdentity.invalidate()
                else wbTarget(Game.BLOCK.packageName,observation=true)
            }
            if(wbGestureIdentity.active){
                val sender=event?.packageName?.toString()
                val id=event?.windowId?:-1
                val suppliedOwnOrGame=sender==packageName||sender==Game.BLOCK.packageName
                val identifiedOwnOrGame=wbGestureIdentity.knownWindow(id)||runCatching{
                    windows.firstOrNull{it.id==id}?.root?.packageName?.toString().let{it==packageName||it==Game.BLOCK.packageName}
                }.getOrDefault(false)
                // Invalidate on explicit foreign focus even if it disappears
                // before a later sample. Do not keep an epoch for an unknown
                // new window. The same game and all overlapping foreign
                // layers are checked again even for our own overlay event.
                val safeEvent=suppliedOwnOrGame || sender==null&&identifiedOwnOrGame
                if(!safeEvent)wbGestureIdentity.invalidate()
                else wbTarget(Game.BLOCK.packageName,observation=false)
            }
        }
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.packageName?.toString() != GAME)
            onWindowChange?.invoke()
    }

    override fun onInterrupt() { wgWindowEpoch++;wbObservationIdentity.invalidate();wbGestureIdentity.invalidate();onLost?.invoke() }
    override fun onDestroy() {
        if (instance.get() === this) {
            instance.clear()
            wgWindowEpoch++;wbObservationIdentity.invalidate();wbGestureIdentity.invalidate()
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
        internal fun windowCaptureService():AccessibilityService? = instance.get()

        // Used only to keep an already paused map session while W owns keyboard focus.
        // This never grants permission to capture, analyze a frame or send a gesture.
        internal fun ownWindow(): Boolean {
            val service = instance.get() ?: return false
            return runCatching { service.rootInActiveWindow?.packageName?.toString() == service.packageName }
                .getOrDefault(false)
        }

        // WG is a separate explicit runtime. It cannot use the WF gesture
        // methods and never dispatches outside the selected Gardenscapes window.
        @Volatile private var wgWindowEpoch=0L
        private val wbObservationIdentity=com.wutflow.app.block.WbObservationWindowIdentity()
        private val wbGestureIdentity=com.wutflow.app.block.WbGestureWindowIdentity()
        internal fun wgGeneration()=wgWindowEpoch
        internal fun resetWbObservationIdentity(){wbObservationIdentity.invalidate()}
        /** WB reads only current window ownership and geometry, never child node text.
         * The caller must explicitly confirm the displayed package before capture.
         * Known other WutFlow games/system apps are not eligible. */
        internal fun wbTarget(expected:String?,observation:Boolean=false):com.wutflow.app.block.WbCaptureTarget? {
            // Non-local early returns must also clear the observation identity.
            val result=runCatching { wbTargetChecked(expected,observation) }.getOrNull()
            if(result==null){if(observation)wbObservationIdentity.invalidate()else wbGestureIdentity.invalidate()}
            return result
        }
        private fun wbTargetChecked(expected:String?,observation:Boolean):com.wutflow.app.block.WbCaptureTarget? {
            val service=instance.get()?:return null
            if(GameSession.switching || Game.selected(service)!=Game.BLOCK)return null
            val epoch=wgWindowEpoch
            return runCatching {
                val root=service.rootInActiveWindow?:return null
                val id=root.packageName?.toString()?:return null
                if(id!=Game.BLOCK.packageName || (expected!=null && expected!=id) ||
                    !com.wutflow.app.block.WbGeometry.packageAllowed(id))return null
                val app=service.packageManager.getApplicationInfo(id,0)
                if((app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 ||
                    service.packageManager.getLaunchIntentForPackage(id)==null)return null
                val windows=service.windows
                val active=windows.firstOrNull{it.id==root.windowId && it.type==AccessibilityWindowInfo.TYPE_APPLICATION}
                    ?:return null
                val rect=Rect();root.getBoundsInScreen(rect)
                val manager=service.getSystemService(android.view.WindowManager::class.java)?:return null
                val metrics=android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                manager.defaultDisplay.getRealMetrics(metrics)
                @Suppress("DEPRECATION")
                val rotation=manager.defaultDisplay.rotation
                val w=metrics.widthPixels;val h=metrics.heightPixels
                if(w<=0 || h<=0 || rect.width()<w*.88 || rect.height()<h*.82 ||
                    rect.left<0 || rect.top<0 || rect.right>w || rect.bottom>h)return null
                if(windows.any{window->
                    if(window.id==active.id || window.layer<=active.layer)false
                    else {
                        val other=Rect();window.getBoundsInScreen(other)
                        Rect.intersects(rect,other) && window.root?.packageName?.toString()!=service.packageName
                    }
                })return null
                if(epoch!=wgWindowEpoch)return null
                val viewport=com.wutflow.app.block.WbRect(rect.left.toDouble()/w,rect.top.toDouble()/h,
                    rect.right.toDouble()/w,rect.bottom.toDouble()/h)
                val geometry=com.wutflow.app.block.WbGeometry(id,w,h,rotation,viewport)
                if(!geometry.valid)return null
                val generation=if(observation)wbObservationIdentity.observe(active.id,geometry)else wbGestureIdentity.observe(active.id,geometry,
                    windows.filter{it.root?.packageName?.toString()==service.packageName}.map{it.id}.toSet())
                com.wutflow.app.block.WbCaptureTarget(geometry,generation)
            }.getOrNull()
        }
        internal fun wgForeground(): Boolean {
            val service=instance.get() ?: return false
            if(GameSession.switching || Game.selected(service)!=Game.GARDENSCAPES)return false
            return runCatching {
                val root=service.rootInActiveWindow ?: return false
                val rect=Rect();root.getBoundsInScreen(rect)
                val screen=service.resources.displayMetrics
                root.packageName?.toString()==Game.GARDENSCAPES.packageName &&
                    rect.width()>=screen.widthPixels*.88 && rect.height()>=screen.heightPixels*.82
            }.getOrDefault(false)
        }
        internal fun wgPerform(points:List<OverlayPoint>, finished:(Boolean)->Unit):Boolean {
            val service=instance.get() ?: return false
            if(points.size !in 1..2 || !wgForeground())return false
            val clear=runCatching {
                val root=service.rootInActiveWindow ?: return false
                val gameWindowId=root.windowId
                val windows=service.windows
                val gameWindow=windows.firstOrNull { it.id==gameWindowId && it.type==AccessibilityWindowInfo.TYPE_APPLICATION }
                    ?: return false
                val hit=Rect(points.minOf{it.x}-6,points.minOf{it.y}-6,points.maxOf{it.x}+7,points.maxOf{it.y}+7)
                // Reject any higher-layer foreign window intersecting the gesture
                // (including partial overlays). The collapsed own bubble is
                // additionally checked by the independent WG dispatch gate.
                windows.none { window ->
                    if(window.id==gameWindowId || window.layer<=gameWindow.layer) false
                    else {
                        val bounds=Rect();window.getBoundsInScreen(bounds)
                        Rect.intersects(bounds,hit)
                    }
                }
            }.getOrDefault(false)
            if(!clear || !wgForeground())return false
            val path=Path().apply {
                moveTo(points[0].x.toFloat(),points[0].y.toFloat())
                if(points.size==2)lineTo(points[1].x.toFloat(),points[1].y.toFloat())
            }
            val gesture=GestureDescription.Builder().addStroke(
                GestureDescription.StrokeDescription(path,0L,if(points.size==1)74L else 330L)).build()
            return runCatching {
                service.dispatchGesture(gesture,object:GestureResultCallback(){
                    override fun onCompleted(gestureDescription:GestureDescription?)=finished(true)
                    override fun onCancelled(gestureDescription:GestureDescription?)=finished(false)
                },null)
            }.getOrDefault(false)
        }

        /** WB-only one-use drag lease. Existing WF/WP/WG gesture routes are
         * unchanged. Foreground, exact window generation, fresh capture,
         * signed field-test/user-session lease, path and overlay all checked
         * again immediately before dispatch on the main looper. */
        internal fun wbPerform(request:com.wutflow.app.block.control.WbDragRequest,finished:(Boolean)->Unit,diagnostic:(String)->Unit={}):Boolean {
            fun reject(code:String):Boolean{diagnostic(code);return false}
            val service=instance.get()?:return reject("accessibility_missing")
            if(ScreenCaptureService.cleanObservation)return reject("clean_observation")
            if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())return reject("not_main_thread")
            if(FloatingOverlayService.wbPaused())return reject("overlay_paused")
            fun current()=wbTarget(request.target.geometry.packageId)?.let{
                com.wutflow.app.block.control.WbLiveTarget(it.geometry,it.generation)
            }
            if(!request.valid(android.os.SystemClock.elapsedRealtime(),current()))return reject("lease_or_target_invalid")
            val a=request.source;val b=request.destination
            val route=listOfNotNull(a,request.waypoint,b)
            val hit=Rect(route.minOf{it.x}-7,route.minOf{it.y}-7,route.maxOf{it.x}+8,route.maxOf{it.y}+8)
            val geometry=request.target.geometry
            val v=geometry.viewport
            if(hit.left<v.left*geometry.screenWidth || hit.right>v.right*geometry.screenWidth ||
                hit.top<v.top*geometry.screenHeight || hit.bottom>v.bottom*geometry.screenHeight)return reject("path_outside_game")
            val bubble=FloatingOverlayService.bubbleBounds()?:return reject("bubble_unknown")
            if(Rect.intersects(bubble,hit))return reject("bubble_path_overlap")
            val clear=runCatching {
                val root=service.rootInActiveWindow?:return reject("root_missing")
                val game=service.windows.firstOrNull{it.id==root.windowId && it.type==AccessibilityWindowInfo.TYPE_APPLICATION}?:return reject("game_window_missing")
                service.windows.none{window->
                    if(window.id==game.id || window.layer<=game.layer)false
                    else {val bounds=Rect();window.getBoundsInScreen(bounds);Rect.intersects(bounds,hit)}
                }
            }.getOrDefault(false)
            if(!clear)return reject("higher_window_path_overlap")
            if(FloatingOverlayService.wbPaused())return reject("overlay_paused_final")
            if(!request.claim(android.os.SystemClock.elapsedRealtime(),current()))return reject("claim_rejected")
            // Dispatch only one authorized continuous drag; never retry/tap.
            val path=Path().apply{moveTo(a.x.toFloat(),a.y.toFloat());request.waypoint?.let{lineTo(it.x.toFloat(),it.y.toFloat())};lineTo(b.x.toFloat(),b.y.toFloat())}
            val gesture=GestureDescription.Builder().addStroke(
                GestureDescription.StrokeDescription(path,0L,request.durationMs)).build()
            val once=java.util.concurrent.atomic.AtomicBoolean(false)
            val result=runCatching{
                service.dispatchGesture(gesture,object:GestureResultCallback(){
                    override fun onCompleted(gestureDescription:GestureDescription?){if(once.compareAndSet(false,true))finished(true)}
                    override fun onCancelled(gestureDescription:GestureDescription?){if(once.compareAndSet(false,true))finished(false)}
                },null)
            }.getOrDefault(false)
            diagnostic(if(result)"android_dispatch_accepted" else "android_dispatch_rejected")
            return result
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
