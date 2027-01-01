package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class WpRecordingPrivacyTest {
    @Test fun unknownAndForegroundLostNeverApproveRecordingPixels() {
        // Solid-codec fixture only, not a game or learning sample.
        val blank=Pixels(512,288,IntArray(512*288))
        val colour=Pixels(512,288,IntArray(512*288){0x2085cc})
        assertNull(WpRecordingPrivacy.plan(blank,true))
        assertNull(WpRecordingPrivacy.plan(colour,true))
        assertNull(WpRecordingPrivacy.plan(colour,false))
    }

    @Test fun encoderCopyNeverTransfersRawHudOrPaddingAndDoesNotMutateInput() {
        val w=8;val h=6;val stride=w*4+8
        val raw=ByteArray(stride*h){0x7e}
        // Arbitrary unique codec fixture bytes, not game imagery.
        for(y in 0 until h)for(x in 0 until w){
            val n=y*stride+x*4
            raw[n]=(y*10+x).toByte();raw[n+1]=0x15;raw[n+2]=0x32;raw[n+3]=0xff.toByte()
        }
        val original=raw.copyOf()
        val src=ByteBuffer.wrap(raw)
        val result=ByteBuffer.allocate(w*h*4)
        val plan=WpRecordingPrivacy.Mask(2,3,listOf(1 to 0))
        WpRecordingPrivacy.copyMaskedRgba(src,stride,w,h,4,3,plan,result,ByteArray(w*4))
        fun pixel(x:Int,y:Int)=result.array().copyOfRange((y*w+x)*4,(y*w+x+1)*4)
        for(y in 0 until h)for(x in 0 until w) {
            val expected=when{
                y<2 && x in 2..3 -> byteArrayOf(0x31,0xe9.toByte(),0x50,0xff.toByte())
                y<4 && x<6 -> ByteArray(4)
                else -> original.copyOfRange(y*stride+x*4,y*stride+x*4+4)
            }
            assertArrayEquals("pixel $x,$y",expected,pixel(x,y))
        }
        assertArrayEquals(original,raw)
        assertEquals(0,src.position())
        // A subsequent off-table frame must not leave either an old table
        // image or green outline in the same reusable destination.
        WpRecordingPrivacy.copyMaskedRgba(src,stride,w,h,4,3,null,result,ByteArray(w*4))
        assertTrue(result.array().all{it==0.toByte()})
    }
}
