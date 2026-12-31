package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

/** Numeric physics invariants only; no manufactured gameplay images. */
class PoolRollTest {
    private val a=PoolPhysics.ROLL_DRAG
    private fun timed(origin:V,speed:Double)=List(9) { i ->
        val t=i*.08
        PoolPhysics.Position((t*1000).toInt(),origin+V(speed*t-a*t*t*.5,0.0))
    }
    private fun frame(x:Double)=Detection(Bounds(0,0,800,400),PoolPhysics.pockets,
        listOf(Reading(6,V(x,.5),.025,.95)),Indicators())
    @Test fun objectReboundUsesTheRecessedClothOnlyAndRespectsLearnedAxes() {
        val wells=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
            V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
        fun prediction(id:Int?,holes:List<V>,expert:PoolExpertModel=PoolExpertModel()):org.json.JSONObject {
            val rolls=PoolRoll(.82,expert)
            val points=timed(V(1.70,.5),.30)
            for (p in points) {
                val d=frame(p.p.x)
                rolls.observe(p.ms,d.copy(pockets=holes,balls=listOf(d.balls.single().copy(number=id))),listOf(9))
            }
            return rolls.result().getJSONObject(0)
        }
        val anon=prediction(null,wells)
        assertEquals("object-screen-fit",anon.getString("rail_profile"))
        assertEquals(1,anon.getJSONArray("rails").getInt(0))
        assertEquals(.46,anon.getDouble("cushion"),1e-6)
        assertEquals(.94,anon.getDouble("tangent"),1e-6)
        assertEquals(.49,prediction(0,wells).getDouble("cushion"),1e-6)
        assertEquals(.82,prediction(6,PoolPhysics.pockets).getDouble("cushion"),1e-6)
        val expert=PoolExpertModel(mapOf("NORMAL:object" to ExpertWeights(doubleArrayOf(.52,.0,.0),12,6,.2,.1)))
        val learned=prediction(6,wells,expert)
        assertEquals(.52,learned.getDouble("cushion"),1e-6)
        assertEquals(.94,learned.getDouble("tangent"),1e-6)
    }
    @Test fun measuredVelocityAndRangeUseActualTime() {
        val positions=timed(V(.7,.5),.30)
        val roll=requireNotNull(PoolPhysics.freeRoll(positions,.025,400))
        assertEquals(.30-a*.64,roll.speed,.00001)
        assertEquals(roll.speed*roll.speed/(2*a),roll.distance,.00001)
        assertNull(PoolPhysics.freeRoll(positions.mapIndexed { i,p ->
            if(i==4) p.copy(p=p.p+V(0.0,.06)) else p
        },.025,400))
    }
    @Test fun cushionDampsNormalVelocityAndRejectsObstructions() {
        val roll=PoolPhysics.Roll(V(.4,0.0))
        val from=V(1.7,.48)
        val path=requireNotNull(PoolPhysics.rollPath(from,.025,roll,.78,PoolPhysics.pockets,emptyList(),.008))
        assertEquals(listOf(1),path.rails)
        assertEquals(1.975,path.points[1].x,.00001)
        val remaining=roll.distance-(1.975-from.x)
        assertEquals(1.975-remaining*.78*.78,path.points.last().x,.00001)
        val fitted=requireNotNull(PoolPhysics.rollPath(from,.025,roll,PoolPhysics.CUE_ROLL_RAIL_NORMAL,
            PoolPhysics.pockets,emptyList(),.008,PoolPhysics.CUE_ROLL_RAIL_TANGENT))
        assertEquals(1.975-remaining*.49*.49,fitted.points.last().x,.00001)
        assertTrue(fitted.points.last().x>path.points.last().x)
        assertNull(PoolPhysics.rollPath(from,.025,roll,.78,PoolPhysics.pockets,
            listOf(Ball(2,V(1.85,.48))),.008))
        assertNull(PoolPhysics.rollPath(V(1.0,.30),.025,PoolPhysics.Roll(V(0.0,-.4)),.78,
            PoolPhysics.pockets,emptyList(),.008))
    }
    @Test fun stopIsMeasuredIndependentlyAndLostIdentityIsNotScored() {
        val r=PoolRoll()
        val samples=timed(V(.45,.5),.23)
        for(p in samples) r.observe(p.ms,frame(p.p.x),listOf(7))
        assertTrue(r.waiting)
        val prediction=r.result().getJSONObject(0)
        assertEquals("PENDING",prediction.getString("status"))
        val last=samples.last().p.x
        // Keep the original prediction frozen even when the actual stop differs.
        for(i in 1..20) r.observe(640+i*80,frame(last+.03),listOf(7))
        assertFalse(r.waiting)
        assertEquals("MEASURED",prediction.getString("status"))
        assertEquals((last+.03)/2,prediction.getJSONArray("actual").getDouble(0),.00001)
        assertTrue(prediction.getDouble("error")>0)
        val lost=PoolRoll()
        for(p in samples) lost.observe(p.ms,frame(p.p.x),listOf(7))
        lost.gap()
        assertFalse(lost.waiting)
        assertEquals("GAP",lost.result().getJSONObject(0).getString("status"))
        assertFalse(lost.result().getJSONObject(0).has("error"))
    }

