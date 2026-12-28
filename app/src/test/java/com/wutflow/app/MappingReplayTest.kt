package com.wutflow.app

import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Test

/** Synthetic regression with nine independent world probes. No game images or gestures. */
class MappingReplayTest {
    private val w = 640
    private val h = 360
    private val grid = requireNotNull(FieldGrid.begin(WheatGrid.tile, LivePlotViewport(1280,720,0,0,1280,720)))
    private val world = FarmPlan(grid, w.toDouble()/h)
    private val barn = FarmCell(-4,-3)
    private val pen = FarmCell(-1,-5)
    private val marks = listOf(barn to Place.BARN, pen to Place.COW_PEN)
    private val zero = FarmPose()
    private val report = File("build/reports/mapping-replay")
    private val samples = buildList {
        for (x in listOf(200000,500000,800000)) for (y in listOf(200000,500000,800000))
            add(CalibrationPoint(x,y))
    }
    private val header = "seed,scenario,registry,cycle,stop,true_tx_px,true_ty_px,true_zoom,est_tx_px,est_ty_px,est_zoom,zoom_error_pct,max_error_cells,stable,calibrated,scaleSafe,zoomOK,confidence,anchors,level,fit_px,ready"
    private val records = mutableListOf(header)
    private val recovery = mutableListOf(header+",restorable")
    private val recoveryTrace = mutableListOf(header+",restorable,frame")
    private val extraWait = mutableListOf(header)

    // Synthetic rectangular texture with a stationary HUD. Layout matches the convention of FarmTrackerTest.
    private fun terrain(seed: Int): IntArray {
        val rng = Random(seed)
        val data = IntArray(1600*800) { 0x82AE40 }
        repeat(2400) {
            val x = rng.nextInt(1570)
            val y = rng.nextInt(770)
            val rw = rng.nextInt(4,26)
            val rh = rng.nextInt(4,26)
            val c = rng.nextInt(0xFFFFFF)
            for (j in y until y+rh) data.fill(c, j*1600+x, j*1600+x+rw)
        }
        return data
    }

    // Bilinear sampling preserves fractional motion. The only transform is translation and uniform zoom.
    private fun render(data: IntArray, truth: FarmPose): HarvestFrame {
        val rgb = IntArray(w*h) { 0xFBD43C }
        for (y in 40..320) {
            val fy = 200+(y-h*truth.y)/truth.scale
            val ty = fy.toInt()
            val b = fy-ty
            for (x in 70..570) {
                val fx = 600+(x-w*truth.x)/truth.scale
                val tx = fx.toInt()
                val a = fx-tx
                val i = ty*1600+tx
                val p = data[i]; val q = data[i+1]
                val r = data[i+1600]; val s = data[i+1601]
                var c = 0
                for (k in 0..16 step 8) {
                    val u = (p shr k and 255)*(1-a) + (q shr k and 255)*a
                    val v = (r shr k and 255)*(1-a) + (s shr k and 255)*a
                    c = c or (((1-b)*u + b*v).roundToInt() shl k)
                }
                rgb[y*w+x] = c
            }
        }
        return HarvestFrame(w,h,rgb)
    }
    private fun learn(f: HarvestFrame, labels: List<Pair<FarmCell,Place>>): FarmPlan {
        val scene = Scene.from(f,null,null,true)
        var plan = world
        for ((cell,kind) in labels) {
            val obj = FarmObject(kind,3,3)
            plan = requireNotNull(plan.put(cell,obj))
            val anchor = requireNotNull(VisualAnchor.learn(plan,cell,zero,List(4) { scene }))
            plan = requireNotNull(plan.put(cell,obj.copy(anchor = VisualAnchor.decode(anchor.encode()))))
        }
        return plan
    }
    private fun row(seed: Int, scenario: String, reg: String, cycle: Int, stop: String,
                    truth: FarmPose, read: FarmReading): String {
        val pose = read.pose
        // Inverse-transform nine screen points using the true and measured camera, in unrounded cell units.
        val error = pose?.let { p -> samples.maxOf { point ->
            val (u,v) = world.coordinates(point,truth)
            val (a,b) = world.coordinates(point,p)
            hypot(u-a,v-b)
        } }
        val ready = read.ready
        if (stop!="cold" && reg=="two") check(ready) { "Failed to settle: $seed $scenario $cycle $stop" }
        if (ready && (reg=="two" || stop=="cold")) {
            check(requireNotNull(error)<=.1 && abs(requireNotNull(pose).scale/truth.scale-1)<=.02) {
                "Bad world fix: $seed $scenario $cycle $stop / $error"
            }
        }
        return listOf(seed,scenario,reg,cycle,stop,truth.x*w,truth.y*h,truth.scale,
            pose?.x?.times(w),pose?.y?.times(h),pose?.scale,
            pose?.let { 100*abs(it.scale/truth.scale-1) },error,read.stable,read.calibrated,
            read.scaleSafe,read.zoomOK,read.confidence,read.anchors,read.level,
            read.errorFraction?.times(w),ready).joinToString(",") { it?.toString().orEmpty() }
    }

