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
