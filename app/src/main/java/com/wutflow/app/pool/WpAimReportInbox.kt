package com.wutflow.app.pool

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/** Numeric-only completion reports, independent of optional video/GitHub.
 * Persist before scheduling. A failed network transfer never restarts aiming. */
internal object WpAimReportInbox {
    private const val JOB=118032
    private const val ENDPOINT="https://wutflow-learning-inbox.tanawutmalirum29.workers.dev/v1/wp-aim/submit"
    private fun folder(c:Context)=File(c.filesDir,"wp-aim-reports").apply{mkdirs()}
    private fun prefs(c:Context)=c.getSharedPreferences("wp-aim-reports",Context.MODE_PRIVATE)
    fun publish(c:Context,report:JSONObject) {
        val id=report.getString("session_id")
        require(UUID.fromString(id).toString()==id)
        val tmp=File(folder(c),"$id.tmp")
        val dest=File(folder(c),"$id.json")
        tmp.outputStream().use { it.write(report.toString().toByteArray(Charsets.UTF_8));it.fd.sync() }
        check(tmp.renameTo(dest))
        prefs(c).edit().putString("latest",id).apply()
        schedule(c)
    }
    /** Users upgrading from the versions that only retained local memory
     * can recover existing statistics once. Stable ID handles process death
     * between writing the outbox and marking the migration complete. */
    fun recoverProfile(c:Context,version:String,modelVersion:String):Boolean {
        val local=c.getSharedPreferences("wp-aim-training",Context.MODE_PRIVATE)
        if(local.getBoolean("profile-report-v1-done",false))return false
        val raw=local.getString("profile",null) ?: return false
        val existing=local.getString("profile-report-v1-id",null)
        val id=existing ?: UUID.randomUUID().toString().also {
            check(local.edit().putString("profile-report-v1-id",it).commit())
        }
        if(File(folder(c),"$id.json").exists() || prefs(c).getBoolean("accepted/$id",false)) {
            schedule(c)
            check(local.edit().putBoolean("profile-report-v1-done",true).commit())
            return true
        }
        val report=AimProfileReport.snapshot(JSONObject(raw),id,version,modelVersion) ?: return false
        publish(c,report)
        check(local.edit().putBoolean("profile-report-v1-done",true).commit())
        return true
    }

    fun status(c:Context):String {
        val id=prefs(c).getString("latest",null) ?: return ""
        return if(File(folder(c),"$id.json").exists()) "รายงานฝึก • รอส่งอัตโนมัติ"
            else if(prefs(c).getBoolean("accepted/$id",false)) "รายงานฝึก • ส่งแล้ว" else ""
    }
    fun schedule(c:Context) {
        if(folder(c).listFiles().orEmpty().none{it.extension=="json"})return
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(JOB)==null) scheduler.schedule(JobInfo.Builder(JOB,ComponentName(c,WpAimReportJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
            .setBackoffCriteria(30_000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
    }
    @Synchronized fun drain(c:Context,stopped:()->Boolean):Boolean {
        var all=true
        for(file in folder(c).listFiles().orEmpty().filter{it.extension=="json"}.sortedBy{it.lastModified()}) {
            if(stopped())return false
            if(!runCatching {
                val body=file.readBytes()
                val hash=MessageDigest.getInstance("SHA-256").digest(body).joinToString(""){"%02x".format(it)}
                val conn=(URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                    connectTimeout=15000;readTimeout=20000;instanceFollowRedirects=false
                    requestMethod="POST";doOutput=true;setFixedLengthStreamingMode(body.size)
                    setRequestProperty("Content-Type","application/json");setRequestProperty("Idempotency-Key",hash)
                }
                try {
                    conn.outputStream.use{it.write(body)}
                    check(conn.responseCode in listOf(200,201))
                    val receipt=JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
                    check(receipt.getBoolean("accepted") && receipt.getString("sha256")==hash)
                    check(prefs(c).edit().putBoolean("accepted/${file.nameWithoutExtension}",true).commit())
                    check(file.delete())
                }finally{conn.disconnect()}
            }.isSuccess)all=false
        }
        return all
    }
}

class WpAimReportJob:JobService() {
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var stopped=false
    override fun onStartJob(params:JobParameters):Boolean {
        stopped=false
        worker.execute {
            val ok=WpAimReportInbox.drain(applicationContext){stopped}
            if(!stopped)jobFinished(params,!ok)
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean { stopped=true;return true }
    override fun onDestroy(){stopped=true;worker.shutdown();super.onDestroy()}
}