    private fun sequence(seed: Int, terrain: IntArray, plan: FarmPlan, scenario: String, hold: Int) {
        val reg = if (plan.places.isEmpty()) "none" else "two"
        val tracker = FarmTracker(restoring=plan.restorable)
        fun send(frame: HarvestFrame) = tracker.read(frame,registry=plan,acting=false)
        val base = render(terrain,zero)
        repeat(4) { send(base) }
        val cycles = if (scenario=="pan") 20 else 10
        for (cycle in 1..cycles) {
            val dx = (56.25 + (cycle*13)%83) * if (cycle%2==0) 1 else -1
            val dy = (18.5 + (cycle*17)%43) * if (cycle%4<2) 1 else -1
            val cx = .40 + ((cycle*7)%21)/100.0
            val cy = .42 + ((cycle*5)%17)/100.0
            for ((i,t) in listOf(.33,.70,1.0,.55,0.0).withIndex()) {
                val truth = if (scenario=="pan") FarmPose(t*dx/w,t*dy/h)
                    else FarmPose(-t*.10*cx,-t*.10*cy,1+t*.10)
                val frame = if (t==0.0) base else render(terrain,truth)
                var read = send(frame)
                if (i==2 || i==4) {
                    // MAP uses acting=false. Sample once at a fixed observation budget per stop.
                    repeat(hold-1) { read = send(frame) }
                    val output = if (hold==4) records else extraWait
                    output += row(seed,scenario,reg,cycle,if(i==2) "out" else "return",truth,read)
                }
            }
        }
    }

    private fun restart(seed: Int, terrain: IntArray, plan: FarmPlan) {
        val base = render(terrain,zero)
        val blank = HarvestFrame(w,h,IntArray(w*h) { 0x82AE40 })
        val offset = FarmPose(14.0/w,10.0/h)
        fun probe(scenario: String, name: String, map: FarmPlan, frame: HarvestFrame, truth: FarmPose) {
            val tracker = FarmTracker(map.board,restoring=true)
            for (n in 1..4) {
                val result = tracker.read(frame,registry=map,acting=false)
                val entry = row(seed,scenario,name,1,"cold",truth,result)+","+map.restorable
                recoveryTrace += entry+","+n
                val known = scenario in setOf("known_shift","static_patch_board","moved_patch_board")
                if (!known) check(!result.ready) { "Unsafe lock: $scenario on frame $n" }
                if (n==4) {
                    check(known==result.ready)
                    recovery += entry
                }
            }
        }
        probe("blank","two",plan,blank,zero)
        probe("unrelated","two",plan,render(terrain(seed+15),zero),zero)
        probe("known_shift","two",plan,render(terrain,offset),offset)
        val roadOnly = learn(base,listOf(barn to Place.ROAD))
        probe("road_only","road",roadOnly,base,zero)
        // Controlled ambiguity. Only one textured patch is visible on uniform ground.
        // Translate that patch by (88,0) pixels with the camera fixed. The translation
        // is a multiple of the dense sampling stride, representing a movable landmark.
        val box = requireNotNull(AnchorGeometry.from(plan,barn,zero,w,h)).crop
        fun island(dx: Int): HarvestFrame {
            val out = blank.rgb.copyOf()
            for (y in box.y until box.y+box.height) for (x in box.x until box.x+box.width)
                out[y*w+x+dx] = base.rgb[y*w+x]
            return HarvestFrame(w,h,out)
        }
        val single = learn(island(0), listOf(barn to Place.BARN))
        probe("static_patch","barn",single,island(0),zero)
        probe("moved_patch","barn",single,island(88),zero)
        // Identical pixel observations, distinct physical explanation. Flat background gives no extra information.
        probe("camera_shift","barn",single,island(88),FarmPose(88.0/w,0.0))
        // Add independent fixed slanted rails using the color and geometry convention of FarmTrackerTest.
        fun withBoard(dx: Int): HarvestFrame {
            val frame = island(dx)
            for (x in 0..71) for (y in 0..63) {
                val row = 103 + ((71-x)*.49).roundToInt() + y
                frame.rgb[row*w+460+x] = when {
                    x < 5 || x >= 67 || y < 5 || y >= 59 -> 0xEAA616
                    (x*5/72)%2 == 1 && y*3/64 == 1 -> 0xE8D7C3
                    else -> 0xB37951
                }
            }
            return frame
        }
        val fixed = single.copy(board=requireNotNull(BoardVision.find(withBoard(0))))
        val audit=MoveAudit()
        val reading=FarmReading(zero,fixed.board,fixed.board,true,30,true,anchors=1)
        val moved=withBoard(77)
        check(audit.review(fixed,reading.copy(boardMatched=false),moved,null,1L)==null)
        check(audit.review(fixed,reading,moved,null,2L)==null)
        val suggestion=requireNotNull(audit.review(fixed,reading,moved,null,502L))
        check(suggestion.moved && suggestion.expected==barn && suggestion.cell==FarmCell(barn.col+1,barn.row-1))
        check(fixed.places.keys==setOf(barn))
        probe("static_patch_board","barn+board",fixed,withBoard(0),zero)
        probe("moved_patch_board","barn+board",fixed,withBoard(88),zero)
    }

