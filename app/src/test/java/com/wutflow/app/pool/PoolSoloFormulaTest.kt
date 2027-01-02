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
    @Test fun outsideMidCurveUnchangedAndContinuous() {
        for(p in listOf(.40,1.0)) {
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

    @Test fun actualMidPowerCueOnlyReplays() {
        // Clip 111.803s on 1.4.19: fit shots 1,3,4,5; shot 2 excluded
        // by the parameter search. Coordinates H; optical rail extrema.
        val actualHoles=listOf(V(-0.02026,-0.01378),V(0.99872,-0.04627),V(2.0154,-0.00771),V(-0.02008,1.02171),V(0.9994,1.03775),V(2.0077,1.02314))
        val rows=listOf(doubleArrayOf(1.24776,0.50643,315.12150560043364,0.5014521,1.03722,0.7892),doubleArrayOf(0.99872,0.49871,315.2552276518244,0.5014521,1.12966,0.79692),doubleArrayOf(0.0308,0.50129,359.9971032136708,0.5014521,0.35944,0.48843),doubleArrayOf(0.24646,0.75578,323.89572509270243,0.5014521,0.97304,0.8946),doubleArrayOf(0.49808,0.24679,318.8793133757222,0.5014521,1.1425,0.52699))
        val expectedRails=listOf(listOf(2,1,3),listOf(2,1,3),listOf(1),listOf(2,1,3),listOf(2,1,3))
        val errors=rows.mapIndexed { i,r ->
            val t=requireNotNull(PoolSoloFormula.playOrNull(listOf(Ball(0,V(r[0],r[1]),.0295)),Shot(r[2],.5),model,actualHoles))
            assertTrue(t.potted.isEmpty())
            assertEquals(expectedRails[i],t.events.map { it.other })
            assertTrue(t.stopped)
            val e=t.end.single().p
            hypot((e.x-r[4])*389.5,(e.y-r[5])*389)
        }
        assertTrue("mean error "+errors.average(),errors.average()<25)
        assertTrue("held-out shot "+errors[1],errors[1]<40)
    }

    @Test fun actual75PowerCueOnlyReplays() {
        // Same recorded session of 3 complete shots, #2 excluded from final fit objective.
        val actualHoles=listOf(V(-.02026,-.01378),V(.99872,-.04627),V(2.01972,-.01327),
            V(-.02008,1.02171),V(.9994,1.03775),V(2.0077,1.02314))
        val rows=listOf(
            doubleArrayOf(.49294,.50643,327.42101890508974,.42362,.11568),
            doubleArrayOf(.05906,.51414,327.31832955095086,.38510,.11568),
            doubleArrayOf(.49550,.75835,327.44020493773405,.39794,.32905))
        val rails=listOf(listOf(2,1,3,0,2),listOf(2,1,3,0,2),listOf(2,1,3,0))
        val errors=rows.mapIndexed { i,r ->
            val t=requireNotNull(PoolSoloFormula.playOrNull(listOf(Ball(0,V(r[0],r[1]),.0295)),Shot(r[2],.7471889),model,actualHoles))
            assertTrue(t.stopped);assertTrue(t.potted.isEmpty())
            assertEquals(rails[i],t.events.map{it.other})
            val e=t.end.single().p
            hypot((e.x-r[3])*389.5,(e.y-r[4])*389)
        }
        assertTrue("75% error "+errors.average(),errors.average()<12)
        assertTrue("check shot "+errors[1],errors[1]<25)
        // Keep the existing 50% anchor, and preserve the 60% and 100% boundaries.
        val previous60=1.68243911+(9.08*.75.pow(1.65)/1.27-1.68243911)*((.60-.5014521)/(.75-.5014521))
        assertEquals(previous60,PoolSoloFormula.speed(.60),1e-10)
        assertEquals(1.68243911,PoolSoloFormula.speed(.5014521),1e-10)
        assertEquals(9.08/1.27,PoolSoloFormula.speed(1.0),1e-10)
    }

    @Test fun varied75PowerClipImprovesWithoutBreakingEarlierFit() {
        // 22 verified stationary endpoints and optical starts from 1.4.21;
        // ids 26,27,29,30 held out as the 160-degree angle family.
        val realHoles=listOf(V(-0.02026,-0.01378),V(0.99872,-0.04627),V(2.01972,-0.01327),V(-0.02008,1.02171),V(0.9994,1.03775),V(2.0077,1.02314))
        val rows=listOf(
            doubleArrayOf(4.0000000000,1.1888318357,0.3350385604,174.6879051359,1.0115600000,0.8663200000),
            doubleArrayOf(6.0000000000,1.0053915276,0.4852699229,185.2630133117,0.0718800000,0.1748100000),
            doubleArrayOf(7.0000000000,0.3219255456,0.4278663239,15.3388947544,0.7240000000,0.1671000000),
            doubleArrayOf(8.0000000000,0.7183568678,0.1649100257,15.3480194928,0.9961400000,0.1773800000),
            doubleArrayOf(9.0000000000,0.9866495507,0.1823393316,15.4457111212,1.7638000000,0.0359900000),
            doubleArrayOf(10.0000000000,1.7583055199,0.0334961440,15.5328571140,1.4403000000,0.5784100000),
            doubleArrayOf(12.0000000000,0.9969704750,0.4864010283,15.3970963096,1.6944800000,0.0925400000),
            doubleArrayOf(13.0000000000,1.6996148909,0.0898714653,131.4488322628,1.8921600000,0.7660700000),
            doubleArrayOf(14.0000000000,1.9036970475,0.7652699229,131.5335971779,1.4659800000,0.3084800000),
            doubleArrayOf(15.0000000000,1.4726572529,0.3055269923,131.4390428500,1.8998800000,0.5629800000),
            doubleArrayOf(16.0000000000,1.9054428755,0.5606683805,131.3974592546,1.4557200000,0.5269900000),
            doubleArrayOf(17.0000000000,1.4618228498,0.5232904884,131.3675352179,1.3992200000,0.6992300000),
            doubleArrayOf(18.0000000000,1.4064955071,0.6951413882,151.6037753058,1.4916600000,0.8534700000),
            doubleArrayOf(20.0000000000,1.0071373556,0.4962210797,151.9577517619,0.7933200000,0.7609300000),
            doubleArrayOf(21.0000000000,0.8008729140,0.7615424165,151.4142605866,1.6174600000,0.7814900000),
            doubleArrayOf(22.0000000000,1.6233376123,0.7824164524,151.4612350652,1.4839600000,0.7737800000),
            doubleArrayOf(23.0000000000,1.4898587933,0.7740874036,151.5140843969,1.4762600000,0.7892000000),
            doubleArrayOf(24.0000000000,1.4838767651,0.7907712082,151.3479379860,1.4659800000,0.7789200000),
            doubleArrayOf(26.0000000000,1.4875738126,0.7942930591,160.5339311490,0.3568600000,0.3419000000),
            doubleArrayOf(27.0000000000,0.3648780488,0.3368123393,160.4861867901,0.0744600000,0.1131100000),
            doubleArrayOf(29.0000000000,0.6491399230,0.2917480720,160.4233887296,0.1566200000,0.2365000000),
            doubleArrayOf(30.0000000000,0.1632605905,0.2347814910,160.2493155924,0.5340200000,0.4113100000))
        val held=setOf(26,27,29,30)
        var pots=0
        val errors=rows.map { r ->
            val t=requireNotNull(PoolSoloFormula.playOrNull(listOf(Ball(0,V(r[1],r[2]),.0295)),Shot(r[3],.7471889),model,realHoles))
            if (t.potted.isNotEmpty()) pots++
            val e=t.end.single().p
            r[0].toInt() to hypot((e.x-r[4])*389.5,(e.y-r[5])*389)
        }
        assertTrue("all 22 endpoint mean",errors.map{it.second}.average()<110)
        assertTrue("held angular family mean",errors.filter{it.first in held}.map{it.second}.average()<250)
        assertTrue("false pockets (previous 5)",pots<=3)
    }

    @Test fun replayKeepsOldAndNewPhysicsSeparate() {
        val b=Ball(0,V(.1,.5),.0295)
        val reading=Reading(0,b.p,b.radius,.95)
        val raw=PoolShotReplayInput(Bounds(122,136,901,525),listOf(reading),listOf(b),holes,
            Shot(0.0,.10),.1,.10,null,null,"assumed_center",false,model,true)
        val restored=PoolShotReplayInput.read(raw.freeze(187,"1.4.23",1,"solo-test")).second
        assertTrue(restored.soloFormula)
        assertEquals(raw.predict(),restored.predict())
        val legacy=PoolShotReplayInput(Bounds(122,136,901,525),listOf(reading),listOf(b),holes,
            Shot(0.0,.10),.1,.10,null,null,"assumed_center",false,model)
        val old=PoolShotReplayInput.read(legacy.freeze(180,"1.4.16",1,"old-test")).second
        assertFalse(old.soloFormula)
        assertEquals(legacy.predict(),old.predict())
    }
}