    @Test fun newPositionsMoveTheDisplayButNeverRewriteFirstStopOrError() {
        val r=PoolRoll()
        val samples=timed(V(.45,.5),.23)
        for(p in samples) r.observe(p.ms,frame(p.p.x),listOf(7))
        val row=r.result().getJSONObject(0)
        val frozen=row.getJSONArray("end").toString()
        val old=r.guides.single().path.last()
        var actual=samples.last().p
        for (i in 9..14) {
            val sec=.08*i
            actual=V(.45+.23*sec-a*sec*sec*.5+.001*(i-8),.5)
            r.observe(80*i,frame(actual.x),listOf(7))
            assertEquals(actual,r.guides.single().path.first())
        }
        assertNotEquals(old,r.guides.single().path.last())
        repeat(9) { r.observe(1200+80*it,frame(actual.x),listOf(7)) }
        assertEquals(frozen,row.getJSONArray("end").toString())
        assertEquals((old-actual).length(),row.getDouble("error"),.00001)
    }

    @Test fun simultaneousOutlinesKeepTheirOwnPathsThroughReorderingAndLabelLoss() {
        val rolls=PoolRoll()
        val positions=timed(V(.45,.5),.23)
        for ((i,p) in positions.withIndex()) {
            val a=Reading(if (i<4) 3 else null,p.p,.025,if (i<4) .95 else .35)
            val b=Reading(null,V(1.8-p.p.x,.8),.025,.35)
            val pair=if (i%2==0) listOf(a,b) else listOf(b,a)
            rolls.observe(p.ms,frame(0.0).copy(balls=pair),if (i%2==0) listOf(42,91) else listOf(91,42))
        }
        val guides=rolls.guides.associateBy { it.track }
        assertEquals(setOf(42,91),guides.keys)
        assertTrue(guides.values.all { it.ball==-1 })
        assertTrue(guides.getValue(42).path.last().x>positions.last().p.x)
        assertTrue(guides.getValue(91).path.last().x<1.8-positions.last().p.x)
        val rows=rolls.result()
        assertEquals(2,rows.length())
        for (i in 1..6) {
            // A later label is not a licence to relabel the original forecast.
            rolls.observe(640+i*80,frame(positions.last().p.x+.01),listOf(42))
        }
        val checked=(0..1).map { rows.getJSONObject(it) }.associateBy { it.getInt("track") }
        assertEquals(-1,checked.getValue(42).getInt("ball"))
        assertEquals("MEASURED",checked.getValue(42).getString("status"))
        assertEquals("GAP",checked.getValue(91).getString("status"))
        assertFalse(checked.getValue(91).has("actual"))
    }

