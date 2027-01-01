package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class PoolRestTest {
    private val slot=Bounds(39,195,43,474)
    private val idle=GaugeSample(slot,slot.t,true,null)
    private val table=Bounds(122,136,902,526)
    private val ids=listOf(15,10,4)
    private fun frame(dx:Double,drift:Double=0.0)=Detection(table,PoolPhysics.pockets,listOf(
        Reading(0,V(.35,.5),.0295,.95),
        Reading(null,V(.7+dx/table.h,.7),.0295,.35),
        Reading(9,V(1.5,.3+drift/table.h),.0295,.95)
    ),Indicators(aimAngle=15.0,meter=slot))

    @Test fun verifiedBarVetoesFalseStrokesAndCannotCarryOverToOtherFrames() {
        val tracker=PoolTracker("1.0.0",PoolCourse.baseline,positionsOnly=true)
        var at=0L
        fun feed(x:Double,gauge:GaugeSample?)=tracker.observe(frame(x),++at*90,at*90,1024,576,gauge)
        repeat(4) { assertNull(feed(0.0,idle)) }
        repeat(5) {
            assertNull(feed(if (it%2==0) 13.0 else 0.0,idle))
            assertFalse(tracker.moving)
            assertNull(tracker.confirmed)
            assertFalse(tracker.decision(1,null).has("shot_id"))
        }
        repeat(3) { assertNull(feed(0.0,idle)) }
        assertNotNull(tracker.confirmed)
        assertNull(feed(15.0,null))
        assertTrue(tracker.moving)
        assertNull(feed(29.0,idle))
        val end=requireNotNull(feed(16.0,idle))
        assertTrue(end.has("actual_results"))
        assertEquals("uncertain",end.getString("failed_cases"))
        assertFalse(end.has("endpoint_errors"))
        assertFalse(tracker.moving)
        assertNull(tracker.confirmed)
        assertNull(feed(29.0,idle))
        assertFalse(tracker.moving)
    }

    @Test fun autoplayRequiresReturnedLeftControlNotStableBallPixels() {
        val tracker=PoolTracker("test",PoolCourse.baseline,positionsOnly=true,leftControlRestOnly=true)
        var at=0L
        fun feed(x:Double,gauge:GaugeSample?)=tracker.observe(frame(x),++at*90,at*90,1024,576,gauge)
        repeat(4) { assertNull(feed(0.0,idle)) }
        // A rotation with no dispatched power action cannot create a shot.
        assertNull(feed(18.0,null))
        assertFalse(tracker.moving)
        repeat(4) { assertNull(feed(0.0,idle)) }
        tracker.automaticStrokeExpected=true
        assertNull(feed(15.0,null))
        assertTrue(tracker.moving)
        repeat(20) { assertNull(feed(15.0,null));assertTrue(tracker.moving) }
        // The two fresh returned resting gauges end the control wait,
        // even if the fitted outlines disagree. Quarantine their endpoints.
        assertNull(feed(29.0,idle))
        val end=requireNotNull(feed(16.0,idle))
        assertEquals("LEFT_CONTROL",end.getString("stop_basis"))
        assertEquals("uncertain",end.getString("failed_cases"))
        assertFalse(tracker.moving)
    }

    @Test fun opponentAimEndsOnlyTheManualObservationBeforeTheirStroke() {
        val tracker=PoolTracker("test",PoolCourse.baseline,positionsOnly=true,leftControlRestOnly=true,manualMatch=true)
        var at=0L
        fun feed(dx:Double,ui:Indicators,bar:GaugeSample?=null)=tracker.observe(
            frame(dx).copy(ui=ui,positionsOnly=true),++at*100,at*100,1024,576,bar)
        val own=frame(.0).ui
        val other=Indicators(aimAngle=41.0)
        repeat(5) { assertNull(feed(.0,own,idle)) }
        tracker.automaticStrokeExpected=true
        assertNull(feed(15.0,Indicators()))
        assertTrue(tracker.moving)
        repeat(10) { assertNull(feed(15.0,Indicators())) }
        repeat(7) { assertNull(feed(15.0,other.copy(cueAngle=41.0))) }
        repeat(4) { assertNull(feed(15.0,other)) }
        // A gap or a moving anonymous disk breaks the aim window.
        at++
        assertNull(tracker.observe(null,at*100,at*100,1024,576))
        repeat(5) { assertNull(feed(15.0,other)) }
        assertNull(feed(25.0,other))
        repeat(7) { assertNull(feed(25.0,other)) }
        val end=requireNotNull(feed(25.0,other.copy(aimAngle=30.0)))
        assertEquals("NEXT_AIM",end.getString("stop_basis"))
        assertTrue(end.has("actual_results"))
        assertEquals("uncertain",end.getString("failed_cases"))
        assertFalse(end.getBoolean("usable"))
        assertFalse(end.has("endpoint_errors"))
        assertFalse(tracker.moving || tracker.settledResult)
        assertNull(tracker.confirmed)
        tracker.automaticStrokeExpected=false
        repeat(6) { assertNull(feed(25.0,other)) }
        assertNull(feed(39.0,Indicators()))
        assertFalse(tracker.moving)
    }

    @Test fun manualTimeoutDoesNotRecordAnotherPlayersPositionAsTheStop() {
        val tracker=PoolTracker("test",PoolCourse.baseline,positionsOnly=true,leftControlRestOnly=true,manualMatch=true)
        var at=0L
        fun feed(dx:Double,ui:Indicators)=tracker.observe(
            frame(dx).copy(ui=ui,positionsOnly=true),++at*200,at*200,1024,576)
        repeat(4) { assertNull(feed(.0,Indicators())) }
        tracker.automaticStrokeExpected=true
        assertNull(feed(12.0,Indicators()))
        assertTrue(tracker.moving)
        repeat(124) { assertNull(feed(12.0,Indicators())) }
        val end=requireNotNull(feed(30.0,Indicators()))
        assertEquals("TIMEOUT",end.getString("stop_basis"))
        assertFalse(end.has("actual_results"))
        assertFalse(tracker.moving || tracker.settledResult)
        assertNull(tracker.confirmed)
    }

    @Test fun onlyTheCurrentFullIdleScaleCanOverrideMotion() {
        val ui=frame(0.0).ui
        assertTrue(idle.confirmsRest(ui))
        assertFalse(idle.confirmsRest(ui.copy(meter=null)))
        assertFalse(idle.confirmsRest(ui.copy(placing=true)))
        assertFalse(idle.confirmsRest(ui.copy(pull=.4)))
        assertFalse(idle.copy(idle=false).confirmsRest(ui))
        assertFalse(idle.copy(tip=slot.t+4).confirmsRest(ui))
        assertFalse(idle.copy(rest=slot.copy(b=slot.b+4)).confirmsRest(ui))
    }

    @Test fun oscillationNeedsFreshIdleControlsAndAllTheSameTracks() {
        val window=PoolRestWindow()
        for (i in 0..4) {
            val d=frame(if (i%2==0) 0.0 else 5.0)
            val reverse=i%2!=0
            assertEquals(i==4,window.stopped(if (reverse) d.copy(balls=d.balls.reversed()) else d,
                if (reverse) ids.reversed() else ids,idle,100L*i))
        }
        assertFalse(window.stopped(frame(0.0),ids,null,500))
        assertFalse(window.stopped(frame(0.0),ids,idle,600))
        repeat(9) { i ->
            assertFalse(window.stopped(frame(0.0),listOf(15,i+40,4),idle,700L+100*i))
        }
    }

    @Test fun slowRollMissingControlsAndGapsCannotPassAsJitter() {
        val d=frame(0.0)
        for (reason in 0..9) {
            val window=PoolRestWindow()
            repeat(20) { i ->
                val control=when(reason) {
                    1 -> idle.copy(idle=false)
                    2 -> idle.copy(rest=slot.copy(t=210))
                    else -> idle
                }
                val input=when(reason) {
                    0 -> frame(if (i%2==0) 0.0 else 4.0,i*.9)
                    3 -> d.copy(ui=d.ui.copy(aimAngle=null))
                    4 -> d.copy(ui=d.ui.copy(placing=true))
                    5 -> d.copy(surround=PoolSurround(tray=11))
                    6 -> d.copy(ui=d.ui.copy(pull=.3))
                    7 -> d.copy(balls=d.balls.drop(1))
                    8 -> frame(if (i%2==0) 0.0 else 8.0)
                    else -> d
                }
                assertFalse("reason=$reason i=$i",window.stopped(input,ids,control,i*(if (reason==9) 300L else 100L)))
            }
        }
    }

    @Test fun overlappingStopInkDoesNotHideOtherPathsOrTheMeasuredTrace() {
        val from=V(.6,.3)
        val near=RollGuide(4,.03,listOf(from,from+V(.01,.01)))
        val far=RollGuide(0,.03,listOf(V(.5,.5),V(1.0,.5)))
        val drawing=RouteDrawing(table,1024,576,PoolRoute(emptyList(),"LIMIT"),
            measured=listOf(V(.45,.3),from),rolls=listOf(near,far))
        val ink=mutableListOf<Int>()
        GuideInk.segments(drawing) { _,_,c -> ink+=c }
        assertFalse(GuideInk.PREDICTED in ink)
        assertTrue(GuideInk.CUE in ink)
        assertTrue(GuideInk.OBSERVED in ink)
    }
}
