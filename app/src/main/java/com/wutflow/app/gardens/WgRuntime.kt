package com.wutflow.app.gardens

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import com.wutflow.app.FloatingOverlayService
import com.wutflow.app.HarvestAccess
import com.wutflow.app.OverlayPoint
import com.wutflow.app.ScreenCaptureService
import java.util.concurrent.Executors
import kotlin.math.abs

/** A fresh runtime is constructed only on explicit Start, not Pause/Resume.
 * One work item/frame and at most one in-flight gesture. */
internal class WgRuntime(private val context:Context,private val journal:WgActionJournal,val observeOnly:Boolean=false,val record:Boolean=false,private val update:(String,WgDecision?,WgObservation?,Long)->Unit) {
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val vision=WgVision()
    private var visionEpoch=Long.MIN_VALUE
    private var visionWindowEpoch=Long.MIN_VALUE
    private val preferences=context.getSharedPreferences("wg-knowledge",Context.MODE_PRIVATE)
    private var savedKnowledge=preferences.getString("adaptive",null).orEmpty()
    private val knowledge=WgKnowledge().apply { if(savedKnowledge.isNotEmpty())restore(savedKnowledge) }
    private val engine=WgEngine(knowledge=knowledge)
    private var gestureId=0L
    private var epoch=0L
    private var closed=false
    private var processing=false
    private var gesture=false
    private var paused=false
    private var blocked=false
    private var lastStamp=0L
    private var waitingFrames=0
    private val intake=WgFrameIntake()
    private var decision:WgDecision?=null
    private var observation:WgObservation?=null
    private val startedAt=SystemClock.elapsedRealtime()
    init { journal.configureRecording(observeOnly) }
    fun captureSource(clean:Boolean)=journal.recordRuntime("capture_source",if(clean)"ANDROID_WINDOW_SCREENSHOT" else "MEDIA_PROJECTION")
    fun recordingStarted()=journal.recordingStarted()
    fun recordingFinished():String { close();return journal.recordingFinished() }
    var status="รอสิทธิ์อ่านภาพ"
        private set
    val isPaused get()=paused
    val isBlocked get()=blocked
    private fun report(text:String){status=text;update(status,decision,observation,SystemClock.elapsedRealtime()-startedAt)}
    fun pause(reason:String) {
        if(closed)return
        // Preserve the actual automatic pause reason when the user opens the panel.
        if(paused)return
        epoch++;paused=true
        runCatching { journal.recordRuntime("pause",reason) }
        report(reason)
    }
    fun resume() {
        if(closed||blocked||processing||gesture)return
        if(!ScreenCaptureService.active){pause("ยังไม่ได้อนุญาตอ่านภาพ");return}
        if(!HarvestAccess.wgForeground()){pause("กรุณากลับเข้า Gardenscapes");return}
        epoch++;paused=false;waitingFrames=0;intake.accepted()
        report("รอภาพใหม่")
    }
    fun close(){if(closed)return;closed=true;epoch++;gestureId++;if(gesture)runCatching{journal.recordResult(false,"Session stopped; effect not verified")};gesture=false;worker.shutdown()}
    fun captureReady():Boolean {
        if(closed||paused||blocked||processing||gesture||FloatingOverlayService.wgPaused())return false
        if(!HarvestAccess.wgForeground()){pause("เกมไม่อยู่ด้านหน้า • กดเริ่มต่อเมื่อกลับเข้าเกม");return false}
        return true
    }
    private fun frameAge(stamp:Long):Long=if(stamp<=0)Long.MAX_VALUE else
        minOf(abs(SystemClock.elapsedRealtime()-stamp),abs(System.nanoTime()/1_000_000-stamp))
    private fun fresh(stamp:Long)=frameAge(stamp)<=WgFrameIntake.MAX_AGE_MS
    fun recordingWarmup(){runCatching { journal.recordRuntime("recording_warmup","fresh frame after recorder start") }}
    private fun rejectFrame(phase:String,reason:String,ageMs:Long){
        if(closed||paused)return
        epoch++ // stale or changed-window evidence must never carry over into stability.
        val stop=intake.reject()
        runCatching { journal.recordRuntime(phase,reason,ageMs,intake.consecutive) }
        if(stop)pause("WG รับภาพใหม่ไม่ได้ ($reason) • พักหลังลอง ${intake.consecutive} ครั้ง")
        else report("WG รอภาพใหม่ ($reason) • ${intake.consecutive}/8")
    }
    private fun dimensions(w:Int,h:Int):Boolean=runCatching{
        val manager=context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val d=DisplayMetrics()
        @Suppress("DEPRECATION")
        manager.defaultDisplay.getRealMetrics(d)
        d.widthPixels==w && d.heightPixels==h
    }.getOrDefault(false)

