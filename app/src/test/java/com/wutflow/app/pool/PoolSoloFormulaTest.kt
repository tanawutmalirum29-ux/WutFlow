package com.wutflow.app.pool

import org.junit.Test
import org.junit.Assert.*
import kotlin.math.*

class PoolSoloFormulaTest {
    private val holes=listOf(V(-.02,-.015),V(1.0,-.04),V(2.02,-.015),
        V(-.02,1.02),V(1.0,1.04),V(2.02,1.02))
    private val model=PoolCourse.baseline

    @Test fun lowPowerNoRailsUsesRequestedEquation() {
        val ball=Ball(0,V(.1,.5),.0295)
        val shot=Shot(0.0,.10)
        val trace=requireNotNull(PoolSoloFormula.playOrNull(listOf(ball),shot,model,holes))
        val v=5.25751456*.10.pow(1.20261157)/1.27
        val a=.20*9.81/1.27
        val t=2*v/(7*a)
        val after=max(0.0,v-a*t)
        val distance=v*t-.5*a*t*t+after*after/(2*.0113*9.81/1.27)
        assertTrue(trace.stopped)
        assertEquals(.1+distance,trace.end.single().p.x,1e-8)
        assertEquals(.5,trace.end.single().p.y,1e-8)
        assertTrue(trace.events.isEmpty())
    }
    @Test fun highPowerCurveUnchangedAndContinuous() {
        for(p in listOf(.40,.50,.75,1.0)) {
            assertEquals(9.08*p.pow(1.65)/1.27,PoolSoloFormula.speed(p),1e-10)
            assertEquals(.25,PoolSoloFormula.slideDuration(p),1e-10)
            assertEquals(.0115*9.81/1.27,PoolSoloFormula.rollLoss(p),1e-10)
        }
        for(i in 1..999)assertTrue(PoolSoloFormula.speed((i+1)/1000.0)>PoolSoloFormula.speed(i/1000.0))
    }

    @Test fun normalOnlyReboundChangesOnlyNormalVelocity() {
        // Near end cushion, not a jaw. Try modest oblique powers.
        val ball=Ball(0,V(1.8,.6),.0295)
        val trace=(listOf(.15,.18,.20,.22,.25).mapNotNull {
            PoolSoloFormula.playOrNull(listOf(ball),Shot(10.0,it),model,holes)
        }).first { it.events.isNotEmpty() }
        val hit=trace.events.first()
        assertEquals(1,hit.other)
        assertEquals(-hit.incoming.x*.78,hit.outgoing.x,1e-10)
        assertEquals(hit.incoming.y,hit.outgoing.y,1e-10)
        assertTrue(trace.path.zipWithNext().all { (a,b)->b.ms>=a.ms })
    }
    @Test fun ineligibleAndPocketReturnLegacyFallback() {
        val ball=Ball(0,V(.1,.5),.0295)
        assertNull(PoolSoloFormula.playOrNull(listOf(ball,Ball(1,V(.8,.5))),Shot(0.0,.25),model,holes))
        assertNull(PoolSoloFormula.playOrNull(listOf(ball),Shot(0.0,.25,V(.2,0.0)),model,holes))
        val pocket=PoolSoloFormula.playOrNull(listOf(Ball(0,V(1.0,.2))),Shot(270.0,.4),model,holes)
        assertTrue(pocket==null || 0 in pocket.potted)
    }
    @Test fun realNoRailEndpointsFromTwoSessions() {
        // First two are the 30 s holdout, remaining six the 128 s fit.
        // Positions H on both axes, gauge actually measured by WP.
        val rows=listOf(
            doubleArrayOf(0.0333800000,0.5038600000,359.9357715908,0.2482687000,0.2500000000,1.8819000000,0.4987100000,0.8160600000,0.5029800000),
            doubleArrayOf(0.0308000000,0.4961400000,359.8576937338,0.1961427000,0.2000000000,1.0937000000,0.4910000000,0.1839800000,0.4957600000),
            doubleArrayOf(0.0308000000,0.5038600000,346.1100062266,0.2482687000,0.2500000000,1.8279800000,0.0565600000,0.7905800000,0.3158400000),
            doubleArrayOf(0.0333800000,0.5064300000,348.8867167203,0.2482687000,0.2500000000,1.8459600000,0.1491000000,0.8013800000,0.3555600000),
            doubleArrayOf(0.0308000000,0.4935700000,352.9137971131,0.2482687000,0.2500000000,1.8665000000,0.2673500000,0.8075200000,0.3970200000),
            doubleArrayOf(0.0308000000,0.5012900000,0.0598903316,0.1961427000,0.2000000000,1.0937000000,0.4987100000,0.1839800000,0.5014500000),
            doubleArrayOf(0.0308000000,0.4935700000,0.1068831351,0.1589098000,0.1500000000,0.6444200000,0.4961400000,0.0624200000,0.4936300000),
            doubleArrayOf(0.0308000000,0.4987100000,0.1359157715,0.1350774000,0.1200000000,0.4672600000,0.5012900000,0.0459400000,0.4987500000)
        )
        fun error(row:DoubleArray, measured:Boolean):Double {
            val b=Ball(0,V(row[0],row[1]),.0295)
            val power=if(measured)row[3] else row[4]
            val trace=requireNotNull(PoolSoloFormula.playOrNull(listOf(b),Shot(row[2],power),model,holes))
            assertTrue(trace.events.isEmpty())
            val e=trace.end.single().p
            return hypot((e.x-row[5])*779/2,(e.y-row[6])*389)
        }
        val measured=rows.map{error(it,true)}
        val target=rows.map{error(it,false)}
        val baseline=rows.map{hypot((it[7]-it[5])*779/2,(it[8]-it[6])*389)}
        assertTrue("Old actual visible preview "+baseline.average(),baseline.average()>300)
        assertTrue("New measured average "+measured.average(),measured.average()<8)
        assertTrue("New target average "+target.average(),target.average()<22)
        assertTrue("Independent holdout "+measured.take(2).average(),measured.take(2).average()<8)
    }

    @Test fun replayKeepsOldAndNewPhysicsSeparate() {
        val b=Ball(0,V(.1,.5),.0295)
        val reading=Reading(0,b.p,b.radius,.95)
        val raw=PoolShotReplayInput(Bounds(122,136,901,525),listOf(reading),listOf(b),holes,
            Shot(0.0,.10),.1,.10,null,null,"assumed_center",false,model,true)
        val restored=PoolShotReplayInput.read(raw.freeze(183,"1.4.19",1,"solo-test")).second
        assertTrue(restored.soloFormula)
        assertEquals(raw.predict(),restored.predict())
        val legacy=PoolShotReplayInput(Bounds(122,136,901,525),listOf(reading),listOf(b),holes,
            Shot(0.0,.10),.1,.10,null,null,"assumed_center",false,model)
        val old=PoolShotReplayInput.read(legacy.freeze(180,"1.4.16",1,"old-test")).second
        assertFalse(old.soloFormula)
        assertEquals(legacy.predict(),old.predict())
    }
}
