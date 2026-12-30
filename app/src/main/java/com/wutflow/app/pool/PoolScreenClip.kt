package com.wutflow.app.pool

import android.content.Context
import android.os.SystemClock
import com.wutflow.app.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File

/** Only constructed after a separate full-display sharing choice for this
 * session. Use the very same pixels and timestamps that the detector saw.
 * Segment at the JSON transport boundary without dropping intermediate frames. */
internal class PoolScreenClip(
    private val context:Context,
    private val store:PoolStore,
    private val onQueued:()->Unit={ PoolUploadJob.schedule(context) }
):Closeable {
    private val session=java.util.UUID.randomUUID().toString()
    private var part=0
    private var sessionStart:Long?=null
    private var index=0L
    private lateinit var decisions:JSONArray
    private var note:JSONObject?=null

    // A reviewed clip may already be uploaded. Reference its zero-based
    // session frame in the next segment. Never edit a sealed trace or MP4.
    fun mark(frame:Long,kind:String,point:V?) {
        if (frame !in 0L until index || encoder!=null) return
        if (kind !in listOf("MATCH","CUE","TARGET","POINT") || (point==null)!=(kind=="MATCH")) return
        if (point!=null && (point.x !in 0.0..2.0 || point.y !in 0.0..1.0)) return
        note=JSONObject().put("frame",frame).put("kind",kind).put("point",point?.xy())
    }
    private var first:Pixels?=null
    private lateinit var diagnostics:JSONArray
    private var encoder:PoolEncoder?=null
    private var start=0L
    private var last=0L
    private var size=0
    private var encoding=0L
    private lateinit var file:File
    private lateinit var item:JSONObject
    private lateinit var frames:JSONArray

    fun append(f:Pixels,ms:Long,wall:Long,d:Detection?,audit:FrameAudit=FrameAudit().apply {
        if (d==null) issue=FrameIssue.BOUNDS else observed(d)
    },decision:JSONObject?=null) {
        val reading=d?.let { PoolData.detection(it,f.w,f.h) } ?: JSONObject.NULL
        val box=audit.box
        // Parallel to frames, even for a completely unrecognised session.
        // Bits 0..5 are measured mouths, top row then bottom, left to right.
        val diagnostic=JSONArray().put(audit.issue.name).put(audit.mask).put(audit.candidates)
            .put(if (box==null) JSONObject.NULL else JSONArray(listOf(box.l,box.t,box.r,box.b)))
        val cost=reading.toString().toByteArray().size+diagnostic.toString().toByteArray().size+decision.toString().toByteArray().size+40
        // Empty readings are tiny. Flush on elapsed time as well so an
        // all-miss session goes out while the user is still observing.
        if (encoder!=null && (size+cost>190_000 || ms<=last || ms-start>=12_000 ||
            f.w!=item.getJSONArray("resolution").getInt(0) || f.h!=item.getJSONArray("resolution").getInt(1))) {
            finish(if (ms>last) ms else last+100)
        }
        val begin=SystemClock.elapsedRealtime()
        if (encoder==null) {
            frames=JSONArray()
            diagnostics=JSONArray()
            decisions=JSONArray()
            if (sessionStart==null) sessionStart=ms
            item=PoolData.base(BuildConfig.VERSION_NAME,store.model(),"screen",f.w,f.h,wall)
                .put("usable",false).put("failed_cases","uncertain").put("frames",frames)
                .put("diagnostics",diagnostics).put("session_id",session).put("part",part++)
                .put("session_ms",ms-requireNotNull(sessionStart)).put("first_frame",index)
                .put("decisions",decisions).put("focus_review",note)
            file=path(context,item)
            check(!file.exists())
            start=ms
            encoding=0
            size=0
            encoder=PoolEncoder(file,f.w,f.h,15,3_000_000)
        }
        try {
            requireNotNull(encoder).write(f,(ms-start)*1000)
            first=if (frames.length()==0) f else null
            frames.put(JSONArray().put(ms-start).put(reading))
            diagnostics.put(diagnostic)
            decisions.put(decision ?: JSONObject.NULL)
            index++
            note=null
            size+=cost
            last=ms
            encoding+=SystemClock.elapsedRealtime()-begin
        } catch (e:Throwable) {
            first=null
            val failed=encoder
            encoder=null
            try { failed?.close() } finally { file.delete() }
            throw e
        }
    }

    override fun close()=finish(last+100)

    private fun finish(end:Long) {
        val output=encoder ?: return
        encoder=null
        val begin=SystemClock.elapsedRealtime()
        try {
            output.use { out ->
                // Give a single-frame recording a real playback duration.
                // This is an encoder hold, never another observation.
                first?.let { out.write(it,100_000) }
                out.finish(if (first==null) (end-start)*1000 else 200_000)
            }
            PoolReplay.duration(file)
            store.saveScreen(item.put("encode_ms",encoding+SystemClock.elapsedRealtime()-begin))
        } catch (e:Throwable) {
            file.delete()
            throw e
        }
        finally { first=null }
        onQueued()
    }

    companion object {
        fun path(context:Context,item:JSONObject)=File(context.noBackupFilesDir,
            "wp-screen-${java.util.UUID.fromString(item.getString("id"))}.mp4")
    }
}
