package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolAutoPlayTest {
    private val rest=Bounds(39,195,43,474)
    private val gauge=GaugeSample(rest,195,true,null)
    private val screen=LabScreen(1024,576,1024,576)
    private val pixels=Pixels(1024,576,IntArray(1024*576))
    private val frame=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,
        listOf(Reading(0,V(1.0,.84),.03,.97),Reading(1,V(1.0,.25),.03,.95)),
        Indicators(270.0,270.0,V(1.0,.31),spin=V.ZERO,meter=rest,pull=0.0))
    private val routes=PoolShotPlanner.routes(frame.known,frame.pockets,LabGroup.OPEN)
    private val route=routes.first { !it.bank && it.pocket==1 }
    private val settings=LabSettings(limit=2)
    private val practice=PowerPractice(settings.cap,settings.cap)
    private val memory=PoolExperiment()
    private val saved=mutableListOf<LabTrial>()
    private val results=mutableListOf<LabResult>()
    private var persisted:JSONObject?=null
    private val dataset=object:PoolAutoDataset {
        override fun saveCueMemory(memory:PoolExperiment) { persisted=JSONObject(memory.state.toString()) }
        override fun memory()=this@PoolAutoPlayTest.memory
        override fun begin(trial:LabTrial,pixels:Pixels) { saved+=trial }
        override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment) { results+=result }
    }
    private val lab=PoolAutoPlay(settings,dataset,practice)
    private val clock=PoolTestClock()
    private var time=1000L
    private fun step(d:Detection?=frame,delay:Long=80,stable:Boolean=true,moving:Boolean=false,
                     idle:Boolean=true,engine:PoolAutoPlay=lab):LabAction? {
        time+=delay
        if (!engine.settings.untimed) clock.draw(pixels)
        practice.frame(d,gauge.takeIf { idle },stable,moving,time,time,1024,576,1024,576,PowerHistory(),null,null) { error("stale") }
        return engine.frame(pixels,screen,time,d,idle,stable,moving,PoolCourse.baseline,PullHistory(),PoolExpertModel())
    }
    private fun shoot():LabAction.Shoot {
        repeat(60) {
            val action=step()
            if (action!=null) return action as LabAction.Shoot
        }
        error(lab.label)
    }
    private fun result(t:LabTrial):JSONObject {
        val after=frame.copy(balls=listOf(frame.balls.first().copy(center=V(1.0,.35))))
        return JSONObject().put("source","observation").put("failed_cases","none")
            .put("observations",PoolData.detection(frame,1024,576))
            .put("power_action",JSONObject().put("target_pct",t.choice.percent)
                .put("status","MEASURED").put("measured_pct",t.choice.percent))
            .put("potted",JSONArray().put(1)).put("actual_results",PoolData.detection(after,1024,576))
    }

    private fun drawEditor(triangle:Boolean=true) {
        fun paint(x:Int,y:Int,w:Int,h:Int,c:Int) {
            for (v in y until y+h) pixels.rgb.fill(c,v*1024+x,v*1024+x+w)
        }
        for (x in listOf(654,744)) {
            paint(x-32,55,65,40,0x0061bd)
            paint(x-10,62,21,20,0xffffff)
        }
        if (triangle) {
            paint(637,68,6,7,0xffffff)
            paint(664,68,6,7,0xffffff)
            paint(664,82,6,6,0xffffff)
        }
        paint(795,55,75,40,0xee7310)
        paint(230,65,20,15,0xd52332)
        paint(383,65,20,15,0x1b8012)
    }

    @Test fun movingStatusDiscardsPreDragPowerAndRequiresFreshFrames() {
        drawEditor()
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        val d=frame.copy(positionsOnly=true)
        val stale=(1..55).firstNotNullOfOrNull { step(d,engine=auto) } as LabAction.Shoot
        auto.stripTouched()
        assertFalse(auto.claim(stale,time))
        assertNull(step(d,delay=2600,engine=auto))
        repeat(2) { assertNull(step(d,engine=auto)) }
        val next=(1..55).firstNotNullOfOrNull { step(d,engine=auto) } as LabAction.Shoot
        assertTrue(auto.claim(next,time))
        auto.delivered(true,time)
        auto.stripTouched()
        assertNull(step(d,delay=2100,engine=auto))
        assertEquals("TRACK",auto.stageName)
        auto.stop("tap",LabStop.USER)
        auto.stripTouched()
        assertFalse(auto.running)
    }

    @Test fun practiceConsentNeedsNoTopBarButLosingTheTableRevokesUnclaimedPower() {
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        val d=frame.copy(positionsOnly=true)
        repeat(180) { assertNull(step(d,delay=150,idle=false,engine=auto)) }
        assertTrue(auto.running)
        val shot=(1..55).firstNotNullOfOrNull { step(d,engine=auto) } as LabAction.Shoot
        assertNull(step(null,engine=auto))
        assertFalse(auto.claim(shot,time))
        assertEquals(LabStop.CONTROL,auto.stopCode)
    }

    @Test fun practiceCanShootWithTheWholeTopBarHidden() {
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        val d=frame.copy(positionsOnly=true)
        val shot=(1..55).firstNotNullOfOrNull { step(d,engine=auto) } as LabAction.Shoot
        assertTrue(auto.claim(shot,time))
    }

    // Isolated blue control and white disks in the proportions of the reference.
    // No palette, other controls or clock.
    private fun drawRackButton(img:Pixels,scale:Int,diamond:Boolean=false) {
        for (y in 47*scale..95*scale) for (x in 621*scale..687*scale) {
            val dx=x.toDouble()/scale-654
            val dy=y.toDouble()/scale-71
            val disk=(0..4).any { col ->
                val n=if (diamond) minOf(col,4-col) else col
                (0..n).any { row ->
                    val u=dx-(-12+col*6)
                    val v=dy-(row*6-n*3)
                    u*u+v*v<=8.5
                }
            }
            img.rgb[y*img.w+x]=if (disk) 0xffffff else 0x0061bd
        }
    }

    @Test fun emptyTableRequiresOnlyTheBlueFifteenBallButton() {
        for (scale in 1..2) {
            val img=Pixels(1024*scale,576*scale,IntArray(1024*576*scale*scale))
            val table=Bounds(122*scale,136*scale,902*scale,526*scale)
            drawRackButton(img,scale,diamond=true)
            assertNull(PoolPracticeToolbar.triangle(img,table))
            drawRackButton(img,scale)
            assertFalse(PoolPracticeToolbar.visible(img,table))
            assertEquals(V(654.0*scale,71.0*scale),PoolPracticeToolbar.triangle(img,table))
            for (y in 76*scale..95*scale) img.rgb.fill(0,y*img.w+621*scale,y*img.w+687*scale)
            assertNull(PoolPracticeToolbar.triangle(img,table))
        }
    }

    @Test fun practiceCanFinishOnBlackPastTheLimitAndBreakTheNextRack() {
        val config=settings.copy(limit=1,group=LabGroup.STRIPE,mode=LabMode.HYBRID).forPracticeTable()
        assertEquals(LabGroup.OPEN,config.group)
        assertEquals(LabMode.PLAY,config.mode)
        val auto=PoolAutoPlay(config,dataset,practice)
        val cue=frame.balls.first()
        val dark=frame.balls.last().copy(number=null,confidence=.35,darkDisk=true)
        val d=frame.copy(positionsOnly=true,balls=listOf(cue,dark))
        fun play(after:Detection) {
            val shot=(1..55).firstNotNullOfOrNull { step(d,engine=auto) } as LabAction.Shoot
            assertTrue(auto.claim(shot,time))
            auto.delivered(true,time)
            val row=JSONObject().put("power_action",JSONObject().put("status","MEASURED")
                .put("measured_pct",shot.plan.target).put("target_pct",shot.plan.target))
                .put("actual_results",PoolData.detection(after,1024,576))
            assertFalse(auto.complete(row))
            assertEquals(auto.running,row.getJSONObject("lab_recovery").getBoolean("continue"))
        }
        play(d)
        assertTrue(auto.running)
        val cleared=d.copy(balls=listOf(cue))
        play(cleared)
        val trace=PoolPlayTrace(time)
        auto.trace=trace
        repeat(25) { assertNull(step(cleared,engine=auto)) }
        drawRackButton(pixels,1)
        repeat(12) { assertNull(step(cleared,engine=auto)) }
        val tap=(1..6).firstNotNullOfOrNull { step(cleared,engine=auto) } as LabAction.Rack
        assertEquals(V(654.0,71.0),tap.point)
        assertTrue(auto.claim(tap,time))
        assertFalse(auto.claim(tap,time))
        auto.delivered(true,time)
        pixels.rgb.fill(0)
        repeat(20) { assertNull(step(cleared,engine=auto)) }
        val next=rack().copy(positionsOnly=true)
        repeat(10) { assertNull(step(next.copy(balls=next.balls.dropLast(1)),engine=auto)) }
        assertEquals("RACK",auto.stageName)
        val action=(1..30).firstNotNullOfOrNull { step(next,engine=auto) } as LabAction.Shoot
        assertEquals(settings.cap,action.plan.target)
        assertTrue(auto.running)
        val events=trace.finish().getJSONArray("events")
        assertEquals("RACK",events.getJSONObject(0).getString("kind"))
        assertTrue(events.getJSONObject(0).getBoolean("delivered"))
        assertEquals(3,events.getJSONObject(0).getInt("shot"))
        assertEquals("SHOOT",events.getJSONObject(1).getString("kind"))
    }

    @Test fun practiceOnlyTapsTheTriangleAfterAnUninterruptedEmptyTable() {
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        val cue=frame.balls.first()
        val empty=frame.copy(positionsOnly=true,balls=listOf(cue))
        drawEditor(triangle=false)
        repeat(20) { assertNull(step(empty,engine=auto)) }
        drawEditor()
        repeat(20) { assertNull(step(empty,engine=auto,moving=true)) }
        repeat(20) { assertNull(step(empty,engine=auto,idle=false)) }
        repeat(20) { assertNull(step(empty,engine=auto,stable=false)) }
        repeat(20) { assertNull(step(empty.copy(balls=listOf(cue.copy(remembered=true))),engine=auto)) }
        repeat(10) { assertNull(step(empty,engine=auto)) }
        assertNull(step(frame.copy(positionsOnly=true),engine=auto))
        repeat(10) { assertNull(step(empty,engine=auto)) }
        val tap=(1..6).firstNotNullOfOrNull { step(empty,engine=auto) } as LabAction.Rack
        drawEditor(triangle=false)
        assertNull(step(empty,engine=auto))
        assertFalse(auto.claim(tap,time))
        assertFalse(auto.running)
    }

    @Test fun failedRackNeverLoopsEvenIfTheToolbarDisappearsAndReturns() {
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        val empty=frame.copy(positionsOnly=true,balls=frame.balls.take(1))
        drawEditor()
        val tap=(1..20).firstNotNullOfOrNull { step(empty,engine=auto) } as LabAction.Rack
        assertTrue(auto.claim(tap,time))
        auto.delivered(true,time)
        pixels.rgb.fill(0)
        repeat(5) { assertNull(step(null,engine=auto)) }
        drawEditor()
        repeat(140) { assertNull(step(empty,engine=auto)) }
        assertEquals(LabStop.CHECK,auto.stopCode)
    }

    @Test fun practiceAcceptsAReRackWithCentredCueButNeverBreaksIntoKnownBlack() {
        val d=rack().copy(positionsOnly=true)
        val centred=d.copy(balls=listOf(d.balls[0].copy(center=V(1.0,.5)))+d.balls.drop(1))
        assertNull(PoolOpening.read(centred))
        assertNotNull(PoolOpening.read(centred,practice=true))
        val wrong=d.copy(balls=d.balls.mapIndexed { i,b -> if (i==1) b.copy(darkDisk=true) else b })
        assertNull(PoolOpening.read(wrong,practice=true))
    }

    @Test fun practiceIgnoresHighlightsButRejectsEarlyBlackAndIndirectBlackPots() {
        val yellow=frame.balls.last().copy(number=null,tint=1)
        for (dark in listOf(yellow.copy(darkDisk=true,tint=null),yellow.copy(tint=8),yellow.copy(tint=null))) {
            val black=dark.copy(center=V(.38,.53))
            val d=frame.copy(positionsOnly=true,balls=listOf(frame.balls.first(),yellow,black))
            val solver=PoolShotOptimizer(d,settings.forPracticeTable(),PoolCourse.baseline,
                PullHistory(),PoolExpertModel(),memory,highlighted=listOf(black))
            assertTrue(solver.excludes(black))
            assertFalse(solver.excludes(yellow))
            val c=LabChoice(route,60,V.ZERO,0.0,"test",false)
            assertNull(solver.target(d,c.copy(route=route.copy(ball=2))))
            val hit=Event(1,Impact.BALL,0,1,yellow.center,V.ZERO,V.ZERO)
            val trace=Trace(emptyList(),listOf(hit),emptyList(),setOf(1),100,true)
            assertTrue(solver.safe(trace,c))
            assertFalse(solver.safe(trace.copy(potted=setOf(1,2)),c))
        }
    }

    @Test fun waitForMovingLeftClockEvenIfTheFirstTurnBelongsToTheOpponent() {
        clock.left=false
        val d=frame.copy(positionsOnly=true)
        repeat(95) { assertNull(step(d,delay=145)) }
        assertTrue(lab.running)
        assertEquals("WAIT_TURN",lab.stageName)
        clock.visible=false
        repeat(8) { assertNull(step(d)) }
        clock.left=true
        clock.visible=true
        clock.moving=false
        repeat(14) { assertNull(step(d)) }
        assertEquals("WAIT_TURN",lab.stageName)
        clock.moving=true
        repeat(4) { assertNull(step(d)) }
        assertTrue((1..45).firstNotNullOfOrNull { step(d) } is LabAction.Shoot)
    }

    @Test fun unclaimedPowerIsCancelledOnTheFirstFrameOfAnotherTurn() {
        val shot=shoot()
        clock.left=false
        assertNull(step())
        assertFalse(lab.claim(shot,time))
        assertFalse(lab.running)
    }

    @Test fun losingTheTimerRevokesEvenAnUnclaimedRotationAndClearsTheLock() {
        val d=frame.copy(positionsOnly=true,ui=frame.ui.copy(aimAngle=254.57,cueAngle=254.57))
        val a=(1..30).firstNotNullOfOrNull { step(d) } as LabAction.Rotate
        clock.visible=false
        assertNull(step(d))
        assertFalse(lab.claim(a,time))
        assertEquals("WAIT_TURN",lab.stageName)
        clock.visible=true
        clock.left=false
        repeat(20) { assertNull(step(d)) }
        assertNull(persisted)
        clock.left=true
        repeat(4) { assertNull(step(d)) }
        assertTrue((1..40).firstNotNullOfOrNull { step(d) } is LabAction.Rotate)
    }

    @Test fun replanningNeverResetsTheTurnBudgetOrReleasesAStaleShot() {
        val base=frame.copy(positionsOnly=true)
        val shifted=base.copy(balls=base.balls+Reading(null,V(.4,.4),.03,.35))
        val trace=PoolPlayTrace(time)
        lab.trace=trace
        var changes=0
        repeat(180) {
            val change=lab.stageName=="AIM"
            if (change) changes++
            assertNull(step(if (change) shifted else base,delay=150))
        }
        assertTrue(changes>2)
        assertEquals(LabStop.TIMEOUT,lab.stopCode)
        assertTrue(trace.finish().getInt("count")>changes)
        assertNull(persisted)
    }

    @Test fun positionalPlayPersistsFeedbackAndLogsEveryRotationIncludingTheLast() {
        lab.trace=PoolPlayTrace(time)
        var angle=253.38
        var turns=0
        repeat(50) {
            val d=frame.copy(positionsOnly=true,ui=frame.ui.copy(aimAngle=angle,cueAngle=angle))
            when (val action=step(d,145)) {
                is LabAction.Edit -> fail("ordinary play cannot edit the table")
                is LabAction.Rotate -> {
                    assertTrue(lab.claim(action,time))
                    turns++
                    angle+=JSONObject().also(lab::report).getDouble("lab_turn_deg")*.2
                    lab.delivered(true,time+action.path.duration(screen))
                }
                is LabAction.Shoot -> {
                    val events=requireNotNull(lab.trace).finish().getJSONArray("events")
                    val actions=(0 until events.length()).map { events.getJSONObject(it) }
                        .filter { it.getString("kind")!="TURN" }
                    assertEquals("PLAN",actions.first().getString("kind"))
                    assertEquals("SHOOT",actions.last().getString("kind"))
                    assertFalse(actions.last().has("delivered"))
                    assertEquals(turns+2,actions.size)
                    for (i in 1..turns) {
                        val row=actions[i]
                        assertEquals("ROTATE",row.getString("kind"))
                        assertTrue(row.getBoolean("delivered"))
                        assertTrue(row.getBoolean("learned"))
                        assertTrue(row.getLong("read_ms")-row.getLong("end_ms") in 80..1200)
                    }
                    assertEquals(.20,requireNotNull(PoolSwipeMemory(requireNotNull(persisted),screen,390).gain()),.0001)
                    assertEquals(270.0,angle,PoolAutoAim.TOLERANCE)
                    return
                }
                is LabAction.Spin -> fail("unexpected spin")
                is LabAction.Rack -> fail("unexpected rack on a timed table")
                null -> Unit
            }
        }
        fail(lab.label)
    }

    @Test fun timePressureNeverSkipsEitherPerturbationOrChangesThePowerCap() {
        val solver=PoolShotOptimizer(frame.copy(positionsOnly=true),settings,PoolCourse.baseline,PullHistory(),
            PoolExpertModel(),memory)
        repeat(20) { if (!solver.done) solver.step(1200) }
        assertTrue(solver.done)
        assertTrue(solver.expedited)
        val c=requireNotNull(solver.winner)
        assertTrue(solver.simulations>=3)
        assertTrue(c.stablePots>=2)
        assertTrue(settings.allowsPower(c.percent))
        assertNull(solver.freeze(frame.copy(ui=frame.ui.copy(prohibited=V(1.0,.31))),c))
    }

    @Test fun launchOnlyNeedsWpAccessAndLandscapeBeforeProjection() {
        assertNull(poolAutoStartProblem(hasAccess=true,landscape=true))
        assertTrue(poolAutoStartProblem(hasAccess=false,landscape=true)!!.contains("WP ฝึกแรง"))
        assertTrue(poolAutoStartProblem(hasAccess=true,landscape=false)!!.contains("แนวนอน"))
        assertTrue(poolAutoStartProblem(hasAccess=false,landscape=false)!!.contains("WP ฝึกแรง"))
    }

    @Test fun firstProjectionCanSettleBeforeStartingTheDefaultGame() {
        assertEquals(LabMode.PLAY,settings.mode)
        repeat(40) { assertNull(step(null)) } // more than the old 2.5 s allowance
        assertNull(step(frame.copy(balls=emptyList())))
        assertNull(step(frame.copy(ui=frame.ui.copy(placing=true))))
        assertNull(step(moving=true))
        assertNull(step(stable=false))
        assertTrue(lab.running)
        assertEquals("WAIT",lab.stageName)
        assertTrue(saved.isEmpty())
        val action=shoot()
        assertTrue(lab.claim(action,time))
        assertFalse(saved.single().choice.exploring)
    }

    @Test fun initialGapsAndPartialFramesResetTheFullConfirmationWindow() {
        repeat(3) { assertNull(step()) }
        assertNull(step(delay=620))
        repeat(2) { assertNull(step()) }
        assertEquals("WAIT",lab.stageName)
        assertNull(step(null))
        repeat(3) { assertNull(step()) }
        assertEquals("WAIT",lab.stageName)
        assertNull(step())
        assertEquals("SEARCH",lab.stageName)
        assertNull(step(delay=620))
        assertFalse(lab.running)
        assertTrue(saved.isEmpty())
    }

    @Test fun incompleteControlsExplainTheBlockAndTimeoutWithoutActing() {
        assertNull(step(frame.copy(ui=frame.ui.copy(spin=null))))
        assertTrue(lab.label.contains("สปิน"))
        assertNull(step(frame.copy(pockets=frame.pockets.drop(1))))
        assertTrue(lab.label.contains("หลุม"))
        repeat(155) { assertNull(step(frame.copy(ui=frame.ui.copy(pull=null)))) }
        assertTrue(lab.label.contains("แถบแรงซ้าย"))
        assertFalse(lab.running)
        assertNull(step())
        assertTrue(saved.isEmpty())
    }

    @Test fun slowFramesCannotExtendStartup() {
        repeat(30) { assertNull(step(null,delay=600)) }
        assertFalse(lab.running)
        assertTrue(saved.isEmpty())
    }

    @Test fun duplicateFrameStopsEvenDuringStartup() {
        assertNull(step())
        assertNull(step(delay=0))
        assertFalse(lab.running)
    }

    @Test fun fixedPowerCannotBeReplacedWithTheOptimizersPreferredPower() {
        fun plan(config:LabSettings):LabChoice? {
            val optimizer=PoolShotOptimizer(frame,config,PoolCourse.baseline,PullHistory(),PoolExpertModel(),memory)
            repeat(60) { if (!optimizer.done) optimizer.step() }
            assertTrue(optimizer.done)
            return optimizer.winner
        }
        val adjustable=requireNotNull(plan(settings))
        assertTrue(adjustable.percent in 1..settings.cap)
        val fixed=settings.copy(fixed=true)
        assertFalse(fixed.allowsPower(fixed.cap-1))
        assertTrue(settings.allowsPower(fixed.cap-1))
        assertFalse(settings.allowsPower(fixed.cap+1))
        val chosen=requireNotNull(plan(fixed))
        assertEquals(fixed.cap,chosen.percent)
        val action=shoot()
        val target=action.plan.target
        val matching=fixed.copy(cap=target)
        assertTrue(PoolAutoStroke.valid(action.plan,screen,target,saved.single().choice.route.angle,time,matching))
        assertFalse(PoolAutoStroke.valid(action.plan,screen,target,saved.single().choice.route.angle,time,matching.copy(cap=target+1)))
        // A one-percent stroke cannot reach this ball. Never silently
        // raise a fixed target or exceed a small ceiling to find a route.
        assertNull(plan(fixed.copy(cap=1)))
        assertNull(plan(settings.copy(cap=1)))
    }

    private fun rack():Detection {
        val disks=buildList {
            add(Reading(0,V(.5,.5),.0295,.97))
            for (col in 0..4) for (row in 0..col)
                add(Reading(null,V(1.5+.0523*col,.5+(row-.5*col)*.0604),.0295,.35))
        }
        return frame.copy(balls=disks,surround=PoolSurround(tray=0),
            ui=frame.ui.copy(aimAngle=0.0,cueAngle=0.0,contact=V(1.441,.5)))
    }

    @Test fun openingRequiresAFullRackAndEnoughPowerForAConfirmedFirstHit() {
        val d=rack()
        val opening=requireNotNull(PoolOpening.read(d))
        assertEquals(1,opening.target)
        assertFalse(opening.reaches(d,1,PoolCourse.baseline,PullHistory()))
        assertNull(PoolOpening.read(d.copy(surround=PoolSurround())))
        assertNull(PoolOpening.read(d.copy(balls=d.balls.dropLast(1))))
        val partial=d.copy(balls=d.balls.dropLast(1)+d.balls[3])
        assertTrue(partial.packed)
        assertNull(PoolOpening.read(partial))
        repeat(6) { assertNull(step(partial)) }
        repeat(6) { assertNull(step(d.copy(ui=d.ui.copy(contact=null)))) }
        assertTrue(saved.isEmpty())
        val action=generateSequence { step(d) ?: Unit }.take(12).filterIsInstance<LabAction.Shoot>().first()
        assertEquals(settings.cap,action.plan.target)
        assertTrue(lab.claim(action,time))
        assertFalse(lab.claim(action,time))
        lab.delivered(true,time)
        val record=JSONObject().put("power_action",JSONObject().put("target_pct",settings.cap)
            .put("measured_pct",settings.cap).put("status","MEASURED"))
            .put("actual_results",PoolData.detection(frame,1024,576))
        assertFalse(lab.complete(record))
        assertTrue(lab.running)
        assertTrue(saved.isEmpty())
        assertEquals(0,memory.trials)
        repeat(8) { assertNull(step(d)) } // no second break, even on a repeated rack
        assertEquals("WAIT",lab.stageName)
        assertTrue(shoot().plan.target<=settings.cap)
    }

    @Test fun completedBreakWithUnidentifiedCueKeepsSessionAndWaitsForFreshTable() {
        val d=rack()
        val action=generateSequence { step(d) ?: Unit }.take(20).filterIsInstance<LabAction.Shoot>().first()
        assertTrue(lab.claim(action,time))
        lab.delivered(true,time)
        // Real clip 0.15.23: measured pull, 15 anonymous disks, no verified white.
        val missing=frame.copy(balls=frame.balls.map { it.copy(number=null,confidence=.35) },
            positionsOnly=true,ui=frame.ui.copy(aimAngle=null,contact=null))
        val record=JSONObject().put("failed_cases","uncertain")
            .put("power_action",JSONObject().put("target_pct",settings.cap)
                .put("measured_pct",settings.cap-.59945).put("status","MEASURED"))
            .put("actual_results",PoolData.detection(missing,1024,576))
        assertFalse(lab.complete(record))
        assertEquals("CUE_REACQUIRE",record.getJSONObject("lab_recovery").getString("reason"))
        assertFalse(lab.complete(record)) // no duplicate completion
        assertTrue(lab.running)
        repeat(160) { assertNull(step(missing)) } // exceeds ordinary WAIT deadline
        assertNull(step(frame.copy(ui=frame.ui.copy(placing=true))))
        assertNull(step(moving=true))
        assertTrue(lab.running)
        assertEquals("WAIT",lab.stageName)
        assertEquals(0,memory.trials)
        repeat(3) { assertNull(step()) }
        assertEquals("WAIT",lab.stageName)
        assertTrue(shoot().plan.target<=settings.cap)
        val trace=PoolClipTrace().apply { shot(record,7451) }.finish(JSONObject())
        assertEquals("CUE_REACQUIRE",trace.getJSONArray("shot_records").getJSONObject(0)
            .getJSONObject("lab_recovery").getString("reason"))
    }

    @Test fun measuredPowerErrorIsRecordedAndNextShotIsAllowed() {
        val a=shoot()
        assertTrue(lab.claim(a,time))
        lab.delivered(true,time)
        val record=result(saved.single())
        record.getJSONObject("power_action").put("measured_pct",a.plan.target+3.0)
        assertFalse(lab.complete(record))
        assertTrue(lab.running)
        assertEquals("CONTROL",results.single().reason)
        assertFalse(record.getJSONObject("lab_recovery").getBoolean("learn"))
        assertNull(memory.mean("endpoint"))
        assertTrue(shoot().plan.target<=settings.cap)
    }

    @Test fun missingMotionEvidenceDoesNotAuthorizeRepeatingStroke() {
        val a=shoot()
        assertTrue(lab.claim(a,time))
        lab.delivered(true,time)
        val record=result(saved.single())
        record.remove("actual_results")
        assertFalse(lab.complete(record))
        assertEquals(LabStop.CHECK,lab.stopCode)
        repeat(20) { assertNull(step()) }
    }

    @Test fun openingDoesNotDispatchWithAWrongContactOrMoveAfterLoss() {
        val d=rack()
        repeat(6) { assertNull(step(d)) }
        assertNull(step(d.copy(ui=d.ui.copy(contact=V(1.29,.5)))))
        assertFalse(lab.running)
        assertNull(step(d))
        assertTrue(saved.isEmpty())
    }

    @Test fun unnumberedTargetsStayMatchedThroughReorderingAndAnotherShot() {
        val d=frame.copy(positionsOnly=true,balls=listOf(frame.balls[0],
            frame.balls[1].copy(number=null,confidence=.35)))
        assertFalse(d.ready)
        assertEquals(FrameIssue.OK,FrameAudit().apply { observed(d) }.issue)
        repeat(2) {
            val action=(0..59).firstNotNullOfOrNull { i ->
                step(if (i%2==0) d else d.copy(balls=d.balls.reversed()))
            } as LabAction.Shoot
            assertTrue(lab.claim(action,time))
            lab.delivered(true,time)
            val power=action.plan.target
            val record=JSONObject().put("failed_cases","uncertain")
                .put("power_action",JSONObject().put("target_pct",power)
                    .put("measured_pct",power).put("status","MEASURED"))
                .put("actual_results",PoolData.detection(d,1024,576))
            assertFalse(lab.complete(record))
            assertFalse(record.has("lab"))
            assertEquals(it==0,lab.running)
        }
        assertTrue(saved.isEmpty())
        assertEquals(0,memory.trials)
    }

    @Test fun nextAimRecoversWhenGameCaptionCoversCueAfterCompletedShot() {
        val d=frame.copy(positionsOnly=true,balls=listOf(frame.balls[0],
            frame.balls[1].copy(number=null,confidence=.35)))
        val action=(0..59).firstNotNullOfOrNull { step(d) } as LabAction.Shoot
        assertTrue(lab.claim(action,time))
        lab.delivered(true,time)
        val record=JSONObject().put("failed_cases","uncertain")
            .put("power_action",JSONObject().put("target_pct",action.plan.target)
                .put("measured_pct",action.plan.target).put("status","MEASURED"))
            .put("actual_results",PoolData.detection(d,1024,576))
        assertFalse(lab.complete(record))
        // The next shot has already entered AIM when a caption hides the cue.
        val turned=d.copy(ui=d.ui.copy(aimAngle=250.0,cueAngle=250.0))
        val rotate=(0..59).firstNotNullOfOrNull { step(turned) } as LabAction.Rotate
        assertTrue(lab.claim(rotate,time))
        lab.delivered(true,time)
        val obscured=turned.copy(balls=turned.balls.drop(1),
            ui=turned.ui.copy(aimAngle=null,cueAngle=null,contact=null))
        assertNull(step(obscured,delay=180,stable=false,moving=true))
        assertTrue(lab.running)
        assertEquals("WAIT",lab.stageName)
        assertEquals("CUE_REACQUIRE",JSONObject().also { lab.report(it) }.getString("lab_wait"))
        repeat(160) {
            assertNull(step(obscured,stable=false))
        }
        assertTrue(lab.running)
        assertFalse(lab.claim(rotate,time)) // the original coordinates were revoked
        repeat(3) { assertNull(step(d));assertEquals("WAIT",lab.stageName) }
        assertTrue((0..59).firstNotNullOfOrNull { step(d) } is LabAction.Shoot)
        assertEquals(0,memory.trials)
    }

    @Test fun positionalOutcomeDoesNotInventPotFromMissingDisk() {
        val start=rack().copy(surround=PoolSurround(tray=0,rightGroup=0))
        val end=start.copy(balls=start.balls.dropLast(1),surround=PoolSurround(rightGroup=6))
        val inferred=PoolPositionalOutcome.read(start,PoolData.detection(end,1024,576))
        assertEquals(1,inferred.getInt("count_decrease"))
        assertEquals(6,inferred.getInt("group_right_after"))
        assertEquals("COUNT_DECREASE_UNCONFIRMED",inferred.getString("evidence"))
        assertTrue(inferred.isNull("corroborated_count"))
        val hidden=start.copy(balls=end.balls+start.balls.last().copy(remembered=true))
        val same=PoolPositionalOutcome.read(hidden,PoolData.detection(end,1024,576))
        assertEquals(0,same.getInt("count_decrease"))
        assertEquals("NO_CONFIRMED_POT",same.getString("evidence"))
        val confirmed=PoolPositionalOutcome.read(start,PoolData.detection(
            end.copy(surround=PoolSurround(tray=1,rightGroup=6)),1024,576))
        assertEquals("TRAY_CORROBORATED",confirmed.getString("evidence"))
        assertEquals(1,confirmed.getInt("corroborated_count"))
        val obscured=end.copy(balls=end.balls.filterNot { it.number==0 },
            surround=PoolSurround(tray=2))
        assertEquals("COUNT_DECREASE_UNCONFIRMED",PoolPositionalOutcome.read(start,
            PoolData.detection(obscured,1024,576)).getString("evidence"))
        val trace=PoolClipTrace().apply {
            shot(JSONObject().put("positional_outcome",inferred),21010)
        }.finish(JSONObject())
        assertEquals("COUNT_DECREASE_UNCONFIRMED",trace.getJSONArray("shot_records")
            .getJSONObject(0).getJSONObject("positional_outcome").getString("evidence"))
    }

    @Test fun unnumberedObstaclesBlockAndMotionRevokesThePlan() {
        val white=frame.balls.first()
        val objectBall=frame.balls.last().copy(number=null,confidence=.35)
        val blocker=objectBall.copy(center=V(1.0,.52),darkDisk=true)
        val blocked=frame.copy(positionsOnly=true,balls=listOf(white,objectBall,blocker))
        val bodies=blocked.balls.mapIndexed { i,b -> Ball(i,b.center,b.radius) }
        val open=PoolShotPlanner.routes(bodies,blocked.pockets,LabGroup.OPEN,setOf(2))
        assertTrue(open.none { it.ball==2 || it.pocket==1 && !it.bank })
        val d=blocked.copy(balls=blocked.balls.dropLast(1))
        repeat(4) { assertNull(step(d)) }
        assertEquals("SEARCH",lab.stageName)
        assertNull(step(d.copy(balls=listOf(white,objectBall.copy(center=V(1.0,.30)))),idle=false,moving=true))
        assertFalse(lab.running)
        assertEquals(LabStop.MOVED,lab.stopCode)
    }

    @Test fun practiceReacquiresMotionDuringAimWithoutEndingSession() {
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        val d=frame.copy(positionsOnly=true)
        val offAim=d.copy(ui=d.ui.copy(aimAngle=250.0,cueAngle=250.0))
        val rotate=(0..59).firstNotNullOfOrNull { step(offAim,engine=auto) } as LabAction.Rotate
        assertTrue(auto.claim(rotate,time))
        auto.delivered(true,time)
        // The real practice clip reported TRACK while the lab was still AIM,
        // after a rotate and before any third-shot power command. Neither
        // a temporary lost rest gauge nor moving balls should end practice.
        val changed=d.copy(balls=listOf(d.balls[0].copy(center=V(1.02,.84)),d.balls[1]))
        assertNull(step(changed,delay=180,stable=false,moving=true,idle=false,engine=auto))
        assertTrue(auto.running)
        assertEquals("WAIT",auto.stageName)
        assertFalse(auto.claim(rotate,time))
        repeat(160) { assertNull(step(changed,stable=false,moving=true,idle=false,engine=auto)) }
        assertTrue(auto.running)
        repeat(3) { assertNull(step(d,engine=auto));assertEquals("WAIT",auto.stageName) }
        assertTrue((0..59).firstNotNullOfOrNull { step(d,engine=auto) } is LabAction.Shoot)
    }

    @Test fun practiceRevokesUnclaimedRotationWhenABallAppearsAtTouchDown() {
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        val d=frame.copy(positionsOnly=true,ui=frame.ui.copy(aimAngle=250.0,cueAngle=250.0))
        val rotate=(0..59).firstNotNullOfOrNull { step(d,engine=auto) } as LabAction.Rotate
        val from=rotate.path.from
        val disk=Reading(null,d.table.point(from.x,from.y),.03,.35)
        assertNull(step(d.copy(balls=d.balls+disk),engine=auto))
        assertFalse(auto.claim(rotate,time))
        assertTrue(auto.running)
        assertEquals("WAIT",auto.stageName)
        assertTrue(saved.isEmpty())
    }

    @Test fun practiceMotionOnDifferentTableRemainsTerminal() {
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        val offAim=frame.copy(positionsOnly=true,ui=frame.ui.copy(aimAngle=250.0,cueAngle=250.0))
        val rotate=(0..59).firstNotNullOfOrNull { step(offAim,engine=auto) } as LabAction.Rotate
        assertTrue(auto.claim(rotate,time))
        auto.delivered(true,time)
        val different=offAim.copy(table=Bounds(132,136,912,526))
        assertNull(step(different,delay=180,stable=false,moving=true,idle=false,engine=auto))
        assertFalse(auto.running)
        assertEquals(LabStop.MOVED,auto.stopCode)
    }

    @Test fun slowPracticeCaptureDiscardsSearchThenRequiresFourFreshFrames() {
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        val d=frame.copy(positionsOnly=true)
        repeat(4) { assertNull(step(d,engine=auto)) }
        assertEquals("SEARCH",auto.stageName)
        assertNull(step(d,delay=870,engine=auto))
        assertTrue(auto.running)
        repeat(3) {
            assertNull(step(d,engine=auto))
            assertEquals("WAIT",auto.stageName)
        }
        assertTrue(saved.isEmpty())
        assertTrue((0..59).firstNotNullOfOrNull { step(d,engine=auto) } is LabAction.Shoot)
    }

    @Test fun smallConfirmedPracticeTurnCanResumeAfterSilentDrags() {
        val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
        fun board(at:Double)=frame.copy(positionsOnly=true,ui=frame.ui.copy(aimAngle=at,cueAngle=at))
        repeat(125) {
            val action=step(board(254.57),145,engine=auto) ?: return@repeat
            assertTrue(action is LabAction.Rotate)
            assertTrue(auto.claim(action,time))
            auto.delivered(true,time+120)
        }
        assertEquals("WAIT_AIM",auto.stageName)
        for (angle in listOf(254.74,254.58,254.60,254.77)) {
            assertNull(step(board(angle),engine=auto))
            assertEquals("WAIT_AIM",auto.stageName)
        }
        assertNull(step(board(254.78),engine=auto))
        assertEquals("WAIT",auto.stageName)
        assertTrue(saved.isEmpty())
    }

    @Test fun practiceCannotRecoverAFrameGapOntoADifferentTableOrReplayADuplicate() {
        for (other in listOf(false,true)) {
            val auto=PoolAutoPlay(settings.forPracticeTable(),dataset,practice)
            val d=frame.copy(positionsOnly=true)
            repeat(4) { assertNull(step(d,engine=auto)) }
            val next=if (other) d.copy(table=Bounds(140,136,920,526)) else d
            assertNull(step(next,delay=if (other) 850 else 0,engine=auto))
            assertFalse(auto.running)
            assertTrue(saved.isEmpty())
        }
    }

    @Test fun verifiedBarDiscardsFalseMotionWithoutReusingTheOldAim() {
        val d=frame.copy(positionsOnly=true)
        repeat(4) { assertNull(step(d)) }
        assertEquals("SEARCH",lab.stageName)
        assertNull(step(d,stable=false,moving=true))
        assertTrue(lab.running)
        repeat(3) { assertNull(step(d));assertEquals("WAIT",lab.stageName) }
        repeat(20) { if (lab.stageName!="AIM") assertNull(step(d)) }
        assertEquals("AIM",lab.stageName)
        val shifted=d.balls[0].copy(center=V(1.016,.84))
        assertNull(step(d.copy(balls=listOf(shifted,d.balls[1]))))
        repeat(3) { assertNull(step(d));assertEquals("WAIT",lab.stageName) }
        assertTrue((1..45).firstNotNullOfOrNull { step(d) } is LabAction.Shoot)
        assertTrue(saved.isEmpty())
    }

    @Test fun rearDiskUnderShaftCannotEliminateEveryOutgoingLine() {
        // Measured separation on the last post-break frame: 20.4 px
        // against a 23 px diameter. Only an outgoing ray is admissible.
        val cue=Ball(0,V(1.0,.65),.0295)
        val target=Ball(1,V(1.0,.15),.0295)
        fun direct(blocker:V)=PoolShotPlanner.routes(listOf(cue,target,Ball(8,blocker,.0295)),
            frame.pockets,LabGroup.OPEN).any { it.ball==1 && !it.bank && it.pocket==1 }
        assertTrue(direct(cue.p+V(.01029,.05156)))
        assertFalse(direct(cue.p+V(.01029,-.05156)))
        assertFalse(direct(cue.p+V(.052,0.0)))
        assertFalse(direct(cue.p+V(0.0,.038)))
    }

    @Test fun noDirectPocketStillAllowsALegalStraightContactWithinTheCap() {
        val d=frame.copy(positionsOnly=true,balls=listOf(
            frame.balls[0].copy(center=V(.5,.74)),frame.balls[1].copy(center=V(.5,.055))),
            ui=frame.ui.copy(contact=V(.5,.115)))
        assertTrue(PoolShotPlanner.routes(d.known,d.pockets,LabGroup.OPEN).none { !it.bank })
        fun choose(config:LabSettings):LabChoice? {
            val solver=PoolShotOptimizer(d,config,PoolCourse.baseline,PullHistory(),PoolExpertModel(),memory)
            repeat(40) { solver.step() }
            assertTrue(solver.done)
            return solver.winner
        }
        val choice=requireNotNull(choose(settings))
        assertNull(choice.route.pocket)
        assertFalse(choice.route.bank)
        assertTrue(settings.allowsPower(choice.percent))
        assertEquals(60,choose(settings.copy(fixed=true,cap=60))?.percent)
        assertNull(choose(settings.copy(cap=1)))
        assertNull(choose(settings.copy(group=LabGroup.STRIPE)))
        val shot=PoolPhysics.play(d.known,choice.shot(),PoolCourse.baseline.k)
        assertTrue(shot.potted.isEmpty())
        assertTrue(PoolUncertainty.safe(shot,choice.route,LabGroup.OPEN))
        assertFalse(PoolUncertainty.safe(shot.copy(events=shot.events.take(1)),choice.route,LabGroup.OPEN))
        assertFalse(PoolUncertainty.safe(shot.copy(potted=setOf(0)),choice.route,LabGroup.OPEN))
        assertFalse(PoolUncertainty.safe(shot.copy(potted=setOf(8)),choice.route,LabGroup.OPEN))
        assertFalse(PoolUncertainty.safe(shot.copy(events=shot.events.reversed()),choice.route,LabGroup.OPEN))
    }

    @Test fun directHitStillRequiresAVisibleTargetAndCannotCrossABlocker() {
        val obstacles=frame.known+Ball(8,V(1.0,.51),.03)
        assertTrue(PoolShotPlanner.routes(obstacles,frame.pockets,LabGroup.OPEN,
            setOf(8),contactOnly=true).isEmpty())
        assertTrue(PoolShotPlanner.routes(frame.known,frame.pockets.dropLast(1),LabGroup.OPEN,
            contactOnly=true).isEmpty())
    }

    @Test fun cueAndPlacementRemainRequiredWhenAllObjectsAreAnonymous() {
        val disk=frame.balls.last().copy(number=null,confidence=.35)
        val d=frame.copy(positionsOnly=true,balls=listOf(frame.balls.first(),disk))
        repeat(8) { assertNull(step(d.copy(balls=listOf(disk)))) }
        assertTrue(lab.label.contains("ลูกขาว"))
        repeat(8) { assertNull(step(d.copy(ui=d.ui.copy(placing=true)))) }
        assertEquals("WAIT",lab.stageName)
    }

    @Test fun redMarkRevokesReadyPowerAndExcludesOnlyTheFirstHit() {
        val d=frame.copy(positionsOnly=true)
        val mark=d.copy(ui=d.ui.copy(prohibited=d.ui.contact))
        assertEquals(d.balls.last(),PoolProhibition.target(mark))
        val gate=PowerGate(50)
        fun arm(at:Long,input:Detection)=gate.check(input,gauge,at,at,1024,576,1024,576,PowerHistory())
        repeat(4) { assertNull(arm(100L+it*80,mark)) }
        repeat(3) { assertNull(arm(500L+it*80,d)) }
        val plan=requireNotNull(arm(740L,d))
        val close=d.copy(ui=d.ui.copy(aimOnly=true))
        assertNull(arm(780L,close))
        assertFalse(PoolAutoStroke.valid(plan.copy(frame=close),screen,50,270.0,740L,settings))
        assertNull(arm(820L,mark))
        assertFalse(PoolAutoStroke.valid(plan.copy(frame=mark),screen,50,270.0,740L,settings))
        repeat(3) { assertNull(arm(900L+it*80,d)) }

        val alternate=Reading(null,V(.39,.34),.03,.35)
        val table=d.copy(balls=d.balls+alternate)
        val solver=PoolShotOptimizer(table,settings,PoolCourse.baseline,PullHistory(),
            PoolExpertModel(),memory,listOf(d.balls.last()))
        repeat(60) { solver.step() }
        val c=requireNotNull(solver.winner)
        assertEquals(2,c.route.ball)
        assertNull(solver.freeze(table.copy(ui=mark.ui),c))
        val hit=Event(5,Impact.BALL,0,2,V.ZERO,V.ZERO,V.ZERO)
        val other=hit.copy(ms=30,id=2,other=1)
        val rail=hit.copy(ms=60,kind=Impact.CUSHION,id=1)
        val legal=Trace(emptyList(),listOf(hit,other,rail),emptyList(),emptySet(),100,true)
        assertTrue(solver.safe(legal,c))
        val wrong=legal.copy(events=listOf(hit.copy(other=1),rail))
        assertFalse(solver.safe(wrong,c.copy(route=c.route.copy(ball=1))))
    }

    @Test fun aHiddenSpinButtonUsesTheUntouchedCentreThroughSearchAndRelease() {
        val d=frame.copy(positionsOnly=true,ui=frame.ui.copy(spin=null))
        val decision=JSONObject()
        lab.report(decision,d)
        assertEquals("DEFAULT_CENTER",decision.getString("lab_spin_basis"))
        val shot=(1..40).firstNotNullOfOrNull { step(d) } as LabAction.Shoot
        assertSame(d,shot.plan.frame)
        assertNull(shot.plan.frame.ui.spin)
        assertTrue(saved.isEmpty())
    }

    @Test fun aBriefSpinReadFailureAfterAnObservedOffsetWaitsForANewLock() {
        val d=frame.copy(positionsOnly=true,ui=frame.ui.copy(spin=V(0.0,.15)))
        repeat(40) { if (lab.stageName!="AIM") assertNull(step(d)) }
        assertEquals("AIM",lab.stageName)
        repeat(2) { assertNull(step(d)) }
        assertNull(step(d.copy(ui=d.ui.copy(spin=null))))
        assertTrue(lab.running)
        assertTrue(lab.label.contains("สปิน"))
        repeat(3) { assertNull(step(d)) }
        assertTrue((1..15).firstNotNullOfOrNull { step(d) } is LabAction.Shoot)
    }

    @Test fun prohibitionAppearingDuringLockCannotShootEvenThroughAFlicker() {
        val d=frame.copy(positionsOnly=true)
        repeat(35) { if (lab.stageName!="AIM") assertNull(step(d)) }
        assertEquals("AIM",lab.stageName)
        repeat(2) { assertNull(step(d)) }
        val mark=d.copy(ui=d.ui.copy(prohibited=d.ui.contact))
        assertNull(step(mark))
        assertEquals("WAIT",lab.stageName)
        repeat(20) { assertNull(step(if (it%2==0) d else mark)) }
        assertTrue(saved.isEmpty())
    }

    @Test fun aWrongTrayDoesNotStopPlayAndAnOutlineChangeReplans() {
        val disk=frame.balls.last().copy(number=null,confidence=.35)
        val d=frame.copy(positionsOnly=true,balls=listOf(frame.balls.first(),disk),surround=PoolSurround(tray=0))
        assertTrue(d.countConflict)
        repeat(4) { assertNull(step(d)) }
        assertEquals("SEARCH",lab.stageName)
        assertNull(step(d.copy(balls=d.balls+disk.copy(center=V(.4,.4))),stable=false))
        assertEquals("WAIT",lab.stageName)
        assertTrue(lab.running)
        val shot=(1..60).firstNotNullOfOrNull { step(d) }
        assertTrue(lab.label,shot is LabAction.Shoot)
        assertTrue(saved.isEmpty())
    }

    @Test fun groupsBlockersAndEarlyEight() {
        assertEquals(270.0,route.angle,1e-6)
        assertTrue(PoolShotPlanner.routes(frame.known,frame.pockets,LabGroup.STRIPE).isEmpty())
        val blocked=frame.known+Ball(8,V(1.0,.58))
        assertTrue(PoolShotPlanner.routes(blocked,frame.pockets,LabGroup.OPEN).none { it.pocket==1 && !it.bank })
        assertEquals(listOf(1),PoolShotPlanner.targets(blocked,LabGroup.OPEN).map { it.id })
        assertTrue(PoolShotPlanner.routes(frame.known,frame.pockets.drop(1),LabGroup.OPEN).isEmpty())
    }

    @Test fun calibrationRequiresRepeatedMonotoneEvidenceAndNoExtrapolation() {
        val curve=memory.curve
        fun accept(p:Double,v:Double)=curve.accept(p,p*.01*GaugeSample.ACTIVE_FRACTION,v)
        repeat(2) { accept(25.0,.5) }
        assertNull(curve.at(25.0))
        accept(25.0,.5)
        repeat(3) { accept(60.0,1.5) }
        assertEquals(42.5,curve.at(1.0,true)!!.percent,.001)
        assertEquals(1.0,curve.at(42.5)!!.speed,.001)
        assertNull(curve.at(70.0))
        repeat(3) { accept(80.0,1.2) }
        assertNull(curve.at(1.0,true))
    }

    @Test fun hybridUsesOneTrialInFiveAndRejectedControlsCannotTrain() {
        val settings=settings.copy(mode=LabMode.HYBRID)
        repeat(10) {
            assertEquals(it%5==4,memory.explore(settings))
            memory.record(settings,"a",LabResult("CONTROL",endpoint=.3))
        }
        assertEquals(1.0,memory.uncertainty("a"),.0)
        assertNull(memory.mean("endpoint"))
        memory.record(settings,"a",LabResult("OK",endpoint=.015))
        assertTrue(memory.uncertainty("a")<memory.uncertainty("b"))
        assertTrue(memory.explore(settings.copy(mode=LabMode.LAB)))
        assertFalse(memory.explore(settings.copy(mode=LabMode.PLAY)))
    }

    @Test fun aimNeedsRepeatedOpticalLockAndWrapsAtZero() {
        assertEquals(.1,PoolAutoAim.error(.05,359.95),1e-6)
        val aim=PoolAutoAim()
        val wrong=frame.copy(ui=frame.ui.copy(aimAngle=255.0))
        assertEquals(AimStep.Wait,aim.read(wrong,route))
        assertTrue(aim.read(wrong,route) is AimStep.Turn)
        repeat(3) { assertEquals(AimStep.Wait,aim.read(frame,route)) }
        assertEquals(AimStep.Locked,aim.read(frame,route))
        assertFalse(PoolAutoAim.resolved(.08,390))
        assertNull(PoolAutoStroke.selector(pixels,V.ZERO))
    }

    @Test fun longRotationOnASlowTableTapersAndVerifiesTheFinalLine() {
        val aim=PoolAutoAim()
        var angle=137.22 // 132.78 degrees to go
        var longest=0.0
        var last=0.0
        repeat(80) {
            val d=frame.copy(ui=frame.ui.copy(aimAngle=angle,cueAngle=angle))
            when (val step=aim.read(d,route)) {
                is AimStep.Turn -> {
                    val command=requireNotNull(aim.command)
                    assertTrue((step.path.to-step.path.from).length() in .5..screen.sh*.4)
                    last=kotlin.math.abs(command)
                    longest=maxOf(longest,last)
                    angle+=command*.16
                }
                AimStep.Locked -> {
                    assertTrue(aim.moves in 2..19)
                    assertTrue(longest>42 && last<10)
                    assertEquals(270.0,angle,PoolAutoAim.TOLERANCE)
                    return
                }
                AimStep.Abort -> fail("gave up at $angle after ${aim.moves} turns")
                AimStep.Wait -> Unit
            }
        }
        fail("no lock")
    }

    @Test fun placementDuringSearchRequiresTheLeftTimerAndFreshFramesAgain() {
        val d=frame.copy(positionsOnly=true)
        val trace=PoolPlayTrace(time)
        lab.trace=trace
        clock.left=false
        repeat(4) { assertNull(step(d)) }
        clock.left=true
        repeat(12) { if (lab.stageName!="SEARCH") assertNull(step(d)) }
        assertEquals("SEARCH",lab.stageName)
        val handled=d.copy(ui=Indicators(placing=true))
        assertNull(step(handled,stable=false,idle=false))
        assertEquals("WAIT",lab.stageName)
        val events=trace.finish().getJSONArray("events")
        assertEquals("PLACEMENT",events.getJSONObject(events.length()-1).getString("reason"))
        fun read(input:Detection)=JSONObject().also { lab.report(it,input) }.optString("lab_cue")
        assertEquals("PLACING",read(handled))
        assertEquals("AIM_ONLY",read(d.copy(ui=d.ui.copy(aimOnly=true))))
        assertEquals("",read(d))
        clock.left=false
        repeat(6) { assertNull(step(d)) }
        assertEquals("WAIT_TURN",lab.stageName)
        clock.left=true
        repeat(3) { assertNull(step(d)) }
        assertTrue((1..45).firstNotNullOfOrNull { step(d) } is LabAction.Shoot)
        assertEquals(0,memory.trials)
    }

    @Test fun manualPlacementCancelsQueuedRotationBeforeStartingOver() {
        val d=frame.copy(positionsOnly=true,ui=frame.ui.copy(aimAngle=250.0,cueAngle=250.0))
        val queued=requireNotNull((1..60).firstNotNullOfOrNull { step(d) })
        assertTrue(queued is LabAction.Rotate)
        assertNull(step(d.copy(ui=d.ui.copy(placing=true)),moving=true))
        assertFalse(lab.claim(queued,time))
        assertTrue(lab.running)
        val reset=frame.copy(positionsOnly=true,balls=listOf(
            frame.balls.first().copy(center=V(1.0,.74)),frame.balls.last()))
        repeat(3) { assertNull(step(reset)) }
        assertEquals("WAIT",lab.stageName)
        assertNull(step(reset))
        assertEquals("SEARCH",lab.stageName)
        assertTrue((1..60).firstNotNullOfOrNull { step(reset) } is LabAction.Shoot)
    }

    @Test fun slowAimLearnsTheResponseAndStillRequiresOpticalLock() {
        var angle=250.0
        var turns=0
        val anonymous=frame.balls.map { if (it.number==0) it else it.copy(number=null,confidence=.35) }
        repeat(90) {
            val d=frame.copy(balls=anonymous,positionsOnly=true,ui=frame.ui.copy(aimAngle=angle,cueAngle=angle))
            when (val action=step(d,delay=145)) {
                is LabAction.Edit -> fail("ordinary play cannot edit the table")
                is LabAction.Rotate -> {
                    assertTrue(lab.claim(action,time))
                    val report=JSONObject().also(lab::report)
                    val command=report.getDouble("lab_turn_deg")
                    assertEquals("AIM",report.getString("lab_stage"))
                    assertEquals(270.0,report.getDouble("lab_goal_deg"),.001)
                    assertEquals(++turns,report.getInt("lab_turns"))
                    assertTrue((action.path.to-action.path.from).length()<screen.sh*.4)
                    assertTrue(command in .0..42.0)
                    angle+=command*.045
                    lab.delivered(true,time+195)
                }
                is LabAction.Shoot -> {
                    assertTrue(turns in 2..19)
                    assertEquals(270.0,angle,PoolAutoAim.TOLERANCE)
                    assertTrue(lab.running)
                    assertTrue(saved.isEmpty())
                    return
                }
                is LabAction.Spin -> fail("unexpected spin")
                is LabAction.Rack -> fail("unexpected rack on a timed table")
                null -> Unit
            }
        }
        fail(lab.label)
    }

    @Test fun positionPlayTriesDistinctPathsThenWatchesForMovementAndReplans() {
        val d=frame.copy(positionsOnly=true,ui=frame.ui.copy(aimAngle=254.57,cueAngle=254.57))
        val attempts=mutableListOf<LabDrag>()
        repeat(140) {
            val a=step(d,145) ?: return@repeat
            assertTrue(a is LabAction.Rotate)
            val path=(a as LabAction.Rotate).path
            assertEquals(attempts.size,path.retry)
            assertTrue(attempts.none { (path.from-it.from).length()<60 })
            attempts+=path
            assertTrue(lab.claim(a,time))
            lab.delivered(true,time+120)
        }
        assertTrue(lab.running)
        assertEquals(4,attempts.size)
        assertEquals("WAIT_AIM",lab.stageName)
        assertEquals("AIM_RESPONSE",JSONObject().also(lab::report).getString("lab_wait"))
        // A stale or noisy image cannot arm a shot or restart a swipe loop.
        repeat(10) { assertNull(step(d.copy(ui=d.ui.copy(aimAngle=254.62)))) }
        assertNull(step(frame.copy(positionsOnly=true)))
        assertEquals("WAIT",lab.stageName)
        repeat(3) { assertNull(step(frame.copy(positionsOnly=true))) }
        assertEquals("WAIT",lab.stageName)
        assertTrue((1..60).firstNotNullOfOrNull { step(frame.copy(positionsOnly=true)) } is LabAction.Shoot)
        assertTrue(saved.isEmpty())
    }

    @Test fun delayedAimResponseAfterTwoSilentDragsCanLockWithoutRestartingTheSession() {
        val d=frame.copy(positionsOnly=true,ui=frame.ui.copy(aimAngle=254.57,cueAngle=254.57))
        var turns=0
        repeat(70) {
            val a=step(if (turns<3) d else frame.copy(positionsOnly=true),145) ?: return@repeat
            if (a is LabAction.Shoot) {
                assertEquals(3,turns)
                assertTrue(lab.running)
                return
            }
            assertTrue(a is LabAction.Rotate)
            assertTrue(lab.claim(a,time))
            lab.delivered(true,time+140)
            turns++
        }
        fail(lab.label)
    }

    @Test fun twoUnansweredSwipesStopWithoutShootingAndPreserveTheReason() {
        val d=frame.copy(ui=frame.ui.copy(aimAngle=269.0,cueAngle=269.0))
        var moves=0
        repeat(45) {
            val action=step(d) ?: return@repeat
            assertTrue(action is LabAction.Rotate)
            assertTrue(lab.claim(action,time))
            moves++
            lab.delivered(true,time)
        }
        assertEquals(2,moves)
        assertFalse(lab.running)
        lab.stop("closed")
        assertEquals(LabStop.NO_RESPONSE,lab.stopCode)
        val report=PoolClipTrace().finish(JSONObject(),lab.stopCode)
        assertEquals("NO_RESPONSE",report.getString("lab_stop"))
        assertFalse(PoolClipTrace().finish(JSONObject()).has("lab_stop"))
        assertTrue(saved.isEmpty())
    }

    @Test fun paintedExitAcrossTheNextDiskOnlyRelaxesRotation() {
        // 389 px cloth, the exit stub crossed two neighbouring outlines.
        val b=Bounds(122,136,901,525)
        fun disk(x:Int,y:Int)=Reading(null,b.point(x.toDouble(),y.toDouble()),.0295,.35)
        val rear=disk(749,333)
        val balls=listOf(disk(617,303).copy(number=0,confidence=.98),disk(728,320),rear)
        val guide=WhiteContact(1,b.point(705.0,311.0),null,V.direction(18.4))
        val before=frame.copy(table=b,balls=balls,positionsOnly=true,
            ui=frame.ui.copy(aimAngle=4.95,cueAngle=5.0,contact=guide.centre,guide=guide))
        val now=before.copy(balls=balls.dropLast(1)+disk(749,329),ui=before.ui.copy(guide=null))
        assertEquals(2,matchingDisk(now,rear,before))
        assertNull(matchingDisk(now,rear))
        assertNull(matchingDisk(now,rear,before.copy(ui=now.ui)))
        assertNull(matchingDisk(now.copy(balls=balls.dropLast(1)+disk(749,325)),rear,before))
        assertNull(matchingDisk(now.copy(balls=now.balls+disk(749,331)),rear,before))
    }

    @Test fun delayedStreamAndBriefGuideLossDoNotIssueAnotherDragOrShoot() {
        val initial=frame.copy(positionsOnly=true,balls=listOf(frame.balls[0],frame.balls[1].copy(number=null)),
            ui=frame.ui.copy(aimAngle=250.0,cueAngle=250.0))
        val action=(0..59).firstNotNullOfOrNull { step(initial) } as LabAction.Rotate
        assertTrue(lab.claim(action,time))
        lab.delivered(true,time)
        repeat(3) { assertNull(step(initial,delay=150)) }
        assertNull(step(initial.copy(ui=initial.ui.copy(aimAngle=null)),delay=110,stable=false))
        assertTrue(lab.running)
        val changed=initial.copy(ui=frame.ui)
        repeat(3) { assertNull(step(changed,delay=140)) }
        assertTrue((1..10).firstNotNullOfOrNull { step(changed) } is LabAction.Shoot)
    }

    @Test fun outlineNearRingWithoutExitReplansFromScratchAndNeverPermitsADrag() {
        val target=frame.balls.last().copy(number=null,confidence=.35)
        val original=frame.copy(positionsOnly=true,balls=listOf(frame.balls.first(),target))
        repeat(30) {
            if (lab.stageName!="AIM") assertNull(step(original))
        }
        assertEquals("AIM",lab.stageName)
        val drift=original.copy(balls=listOf(original.balls.first(),target.copy(center=V(1.013,.25))))
        assertNull(step(drift))
        assertEquals("WAIT",lab.stageName)
        repeat(3) {
            assertNull(step(original))
            assertEquals("WAIT",lab.stageName)
        }
        assertTrue((1..40).firstNotNullOfOrNull { step(original) } is LabAction.Shoot)
    }

    @Test fun onlyAShaftCoveredObjectGetsExtraRoomWhileTurning() {
        val disk=Reading(null,V(1.0,.93),.03,.35)
        val before=frame.copy(positionsOnly=true,balls=frame.balls+disk)
        val shifted=disk.copy(center=disk.center+V(.015,0.0))
        val now=before.copy(balls=frame.balls+shifted)
        assertEquals(2,matchingDisk(now,disk,before))
        assertNull(matchingDisk(now,disk)) // strict target and final forecast
        assertNull(matchingDisk(now.copy(balls=now.balls+shifted),disk,before))
        assertNull(matchingDisk(now.copy(balls=frame.balls+disk.copy(center=V(1.02,.93))),disk,before))
        val uncovered=disk.copy(center=V(1.25,.93))
        assertNull(matchingDisk(now.copy(balls=frame.balls+uncovered.copy(center=V(1.265,.93))),uncovered,before))
        val white=frame.balls.first()
        assertNull(matchingDisk(now.copy(balls=listOf(white.copy(center=V(1.015,.84)))),white,before))
    }

    @Test fun anInterruptedContactCannotCompleteTheQuietWindow() {
        val aim=PoolAutoAim()
        repeat(3) { assertEquals(AimStep.Wait,aim.read(frame,route)) }
        assertEquals(AimStep.Wait,aim.read(frame.copy(ui=frame.ui.copy(contact=null)),route))
        repeat(2) { assertEquals(AimStep.Wait,aim.read(frame,route)) }
        assertEquals(AimStep.Locked,aim.read(frame,route))
    }

    @Test fun staleOrStoppedOrLostFramesCannotDispatch() {
        val a=shoot()
        assertFalse(lab.claim(a,time+201))
        lab.stop("stop")
        assertFalse(lab.claim(a,time))
        lab.interrupt()
        lab.interrupt()
        assertEquals("INTERRUPTED",results.single().reason)
        assertEquals(0,memory.trials)
    }

    @Test fun unreadableDuringRotationDisarmsPermanently() {
        val wrong=frame.copy(ui=frame.ui.copy(aimAngle=255.0))
        val action=generateSequence { step(wrong) ?: Unit }.take(50).filterIsInstance<LabAction.Rotate>().first()
        assertTrue(lab.claim(action,time))
        step(null)
        lab.delivered(true,time)
        assertFalse(lab.running)
        assertNull(step())
        assertTrue(saved.isEmpty())
    }

    @Test fun frozenTrialSeparatesErrorsAndExportsSummaryWithoutPhotos() {
        val a=shoot()
        val t=saved.single()
        assertTrue(a.plan.endY-a.plan.y<=a.plan.spanPx*.75)
        assertTrue(lab.claim(a,time))
        assertFalse(lab.claim(a,time))
        lab.delivered(true,time)
        val bad=result(t)
        bad.getJSONObject("observations").put("aim_deg",271.0)
        assertEquals("CONTROL",t.evaluate(bad).reason)
        assertEquals("VISION",t.evaluate(result(t).put("failed_cases","uncertain")).reason)
        val shot=result(t)
        assertTrue(lab.complete(shot))
        assertFalse(lab.complete(shot))
        val clip=PoolClipTrace()
        clip.shot(shot,1000)
        val exported=clip.finish(JSONObject()).getJSONArray("shot_records").getJSONObject(0).getJSONObject("lab")
        assertEquals(t.id,exported.getString("id"))
        assertEquals("OK",exported.getJSONObject("evaluation").getString("status"))
        assertFalse(exported.has("samples"))
        assertFalse(exported.has("photo"))
        assertTrue(lab.running)
        val b=shoot()
        assertTrue(lab.claim(b,time))
        lab.delivered(true,time)
        assertTrue(lab.complete(result(saved.last())))
        assertEquals(2,memory.trials)
        assertFalse(lab.running)
    }

    @Test fun noSafeFirstContactWatchesForNewEvidenceWithoutGesturesOrTerminalStop() {
        val d=frame.copy(positionsOnly=true)
        val blocked=d.copy(ui=d.ui.copy(prohibited=d.ui.contact))
        repeat(35) { assertNull(step(blocked)) }
        assertTrue(lab.running)
        assertEquals("WAIT_ROUTE",lab.stageName)
        assertEquals("NO_SAFE_ROUTE",JSONObject().also(lab::report).getString("lab_wait"))
        repeat(160) { assertNull(step(d)) }
        assertEquals("WAIT_ROUTE",lab.stageName)
        val alternate=d.copy(balls=d.balls+Reading(null,V(.39,.34),.03,.35))
        assertNull(step(alternate))
        assertEquals("WAIT",lab.stageName)
        assertTrue((1..60).firstNotNullOfOrNull { step(alternate) } is LabAction.Rotate)
        assertTrue(saved.isEmpty())
    }

    @Test fun continuousPracticeReacquiresAfterAnOversizedFineCorrection() {
        fun at(angle:Double)=frame.copy(positionsOnly=true,
            ui=frame.ui.copy(aimAngle=angle,cueAngle=angle))
        val aim=PoolAutoAim()
        val near=at(269.7)
        assertEquals(AimStep.Wait,aim.read(near,270.0,1,recoverOversteer=true))
        assertTrue(aim.read(near,270.0,1,recoverOversteer=true) is AimStep.Turn)
        val command=requireNotNull(aim.command)
        assertTrue(kotlin.math.abs(command)<2.0)
        val overshot=at(245.3)
        assertEquals(AimStep.Wait,aim.read(overshot,270.0,1,recoverOversteer=true))
        var rejected=false
        assertEquals(AimStep.Wait,aim.read(overshot,270.0,1,delivered=true,recoverOversteer=true,
            onResponse={ _,learned,_,_ -> rejected=!learned }))
        assertTrue(rejected)
        assertNull(aim.sensitivity)
        assertEquals(AimStep.Wait,aim.read(overshot,270.0,1,recoverOversteer=true))
        assertTrue(aim.read(overshot,270.0,1,recoverOversteer=true) is AimStep.Turn)
        assertTrue(requireNotNull(aim.command)>0)
    }

    @Test fun quietFineCorrectionDoesNotJumpSixDegreesOnFirstRetry() {
        val d=frame.copy(positionsOnly=true,ui=frame.ui.copy(aimAngle=269.1,cueAngle=269.1))
        val aim=PoolAutoAim()
        repeat(2) {
            assertEquals(AimStep.Wait,aim.read(d,270.0,1))
            assertTrue(aim.read(d,270.0,1) is AimStep.Turn)
        }
        assertEquals(1,aim.retries)
        assertEquals(2.0,requireNotNull(aim.command),.001)
    }
}
