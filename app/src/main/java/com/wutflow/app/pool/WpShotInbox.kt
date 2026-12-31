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
    private fun upload(path:String,file:File,type:String,token:String,digest:String,
                       parts:Int=0,whole:String?=null,offset:Long=0,length:Long=file.length()) {
        val conn=connection(path,token)
        try {
            conn.requestMethod="PUT";conn.doOutput=true;conn.setFixedLengthStreamingMode(length)
            conn.setRequestProperty("Content-Type",type);conn.setRequestProperty("X-WP-SHA256",digest)
            if(parts>0){conn.setRequestProperty("X-WP-Parts",parts.toString());conn.setRequestProperty("X-WP-Video-SHA256",whole)}
            conn.outputStream.use { out ->
                java.io.RandomAccessFile(file,"r").use { input ->
                    input.seek(offset);val buffer=ByteArray(65536);var remaining=length
                    while(remaining>0){
                        val n=input.read(buffer,0,minOf(buffer.size.toLong(),remaining).toInt());check(n>0)
                        out.write(buffer,0,n);remaining-=n
                    }
                }
            }
            check(conn.responseCode in 200..201)
            val receipt=JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            check(receipt.optBoolean("stored") && receipt.optString("sha256")==digest)
        } finally { conn.disconnect() }
    }
    @Synchronized fun drain(c:Context,stopped:()->Boolean):Boolean {
        val token=token(c) ?: return false
        val dir=folder(c)
        // A rename is the durable ack. Recover after process death during cleanup.
        dir.listFiles().orEmpty().filter{it.extension=="sent"}.forEach {
            val video=File(dir,it.nameWithoutExtension+".mp4")
            if(!video.exists() || video.delete())it.delete()
        }
        for(file in dir.listFiles().orEmpty().filter{it.extension=="json"}.sortedBy{it.lastModified()}) {
            if(stopped())return false
            if(!runCatching {
                val report=JSONObject(file.readText())
                val id=report.getString("shot_id")
                check(file.nameWithoutExtension==id)
                val video=File(dir,"$id.mp4")
                val digest=report.getString("video_sha256")
                check(video.isFile && sha(video)==digest)
                val path=report.getString("session_id")+"/"+report.getInt("sequence")+"/"+id
                val parts=report.optJSONArray("video_parts")
                val count=parts?.length() ?: 0
                if(count==0)upload("$path.mp4",video,"video/mp4",token,digest)
                else for(i in 0 until count){
                    val part=requireNotNull(parts).getJSONObject(i)
                    upload("$path.part-$i",video,"application/octet-stream",token,part.getString("sha256"),
                        count,digest,part.getLong("offset"),part.getLong("bytes"))
                }
                upload("$path.json",file,"application/json",token,sha(file),count,digest)
                // Completion receipt is durable before local raw media goes away.
                val receipt=File(dir,"$id.sent")
                check(file.renameTo(receipt))
                prefs(c).edit().putLong("sent",sent(c)+1).apply()
                if(video.delete())receipt.delete()
            }.isSuccess)return false
        }
        return true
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
