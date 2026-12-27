package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class VisionMatcherTest {
    private fun pattern(x:Int,y:Int):Int = when((x/4+2*(y/4))%4) {
        0->0xffcf2510.toInt();1->0xff25aa12.toInt();2->0xff1133ff.toInt();else->0xfff9f100.toInt()
    }
    private fun template(n:Int=16)=VisionMatcher.Pixels(n,n,IntArray(n*n) { pattern(it%n,it/n) })
    @Test fun findsActualPatternInsideFrame() {
        val pixels=IntArray(96*64){0xff555555.toInt()}
        for(y in 0 until 16) for(x in 0 until 16) pixels[(20+y)*96+34+x]=pattern(x,y)
        val result=VisionMatcher.match(VisionMatcher.Pixels(96,64,pixels),template(),16,16,NormalizedRoi.FULL,.95)!!
        assertTrue(result.found)
        assertEquals(1.0,result.score,.01)
        assertEquals(34.0/96,result.bounds.left,.03)
        assertEquals(20.0/64,result.bounds.top,.03)
    }
    @Test fun roiExcludesCorrectPattern() {
        val pixels=IntArray(96*64){0xff555555.toInt()}
        for(y in 0 until 16) for(x in 0 until 16) pixels[(20+y)*96+34+x]=pattern(x,y)
        val result=VisionMatcher.match(VisionMatcher.Pixels(96,64,pixels),template(),16,16,NormalizedRoi(.65,0.0,1.0,1.0),.95)!!
        assertFalse(result.found)
    }
    @Test fun rejectsInvalidRoiAndThreshold() {
        val t=template()
        assertNull(VisionMatcher.match(t,t,16,16,NormalizedRoi(.8,0.0,.2,1.0),.95))
        assertNull(VisionMatcher.match(t,t,16,16,NormalizedRoi.FULL,Double.NaN))
    }
    @Test fun zoomedTemplateFindsScale() {
        val pixels=IntArray(80*64){0xff222222.toInt()}
        for(y in 0 until 20) for(x in 0 until 20) pixels[(12+y)*80+24+x]=pattern(x*16/20,y*16/20)
        val result=VisionMatcher.match(VisionMatcher.Pixels(80,64,pixels),template(),16,16,NormalizedRoi.FULL,.90)!!
        assertTrue(result.found)
        assertEquals(24.0/80,result.bounds.left,.04)
    }

    @Test fun nearlyUniformTemplateIsUnknown() {
        val t=VisionMatcher.Pixels(16,16,IntArray(256){0xff808080.toInt()})
        assertFalse(VisionMatcher.isInformative(t))
        assertNull(VisionMatcher.match(t,t,16,16,NormalizedRoi.FULL,.95))
    }
    @Test fun rejectsFlatSimilarlyColoredBackground() {
        val t=VisionMatcher.Pixels(16,16,IntArray(256) { if(it%16<8)0xff707070.toInt() else 0xff909090.toInt() })
        val f=VisionMatcher.Pixels(32,32,IntArray(1024){0xff808080.toInt()})
        assertTrue(VisionMatcher.isInformative(t))
        // Old RGB-only average scored 1 - 16/255 = .937, passing 90%.
        val result=VisionMatcher.match(f,t,16,16,NormalizedRoi.FULL,.90)!!
        assertFalse(result.found)
        assertEquals(0.0,result.score,.001)
    }

    @Test fun weakerScaleDecoyDoesNotHideAnOffGridMatch() {
        // The exact 16px copy is one pixel off the even coarse grid. A reduced copy
        // on the grid scores better initially, but cannot pass the final threshold.
        val frame = IntArray(64 * 40) { 0xff808080.toInt() }
        val template = IntArray(16 * 16)
        for (y in 0..15) for (x in 0..15) {
            val color = if (x % 2 == 0 && y % 2 == 0) pattern(x, y) xor 0x202020 else pattern(x, y)
            template[y * 16 + x] = color
            frame[(y + 7) * 64 + x + 31] = color
        }
        for (y in 0..7) for (x in 0..7) {
            val dx = 2 + ((x + .5) * 13 / 8).toInt()
            val dy = 2 + ((y + .5) * 13 / 8).toInt()
            frame[dy * 64 + dx] = pattern(x * 2 + 1, y * 2 + 1) xor 0x080808
        }
        val match = VisionMatcher.match(VisionMatcher.Pixels(64, 40, frame),
            VisionMatcher.Pixels(16, 16, template), 16, 16, NormalizedRoi.FULL, .999)!!
        assertTrue(match.found)
        assertEquals(31.0 / 64, match.bounds.left, .0001)
    }

    @Test fun cancelledSearchReturnsUnknownAndPreservesInterrupt() {
        val t = template()
        Thread.currentThread().interrupt()
        try {
            assertNull(VisionMatcher.match(t, t, 16, 16, NormalizedRoi.FULL, .9))
            assertTrue(Thread.currentThread().isInterrupted)
        } finally { Thread.interrupted() }
    }
}
