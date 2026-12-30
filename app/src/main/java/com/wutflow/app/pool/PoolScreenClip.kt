package com.wutflow.app.pool

import android.content.Context
import android.os.SystemClock
import com.wutflow.app.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File

internal data class PoolClipOffer(val id:String,val bytes:Long,val duration:Long)

/** One recording, one playable MP4 and one timestamped report.
 * The video retains every captured frame; only repetitive report samples
 * are thinned to fit the existing shared trace transport. */
internal class PoolScreenClip(
    private val context:Context,
    private val store:PoolStore,
    private val settings:JSONObject=JSONObject(),
    private val onSaved:(PoolClipOffer)->Unit={}
):Closeable {
    private val session=java.util.UUID.randomUUID().toString()
    private val trace=PoolClipTrace()
    private var index=0L
    private var first:Pixels?=null
    private var encoder:PoolEncoder?=null
    private var start=0L
    private var last=0L
    private var encoding=0L
    private lateinit var file:File
    private lateinit var item:JSONObject
    private var closed=false
    var offer:PoolClipOffer?=null
        private set

    fun mark(frame:Long,kind:String,point:V?) {
        if (closed || frame !in 0L until index) return
        if (kind !in listOf("MATCH","CUE","TARGET","POINT") || (point==null)!=(kind=="MATCH")) return
        if (point!=null && (point.x !in 0.0..2.0 || point.y !in 0.0..1.0)) return
        trace.review(JSONObject().put("frame",frame).put("kind",kind).put("point",point?.xy()))
    }
    fun shot(record:JSONObject) {
        if (!closed) trace.shot(record,if (index==0L) 0 else last-start)
    }

    fun append(f:Pixels,ms:Long,wall:Long,d:Detection?,audit:FrameAudit=FrameAudit().apply {
        if (d==null) issue=FrameIssue.BOUNDS else observed(d)
    },decision:JSONObject?=null) {
        check(!closed)
        val begin=SystemClock.elapsedRealtime()
        if (encoder==null) {
            item=PoolData.base(BuildConfig.VERSION_NAME,store.model(),"screen",f.w,f.h,wall)
                .put("usable",false).put("failed_cases","uncertain").put("session_id",session)
                .put("part",0).put("session_ms",0).put("first_frame",0).put("capture_settings",settings)
            file=path(context,item)
            check(!file.exists())
            start=ms
            last=ms
            encoder=PoolEncoder(file,f.w,f.h,15,3_000_000)
        }
        try {
            // Capture service ends the session on display-size change.
            require(f.w==item.getJSONArray("resolution").getInt(0) && f.h==item.getJSONArray("resolution").getInt(1))
            val tick=if(index==0L) ms else maxOf(ms,last+1)
            requireNotNull(encoder).write(f,(tick-start)*1000)
            first=if (index==0L) f else null
            val reading=d?.let { PoolData.detection(it,f.w,f.h) } ?: JSONObject.NULL
            val box=audit.box
            val diagnostic=JSONArray().put(audit.issue.name).put(audit.mask).put(audit.candidates)
                .put(if (box==null) JSONObject.NULL else JSONArray(listOf(box.l,box.t,box.r,box.b)))
            trace.frame(index,tick-start,reading,diagnostic,decision)
            index++
            last=tick
            encoding+=SystemClock.elapsedRealtime()-begin
        } catch (e:Throwable) {
            first=null
            val failed=encoder
            encoder=null
            closed=true
            try { failed?.close() } finally { file.delete() }
            throw e
        }
    }

    override fun close() {
        if (closed) return
        closed=true
        val output=encoder ?: return
        encoder=null
        val begin=SystemClock.elapsedRealtime()
        try {
            output.use { out ->
                first?.let { out.write(it,100_000) }
                out.finish(if (first==null) (last-start+100)*1000 else 200_000)
            }
            val duration=PoolReplay.duration(file)
            trace.finish(item).put("encode_ms",encoding+SystemClock.elapsedRealtime()-begin)
            store.saveScreen(item)
            offer=PoolClipOffer(item.getString("id"),file.length(),duration)
        } catch (e:Throwable) {
            file.delete()
            throw e
        } finally { first=null }
        offer?.let(onSaved)
    }

    companion object {
        fun path(context:Context,item:JSONObject)=File(context.noBackupFilesDir,
            "wp-screen-${java.util.UUID.fromString(item.getString("id"))}.mp4")
    }
}
