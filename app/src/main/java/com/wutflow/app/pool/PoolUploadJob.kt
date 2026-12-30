package com.wutflow.app.pool

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import com.wutflow.app.VideoInbox
import com.wutflow.app.UploadMeter
import com.wutflow.app.sha256
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Receipt polling never occupies the upload job's backoff slot. */
class PoolUploadJob : JobService() {
    private val worker=Executors.newFixedThreadPool(2)
    private val mainHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private class Task(val parameters:JobParameters) {
        val cancel=AtomicBoolean()
        lateinit var work:Future<*>
        fun stop() { cancel.set(true); work.cancel(true) }
    }
    private val jobs=mutableMapOf<Int,Task>()

    override fun onStartJob(params:JobParameters):Boolean {
        val task=Task(params)
        jobs.put(params.jobId,task)?.stop()
        task.work=worker.submit {
            var checkAgain=false
            val requests=if (params.jobId==POLL) receiptRequests else uploadRequests
            var seen=requests.get()
            val result=runCatching {
                PoolStore(applicationContext).use { db ->
                    val inbox=VideoInbox(applicationContext)
                    try {
                        if (params.jobId==POLL) {
                            var retryNetwork=false
                            for (receipt in db.receipts()) {
                                if (task.cancel.get()) break
                                val key=receipt.getString("key")
                                try {
                                    val remote=inbox.checkReplay(key,receipt.getString("sha256"),receipt.getLong("bytes"))
                                    if (remote=="stored") {
                                        db.stored(receipt)
                                        inbox.forgetReplay(key)
                                    } else {
                                        db.checked(receipt,remote)
                                        checkAgain=true
                                    }
                                } catch (e:Exception) {
                                    // One missing receipt must not hide later verified deliveries.
                                    db.checked(receipt,null,e is VideoInbox.MissingSession)
                                    if (e is java.io.IOException && e !is VideoInbox.MissingSession &&
                                        (e !is VideoInbox.Rejected || e.code in setOf(408,429))) {
                                        retryNetwork=true
                                        break
                                    }
                                }
                            }
                            if (retryNetwork) throw java.io.IOException("receipt lookup failed")
                        } else {
                            while (!task.cancel.get()) {
                                seen=requests.get()
                                val bytes=db.nextBatch() ?: break
                                send(db,inbox,bytes,task.cancel)
                            }
                        }
                    } catch (e:Exception) {
                        if (!task.cancel.get() && params.jobId!=POLL) {
                            val reason=when(e) {
                                is VideoInbox.Rejected -> "HTTP ${e.code}"
                                is java.io.IOException -> e.cause?.javaClass?.simpleName ?: "เครือข่ายหรือไฟล์ไม่พร้อม"
                                else -> "ไฟล์หรือใบรับไม่ผ่านการตรวจ"
                            }
                            db.transfer("ส่งไม่สำเร็จ • $reason • จะลองใหม่",-1)
                        }
                        throw e
                    }
                }
            }
            mainHandler.post {
                if (jobs[params.jobId]===task) {
                    jobs.remove(params.jobId)
                    jobFinished(params,result.isFailure)
                    // Enqueuing between the final SELECT and jobFinished
                    // used to see a running job and leave the last clip idle.
                    if (result.isSuccess && (checkAgain || seen!=requests.get()))
                        schedule(applicationContext,params.jobId==POLL,true)
                }
            }
        }
        return true
    }

    private fun send(db:PoolStore,inbox:VideoInbox,bytes:ByteArray,cancel:AtomicBoolean) {
        val key=bytes.sha256()
        val text=bytes.decodeToString()
        val events=JSONObject(text).getJSONArray("events")
        val first=events.getJSONObject(0).getJSONObject("data")
        val screen=first.getString("source")=="screen"
        val movie=if (screen) PoolScreenClip.path(this,first) else File(noBackupFilesDir,"wp-$key.mp4")
        val kind=when {
            screen -> "คลิปจอ"
            (0 until events.length()).all { events.getJSONObject(it).getJSONObject("data").optString("source")=="observation" } -> "สังเกต"
            else -> "ชุดข้อมูล"
        }
        val live=PoolTransfer(kind,events.length(),bytes.size,db.count("queued"),cancel,if(screen) first.getString("id") else null)
        PoolTransfer.current=live
        try {
            val start=SystemClock.elapsedRealtime()
            val duration=if (screen) PoolReplay.duration(movie) else PoolReplay.prepare(movie,text)
            val upload=SystemClock.elapsedRealtime()
            val meter=UploadMeter(movie.length())
            live.meter=meter
            val ticket=inbox.submitReplay(movie,duration,text,cancel,meter)
            val receipt=JSONObject().put("key",key).put("sha256",ticket.getString("sha256"))
                .put("bytes",ticket.getLong("bytes")).put("at",System.currentTimeMillis())
                .put("remote",ticket.getString("state")).put("checked_at",System.currentTimeMillis())
                .put("encode_ms",first.optLong("encode_ms",upload-start))
                .put("send_ms",SystemClock.elapsedRealtime()-upload)
            if (!db.received(key,receipt)) return
            meter.received()
            if (ticket.getString("state")=="stored") {
                db.stored(receipt)
                inbox.forgetReplay(key)
            } else schedule(applicationContext,true)
            movie.delete()
        } finally {
            live.finish()
        }
    }

    override fun onStopJob(params:JobParameters):Boolean {
        if (jobs[params.jobId]?.parameters===params) jobs.remove(params.jobId)?.stop()
        return true
    }
    override fun onDestroy() {
        jobs.values.forEach { it.stop() }
        jobs.clear()
        worker.shutdownNow()
        super.onDestroy()
    }
    companion object {
        private val uploadRequests=AtomicLong()
        private val receiptRequests=AtomicLong()
        private const val JOB=8118
        private const val POLL=8119
        /** Legacy queue is no longer an upload entry point. Preserve old
         * local records/receipts without silently resending them. */
        fun suspendLegacy(context:Context) {
            val scheduler=context.getSystemService(JobScheduler::class.java) ?: return
            scheduler.cancel(JOB)
            scheduler.cancel(POLL)
        }
        fun schedule(context:Context,poll:Boolean=false,replace:Boolean=false) {
            val scheduler=requireNotNull(context.getSystemService(JobScheduler::class.java))
            val id=if (poll) POLL else JOB
            if (!replace) {
                (if (poll) receiptRequests else uploadRequests).incrementAndGet()
                if (scheduler.getPendingJob(id)!=null) return
            }
            val info=JobInfo.Builder(id,ComponentName(context,PoolUploadJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .apply { if (poll && replace) setMinimumLatency(45_000L) }
                .setPersisted(true).build()
            check(scheduler.schedule(info)==JobScheduler.RESULT_SUCCESS)
        }
    }
}
