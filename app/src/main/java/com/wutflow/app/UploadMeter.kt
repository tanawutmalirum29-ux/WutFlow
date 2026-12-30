package com.wutflow.app

import java.io.IOException
import java.io.OutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Bytes handed to HTTP are provisional. Each parallel chunk owns one offset.
 * A retry replaces only its own contribution. A write never closes a receipt. */
internal class UploadMeter(val size:Long) {
    init { require(size>0) }
    enum class Stage { CHECK, SEND, RETRY, WAIT, DONE, PAUSED }
    data class Snapshot(val stage:Stage,val sent:Long,val size:Long) {
        val percent:Int get()=if(stage==Stage.DONE) 100 else (100.0*sent/size).toInt().coerceIn(0,99)
    }
    private val pending=mutableMapOf<Int,Int>()
    private var confirmed=0L
    @Volatile var snapshot=Snapshot(Stage.CHECK,0,size)
        private set

    @Synchronized fun offset(index:Int,bytes:Int) {
        require(index>=0 && bytes>=0)
        if (closed()) return
        val old=pending.put(index,bytes) ?: 0
        val sent=snapshot.sent-old+bytes
        require(sent in confirmed..size)
        snapshot=Snapshot(if (sent==size) Stage.WAIT else Stage.SEND,sent,size)
    }
    @Synchronized fun retry(index:Int) {
        if (closed()) return
        snapshot=Snapshot(Stage.RETRY,snapshot.sent-(pending.remove(index) ?: 0),size)
    }
    @Synchronized fun verifiedPart(index:Int,bytes:Int) {
        if (closed()) return
        check(pending.remove(index)==bytes)
        confirmed+=bytes
    }
    // A previously queued upload can return a valid receipt without new writes.
    @Synchronized fun received() {
        if (!closed()) snapshot=Snapshot(Stage.DONE,size,size)
    }
    @Synchronized fun pause() {
        if (!closed()) snapshot=Snapshot(Stage.PAUSED,confirmed,size)
    }
    private fun closed()=snapshot.stage==Stage.DONE || snapshot.stage==Stage.PAUSED

    companion object {
        fun writeBody(out:OutputStream,body:ByteArray,stop:AtomicBoolean?,meter:UploadMeter?,index:Int) {
            var offset=0
            meter?.offset(index,0)
            while(offset<body.size) {
                if(stop?.get()==true)throw IOException("cancelled")
                val n=minOf(64*1024,body.size-offset)
                out.write(body,offset,n)
                offset+=n
                meter?.offset(index,offset)
            }
        }
    }
}

/** Bounded read for either one immutable WP upload or a streamed chunk. */
internal fun readUploadPart(input:InputStream,size:Int,cancel:AtomicBoolean,last:Boolean=false):ByteArray {
    val data=ByteArray(size)
    var offset=0
    while(offset<size) {
        if (cancel.get()) throw IOException("cancelled")
        val n=input.read(data,offset,minOf(size-offset,64*1024))
        if(n<=0) throw IOException("changed")
        offset+=n
    }
    if (last && input.read()!=-1) throw IOException("changed")
    return data
}
