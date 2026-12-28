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

    @Test fun manualBoardIsMovableScalableAndNeverSuppliesAnUnverifiedPose() {
        val start = BoardGuide.initial(view)
        val moved = BoardGuide.drag(start,view,0,72.0,40.0)
        assertEquals(72.0,(moved.cx-start.cx)*1280,.01)
        assertEquals(40.0,(moved.cy-start.cy)*720,.01)
        val larger = BoardGuide.drag(moved,view,1,22.0,-16.0)
        assertTrue(larger.width > start.width && larger.height > start.height)
        val real = scene().also { board(it) }
        val measured = requireNotNull(BoardVision.find(real))
        val bad = FarmTracker(hint=measured.copy(cx=.75))
        repeat(4) {
            val reading = bad.read(real)
            assertFalse(reading.calibrated)
            assertFalse(reading.zoomOK)
            assertFalse(reading.scaleSafe)
            assertNull(reading.reference)
        }
        val tracker = FarmTracker(hint=measured.copy(width=measured.width*1.1))
        val reading = tracker.read(real)
        assertTrue(reading.boardMatched)
        assertNull(reading.pendingBoard)
        assertEquals(measured,reading.reference)
        val shifted = tracker.read(scene(51,-12).also { board(it,299,91) })
        assertEquals(51.0,requireNotNull(shifted.pose).x*w,2.0)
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

    @Test fun aVisibleOrderBoardNeverRebasesANewOrRestoredBoardlessMap() {
        val f = scene().also { board(it) }
        val sign = requireNotNull(BoardVision.find(f))
        val setup = FarmTracker(hint=sign,useBoard=false)
        val restored = FarmTracker(restoring=true)
        repeat(4) {
            val live = setup.read(f)
            assertNull(live.reference)
            assertNull(live.pendingBoard)
            assertNull(live.visible)
            assertFalse(live.boardMatched)
            val cold = restored.read(f,registry=farm)
            assertNull(cold.reference)
            assertNull(cold.visible)
            assertNull(cold.pose)
        }
        assertTrue(setup.read(f).ready)
        assertTrue(FarmTracker(hint=sign).read(f,registry=farm).boardMatched)
    }

    @Test fun zoomUsesSeparationOfIndependentFenceAndFieldEvenWithoutContext() {
        val camera = FarmPose(-.03,.07,1.08)
        // Accurate at each matched centroid, with intentionally biased local scale.
        fun vote(x: Double, y: Double, type: Place, bias: Double): AnchorVote {
            val local = FarmPose(camera.x-bias*x,camera.y-bias*y,camera.scale+bias)
            return AnchorVote(local,type.weight,false,10,type.name,center=AnchorCenter(x,y,type))
        }
        val pen = vote(.26,.31,Place.COW_PEN,.018)
        val field = vote(.62,.65,Place.PLOT,-.012)
        val fixed = AnchorConsensus.resolve(listOf(pen,field),null,w,h)
        assertTrue(MapCheck.agrees(farm,camera,requireNotNull(fixed.pose)))
        assertNull(AnchorConsensus.resolve(listOf(pen),null,w,h).pose)
        assertNull(AnchorConsensus.resolve(listOf(pen,pen.copy(key="another",unique=true)),null,w,h).pose)
        val moved = field.copy(pose=field.pose.copy(x=.3))
        assertNull(AnchorConsensus.resolve(listOf(pen,moved),null,w,h).pose)
        val sideways = field.copy(pose=field.pose.copy(y=field.pose.y+8.0/h))
        assertEquals(CalibrationLevel.CONFLICT,AnchorConsensus.resolve(listOf(pen,sideways),null,w,h).level)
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

    private fun referencePlan(): FarmPlan {
        val base = scene()
        val edges = Scene.from(base,null,null,true)
        var registry = farm
        for ((cell,kind) in listOf(FarmCell(-4,-3) to Place.BARN,FarmCell(-1,-5) to Place.COW_PEN)) {
            val obj = FarmObject(kind,3,3)
            registry = registry.put(cell,obj)!!
            val anchor = requireNotNull(VisualAnchor.learn(registry,cell,FarmPose(),List(4) { edges }))
            val loaded = VisualAnchor.decode(anchor.encode())
            assertArrayEquals(anchor.encode(),loaded.encode())
            registry = registry.put(cell,obj.copy(anchor=loaded))!!
        }
        return registry
    }

    @Test fun multiCellItemsHaveOneOriginAndBlockOverlappingFootprints() {
        val pen = FarmCell(-3,0)
        val plan = farm.mark(pen,Place.CHICKEN_PEN,4,3)!!
        assertEquals(pen,plan.owner(FarmCell(0,2)))
        assertNull(plan.owner(FarmCell(1,2)))
        assertTrue(plan.hasObstruction)
        assertNull(plan.mark(FarmCell(-1,1),Place.SILO,2,2))
        assertEquals(plan,FarmPlan.decode(plan.encode()))
        assertEquals(farm,plan.mark(pen,null))
    }

    @Test fun learnsEdgesAndRelocalizesFromBuildingsAfterRestartWithoutBoard() {
        val plan = referencePlan()
        val tracker = FarmTracker(restoring=true)
        val shifted = tracker.read(scene(14,10),registry=plan)
        assertNotNull(shifted.pose)
        assertEquals(CalibrationLevel.RELOCATED,shifted.level)
        assertEquals(2,shifted.anchors)
        assertEquals(14.0,shifted.pose!!.x*w,1.5)
        assertEquals(10.0,shifted.pose.y*h,1.5)
        assertEquals(grid,plan.field)
        val other = FarmTracker(restoring=true)
        val zoomed = other.read(scene(-32,-18,1.10),registry=plan)
        assertNotNull(zoomed.pose)
        assertEquals(1.10,zoomed.pose!!.scale,.025)
        assertTrue(zoomed.scaleSafe)
        assertFalse(zoomed.zoomOK)
    }

    @Test fun strongLandmarksOutvoteATreeButConflictingBuildingsAndLonePensFailClosed() {
        val expected = FarmPose(.1,-.1,1.2)
        val barn = AnchorVote(expected,6,true,18)
        val pen = AnchorVote(expected.copy(x=.102),6,false,11)
        val falseMatch = AnchorVote(FarmPose(-.3,.2),2,false,10)
        val fix = AnchorConsensus.resolve(listOf(barn,pen,falseMatch),FarmPose(),w,h)
        assertEquals(2,fix.count)
        assertEquals(.101,fix.pose!!.x,.0001)
        val clash = AnchorConsensus.resolve(listOf(barn,falseMatch.copy(weight=6)),FarmPose(),w,h)
        assertEquals(CalibrationLevel.CONFLICT,clash.level)
        assertNull(clash.pose)
        assertNull(AnchorConsensus.resolve(listOf(pen),null,w,h).pose)
        val cold = FarmTracker(restoring=true)
        assertNull(cold.read(scene()).pose)
    }

    @Test fun frozenPicturesNeverReleaseTheNextCommand() {
        val tracker = FarmTracker()
        val frame = scene()
        val focus = FocusGuard()
        repeat(3) { tracker.read(frame,acting=true) }
        val frozen = tracker.read(frame,acting=true)
        assertTrue(frozen.frozen)
        assertEquals(FocusGuard.Result.WAIT,focus.check(frozen,area))
        assertEquals(FocusGuard.Result.WAIT,focus.check(frozen.copy(frozen=false,confidence=46),area))
        assertEquals(FocusGuard.Result.READY,focus.check(frozen.copy(frozen=false,confidence=92),area))
    }

    @Test fun arbitraryLSelectionExcludesHoleAndRecordsEveryCornerRelativeToCrop() {
        val cells = setOf(FarmCell(-2,-2),FarmCell(-1,-2),FarmCell(-2,-1))
        val (start,item) = FarmObject.group(cells,Place.COW_PEN)!!
        val plan = farm.put(start,item)!!
        assertEquals(cells,item.cells(start).toSet())
        assertNull(plan.owner(FarmCell(-1,-1)))
        assertNotNull(plan.mark(FarmCell(-1,-1),Place.TREE))
        assertEquals(plan,FarmPlan.decode(plan.encode()))
        val pose = FarmPose(.08,-.03)
        val geometry = AnchorGeometry.from(plan,start,pose,w,h)!!
        val json = org.json.JSONObject(geometry.metadata(1280,720))
        val ref = json.getJSONObject("reference")
        assertEquals(1280,json.getJSONArray("displayPx").getInt(0))
        assertEquals(640,json.getJSONArray("framePx").getInt(0))
        assertEquals(geometry.margin,ref.getInt("searchMargin"))
        assertTrue(geometry.context.width > geometry.crop.width)
        assertEquals(3,json.getJSONObject("worldGrid").getJSONArray("cells").length())
        for ((i,p) in geometry.boundary.withIndex()) {
            val pair = ref.getJSONObject("corners").getJSONArray("ABCD"[i].toString())
            assertEquals(p.x,pair.getInt(0)+geometry.crop.x)
            assertEquals(p.y,pair.getInt(1)+geometry.crop.y)
        }
        assertNull(AnchorGeometry.from(plan,start,FarmPose(-1.0,0.0),w,h))
        val single = farm.mark(FarmCell(0,0),Place.PLOT)!!
        assertEquals(1,AnchorGeometry.from(single,FarmCell(0,0),FarmPose(),w,h)!!.polygons.size)
    }

    @Test fun edgeMapDetectsTheFenceInsteadOfFlatFaces() {
        val image = IntArray(1600) { if (it%40 < 20) 0x202020 else 0xEEEEEE }
        val edges = AnchorImages.edges(image,40,40)
        assertEquals(0,edges[15*40+10] and 255)
        assertEquals(255,edges[15*40+20] and 255)
        assertEquals(0,edges.first() and 255)
    }

    @Test fun ignoresMovingAnimalsAndPersistsManualMasks() {
        val origin = FarmCell(-4,-3)
        val pen = farm.mark(origin,Place.PEN,3,3)!!
        val photos = List(5) { i ->
            val picture = scene()
            for (y in 140..195) for (x in 155+i*10..193+i*10) picture.rgb[y*w+x] = 0xFFFFFF
            Scene.from(picture,null,null,true)
        }
        assertNull(VisualAnchor.learn(pen,origin,FarmPose(),photos.take(2)))
        val learned = VisualAnchor.learn(pen,origin,FarmPose(),photos)!!
        assertTrue(learned.edges.points.none { it.x in 165..223 && it.y in 150..184 })
        val edited = learned.mask(learned.automatic.drop(1).toSet())!!
        assertEquals(learned.edges.points.size-1,edited.edges.points.size)
        assertEquals(edited.enabled,VisualAnchor.decode(edited.encode()).enabled)
        assertNull(learned.mask(setOf(1,2)))
    }

    @Test fun twoIdenticalPensNeedDistinctContextOrLocalEvidence() {
        val anchor = referencePlan().landmarks.values.first().anchor!!
        fun copy(p: Feature) = p.copy(x=p.x+160)
        fun repeated(s: Scene) = Scene(w,h,s.points+s.points.map(::copy))
        assertNull(anchor.edges.match(repeated(anchor.edges),landmark=true))
        val context = anchor.nearby.match(Scene(w,h,anchor.nearby.points.map(::copy)),landmark=true)!!
        val correct = anchor.edges.match(repeated(anchor.edges),landmark=true,near=context.pose)!!
        assertEquals(160.0,correct.pose.x*w,.01)
    }

    @Test fun adjustsSamplingToMotionAndDeviceCost() {
        val idle = FarmReading(FarmPose(),null,null,true,10,false)
        val moving = idle.copy(stable=false)
        assertTrue(FrameCadence().delay(idle,32,false)+32 in 2000..3000)
        assertTrue(FrameCadence().delay(moving,32,false)+32 in 200..300)
        assertTrue(FrameCadence().delay(idle,32,true)+32 in 200..300)
        assertTrue(FrameCadence().delay(moving,440,false) >= 400)
    }

    @Test fun cleanSingleCellWithoutFeaturesCanKeepCropsButCannotRebaseWorld() {
        val empty = Scene(w,h,emptyList())
        val ref = VisualAnchor(FarmPose(),empty,empty,emptySet())
        val restored = VisualAnchor.decode(ref.encode())
        assertEquals(ref.key,restored.key)
        assertFalse(restored.usable)
        val plan = farm.put(FarmCell(0,0),FarmObject(Place.PLOT,anchor=restored))!!
        assertFalse(plan.restorable)
        assertTrue(plan.landmarks.isEmpty())
    }

    @Test fun uniformGroundAndRepeatedFurrowsCannotJustifyAMotion() {
        val tracker = FarmTracker()
        tracker.read(scene())
        val stripes = HarvestFrame(w,h,IntArray(w*h) { if ((it%w/4)%2 == 0) 0xB55124 else 0x8A5124 })
        assertNull(tracker.read(stripes).pose)
        assertTrue(abs(tracker.read(scene()).pose!!.x) < .001)
    }
}
