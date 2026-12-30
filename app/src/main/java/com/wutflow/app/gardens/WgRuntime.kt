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
    private var decision:WgDecision?=null
    private var observation:WgObservation?=null
    private val startedAt=SystemClock.elapsedRealtime()
    init { journal.configureRecording(observeOnly) }
    fun recordingStarted()=journal.recordingStarted()
    fun recordingFinished():String { close();return journal.recordingFinished() }
    var status="รอสิทธิ์อ่านภาพ"
        private set
    val isPaused get()=paused
    val isBlocked get()=blocked
    private fun report(text:String){status=text;update(status,decision,observation,SystemClock.elapsedRealtime()-startedAt)}
    fun pause(reason:String) {
        if(closed)return
        if(!paused){epoch++;paused=true}
        report(reason)
    }
    fun resume() {
        if(closed||blocked||processing||gesture)return
        if(!ScreenCaptureService.active){pause("ยังไม่ได้อนุญาตอ่านภาพ");return}
        if(!HarvestAccess.wgForeground()){pause("กรุณากลับเข้า Gardenscapes");return}
        epoch++;paused=false;waitingFrames=0
        report("รอภาพใหม่")
    }
    fun close(){if(closed)return;closed=true;epoch++;gestureId++;if(gesture)runCatching{journal.recordResult(false,"Session stopped; effect not verified")};gesture=false;worker.shutdown()}
    fun captureReady():Boolean {
        if(closed||paused||blocked||processing||gesture||FloatingOverlayService.wgPaused())return false
        if(!HarvestAccess.wgForeground()){pause("เกมไม่อยู่ด้านหน้า • กดเริ่มต่อเมื่อกลับเข้าเกม");return false}
        return true
    }
    private fun fresh(stamp:Long):Boolean{
        if(stamp<=0)return false
        val age=minOf(abs(SystemClock.elapsedRealtime()-stamp),abs(System.nanoTime()/1_000_000-stamp))
        return age<=1000
    }
    private fun dimensions(w:Int,h:Int):Boolean=runCatching{
        val manager=context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val d=DisplayMetrics()
        @Suppress("DEPRECATION")
        manager.defaultDisplay.getRealMetrics(d)
        d.widthPixels==w && d.heightPixels==h
    }.getOrDefault(false)

    fun receive(bitmap:Bitmap,stamp:Long,sw:Int,sh:Int,windowEpoch:Long,next:()->Unit){
        if(!captureReady()||!fresh(stamp)||stamp<=lastStamp||!dimensions(sw,sh)||HarvestAccess.wgGeneration()!=windowEpoch){
            bitmap.recycle()
            if(!closed&&!paused&&++waitingFrames>=8)pause("ภาพเก่าหรือขนาดจอไม่ตรง • พัก WG")
            next();return
        }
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
                if(!fresh(stamp)||!dimensions(sw,sh)||HarvestAccess.wgGeneration()!=windowEpoch){pause("ภาพหมดอายุ • พัก WG");next();return@post}
                val (o,frameSize)=sample
                if(runCatching{journal.recordObservation(o,frameSize.first,frameSize.second)}.isFailure){pause("บันทึกหลักฐานไม่สำเร็จ • พัก WG");next();return@post}
                observation=o
                if(observeOnly) {
                    report("เก็บหลักฐานจากภาพ • ไม่ส่งคำสั่งแตะ")
                    next();return@post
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
