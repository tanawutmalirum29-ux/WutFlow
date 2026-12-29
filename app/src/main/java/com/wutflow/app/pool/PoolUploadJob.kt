package com.wutflow.app.pool

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.wutflow.app.ReviewInbox
import com.wutflow.app.sha256
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Android owns the retry clock. This job never constructs a game model. */
class PoolUploadJob : JobService() {
    private val worker=Executors.newSingleThreadExecutor()
    private var work: Future<*>?=null
    @Volatile private var active: JobParameters?=null

    override fun onStartJob(params: JobParameters): Boolean {
        active=params
        work=worker.submit {
            val retry=runCatching {
                PoolStore(applicationContext).use { db ->
                    for (i in 0..7) {
                        if (active!==params) break
                        val bytes=db.nextBatch() ?: return@use false
                        if (ReviewInbox.send(bytes,pool=true)) db.received(bytes.sha256()) else break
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
        work?.cancel(true)
        return true
    }
    override fun onDestroy() {
        active=null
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
