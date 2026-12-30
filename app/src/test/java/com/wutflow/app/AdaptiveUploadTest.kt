package com.wutflow.app

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class AdaptiveUploadTest {
    @Test fun probesFasterLinkAndReturnsWhenSaturated() {
        val w=UploadWindow();assertEquals(2,w.width(12,30))
        w.observe(2,100,100,false,12);assertEquals(3,w.width(12,28))
        w.observe(3,150,100,false,12);assertEquals(4,w.width(12,25))
        w.observe(4,150,100,false,12);assertEquals(3,w.width(12,21))
        w.observe(3,150,100,false,12);w.observe(3,150,100,false,12)
        assertEquals(4,w.width(12,15))
        w.observe(4,150,100,true,12);assertEquals(2,w.width(12,11))
        assertEquals(1,w.width(1,11));assertEquals(1,w.width(12,1))
    }
    @Test fun memoryLimitIsAdaptiveNotFixed() {
        val chunk=8*1048576
        assertEquals(1,AdaptiveUpload.memoryWidth(20L*1048576,chunk))
        assertTrue(AdaptiveUpload.memoryWidth(256L*1048576,chunk)>AdaptiveUpload.memoryWidth(64L*1048576,chunk))
    }
    @Test fun actualConcurrentTransfersAndMonotonicByteProgress() {
        val first=CountDownLatch(2);val loading=mutableListOf<Int>();val progress=mutableListOf<Int>()
        val requests=ConcurrentHashMap<Int,AtomicInteger>();val count=7;val last=3
        AdaptiveUpload.run(count,6L*10+last,AtomicBoolean(),{5},load={i->
            loading.add(i);ByteArray(if(i==6)last else 10){i.toByte()}
        },send={i,part,_ ->
            assertTrue(part.all{it==i.toByte()})
            requests.computeIfAbsent(i){AtomicInteger()}.incrementAndGet()
            if(i<2){first.countDown();assertTrue(first.await(3,TimeUnit.SECONDS))}
            false
        },progress={progress.add(it)},onAbort={fail("unexpected abort")})
        assertEquals((0 until count).toList(),loading)
        assertEquals(count,requests.size);assertTrue(requests.values.all{it.get()==1})
        assertEquals(count,progress.size);assertTrue(progress.zipWithNext().all{(a,b)->b>=a});assertEquals(99,progress.last())
    }
    @Test fun retryOnlyFailedPartAndDoNotRetryPermanentFailure() {
        val good=AtomicInteger();val retry=AtomicInteger();val pauses=mutableListOf<Long>()
        assertFalse(AdaptiveUpload.retryChunk({}, {true}, {fail("unexpected delay")}) {good.incrementAndGet()})
        assertTrue(AdaptiveUpload.retryChunk({}, {true},{pauses.add(it)}) {
            if(retry.incrementAndGet()==1)throw IOException("temporary")
        })
        assertEquals(1,good.get());assertEquals(2,retry.get());assertEquals(listOf(250L),pauses)
        assertThrows(IOException::class.java) {
            AdaptiveUpload.retryChunk({}, {false}, {fail("permanent must not retry")}) {throw IOException("permanent")}
        }
    }
    @Test fun cancellingStopsBeforeFinish() {
        val cancel=AtomicBoolean();val abort=AtomicBoolean();val done=AtomicInteger()
        try {
            AdaptiveUpload.run(3,3,cancel,{2},{byteArrayOf(1)},{_,_,_->cancel.set(true);false},{done.incrementAndGet()},{abort.set(true)})
            fail("must cancel")
        }catch(_:IOException){}
        assertTrue(abort.get());assertTrue(done.get()<3)
    }
}
