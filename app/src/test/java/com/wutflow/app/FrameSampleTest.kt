package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class FrameSampleTest {
    private fun frame(w:Int,h:Int,padding:Int,fill:(Int,Int)->Int): Pair<ByteBuffer,Int> {
        val stride=w*4+padding
        // Android may omit the final row's trailing padding.
        val data=ByteBuffer.allocate(stride*(h-1)+w*4)
        for(y in 0 until h) for(x in 0 until w) {
            val p=fill(x,y);val at=y*stride+x*4
            data.put(at,(p shr 16).toByte())
            data.put(at+1,(p shr 8).toByte())
            data.put(at+2,p.toByte())
            data.put(at+3,(p ushr 24).toByte())
        }
        return data to stride
    }
    @Test fun rejectsCentralBlackEvenWithSystemBars() {
        val (b,s)=frame(40,60,16){_,y -> if(y<4||y>55) 0xffffffff.toInt() else 0xff000000.toInt()}
        assertFalse(FrameSample.visibleRgba(b,40,60,s,4))
    }
    @Test fun acceptsPaddedNormalFrameWithoutChangingPosition() {
        val (b,s)=frame(40,60,16){x,y -> if(x in 10..30 && y in 10..40)0xff226688.toInt() else 0xff000000.toInt()}
        assertTrue(FrameSample.visibleRgba(b,40,60,s,4))
        assertEquals(0,b.position())
    }
    @Test fun rejectsTransparentFrame() {
        val (b,s)=frame(40,60,0){_,_->0x00ffffff}
        assertFalse(FrameSample.visibleRgba(b,40,60,s,4))
    }
    @Test(expected=IllegalArgumentException::class)
    fun rejectsTruncatedBuffer() {
        FrameSample.visibleRgba(ByteBuffer.allocate(10),20,20,80,4)
    }
}
