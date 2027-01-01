package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

/** Analytic cases in table heights. No image or simulator result is a
 * ground-truth label for the game. */
class PoolMouthsTest {
    private val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
        V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
    private val model=PoolCourse.baseline
    private val radius=.0295
    private val cue=Ball(0,V(1.0,.5),radius)
    private val box=Bounds(100,130,900,530)
    private fun frame()=Detection(box,holes,listOf(Reading(0,cue.p,radius,.99)),
        Indicators(aimAngle=270.0,pull=.45878))

    @Test fun allSixRecessedMouthsWorkAtDifferentTimeStepsAndOrdering() {
        for (hz in listOf(240,360,1200)) for (i in holes.indices) {
            val angle=(PoolPhysics.pockets[i]-cue.p).degrees()
            val ordered=holes.filterIndexed { j,_->i!=j }+holes[i]
            val trace=PoolPhysics.play(listOf(cue),Shot(angle,.7),model.k,hz,ordered)
            assertTrue(trace.stopped)
            assertEquals(setOf(0),trace.potted)
            val e=trace.events.single()
            assertEquals(Impact.POCKET,e.kind)
            assertEquals(5,e.other)
            val plan=BoardPlan.fromTrace(listOf(cue),trace,true,pockets=ordered)
            assertEquals(holes[i],plan.lines.single().pocket)
            assertEquals(e.contact,plan.lines.single().points.last())
            assertTrue((e.contact-PoolPhysics.pockets[i]).length()<.08)
            assertTrue(e.contact.x in .0..2.0 && e.contact.y in .0..1.0)
        }
        assertNull(PoolMouths.read(holes.dropLast(1)+holes.first()))
    }

    @Test fun oneOccludedCornerCannotSwitchTheWholeTableToFlushPhysics() {
        fun recessed(p:List<V>)=requireNotNull(PoolMouths.read(p)).recessed
        val masked=holes.toMutableList()
        masked[2]=V(2.0,-.008)
        assertTrue(recessed(masked.reversed()))
        masked[3]=V(.0,1.01)
        assertFalse(recessed(masked))
        masked[3]=holes[3]
        masked[2]=V(2.0,0.0)
        assertFalse(recessed(masked))
        masked[2]=V(1.995,-.022)
        assertTrue(recessed(masked))
        masked[3]=V(.005,1.022)
        assertFalse(recessed(masked))
        masked[3]=holes[3]
        masked[2]=V(1.995,-.005)
        assertFalse(recessed(masked))
        masked[2]=V(1.993,-.022)
        assertFalse(recessed(masked))
        assertFalse(recessed(PoolPhysics.pockets))
    }

    @Test fun lipGrazeAndSidewaysPassAreNotPotsAndShortShotStops() {
        val mouths=requireNotNull(PoolMouths.read(holes))
        assertEquals(-1,mouths.entry(V(.957,radius),V.direction(-65.0),radius))
        assertEquals(1,mouths.entry(V(1.037,radius),V.direction(-103.0),radius))
        assertEquals(-1,mouths.entry(V(1.037,radius),V.direction(-90.0),radius))
        assertEquals(-1,mouths.entry(V(1.037,radius),V.direction(-83.0),radius))
        assertEquals(-1,mouths.entry(V(1.0,radius),V.direction(-5.0),radius))
        assertEquals(-1,mouths.entry(V(1.0,radius),V.direction(90.0),radius))
        assertEquals(-1,mouths.entry(V(1.92,radius),V.direction(-90.0),radius))
        val graze=PoolPhysics.play(listOf(cue.copy(p=V(.957,.15))),Shot(-90.0,.2),model.k,holes=holes)
        assertEquals(Impact.CUSHION,graze.events.first().kind)
        assertTrue(graze.potted.isEmpty())
        val short=PoolPhysics.play(listOf(cue),Shot(270.0,.06),model.k,holes=holes)
        assertTrue(short.stopped && short.events.isEmpty())
        assertTrue(short.end.single().p.y>.4)
    }

