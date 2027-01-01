package com.wutflow.app.pool

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

/** Persisted, opt-in, write-only queue. Credentials are encrypted by
 * Android Keystore; they never appear in the video, report or APK. */
internal object WpShotInbox {
    private const val BASE="https://wutflow-learning-inbox.tanawutmalirum29.workers.dev/v1/wp-shots/"
    private const val ALIAS="wp-shot-inbox-v1"
    private const val JOB=118031
    private const val PART_BYTES=80L*1024*1024
    private val live=Executors.newSingleThreadExecutor()
    private val kicking=java.util.concurrent.atomic.AtomicBoolean(false)
    fun kick(c:Context) {
        val app=c.applicationContext
        schedule(app)
        if(kicking.compareAndSet(false,true))live.execute {
            try { drain(app){false} }
            finally { kicking.set(false);if(pending(app)>0)schedule(app) }
        }
    }
    private fun prefs(c:Context)=c.getSharedPreferences("wp-shot-upload",Context.MODE_PRIVATE)
    fun folder(c:Context)=File(c.filesDir,"wp-shot-inbox").apply { mkdirs() }
    private fun key():SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(ALIAS,null) as? SecretKey) ?: KeyGenerator.getInstance("AES","AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    fun token(c:Context):String?=runCatching {
        val raw=Base64.decode(prefs(c).getString("capability",null) ?: return null,Base64.NO_WRAP)
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,raw.copyOfRange(0,12)))
            doFinal(raw.copyOfRange(12,raw.size)).decodeToString()
        }
    }.getOrNull()
    fun ready(c:Context)=token(c)!=null
    fun connect(c:Context,value:String) {
        require(value.matches(Regex("[A-Za-z0-9_-]{32,180}")))
        val connection=connection("session",value)
        try { check(connection.responseCode==200 && JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).optBoolean("ready")) }
        finally { connection.disconnect() }
        val raw=Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE,key());iv+doFinal(value.toByteArray())
        }
        check(prefs(c).edit().putString("capability",Base64.encodeToString(raw,Base64.NO_WRAP)).commit())
        kick(c)
    }
    fun pending(c:Context)=folder(c).listFiles()?.count { it.extension=="json" } ?: 0
    fun sent(c:Context)=prefs(c).getLong("sent",0)
    fun issue(c:Context)=prefs(c).getString("issue",null)?.takeIf{pending(c)>0}
    fun sha(file:File):String {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer=ByteArray(65536)
            while(true) { val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n) }
        }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    fun publish(c:Context,video:File,report:JSONObject) {
        val id=report.getString("shot_id")
        val dest=File(folder(c),"$id.mp4")
        check(video.renameTo(dest))
        report.put("video_sha256",sha(dest)).put("video_bytes",dest.length())
        if(dest.length()>PART_BYTES) {
            val parts=org.json.JSONArray()
            dest.inputStream().use { input ->
                val buffer=ByteArray(65536)
                var offset=0L
                while(offset<dest.length()){
                    val size=minOf(PART_BYTES,dest.length()-offset)
                    val digest=MessageDigest.getInstance("SHA-256")
                    var remaining=size
                    while(remaining>0){
                        val read=input.read(buffer,0,minOf(buffer.size.toLong(),remaining).toInt())
                        check(read>0);digest.update(buffer,0,read);remaining-=read
                    }
                    parts.put(JSONObject().put("index",parts.length()).put("offset",offset).put("bytes",size)
                        .put("sha256",digest.digest().joinToString(""){"%02x".format(it)}))
                    offset+=size
                }
            }
            report.put("video_parts",parts)
        }
        val tmp=File(folder(c),"$id.tmp")
        tmp.outputStream().use { it.write(report.toString().toByteArray());it.fd.sync() }
        check(tmp.renameTo(File(folder(c),"$id.json")))
        kick(c)
    }
    fun schedule(c:Context) {
        if(!ready(c))return
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(JOB)==null) scheduler.schedule(JobInfo.Builder(JOB,ComponentName(c,WpShotUploadJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).setBackoffCriteria(30_000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
    }
    private fun connection(path:String,token:String)=(URL(BASE+path).openConnection() as HttpURLConnection).apply {
        connectTimeout=15000;readTimeout=90000;instanceFollowRedirects=false
        setRequestProperty("Authorization","Bearer $token")
    }
    internal data class Upload(val path:String,val file:File,val type:String,val digest:String,
        val parts:Int=0,val whole:String?=null,val offset:Long=0,val length:Long=file.length(),
        val manifest:String?=null)
    private class Rejected(val code:Int):Exception()
    private fun upload(request:Upload,token:String):JSONObject {
        val conn=connection(request.path,token)
        try {
            conn.requestMethod="PUT";conn.doOutput=true;conn.setFixedLengthStreamingMode(request.length)
            conn.setRequestProperty("Content-Type",request.type)
            conn.setRequestProperty("X-WP-SHA256",request.digest)
            if(request.parts>0)conn.setRequestProperty("X-WP-Parts",request.parts.toString())
            request.whole?.let{conn.setRequestProperty("X-WP-Video-SHA256",it)}
            request.manifest?.let{conn.setRequestProperty("X-WP-Manifest-SHA256",it)}
            conn.outputStream.use { out ->
                java.io.RandomAccessFile(request.file,"r").use { input ->
                    input.seek(request.offset);val buffer=ByteArray(65536);var remaining=request.length
                    while(remaining>0){
                        val n=input.read(buffer,0,minOf(buffer.size.toLong(),remaining).toInt());check(n>0)
                        out.write(buffer,0,n);remaining-=n
                    }
                }
            }
            val code=conn.responseCode
            if(code !in 200..201)throw Rejected(code)
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally { conn.disconnect() }
    }
    private fun pair(file:File):List<Upload> {
        val report=JSONObject(file.readText())
        val id=report.getString("shot_id")
        val session=report.getString("session_id")
        val seq=report.getInt("sequence")
        require(report.getString("game_id")=="pool" && file.nameWithoutExtension==id &&
            java.util.UUID.fromString(id).toString()==id && java.util.UUID.fromString(session).toString()==session &&
            seq in 0..99999999)
        val video=File(file.parentFile,"$id.mp4")
        val digest=report.getString("video_sha256")
        check(video.isFile && video.length()>0 && video.length()==report.getLong("video_bytes") && sha(video)==digest)
        val path="$session/$seq/$id"
        val parts=report.optJSONArray("video_parts")
        val count=parts?.length() ?: 0
        val units=mutableListOf<Upload>()
        if(parts==null)units+=Upload("$path.mp4",video,"video/mp4",digest)
        else {
            require(count in 1..998)
            var offset=0L
            for(i in 0 until count) {
                val part=parts.getJSONObject(i)
                val bytes=part.getLong("bytes")
                val hash=part.getString("sha256")
                require(part.getInt("index")==i && part.getLong("offset")==offset &&
                    bytes in 1..PART_BYTES && hash.matches(Regex("[0-9a-f]{64}")))
                units+=Upload("$path.part-$i",video,"application/octet-stream",hash,count,digest,offset,bytes)
                offset+=bytes
            }
            require(offset==video.length())
        }
        val manifest=if(count==0)null else {
            val text=units.joinToString("\n"){"${it.length}:${it.digest}"}
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString(""){"%02x".format(it)}
        }
        units+=Upload("$path.json",file,"application/json",sha(file),count,digest,manifest=manifest)
        return units
    }

    /** A broken local pair must not block all later captures. A global
     * network or permission failure still uses JobScheduler backoff. */
    internal fun deliver(dir:File,stopped:()->Boolean,send:(Upload)->JSONObject,accepted:()->Unit):String? {
        dir.listFiles().orEmpty().filter{it.extension=="sent"}.forEach {
            val video=File(dir,it.nameWithoutExtension+".mp4")
            if(!video.exists() || video.delete())it.delete()
        }
        val retry="ส่งยังไม่ครบ • เก็บไฟล์ไว้ลองใหม่"
        var problem:String?=null
        for(file in dir.listFiles().orEmpty().filter{it.extension=="json"}.sortedBy{it.lastModified()}) {
            if(stopped())return retry
            val requests=try { pair(file) } catch(_:Exception) {
                problem="คู่ MP4 และ JSON ไม่ครบหรือแฮชผิด • เก็บไว้ตรวจสอบ"
                continue
            }
            try {
                for(request in requests) {
                    if(stopped())return retry
                    val receipt=send(request)
                    check(receipt.optBoolean("stored") && receipt.optString("sha256")==request.digest)
                }
                val receipt=File(dir,file.nameWithoutExtension+".sent")
                check(file.renameTo(receipt))
                accepted()
                if(requests.first().file.delete())receipt.delete()
            } catch(e:Rejected) {
                if(e.code==403)return "เชื่อมสิทธิ์ส่ง WP ใหม่ • ยังเก็บช็อตในเครื่อง"
                if(e.code !in setOf(400,409,413,422))return retry
                problem="คลังยังไม่ยืนยันคู่ไฟล์ • เก็บไฟล์ไว้ตรวจสอบ"
            } catch(_:Exception) { return retry }
        }
        return problem
    }
    @Synchronized fun drain(c:Context,stopped:()->Boolean):Boolean {
        val token=token(c) ?: return false
        val problem=deliver(folder(c),stopped,{upload(it,token)}) {
            prefs(c).edit().putLong("sent",sent(c)+1).apply()
        }
        prefs(c).edit().putString("issue",problem).apply()
        return problem==null
    }
}

class WpShotUploadJob:JobService() {
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var stopped=false
    override fun onStartJob(params:JobParameters):Boolean {
        stopped=false
        worker.execute {
            val ok=WpShotInbox.drain(applicationContext){stopped}
            if(!stopped) {
                jobFinished(params,!ok || WpShotInbox.pending(applicationContext)>0)
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean { stopped=true;return true }
    override fun onDestroy(){stopped=true;worker.shutdown();super.onDestroy()}
}
