package com.wutflow.app.pool

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Context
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
    override fun onServiceConnected() {
        service=WeakReference(this); windowGeneration++
        if(android.os.Build.VERSION.SDK_INT>=34)runCatching {
            serviceInfo=serviceInfo.apply {
                flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                eventTypes=eventTypes or AccessibilityEvent.TYPE_WINDOWS_CHANGED
            }
        }
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?) {
        if(event?.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event?.eventType==AccessibilityEvent.TYPE_WINDOWS_CHANGED)windowGeneration++
    }
    override fun onInterrupt() {
        FloatingOverlayService.poolObserver()?.cancelAssist()
        FloatingOverlayService.poolObserver()?.lab?.stop("สิทธิ์ควบคุมหยุดทำงาน",LabStop.CONTROL)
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
        if (GameSession.switching || Game.selected(this)!=Game.POOL || !ScreenCaptureService.active || ScreenCaptureService.cleanObservation ||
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
        if (owner.lab?.running==false) return null
        return window
    }
    private fun permitted(owner:PoolObserver,p:PowerPlan)=foreground(owner,p.screenW,p.screenH)?.let {
        it.contains(p.x,p.y) && it.contains(p.x,p.endY)
    }==true

    private fun clear(window:Rect,button:Rect,strip:Rect,a:V,b:V):Boolean {
        val r=Rect(minOf(a.x,b.x).toInt()-3,minOf(a.y,b.y).toInt()-3,
            maxOf(a.x,b.x).toInt()+4,maxOf(a.y,b.y).toInt()+4)
        return window.contains(r) && !Rect.intersects(r,button) && !Rect.intersects(r,strip)
    }

    private fun act(owner:PoolObserver,action:LabAction,button:Rect,strip:Rect):Boolean {
        val lab=owner.lab ?: return false
        val s=action.screen
        if (action is LabAction.Edit && lab.grid!=null) {
            val window=foreground(owner,s.sw,s.sh) ?: return false
            if (!clear(window,button,strip,s.project(action.path.from),s.project(action.path.to)))
                return lab.blockedPlacement(action)
        }
        if (inFlight!=null || !lab.claim(action,SystemClock.elapsedRealtime())) return false
        val window=foreground(owner,s.sw,s.sh) ?: return false
        val drag=when (action) {
            is LabAction.Shoot -> {
                val p=action.plan
                if (!lab.settings.allowsPower(p.target) || p.endY-p.y>p.spanPx*lab.settings.cap/100 ||
                    !clear(window,button,strip,V(p.x.toDouble(),p.y.toDouble()),V(p.x.toDouble(),p.endY.toDouble())) ||
                    owner.practice.currentPlan()!==p || owner.practice.begin(SystemClock.elapsedRealtime())!==p) return false
                if (pull(owner,owner.practice,p)) return true
                owner.practice.released(p,SystemClock.elapsedRealtime(),false)
                return false
            }
            is LabAction.Edit -> return arrange(owner,action,window,button,strip)
            is LabAction.Rack -> {
                if (lab.learning?.arranging==true) return false
                if (!lab.settings.untimed) return false
                LabDrag(action.point,action.point)
            }
            is LabAction.Rotate -> {
                if (lab.settings.untimed && action.path.sweep!=null)
                    return HeldRotation(owner,action,window,button,strip).start()
                action.path
            }
            is LabAction.Spin -> action.path
        }
        if (!lab.running) return false
        return swipe(owner,s,drag,action.time,window,button,strip,action is LabAction.Spin,
            { lab.stop("คำสั่งถูกยกเลิก",LabStop.CONTROL) },lab::delivered)
    }

    // A long drag is restricted to a verified editor setup. Ordinary aim
    // gestures retain their shorter distance and duration limits.
    private fun arrange(owner:PoolObserver,action:LabAction.Edit,window:Rect,button:Rect,strip:Rect):Boolean {
        val lab=owner.lab ?: return false
        val session=lab.learning
        if (!lab.settings.untimed || !lab.running || inFlight!=null) return false
        if(session!=null) {
            if(session.run.role!=StudyRole.TRAIN || !session.arranging || session.layout!=action.layout)return false
        } else if(lab.grid?.permits(action)!=true)return false
        val s=action.screen
        val a=s.project(action.path.from)
        val b=s.project(action.path.to)
        if (!clear(window,button,strip,a,b) || session?.live(action.time)==false ||
            SystemClock.elapsedRealtime()-action.time !in 0..200) return false
        val drag=action.kind!=TableEdit.CLEAR
        if (drag==(a==b)) return false
        val hold=when (action.kind) {
            TableEdit.CLEAR -> 65L
            TableEdit.ADD -> 100L
            else -> 450L
        }
        val start=Path().apply { moveTo(a.x.toFloat(),a.y.toFloat()) }
        val down=GestureDescription.StrokeDescription(start,0,hold,drag)
        var cancelled=false
        inFlight={ cancelled=true }
        fun stillHere()=!cancelled && lab.running && session?.expired()!=true && runCatching {
            foreground(owner,s.sw,s.sh)==window
        }.getOrDefault(false)
        fun finish(ok:Boolean) {
            inFlight=null
            lab.delivered(ok && stillHere(),SystemClock.elapsedRealtime())
        }
        fun send(stroke:GestureDescription.StrokeDescription,next:()->Unit) {
            val sent=runCatching {
                dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(),object:GestureResultCallback() {
                    override fun onCompleted(gestureDescription:GestureDescription?)=next()
                    override fun onCancelled(gestureDescription:GestureDescription?)=finish(false)
                },null)
            }.getOrDefault(false)
            if (stroke===down) session?.dispatched(sent,SystemClock.elapsedRealtime())
            if (!sent) finish(false)
        }
        send(down) {
            if (!drag) finish(true)
            else {
                // Release the existing pointer in place on loss of ownership.
                if (!stillHere()) cancelled=true
                val movement=Path(start)
                if (!cancelled) movement.lineTo(b.x.toFloat(),b.y.toFloat())
                val duration=if (cancelled) 1L else (160+260*(a-b).length()/s.sh).toLong().coerceAtMost(600)
                send(down.continueStroke(movement,0,duration,false)) { finish(true) }
            }
        }
        return true
    }

    /** Only an observed offline practice frame and live paired grant may
     * drive these two typed controls. Never dispatch from browser pixels. */
    private fun remotePractice(owner:PoolObserver,f:RemotePracticeFrame,drag:LabDrag,place:Boolean,
                               button:Rect,strip:Rect,authorized:()->Boolean,done:(Boolean)->Unit):Boolean {
        val s=f.screen
        if(!s.valid || inFlight!=null || owner.remotePracticeFrame!==f || !authorized() ||
            owner.practice.shotInProgress() || owner.lab!=null || owner.drill!=null || owner.boardSurvey ||
            SystemClock.elapsedRealtime()-f.at !in 0..350 || (place&&!f.editor) || (!place&&!f.aim))return false
        val window=foreground(owner,s.sw,s.sh) ?: return false
        if(!place)return swipe(owner,s,drag,f.at,window,button,strip,false,{done(false)}){ok,_->done(ok&&authorized())}
        val a=s.project(drag.from);val b=s.project(drag.to)
        if(a==b || !clear(window,button,strip,a,b))return false
        var cancelled=false
        val point=Path().apply{moveTo(a.x.toFloat(),a.y.toFloat())}
        val down=GestureDescription.StrokeDescription(point,0,450,true)
        inFlight={cancelled=true}
        fun valid()=!cancelled&&authorized()&&runCatching{foreground(owner,s.sw,s.sh)==window}.getOrDefault(false)
        fun finish(ok:Boolean){inFlight=null;done(ok&&valid())}
        fun send(stroke:GestureDescription.StrokeDescription,next:()->Unit){
            if(!runCatching{dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(),object:GestureResultCallback(){
                override fun onCompleted(gestureDescription:GestureDescription?)=next()
                override fun onCancelled(gestureDescription:GestureDescription?)=finish(false)
            },null)}.getOrDefault(false))finish(false)
        }
        send(down){
            if(!valid())cancelled=true
            val path=Path(point)
            if(!cancelled)path.lineTo(b.x.toFloat(),b.y.toFloat())
            val duration=if(cancelled)1L else (160+260*(a-b).length()/s.sh).toLong().coerceAtMost(600)
            send(down.continueStroke(path,0,duration,false)){finish(true)}
        }
        return true
    }

    private fun assist(owner:PoolObserver,turn:AssistTurn,button:Rect,strip:Rect):Boolean {
        if (owner.lab!=null || owner.assist?.owns(turn)!=true || inFlight!=null || owner.practice.shotInProgress())
            return false
        val s=turn.screen
        val window=foreground(owner,s.sw,s.sh) ?: return false
        if (turn.drag.from==turn.drag.to) return false
        if (turn.drag.sweep!=null)
            return HeldRotation(owner,LabAction.Rotate(s,turn.at,turn.drag),window,button,strip,turn).start()
        return swipe(owner,s,turn.drag,turn.at,window,button,strip,false,owner::cancelAssist) { ok,now ->
            owner.assistDelivered(turn,ok,now)
        }
    }

    // Build the entire polar path on the same physical display. Check each
    // short leg against overlays, including an arc that bends outside its chord.
    private fun rotationPath(drag:LabDrag,s:LabScreen,window:Rect,button:Rect,strip:Rect):Path? {
        val points=drag.sweep?.points ?: listOf(drag.from,drag.to)
        val path=Path()
        var previous=s.project(points.first())
        path.moveTo(previous.x.toFloat(),previous.y.toFloat())
        var distance=.0
        for (point in points.drop(1)) {
            val end=s.project(point)
            distance+=(end-previous).length()
            if (!clear(window,button,strip,previous,end) || distance>s.sh*.4) return null
            if (previous!=end) path.lineTo(end.x.toFloat(),end.y.toFloat())
            previous=end
        }
        return path
    }

    /** One DOWN and one UP. While Android holds the pointer at the last
     * endpoint, wait briefly for a new observation. No blind continuation,
     * second touch-down or power gesture is allowed during this interval. */
    private inner class HeldRotation(val owner:PoolObserver,val action:LabAction.Rotate,
                                     val window:Rect,val button:Rect,val strip:Rect,val turn:AssistTurn?=null) {
        private val lab=owner.lab
        private val trace=lab?.trace ?: owner.drill?.trace
        private val screen=action.screen
        private val handler=android.os.Handler(mainLooper)
        private var interrupted:String?=null
        private var closed=false
        private fun now()=SystemClock.elapsedRealtime()
        private fun owns():Boolean {
            if (interrupted!=null || closed) return false
            if (turn==null) {
                if (lab==null || !lab.running || lab.learning?.expired()==true) return false
            } else if (lab!=null || owner.assist?.owns(turn)!=true || owner.practice.shotInProgress()) return false
            return runCatching { foreground(owner,screen.sw,screen.sh)==window }.getOrDefault(false)
        }
        private fun finish(ok:Boolean,reason:String?=null) {
            if (closed) return
            val delivered=ok && owns()
            closed=true
            inFlight=null
            if (turn!=null) owner.assistDelivered(turn,delivered,now(),
                interrupted ?: reason ?: "OWNERSHIP_LOST".takeUnless { delivered })
            else lab?.delivered(delivered,now())
        }

        private fun send(stroke:GestureDescription.StrokeDescription,complete:()->Unit)=runCatching {
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(),object:GestureResultCallback() {
                override fun onCancelled(gestureDescription:GestureDescription?)=finish(false,"GESTURE_CANCELLED")
                override fun onCompleted(gestureDescription:GestureDescription?) {
                    if (!closed) complete()
                }
            },null)
        }.getOrDefault(false)

        fun start():Boolean {
            val drag=action.path
            val sweep=drag.sweep ?: return false
            val path=rotationPath(drag,screen,window,button,strip) ?: return false
            if (!owns() || now()-action.time !in 0..200 || lab?.learning?.live(action.time)==false) return false
            inFlight={ interrupted="STOPPED" }
            val stroke=GestureDescription.StrokeDescription(path,0,drag.duration(screen),true)
            val sent=send(stroke) { advance(stroke,sweep,now()) }
            if (sent) trace?.pressed(now())
            lab?.learning?.dispatched(sent,now())
            if (!sent) finish(false,"START_REJECTED")
            return sent
        }

        private fun release(stroke:GestureDescription.StrokeDescription,part:PracticeSweep) {
            val end=screen.project(part.points.last())
            val up=Path().apply { moveTo(end.x.toFloat(),end.y.toFloat()) }
            val last=runCatching { stroke.continueStroke(up,0,1,false) }.getOrNull()
            if (last==null || !send(last) { finish(true) }) finish(false,"UP_REJECTED")
        }

        private fun advance(stroke:GestureDescription.StrokeDescription,part:PracticeSweep,ended:Long,
                            feedback:HeldAimFeedback=HeldAimFeedback(ended,
                                turn!=null && owner.assist?.canCheckKick(turn)==true)) {
            if (closed) return
            val tick=now()
            // Exceptional release only: Stop/ownership loss or bounded
            // absence of trustworthy feedback. Never hold a stuck pointer.
            if (!owns() || tick-action.time>7000 || tick-ended>1000)
                return release(stroke,part)
            val sample=if (turn==null) lab?.turnFrame else owner.assist?.turnFrame
            val decision=sample?.takeIf { tick-it.at in 0..200 }
                ?.let { feedback.observe(part,it.at,it.detection) } ?: feedback.gap()
            val next=when(decision) {
                HeldAimFeedback.Decision.Aligned -> return release(stroke,part)
                is HeldAimFeedback.Decision.Recheck -> {
                    if (turn!=null) owner.assist?.checkKick(turn,decision.angle)
                    return release(stroke,part)
                }
                HeldAimFeedback.Decision.Wait -> {
                    handler.postDelayed({ advance(stroke,part,ended,feedback) },20)
                    return
                }
                is HeldAimFeedback.Decision.Move -> decision.next
            }
            val drag=next.drag()
            val path=rotationPath(drag,screen,window,button,strip) ?: return release(stroke,part)
            val segment=runCatching { stroke.continueStroke(path,0,drag.duration(screen),true) }.getOrNull()
            if (segment==null || !send(segment) { advance(segment,next,now()) }) {
                interrupted="CONTINUE_REJECTED"
                return release(stroke,part)
            }
            val read=requireNotNull(sample).at
            if (turn!=null) owner.assist?.continued(turn,next,ended,read)
            else lab?.continued(next,screen,ended,read)
        }
    }

    private fun swipe(owner:PoolObserver,s:LabScreen,drag:LabDrag,time:Long,window:Rect,
                      button:Rect,strip:Rect,spin:Boolean,interrupt:()->Unit,done:(Boolean,Long)->Unit):Boolean {
        val a=s.project(drag.from)
        val b=s.project(drag.to)
        if (owner.lab?.learning?.live(time)==false || inFlight!=null ||
            SystemClock.elapsedRealtime()-time !in 0..200) return false
        val path=rotationPath(drag,s,window,button,strip) ?: return false
        val duration=when {
            a==b -> 65L
            spin -> 180L
            else -> drag.duration(s)
        }
        val stroke=GestureDescription.StrokeDescription(path,0,duration)
        val gesture=GestureDescription.Builder().addStroke(stroke).build()
        inFlight=interrupt
        val sent=runCatching { dispatchGesture(gesture,object:GestureResultCallback() {
            private fun finish(ok:Boolean) {
                inFlight=null
                done(ok && runCatching { foreground(owner,s.sw,s.sh)!=null }.getOrDefault(false),
                    SystemClock.elapsedRealtime())
            }
            override fun onCompleted(gestureDescription:GestureDescription?)=finish(true)
            override fun onCancelled(gestureDescription:GestureDescription?)=finish(false)
        },null) }.getOrDefault(false)
        if (sent && drag.sweep!=null) (owner.lab?.trace ?: owner.drill?.trace)?.pressed(SystemClock.elapsedRealtime())
        owner.lab?.learning?.dispatched(sent,SystemClock.elapsedRealtime())
        if (!sent) inFlight=null
        return sent
    }

    private fun pull(owner:PoolObserver,session:PowerPractice,p:PowerPlan):Boolean {
        val maxAge=if (owner.lab==null) PowerPractice.MANUAL_FRAME_MS else 200L
        if (inFlight!=null || p.frame.ui.prohibited!=null || !permitted(owner,p) ||
            owner.lab?.learning?.live(p.capturedAt)==false || SystemClock.elapsedRealtime()-p.capturedAt !in 0..maxAge) return false
        val path=Path().apply { moveTo(p.x.toFloat(),p.y.toFloat()); lineTo(p.x.toFloat(),p.endY.toFloat()) }
        val stroke=GestureDescription.StrokeDescription(path,0,p.dragMs,true)
        var cancelled=false
        inFlight={ cancelled=true }
        fun finish(ok:Boolean) {
            inFlight=null
            session.released(p,SystemClock.elapsedRealtime(),ok && !cancelled)
            owner.notice("SHOT",if (ok && !cancelled) "ส่งแรงเสร็จ" else "ส่งแรงไม่สำเร็จ",p.target)
            owner.lab?.delivered(ok && !cancelled,SystemClock.elapsedRealtime())
        }
        fun send(s:GestureDescription.StrokeDescription,done:()->Unit) {
            val sent=runCatching {
                dispatchGesture(GestureDescription.Builder().addStroke(s).build(),object:GestureResultCallback() {
                    override fun onCancelled(gestureDescription:GestureDescription?)=finish(false)
                    override fun onCompleted(gestureDescription:GestureDescription?)=done()
                },null)
            }.getOrDefault(false)
            if (s===stroke) owner.lab?.learning?.dispatched(sent,SystemClock.elapsedRealtime())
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
        private var windowGeneration=0L
        internal fun captureGeneration()=windowGeneration
        internal val connected get()=service.get()!=null
        internal fun windowCaptureService():AccessibilityService?=service.get()
        // Optional foreground confirmation only when WP already has consent.
        // Never retain a node, window text or the name of a different app.
        internal fun researchForeground():Boolean? {
            val owner=service.get() ?: return null
            return runCatching {
                val active=owner.rootInActiveWindow ?: return@runCatching false
                active.packageName?.toString()==Game.POOL.packageName
            }.getOrDefault(false)
        }
        internal fun assistAllowed(owner:PoolObserver,s:LabScreen,starting:Boolean=false):Boolean {
            val access=service.get() ?: return false
            return owner.lab==null && (!starting || access.inFlight==null && !owner.practice.shotInProgress()) &&
                runCatching { access.foreground(owner,s.sw,s.sh)!=null }.getOrDefault(false)
        }
        internal fun remotePractice(owner:PoolObserver,f:RemotePracticeFrame,drag:LabDrag,place:Boolean,
            button:Rect,strip:Rect,authorized:()->Boolean,done:(Boolean)->Unit):Boolean =
            runCatching{service.get()?.remotePractice(owner,f,drag,place,button,strip,authorized,done)==true}.getOrDefault(false)

        internal fun rotate(owner:PoolObserver,turn:AssistTurn,button:Rect,strip:Rect):Boolean =
            runCatching { service.get()?.assist(owner,turn,button,strip)==true }.getOrDefault(false)

        internal fun perform(owner:PoolObserver,action:LabAction,button:Rect,strip:Rect) {
            if (owner.lab?.deferStaleSolo(action,SystemClock.elapsedRealtime())==true) return
            if (!runCatching { service.get()?.act(owner,action,button,strip)==true }.getOrDefault(false) &&
                owner.lab?.deferStaleSolo(action,SystemClock.elapsedRealtime())!=true)
                owner.lab?.stop("ตรวจจอ สิทธิ์ หรือมีแถบบัง",LabStop.CONTROL)
        }
        /** Null means the one authorised attempt was dispatched. */
        internal fun trigger(owner:PoolObserver,button:Rect,strip:Rect):String? {
            if (ScreenCaptureService.cleanObservation) return "โหมดอ่านภาพเกมล้วน • เล็งและยิงด้วยตัวเอง"
            if (owner.drill!=null) return "ฝึกหันคิวเท่านั้น"
            if (owner.lab!=null) return "กำลังเล่นอัตโนมัติ"
            if (owner.assist?.blocksShot==true) return owner.assist.label
            val session=owner.practice
            val current=service.get() ?: return "เปิดสิทธิ์ WutFlow • WP ฝึกแรง"
            if (current.inFlight!=null) return "รอช็อตนี้จบก่อน"
            val plan=session.tap(SystemClock.elapsedRealtime()) ?: return session.hint()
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
