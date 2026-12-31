package com.wutflow.app.block

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.wutflow.app.FloatingOverlayService
import com.wutflow.app.HarvestAccess
import com.wutflow.app.RecordingTrace
import com.wutflow.app.BuildConfig
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

internal data class WbPreview(val capture:WbFrameCapture,val bitmap:Bitmap,val proposal:WbRect?,val bubble:WbRect?)
internal data class WbCaptureTarget(val geometry:WbGeometry,val generation:Long)

 /** Read-only WB owner. Exactly one frame in flight; no gesture or solver API.
  * Keep at most one cropped accepted stable preview, never save frame pixels.
  * All UI state and owner checks run on the main looper. */
internal class WbRuntime(private val context:Context,val packageId:String,val record:Boolean,
                         private val update:(String)->Unit) {
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val stability=WbStability()
    private var stabilityToken=Long.MIN_VALUE
    private var wasStable=false
    private var lastProposalAttempt=0L
    private var proposalGeometry:WbGeometry?=null
    private var epoch=0L
    private var closed=false
    private var processing=false
    private var paused=false
    private var movieTarget:WbCaptureTarget?=null
    private var frames=0L
    private var accepted=0L
    private val trace=RecordingTrace(record)
    var preview:WbPreview?=null
        private set
    var status="รอสิทธิ์อ่านภาพ WB"
        private set
    val isPaused get()=paused
    init {
        trace.settings(JSONObject().put("game_id","wb").put("app_version",BuildConfig.VERSION_NAME)
            .put("mode","OBSERVE").put("schema_version",1).put("ai_version",JSONObject.NULL))
    }
    private fun report(message:String){
        status="$message • ภาพที่อ่าน $frames • คงที่ $accepted"; update(status)
    }
    fun target():WbCaptureTarget?=HarvestAccess.wbTarget(packageId)
    fun captureReady():Boolean=!closed && !processing && !paused && !FloatingOverlayService.wbPaused() && target()!=null
    fun pause(){if(!closed && !paused){epoch++;paused=true;report("พัก • แก้กรอบจากภาพก่อนหน้า")}}
    fun resume():Boolean {
        if(closed || processing || target()==null)return false
        epoch++;paused=false;report("รอภาพใหม่");return true
    }
    fun close(){
        if(closed)return
        closed=true;epoch++;clearPreview();worker.shutdown()
    }
    private fun clearPreview(){preview?.bitmap?.recycle();preview=null}
    fun invalidateFrame(message:String){
        if(closed)return
        epoch++;clearPreview();report(message)
        trace.event("frame_rejected",null,JSONObject().put("reason",message),sample=true)
    }
    private fun age(stamp:Long):Long=if(stamp<=0)Long.MAX_VALUE else
        minOf(abs(SystemClock.elapsedRealtime()-stamp),abs(System.nanoTime()/1_000_000-stamp))
    fun matches(captured:WbCaptureTarget,stamp:Long,sw:Int,sh:Int):Boolean =
        target()==captured && captured.geometry.screenWidth==sw && captured.geometry.screenHeight==sh && age(stamp)<=1600L
    fun prepareRecording(captured:WbCaptureTarget,stamp:Long,sw:Int,sh:Int):Boolean {
        if(!record || !matches(captured,stamp,sw,sh) || captured.geometry.viewport!=WbRect(0.0,0.0,1.0,1.0))return false
        if(movieTarget==null)movieTarget=captured
        return movieTarget==captured
    }
    fun recordingSafe():Boolean=record && movieTarget?.let{target()==it}==true
    fun recordingStarted()=trace.recordingStarted()
    fun recordingFinished():String {
        trace.event("recording_finished",null)
        return trace.snapshot()
    }

    fun receive(bitmap:Bitmap,stamp:Long,sw:Int,sh:Int,captured:WbCaptureTarget,next:(Long)->Unit){
        if(!captureReady() || !matches(captured,stamp,sw,sh)){
            bitmap.recycle();invalidateFrame("ภาพหมดอายุหรือเจ้าของหน้าต่างเปลี่ยน");next(500L);return
        }
        val token=epoch
        val bubble=FloatingOverlayService.bubbleBounds()?.let{
            WbRect(it.left.toDouble()/sw,it.top.toDouble()/sh,it.right.toDouble()/sw,it.bottom.toDouble()/sh)
        }?.takeIf{it.valid}
        if(bubble==null){
            bitmap.recycle();invalidateFrame("ยังยืนยันตำแหน่งปุ่มลอยไม่ได้");next(500L);return
        }
        processing=true
        worker.execute {
            var owned:Bitmap?=null
            val result=runCatching {
                if(stabilityToken!=token){stability.reset();stabilityToken=token;wasStable=false;lastProposalAttempt=0L;proposalGeometry=null}
                val v=captured.geometry.viewport
                // Crop inward: never retain pixels outside the confirmed game's window.
                val x0=ceil(v.left*bitmap.width).toInt().coerceIn(0,bitmap.width)
                val y0=ceil(v.top*bitmap.height).toInt().coerceIn(0,bitmap.height)
                val x1=floor(v.right*bitmap.width).toInt().coerceIn(0,bitmap.width)
                val y1=floor(v.bottom*bitmap.height).toInt().coerceIn(0,bitmap.height)
                require(x1-x0>=32 && y1-y0>=32)
                val crop=Bitmap.createBitmap(bitmap,x0,y0,x1-x0,y1-y0)
                owned=crop
                val viewport=WbRect(x0.toDouble()/bitmap.width,y0.toDouble()/bitmap.height,x1.toDouble()/bitmap.width,y1.toDouble()/bitmap.height)
                val geometry=captured.geometry.copy(viewport=viewport)
                val record=WbFrameCapture(geometry,bitmap.width,bitmap.height,stamp,captured.generation)
                val (gw,gh,gdata)=grayscale(crop,128)
                val assessment=stability.assess(record,WbGray(gw,gh,gdata),age(stamp))
                val stable=assessment.state==WbFrameState.STABLE
                if(!stable || proposalGeometry!=geometry){wasStable=false;lastProposalAttempt=0L}
                // The 128px stability buffer cannot preserve faint real grid seams.
                // Run a high-resolution geometry probe only on transitions to stable
                // or at most every 5 seconds; never on every capture frame.
                val attempt=stable && (!wasStable || stamp-lastProposalAttempt>=5000L)
                val proposal=if(attempt){
                    lastProposalAttempt=stamp
                    val (pw,ph,pdata)=grayscale(crop,720)
                    WbGridProposal.find(pw,ph,pdata)?.relative?.let(viewport::within)?.takeUnless{it.overlaps(bubble)}
                }else null
                wasStable=stable;proposalGeometry=geometry
                Triple(record,assessment,proposal)
            }
            if(owned!==bitmap)bitmap.recycle()
            main.post {
                processing=false
                val frame=owned
                val currentBubble=FloatingOverlayService.bubbleBounds()?.let{
                    WbRect(it.left.toDouble()/sw,it.top.toDouble()/sh,it.right.toDouble()/sw,it.bottom.toDouble()/sh)
                }
                if(closed || token!=epoch || !captureReady() || !matches(captured,stamp,sw,sh) || currentBubble!=bubble){
                    frame?.recycle()
                    if(!closed && token==epoch)invalidateFrame("ตำแหน่งหน้าต่างหรือภาพเปลี่ยนระหว่างอ่าน")
                    next(500L);return@post
                }
                frames++
                val analysis=result.getOrNull()
                if(frame==null || analysis==null){
                    frame?.recycle();invalidateFrame("อ่านภาพไม่สำเร็จ");next(600L);return@post
                }
                val (metadata,assessment,proposal)=analysis
                trace.event("wb_frame",null,JSONObject().put("schema_version",1).put("stamp_ms",stamp)
                    .put("state",assessment.state.name).put("difference",assessment.difference)
                    .put("captured_width",metadata.capturedWidth).put("captured_height",metadata.capturedHeight)
                    .put("source_width",sw).put("source_height",sh).put("rotation",metadata.geometry.rotation)
                    .put("viewport",metadata.geometry.viewport.toJson()).put("proposal",proposal?.toJson()?:JSONObject.NULL),sample=true)
                if(assessment.state==WbFrameState.STABLE){
                    accepted++
                    // Keep a proposed rectangle paired with the exact frame it
                    // came from, rather than repainting it over a later frame.
                    if(proposal!=null || preview?.proposal==null || preview?.capture?.geometry!=metadata.geometry ||
                        preview?.bubble!=bubble){
                        clearPreview();preview=WbPreview(metadata,frame,proposal,bubble)
                    }else frame.recycle()
                    report(if(preview?.proposal!=null)"ภาพคงที่ • พบกรอบกระดานเสนอแนะ (ยังไม่ยืนยัน)"
                        else "ภาพคงที่ • เปิด WB เพื่อกำหนดกรอบเอง")
                }else{
                    frame.recycle()
                    if(assessment.state!=WbFrameState.UNCHANGED_TOO_LONG)clearPreview()
                    report(when(assessment.state){
                        WbFrameState.BLACK_OR_FLAT -> "ภาพดำหรือไม่มีรายละเอียด"
                        WbFrameState.STALE -> "ภาพไม่ใหม่"
                        WbFrameState.UNCHANGED_TOO_LONG -> "ภาพไม่เปลี่ยนนาน • แยกเกมนิ่งกับภาพค้างไม่ได้"
                        else -> "รอภาพคงที่"
                    })
                }
                next(if(assessment.state==WbFrameState.STABLE)650L else 300L)
            }
        }
    }
    private fun grayscale(bitmap:Bitmap,limit:Int):Triple<Int,Int,IntArray>{
        val factor=minOf(1.0,limit.toDouble()/max(bitmap.width,bitmap.height))
        val w=(bitmap.width*factor).roundToInt().coerceAtLeast(2)
        val h=(bitmap.height*factor).roundToInt().coerceAtLeast(2)
        val image=Bitmap.createScaledBitmap(bitmap,w,h,true)
        return try {
            val data=IntArray(w*h)
            image.getPixels(data,0,w,0,0,w,h)
            for(i in data.indices){
                val p=data[i]
                data[i]=((p shr 16 and 255)*77+(p shr 8 and 255)*150+(p and 255)*29) shr 8
            }
            Triple(w,h,data)
        }finally{if(image!==bitmap)image.recycle()}
    }
    fun logCalibration(profile:WbCalibration){
        val j=JSONObject()
        profile.regions.forEach{(region,r)->j.put(region.name,r.toJson())}
        trace.event("calibration_saved",null,JSONObject().put("schema_version",1).put("layout_revision",profile.layoutRevision).put("regions",j))
    }
}
