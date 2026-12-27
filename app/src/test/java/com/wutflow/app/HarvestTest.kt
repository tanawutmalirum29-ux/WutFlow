package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class HarvestTest {
    private val center = OverlayPoint(300,180)
    private val wheat = WheatPatch(center,500,listOf(OverlayPoint(220,170),OverlayPoint(330,180)),null)
    private val selected = wheat.copy(sickle = OverlayPoint(183,119))

    @Test fun selectThenConfirmAndSweepFromTheSickle() {
        val cycle = HarvestCycle(false)
        assertEquals(HarvestCycle.Step.Scan,cycle.inspect(null,360))
        assertEquals(HarvestCycle.Step.Confirm,cycle.inspect(wheat,360))
        assertEquals(HarvestCycle.Step.Touch(listOf(center)),cycle.inspect(wheat,360))
        assertEquals(HarvestCycle.Step.Confirm,cycle.inspect(selected,360))
        val drag = cycle.inspect(selected,360) as HarvestCycle.Step.Touch
        assertEquals(selected.sickle,drag.points.first())
        assertEquals(wheat.sweep,drag.points.drop(2))
        assertEquals(HarvestCycle.Step.Stop("done"),cycle.inspect(null,360))
        assertEquals(HarvestCycle.Step.Stop("done"),cycle.inspect(wheat,360))
    }

    @Test fun toolNotFoundDoesNotRepeatedlyTap() {
        val cycle = HarvestCycle(true)
        cycle.inspect(wheat,360)
        cycle.inspect(wheat,360)
        repeat(2) { assertEquals(HarvestCycle.Step.Confirm,cycle.inspect(wheat,360)) }
        assertEquals(HarvestCycle.Step.Stop("tool"),cycle.inspect(wheat,360))
    }

    @Test fun movingFieldAndStalledDragStop() {
        val cycle = HarvestCycle(true)
        cycle.inspect(wheat,360)
        cycle.inspect(wheat,360)
        assertEquals(HarvestCycle.Step.Stop("moved"),cycle.inspect(selected.copy(center=OverlayPoint(490,200)),360))
        val ready = HarvestCycle(true)
        ready.inspect(selected,360)
        assertTrue(ready.inspect(selected,360) is HarvestCycle.Step.Touch)
        repeat(2) { ready.inspect(selected,360) }
        assertEquals(HarvestCycle.Step.Stop("unchanged"),ready.inspect(selected,360))
    }

    @Test fun alreadySelectedAndContinuous() {
        val cycle = HarvestCycle(true)
        cycle.inspect(selected,360)
        val line = cycle.inspect(selected,360) as HarvestCycle.Step.Touch
        assertEquals(selected.sickle,line.points.first())
        assertEquals(HarvestCycle.Step.Scan,cycle.inspect(null,360))
        assertEquals(HarvestCycle.Step.Confirm,cycle.inspect(wheat,360))
    }

    @Test fun flatSoilSingleIconAndOutOfBoundsRejected() {
        val data = IntArray(640*360) { 0xAD5322 }
        fun inspect() = HarvestVision.inspect(HarvestFrame(640,360,data),HarvestArea.screen)
        assertNull(inspect())
        for (x in 220..244) for (y in 160..190) data[y*640+x] = if (x%2==0) 0xFFDE28 else 0xF7B928
        assertNull(inspect())
        data.fill(0xFFD520)
        assertNull(inspect())
        data.fill(0xAD5322)
        for (x in 5..68) for (y in 50..190) data[y*640+x] = if (x%2==0) 0xFFDE28 else 0xF7B928
        assertNull(inspect())
    }

    @Test fun texturedFieldAndToolAreIndependentSignals() {
        val data = IntArray(640*360) { 0xAD5322 }
        for (x in 270..430) for (y in 152..234) data[y*640+x] = if (x%2==0) 0xFFDE28 else 0xF7B928
        val frame = HarvestFrame(640,360,data)
        val patch = HarvestVision.inspect(frame,HarvestArea.screen)!!
        assertNull(patch.sickle)
        assertTrue(patch.sweep.all { it.x in 270..430 && it.y in 152..234 })
        // Sample an arc and arrow independently of the matcher lookup coordinates.
        for (x in -25..25) for (y in -25..25) {
            val d = x*x+y*y
            if (d in 195..395 && (y < -10 || (x < -10 && y < 7))) data[(157+y)*640+239+x]=0xDFE4F1
            if (x in -4..21 && y-x in 3..16 && y>=8) data[(157+y)*640+239+x]=0xFFDA7A
        }
        assertNotNull(HarvestVision.inspect(frame,HarvestArea.screen)!!.sickle)
    }

    @Test fun measuredRedfingerPlotScalesAndSkipsEmptyNeighbors() {
        assertTrue(CalibrationGeometry.valid(WheatGrid.tile))
        assertEquals(OverlayPoint(490,526),WheatGrid.point(1280,720,0,0))
        assertEquals(OverlayPoint(245,263),WheatGrid.point(640,360,0,0))
        assertEquals(OverlayPoint(572,575),WheatGrid.point(1280,720,1,0))
        assertEquals(OverlayPoint(412,567),WheatGrid.point(1280,720,0,1))
        assertTrue(WheatGrid.route(1280,720) { _,_ -> false }.isEmpty())
        assertTrue(WheatGrid.route(1280,574) { _,_ -> true }.isEmpty())
        val tiles = WheatGrid.route(1280,720) { x,y -> x in 467..513 && y in 510..542 }
        assertEquals(listOf(OverlayPoint(490,526)),tiles)
    }

    @Test fun gridChecksVisibleWheatInsteadOfBlindlyUsingAnchor() {
        val pixels = IntArray(640*360) { 0xAD5322 }
        for (x in 315..384) for (y in 193..248) pixels[y*640+x] = if (x%2==0) 0xFFDE28 else 0xF7B928
        val patch = HarvestVision.inspect(HarvestFrame(640,360,pixels),HarvestArea.redfinger)!!
        assertFalse(patch.sweep.contains(OverlayPoint(245,263)))
        assertTrue(patch.sweep.all { it.x in 315..384 && it.y in 193..248 })
    }
}
