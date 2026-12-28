package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class TeachingSelectionTest {
    @Test fun reversedDrawingSelectsAnAdjustableRegionAndMovesOnlyFromInside() {
        val s = TeachingSelection()
        s.begin(195,120,20)
        s.move(95,40,200,180)
        assertTrue(s.finish(12))
        assertEquals(CropRegion(95,40,100,80),s.box)
        assertEquals(TeachingTool.ADJUST,s.tool)
        s.begin(20,60,20)
        s.move(130,90,200,180)
        assertFalse(s.finish(12))
        s.begin(150,80,20)
        s.move(0,200,200,180)
        assertTrue(s.finish(12))
        assertEquals(CropRegion(0,100,100,80),s.box)
        s.undo()
        assertEquals(CropRegion(95,40,100,80),s.box)
    }

    @Test fun eachCornerResizesAwayFromItsOppositeAndRespectsBounds() {
        for (x in listOf(50,150)) for (y in listOf(50,150)) {
            val s = TeachingSelection()
            s.select(CropRegion(50,50,100,100))
            s.begin(x,y,18)
            s.move(if (x==50) -11 else 220,if (y==50) -1 else 250,200,200)
            assertTrue(s.finish(12))
            assertEquals(CropRegion(if (x==50) 0 else 50,if (y==50) 0 else 50,150,150),s.box)
        }
    }

    @Test fun cancellationAndTinyBoxesNeverReplaceAnExistingSelection() {
        val s = TeachingSelection()
        val original = CropRegion(10,10,50,50)
        s.select(original)
        s.choose(TeachingTool.DRAW)
        s.begin(85,90,20)
        s.move(12,80,100,100)
        assertFalse(s.finish(12))
        assertEquals(original,s.box)
        s.begin(5,0,20)
        s.move(80,130,100,100)
        s.cancel()
        assertEquals(original,s.box)
        s.select(null)
        s.undo()
        assertEquals(original,s.box)
    }

    @Test fun panClearsUndoAndCannotLeaveStaleCoordinatesAfterMovingGame() {
        val s = TeachingSelection()
        s.select(CropRegion(10,10,50,50))
        s.select(CropRegion(15,15,60,50))
        assertTrue(s.canUndo)
        s.choose(TeachingTool.PAN)
        s.begin(20,20,10)
        s.move(100,100,100,100)
        assertFalse(s.finish(12))
        s.undo()
        assertNull(s.box)
        assertTrue(s.panning)
        s.choose(TeachingTool.ADJUST)
        assertEquals(TeachingTool.DRAW,s.tool)
        assertFalse(s.panning)
    }

    @Test fun cropAccountsForInsetsAndScalesDetectedObjectsIntoTheOverlay() {
        val v = TeachingViewport(CropRegion(40,50,1200,600),1280,720,1024,576)
        assertEquals(CropRegion(32,40,960,480),v.source(null))
        val selected = CropRegion(100,50,150,200)
        assertEquals(CropRegion(112,80,120,160),v.source(selected))
        assertEquals(selected,v.fromScan(ScanBox(80,40,120,160)))
    }

    @Test fun rejectTinyOutOfBoundsAndFullScreenTrainingSamples() {
        val v = TeachingViewport(CropRegion(0,30,500,900),500,1000,250,500)
        for (b in listOf(CropRegion(100,100,15,100),CropRegion(450,50,60,100),
            CropRegion(0,0,500,898),CropRegion(-1,0,100,100))) {
            assertTrue(runCatching { v.source(b) }.isFailure)
        }
    }

    @Test fun liveTeachingExcludesAConcurrentScreenshotUntilClosed() {
        val lease = CaptureLease()
        val token = requireNotNull(lease.reserve(CaptureMode.TEACH))
        assertEquals(CaptureMode.TEACH,lease.claimMode(token))
        assertNull(lease.reserve(CaptureMode.NORMAL))
        assertNull(lease.reserve(CaptureMode.HARVEST))
        assertTrue(lease.releaseActive(token))
        assertNotNull(lease.reserve(CaptureMode.NORMAL))
    }
}
