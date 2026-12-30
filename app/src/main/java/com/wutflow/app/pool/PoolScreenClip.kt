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
    private var encoder:PoolEncoder?=null
    private var start=0L
    private var last=0L
    private var size=0
    private var encoding=0L
    private lateinit var file:File
    private lateinit var item:JSONObject
    private lateinit var frames:JSONArray

    fun append(f:Pixels,ms:Long,wall:Long,d:Detection?) {
        val reading=d?.let { PoolData.detection(it,f.w,f.h) } ?: JSONObject.NULL
        val cost=reading.toString().toByteArray().size+24
        if (encoder!=null && (size+cost>190_000 || ms<=last)) close()
        val begin=SystemClock.elapsedRealtime()
        if (encoder==null) {
            frames=JSONArray()
            item=PoolData.base(BuildConfig.VERSION_NAME,store.model(),"screen",f.w,f.h,wall)
                .put("usable",false).put("failed_cases","uncertain").put("frames",frames)
            file=path(context,item)
            check(!file.exists())
            start=ms
            encoding=0
            size=0
            encoder=PoolEncoder(file,f.w,f.h,15,3_000_000)
        }
        try {
            requireNotNull(encoder).write(f,(ms-start)*1000)
            frames.put(JSONArray().put(ms-start).put(reading))
            size+=cost
            last=ms
            encoding+=SystemClock.elapsedRealtime()-begin
        } catch (e:Throwable) {
            val failed=encoder
            encoder=null
            try { failed?.close() } finally { file.delete() }
            throw e
        }
    }

    override fun close() {
        val output=encoder ?: return
        encoder=null
        val begin=SystemClock.elapsedRealtime()
        try {
            output.use { it.finish((last-start+100)*1000) }
            PoolReplay.duration(file)
            store.saveScreen(item.put("encode_ms",encoding+SystemClock.elapsedRealtime()-begin))
        } catch (e:Throwable) {
            file.delete()
            throw e
        }
        onQueued()
    }

    companion object {
        fun path(context:Context,item:JSONObject)=File(context.noBackupFilesDir,
            "wp-screen-${java.util.UUID.fromString(item.getString("id"))}.mp4")
    }
}
