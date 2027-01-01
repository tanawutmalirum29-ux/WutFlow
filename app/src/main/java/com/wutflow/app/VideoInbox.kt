package com.wutflow.app

import android.content.Context
import com.wutflow.app.pool.PracticeClip
import com.wutflow.app.pool.AimDrill
import android.media.MediaMetadataRetriever
import android.net.Uri
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ConcurrentHashMap

internal data class RecordedClip(val uri:Uri,val bytes:Long,val duration:Long,val trace:String="") {
    val aimDrill=trace.contains("\"aim_drill\":") && trace.contains("\"game_id\":\"pool\"")
    val training=trace.contains("\"training\":") && trace.contains("\"game_id\":\"pool\"")
    companion object {
        /** A playable completed MP4 with positive length and duration, never an
         * earlier remembered clip or a pending MediaStore entry. */
        fun inspect(context:Context,uri:Uri,trace:String=""):RecordedClip?=runCatching {
            require(uri.scheme=="content" && (uri.authority==context.packageName+".recordings" || uri.authority=="media"))
            val size=requireNotNull(context.contentResolver.openFileDescriptor(uri,"r")).use{it.statSize}
            require(size>0)
            val reader=MediaMetadataRetriever()
            val duration=try{
                reader.setDataSource(context,uri)
                check(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)=="yes")
                requireNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
            }finally{reader.release()}
            require(duration>0)
            RecordedClip(uri,size,duration,trace)
        }.getOrNull()
    }
}

/** Explicit clip upload only. A user-selected source is streamed twice
 * (digest and bounded chunks). No automatic upload, account or embedded token. */
internal class VideoInbox(private val context:Context) {
    companion object {
        const val CHUNK=8*1048576
        internal fun trainingKey(trace:String):String {
            val root=JSONObject(trace)
            val settings=root.getJSONObject("settings")
            require(settings.getString("game_id")=="pool" && settings.getString("mode")=="POOL_REPLAY")
            val events=root.getJSONArray("events")
            require(events.length()==1 && events.getJSONObject(0).getString("type")=="pool_screen")
            val data=events.getJSONObject(0).getJSONObject("data")
            require(data.getString("source")=="screen")
            if (data.has("aim_drill")) AimDrill.verify(data) else {
                require(data.getJSONObject("capture_settings").getString("learning_role")=="TRAIN")
                PracticeClip.verify(data.getString("session_id"),data.getJSONObject("training"))
            }
            return trace.toByteArray().sha256()
        }
        /** Persist the upload identity across WP screen retries. The original
         * trace includes a unique session_id. A lost finish response must not
         * produce a second upload. Other games retain their existing path. */
        internal fun screenKey(trace:String):String? {
            if(!trace.contains("pool_screen"))return null
            val root=JSONObject(trace)
            val s=root.optJSONObject("settings") ?: return null
            if(s.optString("game_id")!="pool" || s.optString("mode")!="POOL_REPLAY")return null
            val events=root.getJSONArray("events")
            if(events.length()!=1)return null
            val event=events.getJSONObject(0)
            if(event.optString("type")!="pool_screen")return null
            val data=event.getJSONObject("data")
            if(data.optString("source")!="screen" || data.optString("session_id").isBlank())return null
            return trace.toByteArray().sha256()
        }
        internal fun replayStored(receipt:JSONObject,id:String,sha:String,size:Long,key:String):Boolean {
            check(receipt.getBoolean("accepted") && receipt.getString("id")==id &&
                receipt.getString("sha256")==sha && receipt.getLong("bytes")==size &&
                receipt.getString("trace_sha256")==key)
            val state=receipt.getString("state")
            check(state in setOf("queued","cleanup","stored"))
            return state=="stored"
        }
        private const val ENDPOINT="https://wutflow-learning-inbox.tanawutmalirum29.workers.dev/v2/video"
        private fun random(n:Int)=ByteArray(n).also{SecureRandom().nextBytes(it)}.hex()
        private fun ByteArray.hex()=joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
        private fun MessageDigest.hex()=digest().hex()
    }
    private fun checkCancelled(cancel:AtomicBoolean){if(cancel.get())throw IOException("cancelled")}
    private fun api(path:String,method:String,token:String,body:ByteArray?=null,hash:String?=null,
                    attempts:Int=2,stop:AtomicBoolean?=null,active:MutableSet<HttpURLConnection>?=null,
                    meter:UploadMeter?=null,index:Int=-1):JSONObject {
        var last:Exception?=null
        repeat(attempts) {
            if(stop?.get()==true)throw IOException("cancelled")
            val conn=(URL(ENDPOINT+path).openConnection() as HttpURLConnection).apply{
                instanceFollowRedirects=false;connectTimeout=12_000;readTimeout=25_000
                requestMethod=method
                setRequestProperty("Authorization","Bearer "+token)
                setRequestProperty("Accept","application/json")
                if(hash!=null)setRequestProperty("X-Chunk-SHA256",hash)
                if(body!=null){
                    setRequestProperty("Content-Type",if(hash==null)"application/json" else "application/octet-stream")
                    doOutput=true;setFixedLengthStreamingMode(body.size)
                }
            }
            active?.add(conn)
            try{
                if(stop?.get()==true)throw IOException("cancelled")
                if(body!=null)conn.outputStream.use{out->
                    UploadMeter.writeBody(out,body,stop,meter,index)
                }
                val code=conn.responseCode
                if(code in 200..299) return JSONObject(requireNotNull(conn.inputStream).use{it.limited(4096)}.decodeToString())
                if(code in 400..499)throw Rejected(code)
                last=IOException("HTTP $code")
            }catch(e:Rejected){throw e}
            catch(e:Exception){last=e}
            finally{active?.remove(conn);conn.disconnect()}
        }
        throw IOException("upload unavailable",last)
    }
    internal class MissingSession:IOException("missing receipt")
    internal class Rejected(val code:Int):IOException("upload rejected")
    fun submit(clip:RecordedClip,cancel:AtomicBoolean,progress:(Int)->Unit) {
        val key=if (clip.training || clip.aimDrill) trainingKey(clip.trace) else screenKey(clip.trace)
        val receipt=upload(clip.bytes,clip.duration,clip.trace,cancel,progress,key) {
            requireNotNull(context.contentResolver.openInputStream(clip.uri))
        }
        if (key!=null) {
            check(receipt.getString("trace_sha256")==key)
            forgetReplay(key)
            progress(100)
        }
    }

