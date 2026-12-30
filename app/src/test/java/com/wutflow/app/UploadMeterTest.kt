package com.wutflow.app

import com.wutflow.app.pool.PoolTransfer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class UploadMeterTest {
    @Test fun singlePartExposesProgressDuringWritesAndWaitsForReceipt() {
        val data=ByteArray(4*65536){ it.toByte() }
        val meter=UploadMeter(data.size.toLong())
        val samples=mutableListOf<Int>()
        val output=object:ByteArrayOutputStream() {
            override fun write(b:ByteArray,off:Int,len:Int) {
                samples+=meter.snapshot.percent
                super.write(b,off,len)
            }
        }
        UploadMeter.writeBody(output,data,null,meter,0)
        assertArrayEquals(data,output.toByteArray())
        assertEquals(listOf(0,25,50,75),samples)
        assertEquals(99,meter.snapshot.percent)
        meter.verifiedPart(0,data.size)
        assertEquals(UploadMeter.Stage.WAIT,meter.snapshot.stage)
        assertEquals(99,meter.snapshot.percent)
        meter.received()
        assertEquals(100,meter.snapshot.percent)
        meter.pause()
        assertEquals(100,meter.snapshot.percent)
    }

    @Test fun retryResetsOnlyItsOwnOffsetWithOutOfOrderReceipts() {
        val m=UploadMeter(1000)
        m.offset(0,390);m.offset(1,500);m.verifiedPart(1,500)
        m.retry(0)
        assertEquals(50,m.snapshot.percent)
        m.offset(0,0);m.offset(0,350)
        assertEquals(85,m.snapshot.percent)
        m.offset(0,500)
        assertEquals(99,m.snapshot.percent)
        m.pause()
        m.offset(0,500)
        assertEquals(500L,m.snapshot.sent)
        assertEquals(UploadMeter.Stage.PAUSED,m.snapshot.stage)
    }

    @Test fun aRestoredReceiptNeedsNoNewUploadAndPausedJobsNeverDisplayDone() {
        val stop=AtomicBoolean()
        val live=PoolTransfer("คลิปจอ",1,2500,8,stop)
        val m=UploadMeter(3_400_000)
        live.meter=m
        m.offset(0,1_700_000)
        assertTrue(live.display().detail.contains("1.70 / 3.40 MB"))
        assertEquals(50,live.display().percent)
        m.offset(0,3_400_000)
        assertEquals("รอใบรับ 99%",live.display().tag)
        stop.set(true)
        assertNull(live.display().percent)
        live.finish()
        assertFalse(live.display().detail.contains("100%"))
        val restored=UploadMeter(3_400_000)
        restored.received()
        assertEquals(100,restored.snapshot.percent)
    }

    @Test fun sameBufferKeepsSizeChecksCancellationAndStreaming() {
        val stop=AtomicBoolean()
        val sample=ByteArray(123456){ (it%251).toByte() }
        assertArrayEquals(sample,readUploadPart(sample.inputStream(),sample.size,stop,true))
        for (n in listOf(sample.size-1,sample.size+1)) {
            assertThrows(IOException::class.java) { readUploadPart(sample.inputStream(),n,stop,true) }
        }
        val input=sample.inputStream()
        val part=readUploadPart(input,8192,stop)
        assertArrayEquals(sample,part+readUploadPart(input,sample.size-part.size,stop,true))
        val output=ByteArrayOutputStream()
        UploadMeter.writeBody(output,sample,stop,null,-1)
        assertArrayEquals(sample,output.toByteArray())
        stop.set(true)
        assertThrows(IOException::class.java) { readUploadPart(sample.inputStream(),sample.size,stop,true) }
        assertThrows(IOException::class.java) { UploadMeter.writeBody(output,sample,stop,null,-1) }
    }
}
