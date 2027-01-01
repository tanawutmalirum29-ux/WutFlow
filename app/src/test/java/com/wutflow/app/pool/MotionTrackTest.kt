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

    @Test fun aFastBankCanKeepOnlyTheUniquelyPaintedObjectBesideAMeasuredCue() {
        fun test(tint:Int?,other:Boolean):Boolean {
            val tracks=PoolTracks()
            fun onTable(x:Double,ink:Int?)=frame(ball(.14),ball(x,null).copy(tint=ink),
                *if(other) arrayOf(ball(1.88,null)) else emptyArray())
            tracks.update(onTable(.54,6),100,true)
            val key=tracks.keys[1]
            tracks.update(onTable(.91,tint),194,true)
            return key==tracks.keys[1]
        }
        assertTrue(test(6,false))
        assertFalse(test(3,false))
        assertFalse(test(null,false))
        assertFalse(test(6,true))
    }

    @Test fun eachPathHasAStableColourAndCanBeReviewedAloneAfterReordering() {
        val h=RouteHistory(followAll=true)
        val a=ball(.5,null).copy(tint=6)
        val b=ball(.8,null).copy(tint=6)
        h.update(frame(ball(.2),a,b),840,440,10,null,listOf(3,5,7),true)
        val second=frame(b.copy(center=V(.77,.45)),ball(.23),a.copy(center=V(.53,.45)))
        val shot=requireNotNull(h.update(second,840,440,85,null,listOf(7,3,5),true))
        val colours=shot.copy(byBall=true)
        fun observed(view:RouteDrawing)=buildList {
            GuideInk.lines(view) { _,_,color -> if (GuideInk.observed(color)) add(color) }
        }
        assertEquals(3,observed(colours).distinct().size)
        assertEquals(listOf(GuideInk.OBSERVED),observed(shot).distinct())
        for (path in shot.trails) {
            val single=requireNotNull(colours.isolate(path.slot))
            assertEquals(listOf(path),single.trails)
            assertEquals(listOf(GuideInk.trailColour(path)),observed(single))
            assertEquals(path.start,single.others.single().first())
            assertNull(single.board)
            assertTrue(single.rolls.isEmpty())
        }
        assertNull(colours.isolate(77))
        val third=frame(ball(.26),a.copy(center=V(.56,.45)),b.copy(center=V(.74,.45)))
        val last=requireNotNull(h.update(third,840,440,120,null,listOf(3,5,7),true))
        assertEquals(shot.trails.map { it.slot },last.trails.map { it.slot })
        assertEquals(listOf(2,2,2),shot.trails.map { it.pieces.single().size })
        assertEquals(listOf(.26,.56,.74),last.trails.map { it.pieces.single().last().x })
    }

    @Test fun oneLostCueRestartsWithItsOwnDashedGapAndDoesNotCutTheOtherPath() {
        val h=RouteHistory(followAll=true)
        fun tick(t:Long,d:Detection,keys:List<Int>)=requireNotNull(h.update(d,840,440,t,null,keys,true))
        tick(10,frame(ball(.2),ball(.7,5)),listOf(1,2))
        tick(60,frame(ball(.25),ball(.72,5)),listOf(1,2))
        tick(110,frame(ball(.74,5)),listOf(2))
        tick(160,frame(ball(.76,5),ball(.35)),listOf(2,7))
        val last=tick(210,frame(ball(.4),ball(.78,5)),listOf(7,2))
        val cue=last.trails.single { it.cue }
        val colour=last.trails.single { !it.cue }
        assertEquals(listOf(listOf(.2,.25),listOf(.35,.4)),cue.pieces.map { p->p.map { it.x } })
        assertEquals(listOf(V(.25,.45) to V(.35,.45)),cue.gaps)
        assertEquals(5,colour.pieces.single().size)
        assertTrue(requireNotNull(last.isolate(colour.slot)).gaps.isEmpty())
        assertEquals(cue.gaps,requireNotNull(last.isolate(cue.slot)).gaps)
    }

    @Test fun unresolvedAnonymousReplacementStartsFreshWithoutCrossingTheLostInterval() {
        val h=RouteHistory(followAll=true)
        fun tick(t:Long,x:Double,k:Int)=h.update(frame(ball(x,null)),840,440,t,null,listOf(k),true)
        tick(10,.2,1)
        tick(50,.3,1)
        tick(100,.9,3)
        val saved=requireNotNull(tick(150,1.0,3))
        assertEquals(2,saved.trails.size)
        assertTrue(saved.gaps.isEmpty())
        assertEquals(listOf(listOf(.2,.3),listOf(.9,1.0)),saved.trails.map { it.pieces.single().map(V::x) })
    }

    @Test fun aReturningCueHasOneReviewSlotWithoutABridgeOverAnExtendedLoss() {
        val h=RouteHistory(followAll=true)
        val review=FocusHistory()
        val pixels=Pixels(840,440,IntArray(840*440))
        fun tick(ms:Long,d:Detection,keys:List<Int>) {
            val guide=h.update(d,840,440,ms,null,keys,true)
            review.update(FocusFrame(pixels,d,null,ms,ms,guide),true)
        }
        tick(10,frame(ball(.2),ball(.7,5)),listOf(1,2))
        tick(60,frame(ball(.25),ball(.72,5)),listOf(1,2))
        tick(160,frame(ball(.74,5)),listOf(2))
        tick(270,frame(ball(.77,5)),listOf(2))
        tick(340,frame(ball(.78,5)),listOf(2))
        tick(390,frame(ball(.79,5),ball(.9)),listOf(2,7))
        tick(440,frame(ball(.95),ball(.8,5)),listOf(7,2))
        review.update(null,false)
        assertNull(review.before)
        val shot=requireNotNull(review.lastTrails?.guide)
        val cue=shot.trails.single { it.cue }
        assertTrue(cue.gaps.isEmpty())
        assertEquals(listOf(listOf(.2,.25),listOf(.9,.95)),cue.pieces.map { it.map(V::x) })
        review.reset()
        assertNull(review.lastTrails)
    }

    @Test fun identicalPaintCannotReconnectTwoLostBallsFromAPredictionAlone() {
        val h=RouteHistory(followAll=true)
        fun painted(x:Double)=ball(x,null).copy(tint=6)
        h.update(frame(painted(.4),painted(.8)),840,440,10,null,listOf(2,3),true)
        h.update(frame(painted(.42),painted(.84)),840,440,60,null,listOf(2,3),true)
        h.update(frame(painted(.44)),840,440,110,null,listOf(4),true)
        val shot=requireNotNull(h.update(frame(painted(.46)),840,440,160,null,listOf(4),true))
        assertTrue(shot.gaps.isEmpty())
        assertEquals(3,shot.trails.size)
    }

    @Test fun pullArmsFastSamplingBeforeTheFirstJumpButHeatAndCapacityStillWin() {
        val c=PoolCadence()
        repeat(8) { c.complete(34,true,armed=true) }
        assertTrue(c.recordDelay(false,1) in 16..34)
        assertEquals(2L,c.localDelay())
        assertTrue(c.recordDelay(false,2)>=85)
        assertEquals(150L,c.recordDelay(true,1))
        c.complete(34,true)
        assertTrue(c.recordDelay(false,1)>=50)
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