    @Test fun flowBridgesOnlyShortMotionAndReopenRequiresAnotherView() {
        val data=terrain(289)
        val frame=render(data,zero)
        val initial=Scene.from(frame,null,null)
        val moved=render(data,FarmPose(4.0/w,-3.0/h))
        val flow=requireNotNull(initial.flowTo(moved,null))
        check(abs(flow.pose.x*w-4)<.1 && abs(flow.pose.y*h+3)<.1)
        check(initial.flowTo(HarvestFrame(w,h,IntArray(w*h)),null)==null)
        check(initial.flowTo(moved,FrameMask(0,0,w,h))==null)
        val plan=learn(frame,marks)
        val test=MapCheck()
        val tracker=FarmTracker(restoring=true)
        repeat(5) {
            val live=tracker.read(frame,registry=plan)
            check(!test.verify(plan,live,frame,null))
        }
        val angle=FarmPose(24.0/w,12.0/h)
        val other=render(data,angle)
        var passed=false
        repeat(9) {
            val live=tracker.read(other,registry=plan)
            if (test.verify(plan,live,other,null)) passed=true
        }
        check(passed)
        val bytes=SurveyCodec.encode(SurveySnapshot(keys=tracker.keyframes))
        val saved=SurveyCodec.decode(bytes).keys
        check(saved.isNotEmpty())
        val restored=FarmTracker(restoring=true,initialKeys=saved)
        val result=List(5) { restored.read(other,registry=world) }.last()
        check(result.closure && result.ready && MapCheck.agrees(plan,angle,requireNotNull(result.pose)))
        restored.interrupt()
        val lost=restored.read(render(terrain(302),zero),registry=world)
        check(!lost.ready)
    }

