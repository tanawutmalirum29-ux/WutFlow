package com.wutflow.app

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Upload only explicitly reviewed photos with existing opt-in consent.
 * No network I/O on the model, capture or gesture worker; unchanged scans
 * generate no requests. A newly confirmed item may queue while one is sent. */
internal object ReviewSyncScheduler {
    private data class Pending(val app:Context,val rows:List<Personal>,val key:ModelKey,val version:String)
    private val lock=Any()
    private val worker=Executors.newSingleThreadScheduledExecutor()
    private var scheduled=false
    private var next=0L
    private var probe=0L
    private var pending:Pending?=null

    fun request(context:Context,state:VisionState?=VisionBrain.state,forceCheck:Boolean=false) {
        val active=state?:return
        synchronized(lock){
            val now=SystemClock.elapsedRealtime()
            if(!forceCheck && now<probe)return
            probe=now+5_000L
        }
        val app=context.applicationContext
        val inbox=ReviewInbox(app)
        val rows=active.personal.filter{it.reviewedPhoto}
        if(rows.isEmpty() || !inbox.enabled())return
        val count=inbox.count(rows)
        if(count.first<=count.second)return
        synchronized(lock){
            pending=Pending(app,rows,active.release.key,active.release.version)
            schedule()
        }
    }
    private fun schedule(){
        if(scheduled || pending==null)return
        scheduled=true
        worker.schedule(::drain,(next-SystemClock.elapsedRealtime()).coerceAtLeast(0L),TimeUnit.MILLISECONDS)
    }
    private fun drain(){
        val job=synchronized(lock){pending.also{pending=null}}
        val result=job?.let{runCatching{ReviewInbox(it.app).sync(it.rows,it.key,it.version)}}
        synchronized(lock){
            scheduled=false
            next=SystemClock.elapsedRealtime()+if(result?.isFailure==true)120_000L else 30_000L
            schedule()
        }
        // The public intake accepts at most twenty rows per pass.
        // If more confirmed work remains, queue another bounded pass.
        if(job!=null && result?.getOrDefault(0)?.let{it>0}==true)
            runCatching{request(job.app,VisionBrain.state,forceCheck=true)}
    }
}
