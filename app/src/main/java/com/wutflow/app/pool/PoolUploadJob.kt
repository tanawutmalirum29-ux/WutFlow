package com.wutflow.app.pool

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.wutflow.app.VideoInbox
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import com.wutflow.app.sha256
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Android owns the retry clock. This job never constructs a game model. */
class PoolUploadJob : JobService() {
    private val worker=Executors.newSingleThreadExecutor()
    private var work: Future<*>?=null
    @Volatile private var active: JobParameters?=null

    private var cancel=AtomicBoolean()
    override fun onStartJob(params: JobParameters): Boolean {
        active=params
        val cancellation=AtomicBoolean()
        cancel=cancellation
        work=worker.submit {
            val retry=runCatching {
                PoolStore(applicationContext).use { db ->
                    for (i in 0..7) {
                        if (active!==params) break
                        val bytes=db.nextBatch() ?: return@use false
                        val key=bytes.sha256()
                        val movie=File(noBackupFilesDir,"wp-$key.mp4")
                        val text=bytes.decodeToString()
                        val duration=PoolReplay.prepare(movie,text)
                        val inbox=VideoInbox(applicationContext)
                        inbox.submitReplay(movie,duration,text,cancellation)
                        db.received(key)
                        inbox.forgetReplay(key)
                        movie.delete()
                    }
                    db.count("queued")>0
                }
            }.getOrDefault(true)
            mainHandler.post {
                if (active===params) { active=null; jobFinished(params,retry) }
            }
        }
        return true
    }
    private val mainHandler=android.os.Handler(android.os.Looper.getMainLooper())
    override fun onStopJob(params: JobParameters): Boolean {
        active=null
        cancel.set(true)
        work?.cancel(true)
        return true
    }
    override fun onDestroy() {
        active=null
        cancel.set(true)
        worker.shutdownNow()
        super.onDestroy()
    }
    companion object {
        private const val JOB=8118
        fun schedule(context: Context) {
            val scheduler=requireNotNull(context.getSystemService(JobScheduler::class.java))
            if (scheduler.getPendingJob(JOB)!=null) return
            val info=JobInfo.Builder(JOB,ComponentName(context,PoolUploadJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(60_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true).build()
            check(scheduler.schedule(info)==JobScheduler.RESULT_SUCCESS)
        }
    }
}