    @Test fun shallowSideMissReboundsFromTheRoundedLipOnEitherRail() {
        for (sx in listOf(-1,1)) for (sy in listOf(-1,1)) {
            val well=V(1.0,if (sy<0) 0.0 else 1.0)
            val axis=V(sx.toDouble(),sy*.276).unit()
            val start=well+V(sx*.008,-sy*radius)-axis*.5
            for (hz in listOf(240,360,1200)) {
                val trace=PoolPhysics.play(listOf(cue.copy(p=start)),Shot(axis.degrees(),.5),
                    model.k,hz,holes.reversed(),MeasuredLaunch(1.0,5))
                val first=trace.events.first()
                assertEquals(Impact.CUSHION,first.kind)
                assertEquals(well.x+sx*.058,first.contact.x,.0001)
                assertEquals(well.y,first.contact.y,.0001)
                assertTrue(first.outgoing.y*sy < -2*kotlin.math.abs(first.outgoing.x))
                assertTrue(first.outgoing.length()<first.incoming.length())
                assertTrue(trace.path.all { it.p.y in 0.0..1.0 })
            }
        }
    }

    @Test fun bevelNormalsRequireARecessedOpeningAndTheCorrectSideOfTheLip() {
        val deep=requireNotNull(PoolMouths.read(holes.reversed()))
        val flush=requireNotNull(PoolMouths.read(PoolPhysics.pockets))
        val start=V(2-radius,.924)
        val incoming=V.direction(4.0)
        val normal=requireNotNull(deep.endNormal(start,incoming,radius))
        assertEquals(1.0,normal.length(),1e-9)
        assertTrue(normal.x<0 && normal.y>0)
        assertEquals(normal.x,deep.endNormal(start+incoming*.008,incoming,radius)!!.x,1e-9)
        assertNull(flush.endNormal(start,incoming,radius))
        assertNull(deep.endNormal(start,V.direction(-4.0),radius))
        assertNull(deep.endNormal(V(2-radius,.90),incoming,radius))

        val exit=V.direction(60.0)
        val graze=V(1.032,1-radius)
        assertNull(deep.sideJaw(graze,exit,radius,nearLip=true))
        assertNull(flush.sideJaw(graze,exit,radius,farLip=true))
        assertNotNull(deep.sideJaw(graze,exit,radius,farLip=true))
        assertNull(deep.sideJaw(V(1.08,1-radius),exit,radius,farLip=true))
    }

    @Test fun forceEstimateUsesOnlyVerifiedScaleAndPreservesHistoryAndObservations() {
        val base=frame().copy(balls=listOf(Reading(0,V(.1,.42),radius,.99)))
        val raw=base.copy(ui=Indicators(aimAngle=0.0,pull=.1,power=.8))
        val verified=raw.copy(ui=raw.ui.copy(verifiedPower=.18))
        val weak=requireNotNull(BoardPlan.estimate(raw,model))
        assertEquals(weak,BoardPlan.estimate(raw.copy(ui=raw.ui.copy(power=null)),model))
        val strong=requireNotNull(BoardPlan.estimate(verified,model))
        assertFalse(strong.calibrated)
        assertTrue(strong.lines.single().points.last().x>weak.lines.single().points.last().x+.2)
        val launch=MeasuredLaunch(.32,6,.56)
        fun predict(d:Detection)=requireNotNull(PoolForecast.make(d,model,launch))
        assertEquals(predict(raw).focus.board,predict(verified).focus.board)
        assertEquals(.1,requireNotNull(predict(verified).frame.ui.pull),0.0)
        assertEquals(.1+.32*.32/(2*.56),predict(verified).focus.path.last().x,.001)
    }

    @Test fun longRollingPathReachesObjectWithoutGivingAnAnonymousBallAnIdentity() {
        val d=frame().copy(balls=listOf(Reading(0,V(.12,.08),radius,.98),
            Reading(null,V(1.92,.052),radius,.35)),ui=Indicators(aimAngle=-.85,pull=.45878))
        val launch=MeasuredLaunch(1.476,6)
        val forecast=requireNotNull(PoolForecast.make(d,model,launch))
        assertEquals(1,forecast.focus.target)
        assertTrue(requireNotNull(forecast.focus.board).lines.single { !it.cue }.potted)
        val reported=forecast.json(150).getJSONArray("potted")
        assertTrue((0 until reported.length()).all { reported.getInt(it)==0 })
        assertNull(PoolForecast.make(d.copy(surround=PoolSurround(tray=0)),model,launch))
        assertNull(BoardPlan.estimate(d.copy(surround=PoolSurround(tray=0)),model))
    }

