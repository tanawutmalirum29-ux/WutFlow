package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class PoolStationaryBallsTest {
    private val box=Bounds(122,136,901,525)
    private val cue=Reading(0,box.point(745.0,180.0),.0295,.98)
    private val disk=Reading(null,box.point(506.0,333.0),.0295,.35)
    private val ui=Indicators(150.0,150.0,meter=Bounds(39,195,43,474))
    private val board=Detection(box,PoolPhysics.pockets,listOf(cue,disk),ui,positionsOnly=true)
    private val anchor=PoolStationaryBalls()
    private fun confirm() {
        anchor.reset()
        repeat(2) { anchor.read(board) }
    }

    @Test fun contactJitterDoesNotMoveTheTargetAndEveryControlIsLive() {
        confirm()
        val moves=listOf(509.0 to 333.0,507.0 to 330.0,510.0 to 334.0)
        for ((i,p) in moves.withIndex()) {
            val current=board.copy(balls=listOf(
                disk.copy(center=box.point(p.first,p.second),tint=6),
                cue.copy(confidence=.81,center=box.point(744.0,179.0))),
                ui=ui.copy(cueAngle=100.0+i,aimAngle=100.0+i,pull=.2*i,
                    guide=WhiteContact(0,V(1.02,.56),null,null)))
            val result=anchor.read(current)
            assertEquals(disk.copy(tint=6),result.balls[0])
            assertEquals(cue.copy(confidence=.81),result.balls[1])
            assertSame(current.ui,result.ui)
        }
        val moved=board.copy(balls=listOf(cue,disk.copy(center=box.point(516.0,333.0))))
        assertEquals(moved,anchor.read(moved))
    }

    @Test fun nothingCanRecreateACueOrHideAChangedLayout() {
        val shifted=board.copy(balls=listOf(cue,disk.copy(center=box.point(509.0,333.0))))
        for (gap in listOf(board.copy(ui=ui.copy(meter=null)),board.copy(ui=ui.copy(placing=true)),
            board.copy(table=box.copy(t=138)),board.copy(balls=emptyList()),board.copy(positionsOnly=false))) {
            confirm()
            assertSame(gap,anchor.read(gap))
            assertEquals(shifted,anchor.read(shifted))
        }
        confirm()
        assertEquals(listOf(disk),anchor.read(board.copy(balls=listOf(disk))).balls)
        val extra=disk.copy(center=V(.3,.4))
        val added=board.copy(balls=listOf(extra,disk,cue))
        assertEquals(added,anchor.read(added))
        anchor.reset()
        assertEquals(shifted,anchor.read(shifted))
    }

    @Test fun visiblePowerBarWithNoCalibratedTipCannotStartAFalseStroke() {
        val tracker=PoolTracker("test",PoolCourse.baseline,positionsOnly=true,
            leftControlRestOnly=true,manualMatch=true)
        tracker.automaticStrokeExpected=true
        var ms=0L
        fun feed(d:Detection) {
            ms+=100
            assertNull(tracker.observe(d,ms,ms,1024,576))
        }
        repeat(5) { feed(board) }
        val moved=board.copy(balls=listOf(cue,disk.copy(center=box.point(521.0,333.0))))
        feed(moved)
        assertFalse(tracker.moving)
        assertNull(tracker.confirmed)
        repeat(4) { feed(moved) }
        feed(moved.copy(balls=listOf(cue.copy(center=box.point(722.0,175.0)),moved.balls.last()),ui=Indicators()))
        assertTrue(tracker.moving)
    }

    @Test fun onlyAMeasuredManualPullAndDepartureCanStartPassiveTracking() {
        for (case in listOf("manual","rotate","expired","lab","visible","noCue","gap")) {
            val tracker=PoolTracker("test",PoolCourse.baseline,positionsOnly=true,
                leftControlRestOnly=true,manualMatch=case!="lab")
            var at=0L
            fun tick(d:Detection?,step:Long=60) {
                at+=step
                assertNull(tracker.observe(d,at,at,1024,576))
            }
            repeat(5) { tick(board) }
            val pull=board.copy(ui=ui.copy(meter=Bounds(39,357,43,474)))
            repeat(3) { tick(if (case=="rotate") board else pull) }
            if (case=="gap") tick(null)
            val shot=board.copy(balls=listOf(cue.copy(center=box.point(706.0,190.0)),disk),ui=Indicators())
            tick(when (case) {
                "visible" -> shot.copy(ui=ui)
                "noCue" -> shot.copy(balls=listOf(disk))
                else -> shot
            },if (case=="expired") 360 else 60)
            assertEquals(case,case=="manual",tracker.moving)
            if (tracker.moving) {
                // Three consecutive drops are not a stop at 60 Hz.
                repeat(4) { tick(null,17) }
                assertTrue(tracker.moving)
                assertNull(tracker.latest)
                tick(shot.copy(balls=listOf(cue.copy(center=box.point(669.0,196.0)),disk)))
                assertTrue(tracker.moving)
                at+=360
                val end=requireNotNull(tracker.observe(null,at,at,1024,576))
                assertEquals("uncertain",end.getString("failed_cases"))
                assertFalse(end.has("actual_results") || tracker.moving)
            }
        }
    }
}
