package com.wutflow.app.pool

import com.wutflow.app.VideoInbox
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Synthetic optics for the rotation-only controller. No shot or MP4. */
class AimDrillTest {
    private val screen=LabScreen(1024,576,1280,720)
    private val cue=Reading(0,V(1.0,.84),.03,.97)
    private val target=Reading(null,V(1.0,.25),.03,.35)
    private val d=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,listOf(cue,target),
        Indicators(270.0,270.0,V(1.0,.31),spin=V.ZERO,meter=Bounds(39,195,43,474),pull=.0),positionsOnly=true)
    private var tick=1000L
    private var angle=250.0
    private val memory=JSONObject()
    private var saved=""
    private fun frame(editor:Boolean=true):AssistFrame {
        val contact=d.ui.contact.takeIf { abs(PoolAutoAim.error(270.0,angle))<=.2 }
        val now=d.copy(ui=d.ui.copy(cueAngle=angle,aimAngle=angle,contact=contact))
        return AssistFrame(screen,tick,now,true,true,editor)
    }
    private fun select(a:PoolAssistAim,stage:AimLesson) {
        a.start(frame(),75,tick)
        assertTrue(a.blocksShot)
        assertEquals(PoolAssistAim.State.SELECT_BALL,a.state)
        fun tap(v:V)=a.tap(screen.project(GuideInk.pixel(d.table,v)),tick)
        tap(cue.center)
        assertNull(a.ball)
        tap(target.center)
        if (stage==AimLesson.POCKET) {
            assertEquals(PoolAssistAim.State.SELECT_POCKET,a.state)
            tap(d.pockets[1])
            assertEquals(1,a.work?.pocket)
        } else assertEquals(PoolAssistAim.State.AIMING,a.state)
    }
    private fun run(drill:AimDrill,a:PoolAssistAim,gain:Double) {
        select(a,drill.lesson)
        repeat(550) {
            a.work?.let {
                assertEquals(AimLesson.POCKET,drill.lesson)
                a.solved(it,it.solve(PoolCourse.baseline,PullHistory(),PoolExpertModel()),tick)
            }
            assertTrue(a.blocksShot)
            if (a.state==PoolAssistAim.State.READY) {
                assertEquals(270.0,angle,PoolAutoAim.TOLERANCE)
                return
            }
            assertTrue(a.label,a.active)
            tick+=120
            val cmd=a.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,tick) ?: return@repeat
            drill.trace.pressed(tick)
            var sweep=requireNotNull(cmd.drag.sweep)
            while (true) {
                angle=(angle+sweep.turn*gain+360)%360
                tick+=145
                val f=frame()
                assertNull(a.observe(f,PoolTurnGuard.Signal.UNKNOWN,tick))
                assertTrue(a.owns(cmd))
                val next=sweep.follow(requireNotNull(a.turnFrame?.detection)) ?: break
                a.continued(cmd,next,tick-10,tick)
                sweep=next
            }
            a.delivered(cmd,true,tick+10)
        }
        fail("no lock at $angle")
    }

    @Test fun centreTrainingRepeatsWithSeparateUnscoredResetsAndRestoresCalibration() {
        val drill=AimDrill(AimLesson.BALL,10,tick,memory) { saved=it }
        val a=PoolAssistAim(drill)
        run(drill,a,.5)
        val report=drill.report(studyId())
        assertEquals(10,report.getInt("locked"))
        assertFalse(report.has("training"))
        val trials=report.getJSONArray("attempts").objects()
        assertTrue(trials.all { it.getDouble("error_deg")<=.2 && !it.has("pocket") })
        val log=drill.trace.finish()
        val stats=log.getJSONObject("aim")
        assertEquals(10,stats.getInt("locks"))
        assertEquals(trials.sumOf { it.getInt("drags") },stats.getInt("drags"))
        assertTrue(log.getJSONArray("events").objects().all { it.getString("kind")=="ROTATE" })
        assertTrue(log.getJSONArray("events").objects().any { it.optBoolean("reset") })
        assertEquals(.5,requireNotNull(PoolSwipeMemory(JSONObject(saved),screen,d.table.h).gain()),.00001)
        angle=240.0
        run(drill,a,.5)
        assertEquals(20,drill.report(studyId()).getInt("locked"))
        assertTrue(a.blocksShot)
    }

    @Test fun selectedPocketUsesRealDirectSolverAndReportsOnlyTurnsFromTheSameCapture() {
        val drill=AimDrill(AimLesson.POCKET,5,tick,memory) { saved=it }
        val a=PoolAssistAim(drill)
        drill.recording(tick)
        run(drill,a,.5)
        assertTrue(a.blocksShot)
        val id=studyId()
        val report=drill.report(id)
        assertEquals(5,report.getInt("locked"))
        assertTrue(report.getJSONArray("attempts").objects().all { it.getJSONArray("pocket").toString()==d.pockets[1].xy().toString() })
        val data=PoolData.base("1.0.16",PoolCourse.baseline,"screen",1024,576,10000).put("session_id",id)
            .put("part",0).put("session_ms",0).put("first_frame",0).put("video_clock","surface_elapsed")
            .put("usable",false).put("failed_cases","uncertain").put("encode_ms",0)
            .put("capture_settings",JSONObject().put("aim_lesson","POCKET").put("target_pct",75).put("live_route",false))
            .put("aim_drill",report).put("lab_control",drill.trace.finish())
        val event=PoolClipTrace(true).finish(data)
        AimDrill.verify(event)
        val trace=PoolData.replayTrace(listOf(event)).decodeToString()
        assertEquals(trace.studyHash(),VideoInbox.trainingKey(trace))
        assertTrue(trace.toByteArray().size<220*1024)
        System.getenv("WP_AIM_TRACE")?.let { java.io.File(it).writeText(trace) }
        report.put("session_id",studyId())
        assertTrue(runCatching { AimDrill.verify(event) }.isFailure)
    }

    @Test fun noFreeWinNoPowerAndNoGestureOnATimedOrChangedBoard() {
        angle=270.0
        val drill=AimDrill(AimLesson.BALL,1,tick)
        val a=PoolAssistAim(drill)
        run(drill,a,.5)
        assertEquals(1,drill.report(studyId()).getInt("aligned"))
        assertFalse(drill.trace.finish().has("aim"))
        angle=220.0
        select(a,drill.lesson)
        tick+=120
        assertNull(a.observe(frame(),PoolTurnGuard.Signal.LEFT,tick))
        assertFalse(a.active)
        assertTrue(a.blocksShot)
        select(a,drill.lesson)
        tick+=120
        val f=frame()
        assertNull(a.observe(f.copy(d=f.d.copy(balls=listOf(cue))),PoolTurnGuard.Signal.UNKNOWN,tick))
        assertFalse(a.active)
        assertEquals(2,drill.report(studyId()).getInt("failed"))
        val blocked=d.copy(balls=d.balls+target.copy(center=V(1.0,.5)))
        assertNull(AimDrill.centre(blocked,1))
        assertNull(AimDrill.centre(d,0))
        assertFalse(drill.report(studyId()).has("swipes_v1"))
    }

    @Test fun shortCentreDrillNeedsRealContactAndDoesNotRelaxPocketAiming() {
        // 389 px cloth, 77 px centre distance, 54 px to the ghost ring.
        val white=cue.copy(center=V(1.0,.50),radius=.0295)
        val red=target.copy(center=V(1.0,.302),radius=.0295)
        val contact=V(1.0,.361)
        val near=d.copy(table=Bounds(122,136,901,525),balls=listOf(white,red),
            ui=d.ui.copy(contact=contact,guide=WhiteContact(1,contact,null,null)))
        assertEquals(270.0,requireNotNull(AimDrill.centre(near,1)),.001)
        fun step(sample:Detection,ball:Boolean):AimStep {
            val aim=PoolAutoAim()
            fun read()=aim.read(sample,270.0,1,shortCut=true,ballDrill=ball)
            repeat(3) { assertNotEquals(AimStep.Locked,read()) }
            return read()
        }
        assertEquals(AimStep.Abort,step(near,false))
        assertEquals(AimStep.Abort,step(near.copy(ui=near.ui.copy(guide=null)),true))
        assertEquals(AimStep.Abort,step(near.copy(ui=near.ui.copy(cueAngle=null)),true))
        assertEquals(AimStep.Locked,step(near,true))

        val drill=AimDrill(AimLesson.BALL,1,tick)
        val a=PoolAssistAim(drill)
        val view=frame().copy(d=near)
        a.start(view,75,tick)
        a.tap(screen.project(GuideInk.pixel(near.table,red.center)),tick)
        repeat(4) {
            tick+=120
            assertNull(a.observe(view.copy(at=tick),PoolTurnGuard.Signal.UNKNOWN,tick))
        }
        assertEquals(PoolAssistAim.State.READY,a.state)
        assertTrue(a.blocksShot)
        assertEquals(1,drill.report(studyId()).getInt("aligned"))
    }

    @Test fun measuredLongEdgeRound46LocksOnlyCentreRotationWithoutOccludedRing() {
        val goal=335.5225480242182
        val actual=335.34804248415753
        val sample=Detection(Bounds(122,136,901,525),PoolPhysics.pockets,
            listOf(Reading(0,V(.02054*2,.96658),.0295,.98),
                Reading(null,V(.98716*2,.09512),.0295,.35),
                Reading(null,V(.13736*2,.19537),.0295,.35)),
            Indicators(cueAngle=335.0,aimAngle=actual,spin=V.ZERO,meter=Bounds(39,195,43,474),pull=0.0),positionsOnly=true)
        fun read(ball:Boolean,view:Detection):AimStep {
            val aim=PoolAutoAim()
            var step:AimStep=AimStep.Wait
            repeat(4) { step=aim.read(view,goal,1,shortCut=true,practice=true,ballDrill=ball) }
            return step
        }
        assertEquals(AimStep.Locked,read(true,sample))
        assertNotEquals(AimStep.Locked,read(false,sample))
        assertNotEquals(AimStep.Locked,read(true,sample.copy(ui=sample.ui.copy(cueAngle=null))))
        val blocker=sample.balls[2].copy(center=(sample.balls[0].center+sample.balls[1].center)*.5)
        assertNotEquals(AimStep.Locked,read(true,sample.copy(balls=sample.balls.take(2)+blocker)))
    }

    @Test fun realCloseNominationAtElevenMinutesNoLongerAsksToMoveBall() {
        val white=Reading(0,V(.18742*2,.27249),.0295,.98)
        val blue=Reading(null,V(.13736*2,.19537),.0295,.35)
        val board=d.copy(table=Bounds(122,136,901,525),balls=listOf(white,blue))
        val goal=requireNotNull(AimDrill.centre(board,1))
        val angle=((blue.center-white.center).degrees()+360)%360
        assertEquals(angle,goal,.00001)
        val ghost=white.center+(blue.center-white.center).unit()*
            ((blue.center-white.center).length()-white.radius-blue.radius)
        val f=board.copy(ui=board.ui.copy(aimAngle=goal,cueAngle=goal,contact=ghost,
            guide=WhiteContact(1,ghost,null,null)))
        fun read(ball:Boolean,frame:Detection):AimStep {
            val aim=PoolAutoAim();var step:AimStep=AimStep.Wait
            repeat(4){step=aim.read(frame,goal,1,shortCut=true,ballDrill=ball)}
            return step
        }
        assertEquals(AimStep.Locked,read(true,f))
        assertNotEquals(AimStep.Locked,read(false,f))
        assertNotEquals(AimStep.Locked,read(true,f.copy(ui=f.ui.copy(guide=null))))
    }

    @Test fun closeDistinctCentresCanNominateTouchingBallsWithoutFakingLock() {
        val white=cue.copy(center=V(.5,.5))
        val red=target.copy(center=V(.56,.5))
        val touching=d.copy(balls=listOf(white,red))
        assertEquals(0.0,requireNotNull(AimDrill.centre(touching,1)),.00001)
        val evidence=touching.copy(ui=touching.ui.copy(aimAngle=0.0,cueAngle=0.0,
            contact=white.center,guide=WhiteContact(1,white.center,null,null)))
        val aim=PoolAutoAim()
        repeat(3){assertNotEquals(AimStep.Locked,aim.read(evidence,0.0,1,shortCut=true,ballDrill=true))}
        assertEquals(AimStep.Locked,aim.read(evidence,0.0,1,shortCut=true,ballDrill=true))
        val noRing=PoolAutoAim()
        repeat(4){assertNotEquals(AimStep.Locked,noRing.read(evidence.copy(ui=evidence.ui.copy(guide=null)),0.0,1,shortCut=true,ballDrill=true))}
    }

    @Test fun invalidSelectionExplainsTheObstacleWithoutOpeningARound() {
        val drill=AimDrill(AimLesson.BALL,10,tick,continuous=true)
        var starts=0
        drill.shotBegin={ starts++ }
        val a=PoolAssistAim(drill)
        fun reject(extra:Reading,message:String) {
            a.start(frame().copy(d=d.copy(balls=d.balls+extra)),75,tick)
            a.tap(screen.project(GuideInk.pixel(d.table,extra.center)),tick)
            assertEquals(message,a.label)
            assertFalse(a.active)
            assertNull(a.turnFrame)
        }
        val overlapped=d.copy(balls=listOf(cue,target.copy(center=cue.center+V(.001,.0))))
        var reason=""
        assertNull(AimDrill.centre(overlapped,1){reason=it})
        assertEquals("อ่านตำแหน่งลูกซ้อนกัน",reason)
        reject(target.copy(center=V(1.0,.11)),"มีลูกขวางแนวเล็ง")
        assertEquals(0,starts)
        assertEquals(0,drill.report(studyId()).getInt("rounds"))
    }

    @Test fun centreTurnIgnoresRimFitJitterButNeverAnotherBoard() {
        val base=frame()
        fun shifted(vararg offsets:Pair<Int,Double>):AssistFrame {
            val holes=d.pockets.toMutableList()
            for ((i,px) in offsets) holes[i]+=V(px/d.table.h,.0)
            return base.copy(d=base.d.copy(pockets=holes.reversed()))
        }
        val rim=shifted(5 to 6.1)
        assertTrue(rim.usable())
        assertFalse(base.sameBoard(rim))
        assertTrue(base.sameBoard(rim,ballDrill=true))
        assertFalse(base.sameBoard(rim.copy(editor=false),ballDrill=true))
        assertTrue(base.sameBoard(shifted(1 to 5.0,5 to 6.1),true))
        assertTrue(base.sameBoard(shifted(4 to 11.0),true))
        val covered=base.copy(d=base.d.copy(pockets=d.pockets.filterIndexed { i,_ -> i!=1 }))
        assertTrue(covered.usable(ballDrill=true))
        assertFalse(covered.usable())
        assertTrue(base.sameBoard(covered,true))
        assertFalse(base.sameBoard(covered))
        assertTrue(base.sameBoard(covered.copy(d=covered.d.copy(pockets=covered.d.pockets.dropLast(1))),true))
        assertFalse(base.sameBoard(covered.copy(d=covered.d.copy(pockets=covered.d.pockets.dropLast(2))),true))
        assertFalse(covered.copy(idle=false).usable(ballDrill=true))
        assertFalse(base.sameBoard(rim.copy(d=rim.d.copy(balls=listOf(cue,target.copy(center=V(1.0,.27))))),true))
        assertFalse(base.sameBoard(rim.copy(d=rim.d.copy(table=d.table.copy(l=126))),true))
        val a=PoolAssistAim(AimDrill(AimLesson.BALL,10,tick,continuous=true))
        select(a,AimLesson.BALL)
        repeat(2) {
            tick+=120
            val turn=a.observe(rim.copy(at=tick),PoolTurnGuard.Signal.UNKNOWN,tick)
            if (it==1) assertNotNull(turn)
        }
        assertTrue(a.active && a.blocksShot)
    }

    @Test fun realRimShiftCannotCancelCentreDrillAndOneNoisyPositionMustRecover() {
        val a=PoolAssistAim(AimDrill(AimLesson.BALL,10,tick,continuous=true))
        select(a,AimLesson.BALL)
        val old=frame()
        val movedRims=old.d.pockets.toMutableList().apply {
            this[4]+=V(-.02002,.00888) // observed lower-middle rim in WP 1.1.8
            this[2]+=V(-.01174,.00524) // upper-right rim while cue/guide rotate
        }
        val rim=old.copy(d=old.d.copy(pockets=movedRims))
        assertTrue(old.sameBoard(rim,true))
        assertFalse(old.sameBoard(rim))
        assertFalse(old.positiveBoardChange(rim))
        tick+=120
        val noise=old.copy(at=tick,d=old.d.copy(balls=listOf(cue,target.copy(center=target.center+V(.02,.0)))))
        assertNull(a.observe(noise,PoolTurnGuard.Signal.UNKNOWN,tick))
        assertTrue(a.active)
        tick+=120
        assertNull(a.observe(rim.copy(at=tick),PoolTurnGuard.Signal.UNKNOWN,tick))
        tick+=120
        val action=a.observe(rim.copy(at=tick),PoolTurnGuard.Signal.UNKNOWN,tick)
        assertNotNull(action)
        assertTrue(a.active)
    }

    @Test fun actualNewBallPositionNeedsThreeIndependentStillFrames() {
        val a=PoolAssistAim(AimDrill(AimLesson.BALL,10,tick,continuous=true))
        select(a,AimLesson.BALL)
        repeat(3) { i ->
            tick+=150
            val f=frame()
            val moved=f.copy(d=f.d.copy(balls=listOf(cue,target.copy(center=target.center+V(.10,.0)))))
            assertNull(a.observe(moved,PoolTurnGuard.Signal.UNKNOWN,tick))
            if(i<2)assertTrue(a.active)
        }
        assertFalse(a.active)
        assertTrue(a.label.contains("เปลี่ยนจริง"))
    }

    @Test fun centreDrillContinuesWhenGuideHidesOnePocketAtRest() {
        val a=PoolAssistAim(AimDrill(AimLesson.BALL,10,tick,continuous=true))
        select(a,AimLesson.BALL)
        var turn:AssistTurn?=null
        repeat(6) {
            tick+=120
            val f=frame()
            val covered=f.copy(d=f.d.copy(pockets=f.d.pockets.filterIndexed { index,_ -> index!=1 }))
            if(turn==null) turn=a.observe(covered,PoolTurnGuard.Signal.UNKNOWN,tick)
        }
        assertNotNull(turn)
        assertTrue(a.active)
        assertTrue(a.blocksShot)
        assertNotNull(a.turnFrame)
    }

    @Test fun centreDrillMayStartOnBallWithoutClothClearance() {
        val ball=GuideInk.pixel(d.table,target.center)
        val toward=ball+V(20.0,10.0)
        assertFalse(PoolAutoAim.clearTurn(d,LabDrag(ball,toward)))
        assertTrue(PoolAutoAim.clearTurn(d,LabDrag(ball,toward),unrestrictedDrill=true))
        assertFalse(PoolAutoAim.clearTurn(d.copy(ui=d.ui.copy(placing=true)),LabDrag(ball,toward),unrestrictedDrill=true))
    }

    @Test fun repeatedPracticeOnBothLessonsAdaptsAfterSensitivityChangesAndReopens() {
        for (stage in AimLesson.entries) {
            var profile="{}"
            var singles=0
            var initialDrags=0
            var adaptedDrags=0
            var initialTime=0L
            var adaptedTime=0L
            for (gain in listOf(.5,1.5,.2,1.0)) repeat(3) { set ->
                // Identical starts, re-open from the serialized profile each
                // time. The time here is the fixture clock, never phone time.
                angle=250.0
                val drill=AimDrill(stage,10,tick,JSONObject(profile)) { profile=it }
                run(drill,PoolAssistAim(drill),gain)
                val totals=drill.trace.finish().getJSONObject("aim")
                assertEquals(10,totals.getInt("locks"))
                assertTrue(totals.getInt("max_error_mdeg")<=200)
                singles+=totals.getInt("one_drag")
                if (set==0) {
                    initialDrags+=totals.getInt("drags")
                    initialTime+=totals.getLong("lock_ms")
                } else if (set==2) {
                    adaptedDrags+=totals.getInt("drags")
                    adaptedTime+=totals.getLong("lock_ms")
                }
            }
            assertTrue("$stage single press $singles/120",singles>=100)
            assertTrue("$stage first=$initialDrags last=$adaptedDrags",adaptedDrags<initialDrags)
            assertTrue("$stage first=$initialTime last=$adaptedTime",adaptedTime<initialTime)
        }
    }

    @Test fun nearHorizontalTurnVerifiesAfterReleaseEvenWithOneOffsetCorner() {
        // Recreate the last nomination and the measured one-pixel shifts.
        val white=cue.copy(center=V(1.26830,.68123),radius=.0295)
        val orange=target.copy(center=V(.73428,.71722),radius=.0295)
        val view=d.copy(table=Bounds(122,136,901,525),balls=listOf(white,orange),
            ui=d.ui.copy(aimAngle=185.318,cueAngle=185.0,contact=V(.03166,.56613)))
        val drill=AimDrill(AimLesson.BALL,10,tick,continuous=true)
        val a=PoolAssistAim(drill)
        a.start(frame().copy(d=view),75,tick)
        a.tap(screen.project(GuideInk.pixel(view.table,orange.center)),tick)
        assertEquals(176.144,drill.targetAngle,.01)
        fun see(board:Detection):AssistTurn? {
            tick+=120
            return a.observe(frame().copy(d=board),PoolTurnGuard.Signal.UNKNOWN,tick)
        }
        assertNull(see(view))
        val turn=requireNotNull(see(view))
        drill.trace.pressed(tick)
        val end=view.copy(balls=listOf(white.copy(center=V(1.26830,.67866)),orange.copy(center=V(.73170,.71722))),
            pockets=view.pockets.mapIndexed { i,h -> if (i==5) h+V(.013,.009) else h },
            ui=view.ui.copy(aimAngle=176.074,cueAngle=176.0,contact=V(.79350,.71125)))
        assertNull(see(end))
        assertTrue(a.owns(turn))
        a.delivered(turn,true,tick)
        repeat(4) { assertNull(see(end)) }
        assertEquals(1,drill.report(studyId()).getInt("locked"))
        assertTrue(a.active && a.blocksShot && drill.resetting)
    }

    @Test fun opticalBlinkNeedsNewLockEvidenceAndCannotAcceptAStalePick() {
        val drill=AimDrill(AimLesson.BALL,10,tick,continuous=true)
        val a=PoolAssistAim(drill)
        val idle=PoolTurnGuard.Signal.UNKNOWN
        angle=270.0
        a.start(frame(),75,tick)
        tick+=120
        assertNull(a.observe(null,idle,tick))
        fun tap()=a.tap(screen.project(GuideInk.pixel(d.table,target.center)),tick)
        tap()
        assertTrue(a.selecting)
        assertNull(a.ball)
        fun see() {
            tick+=120
            assertNull(a.observe(frame(),idle,tick))
        }
        see()
        tap()
        repeat(3) { see() }
        assertEquals(0,drill.report(studyId()).getInt("rounds"))
        tick+=120
        assertNull(a.observe(frame().copy(idle=false),idle,tick))
        assertEquals("รอแถบแรงซ้าย",a.label)
        repeat(3) { see() }
        assertEquals(0,drill.report(studyId()).getInt("rounds"))
        see()
        assertEquals(1,drill.report(studyId()).getInt("aligned"))
        assertTrue(a.blocksShot && drill.resetting)
    }

    @Test fun continuousDrillRecordsFailureAndCyclesBeyondTenWithoutStopping() {
        val drill=AimDrill(AimLesson.BALL,10,tick,continuous=true)
        val a=PoolAssistAim(drill)
        select(a,drill.lesson)
        // Missing optical samples must not end a live nomination or emit a gesture.
        tick+=120
        assertNull(a.observe(null,PoolTurnGuard.Signal.UNKNOWN,tick))
        assertTrue(a.active)
        tick+=120
        assertNull(a.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,tick))
        assertTrue(a.active)
        assertEquals(0,drill.report(studyId()).getInt("failed"))
        // A prolonged loss still ends the trial on the next confirmed frame.
        tick+=900
        assertNull(a.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,tick))
        assertTrue(a.active)
        assertEquals(1,drill.report(studyId()).getInt("failed"))
        repeat(1600) {
            tick+=120
            val cmd=a.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,tick)
            assertTrue(a.active && a.blocksShot)
            if(cmd!=null) {
                drill.trace.pressed(tick)
                var sweep=requireNotNull(cmd.drag.sweep)
                while(true) {
                    angle=(angle+sweep.turn*.5+360)%360
                    tick+=145
                    val f=frame()
                    assertNull(a.observe(f,PoolTurnGuard.Signal.UNKNOWN,tick))
                    assertTrue(a.owns(cmd))
                    val next=sweep.follow(requireNotNull(a.turnFrame?.detection)) ?: break
                    a.continued(cmd,next,tick-10,tick)
                    sweep=next
                }
                a.delivered(cmd,true,tick+10)
            }
            if(drill.report(studyId()).getInt("locked")>=12) {
                val report=drill.report(studyId())
                assertTrue(report.getInt("rounds")>10)
                val turns=report.getJSONArray("attempts").objects().filter { it.optString("status")=="LOCKED" }
                    .map { PoolAutoAim.error(it.getDouble("goal_deg"),it.getDouble("before_deg")) }
                assertTrue("actual back turn CW: $turns",turns.any { it>=160 })
                assertTrue("actual back turn CCW: $turns",turns.any { it<=-160 })
                a.reset(PoolAssistAim.State.CANCELLED)
                assertFalse(a.active)
                return
            }
        }
        fail("continuous drill did not progress")
    }

    @Test fun cancelledTouchCannotLearnOrContinueOnAnotherTarget() {
        val drill=AimDrill(AimLesson.BALL,5,tick)
        val a=PoolAssistAim(drill)
        select(a,drill.lesson)
        fun sample():AssistTurn? {
            tick+=120
            return a.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,tick)
        }
        val first=requireNotNull((1..4).firstNotNullOfOrNull { sample() })
        drill.trace.pressed(tick)
        a.reset(PoolAssistAim.State.CANCELLED)
        a.delivered(first,true,tick+40)
        assertFalse(a.owns(first))
        assertNull(sample())
        assertFalse(drill.report(studyId()).has("swipes_v1"))
        assertEquals(1,drill.report(studyId()).getInt("cancelled"))
        run(drill,a,.5)
        val report=drill.trace.finish().getJSONObject("aim")
        assertEquals(1,report.getInt("drags")-report.getInt("locked_drags"))
    }
    @Test fun continuousCompletionStopsSchedulingAndBuildsNumericReportWithoutVideo() {
        val drill=AimDrill(AimLesson.BALL,10,tick,continuous=true)
        val goal=270.0
        drill.select(frame(),target,null,tick)
        var controller=drill.aim(frame(),goal)
        var next:Double?
        repeat(109) { index ->
            val before=angle
            val sweep=requireNotNull(PracticeSweep.make(d,cue.center,goal,before,10.0,0.0,.25,fineDrill=true))
            drill.trace.rotate(tick,drill.number,screen,sweep.drag(),controller,before,goal)
            drill.trace.pressed(tick)
            tick+=200
            drill.trace.delivered(tick,true)
            angle=goal
            tick+=100
            next=drill.verified(frame(),tick)
            if(index<108) {
                assertNotNull(next)
                angle=requireNotNull(next)
                tick+=200
                controller=drill.repeatFrom(frame(),target,null,tick)
            } else assertNull(next)
        }
        assertTrue(drill.mastered)
        assertTrue(drill.result.startsWith("ฝึกสำเร็จ"))
        val log=drill.masteryReport("1.1.10",PoolCourse.baseline.json())
        assertEquals(109,log.getInt("rounds"))
        assertEquals(3,log.getJSONArray("proofs").length())
        assertEquals(36,log.getJSONArray("proofs").getJSONArray(2).length())
        assertFalse(log.has("video"))
        System.getenv("WP_MASTERY_TRACE")?.let { java.io.File(it).writeText(log.toString()) }
    }

    @Test fun actualStuckGeometryDoesNotWaitForeverOnRememberedNonTarget() {
        val white=Reading(0,V(.5725288831835686,.5615384615384615),.0295,.98)
        val blue=Reading(null,V(.27471116816431324,.19487179487179487),.0295,.35,tint=2)
        val green=Reading(null,V(1.9332477535301669,.05897435897435897),.0295,.35,tint=6)
        val screenshot=d.copy(table=Bounds(122,136,901,526),balls=listOf(green,blue,white),
            ui=d.ui.copy(aimAngle=223.19937137238117,cueAngle=223.0,contact=null,guide=null))
        val phantom=Reading(null,V(.24,.23),.02,.35,remembered=true)
        val drill=AimDrill(AimLesson.BALL,10,tick,continuous=true)
        val a=PoolAssistAim(drill)
        val base=AssistFrame(screen,tick,screenshot,true,true,true)
        a.start(base,75,tick)
        a.tap(screen.project(GuideInk.pixel(screenshot.table,blue.center)),tick)
        assertEquals(PoolAssistAim.State.AIMING,a.state)
        val withMemory=base.copy(d=screenshot.copy(balls=screenshot.balls+phantom))
        assertFalse(withMemory.usable(true))
        assertTrue(withMemory.measuredForBallDrill().usable(true))
        val turns=(1..8).firstNotNullOfOrNull {
            tick+=120
            a.observe(withMemory.copy(at=tick),PoolTurnGuard.Signal.UNKNOWN,tick)
        }
        assertNotNull(turns)
        assertTrue(a.blocksShot)
        assertEquals(0,drill.report(studyId()).getInt("locked"))
    }

    @Test fun disappearingUnconfirmedOutlineRefreshesButMissingTargetNeverAuthorizesTurn() {
        val phantom=Reading(null,V(.2,.7),.02,.35)
        val initial=frame().copy(d=d.copy(balls=d.balls+phantom))
        val drill=AimDrill(AimLesson.BALL,10,tick,continuous=true)
        val a=PoolAssistAim(drill)
        a.start(initial,75,tick)
        a.tap(screen.project(GuideInk.pixel(d.table,target.center)),tick)
        repeat(4) {
            tick+=120
            assertNull(a.observe(frame().copy(d=d.copy(balls=listOf(cue,phantom.copy(remembered=true)))),PoolTurnGuard.Signal.UNKNOWN,tick))
        }
        val action=(1..10).firstNotNullOfOrNull {
            tick+=120
            a.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,tick)
        }
        assertNotNull(action);assertTrue(a.active && a.blocksShot)
    }

    @Test fun stoppingAfter100RoundsProducesPartialReportWithoutVideo() {
        val drill=AimDrill(AimLesson.BALL,10,tick,continuous=true)
        val goal=270.0
        drill.select(frame(),target,null,tick)
        var controller=drill.aim(frame(),goal)
        repeat(101) {
            val before=angle
            val sweep=requireNotNull(PracticeSweep.make(d,cue.center,goal,before,10.0,0.0,.25,fineDrill=true))
            drill.trace.rotate(tick,drill.number,screen,sweep.drag(),controller,before,goal)
            drill.trace.pressed(tick);tick+=200;drill.trace.delivered(tick,true)
            angle=goal;tick+=100
            angle=requireNotNull(drill.verified(frame(),tick))
            tick+=200;controller=drill.repeatFrom(frame(),target,null,tick)
        }
        drill.miss(true,tick)
        assertFalse(drill.mastered)
        val log=requireNotNull(drill.sessionReport("1.2.1",PoolCourse.baseline.json()))
        assertEquals("STOPPED",log.getString("outcome"))
        assertEquals(102,log.getInt("rounds"))
        assertEquals(101,log.getInt("locked"))
        assertEquals(32,log.getJSONArray("recent").length())
        val histogram=log.getJSONArray("drag_histogram")
        val row=(0 until histogram.length()).map{histogram.getJSONArray(it)}.single{it.getString(0)=="LOCKED"}
        assertEquals(1,row.getInt(1));assertEquals(101,row.getInt(2))
        System.getenv("WP_STOPPED_TRACE")?.let{java.io.File(it).writeText(log.toString())}
    }

}
