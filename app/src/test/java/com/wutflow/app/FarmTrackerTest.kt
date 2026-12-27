package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

class FarmTrackerTest {
    private val w = 640
    private val h = 360
    private val view = LivePlotViewport(1280,720,0,0,1280,720)
    private val grid = FieldGrid.begin(WheatGrid.tile,view)!!
    private val farm = FarmPlan(grid,16.0/9)
    private val area = LivePlotMeasurement(view,grid.outer,grid.rows,grid.columns).area()

    // Static, non-periodic landscape. A constant HUD remains still while the ground moves.
    private val ground = IntArray(1600*800) { 0x82AE40 }.also { data ->
        val rng = Random(289)
        repeat(2400) {
            val left = rng.nextInt(1570)
            val top = rng.nextInt(770)
            val width = rng.nextInt(4,26)
            val height = rng.nextInt(4,26)
            val color = rng.nextInt(0xFFFFFF)
            for (y in top until top+height) for (x in left until left+width) data[y*1600+x] = color
        }
    }
    private fun scene(dx: Int = 0, dy: Int = 0, scale: Double = 1.0): HarvestFrame {
        val pixels = IntArray(w*h) { i ->
            val x = i%w
            val y = i/w
            if (x < 70 || y < 40 || x > 570 || y > 320) 0xFBD43C
            else ground[(200+((y-dy)/scale).roundToInt())*1600+600+((x-dx)/scale).roundToInt()]
        }
        return HarvestFrame(w,h,pixels)
    }

    // Measure only the painted frame. Fixture follows the user-supplied board's 144×197 at 720p.
    private fun board(frame: HarvestFrame, left: Int = 248, top: Int = 103, width: Int = 72) {
        val height = (width*.89).roundToInt()
        val rail = (width*.065).roundToInt()
        for (x in 0 until width) for (row in 0 until height) {
            val y = top+((width-1-x)*.49).roundToInt()+row
            val color = when {
                x < rail || x >= width-rail || row < rail || row >= height-rail -> 0xEAA616
                (x*5/width)%2 == 1 && row*3/height == 1 -> 0xE8D7C3
                else -> 0xB37951
            }
            frame.rgb[y*w+x+left] = color
        }
    }

    @Test fun gridProjectionIsInvertibleIncludingOffscreenMarksAndReversedRows() {
        val pose = FarmPose(.64,-.27,1.15)
        val center = grid.at(-7.0,6.0)
        val id = FarmCell(-7,6)
        assertEquals(id,farm.cellAt(pose.project(center),pose))
        assertEquals(5,farm.index(FarmCell(grid.left,grid.top+1)))
        assertEquals(3,farm.index(FarmCell(grid.right,grid.top+1)))
        assertNull(farm.index(id))
        assertNull(pose.area(area))
        assertFalse(CalibrationGeometry.pointValid(pose.project(grid.outer).corners[1]))
        val back = pose.then(pose.inverse())
        assertEquals(area,back.area(area))
        val enlarged = grid.scaled(1.025,view)!!
        assertEquals(grid.at(0.0,0.0),enlarged.at(0.0,0.0))
        assertEquals(grid.rows,enlarged.rows)
        assertTrue(enlarged.outer.corners[1].x > grid.outer.corners[1].x)
        assertNull(grid.scaled(100.0,view))
    }

    @Test fun savedMapPersistsWorldGeometryAndMarksWithoutScreenImagesOrPaths() {
        val plan = farm.copy(board=BoardFrame(.4,.45,.112,.27))
            .mark(FarmCell(-18,4),Place.HOUSE)!!.mark(FarmCell(0,0),Place.MACHINE)!!
        val encoded = plan.encode()
        assertEquals(plan,FarmPlan.decode(encoded))
        assertFalse(encoded.contains("path"))
        assertTrue(plan.hasObstruction)
        assertFalse(plan.mark(FarmCell(0,0),null)!!.hasObstruction)
        assertNull(FarmPlan.decode(encoded.replace("HOUSE","???")))
        assertNull(FarmPlan.decode(encoded.replace("0.112","0.0")))
        assertNull(FarmPlan.decode("bad json"))
        assertNull(plan.mark(FarmCell(1001,1),Place.PLOT))
    }

