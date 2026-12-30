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
