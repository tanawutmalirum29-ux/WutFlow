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

    @Test fun plotLabelsNeverGuessTheSpeciesOfGrowingPlants(){
        val slot=FarmLayoutTemplate.starter.points.single{it.number==1}
        val crop=Identity("crop.wheat","ข้าวสาลี","Wheat","crop",Place.PLOT,listOf("soil","planted","growing","ripe"),"planted")
        fun title(state:String)=ScanMatch(start,crop.copy(state=state),.95,layoutPoint=slot).title(true)
        assertEquals("แปลง 1 • ปลูกแล้ว",title("planted"))
        assertEquals("แปลง 1 • ปลูกแล้ว",title("growing"))
        assertEquals("แปลง 1 • ปลูกแล้ว",title(""))
        assertEquals("แปลง 1 • ว่าง",title("soil"))
        assertEquals("แปลง 1 • ข้าวสาลี",title("ripe"))
        val indigo=crop.copy(id="crop.indigo",th="คราม",en="Indigo",state="recognized",states=listOf("recognized"))
        assertEquals("แปลง 1 • คราม",ScanMatch(start,indigo,.95,layoutPoint=slot).title(true))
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
    @Test fun completedStableScreenKeepsConfirmedBoxesWithoutReclassifying() {
        var calls=0
        val scan=ScreenObjectScan({ _,boxes ->
            calls++
            ScanBatch(boxes.size,boxes.filter { it==start }.map { ScanMatch(it,oven,.97) })
        })
        assertTrue(scan.observe(frame(start)).isEmpty())
        assertEquals(listOf(start),scan.observe(frame(start)).map { it.box })
        repeat(100) { scan.observe(frame(start)) }
        assertEquals(0,scan.remaining)
        val before=calls
        repeat(10) { assertEquals(listOf(start),scan.observe(frame(start)).map { it.box }) }
        assertEquals(before,calls)
    }

    private fun withAnnotation(base: HarvestFrame,box: ScanBox): HarvestFrame {
        val pixels=base.rgb.copyOf()
        for(y in box.y until box.bottom) for(x in box.x until box.right)
            if(x==box.x || x==box.right-1 || y==box.y || y==box.bottom-1)
                pixels[y*width+x]=0xff19ef75.toInt()
        return HarvestFrame(width,height,pixels)
    }

    @Test fun visibleAnnotationsDoNotFlickerOrHideAnObjectThatActuallyDisappears() {
        var target: ScanBox?=start
        val scan=ScreenObjectScan({ _,boxes ->
            ScanBatch(boxes.size,boxes.filter { it==target }.map { ScanMatch(it,oven,.97) })
        })
        assertTrue(scan.observe(frame(target),annotationsVisible=true).isEmpty())
        assertEquals(listOf(start),scan.observe(frame(target),annotationsVisible=true).map { it.box })
        repeat(5) {
            assertEquals(listOf(start),scan.observe(withAnnotation(frame(target),start),
                annotationsVisible=true).map { it.box })
        }
        target=null
        assertTrue(scan.observe(withAnnotation(frame(null),start),annotationsVisible=true).isEmpty())
    }

    @Test fun smallMotionRetainsConfirmedLabelAtNewLocation() {
        var target=start
        val scan=ScreenObjectScan({ _,boxes ->
            ScanBatch(boxes.size,boxes.filter { it==target }.map { ScanMatch(it,oven,.97) })
        })
        scan.observe(frame(target))
        assertEquals(listOf(start),scan.observe(frame(target)).map { it.box })
        target=start.copy(x=start.x+4,y=start.y+4)
        assertEquals(listOf(target),scan.observe(frame(target)).map { it.box })
    }

    @Test fun completedCameraRestartsDiscoveryWhenTheViewMoves() {
        var seen=emptyList<ScanBox>()
        val scan=ScreenObjectScan({ _,boxes ->
            seen=boxes
            ScanBatch(boxes.size,emptyList())
        },8)
        repeat(150) { scan.observe(frame(start)) }
        assertEquals(0,scan.remaining)
        val next=HarvestFrame(width,height,IntArray(width*height) { i ->
            val n=(i*73+(i/width)*191) and 255
            0xff000000.toInt() or (n shl 16) or ((255-n) shl 8) or ((n*3) and 255)
        })
        scan.observe(next)
        assertEquals(8,scan.lastChecked)
        assertEquals(start,seen.first())
        assertTrue(scan.remaining>0)
    }

    @Test fun moreThanSixteenVisibleInstancesAreNotLostToInferenceBudget() {
        val w=480;val h=270
        val candidates=ScreenObjectScan.windows(w,h)
        val wanted=mutableListOf<ScanBox>()
        for(box in candidates.filter { it.w in 25..40 && it.h in 25..45 }) {
            if(wanted.none { it.overlaps(box) })wanted+=box
            if(wanted.size==20)break
        }
        assertEquals(20,wanted.size)
        val target=wanted.toSet()
        val image=HarvestFrame(w,h,IntArray(w*h){i ->
            val n=(i*73+(i/w)*191) and 255
            0xff000000.toInt() or (n shl 16) or ((255-n) shl 8) or ((n*3) and 255)
        })
        val scan=ScreenObjectScan({ _,boxes ->
            ScanBatch(boxes.size,boxes.filter { it in target }.map { ScanMatch(it,oven,.97) })
        },64)
        var seen=emptyList<ScanMatch>()
        repeat(250){ seen=scan.observe(image) }
        assertEquals(target,seen.map { it.box }.toSet())
    }
}