    /** A WP upload uses an opted-in replay or a full-screen clip. Keep
     * the session secret local across retries, including a lost finish receipt. */
    fun submitReplay(movie:java.io.File,duration:Long,trace:String,cancel:AtomicBoolean,
                     meter:UploadMeter):JSONObject {
        require(JSONObject(trace).getJSONObject("settings").getString("game_id")=="pool")
        val key=trace.toByteArray().sha256()
        check(meter.size==movie.length())
        return upload(meter.size,duration,trace,cancel,{},key,meter) { movie.inputStream() }
    }

    /** The existing V2 finish operation is an idempotent, authenticated receipt
     * lookup. Never re-upload data to poll an accepted session. */
    fun checkReplay(key:String,movieHash:String,size:Long):String {
        val session=context.getSharedPreferences("pool-upload",Context.MODE_PRIVATE)
            .getString(key,null) ?: throw MissingSession()
        val id=session.take(32)
        val reply=api("/$id/finish","POST",session.drop(32))
        replayStored(reply,id,movieHash,size,key)
        return reply.getString("state")
    }

    fun forgetReplay(key:String) {
        context.getSharedPreferences("pool-upload",Context.MODE_PRIVATE).edit().remove(key).apply()
    }

    private fun upload(size:Long,duration:Long,metadata:String,cancel:AtomicBoolean,progress:(Int)->Unit,
                       sessionKey:String?,meter:UploadMeter?=null,open:()->java.io.InputStream):JSONObject {
        require(size>=32 && duration>0)
        // A single WP part fits in the same bounded buffer the sender
        // already needs. Hash and send those exact bytes without a second
        // file read. Large files and content URIs keep the streaming path.
        val single=if(sessionKey!=null && size<=CHUNK) open().use { input ->
            readUploadPart(input,size.toInt(),cancel,true)
        } else null
        val sha=single?.sha256() ?: open().use { input ->
            val digest=MessageDigest.getInstance("SHA-256")
            val b=ByteArray(64*1024)
            var length=0L
            while(true){checkCancelled(cancel);val n=input.read(b);if(n<0)break;length+=n;require(length<=size);digest.update(b,0,n)}
            check(length==size)
            digest.hex()
        }
        val trace=metadata.toByteArray(Charsets.UTF_8)
        require(trace.isNotEmpty()&&trace.size<=RecordingTrace.MAX_BYTES)
        val traceSha=trace.sha256()
        val prefs=sessionKey?.let { context.getSharedPreferences("pool-upload",Context.MODE_PRIVATE) }
        val session=prefs?.getString(sessionKey,null) ?: (random(16)+random(32)).also {
            if(prefs!=null) check(prefs.edit().putString(sessionKey,it).commit())
        }
        val id=session.take(32)
        val token=session.drop(32)
        val count=((size-1)/CHUNK+1).also{require(it<=Int.MAX_VALUE)}.toInt()
        var accepted=false
        var started=false
        try {
            checkCancelled(cancel)
            val start=JSONObject().put("id",id).put("sha256",sha).put("bytes",size)
                .put("duration_ms",duration).put("confirmed",true).put("trace",metadata).put("trace_sha256",traceSha).toString().toByteArray(Charsets.UTF_8)
            started=true
            val ticket=try { api("/start","POST",token,start) } catch (e:Rejected) {
                // V2 keeps an expired, never-queued upload as an aborted receipt.
                // A generic 409 can also mean a metadata conflict with an
                // accepted upload. Only rotate after an authenticated expiry.
                if (sessionKey!=null && e.code==410) forgetReplay(sessionKey)
                throw e
            }
            check(ticket.getBoolean("accepted")&&ticket.getString("id")==id&&ticket.getString("sha256")==sha&&
                ticket.getLong("bytes")==size&&ticket.getString("trace_sha256")==traceSha&&ticket.getInt("chunk_count")==count)
            if(sessionKey!=null && ticket.getString("state") in setOf("queued","stored","cleanup")) {
                accepted=true
                return ticket
            }
            check(ticket.getString("state")=="uploading")
            val replay=MessageDigest.getInstance("SHA-256")
            (if (single==null) open() else null).use{input->
                val active=ConcurrentHashMap.newKeySet<HttpURLConnection>()
                AdaptiveUpload.run(count,size,cancel,limit={
                    val runtime=Runtime.getRuntime()
                    AdaptiveUpload.memoryWidth(runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory(),CHUNK)
                },load={i ->
                    checkCancelled(cancel)
                    val n=minOf(CHUNK.toLong(),size-i.toLong()*CHUNK).toInt()
                    val bytes=single ?: readUploadPart(requireNotNull(input),n,cancel).also { replay.update(it) }
                    if(i==0)check(bytes.size>=12&&String(bytes,4,4,Charsets.US_ASCII)=="ftyp")
                    bytes
                },send={i,bytes,stop ->
                    val part=if(single!=null) sha else bytes.sha256()
                    AdaptiveUpload.retryChunk(check={
                        if(stop.get()||cancel.get())throw IOException("cancelled")
                    },transient={e ->
                        val retry=e !is Rejected || e.code in setOf(408,429)
                        if (retry) meter?.retry(i)
                        retry
                    }) {
                        val receipt=api("/$id/chunk/$i","PUT",token,bytes,part,attempts=1,stop=stop,active=active,meter=meter,index=i)
                        check(receipt.getBoolean("accepted")&&receipt.getInt("index")==i&&receipt.getString("sha256")==part)
                        meter?.verifiedPart(i,bytes.size)
                    }
                },progress=progress,onAbort={active.forEach{it.disconnect()}})
                if (input!=null) check(input.read()==-1&&replay.hex()==sha)
            }
            checkCancelled(cancel)
            val done=api("/$id/finish","POST",token)
            check(done.getBoolean("accepted")&&done.getString("id")==id&&done.getString("sha256")==sha&&
                done.getLong("bytes")==size&&done.getString("trace_sha256")==traceSha&&done.getString("state") in setOf("queued","cleanup","stored"))
            accepted=true
            progress(100)
            return done
        }finally{
            // Only abort unqueued sessions. A lost final receipt may already
            // mean the confirmed file was queued; server never deletes queued.
            if(sessionKey==null&&started&&!accepted)runCatching{api("/$id/abort","POST",token)}
        }
    }
}
