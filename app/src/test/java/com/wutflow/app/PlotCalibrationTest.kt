package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class PlotCalibrationTest {
    private val quad=CalibrationQuad(listOf(CalibrationPoint(200_000,200_000),CalibrationPoint(800_000,300_000),
        CalibrationPoint(700_000,800_000),CalibrationPoint(100_000,600_000)))
    private val group=CalibrationGroup("g-1","Field",quad,rows=3,columns=4)
    private val view=CalibrationViewport("v-1","Zoom A","1234-abc.png",1604,720,"manual zoom A",listOf(group))
    @Test fun convexIsometricQuadAndCornerHit(){
        assertTrue(CalibrationGeometry.valid(quad))
        assertTrue(CalibrationGeometry.contains(quad,CalibrationPoint(450_000,500_000)))
        assertTrue(CalibrationGeometry.contains(quad,quad.corners[0]))
        assertFalse(CalibrationGeometry.contains(quad,CalibrationPoint(10_000,10_000)))
    }
    @Test fun rejectsCrossedDegenerateAndOffFrameCorners(){
        val p=quad.corners
        assertFalse(CalibrationGeometry.valid(CalibrationQuad(listOf(p[0],p[2],p[1],p[3]))))
        assertFalse(CalibrationGeometry.valid(CalibrationQuad(List(4){p[0]})))
        assertFalse(CalibrationGeometry.valid(CalibrationQuad(p.dropLast(1)+CalibrationPoint(-1,0))))
        assertEquals(quad,CalibrationGeometry.corner(quad,0,p[2]))
    }
    @Test fun cornerMovedIndependentlyAndBodyClamped(){
        val moved=CalibrationGeometry.corner(quad,0,CalibrationPoint(220_000,220_000))
        assertNotEquals(quad,moved);assertEquals(quad.corners.drop(1),moved.corners.drop(1))
        val translated=CalibrationGeometry.translate(quad,1_000_000,-1_000_000)
        assertTrue(CalibrationGeometry.valid(translated))
        assertEquals(1_000_000,translated.corners.maxOf{it.x})
        assertEquals(0,translated.corners.minOf{it.y})
    }
    @Test fun serpentineRowsAndColumnsStayInsideSkewedQuad(){
        for(axis in CalibrationAxis.entries)for(corner in 0..3){
            val path=CalibrationGeometry.serpentine(group.copy(axis=axis,startCorner=corner))
            assertEquals(12,path.size);assertEquals(path.size,path.map{it.point}.distinct().size)
            assertTrue(path.all{CalibrationGeometry.contains(quad,it.point)})
            assertEquals(0,path.first().elapsedMs)
            assertEquals(11*120,path.last().elapsedMs)
        }
        assertNotEquals(CalibrationGeometry.serpentine(group),CalibrationGeometry.serpentine(group.copy(startCorner=1)))
    }
    @Test fun firstPlotPreservedAndSpacingOneCell(){
        val first=CalibrationPoint(240_000,280_000)
        assertTrue(CalibrationGeometry.contains(quad,first))
        val path=CalibrationGeometry.serpentine(group.copy(firstPlot=first,rows=1,columns=1))
        assertEquals(first,path.first().point)
        assertEquals(2,path.size)
        assertEquals(1,CalibrationGeometry.serpentine(group.copy(rows=1,columns=1)).size)
    }
    @Test fun manualPathCanIncludeCropChoiceOutsideQuadButMustCrossPlot(){
        val good=group.copy(pathKind=CalibrationPathKind.MANUAL,
            firstPlot=CalibrationPoint(300_000,400_000),cropChoice=CalibrationPoint(10_000,10_000),
            path=listOf(CalibrationSample(CalibrationPoint(10_000,10_000),0),CalibrationSample(CalibrationPoint(300_000,400_000),650)))
        val book=CalibrationBook(listOf(view.copy(groups=listOf(good))))
        assertTrue(CalibrationValidation.check(book));assertEquals(book,CalibrationJson.decode(CalibrationJson.encode(book)))
        val wrong=good.copy(path=listOf(CalibrationSample(CalibrationPoint(0,0),0),CalibrationSample(CalibrationPoint(1,1),100)))
        assertFalse(CalibrationValidation.check(CalibrationBook(listOf(view.copy(groups=listOf(wrong))))))
    }
    @Test fun viewportKeepsExactDimensionsOrderAndUnboundLive(){
        val second=CalibrationViewport("v-2","Live",null,720,1604,"portrait",emptyList())
        val path=CalibrationGeometry.serpentine(group)
        val stored=view.copy(groups=listOf(group.copy(pathKind=CalibrationPathKind.SERPENTINE,path=path)))
        val book=CalibrationBook(listOf(stored,second))
        val json=CalibrationJson.encode(book);assertEquals(book,CalibrationJson.decode(json))
        assertEquals(listOf("v-1","v-2"),CalibrationJson.decode(json)!!.viewports.map{it.id})
        assertEquals(1604,CalibrationJson.decode(json)!!.viewports.first().width)
        assertNull(CalibrationJson.decode(json)!!.viewports[1].referenceId)
    }
    @Test fun rejectsUnsafeReferenceAndLimits(){
        assertFalse(CalibrationValidation.check(CalibrationBook(listOf(view.copy(referenceId="../private.png")))))
        assertFalse(CalibrationValidation.check(CalibrationBook(listOf(view.copy(width=0)))))
        assertFalse(CalibrationValidation.check(CalibrationBook(List(13){view.copy(id="v-$it",groups=emptyList())})))
        assertFalse(CalibrationValidation.check(CalibrationBook(listOf(view.copy(groups=listOf(group.copy(rows=20,columns=20)))))))
        assertFalse(CalibrationValidation.check(CalibrationBook(listOf(view.copy(groups=listOf(group.copy(firstPlot=CalibrationPoint(0,0))))))))
    }
    @Test fun malformedJsonAndVersionRejected(){
        val json=CalibrationJson.encode(CalibrationBook(listOf(view)))
        assertNull(CalibrationJson.decode(json+"garbage"))
        assertNull(CalibrationJson.decode(json.replace("\"version\":1","\"version\":9")))
        assertNull(CalibrationJson.decode("[".repeat(100)+"]".repeat(100)))
        assertNull(CalibrationJson.decode(" ".repeat(CalibrationValidation.MAX_FILE_BYTES+1)))
    }
    @Test fun pathTimingAndCrossingLimitsValidated(){
        val good=CalibrationGeometry.serpentine(group)
        val reversed=group.copy(pathKind=CalibrationPathKind.SERPENTINE,path=good.reversed())
        assertFalse(CalibrationValidation.check(CalibrationBook(listOf(view.copy(groups=listOf(reversed))))))
        val outside=group.copy(pathKind=CalibrationPathKind.SERPENTINE,
            path=listOf(CalibrationSample(CalibrationPoint(10,10),0)))
        assertFalse(CalibrationValidation.check(CalibrationBook(listOf(view.copy(groups=listOf(outside))))))
    }
}
