package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class ScreenObjectScanTest {
    private val oven=Identity("machine.bakery","เตาอบ","Bakery","machine",Place.BAKERY)
    private val width=220
    private val height=120
    private val start=ScreenObjectScan.windows(width,height).first()

    private fun frame(box: ScanBox?): HarvestFrame {
        val px=IntArray(width*height){0xff548b34.toInt()}
        if(box!=null) for(y in 0 until box.h) for(x in 0 until box.w) {
            val value=(x*73+y*191+(x*y)*17) and 255
            val color=0xff000000.toInt() or (value shl 16) or ((255-value) shl 8) or ((value*3) and 255)
            val tx=box.x+x;val ty=box.y+y
            if(tx in 0 until width && ty in 0 until height) px[ty*width+tx]=color
        }
        return HarvestFrame(width,height,px)
    }

    @Test fun coverageIncludesAllFourEdgesAndMultipleSizes() {
        val boxes=ScreenObjectScan.windows(width,height)
        assertTrue(boxes.isNotEmpty())
        assertTrue(boxes.all { it.fits(width,height) })
        assertTrue(boxes.any { it.x==0 && it.y==0 })
        assertTrue(boxes.any { it.right==width && it.bottom==height })
        assertTrue(boxes.map { it.w to it.h }.distinct().size>=5)
        assertTrue(ScreenObjectScan.windows(20,20).isEmpty())
    }

    @Test fun twoFramesRequiredAndOverlayDropsMissingObject() {
        var target: ScanBox?=start
        val scan=ScreenObjectScan({ _,boxes ->
            ScanBatch(boxes.size,boxes.filter { it==target }.map { ScanMatch(it,oven,.97) })
        })
        assertTrue(scan.observe(frame(target)).isEmpty())
        assertEquals(listOf(start),scan.observe(frame(target)).map { it.box })
        target=null
        assertTrue(scan.observe(frame(null)).isEmpty())
    }

    @Test fun trackingMovesWithPixelsAndExcludesObscuredAndOffscreenBoxes() {
        val image=frame(start)
        val patch=ScreenObjectScan.sample(image,start)
        // Template matching is tested independently of label lookup.
        val moved=start.copy(x=start.x+4,y=start.y+4)
        assertEquals(moved,ScreenObjectScan.follow(frame(moved),start,patch,null))
        assertNull(ScreenObjectScan.follow(frame(null),start,patch,null))
        assertNull(ScreenObjectScan.follow(frame(moved),start,patch,ScanBox(0,0,width,height)))
        assertFalse(start.copy(x=-1).fits(width,height))
    }

    @Test fun unknownAndUncheckedCropsNeverBecomeLabels() {
        val unknown=ScreenObjectScan({ _,boxes -> ScanBatch(boxes.size,emptyList()) })
        repeat(3){ assertTrue(unknown.observe(frame(start)).isEmpty()) }
        val fake=ScreenObjectScan({ _,boxes -> ScanBatch(0,boxes.map { ScanMatch(it,oven,.999) }) })
        repeat(3){ assertTrue(fake.observe(frame(start)).isEmpty()) }
    }
}
