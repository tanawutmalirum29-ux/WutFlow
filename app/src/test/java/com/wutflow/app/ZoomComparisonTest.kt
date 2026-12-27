package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class ZoomComparisonTest {
    private val first = CropRegion(100,80,160,80)
    private val larger = CropRegion(125,100,200,100)
    private val scene = Motion(FarmPose(scale=1.25),15,0.0)
    private fun check(second: CropRegion, motion: Motion? = scene) =
        ZoomComparison.compare(first,second,640,360,motion)

    @Test fun distinguishesManualEstimateFromSceneAgreement() {
        val result = check(larger)
        assertEquals(ZoomComparison.Reason.MATCH,result.reason)
        assertEquals(1.25,requireNotNull(result.ratio),.0001)
        assertEquals(15,result.votes)
        assertEquals(ZoomComparison.Reason.MANUAL,check(larger,null).reason)
        assertEquals(1.0,requireNotNull(check(first,null).ratio),.0001)
    }

    @Test fun rejectsDifferentIdenticalPensScaleConflictAndStretchedBoxes() {
        assertNull(check(larger.copy(x=320)).ratio)
        assertNull(check(first).ratio)
        assertNull(check(larger.copy(width=110)).ratio)
        assertNull(check(larger.copy(height=12)).ratio)
        assertNull(check(CropRegion(1,1,560,280),null).ratio)
    }

    @Test fun accountsForPanAsWellAsZoom() {
        val moved = scene.copy(pose=FarmPose(x=.1,y= -.05,scale=.75))
        assertEquals(.75,requireNotNull(check(CropRegion(139,42,120,60),moved).ratio),.0001)
    }
}
