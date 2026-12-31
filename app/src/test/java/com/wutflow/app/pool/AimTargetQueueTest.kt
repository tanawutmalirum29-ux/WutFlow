package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AimTargetQueueTest {
    private val screen=LabScreen(1024,576,1280,720)
    private val cue=Reading(0,V(1.0,.84),.03,.97)
    private val a=Reading(1,V(1.0,.55),.03,.95,tint=1)
    private val b=Reading(2,V(.6,.3),.03,.95,tint=2)
    private val c=Reading(3,V(1.0,.25),.03,.95,tint=3)
    private val d=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,listOf(cue,a,b,c),
        Indicators(270.0,270.0,V(1.0,.61),spin=V.ZERO,meter=Bounds(39,195,43,474),pull=0.0),positionsOnly=true)
    private var now=1000L
    private fun frame(board:Detection=d)=AssistFrame(screen,now,board,true,true,true)
    private fun markMastered(t:AimTargetQueue.Target) {
        var n=0
        repeat(3){repeat(36){band->
            val delta=(if(band%18==17)179.0 else (band%18+1)*10.0)*(if(band<18)1 else -1)
            t.mastery.record(band,false,JSONObject().put("round",++n).put("before_deg",180-delta)
                .put("goal_deg",180).put("actual_deg",180.05).put("error_deg",.05)
                .put("elapsed_ms",1000).put("drags",1).put("parts",1).put("status","LOCKED"),20.0)
            t.record("LOCKED")
        }}
    }
    @Test fun fullFifteenSelectionAndToggleMaintainsClickOrder() {
        val q=AimTargetQueue()
        val all=(0 until 15).map{i->Reading(i+1,V(.2+(i%5)*.38,.2+(i/5)*.25),.03,.96)}
        q.toggle(cue)
        all.forEach(q::toggle)
        assertEquals(15,q.targets.size)
        assertEquals(all,q.targets.map{it.reading})
        q.toggle(all[2])
        q.toggle(all[2])
        assertEquals(all.filterIndexed{i,_->i!=2}+all[2],q.targets.map{it.reading})
    }
    @Test fun expandedRealPracticeLayoutSelectsBothSameColourDisksWithoutCountCap() {
        // Actual 39.9-second 1.2.3 clip: 16 object outlines plus cue,
        // including the editor's two green striped balls at right cushion.
        val table=Bounds(122,136,901,525)
        val points=listOf(781 to 163,218 to 186,251 to 431,711 to 468,841 to 474,
            479 to 483,307 to 492,635 to 308,252 to 314,862 to 389,603 to 445,
            467 to 284,889 to 333,167 to 398,889 to 438,549 to 270)
        val objects=points.mapIndexed{i,p->Reading(null,table.point(p.first.toDouble(),p.second.toDouble()),
            .0295,.35,tint=if(i in listOf(12,14))6 else null)}
        val white=cue.copy(center=table.point(495.0,333.0))
        val observed=d.copy(table=table,balls=listOf(white)+objects)
        val f=frame(observed)
        assertTrue(f.usable(true))
        assertFalse(f.usable(false))
        val drill=AimDrill(AimLesson.BALL,10,now,continuous=true,queued=true)
        val controller=PoolAssistAim(drill)
        controller.start(f,75,now)
        objects.forEach{controller.tap(screen.project(GuideInk.pixel(table,it.center)),now)}
        assertEquals(16,drill.queue!!.targets.size)
        assertEquals(objects,drill.queue.targets.map{it.reading})
        assertTrue(controller.confirmQueue(now))
        assertEquals(objects.first(),controller.ball)
        assertNotEquals(drill.queue.targets[12].reading.center,drill.queue.targets[14].reading.center)
    }
    @Test fun onlyFreshTargetMatchesAndDeferredTargetReturnsAfterOthers() {
        val q=AimTargetQueue()
        listOf(a,b,c).forEach(q::toggle)
        assertEquals(0 to 1,q.next(d))
        q.defer()
        val hidden=d.copy(balls=listOf(cue,c,a.copy(remembered=true),b))
        assertEquals(1 to 3,q.next(hidden))
        markMastered(q.targets[1]);q.advance()
        assertEquals(2 to 1,q.next(hidden))
        markMastered(q.targets[2]);q.advance()
        assertFalse(q.complete)
        assertNull(q.next(hidden))
        val replaced=d.copy(balls=listOf(cue,a.copy(number=4,tint=4),b,c))
        assertNull(q.next(replaced))
        assertEquals(0 to 1,q.next(d))
        markMastered(q.targets[0]);q.advance()
        assertTrue(q.complete)
        assertEquals(1,q.targets[0].deferred)
        assertEquals(3,q.json().length())
    }
    @Test fun controllerSelectsWithoutRotatingThenDefersOcclusionAndResumesInOrder() {
        val drill=AimDrill(AimLesson.BALL,10,now,continuous=true,queued=true)
        val controller=PoolAssistAim(drill)
        controller.start(frame(),75,now)
        fun tap(disk:Reading)=controller.tap(screen.project(GuideInk.pixel(d.table,disk.center)),now)
        tap(a);tap(b);tap(c)
        assertEquals(PoolAssistAim.State.SELECT_BALL,controller.state)
        assertEquals(1,drill.number)
        assertTrue(controller.confirmQueue(now))
        assertEquals(a,controller.ball)
        assertEquals(PoolAssistAim.State.AIMING,controller.state)
        val hidden=d.copy(balls=listOf(cue,b,c,a.copy(remembered=true)))
        now+=120
        assertNull(controller.observe(frame(hidden),PoolTurnGuard.Signal.UNKNOWN,now))
        now+=4100
        assertNull(controller.observe(frame(hidden),PoolTurnGuard.Signal.UNKNOWN,now))
        assertEquals(b,controller.ball)
        assertEquals(1,drill.queue!!.targets[0].failed)
        assertEquals(1,drill.queue.targets[0].deferred)
        assertFalse(drill.mastered)
        controller.reset(PoolAssistAim.State.CANCELLED)
        val report=requireNotNull(drill.sessionReport("1.2.1",JSONObject().put("version","1.0.0")))
        assertEquals(2,report.getInt("rounds"))
        assertEquals("STOPPED",report.getString("outcome"))
        assertEquals(3,report.getJSONArray("targets").length())
        System.getenv("WP_QUEUE_TRACE")?.let{java.io.File(it).writeText(report.toString())}
    }
    @Test fun aMasteredTargetAutomaticallyAdvancesAndOnlyAllTargetsEndTheDrill() {
        val drill=AimDrill(AimLesson.BALL,10,now,continuous=true,queued=true)
        val controller=PoolAssistAim(drill)
        controller.start(frame(),75,now)
        listOf(a,c).forEach{controller.tap(screen.project(GuideInk.pixel(d.table,it.center)),now)}
        assertTrue(controller.confirmQueue(now))
        val q=requireNotNull(drill.queue)
        markMastered(q.targets[0])
        repeat(6){now+=120;controller.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,now)}
        assertEquals(c,controller.ball)
        assertFalse(drill.mastered)
        markMastered(q.targets[1])
        repeat(6){now+=120;controller.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,now)}
        assertTrue(drill.mastered)
        assertEquals(PoolAssistAim.State.READY,controller.state)
    }
    @Test fun transientPermissionsOverlayAndTurnSignalsPauseInsteadOfEndingQueue() {
        val drill=AimDrill(AimLesson.BALL,10,now,continuous=true,queued=true)
        val controller=PoolAssistAim(drill)
        controller.start(frame(),75,now)
        listOf(a,b).forEach{controller.tap(screen.project(GuideInk.pixel(d.table,it.center)),now)}
        assertTrue(controller.confirmQueue(now))
        assertTrue(controller.recoverInput("รอเกมอยู่ด้านหน้า"))
        assertTrue(controller.active)
        assertNull(controller.turnFrame)
        now+=150
        assertNull(controller.observe(frame(),PoolTurnGuard.Signal.RIGHT,now))
        assertTrue(controller.active)
        assertEquals(a,controller.ball)
        now+=150
        assertNull(controller.observe(null,PoolTurnGuard.Signal.UNKNOWN,now))
        assertTrue(controller.active)
        repeat(5){now+=120;controller.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,now)}
        assertEquals(a,controller.ball)
        assertTrue(controller.active)
        assertFalse(drill.mastered)
        controller.reset(PoolAssistAim.State.CANCELLED)
        assertFalse(controller.active)
        assertEquals(PoolAssistAim.State.CANCELLED,controller.state)
    }
    @Test fun internalFailureDefersUncompletedQueueRatherThanCancellingItsSession() {
        val drill=AimDrill(AimLesson.BALL,10,now,continuous=true,queued=true)
        val controller=PoolAssistAim(drill)
        controller.start(frame(),75,now)
        listOf(a,b).forEach{controller.tap(screen.project(GuideInk.pixel(d.table,it.center)),now)}
        assertTrue(controller.confirmQueue(now))
        controller.fail("ตรวจตัวควบคุม")
        assertTrue(controller.active)
        assertEquals(PoolAssistAim.State.WAIT_TARGET,controller.state)
        now+=120
        assertNull(controller.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,now))
        assertEquals(b,controller.ball)
        assertFalse(drill.mastered)
        assertEquals(1,drill.queue!!.targets[0].failed)
    }
    @Test fun centreBehindAnotherBallUsesHeadingOnlyWithoutClaimingContact() {
        assertNull(AimDrill.centre(d,3))
        assertEquals(270.0,requireNotNull(AimDrill.centre(d,3,allowBlocked=true)),.001)
        val aim=PoolAutoAim()
        repeat(3){assertEquals(AimStep.Wait,aim.read(d,270.0,3,practice=true,ballDrill=true,centreQueue=true))}
        assertEquals(AimStep.Locked,aim.read(d,270.0,3,practice=true,ballDrill=true,centreQueue=true))
        val hidden=d.copy(balls=listOf(cue,a,b,c.copy(remembered=true)))
        val strict=PoolAutoAim()
        repeat(4){assertNotEquals(AimStep.Locked,strict.read(hidden,270.0,3,practice=true,ballDrill=true,centreQueue=true))}
    }
}