    /** Similar spacing to a fence above-left of a seven by seven field. The tiles are
     * smaller than the legacy preset, making the 0.1-cell error budget more demanding. */
    private fun alignedPlan(data: IntArray): FarmPlan {
        fun diamond(x: Int,y: Int,rx: Int,ry: Int) = CalibrationQuad(listOf(
            CalibrationPoint(x,y-ry),CalibrationPoint(x+rx,y),
            CalibrationPoint(x,y+ry),CalibrationPoint(x-rx,y)))
        val alignment = FarmAlignment(GameBounds.FULL,diamond(280000,310000,150000,134000),
            diamond(580000,635000,37500,33500),diamond(580000,635000,262500,234500))
        val plan = requireNotNull(FarmSetup.fit(alignment,7,7,LivePlotViewport(1280,720,0,0,1280,720)))
        // Add a fence with regularly spaced posts and a ridged soil border to the otherwise
        // unstructured random terrain. Draw them in the world before the camera transform.
        for (outline in listOf(alignment.fence,alignment.field)) {
            for (i in 0..3) {
                val a = outline.corners[i]
                val b = outline.corners[(i+1)%4]
                val length = (abs(b.x-a.x)*w/1e6).roundToInt()
                for (k in 0 until length) {
                    val t = k.toDouble()/length
                    val x = 600+((a.x+t*(b.x-a.x))*w/1e6).roundToInt()
                    val y = 200+((a.y+t*(b.y-a.y))*h/1e6).roundToInt()
                    val j = y*1600+x
                    if (outline==alignment.fence) {
                        for (v in -7..1) data[j+v*1600] = when {
                            k%24<4 -> 0x62361C
                            v==-7 || v==-2 -> 0xECB579
                            else -> 0x9F5127
                        }
                    } else {
                        for (v in -3..2) data[j+v*1600] = if (k%13<4) 0xB77342 else 0x703315
                    }
                }
            }
        }
        val frame = render(data,zero)
        val teacher = AlignmentLearning()
        val ready = FarmReading(zero,null,null,true,20,false)
        val learned = List(3) { teacher.observe(plan,frame,null,ready) }.last()
        return plan.copy(alignment=requireNotNull(learned))
    }

    // MediaProjection sees the old grid for one frame while the player scrolls beneath it.
    private fun overlay(clean: HarvestFrame,plan: FarmPlan,drawn: FarmPose): HarvestFrame {
        val mask = plan.labelMask(drawn,w,h)
        val rgb = clean.rgb.copyOf()
        val origin = plan.coordinates(CalibrationPoint(0,0),drawn)
        val u = plan.coordinates(CalibrationPoint(1000000,0),drawn)
        val v = plan.coordinates(CalibrationPoint(0,1000000),drawn)
        for (y in 0 until h) for (x in 0 until w) {
            val c = origin.first+(u.first-origin.first)*x/w+(v.first-origin.first)*y/h
            val r = origin.second+(u.second-origin.second)*x/w+(v.second-origin.second)*y/h
            val i = y*w+x
            if (mask[i] && (x+y)%7==0) rgb[i] = 0
            else if (abs(c-c.roundToInt())>.48 || abs(r-r.roundToInt())>.48) {
                val quarter = (rgb[i] and 0xfcfcfc) shr 2
                rgb[i] = 0x3f3f3f+3*quarter
            }
        }
        return HarvestFrame(w,h,rgb)
    }

    private fun replayGrid(seed: Int, rows: MutableList<String>) {
        val data = terrain(seed)
        val plan = alignedPlan(data)
        val base = render(data,zero)
        check(plan.restorable && plan.board==null && plan.places.isEmpty()) { "Scene $seed: missing setup edges" }
        val shifted = FarmPose(17.0/w,-22.0/h)
        val cold = FarmTracker(restoring=true).read(render(data,shifted),registry=plan)
        check(cold.anchors==2 && MapCheck.agrees(plan,shifted,requireNotNull(cold.pose))) { "Scene $seed cold pair: $cold" }
        val tracker = FarmTracker(restoring=true,useBoard=false)
        tracker.remember(plan,zero,base,null)
        var read = List(4) { tracker.read(base,registry=plan) }.last()
        check(read.ready)
        for ((index,step) in ((1..25)+(24 downTo 0)).withIndex()) {
            val zoom = step*.004
            val truth = FarmPose(22.0*step/w-zoom*.5,-zoom*.5,1.0+zoom)
            val clean = render(data,truth)
            val shown = overlay(clean,plan,requireNotNull(read.pose))
            read = tracker.read(shown,drawn=plan)
            check(read.drawable && !read.ready && MapCheck.agrees(plan,truth,requireNotNull(read.pose))) {
                "Scene $seed step $index: expected $truth, got $read"
            }
            val pose = requireNotNull(read.pose)
            val error = listOf(0,500000,1000000).maxOf { x -> listOf(0,500000,1000000).maxOf { y ->
                val p = CalibrationPoint(x,y)
                val (a,b) = plan.coordinates(p,pose)
                val (u,v) = plan.coordinates(p,truth)
                hypot(u-a,v-b)
            } }
            rows += listOf(seed,index+1,truth.scale,pose.scale,100*abs(pose.scale/truth.scale-1),
                error,read.matches,read.anchors,read.closure,read.drawable,read.ready).joinToString(",")
            if (step==0 || step==8 || step==16 || step==25) {
                repeat(5) { read = tracker.read(clean,registry=plan) }
                check(read.ready && MapCheck.agrees(plan,truth,requireNotNull(read.pose))) { "Stop $index: $read" }
                tracker.remember(plan,requireNotNull(read.pose),clean,null)
            }
        }
        val keys = SurveyCodec.decode(SurveyCodec.encode(SurveySnapshot(keys=tracker.keyframes))).keys
        check(keys.size>=4)
        val remote = FarmPose(535.0/w,-.03,1.06)
        val reopened = FarmTracker(restoring=true,initialKeys=keys)
        val far = render(data,remote)
        val known = List(6) { reopened.read(far,drawn=plan) }.last()
        check(known.anchors==0 && known.closure && known.ready &&
            MapCheck.agrees(plan,remote,requireNotNull(known.pose))) { "Distant restart: $known" }
        reopened.interrupt()
        val unrelated = render(terrain(304),remote)
        repeat(5) { check(!reopened.read(unrelated,drawn=plan).drawable) }
    }