    @Test fun glancingCueKeepsAlongRailSpeedButSquareBanksAndObjectsKeepTheirFit() {
        val from=V(1.60,.90)
        val roll=PoolPhysics.Roll(V(-.8,.6)*.27)
        fun path(cue:Boolean,ratio:Double,velocity:PoolPhysics.Roll=roll)=requireNotNull(
            PoolPhysics.rollPath(from,.0295,velocity,.45,PoolPhysics.pockets,emptyList(),.008,ratio,cue))
        val previous=path(false,.84)
        val guide=path(true,.84)
        assertEquals(listOf(3),guide.rails)
        assertEquals(.94,guide.tangents.single(),1e-8)
        assertTrue(guide.points.last().x<previous.points.last().x-.02)
        assertEquals(.96,path(true,.96).tangents.single(),1e-8)
        assertEquals(.84,path(true,.84,PoolPhysics.Roll(V(.0,.27))).tangents.single(),1e-8)
        assertEquals(.84,previous.tangents.single(),1e-8)
        val twice=requireNotNull(PoolPhysics.rollPath(V(.355,.072),.029,
            PoolPhysics.Roll(V(-.866,-.5).unit()*.36),.45,PoolPhysics.pockets,emptyList(),.008,.835,true))
        assertEquals(listOf(2,0),twice.rails)
        assertEquals(.94,twice.tangents[0],1e-8)
        assertEquals(.835,twice.tangents[1],1e-8)
    }

    @Test fun midFrameDeflectionRetiresTheLineAndRefitsWithoutScoringTheOldRun() {
        val r=PoolRoll()
        val samples=timed(V(.45,.5),.23)
        samples.forEach { r.observe(it.ms,frame(it.p.x),listOf(7)) }
        val row=r.result().getJSONObject(0)
        val frozen=row.getJSONArray("end").toString()
        val turn=samples.last().p.x
        // Discard the reversal frame itself, then supply eight clean samples.
        for (i in 1..9) {
            val seconds=i*.08
            r.observe(640+i*80,frame(turn-.24*seconds+a*seconds*seconds*.5),listOf(7))
            if (i<9) assertFalse(r.waiting)
        }
        assertEquals("CONTACT_OR_POCKET",row.getString("status"))
        val path=r.guides.single().path
        assertTrue(path.last().x<path.first().x)
        repeat(8) { r.observe(1440+it*80,frame(path.first().x),listOf(7)) }
        assertFalse(r.waiting)
        assertEquals(1,r.result().length())
        assertFalse(row.has("error"))
        assertEquals(frozen,row.getJSONArray("end").toString())
    }

    @Test fun repeatedFrameAtImpactCannotHideAReversalAwayFromTheRail() {
        val r=PoolRoll()
        val samples=timed(V(.45,.5),.23)
        samples.forEach { r.observe(it.ms,frame(it.p.x),listOf(7)) }
        val last=samples.last().p.x
        r.observe(820,frame(last+.001),listOf(7))
        assertTrue(r.waiting)
        r.observe(960,frame(last-.04),listOf(7))
        assertFalse(r.waiting)
        assertEquals("CONTACT_OR_POCKET",r.result().getJSONObject(0).getString("status"))
    }

    @Test fun movingBlockerCrossesThePathBetweenTwoClearFrames() {
        val r=PoolRoll()
        val samples=timed(V(.45,.5),.23)
        val x=samples.last().p.x
        fun observe(ms:Int,cue:Double,y:Double) {
            val first=frame(cue)
            val other=Reading(null,V(x+.008,y),.025,.4)
            r.observe(ms,first.copy(balls=first.balls+other),listOf(7,8))
        }
        samples.forEach { observe(it.ms,it.p.x,.39) }
        assertTrue(r.waiting)
        observe(740,x+.017,.61)
        assertFalse(r.waiting)
        assertEquals("CONTACT_OR_POCKET",r.result().getJSONObject(0).getString("status"))
    }

    @Test fun lateSampleNeedsACoherentPathAndCannotBridgeLongLoss() {
        fun roll(extra:Int,jump:Double):PoolPhysics.Roll? {
            val points=List(9) { i ->
                val ms=i*100+if(i>3) extra else 0
                val t=ms/1000.0
                PoolPhysics.Position(ms,V(.45+.23*t-a*t*t*.5,if(i==4) .5+jump else .5))
            }
            return PoolPhysics.freeRoll(points,.025,400)
        }
        assertNotNull(roll(110,0.0))
        assertNull(roll(110,.03))
        assertNull(roll(150,0.0))
    }
}
