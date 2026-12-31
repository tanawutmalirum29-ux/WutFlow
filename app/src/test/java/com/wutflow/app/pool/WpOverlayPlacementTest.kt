package com.wutflow.app.pool

import com.wutflow.app.OverlayBounds
import com.wutflow.app.OverlayPoint
import com.wutflow.app.OverlayPosition
import org.junit.Assert.*
import org.junit.Test

class WpOverlayPlacementTest {
    @Test fun actualReferenceLandscapeStartsOnBothTopEdges() {
        // Reference viewport 1820x1024, W group 555x136, monitor 620x120.
        for((w,h) in listOf(1820 to 1024,1280 to 720,960 to 540)) {
            val shotW=(w*.305).toInt();val shotH=(h*.133).toInt()
            val stripW=(w*.341).toInt();val stripH=(h*.117).toInt()
            val shot=OverlayBounds(w,h,shotW,shotH)
            val strip=OverlayBounds(w,h,stripW,stripH)
            val left=shot.project(WpOverlayPlacement.shotStart)
            val right=strip.project(WpOverlayPlacement.monitorStart)
            assertEquals(OverlayPoint(0,0),left)
            assertEquals(OverlayPoint(w-stripW,0),right)
            assertEquals(left,WpOverlayPlacement.avoid(shot,shotW,shotH,left,
                listOf(WpOverlayPlacement.Box(right.x,0,w,stripH)),3))
        }
    }
    @Test fun oldMiddleOverlapMovesHorizontallyBeforeDroppingOntoTable() {
        val b=OverlayBounds(1820,1024,555,136)
        val bar=WpOverlayPlacement.Box(510,0,1130,120)
        val start=OverlayPoint(300,0)
        val p=WpOverlayPlacement.avoid(b,555,136,start,listOf(bar),8)
        assertEquals(0,p.y)
        assertFalse(WpOverlayPlacement.Box(p.x,0,p.x+555,136).intersects(bar))
    }
    @Test fun freeManualDragStaysWherePlacedAndNewAnchorIsStillLeft() {
        val b=OverlayBounds(1280,720,390,96)
        val custom=b.project(OverlayPosition(.5f,.4f))
        val bar=WpOverlayPlacement.Box(840,0,1280,85)
        assertEquals(custom,WpOverlayPlacement.avoid(b,390,96,custom,listOf(bar),3))
        assertEquals(OverlayPoint(0,0),b.project(WpOverlayPlacement.shotStart))
    }
    @Test fun narrowPortraitUsesSecondRowOnlyIfNoSideCanFit() {
        val b=OverlayBounds(320,640,195,48)
        val strip=WpOverlayPlacement.Box(120,0,320,42)
        val p=WpOverlayPlacement.avoid(b,195,48,OverlayPoint(0,0),listOf(strip),3)
        assertTrue(p.y>=42)
        assertFalse(WpOverlayPlacement.Box(p.x,p.y,p.x+195,p.y+48).intersects(strip))
    }
    @Test fun manualSoloAvoidsBothStopAndMonitorWithoutOverlap() {
        val b=OverlayBounds(1280,720,100,100)
        val stop=WpOverlayPlacement.Box(0,0,100,100)
        val strip=WpOverlayPlacement.Box(860,0,1280,100)
        val p=WpOverlayPlacement.avoid(b,100,100,OverlayPoint(0,0),listOf(stop,strip),4)
        val box=WpOverlayPlacement.Box(p.x,p.y,p.x+100,p.y+100)
        assertEquals(0,p.y)
        assertFalse(box.intersects(stop));assertFalse(box.intersects(strip))
    }
}
