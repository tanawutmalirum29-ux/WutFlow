package com.wutflow.app

import java.io.IOException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/** Probe transport capacity, not a fixed upload-count limit. A trial that
 * doesn't increase aggregate throughput returns to the last good width. */
internal class UploadWindow(initial: Int=2) {
    private var target=initial.coerceAtLeast(1)
    private var goodWidth=0
    private var goodRate=0.0
    private var stable=0

    fun width(limit:Int,remaining:Int)=minOf(target,limit.coerceAtLeast(1),remaining).coerceAtLeast(1)

    fun observe(width:Int,bytes:Long,nanos:Long,retried:Boolean,limit:Int) {
        val rate=bytes.toDouble()/nanos.coerceAtLeast(1)
        if(retried) {
            target=max(1,width/2);goodWidth=0;goodRate=0.0;stable=0;return
        }
        if(goodWidth==0 || width<goodWidth) {
            goodWidth=width;goodRate=rate;target=width+1;stable=0
        } else if(width>goodWidth) {
            if(rate>=goodRate*1.05) {
                goodWidth=width;goodRate=rate;target=width+1
            } else target=goodWidth
            stable=0
        } else {
            // Adapt again after a change of network, or periodically probe up.
            if(rate<goodRate*.75) {
                goodRate=rate;target=max(1,width-1);goodWidth=0;stable=0
            } else {
                goodRate=goodRate*.7+rate*.3
                stable++
                target=if(stable>=2) {stable=0;width+1} else width
            }
        }
        target=target.coerceIn(1,limit.coerceAtLeast(1))
    }
}

internal object AdaptiveUpload {
    // Retain enough heap for UI, vision, encoder, and HTTP buffers. The limit
    // is computed from available heap, not an arbitrary number of workers.
    fun memoryWidth(available:Long,chunk:Int):Int {
        val reserve=max(24L*1048576,available/4)
        return ((available-reserve).coerceAtLeast(0)/(chunk.toLong()*2)).coerceIn(1,Int.MAX_VALUE.toLong()).toInt()
    }

    /** Each retry is on the same authenticated id/index/hash. Caller decides
     * which errors are transient; permanent receipt mismatches are fatal. */
    fun retryChunk(check:()->Unit,transient:(IOException)->Boolean,
                   sleep:(Long)->Unit={Thread.sleep(it)},send:()->Unit):Boolean {
        var failures=0
        while(true) {
            check()
            try {send();return failures>0}
            catch(e:IOException) {
                check()
                if(!transient(e)||++failures>=4)throw e
                sleep(250L shl (failures-1))
            }
        }
    }

    /** Load sequentially (for the whole-file digest) but send each window
     * concurrently. Commit progress only on verified receipts, regardless
     * of receipt order. No finish or abort while the coordinator is active. */
    fun run(count:Int,totalBytes:Long,cancel:AtomicBoolean,limit:()->Int,
            load:(Int)->ByteArray,send:(Int,ByteArray,AtomicBoolean)->Boolean,
            progress:(Int)->Unit,onAbort:()->Unit,clock:()->Long=System::nanoTime) {
        require(count>0 && totalBytes>0)
        val window=UploadWindow()
        val stop=AtomicBoolean(false)
        val worker=Executors.newCachedThreadPool()
        val completions=ExecutorCompletionService<Pair<Int,Boolean>>(worker)
        fun check(){if(cancel.get() || stop.get() || Thread.currentThread().isInterrupted)throw IOException("cancelled")}
        var next=0;var acknowledged=0L;var success=false
        try {
            while(next<count) {
                check()
                val cap=limit().coerceAtLeast(1)
                val width=window.width(cap,count-next)
                val start=clock();var batchBytes=0L
                repeat(width) {
                    check()
                    val index=next++
                    val part=load(index)
                    require(part.isNotEmpty())
                    batchBytes+=part.size
                    completions.submit(java.util.concurrent.Callable {
                        check();val retried=send(index,part,stop);check();part.size to retried
                    })
                }
                var completed=0;var retried=false
                while(completed<width) {
                    check()
                    val item=completions.poll(100,TimeUnit.MILLISECONDS)?:continue
                    val result=try { item.get() } catch(e:java.util.concurrent.ExecutionException) { throw e.cause?:e }
                    acknowledged+=result.first
                    check(acknowledged<=totalBytes)
                    progress((acknowledged.toDouble()*100/totalBytes).toInt().coerceAtMost(99))
                    retried=retried||result.second;completed++
                }
                if(next<count)window.observe(width,batchBytes,clock()-start,retried,limit())
            }
            check(acknowledged==totalBytes);success=true
        } finally {
            stop.set(true)
            if(!success)runCatching(onAbort)
            worker.shutdownNow()
        }
    }
}