    fun receive(bitmap:Bitmap,stamp:Long,sw:Int,sh:Int,windowEpoch:Long,next:()->Unit){
        if(!captureReady()){
            bitmap.recycle();runCatching { journal.recordRuntime("before_read","capture_not_ready") };next();return
        }
        val intakeAge=frameAge(stamp)
        val issue=WgFrameIntake.issue(intakeAge,stamp,lastStamp,dimensions(sw,sh),HarvestAccess.wgGeneration()==windowEpoch)
        if(issue!=null){bitmap.recycle();rejectFrame("before_read",issue,intakeAge);next();return}
        lastStamp=stamp
        processing=true;val token=epoch
        worker.execute{
            val result=runCatching{
                if(visionEpoch!=token || visionWindowEpoch!=windowEpoch){vision.reset();visionEpoch=token;visionWindowEpoch=windowEpoch}
                val w=bitmap.width;val h=bitmap.height
                val data=IntArray(w*h);bitmap.getPixels(data,0,w,0,0,w,h)
                Pair(vision.observe(WgFrame(w,h,data,WgEngine.PACKAGE,stamp)),w to h)
            }
            bitmap.recycle()
            main.post{
                processing=false
                if(closed||epoch!=token||!captureReady()){next();return@post}
                val sample=result.getOrElse{pause("อ่านภาพ WG ไม่สำเร็จ");next();return@post}
                val completedAge=frameAge(stamp)
                val issueAfter=WgFrameIntake.issue(completedAge,stamp,0,dimensions(sw,sh),HarvestAccess.wgGeneration()==windowEpoch)
                if(issueAfter!=null){rejectFrame("after_read",issueAfter,completedAge);next();return@post}
                intake.accepted()
                val (o,frameSize)=sample
                if(runCatching{journal.recordObservation(o,frameSize.first,frameSize.second)}.isFailure){pause("บันทึกหลักฐานไม่สำเร็จ • พัก WG");next();return@post}
                observation=o
                if(observeOnly) {
                    report("เก็บหลักฐานจากภาพ • ไม่ส่งคำสั่งแตะ")
                    next();return@post
                }
                if(o.offerBooster!=null && o.scene in setOf(WgScene.BOOSTER_OFFER,WgScene.COIN_CONFIRM) &&
                    FloatingOverlayService.wgRevealCoinHud(this)){
                    journal.recordRuntime("coin_hud","WG bubble moved away from the purchase balance; reacquire frame")
                    report("หลบปุ่ม WG เพื่ออ่านยอดเหรียญ")
                    epoch++;next();return@post
                }
                val d=engine.step(o)
                val snapshot=knowledge.serialize()
                if(snapshot!=savedKnowledge){savedKnowledge=snapshot;preferences.edit().putString("adaptive",snapshot).apply()}
                decision=d;journal.recordDecision(d);report("${d.state} • ${d.reason}")
                if(d.state==WgState.BLOCKED){blocked=true;paused=true;next();return@post}
                val action=d.action
                if(action==null){
                    if(d.state==WgState.WAITING && ++waitingFrames>=30)pause("ยังอ่านหน้าจอไม่ยืนยัน • พัก WG")
                    else if(d.state!=WgState.WAITING)waitingFrames=0
                    next();return@post
                }
                waitingFrames=0
                val points=allowed(o,action,sw,sh)
                if(points==null || !fresh(stamp)||HarvestAccess.wgGeneration()!=windowEpoch||!HarvestAccess.wgForeground()||!dimensions(sw,sh)||FloatingOverlayService.wgPaused()){
                    // Do not retry an engine action whose dispatch is uncertain.
                    blocked=true;pause("คำสั่งถูกระงับ • ต้องตรวจหน้าจอด้วยตนเอง");next();return@post
                }
                if(runCatching{journal.recordDispatch(o,action,points,sw,sh)}.isFailure){
                    blocked=true;pause("บันทึกพิกัดไม่สำเร็จ • ไม่ส่งคำสั่ง");next();return@post
                }
                if(!fresh(stamp)||HarvestAccess.wgGeneration()!=windowEpoch||!HarvestAccess.wgForeground()||!dimensions(sw,sh)||FloatingOverlayService.wgPaused()){
                    runCatching{journal.recordResult(false,"Freshness or foreground changed before dispatch")}
                    blocked=true;pause("ภาพหมดอายุก่อนส่ง • ไม่ส่งซ้ำ");next();return@post
                }
                gesture=true
                val id=++gestureId
                val issued=HarvestAccess.wgPerform(points.map{OverlayPoint(it.x,it.y)}){ok->
                    main.post{
                        if(closed||!gesture||id!=gestureId)return@post
                        gesture=false
                        runCatching{journal.recordResult(ok,if(ok)"Android dispatch completed; effect awaiting vision" else "Android dispatch cancelled")}
                        if(!closed && !ok){blocked=true;pause("การแตะถูกยกเลิก • ไม่ส่งซ้ำ")}
                        next()
                    }
                }
                if(!issued){gesture=false;runCatching{journal.recordResult(false,"Android dispatch rejected")};blocked=true;pause("ส่งคำสั่งไม่ได้ • ไม่ส่งซ้ำ");next()}
                else main.postDelayed({
                    if(!closed&&gesture&&id==gestureId){gesture=false;runCatching{journal.recordResult(false,"Android gesture callback timed out")};blocked=true;pause("ไม่ได้รับผลการแตะ • ไม่ส่งซ้ำ");next()}
                },1500)
            }
        }
    }
    private fun allowed(o:WgObservation,a:WgAction,w:Int,h:Int):List<WgPixel>? {
        val bubble=FloatingOverlayService.bubbleBounds()?.let{WgRect(it.left,it.top,it.right,it.bottom)}
        return WgDispatchPolicy.points(o,a,w,h,bubble,requireBounds=true)
    }
}