    @Test fun measuresSlantedRailsAndRejectsFalseOrMaskedAnchors() {
        val f = scene()
        assertNull(BoardVision.find(f))
        board(f)
        val b = BoardVision.find(f)!!
        assertEquals(144.0,b.width*1280,4.0)
        assertEquals(197.0,b.height*720,4.0)
        assertNull(BoardVision.find(f,FrameMask(230,80,340,210)))
        board(f,left=400)
        assertNull(BoardVision.find(f))
        assertNull(BoardVision.find(HarvestFrame(w,h,IntArray(w*h) { 0xEAA616 })))
    }

    @Test fun detectsPanUnderFixedHudAndMenuThenReturnsToSameCell() {
        val tracker = FarmTracker()
        val initial = scene()
        repeat(3) { tracker.read(initial) }
        val panned = scene(65,-31)
        for (y in 65..173) for (x in 110..340) panned.rgb[y*w+x] = 0xFEFEFE
        val move = tracker.read(panned)
        assertFalse(move.stable)
        val pose = move.pose!!
        assertEquals(65.0,pose.x*w,1.0)
        assertEquals(-31.0,pose.y*h,1.0)
        assertTrue(move.matches >= 6)
        val moved = pose.area(area)!!
        assertEquals(130,view.pixel(moved.centers[3]).x-view.pixel(area.centers[3]).x)
        tracker.read(panned)
        val settled = tracker.read(panned)
        assertTrue(settled.stable)
        assertEquals(pose,settled.lastMove)
        for (x in 130..520 step 65) assertNotNull(tracker.read(scene(x)).pose)
        assertNull(tracker.read(scene(520)).pose!!.area(area))
        assertNull(tracker.read(HarvestFrame(w,h,IntArray(w*h) { 0x696969 })).pose)
        val back = tracker.read(initial).pose!!
        assertEquals(area,back.area(area))
    }

    @Test fun reacquiresBoardAfterLostFramesAndRejectsChangedZoom() {
        val first = scene().also { board(it) }
        val tracker = FarmTracker()
        val ref = tracker.read(first).reference!!
        val blank = HarvestFrame(w,h,IntArray(w*h) { 0x79AC40 })
        repeat(4) { assertNull(tracker.read(blank).pose) }
        val shifted = scene(51,-12).also { board(it,299,91) }
        val recovered = tracker.read(shifted)
        assertTrue(recovered.boardMatched)
        assertEquals(51.0,recovered.pose!!.x*w,2.0)
        assertFalse(recovered.stable)
        val restored = FarmTracker(ref)
        assertNull(restored.read(scene()).pose)
        val zoomed = scene().also { board(it,250,80,90) }
        val reading = restored.read(zoomed)
        assertEquals(1.25,reading.pose!!.scale,.035)
        assertFalse(reading.zoomOK)
        assertNull(ref.align(ref.copy(height=ref.height*.7)))
    }