    @Test fun fenceAndFieldSurviveFiftyPansWithOverlayZoomAndDistantReopen() {
        val rows = mutableListOf("seed,frame,true_zoom,est_zoom,zoom_error_pct,max_error_cells,matches,anchors,closure,drawable,ready")
        for (seed in listOf(289,2026,4242)) replayGrid(seed,rows)
        report.mkdirs()
        File(report,"aligned-grid.csv").writeText(rows.joinToString("\n",postfix="\n"))
    }

    @Test fun firstLockRequiresStillFramesAndReopensOnlyFromAnotherView() {
        val data = terrain(289)
        val measured = alignedPlan(data)
        val plan = measured.copy(alignment=measured.alignment!!.copy(fenceEdges=null,fieldEdges=null))
        val frame = render(data,zero)
        val tracker = FarmTracker(useBoard=false)
        val teacher = AlignmentLearning()
        val stable = List(4) { tracker.read(frame,registry=plan) }.last()
        check(stable.ready)
        repeat(2) { check(teacher.observe(plan,frame,null,stable)==null) }
        check(teacher.observe(plan,frame,null,stable.copy(blocked=true))==null)
        repeat(2) { check(teacher.observe(plan,frame,null,stable)==null) }
        check(teacher.observe(plan,frame,null,stable.copy(pose=FarmPose(.10,.08)))==null)
        val learned = requireNotNull(List(3) { teacher.observe(plan,frame,null,stable) }.last())
        val aligned = plan.copy(alignment=learned)
        tracker.remember(aligned,zero,frame,null)
        val saved = requireNotNull(FarmPlan.decode(aligned.encode()))
            .copy(survey=SurveyCodec.decode(SurveyCodec.encode(SurveySnapshot(keys=tracker.keyframes))))
        check(saved.restorable && saved.cameraLandmarks.size==2 && saved.places.isEmpty())
        val verifier = MapCheck()
        repeat(5) { check(!verifier.verify(saved,stable,frame,null)) }
        // Roughly the translation between the two supplied views, scaled to 640x360.
        val shifted = FarmPose(17.0/w,-22.0/h)
        val other = render(data,shifted)
        val results = List(8) {
            val live = tracker.read(other,registry=saved)
            verifier.verify(saved,live,other,null)
        }
        check(!results.first() && results.last())
        val unrelated = render(terrain(316),zero)
        check(!verifier.verify(saved,stable.copy(pose=shifted),unrelated,null))
    }

    @Test fun measure() {
        for (seed in listOf(289,2026,4242)) {
            val data = terrain(seed)
            val known = learn(render(data,zero),marks)
            for (name in listOf("pan","zoom")) {
                for (map in listOf(world,known)) sequence(seed,data,map,name,4)
                sequence(seed,data,known,name,6)
            }
            restart(seed,data,known)
        }
        check(records.size==361 && extraWait.size==181 && recovery.size==28 && recoveryTrace.size==109)
        report.mkdirs()
        File(report,"rounds.csv").writeText(records.joinToString("\n",postfix="\n"))
        File(report,"hold6.csv").writeText(extraWait.joinToString("\n",postfix="\n"))
        File(report,"recovery_trace.csv").writeText(recoveryTrace.joinToString("\n",postfix="\n"))
        File(report,"recovery.csv").writeText(recovery.joinToString("\n",postfix="\n"))
    }
}
