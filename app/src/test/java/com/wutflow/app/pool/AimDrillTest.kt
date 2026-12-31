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
                assertTrue(drill.report(studyId()).getInt("rounds")>10)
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
}
