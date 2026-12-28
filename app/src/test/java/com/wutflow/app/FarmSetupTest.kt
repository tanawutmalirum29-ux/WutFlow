package com.wutflow.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FarmSetupTest {
    private val view = LivePlotViewport(1280,720,0,0,1280,720)

    private fun setup(screen: LivePlotViewport = view): FarmPlan {
        val flow=FarmSetup(screen)
        repeat(4) {
            val q = screen.clamp(flow.outline())
            assertTrue("Step ${flow.step}",flow.advance(q))
        }
        assertEquals(FarmSetup.Step.REVIEW,flow.step)
        return requireNotNull(flow.plan)
    }

    @Test fun wizardSupportsInsetsSmallScreensBackAndManualCounts() {
        for (v in listOf(view,LivePlotViewport(2340,1080,40,24,2150,1000),
            LivePlotViewport(854,480,0,0,800,440),LivePlotViewport(1280,720,0,36,1208,684))) {
            val plan=setup(v)
            assertNull(plan.board)
            assertEquals(7,plan.field.rows)
            assertEquals(7,plan.field.columns)
            assertEquals(49,plan.wheatCells.size)
            assertEquals(2,plan.references.size)
            assertTrue(plan.places.isEmpty())
            assertFalse(plan.restorable)
            assertTrue(plan.field.outer.corners.all(plan.game::contains))
        }
        val flow=FarmSetup(view)
        repeat(3) { assertTrue(flow.advance(flow.outline())) }
        val q=flow.outline()
        flow.adjust(q,1,0)
        assertEquals(8 to 7,flow.counts(q))
        flow.autoCount()
        assertTrue(flow.advance(q))
        flow.back()
        assertEquals(FarmSetup.Step.FIELD,flow.step)
        assertEquals(q,flow.outline())
        flow.back()
        assertEquals(FarmSetup.Step.TILE,flow.step)
    }

    @Test fun largeFieldRefinesAnOffCentreSeedAndRejectsBadCountsOrImpossibleShapes() {
        val base=setup()
        val marks=requireNotNull(base.alignment)
        val offCentre=base.field.cell(2,-2)
        val sample=marks.copy(tile=CalibrationGeometry.translate(offCentre,1000,-500))
        val plan=requireNotNull(FarmSetup.fit(sample,7,7,view))
        assertEquals(FarmCell(0,0),plan.cellAt(FieldGrid(offCentre).at(0.0,0.0),FarmPose()))
        assertEquals(-5,plan.field.left)
        assertEquals(-1,plan.field.top)
        assertEquals(7,plan.field.columns)
        assertEquals(7,plan.field.rows)
        assertNull(FarmSetup.fit(marks,2,11,view))
        assertNull(FarmSetup.fit(marks,20,20,view))
        assertNull(FarmSetup.fit(marks.copy(fence=marks.field),7,7,view))
        assertNull(FarmSetup.fit(marks.copy(tile=base.field.cell(4,-2)),7,7,view))
        assertFalse(FarmSetup.diamond(CalibrationQuad(marks.fence.corners.reversed())))
        assertNull(GameBounds.from(marks.fence))
    }

    @Test fun learnedEdgesRoundTripWithoutOwningOrDoubleCountingCells() {
        val base=setup()
        fun anchor(): VisualAnchor {
            val features=List(48) { Feature(127+it,100+it,IntArray(25) { it+5 }) }
            val dense=Scene(640,360,features)
            return VisualAnchor(FarmPose(),dense,dense,features.indices.toSet())
        }
        val marks=requireNotNull(base.alignment).copy(fenceEdges=anchor(),fieldEdges=anchor())
        val learned=base.copy(alignment=marks)
        val saved=requireNotNull(FarmPlan.decode(learned.encode()))
        assertEquals(learned.mapId,saved.mapId)
        assertTrue(saved.restorable)
        assertEquals(marks.field,saved.alignment!!.field)
        assertEquals(marks.fenceEdges!!.key,saved.alignment!!.fenceEdges!!.key)
        assertEquals(marks.fieldEdges!!.key,saved.alignment!!.fieldEdges!!.key)
        assertEquals(2,saved.cameraLandmarks.size)
        val (at,obj)=saved.references.first()
        val withPen=saved.put(at,obj.copy(anchor=anchor()))!!
        assertEquals(2,withPen.cameraLandmarks.size)
        val far=FarmCell(-30,5)
        val updated=withPen.put(far,FarmObject(Place.BARN,2,3,anchor()))!!
        assertEquals(3,updated.cameraLandmarks.size)
        assertEquals(far,updated.owner(FarmCell(-29,6)))
        val tile=FarmCell(0,0)
        assertTrue(tile in saved.wheatCells)
        assertFalse(tile in saved.mark(tile,Place.ROAD)!!.wheatCells)
        val legacy=JSONObject(learned.encode()).apply { remove("alignment") }
        assertEquals(GameBounds.FULL,FarmPlan.decode(legacy.toString())!!.game)
        val bad=JSONObject(learned.encode()).apply { getJSONObject("alignment").put("fenceEdges","!broken!") }
        assertNull(FarmPlan.decode(bad.toString()))
    }

    @Test fun gameAreaClipsWindowsAndReferencePhotosAndLimitsPaintSelection() {
        val bounds=GameBounds(100000,120000,840000,920000)
        val crop=bounds.pixels(1000,500)
        assertEquals(CropRegion(100,60,740,400),crop)
        val mask=requireNotNull(bounds.mask(1000,500,FrameMask(410,150,450,200)))
        assertTrue(mask.contains(5,30))
        assertTrue(mask.contains(103,83))
        assertTrue(mask.contains(420,178))
        assertFalse(mask.contains(300,260))
        val plan=setup(LivePlotViewport(1280,720,120,20,1110,660))
        val region=plan.game.pixels(640,360)
        val item=FarmObject(Place.MACHINE)
        val geometry=AnchorGeometry.from(plan,FarmCell(0,0),FarmPose(),640,360,item)!!
        assertTrue(geometry.context.y>=region.y)
        assertNull(AnchorGeometry.from(plan,FarmCell(0,0),FarmPose(.45,0.0),640,360,item))
        val points=FarmSelection.rectangle(FarmCell(2,-3),FarmCell(-2,1))
        assertEquals(25,points.size)
        assertEquals(points,FarmObject.group(points)!!.let { it.second.cells(it.first).toSet() })
        assertTrue(FarmSelection.rectangle(FarmCell(-101,0),FarmCell(100,200)).isEmpty())
        assertTrue(FarmSelection.rectangle(null,FarmCell(1,1)).isEmpty())
    }

    @Test fun typingDiscardsInFlightFramesUntilKeyboardHasClosed() {
        val pause = NameEditPause()
        assertFalse(pause.paused(100))
        pause.set(true,200)
        assertTrue(pause.paused(190))
        assertTrue(pause.paused(50_000))
        pause.set(false,50_010)
        pause.set(false,50_250)
        assertTrue(pause.paused(190))
        assertTrue(pause.paused(50_459))
        assertFalse(pause.paused(50_460))
    }

    @Test fun homeDirectionsUseCurrentCameraAndRefuseMissingOrMovingFrames() {
        val plan=setup()
        fun guide(pose: FarmPose?,stable: Boolean=true)=ReturnGuide.measure(plan,
            FarmReading(pose,null,null,stable,20,false,anchors=2),1280,720)
        assertEquals("?",guide(null).symbol)
        assertEquals("?",guide(FarmPose(),false).symbol)
        assertEquals("✓",guide(FarmPose()).symbol)
        assertEquals("−",guide(FarmPose(-.05,-.05,1.1)).symbol)
        assertEquals("+",guide(FarmPose(.08,.08,.84)).symbol)
        assertEquals(ReturnGuide("←↓",-128,72),guide(FarmPose(.1,-.1)))
        assertEquals("→",guide(FarmPose(-.14,0.0)).symbol)
    }
}