    @Test fun focusWaitsForFreshFramesAndReprojectsThePlantAndHarvestTarget() {
        val focus = FocusGuard()
        fun check(pose: FarmPose?, steady: Boolean) = focus.check(
            FarmReading(pose,null,null,steady,30,false),pose?.area(area))
        assertEquals(FocusGuard.Result.READY,check(FarmPose(),true))
        focus.afterGesture()
        val pose = FarmPose(.1,-.1)
        assertEquals(FocusGuard.Result.WAIT,check(pose,false))
        assertEquals(FocusGuard.Result.WAIT,check(pose,true))
        assertEquals(FocusGuard.Result.READY,check(pose,true))
        assertEquals(pose,focus.lastShift)
        val shift = focus.movement!!
        val old = OverlayPoint(252,218)
        val current = shift.project(old,w,h)
        assertEquals(OverlayPoint(316,182),current)
        val plant = PlantCycle()
        val before = PlantScan(listOf(old),setOf(0),emptyMap())
        plant.inspect(before)
        assertEquals(HarvestCycle.Step.Touch(listOf(old)),plant.inspect(before))
        plant.relocate(listOf(current))
        val seed = OverlayPoint(282,110)
        val after = PlantScan(listOf(current),setOf(0),mapOf(0 to seed))
        assertEquals(HarvestCycle.Step.Confirm,plant.inspect(after))
        assertEquals(HarvestCycle.Step.Touch(listOf(seed,current)),plant.inspect(after))
        val harvest = HarvestCycle(false)
        val patch = WheatPatch(old,210,listOf(old),null,setOf(2))
        harvest.inspect(patch,h)
        assertEquals(HarvestCycle.Step.Touch(listOf(old)),harvest.inspect(patch,h))
        harvest.relocate(shift,w,h)
        val tool = patch.copy(center=current,sweep=listOf(current),sickle=seed)
        assertEquals(HarvestCycle.Step.Confirm,harvest.inspect(tool,h))
        assertEquals(HarvestCycle.Step.Touch(listOf(seed,current,current)),harvest.inspect(tool,h))
        focus.afterGesture(tap = false)
        assertEquals(FocusGuard.Result.WAIT,check(pose,true))
        assertEquals(FocusGuard.Result.READY,check(pose,true))
        assertEquals(pose,focus.lastShift)
        assertEquals(FocusGuard.Result.ZOOM,check(pose.copy(scale=1.16),true))
        assertEquals(FocusGuard.Result.CLIPPED,check(pose.copy(x=1.0),true))
        repeat(13) { assertEquals(FocusGuard.Result.WAIT,check(null,false)) }
        assertEquals(FocusGuard.Result.LOST,check(null,false))
    }

    @Test fun checksZoomEvenWithBoardOutOfView() {
        val tracker = FarmTracker()
        tracker.read(scene())
        val move = tracker.read(scene(-32,-18,1.10))
        assertNotNull(move.pose)
        assertEquals(1.10,move.pose!!.scale,.015)
        assertFalse(move.zoomOK)
    }

    @Test fun aToolOverAnUnrelatedPatchCannotContinueThePreviousTap() {
        val cycle = HarvestCycle(false)
        val point = OverlayPoint(230,190)
        val wheat = WheatPatch(point,140,listOf(point),null,setOf(4,5))
        cycle.inspect(wheat,h)
        assertTrue(cycle.inspect(wheat,h) is HarvestCycle.Step.Touch)
        cycle.relocate(FarmPose(.1,0.0),w,h)
        val other = wheat.copy(center=OverlayPoint(294,190),sickle=OverlayPoint(180,120),indices=setOf(0,1))
        assertEquals(HarvestCycle.Step.Stop("moved"),cycle.inspect(other,h))
    }

    @Test fun mapLabelsCannotActAsStaticAnchorsAndPresetFollowsTheCamera() {
        val tracker = FarmTracker()
        val marked = farm.mark(FarmCell(1,1),Place.MACHINE)!!
        val mask = marked.labelMask(FarmPose(), w,h)
        val center = WheatGrid.point(w,h,1,1)
        assertTrue(mask[center.y*w+center.x])
        tracker.read(scene())
        val moved = tracker.read(scene(-48,-21),drawn=marked)
        val preset = moved.pose!!.area(HarvestArea.redfinger)!!
        val original = WheatGrid.point(w,h,0,0)
        val shifted = WheatGrid.point(w,h,0,0,preset.lattice!!)
        assertEquals(OverlayPoint(original.x-48,original.y-21),shifted)
        assertEquals(listOf(shifted),WheatGrid.route(w,h,preset.lattice) { x,y ->
            abs(x-shifted.x) < 14 && abs(y-shifted.y) < 11
        })
    }

    @Test fun uniformGroundAndRepeatedFurrowsCannotJustifyAMotion() {
        val tracker = FarmTracker()
        tracker.read(scene())
        val stripes = HarvestFrame(w,h,IntArray(w*h) { if ((it%w/4)%2 == 0) 0xB55124 else 0x8A5124 })
        assertNull(tracker.read(stripes).pose)
        assertTrue(abs(tracker.read(scene()).pose!!.x) < .001)
    }
}
