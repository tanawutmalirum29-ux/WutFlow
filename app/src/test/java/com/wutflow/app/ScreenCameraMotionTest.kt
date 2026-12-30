package com.wutflow.app

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class ScreenCameraMotionTest {
    private val w=480
    private val h=270
    private val oven=Identity("machine.bakery","เตาอบ","Bakery","machine",Place.BAKERY)
    private fun scene(dx:Int=0,dy:Int=0):HarvestFrame {
        val colors=IntArray(160*90){i ->
            val n=((i*1103515245+12345) xor (i*7919)) ushr 8
            n and 0xffffff
        }
        return HarvestFrame(w,h,IntArray(w*h) { i ->
            val x=i%w-dx;val y=i/w-dy
            if(x in 0 until w && y in 0 until h) colors[(y/3)*160+x/3] else 0x34b025
        })
    }
    @Test fun coherentPanFromManyPointsAndNoPanForFlatFrame() {
        val p=ScreenCameraMotion.estimate(scene(),scene(45,-27),null)
        assertNotNull(p)
        assertTrue(abs(p!!.dx-45)<=3)
        assertTrue(abs(p.dy+27)<=3)
        assertNull(ScreenCameraMotion.estimate(scene(),scene(),null))
        val flat=HarvestFrame(w,h,IntArray(w*h){0x34b025})
        assertNull(ScreenCameraMotion.estimate(scene(),flat,null))
    }
    @Test fun confirmedBoxesMoveBeforeModelAndStayOffscreenWhenGone() {
        val target=ScanBox(150,100,96,85,ScanHint.BAKERY)
        var teach=true
        val scanner=ScreenObjectScan({ _,boxes ->
            ScanBatch(boxes.size,boxes.filter { it==target && teach }.map { ScanMatch(it,oven,.98) })
        },propose={listOf(target)})
        scanner.observe(scene())
        assertEquals(1,scanner.observe(scene()).size)
        teach=false
        var immediate=emptyList<ScanMatch>()
        val moved=scanner.observe(scene(45,-27),onTracked={ immediate=it })
        assertEquals(1,immediate.size)
        assertTrue(abs(immediate.first().box.x-(target.x+45))<=4)
        assertTrue(abs(immediate.first().box.y-(target.y-27))<=4)
        assertEquals(1,moved.size)
        val flat=HarvestFrame(w,h,IntArray(w*h){0x34b025})
        assertTrue(scanner.observe(flat).isEmpty())
    }

    @Test fun confirmationReducesDiscoveryOnlyWhileIndependentAnchorsRemainStable() {
        val bakery = ScanBox(60, 50, 60, 60, ScanHint.BAKERY)
        val silo = ScanBox(300, 110, 60, 60, ScanHint.SILO)
        val template = FarmLayoutTemplate("1.7.6", listOf(
            LayoutPoint("bakery", oven.id, "Bakery", 0.0, 0.0, 1.0, 1.0),
            LayoutPoint("silo", "building.silo", "Silo", 4.0, 1.0, 1.0, 1.0)
        ))
        val marks = mapOf(bakery to oven, silo to Identity("building.silo","ยุ้งฉาง","Silo","building",Place.SILO))
        val scan = ScreenObjectScan({ _, boxes ->
            ScanBatch(boxes.size, boxes.mapNotNull { box -> marks[box]?.let { ScanMatch(box, it, .98) } })
        }, propose = { marks.keys.toList() }, template = { template })
        val frame = scene()
        assertTrue(scan.observe(frame, confirming = true).isEmpty())
        assertEquals(64, scan.lastChecked)
        assertEquals(2, scan.observe(frame).size)
        assertEquals(64, scan.lastChecked)
        assertEquals(true, scan.registration?.stable)
        val pending = scan.remaining
        assertEquals(2, scan.observe(frame, confirming = true).size)
        assertEquals(12, scan.lastChecked)
        assertTrue(scan.remaining in 1 until pending)
        val changed = scene()
        for (y in 0 until h/6) for (x in 0 until w/10) changed.rgb[y*w+x] = 0x00ff00
        scan.observe(changed, confirming = true)
        assertEquals(64, scan.lastChecked)
        scan.observe(changed, ScanBox(0,0,25,25), confirming = true)
        assertEquals(64, scan.lastChecked)
        scan.observe(changed)
        assertEquals(64, scan.lastChecked)
        scan.resetCamera()
        assertTrue(scan.observe(changed, confirming = true).isEmpty())
        assertEquals(64, scan.lastChecked)

        scan.resetCamera()
        assertTrue(scan.observe(frame,navigating=true).isEmpty())
        assertEquals(64,scan.lastChecked)
        assertEquals(2,scan.observe(frame,navigating=true).size)
        assertEquals(2,scan.lastChecked)
        val queued=scan.remaining
        assertTrue(queued>0)
        assertEquals(2,scan.observe(frame,confirming=true,navigating=true).size)
        assertEquals(0,scan.lastChecked)
        assertEquals(queued,scan.remaining)
        scan.observe(changed,confirming=true,navigating=true)
        assertEquals(64,scan.lastChecked)
        scan.observe(changed,ScanBox(0,0,25,25),confirming=true,navigating=true)
        assertEquals(64,scan.lastChecked)
    }
    @Test fun fullOvenAndLearnedFragmentsDoNotBecomeThreeMachines() {
        val whole=ScanBox(180,75,110,100,ScanHint.BAKERY)
        val left=ScanBox(165,78,65,93)
        val right=ScanBox(220,83,76,84)
        val target=setOf(whole,left,right)
        val scan=ScreenObjectScan({ _,boxes ->
            ScanBatch(boxes.size,boxes.filter { it in target }.map { ScanMatch(it,oven,.98) })
        },propose={listOf(left,right,whole)})
        scan.observe(scene())
        val result=scan.observe(scene())
        assertEquals(1,result.size)
        assertEquals(whole,result.single().box)
    }
    @Test fun repeatedFurrowsUseMeasuredDisplacementEvenWhenDragDistanceIsScaled(){
        val w=1024;val h=576
        fun furrows(dx:Int,dy:Int)=HarvestFrame(w,h,IntArray(w*h){i->
            val x=i%w-dx;val y=i/w-dy
            val row=Math.floorDiv(x+2*y,87)+21*Math.floorDiv(x-2*y,87)
            val color=((row*1103515245+12345) ushr 8) and 0xBFBFBF
            if((x-2*y+10000)%14<7)color else color+0x303030
        })
        val original=furrows(0,0)
        val drag=OverlayPoint(-58,91)
        val forward=ScreenCameraMotion.estimate(original,furrows(-49,76),null,drag)
        assertNotNull(forward)
        assertTrue(abs(forward!!.dx+49)<=2 && abs(forward.dy-76)<=2)
        val reverse=ScreenCameraMotion.estimate(original,furrows(49,-76),null,drag)
        assertNotNull(reverse)
        assertFalse(WheatSearch.aligned(drag,reverse!!))
        assertNull(ScreenCameraMotion.estimate(original,original,null,drag))
    }
}
