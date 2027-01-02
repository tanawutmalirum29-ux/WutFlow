package com.wutflow.app.pool

import com.wutflow.app.pool.PoolAssistAim.State
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class PoolAssistAimTest {
    private val screen=LabScreen(1024,576,1920,1080)
    private val cue=Reading(0,V(1.0,.84),.03,.97)
    private val target=Reading(null,V(1.0,.25),.03,.35)
    private val rest=Bounds(39,195,43,474)
    private val d=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,listOf(cue,target),
        Indicators(270.0,270.0,V(1.0,.31),spin=V.ZERO,meter=rest,pull=0.0),positionsOnly=true)
    private val a=PoolAssistAim()
    private var now=1000L
    private fun frame(board:Detection=d)=AssistFrame(screen,now,board,true,true)
    private fun tap(point:V)=a.tap(screen.project(GuideInk.pixel(d.table,point)),now)
    private fun start(board:Detection=d) {
        a.start(frame(board),75,now)
        assertEquals(State.SELECT_BALL,a.state)
    }
    private fun choose(board:Detection=d) {
        start(board)
        tap(target.center)
        tap(d.pockets[1])
        assertEquals(State.CALCULATING,a.state)
        assertFalse(a.selecting)
    }
    private fun solve() {
        val job=requireNotNull(a.work)
        assertEquals(if(job.verify)a.plannedPower else 75,job.percent)
        a.solved(job,job.solve(PoolCourse.baseline,PullHistory(),PoolExpertModel()),now)
    }
    private fun observe(board:Detection=d,delay:Long=100,signal:PoolTurnGuard.Signal=PoolTurnGuard.Signal.LEFT):AssistTurn? {
        now+=delay
        return a.observe(frame(board),signal,now)
    }
    private fun rotated(angle:Double)=d.copy(ui=d.ui.copy(aimAngle=angle,cueAngle=angle,contact=null))
    private fun turn():AssistTurn {
        val board=rotated(250.0)
        choose(board)
        solve()
        assertEquals(State.AIMING,a.state)
        assertNull(observe(board))
        return requireNotNull(observe(board))
    }

    @Test fun oneTapChoosesALivePocketAndStillNeedsVerification() {
        a.start(frame(),75,now,choosePocket=true)
        tap(cue.center)
        assertNull(a.work)
        tap(target.center)
        assertEquals(State.CALCULATING,a.state)
        assertNull(a.hole)
        assertTrue(a.blocksShot)
        assertNull(observe())
        assertEquals(State.CALCULATING,a.state)
        solve()
        assertEquals(State.AIMING,a.state)
        assertEquals(d.pockets[1],a.hole)
        assertEquals(target,a.ball)
        assertTrue(a.blocksShot)
        a.reset()
        start()
        tap(target.center)
        assertEquals(State.SELECT_POCKET,a.state)
        assertNull(a.work)
        tap(d.pockets[2])
        assertEquals(2,requireNotNull(a.work).pocket)
    }

    @Test fun cancelledPocketSearchCannotRearmOrReplaceASelection() {
        a.start(frame(),75,now,choosePocket=true)
        tap(target.center)
        val stale=requireNotNull(a.work)
        a.reset(State.CANCELLED)
        start()
        tap(target.center)
        val result=stale.solve(PoolCourse.baseline,PullHistory(),PoolExpertModel())
        assertNotNull(result)
        a.solved(stale,result,now)
        assertEquals(State.SELECT_POCKET,a.state)
        assertNull(a.hole)
        assertNull(a.work)
    }

    @Test fun manualRequestWaitsForMatchingFreshObservationsAfterTheStripTap() {
        a.requestManual(now)
        assertTrue(a.blocksShot)
        assertFalse(a.selecting)
        fun read(f:AssistFrame?)=a.acquire(f,PoolTurnGuard.Signal.UNKNOWN,now)
        assertFalse(read(frame()))
        now+=120
        assertFalse(read(null))
        now+=120
        assertFalse(read(frame().copy(stable=false)))
        now+=120
        assertFalse(read(frame(d.copy(balls=listOf(cue,target.copy(remembered=true))))))
        assertEquals("รอตำแหน่งลูกจากภาพใหม่",a.label)
        now+=120
        assertFalse(read(frame()))
        now+=120
        val changed=d.copy(balls=listOf(cue,target.copy(center=V(.8,.3))))
        assertFalse(read(frame(changed)))
        assertFalse(read(frame(changed)))
        now+=120
        assertTrue(read(frame(changed)))
        assertFalse(read(frame(changed)))
        assertNull(a.turnFrame)
        assertNull(a.work)
        start(changed)
    }

    @Test fun manualRequestCannotOutliveTimeoutCancellationOrOpponentTurn() {
        for (stop in 0..2) {
            a.requestManual(now)
            now+=120
            assertFalse(a.acquire(frame(),PoolTurnGuard.Signal.UNKNOWN,now))
            when (stop) {
                0 -> a.checkTime(now+2000)
                1 -> a.reset(State.CANCELLED)
                else -> assertFalse(a.acquire(frame(),PoolTurnGuard.Signal.RIGHT,now))
            }
            now+=120
            assertFalse(a.acquire(frame(),PoolTurnGuard.Signal.UNKNOWN,now))
            assertFalse(a.active)
            assertFalse(a.blocksShot)
        }
    }

    private fun editorSample(board:Detection):AssistTurn? {
        now+=120
        return a.observe(frame(board).copy(editor=true),PoolTurnGuard.Signal.UNKNOWN,now)
    }

    @Test fun aLivePracticePickerAndFiniteSolveCanOutlastTheOldCutoffs() {
        a.start(frame().copy(editor=true),75,now)
        tap(target.center)
        repeat(270) { assertNull(editorSample(d)) }
        assertEquals(State.SELECT_POCKET,a.state)
        tap(d.pockets[1])
        val job=requireNotNull(a.work)
        repeat(165) { assertNull(editorSample(d)) }
        assertSame(job,a.work)
        assertTrue(a.blocksShot)
        solve()
        assertEquals(State.AIMING,a.state)
        a.checkTime(now+801)
        assertFalse(a.active)
    }

    @Test fun aLostPickerOrANonPracticeScreenStillExpires() {
        a.start(frame().copy(editor=true),75,now)
        tap(target.center)
        a.checkTime(now+1801)
        assertFalse(a.active)
        start()
        repeat(305) { assertNull(observe()) }
        assertFalse(a.active)
    }

    private fun editorTurn():AssistTurn {
        val board=rotated(250.0)
        choose(board)
        solve()
        repeat(2) { assertNull(editorSample(board)) }
        return requireNotNull(editorSample(board))
    }

    @Test fun onlyAnUnselectedRecessedCornerBehindTheStickMayCrossTheSeam() {
        val holes=listOf(V(-.020,-.014),V(1.0,-.04),V(2.02,-.014),
            V(-.020,1.02),V(1.0,1.04),V(2.02,1.016))
        val board=rotated(75.4).copy(pockets=holes,balls=listOf(cue.copy(center=V(.113,.524)),target))
        val hidden=listOf(V(.0046,-.022))+holes.drop(1)
        val before=frame(board).copy(editor=true)
        val after=frame(board.copy(pockets=hidden.reversed())).copy(editor=true)
        assertTrue(before.sameBoard(after,turnPocket=holes[1]))
        assertFalse(before.sameBoard(after,turnPocket=holes[0]))
        assertFalse(before.sameBoard(after))
        assertFalse(before.sameBoard(after.copy(editor=false),turnPocket=holes[1]))
        val other=rotated(45.0).ui
        assertFalse(before.copy(d=board.copy(ui=other)).sameBoard(
            after.copy(d=after.d.copy(ui=other)),turnPocket=holes[1]))
        val moved=after.d.copy(balls=after.d.balls.map { it.copy(center=it.center+V(.04,.0)) })
        assertFalse(before.sameBoard(after.copy(d=moved),turnPocket=holes[1]))
    }

    @Test fun theSelectedCornerCanOnlySupplyHeadingFeedbackDuringTheExistingDrag() {
        val holes=listOf(V(-.020,-.014),V(1.0,-.04),V(2.02,-.014),
            V(-.020,1.02),V(1.0,1.04),V(2.02,1.016))
        val board=rotated(146.0).copy(pockets=holes,
            balls=listOf(cue.copy(center=V(.113,.524)),target.copy(center=V(.994,.506))))
        val start=frame(board).copy(editor=true)
        a.start(start,75,now)
        tap(board.balls.last().center)
        tap(holes.first())
        solve()
        val turn=(1..4).firstNotNullOf { editorSample(board) }
        assertNotNull(turn.drag.sweep)
        val mask=board.copy(ui=rotated(75.4).ui,pockets=listOf(V(.0046,-.022))+holes.drop(1))
        val covered=frame(mask).copy(editor=true)
        assertTrue(start.shaftMasksSelection(covered,holes[0]))
        assertFalse(start.shaftMasksSelection(covered,holes[1]))
        assertFalse(start.shaftMasksSelection(covered.copy(stable=false),holes[0]))
        assertFalse(start.shaftMasksSelection(covered.copy(d=mask.copy(ui=board.ui)),holes[0]))
        repeat(8) {
            assertNull(editorSample(mask))
            assertTrue(a.owns(turn))
            assertEquals(now,a.turnFrame?.at)
            assertEquals(holes[0],a.hole)
            assertTrue(a.blocksShot)
            assertNull(a.work)
        }
        a.delivered(turn,true,now)
        assertNull(editorSample(mask))
        assertNull(a.turnFrame)
        assertTrue(a.blocksShot)
        assertNull(a.work)
        assertTrue(a.waitingForEditor)
    }

    @Test fun anUnconfirmableCutIsReadTwiceThenExcludedWithoutAuthorisingW() {
        choose()
        solve()
        val ambiguous=d.copy(ui=d.ui.copy(contact=V(1.08,.31)))
        repeat(3) { assertNull(editorSample(ambiguous)) }
        assertTrue(a.blocksShot)
        assertNull(a.work)
        repeat(3) { if (a.work==null) assertNull(editorSample(ambiguous)) }
        assertEquals(State.CALCULATING,a.state)
        assertFalse(requireNotNull(a.work).verify)
        assertEquals("LOCK_MISSED",a.traceState(now).getString("reason"))
        assertTrue(a.blocksShot)
    }

    @Test fun aNearKickNeedsSuccessfulUpFreshLockAndAProvenPower() {
        val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
            V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
        val board=rotated(270.0).copy(pockets=holes,
            balls=listOf(cue.copy(center=V(.241,.478)),target.copy(center=V(1.03,.396))))
        // The former -0.30° repair needed a non-preset force. With four
        // levels both off-centre paths must re-aim rather than authorize W.
        for ((delta,ok) in listOf(-.30 to false,.30 to true,-.30 to true,0.0 to true)) {
            a.reset()
            a.start(frame(board).copy(editor=true),75,now)
            tap(board.balls[1].center)
            tap(holes[4])
            solve()
            assertEquals("kick",a.routeKind)
            val goal=a.traceState(now).getDouble("goal_deg")
            val turn=(1..4).firstNotNullOf { editorSample(board) }
            assertTrue(a.canCheckKick(turn))
            val angle=goal+delta
            val view=board.copy(ui=rotated(angle).ui)
            val measured=view.copy(ui=view.ui.copy(contact=requireNotNull(PoolFocus.direction(view)).path.last()))
            assertNull(editorSample(measured))
            a.checkKick(turn,angle)
            assertFalse(a.canCheckKick(turn))
            a.delivered(turn,ok,now)
            assertEquals(if (ok) 1 else 0,a.traceState(now).getInt("turns_completed"))
            assertTrue(a.traceState(now).getInt("search_simulations")>0)
            if (!ok) {
                assertEquals(State.FAILED,a.state)
                assertEquals("GESTURE_CANCELLED",a.traceState(now).getString("reason"))
                assertNull(a.work)
                continue
            }
            repeat(3) {
                assertNull(editorSample(measured))
                assertTrue(a.blocksShot)
                assertNull(a.work)
            }
            assertNull(editorSample(measured))
            val job=requireNotNull(a.work)
            assertTrue(job.verify)
            assertEquals(4,job.pocket)
            solve()
            if (delta!=0.0) {
                assertNull(job.solution)
                assertEquals(State.AIMING,a.state)
                assertEquals(goal,a.traceState(now).getDouble("goal_deg"),1e-8)
                assertTrue(a.blocksShot)
            } else {
                assertNotNull(job.solution)
                assertTrue(requireNotNull(job.solution).percent in WP_QUICK_POWER_LEVELS)
                assertEquals(State.READY,a.state)
                assertEquals(angle,a.traceState(now).getDouble("goal_deg"),1e-8)
                assertFalse(a.blocksShot)
            }
        }
    }

    @Test fun exactPreviewScratchBlocksWAndRechecksOnceBeforeSearchingAnotherHeading() {
        choose()
        solve()
        fun lock() {
            repeat(6) { if (a.work==null) assertNull(editorSample(d)) }
            assertTrue(requireNotNull(a.work).verify)
            solve()
            assertEquals(State.READY,a.state)
        }
        lock()
        val focus=requireNotNull(PoolPreview(PoolCourse.baseline).update(d,a.plannedPower,null,PullHistory(),null,exact=true))
        val plan=requireNotNull(focus.board)
        val scratch=focus.copy(board=plan.copy(lines=plan.lines.map { if (it.cue) it.copy(potted=true) else it }))
        assertEquals(true,a.previewAgrees(d,focus))
        assertEquals(false,a.previewAgrees(d,scratch))
        a.replanPrediction(frame().copy(editor=true),now)
        assertTrue(a.blocksShot)
        assertEquals(State.VERIFYING,a.state)
        assertNull(a.work)
        lock()
        a.replanPrediction(frame().copy(editor=true),now)
        assertTrue(a.blocksShot)
        assertEquals(State.CALCULATING,a.state)
        assertFalse(requireNotNull(a.work).verify)
    }

    @Test fun aShortRayNeedsBothTheCurrentShaftAndThePaintedTargetExit() {
        val ring=V(1.0,.31)
        val guide=WhiteContact(1,ring,null,V(.0,-1.0))
        val view=d.copy(balls=listOf(cue.copy(center=V(1.0,.39)),target),ui=d.ui.copy(guide=guide))
        fun lock(ui:Indicators):AimStep {
            val motor=PoolAutoAim()
            return (1..4).map {
                motor.read(view.copy(ui=ui),270.0,1,shortCut=true,sharedAssist=true)
            }.last()
        }
        assertEquals(AimStep.Locked,lock(view.ui))
        assertNotEquals(AimStep.Locked,lock(view.ui.copy(guide=null)))
        assertNotEquals(AimStep.Locked,lock(view.ui.copy(guide=guide.copy(objectExit=null))))
        assertNotEquals(AimStep.Locked,lock(view.ui.copy(cueAngle=null)))
        assertNotEquals(AimStep.Locked,lock(view.ui.copy(prohibited=ring)))
    }

    @Test fun anUnsafePreviewCanRequestOneSubToleranceCorrectionThenNeedsNewProgress() {
        choose()
        solve()
        val angle=270.12
        val ring=cue.center+V.direction(angle)*.53
        val guide=WhiteContact(1,ring,null,(target.center-ring).unit())
        val actual=d.copy(ui=d.ui.copy(aimAngle=angle,cueAngle=angle,contact=ring,guide=guide))
        repeat(2) { assertNull(editorSample(actual)) }
        val editor=frame(actual).copy(editor=true)
        a.replanPrediction(editor,now,exhausted=angle)
        assertEquals(State.AIMING,a.state)
        assertTrue(a.blocksShot)
        val turn=(1..5).firstNotNullOf { editorSample(actual) }
        assertTrue(requireNotNull(turn.drag.sweep).turn in -.2..-.02)
        a.delivered(turn,true,now)
        a.replanPrediction(frame(actual).copy(editor=true),now,exhausted=angle)
        assertEquals(State.CALCULATING,a.state)
        assertFalse(requireNotNull(a.work).verify)
        assertTrue(a.blocksShot)
    }

    @Test fun aNearRealGuideCanBeVerifiedWithoutForcingAnotherTurn() {
        choose()
        solve()
        val delta=.28
        val angle=270.0+delta
        val ring=cue.center+V.direction(angle)*.53
        val guide=WhiteContact(1,ring,null,(target.center-ring).unit())
        val actual=d.copy(ui=d.ui.copy(aimAngle=angle,cueAngle=angle,contact=ring,guide=guide))
        repeat(7) { if(a.work==null) assertNull(editorSample(actual)) }
        assertTrue(a.blocksShot)
        val verify=requireNotNull(a.work)
        assertTrue(verify.verify)
        assertEquals(angle,requireNotNull(verify.frame.ui.aimAngle),.0)
        solve()
        assertEquals(State.READY,a.state)
        assertEquals(angle,a.traceState(now).getDouble("goal_deg"),.0)
        assertEquals(1,a.traceState(now).getInt("pocket_slot"))
    }

    @Test fun failedSearchRetainsOnlyTheGeometricPocketSlot() {
        val shuffled=d.copy(pockets=d.pockets.reversed())
        choose(shuffled)
        assertEquals(4,requireNotNull(a.work).pocket)
        a.solved(requireNotNull(a.work),null,now)
        assertEquals(State.FAILED,a.state)
        assertNull(a.hole)
        assertEquals(1,a.traceState(now).getInt("pocket_slot"))
    }

    @Test fun editorRecoversFromOneMissingFrameButNeverAuthorisesAStaleSwipe() {
        val turn=editorTurn()
        now+=90
        assertNull(a.observe(null,PoolTurnGuard.Signal.UNKNOWN,now))
        assertTrue(a.waitingForEditor)
        assertEquals("NO_FRAME",a.traceState(now).getString("reason"))
        assertNull(a.turnFrame)
        assertNull(editorSample(rotated(250.0)))
        assertNull(a.turnFrame)
        assertNull(editorSample(rotated(250.0)))
        assertEquals(now,a.turnFrame?.at)
        assertTrue(a.owns(turn))
        observe(signal=PoolTurnGuard.Signal.RIGHT)
        assertFalse(a.owns(turn))
        assertEquals(State.FAILED,a.state)
        val failure=a.traceState(now)
        assertEquals("AIMING",failure.getString("from_state"))
        assertTrue(failure.has("goal_deg"))
        assertNull(a.turnFrame)
    }

    @Test fun editorRefitsOnlyOneSmallOpticalShiftAndOnlyAfterTwoStableReads() {
        val board=d.copy(pockets=d.pockets.map { V(it.x+(it.x-1)*.020,it.y+(it.y-.5)*.050) })
        val corner=board.copy(pockets=board.pockets.mapIndexed { i,p -> if(i==5)p-V(.014,.0) else p })
        val ring=board.copy(balls=listOf(cue,target.copy(center=target.center+V(.011,.0))))
        for (adjusted in listOf(corner,ring)) {
            a.start(frame(board).copy(editor=true),75,now)
            assertNull(editorSample(adjusted))
            assertEquals("ตรวจตำแหน่งลูกและหลุม",a.label)
            tap(target.center)
            assertNull(a.ball)
            assertNull(editorSample(adjusted))
            assertTrue(a.selecting)
            assertEquals("เลือกลูกบอล",a.label)
            assertEquals("REFIT",a.traceState(now).getString("reason"))
            val newFit=adjusted.copy(balls=listOf(cue,target.copy(center=V(.75,.25))))
            assertNull(editorSample(newFit))
            assertNull(a.work)
            assertNull(editorSample(newFit))
            assertEquals(State.SELECT_BALL,a.state)
            assertNull(a.ball)
            a.reset()
        }
        val origin=frame(board).copy(editor=true)
        val next=frame(corner).copy(editor=true)
        assertFalse(origin.editorRefit(next,board.pockets[5]))
        assertFalse(origin.editorRefit(next.copy(editor=false),null))
        assertFalse(origin.editorRefit(next.copy(stable=false),null))
    }

    @Test fun verificationDriftDropsOnlyTheOldSolveAndRequiresANewOpticalLock() {
        choose()
        solve()
        repeat(6) { if (a.work==null) assertNull(editorSample(d)) }
        val old=requireNotNull(a.work)
        assertTrue(old.verify)
        assertNull(editorSample(rotated(269.4)))
        assertNull(a.work)
        assertEquals("ANGLE_DRIFT",a.traceState(now).getString("reason"))
        a.solved(old,270.0,now)
        assertEquals(State.AIMING,a.state)
        assertTrue(a.blocksShot)
        repeat(6) { if (a.work==null) assertNull(editorSample(d)) }
        assertTrue(requireNotNull(a.work).verify)
        solve()
        assertEquals(State.READY,a.state)
    }

    @Test fun editorWaitsThroughABlinkAndCorrectsTheResidualOnTheOriginalBoard() {
        val near=rotated(269.0)
        for (gap in listOf(near.copy(ui=near.ui.copy(aimAngle=null)),
            near.copy(ui=near.ui.copy(cueAngle=null)), near.copy(pockets=near.pockets.dropLast(1)),
            near.copy(balls=listOf(cue,target.copy(remembered=true))),
            near.copy(balls=near.balls+target.copy(center=V(1.1,.2))))) {
            val turn=editorTurn()
            assertTrue(a.manualTurning)
            assertNull(editorSample(gap))
            assertTrue(a.blocksShot)
            assertTrue(a.owns(turn))
            assertNull(a.turnFrame)
            assertNull(editorSample(near))
            assertNull(a.turnFrame)
            assertNull(editorSample(near))
            assertEquals(now,a.turnFrame?.at)
            a.delivered(turn,true,now)
            assertNull(editorSample(near))
            val next=requireNotNull(editorSample(near))
            assertTrue(requireNotNull(next.drag.sweep).turn>0)
            assertEquals(target,a.ball)
            assertEquals(d.pockets[1],a.hole)
            assertTrue(a.blocksShot)
            assertNull(a.work)
            a.reset()
        }
    }

    @Test fun editorRecheckDoesNotExtendDeadlineOrMaskRealChanges() {
        val blink=d.copy(ui=d.ui.copy(cueAngle=null))
        for (stop in listOf(d.copy(ui=d.ui.copy(placing=true)),d.copy(ui=d.ui.copy(pull=.2)),
            d.copy(ui=d.ui.copy(spin=V(.2,.0))),
            d.copy(balls=listOf(cue,target.copy(center=V(.6,.3)))),
            d.copy(balls=listOf(cue.copy(center=V(1.3,.7)),target)))) {
            val turn=editorTurn()
            assertNull(editorSample(blink))
            assertNull(editorSample(stop))
            assertFalse(a.owns(turn))
            assertFalse(a.active)
            a.delivered(turn,true,now)
            assertNull(a.work)
        }
        val timed=editorTurn()
        repeat(7) { assertNull(editorSample(blink)) }
        assertFalse(a.owns(timed))
        assertFalse(a.active)
        for (signal in PoolTurnGuard.Signal.entries) {
            val turn=editorTurn()
            assertNull(editorSample(blink))
            now+=120
            assertNull(a.observe(frame().copy(editor=signal!=PoolTurnGuard.Signal.UNKNOWN),signal,now))
            assertFalse(a.owns(turn))
            assertFalse(a.active)
        }
    }

    @Test fun cushionEvidenceIsEditorOnlyAndCannotLockOrTriggerABlindSecondStroke() {
        val board=d.copy(balls=listOf(cue.copy(center=V(1.0,.94)),target),
            ui=d.ui.copy(cueAngle=90.0,aimAngle=null,contact=null))
        fun nearEdge()=frame(board).copy(editor=true,shortRail=true)
        assertFalse(frame(board).copy(editor=true).usable())
        assertFalse(nearEdge().copy(editor=false).usable())
        assertFalse(nearEdge().copy(idle=false).usable())
        assertFalse(nearEdge().copy(d=board.copy(ui=board.ui.copy(placing=true))).usable())
        assertTrue(nearEdge().usable())
        a.start(nearEdge(),75,now)
        tap(target.center)
        tap(d.pockets[1])
        solve()
        fun read():AssistTurn? {
            now+=120
            return a.observe(nearEdge(),PoolTurnGuard.Signal.UNKNOWN,now)
        }
        assertNull(read())
        val command=requireNotNull(read())
        assertNull(a.turnFrame)
        assertTrue(a.blocksShot)
        assertFalse(a.traceState(now).has("actual_deg"))
        assertTrue(a.traceState(now).getBoolean("short_rail"))
        assertNull(board.ui.aimAngle)
        a.delivered(command,true,now)
        repeat(8) { assertNull(read()) }
        assertEquals(State.FAILED,a.state)
        assertNull(a.work)
    }

    @Test fun ignoresWhiteAndEmptyAllowsChangingUnnumberedBallAndAllSixPockets() {
        val other=target.copy(center=V(.4,.6))
        val board=d.copy(balls=d.balls+other)
        for (i in d.pockets.indices) {
            start(board)
            tap(cue.center)
            tap(V(.5,.5))
            tap(d.pockets[i])
            assertEquals(State.SELECT_BALL,a.state)
            tap(other.center)
            assertEquals(other,a.ball)
            tap(target.center)
            assertEquals(target,a.ball)
            assertEquals(State.SELECT_POCKET,a.state)
            tap(V(.5,.5))
            assertTrue(a.selecting)
            tap(d.pockets[i])
            assertEquals(i,a.work?.pocket)
            assertEquals(1,a.work?.target)
            assertTrue(a.blocksShot)
            a.reset()
        }
    }

    @Test fun newManualForceReplansTheSameNominatedBallAndPocket() {
        choose()
        val old=requireNotNull(a.work)
        a.changeManualPower(50,now)
        val updated=requireNotNull(a.work)
        assertNotSame(old,updated)
        assertEquals(old.target,updated.target)
        assertEquals(old.pocket,updated.pocket)
        assertEquals(50,updated.percent)
        assertTrue(a.blocksShot)
        a.solved(old,270.0,now)
        assertSame(updated,a.work)
    }

    @Test fun blockedOrWrongPocketCannotFallBackToAnOpenRouteOrChangePower() {
        for (y in listOf(.55,.12)) {
            val blocked=d.copy(balls=d.balls+target.copy(center=V(1.0,y)))
            choose(blocked)
            solve()
            assertEquals("ไม่พบวิถีที่ลงหลุมนี้อย่างปลอดภัย",a.label)
            assertFalse(a.active)
            assertNull(a.hole)
        }
        for (i in listOf(3,4,5))
            assertNull(DirectShot(d,1,i,75).solve(PoolCourse.baseline,PullHistory(),PoolExpertModel()))
        assertNull(DirectShot(d,1,1,1).solve(PoolCourse.baseline,PullHistory(),PoolExpertModel()))
    }

    @Test fun lateFramesAndOvershootRequireFreshOpticalLockBeforeHandingBackToW() {
        val first=turn()
        assertTrue(a.owns(first))
        repeat(2) { assertNull(observe(rotated(250.0))) }
        a.delivered(first,true,now)
        assertEquals(State.VERIFYING,a.state)
        repeat(3) { assertNull(observe(rotated(250.0))) }
        assertNull(observe(rotated(271.0)))
        val correction=requireNotNull(observe(rotated(271.0)))
        val centre=GuideInk.pixel(d.table,cue.center)
        fun angle(path:LabDrag)=PoolAutoAim.error((path.to-centre).degrees(),(path.from-centre).degrees())
        assertTrue(angle(first.drag)>0 && angle(correction.drag)<0)
        assertTrue(abs(angle(correction.drag))<abs(angle(first.drag)))
        a.delivered(correction,true,now)
        repeat(3) {
            assertNull(observe())
            assertTrue(a.blocksShot)
            assertNull(a.work)
        }
        assertNull(observe())
        assertTrue(requireNotNull(a.work).verify)
        solve()
        assertEquals(State.READY,a.state)
        assertFalse(a.blocksShot)
        // The UI thread can publish the new force while a capture from the
        // previous force is still in flight. Never reject the new solution
        // because its older displayed preview has a different percentage.
        val oldPower=if(a.plannedPower==1)2 else 1
        val oldPreview=PoolPreview(PoolCourse.baseline).update(d,oldPower,null,PullHistory(),null,exact=true)
        assertNotNull(oldPreview?.board)
        assertNull(a.previewAgrees(d,oldPreview))
        repeat(5) { assertNull(observe()) }
        assertNull(observe(d.copy(ui=d.ui.copy(pull=.25))))
        assertEquals(State.IDLE,a.state)
        repeat(8) { assertNull(observe()) }
        assertNull(a.ball)
        assertNull(a.work)
    }

    @Test fun selectionAndPendingWorkCanBeCancelledAndCallbacksCannotRestart() {
        start()
        a.start(frame(),75,now)
        assertEquals(State.CANCELLED,a.state)
        choose()
        val old=requireNotNull(a.work)
        a.reset(State.CANCELLED)
        val moving=turn()
        a.solved(old,90.0,now)
        a.reset(State.CANCELLED)
        a.delivered(moving,true,now)
        repeat(4) { assertNull(observe()) }
        assertFalse(a.owns(moving))
        assertEquals(State.CANCELLED,a.state)
        assertFalse(a.blocksShot)
    }

    @Test fun reordersByGeometryAndRejectsNewOrRememberedDisksPocketMotionAndMissingCue() {
        choose()
        solve()
        val reverse=d.copy(balls=d.balls.reversed(),pockets=d.pockets.reversed())
        repeat(4) { assertNull(observe(reverse)) }
        assertEquals(0,a.work?.target)
        assertEquals(4,a.work?.pocket)
        solve()
        assertEquals(State.READY,a.state)
        a.reset()
        for (change in listOf(
            d.copy(balls=listOf(cue,target.copy(center=V(1.04,.25)))),
            d.copy(balls=listOf(cue,target.copy(remembered=true))),
            d.copy(balls=d.balls+target.copy(center=V(1.5,.6))),
            d.copy(pockets=d.pockets.map { if (it==d.pockets[1]) it+V(.025,0.0) else it }),
            d.copy(ui=d.ui.copy(cueAngle=null)),d.copy(ui=d.ui.copy(aimAngle=null)),
            d.copy(ui=d.ui.copy(placing=true)),d.copy(ui=d.ui.copy(spin=V(.4,0.0)))
        )) {
            val pending=turn()
            assertNull(observe(change))
            assertFalse(a.active)
            a.delivered(pending,true,now)
            assertNull(a.ball)
        }
    }

    @Test fun lostFramesSilentSwipesAndTurnChangesNeverQueueADrag() {
        var cmd=turn()
        a.delivered(cmd,true,now)
        var retries=0
        // A bounded retry uses the common motor only after fresh unchanged
        // observations, never while a pointer or callback is outstanding.
        repeat(50) {
            observe(rotated(250.0))?.let { next ->
                retries++
                assertTrue(a.owns(next))
                a.delivered(next,true,now)
            }
        }
        assertTrue(retries in 1..3)
        assertEquals(State.FAILED,a.state)
        cmd=turn()
        a.checkTime(now+7801)
        assertFalse(a.owns(cmd))
        start()
        assertNull(a.observe(null,PoolTurnGuard.Signal.UNKNOWN,now))
        assertFalse(a.active)
        choose()
        solve()
        assertNull(observe(signal=PoolTurnGuard.Signal.RIGHT))
        assertFalse(a.active)
        choose()
        solve()
        assertNull(observe(delay=801))
        assertFalse(a.active)
        choose()
        solve()
        repeat(185) { assertNull(observe(d.copy(ui=d.ui.copy(contact=null)))) }
        assertFalse(a.active)
    }

    @Test fun editorRequiresConsecutiveEvidenceAndCancelsOnLossOrConflictingClock() {
        val board=rotated(250.0)
        fun sample(editor:Boolean,signal:PoolTurnGuard.Signal=PoolTurnGuard.Signal.UNKNOWN):AssistTurn? {
            now+=120
            return a.observe(frame(board).copy(editor=editor),signal,now)
        }
        for (signal in PoolTurnGuard.Signal.entries) {
            choose(board)
            solve()
            assertNull(sample(true))
            assertNull(sample(false))
            assertNull(sample(true))
            assertNull(sample(true))
            val turn=requireNotNull(sample(true))
            assertTrue(a.owns(turn))
            assertNull(sample(signal!=PoolTurnGuard.Signal.UNKNOWN,signal))
            assertFalse(a.owns(turn))
            assertFalse(a.active)
        }
        choose(board)
        solve()
        repeat(15) { assertNull(sample(false)) }
        assertFalse(a.active)
        choose(board)
        solve()
        repeat(15) { assertNull(sample(true,PoolTurnGuard.Signal.STILL)) }
        assertFalse(a.active)
    }

    @Test fun editorEvidenceNeedsBothRackGlyphsClearButtonAndPalette() {
        val image=Pixels(1024,576,IntArray(1024*576))
        val table=Bounds(122,136,902,526)
        fun paint(x:Int,y:Int,w:Int,h:Int,c:Int) {
            for (v in y until y+h) image.rgb.fill(c,v*1024+x,v*1024+x+w)
        }
        assertFalse(PoolPracticeToolbar.visible(image,table))
        for (x in listOf(654,744)) paint(x-32,55,65,40,0x0061bd)
        paint(795,55,75,40,0xee7310)
        paint(230,65,20,15,0xd52332)
        paint(383,65,20,15,0x1b8012)
        for (x in listOf(654,744)) {
            assertFalse(PoolPracticeToolbar.visible(image,table))
            paint(x-10,62,21,20,0xffffff)
        }
        assertTrue(PoolPracticeToolbar.visible(image,table))
        paint(795,55,75,40,0)
        assertFalse(PoolPracticeToolbar.visible(image,table))
        paint(795,55,75,40,0xee7310)
        paint(383,65,20,15,0)
        assertFalse(PoolPracticeToolbar.visible(image,table))
    }

    @Test fun remoteEditorCanReadUncoveredPaletteWhenFloatingStripHidesRightControls() {
        val image=Pixels(1024,576,IntArray(1024*576))
        val table=Bounds(122,136,902,526)
        fun paint(x:Int,y:Int,w:Int,h:Int,c:Int) {
            for (v in y until y+h) image.rgb.fill(c,v*1024+x,v*1024+x+w)
        }
        // A normal game's blue/red HUD alone does not establish Edit.
        paint(22,88,31,1,0x1268cb)
        paint(26,106,1,1,0xb82018);paint(56,106,1,1,0xb82018)
        paint(38,124,1,1,0x1268cb)
        assertTrue(PoolPracticeToolbar.controlVisible(image,table))
        assertFalse(PoolPracticeToolbar.editVisibleForRemote(image,table))
        paint(160,64,33,16,0x1268cb);paint(210,64,33,16,0xd52332)
        assertFalse(PoolPracticeToolbar.editVisibleForRemote(image,table))
        paint(172,68,9,9,0xffffff);paint(222,68,9,9,0xffffff)
        assertFalse(PoolPracticeToolbar.visible(image,table))
        assertTrue(PoolPracticeToolbar.editVisibleForRemote(image,table))
        paint(38,124,1,1,0)
        assertFalse(PoolPracticeToolbar.editVisibleForRemote(image,table))
    }

    @Test fun allSixPocketsConvergeDespiteDifferentSwipeGainAndDirection() {
        // Synthetic measurements. Recompute the visible contact for each actual
        // heading, including the correction away from a corner jaw.
        for ((i,well) in d.pockets.withIndex()) {
            val axis=(well-V(1.0,.5)).unit()
            val white=cue.copy(center=well-axis*.81)
            val objectBall=target.copy(center=well-axis*.22)
            val centre=GuideInk.pixel(d.table,white.center)
            for (offset in listOf(0.0,8.0,-10.0,60.0,-60.0,125.0)) for (gain in listOf(.7,1.0,1.3,-.8)) {
                a.reset()
                var angle=(axis.degrees()-offset+360)%360
                fun current():Detection {
                    val view=rotated(angle).copy(balls=listOf(white,objectBall))
                    val hit=PoolFocus.direction(view)?.takeIf { it.target==1 }?.path?.last()
                    return view.copy(ui=view.ui.copy(contact=hit))
                }
                start(current())
                tap(objectBall.center)
                tap(well)
                assertEquals(i,a.work?.pocket)
                val began=now
                var turns=0
                while (a.blocksShot && now-began<18_000) {
                    if (a.work!=null) solve()
                    val turn=observe(current(),110) ?: continue
                    turns++
                    val swipe=PoolAutoAim.error((turn.drag.to-centre).degrees(),(turn.drag.from-centre).degrees())
                    angle=(angle+gain*swipe+360)%360
                    now+=160
                    a.delivered(turn,true,now)
                }
                assertEquals("pocket=$i offset=$offset gain=$gain",State.READY,a.state)
                assertTrue(turns<=20)
            }
        }
    }

    @Test fun markersRespectPixelMappingAndShareExistingGuideInk() {
        val drawing=RouteDrawing(d.table,screen.w,screen.h,PoolRoute(emptyList(),"PICK"),
            disks=d.balls,selected=target,selectedPocket=d.pockets[1])
        val colors=mutableSetOf<Int>()
        GuideInk.segments(drawing) { p,_,ink ->
            colors+=ink
            val point=frame().point(screen.project(p))
            if (ink==GuideInk.SELECTED) assertTrue((point-target.center).length()>target.radius)
            else assertEquals(GuideInk.PICK_RING,(point-d.pockets[1]).length(),.00001)
        }
        assertEquals(setOf(GuideInk.SELECTED,GuideInk.SELECTED_POCKET),colors)
    }

    @Test fun drillMarkerLeavesBothEndsOfTheContactAxisClear() {
        val marker=RouteDrawing(d.table,screen.w,screen.h,PoolRoute(emptyList(),"PICK"),
            disks=d.balls,selected=target)
        for (degrees in 0 until 180 step 5) {
            val axis=V.direction(degrees.toDouble())
            val sides=mutableSetOf<Boolean>()
            val contact=GuideInk.pixel(d.table,target.center+axis*(2*target.radius))
            GuideInk.segments(marker.copy(selectionAxis=axis)) { p,q,ink ->
                assertEquals(GuideInk.SELECTED,ink)
                for (end in listOf(p,q)) {
                    assertTrue((contact-end).length()>d.table.h*cue.radius+GuideInk.strokeWidth(d.table,ink)/2)
                    val dir=(end-GuideInk.pixel(d.table,target.center)).unit()
                    assertTrue(abs(dir dot axis)<.8)
                    sides+= (dir dot axis.normal())>0
                }
            }
            assertEquals(setOf(true,false),sides)
        }
    }
}
