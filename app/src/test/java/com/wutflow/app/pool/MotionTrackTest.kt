package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class MotionTrackTest {
    private val box=Bounds(20,20,820,420)
    private fun ball(x:Double,n:Int?=0)=Reading(n,V(x,.45),.029,.95)
    private fun frame(vararg b:Reading)=Detection(box,PoolPhysics.pockets,b.toList(),Indicators(),positionsOnly=true)

    @Test fun hintReflectsAtRailButOnlyMeasuredCentresAreReturned() {
        val tracks=PoolTracks()
        tracks.update(frame(ball(.22)),100,true)
        val d=tracks.update(frame(ball(.09)),160,true)
        val key=tracks.keys.single()
        assertTrue(requireNotNull(tracks.region(d,243)).contains(ball(.147)))
        assertNull(tracks.region(d,160))
        assertNull(tracks.region(d,410))
        val read=tracks.update(frame(ball(.135)),243,true)
        assertEquals(.135,read.balls.single().center.x,.0)
        assertEquals(key,tracks.keys.single())
        tracks.update(frame(ball(.135,4)),252,true)
        assertNotEquals(key,tracks.keys.single())
    }

    @Test fun movingNumberConflictAndSymmetricTieRetireKeys() {
        val tracks=PoolTracks()
        tracks.update(frame(ball(.3,1),ball(.6,2)),100,true)
        val old=tracks.keys.toSet()
        tracks.update(frame(ball(.32,3),ball(.57,4)),130,true)
        assertTrue(old.intersect(tracks.keys.toSet()).isEmpty())
        tracks.reset()
        tracks.update(frame(ball(.4,null),ball(.6,null)),300,true)
        val earlier=tracks.keys
        tracks.update(frame(ball(.5,null)),410,true)
        assertTrue(tracks.incomplete)
        assertFalse(tracks.keys.single() in earlier)
    }

    @Test fun delayedRailUsesMeasuredTimeNotAnInventedIntersection() {
        fun banks(interrupt:Boolean):String {
            val c=PoolContacts()
            for((t,x) in listOf(0 to .105,58 to .041,66 to .031,77 to .034,132 to .09,150 to .12)) {
                if(interrupt && t==77)c.gap()
                c.observe(t,mapOf(0 to Ball(0,V(x,.45),.029)),PoolPhysics.pockets,400)
            }
            return c.result().toString()
        }
        assertEquals("[[66,1,0,0]]",banks(false))
        assertEquals("[]",banks(true))
    }

    @Test fun invisibleIntervalGetsDistinctInkAndNeverJoinsGreenHistory() {
        val h=RouteHistory(followAll=true)
        fun tick(t:Long,x:Double?)=h.update(x?.let{frame(ball(it))},840,440,t,null,listOf(7),true)
        tick(10,.2)
        tick(31,.25)
        assertNull(tick(75,null))
        tick(109,.46)
        val g=requireNotNull(tick(130,.48))
        assertEquals(listOf(V(.46,.45),V(.48,.45)),g.measured)
        assertEquals(listOf(V(.2,.45),V(.25,.45)),g.others.single())
        assertEquals(V(.25,.45) to V(.46,.45),g.gaps.single())
        val ink=mutableListOf<Int>()
        GuideInk.lines(g){_,_,i->ink+=i}
        assertEquals(1,ink.count{it==GuideInk.GAP})
        assertEquals(2,ink.count{it==GuideInk.OBSERVED})
        assertNull(h.update(frame(ball(.48)),840,440,180,null,listOf(7),false))
    }

    @Test fun motionDelayIsBoundedByHeatAndEndsWithTheShot() {
        val c=PoolCadence(1)
        repeat(12){c.complete(9,true,true)}
        assertTrue(c.recordDelay(false,1) in 16..22)
        assertEquals(150L,c.recordDelay(true,1))
        c.complete(9,false)
        assertTrue(c.recordDelay(false,1)>=80)
        val pair=PoolCadence(2)
        pair.complete(9,true,true)
        assertTrue(pair.recordDelay(false,2)>=85)
    }

    @Test fun omittedRememberedDiskCannotShiftReportIndices() {
        val tracker=PoolTracker("1.2.15",PoolCourse.baseline)
        val d=frame(ball(.2),ball(.5,2).copy(remembered=true),ball(.8,3))
        tracker.observe(d,100,100,840,440)
        val focus=PoolFocus("AIM","BALL",listOf(V(.2,.45),V(.75,.45)),2,V(.77,.45))
        assertEquals(1,tracker.decision(12,null,focus).getJSONObject("focus").getInt("target_index"))
        assertFalse(tracker.decision(12,null,focus.copy(target=1)).has("focus"))
    }
}
