package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class PoolSwipeMemoryTest {
    private val screen=LabScreen(1024,576,1280,720)
    private val frame=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,
        listOf(Reading(0,V(1.0,.84),.03,.97),Reading(null,V(1.0,.25),.03,.35)),
        Indicators(270.0,270.0,V(1.0,.31),spin=V.ZERO),positionsOnly=true)
    private val state=JSONObject()
    private fun profile()=PoolSwipeMemory(JSONObject(state.toString()),screen,390)
    private fun at(angle:Double)=frame.copy(ui=frame.ui.copy(cueAngle=angle,aimAngle=angle))

    @Test fun aConsistentResponseSurvivesRestartButDoesNotTransferToAnotherScreen() {
        val p=PoolSwipeMemory(state,screen,390)
        assertFalse(p.record(1,24.0,.25,0))
        assertFalse(p.record(1,1.0,.5,0))
        assertFalse(p.record(1,24.0,120.0,0))
        assertFalse(p.dirty)
        repeat(2) { assertTrue(p.record(1,24.0,-4.8,1)) }
        assertNull(profile().gain())
        p.record(2,20.0,32.0,0)
        assertNull(profile().gain())
        p.record(1,-20.0,4.1,1)
        assertTrue(p.dirty)
        assertEquals(-.202,requireNotNull(profile().gain()),.002)
        assertNull(PoolSwipeMemory(state,screen.copy(sw=1920,sh=1080),390).gain())
        assertNull(PoolSwipeMemory(state,screen,300).gain())
        repeat(36) { p.record(2,-20.0,-5.0,0) }
        assertEquals(.25,requireNotNull(profile().gain()),1e-5)
        assertEquals(0,profile().preference(1))
        assertEquals(16,profile().preference(2))
        p.saved()
        assertFalse(p.dirty)
    }

    @Test fun replayUsesCurrentCueAndAvoidsABlockedSuccessfulDrag() {
        val p=PoolSwipeMemory(state,screen,390)
        // The 35% lever to the left of the cue worked on the longer hold.
        repeat(3) { p.record(35090,16.0,3.2,1) }
        fun start(d:Detection):LabDrag {
            val aim=PoolAutoAim(profile())
            assertEquals(AimStep.Wait,aim.read(d,270.0,1))
            val turn=aim.read(d,270.0,1) as AimStep.Turn
            assertTrue(aim.fromMemory)
            return turn.path
        }
        val d=at(264.0)
        val expected=d.balls.first().center+V.direction(174.0)*.35
        val drag=start(d)
        assertEquals(GuideInk.pixel(d.table,expected),drag.from)
        assertEquals(200L,drag.duration(screen))
        val blocked=d.copy(balls=d.balls+Reading(null,expected,.03,.35))
        assertTrue((start(blocked).from-drag.from).length()>20)
    }

    @Test fun practiceMayCrossOrEndOnABallButNeverStartOnIt() {
        val d=at(250.0)
        val start=GuideInk.pixel(d.table,V(.80,.25))
        val ball=GuideInk.pixel(d.table,d.balls.last().center)
        val end=GuideInk.pixel(d.table,V(1.20,.25))
        val pixels=Pixels(screen.w,screen.h,IntArray(screen.w*screen.h) { 0x137f8a })
        pixels.rgb[ball.y.toInt()*screen.w+ball.x.toInt()]=0xffffff
        val patch=AimPatch(pixels,PoolVision.Cloth()::matches)
        assertTrue(PoolAutoAim.clearTurn(d,LabDrag(start,end),patch))
        assertTrue(PoolAutoAim.clearTurn(d,LabDrag(start,ball),patch))
        assertFalse(PoolAutoAim.clearTurn(d,LabDrag(ball,end),patch))
        assertFalse(PoolAutoAim.clearTurn(d,LabDrag(start,end),patch,practice=false))
    }

    @Test fun editorPickupExtendsFarBeyondTheVisibleBall() {
        val d=at(168.5)
        val ball=d.balls.last()
        val pixel=GuideInk.pixel(d.table,ball.center)
        // Three real editor captures picked up a disk despite starting
        // outside its visible radius. None may be offered as a fresh DOWN.
        for (radii in listOf(3.2,3.9,4.25,5.0)) {
            val start=GuideInk.pixel(d.table,ball.center+V(ball.radius*radii,.0))
            assertFalse("pickup radius $radii",PoolAutoAim.clearTurn(d,LabDrag(start,pixel)))
        }
        val outside=GuideInk.pixel(d.table,ball.center+V(ball.radius*6.5,.0))
        assertTrue(PoolAutoAim.clearTurn(d,LabDrag(outside,pixel)))
        // A continued gesture may still pass over or release on a disk;
        // a new DOWN at that point is not permitted.
        assertFalse(PoolAutoAim.clearTurn(d,LabDrag(pixel,outside)))
        assertTrue(PoolAutoAim.clearTurn(d,LabDrag(outside,pixel+V(20.0,.0))))
    }

    @Test fun practiceRotationsRequireEmptyClothEvenWhenADiskWasMissed() {
        val d=at(264.0)
        val framePixels=Pixels(screen.w,screen.h,IntArray(screen.w*screen.h) { 0x137f8a })
        val patch=AimPatch(framePixels,PoolVision.Cloth()::matches)
        fun plan(board:Detection):AimStep {
            val aim=PoolAutoAim()
            assertEquals(AimStep.Wait,aim.read(board,270.0,1,patch=patch))
            return aim.read(board,270.0,1,patch=patch)
        }
        val first=(plan(d) as AimStep.Turn).path
        val point=d.table.point(first.from.x,first.from.y)
        // Even a small, uncertain outline next to the proposed start is reserved.
        val near=d.copy(balls=d.balls+Reading(null,point+V(.025,.0),.02,.35,remembered=true))
        assertFalse(PoolAutoAim.clearTurn(near,first,patch))
        assertNotEquals(first.from,(plan(near) as AimStep.Turn).path.from)
        // A bright disk on the cloth, absent from the tracked balls.
        val x=first.from.x.toInt()
        val y=first.from.y.toInt()
        for (row in y-9..y+9) framePixels.rgb.fill(0xffffff,row*screen.w+x-9,row*screen.w+x+10)
        assertFalse(PoolAutoAim.clearTurn(d,first,patch))
        val second=(plan(d) as AimStep.Turn).path
        assertTrue(PoolAutoAim.clearTurn(d,second,patch))
        assertNotEquals(first.from,second.from)
        framePixels.rgb.fill(0xffffff)
        assertEquals(AimStep.Abort,plan(d))
    }

    @Test fun heldPracticeSwipeChangesRadiusCrossesZeroAndTapersAtTheGoal() {
        val cue=frame.balls.first().center
        var part=requireNotNull(PracticeSweep.make(at(330.0),cue,60.0,330.0,24.0,.0,.31))
        val turns=mutableListOf<Double>()
        val radii=mutableListOf<Double>()
        var angle=330.0
        while (true) {
            val points=part.points.map { frame.table.point(it.x,it.y)-cue }
            val angleMoved=points.zipWithNext().sumOf { (a,b) -> PoolAutoAim.error(b.degrees(),a.degrees()) }
            assertEquals(part.turn,angleMoved,1e-6)
            assertTrue(points.zipWithNext().all { (a,b) -> PoolAutoAim.error(b.degrees(),a.degrees())>0 })
            radii+=points.map { it.length() }
            turns+=part.turn
            angle=(angle+part.turn*.5)%360
            val next=part.follow(at(angle)) ?: break
            assertEquals(part.points.last(),next.points.first())
            assertEquals(part.index+1,next.index)
            part=next
        }
        assertTrue(radii.max()-radii.min()>.15)
        assertTrue(turns.max()>=50 && turns.last()<3 && turns.size in 3..12)
        assertEquals(60.0,angle,PoolAutoAim.TOLERANCE)
    }

    @Test fun oneBackwardsReadingDoesNotReverseAConfirmedHeldTurn() {
        val cue=frame.balls.first().center
        val first=requireNotNull(PracticeSweep.make(at(237.219),cue,324.388,237.219,56.0,-145.0,.31))
        val second=requireNotNull(first.follow(at(269.208),true))
        val fine=requireNotNull(second.follow(at(322.304),true))
        assertEquals(1.758,fine.turn,.01)
        val next=requireNotNull(fine.follow(at(321.708),true))
        assertTrue(next.turn>0 && next.turn<=3)
        assertEquals(fine.points.last(),next.points.first())
        // A genuinely inverted device is allowed to establish negative gain.
        val inverted=requireNotNull(first.follow(at(220.0),true))
        assertTrue(inverted.turn<0)
    }

    @Test fun realRound71QuantizedMicroOvershootUsesSmallerHeldArc() {
        val before=207.91292155940874
        val goal=208.64140956922475
        val after=before+1.14830
        val d=at(before)
        val first=requireNotNull(PracticeSweep.make(d,d.balls.first().center,goal,before,.338,-90.0,.31,
            fineDrill=true,feedbackGain=.9149542857142857))
        val next=requireNotNull(first.follow(at(after),true))
        assertTrue(next.turn<0)
        assertTrue("use measured micro gain, not prior 0.285-degree floor",abs(next.turn)<.15)
        assertTrue((next.points.last()-next.points.first()).length()<.5)
        assertEquals(first.points.last(),next.points.first())
    }

    @Test fun drillLaneCalibrationKeepsSlowLeverSeparateFromFastLever() {
        val p=PoolSwipeMemory(state,screen,389,fit=true,drillSeed=true)
        assertEquals(.572255,requireNotNull(p.drillLaneGain(31180)),.000001)
        repeat(3){p.record(31180,20.0,11.4,0,1,40.0,.1,1000)}
        assertEquals(1.14662,requireNotNull(p.drillLaneGain(31090)),.000001)
        repeat(3){p.record(31270,20.0,19.6,0,1,40.0,.1,1000)}
        assertEquals(.57,requireNotNull(p.drillLaneGain(31180)),.001)
        assertEquals(.98,requireNotNull(p.drillLaneGain(31270)),.001)
    }

    @Test fun inconsistentIntermediateResponseCannotTrainTheNextDrag() {
        val p=PoolSwipeMemory(state,screen,390,fit=true)
        val aim=PoolAutoAim(p)
        fun read(angle:Double,ms:Long)=aim.read(at(angle),270.0,1,delivered=true,at=ms,recoverOversteer=true)
        assertEquals(AimStep.Wait,read(250.0,100))
        val first=(read(250.0,220) as AimStep.Turn).path.sweep!!
        fun part(before:Double,turn:Double,index:Int)=requireNotNull(
            PracticeSweep.make(at(before),first.cue,270.0,before,turn,-90.0,.31,index))
        aim.continued(part(266.0,2.0,1))
        aim.continued(part(265.4,4.6,2))
        repeat(4) { read(270.0,1200L+it*120) }
        assertFalse(p.dirty)
        assertFalse(state.has("swipes_v1"))
    }

    @Test fun heldSwipeNeedsFreshMovementOnTheOriginalBoard() {
        val d=at(320.0)
        val first=requireNotNull(PracticeSweep.make(d,d.balls.first().center,250.0,320.0,-24.0,.0,.31))
        assertNotNull(first.follow(at(300.0)))
        assertNull(first.follow(d))
        assertNull(first.follow(at(249.0)))
        assertNull(first.follow(at(300.0).copy(ui=Indicators())))
        assertNull(first.follow(at(300.0).copy(balls=d.balls.dropLast(1))))
        assertNull(first.follow(at(300.0).copy(table=Bounds(115,136,895,526))))
        assertNull(first.follow(at(300.0).copy(balls=listOf(d.balls.first().copy(center=V(.9,.84)),d.balls.last()))))
    }

    @Test fun aNearKickCanOnlyRequestARecheckAfterThreeDistinctSupportingFrames() {
        val d=at(200.0)
        val part=requireNotNull(PracticeSweep.make(d,d.balls.first().center,192.0,200.0,-8.0,0.0,.31))
        val feedback=HeldAimFeedback(1000,checkKick=true)
        val near=at(192.3)
        val wait=HeldAimFeedback.Decision.Wait
        assertEquals(wait,feedback.observe(part,1120,near))
        assertEquals(wait,feedback.observe(part,1240,near))
        assertEquals(wait,feedback.observe(part,1240,near))
        assertEquals(wait,feedback.gap())
        assertEquals(wait,feedback.observe(part,1360,near))
        assertEquals(wait,feedback.observe(part,1480,near))
        assertEquals(HeldAimFeedback.Decision.Recheck(192.3),feedback.observe(part,1600,near))
        val far=HeldAimFeedback(1000,checkKick=true)
        assertEquals(wait,far.observe(part,1120,at(192.6)))
        assertTrue(far.observe(part,1240,at(192.6)) is HeldAimFeedback.Decision.Move)
    }

    @Test fun heldControlWaitsForFreshSettledFramesAndCorrectsWithoutNewDown() {
        val d=at(200.47865)
        val part=requireNotNull(PracticeSweep.make(d,d.balls.first().center,192.37623,
            200.47865,-42.0,0.0,.31))
        val feedback=HeldAimFeedback(1000)
        val near=at(192.67542)
        assertEquals(HeldAimFeedback.Decision.Wait,feedback.observe(part,1070,near))
        assertEquals(HeldAimFeedback.Decision.Wait,feedback.observe(part,1120,near))
        assertEquals(HeldAimFeedback.Decision.Wait,feedback.observe(part,1120,near))
        val correction=(feedback.observe(part,1280,near) as HeldAimFeedback.Decision.Move).next
        assertEquals(part.points.last(),correction.points.first())
        assertTrue(abs(correction.turn)<3.0)
        val verify=HeldAimFeedback(1400)
        val overshoot=at(191.9)
        assertEquals(HeldAimFeedback.Decision.Wait,verify.observe(correction,1540,overshoot))
        val reverse=(verify.observe(correction,1700,overshoot) as HeldAimFeedback.Decision.Move).next
        assertEquals(correction.points.last(),reverse.points.first())
        assertTrue(reverse.turn>0)
        val lock=HeldAimFeedback(1800)
        val aligned=at(192.4)
        assertEquals(HeldAimFeedback.Decision.Wait,lock.observe(reverse,1920,aligned))
        assertEquals(HeldAimFeedback.Decision.Wait,lock.observe(reverse,2080,aligned))
        assertEquals(HeldAimFeedback.Decision.Wait,lock.gap())
        assertEquals(HeldAimFeedback.Decision.Wait,lock.observe(reverse,2100,aligned))
        assertEquals(HeldAimFeedback.Decision.Wait,lock.observe(reverse,2180,aligned))
        assertEquals(HeldAimFeedback.Decision.Aligned,lock.observe(reverse,2240,aligned))
    }

    @Test fun heldControlNeverAdvancesOnAChangedBoardOrUnstableAngle() {
        val d=at(250.0)
        val part=requireNotNull(PracticeSweep.make(d,d.balls.first().center,270.0,250.0,24.0,0.0,.31))
        val feedback=HeldAimFeedback(1000)
        val moved=at(270.0).copy(balls=d.balls.dropLast(1))
        repeat(4) { assertEquals(HeldAimFeedback.Decision.Wait,feedback.observe(part,1150L+it*160,moved)) }
        assertEquals(HeldAimFeedback.Decision.Wait,feedback.observe(part,1900,at(270.0)))
        assertEquals(HeldAimFeedback.Decision.Wait,feedback.observe(part,2060,at(271.0)))
        assertEquals(HeldAimFeedback.Decision.Wait,feedback.observe(part,2220,at(270.0)))
    }

    @Test fun fitLearnsOncePerPressAndReusesOnlyConfirmedSensitivityAfterRestart() {
        fun align(p:PoolSwipeMemory):Pair<Int,Int> {
            var angle=253.38
            var tick=0L
            var parts=0
            val aim=PoolAutoAim(p)
            repeat(36) {
                tick+=100
                when (val step=aim.read(at(angle),270.0,1,delivered=true,at=tick)) {
                    is AimStep.Turn -> {
                        var arc=requireNotNull(step.path.sweep)
                        while (true) {
                            parts++
                            tick+=150
                            angle+=arc.turn*1.5
                            val next=arc.follow(at(angle)) ?: break
                            aim.continued(next)
                            arc=next
                        }
                    }
                    AimStep.Locked -> {
                        assertEquals(270.0,angle,PoolAutoAim.TOLERANCE)
                        return aim.moves to parts
                    }
                    AimStep.Abort -> fail("aborted at $angle")
                    AimStep.Wait -> Unit
                }
            }
            error("no lock")
        }
        repeat(3) { assertEquals(2,align(PoolSwipeMemory(state,screen,390,fit=true)).first) }
        val saved=state.toString()
        val reopened=JSONObject(saved)
        val frozen=PoolSwipeMemory(reopened,screen,390,fit=false)
        assertEquals(1 to 1,align(frozen))
        assertEquals(saved,reopened.toString())
        assertFalse(frozen.dirty)
        assertNull(PoolSwipeMemory(reopened,screen,290,fit=true).gain())
    }

    @Test fun trainingPrefersFewerTouchesThenLowerLatencyWithinEachRange() {
        val p=PoolSwipeMemory(state,screen,390,fit=true)
        repeat(3) {
            for (lane in 1..3) assertTrue(p.record(lane,20.0,10.0,0,gap=10.0,
                remaining=if (lane==1) 1.5 else .05,elapsed=100L*lane))
        }
        assertTrue(p.rank(2,10.0)>p.rank(1,10.0))
        assertTrue(p.rank(2,10.0)>p.rank(3,10.0))
        assertEquals(.0,p.rank(2,100.0),.0)
        assertTrue(p.precise(.50))
        p.record(2,20.0,22.0,0,elapsed=310)
        assertFalse(p.precise(.50))
    }

    @Test fun wholeClipCountsDoNotDependOnRetainedSegmentsOrPrealignedShots() {
        val report=PracticeAimReport()
        report.lock(50,.01)
        assertNull(report.json())
        repeat(40) { n ->
            val t=100L+n*500
            report.down(t)
            if (n<12) report.down(t+80)
            report.parts+=4
            report.lock(t+260,.12)
            report.lock(t+290,.12)
        }
        report.down(22000)
        val out=requireNotNull(report.json())
        assertEquals(53,out.getInt("drags"))
        assertEquals(52,out.getInt("locked_drags"))
        assertEquals(40,out.getInt("locks"))
        assertEquals(28,out.getInt("one_drag"))
        assertEquals(0,out.getJSONObject("first").getInt("one_drag"))
        assertEquals(10,out.getJSONObject("recent").getInt("one_drag"))
    }

    @Test fun measuredSwipesReduceTurnsAndKeepTheSameOpticalLock() {
        fun align(p:PoolSwipeMemory):Int {
            var angle=253.38
            val aim=PoolAutoAim(p)
            var quiet=0
            repeat(30) {
                if (abs(angle-270.0)<=PoolAutoAim.TOLERANCE) quiet++
                when(aim.read(at(angle),270.0,1,delivered=true)) {
                    is AimStep.Turn -> angle+=requireNotNull(aim.command)*.20
                    AimStep.Locked -> {
                        assertTrue(quiet>=3)
                        assertEquals(270.0,angle,PoolAutoAim.TOLERANCE)
                        return aim.moves
                    }
                    AimStep.Abort -> fail("aborted at $angle")
                    AimStep.Wait -> Unit
                }
            }
            error("did not lock")
        }
        val cold=align(PoolSwipeMemory(state,screen,390))
        // The final correction must also contribute when it is measurable.
        assertEquals(.20,requireNotNull(profile().gain()),1e-5)
        val warm=align(profile())
        assertTrue("cold=$cold warm=$warm",warm<cold)
    }

    @Test fun requireAndroidSuccessAndIndependentStickEvidenceAndIgnoreOpticalNoise() {
        fun response(delivered:Boolean,angle:Double,stick:Double):PoolAutoAim {
            val aim=PoolAutoAim(PoolSwipeMemory(state,screen,390))
            assertEquals(AimStep.Wait,aim.read(at(250.0),270.0,1))
            assertTrue(aim.read(at(250.0),270.0,1) is AimStep.Turn)
            val d=at(angle).copy(ui=at(angle).ui.copy(cueAngle=stick))
            assertEquals(AimStep.Wait,aim.read(d,270.0,1))
            aim.read(d,270.0,1,delivered=delivered)
            return aim
        }
        response(false,254.0,254.0)
        response(true,254.0,250.0)
        val quiet=response(true,249.74,250.0)
        assertNull(quiet.sensitivity)
        assertEquals(1,quiet.retries)
        assertFalse(state.has("swipes_v1"))
        response(true,270.0,270.0)
        assertTrue(state.has("swipes_v1"))
    }

    @Test fun changingSensitivityOverridesHistoryOnTheFirstConfirmedResponse() {
        val p=PoolSwipeMemory(state,screen,390)
        repeat(3) { p.record(1,20.0,4.0,0) }
        val aim=PoolAutoAim(profile())
        repeat(2) { aim.read(at(250.0),270.0,1) }
        val command=requireNotNull(aim.command)
        assertTrue(aim.fromMemory)
        val current=at(250.0-command*.15)
        repeat(2) { aim.read(current,270.0,1,delivered=true) }
        assertFalse(aim.fromMemory)
        assertEquals(-.15,requireNotNull(aim.sensitivity),1e-6)
        assertTrue(requireNotNull(aim.command)<0)
    }

    @Test fun onlyTheDarkDiskAtTheProhibitionCanDriftAndOnlyWhileTurning() {
        val disk=Reading(null,V(1.40,.55),.03,.34,darkDisk=true)
        val marked=frame.copy(balls=frame.balls+disk,ui=frame.ui.copy(prohibited=V(1.35,.55)))
        val shifted=marked.copy(balls=frame.balls+disk.copy(center=V(1.412,.55)))
        assertEquals(2,matchingDisk(shifted,disk,marked))
        assertNull(matchingDisk(shifted,disk))
        assertNull(matchingDisk(shifted.copy(ui=frame.ui),disk,frame))
        assertNull(matchingDisk(shifted.copy(balls=frame.balls+shifted.balls.last().copy(darkDisk=false)),disk,marked))
    }

    @Test fun turnClockRequiresRepeatedSideEvidenceAndNeverRestartsOnRecheck() {
        val g=PoolTurnGuard()
        g.begin(1000)
        g.begin(23000)
        assertFalse(g.expired(24999))
        assertTrue(g.expired(25000))
        val clock=PoolTestClock()
        val image=Pixels(1024,576,IntArray(1024*576))
        var at=1000L
        fun read():PoolTurnGuard.Signal {
            at+=140
            clock.draw(image)
            return g.observe(image,frame.table,at)
        }
        clock.left=false
        repeat(6) { assertEquals(PoolTurnGuard.Signal.RIGHT,read()) }
        clock.left=true
        clock.moving=false
        repeat(10) { assertEquals(PoolTurnGuard.Signal.STILL,read()) }
        clock.moving=true
        repeat(5) { read() }
        assertEquals(PoolTurnGuard.Signal.LEFT,read())
        clock.moving=false
        repeat(7) { read() }
        assertEquals(PoolTurnGuard.Signal.STILL,read())
        image.rgb.fill(0x12e021)
        assertEquals(PoolTurnGuard.Signal.UNKNOWN,g.observe(image,frame.table,at+50))
        clock.visible=false
        assertEquals(PoolTurnGuard.Signal.UNKNOWN,read())
    }

    @Test fun eventBudgetRetainsTheLastUnfinishedTurnAndCountsDroppedDetails() {
        val trace=PoolPlayTrace(500)
        repeat(600) { trace.recheck(500L+it,1,"SEARCH","LAYOUT") }
        val log=trace.finish()
        val events=log.getJSONArray("events")
        assertTrue(log.getInt("omitted")>0)
        assertEquals(600,events.length()+log.getInt("omitted"))
        assertTrue(events.toString().toByteArray().size<=30001)
        assertEquals(599,events.getJSONObject(events.length()-1).getInt("t_ms"))
    }
}