    @Test fun projectedLimitAndRecoveredPocketAreNotNewObservations() {
        val d=frame()
        val projection=requireNotNull(PoolFocus.direction(d.copy(ui=d.ui.copy(pull=null))))
        assertEquals("LIMIT",projection.end)
        assertEquals(.0,projection.path.last().y,1e-6)
        val five=d.copy(pockets=holes.filterIndexed { i,_->i!=1 })
        assertNull(BoardPlan.estimate(five,model))
        val tracker=PoolTracker("0.15.8",model)
        fun feed(frame:Detection,t:Long)=tracker.observe(frame,t,t,1000,650)
        feed(d,100);feed(d,180);feed(five,260)
        val line=requireNotNull(tracker.focus()?.board).lines.single()
        assertTrue(line.potted)
        assertEquals(holes[1],line.pocket)
        assertEquals(5,tracker.latest?.pockets?.size)
        for (time in 340L..1800L step 80) feed(five,time)
        assertNull(tracker.focus()?.board)
    }

    @Test fun duplicateBurstsAndSubpixelTravelDoNotSplitOneStroke() {
        val tracker=PoolTracker("0.15.8",model)
        var time=0L
        fun feed(x:Double,dt:Long=12):org.json.JSONObject? {
            time+=dt
            val d=frame().copy(balls=listOf(Reading(0,V(x,.5),radius,.99)),ui=Indicators())
            return tracker.observe(d,time,time,1000,650)
        }
        repeat(3) { feed(.2,80) }
        feed(.26)
        repeat(5) { assertNull(feed(.26)) }
        repeat(24) { assertNull(feed(.26+.002*it)) }
        assertTrue(tracker.moving)
        repeat(2) { assertNull(feed(.306,80)) }
        assertNotNull(feed(.306,80))
        assertFalse(tracker.moving)
    }

    @Test fun ballInHandIsNotAStrokeAndARegularGradientIsNotAHalo() {
        val w=1000
        val pixels=Pixels(w,650,IntArray(w*650) { 0x3296bd })
        assertFalse(PoolVision.placementHalo(pixels,box,500,330))
        for (x in 420..580) for (y in 250..410)
            if ((x-500)*(x-500)+(y-330)*(y-330)<=65*65) pixels.rgb[y*w+x]=0x80bed2
        assertTrue(PoolVision.placementHalo(pixels,box,500,330))
        val tracker=PoolTracker("0.15.8",model)
        fun feed(t:Long,x:Double,placing:Boolean=false)=tracker.observe(frame().copy(
            balls=listOf(Reading(0,V(x,.5),radius,.98)),ui=Indicators(placing=placing)),t,t,w,650)
        repeat(3) { feed(it*80L,.4) }
        feed(240,.45)
        assertTrue(tracker.moving)
        assertNull(feed(320,.5,true))
        assertFalse(tracker.moving)
        assertNull(feed(400,1.0,true))
        assertNull(feed(480,1.2))
        assertFalse(tracker.moving)
    }

    @Test fun denseBreakKeepsOneShotWhenTraceIsFull() {
        val tracker=PoolTracker("0.15.8",model)
        val others=(1..15).map { Reading(it,V(.1+it*.1,.7),radius,.95) }
        fun feed(i:Int,x:Double)=tracker.observe(frame().copy(
            balls=listOf(Reading(0,V(x,.4),radius,.98))+others,ui=Indicators()),i*20L,i*20L,1000,650)
        repeat(3) { feed(it,.1) }
        for (i in 3..152) assertNull(feed(i,.1+(i-2)*.01))
        assertTrue(tracker.moving)
        for (i in 153..161) assertNull(feed(i,1.6))
        val shot=requireNotNull(feed(162,1.6))
        assertEquals(2000,shot.getJSONArray("trajectories").length())
        assertEquals("uncertain",shot.getString("failed_cases"))
        assertFalse(tracker.moving)
    }
}
