package com.wutflow.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FieldGridTest {
    private val view = LivePlotViewport(1280,720,0,0,1280,720)
    private val grid = FieldGrid.begin(WheatGrid.tile,view)!!
    private fun measurement() = LivePlotMeasurement(view,grid.outer,grid.rows,grid.columns)
    private val points = listOf(OverlayPoint(240,161),OverlayPoint(281,186),OverlayPoint(241,207))
    private val ground = PlantScan(points,setOf(0,1,2),emptyMap())
    private val seed = OverlayPoint(209,139)
    private val picker = ground.copy(seeds=mapOf(2 to seed),pickerVisible=true)

    @Test fun measuredTilesShareEdgesAndSerializeTheSameSnakeAsTheScript() {
        assertEquals(3,grid.columns)
        assertEquals(3,grid.rows)
        val a = grid.cell(0,0).corners
        val b = grid.cell(-1,0).corners
        assertEquals(a[0],b[1])
        assertEquals(a[3],b[2])
        val field = measurement()
        assertEquals(480,field.width)
        assertEquals(270,field.height)
        val area = field.area()
        assertEquals(9,area.centers.distinct().size)
        assertEquals(.125,area.tileWidth,.001)
        assertEquals(.125,area.tileHeight,.001)
        val json = JSONObject(field.json()).getJSONArray("centers")
        assertEquals(9,json.length())
        for (i in area.centers.indices) {
            val row = i/3
            val col = if (row%2==0) i%3 else 2-i%3
            val expected = view.pixel(grid.at((col+grid.left).toDouble(),(row+grid.top).toDouble()))
            val actual = view.pixel(area.centers[i])
            assertEquals(expected,actual)
            assertEquals(actual.x,json.getJSONObject(i).getInt("xPx"))
            assertEquals(actual.y,json.getJSONObject(i).getInt("yPx"))
        }
    }

    @Test fun resizeAndMovePreserveTheSeedAndRejectClipping() {
        assertEquals(grid,grid.resize(0,-1,view)!!.resize(0,1,view))
        assertNull(grid.resize(2,-1,view))
        assertNull(grid.resize(7,1,view))
        assertFalse(grid.copy(left = -19).fits(view))
        val shifted = grid.move(999999,-999999,view)
        assertTrue(shifted.fits(view))
        assertNotEquals(grid.outer,shifted.outer)
        assertEquals(grid.rows,shifted.rows)
        assertEquals(grid.columns,shifted.columns)
    }

    @Test fun soilRequiresRidgesAndRejectsGrowingCrops() {
        val area = LivePlotMeasurement(view,WheatGrid.tile).area()
        val data = IntArray(640*360) { if ((it%640/4)%2==0) 0xB55124 else 0x8A5124 }
        fun read() = PlantVision.inspect(HarvestFrame(640,360,data),area)
        assertEquals(setOf(0),read().empty)
        assertTrue(read().seeds.isEmpty())
        data.fill(0xB55124)
        assertTrue(read().empty.isEmpty())
        data.fill(0x76BF31)
        assertTrue(read().empty.isEmpty())
    }

    @Test fun outlinedSoilNeedsASeedQuantityAndArrowForThePicker() {
        val area = LivePlotMeasurement(view,WheatGrid.tile).area()
        val pixels = IntArray(640*360) { if ((it%640/4)%2==0) 0xB55124 else 0x8A5124 }
        val frame = HarvestFrame(640,360,pixels)
        fun scan() = PlantVision.inspect(frame,area)
        val p = scan().points.single()
        for (x in -41..41) for (y in -24..24) {
            val radius = kotlin.math.abs(x)/40.0 + kotlin.math.abs(y)/22.5
            if (radius in .93..1.07) pixels[(p.y+y)*640+p.x+x] = 0xFFFFFA
        }
        assertTrue(scan().pickerVisible)
        assertTrue(scan().seeds.isEmpty())
        val sx = p.x-36
        val sy = p.y-72
        for (x in -16..16) for (y in -16..16) {
            val diagonal = kotlin.math.abs(x+y)
            if (diagonal <= 11) pixels[(sy+y)*640+sx+x] = if (diagonal<=1) 0xFFED8E else 0xFEDF1A
        }
        for (x in 12..31) for (y in 8..24) pixels[(sy+y)*640+sx+x] = 0xFFCF77
        assertTrue(scan().seeds.isEmpty())
        for (x in -46..-20) for (y in -19..-3)
            pixels[(sy+y)*640+sx+x] = if (x in -37..-34) 0x171717 else 0xFFFCE2
        val icon = scan().seeds.getValue(0)
        assertTrue(kotlin.math.abs(icon.x-sx)<15 && kotlin.math.abs(icon.y-sy)<15)
    }

    @Test fun disconnectedEmptyPlotsRequireANewSelectionAfterTheFirstDrag() {
        val gap = ground.copy(empty=setOf(0,2))
        val cycle = PlantCycle()
        cycle.inspect(gap)
        cycle.inspect(gap)
        cycle.inspect(picker)
        assertEquals(HarvestCycle.Step.Touch(listOf(seed,points.last())),cycle.inspect(picker))
        val remaining = gap.copy(empty=setOf(0))
        assertEquals(HarvestCycle.Step.Confirm,cycle.inspect(remaining))
        assertEquals(HarvestCycle.Step.Touch(listOf(points.first())),cycle.inspect(remaining))
    }

    @Test fun checksEachStageAndDragsFromTheSeedThroughTheGrid() {
        val cycle = PlantCycle()
        assertEquals(HarvestCycle.Step.Confirm,cycle.inspect(ground))
        assertEquals(HarvestCycle.Step.Touch(listOf(points.last())),cycle.inspect(ground))
        assertEquals(HarvestCycle.Step.Confirm,cycle.inspect(picker))
        assertEquals(HarvestCycle.Step.Touch(listOf(seed)+points.reversed()),cycle.inspect(picker))
        assertEquals(HarvestCycle.Step.Stop("planted"),cycle.inspect(ground.copy(empty=emptySet())))
        assertEquals(HarvestCycle.Step.Stop("planted"),cycle.inspect(ground))
    }

    @Test fun neverTraversesMissingPlotsOrRepeatsAStalledDrag() {
        val gap = ground.copy(empty=setOf(0,2))
        val cycle = PlantCycle()
        cycle.inspect(gap)
        cycle.inspect(gap)
        cycle.inspect(picker)
        assertEquals(HarvestCycle.Step.Touch(listOf(seed,points.last())),cycle.inspect(picker))
        repeat(2) { cycle.inspect(gap) }
        assertEquals(HarvestCycle.Step.Stop("soil_unchanged"),cycle.inspect(gap))
    }

    @Test fun noSoilUnknownSeedOrMissingPickerCannotStartADrag() {
        assertEquals(HarvestCycle.Step.Stop("no_soil"),PlantCycle().inspect(ground.copy(empty=emptySet())))
        val open = PlantCycle()
        val unknown = ground.copy(pickerVisible=true)
        open.inspect(unknown)
        assertEquals(HarvestCycle.Step.Stop("seed"),open.inspect(unknown))
        val cycle = PlantCycle()
        cycle.inspect(ground)
        cycle.inspect(ground)
        repeat(2) { assertEquals(HarvestCycle.Step.Confirm,cycle.inspect(ground)) }
        assertEquals(HarvestCycle.Step.Stop("seed"),cycle.inspect(ground))
    }
}
