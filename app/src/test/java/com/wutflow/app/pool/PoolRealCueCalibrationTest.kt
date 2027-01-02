package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Numeric positions measured from two real offline-table recordings.
 * The first straight segment fixed the low-power release anchor; neither
 * stop was used to select it. These are physical replay tests, not vision labels. */
class PoolRealCueCalibrationTest {
    private val k=Coefficients(2.24,.64,.82,.95,.12001)
    private val holes=listOf(V(-.02026,-.01378),V(.99872,-.04627),V(2.01972,-.01327),
        V(-.02008,1.02171),V(.9994,1.03775),V(2.00770,1.02314))
    private fun stop(start:V,angle:Double,speed:Double,hs:List<V>)=
        PoolPhysics.play(listOf(Ball(0,start,.0295)),Shot(angle,.25),k,holes=hs,releaseSpeed=speed)

    @Test fun softReleasePriorIsMonotoneAndKeepsOtherPowerAnchors() {
        assertEquals(.5624,PoolReleaseCurve.nominal(.20),1e-10)
        assertEquals(.77,PoolReleaseCurve.nominal(.25),1e-10)
        assertEquals(.849,PoolReleaseCurve.nominal(.30),1e-10)
        assertEquals(1.498,PoolReleaseCurve.nominal(.50),1e-10)
        assertEquals(2.70,PoolReleaseCurve.nominal(.75),1e-10)
        assertEquals(5.26,PoolReleaseCurve.nominal(1.0),1e-10)
        val p=(100..1000).map { PoolReleaseCurve.nominal(it/1000.0) }
        assertTrue(p.zipWithNext().all { it.second>it.first })
    }

    @Test fun twoRealSoftStopsImproveWithoutUsingObservedStopsAsInput() {
        // Shot 1: centre to right and bottom, then Shot 2: independently
        // captured from the opposite side of the table.
        val starts=listOf(V(1.00128,.49871),V(.17716,.41388))
        val angles=listOf(22.63615377167713,22.467465394460078)
        val observed=listOf(V(1.81258,.94344),V(1.81772,.91517))
        for(i in starts.indices) {
            val old=stop(starts[i],angles[i],.71,holes)
            val new=stop(starts[i],angles[i],PoolReleaseCurve.nominal(.25),holes)
            assertTrue(new.stopped && new.potted.isEmpty())
            assertEquals(if(i==0)listOf(1,3) else listOf(3),new.events.filter{it.kind==Impact.CUSHION}.map{it.other})
            val oldError=(old.end.single().p-observed[i]).length()
            val newError=(new.end.single().p-observed[i]).length()
            assertTrue("shot $i: $oldError -> $newError",newError < .025 && newError < oldError*.35)
        }
    }

    @Test fun settledShortRailPreservesObservedSecondRailSpeedAndReducesStopError() {
        val start=V(1.00128,.49871)
        val target=V(1.13478,.37789)
        val shot=Shot(22.636856172469777,.68817/GaugeSample.ACTIVE_FRACTION)
        val launch=MeasuredLaunch(2.51944,8)
        for (mirror in listOf(false,true)) {
            fun point(v:V)=if(mirror)V(2-v.x,v.y) else v
            val tr=PoolPhysics.play(listOf(Ball(0,point(start),.0295)),
                shot.copy(angle=if(mirror)180-shot.angle else shot.angle),k,holes=holes.map(::point),launch=launch)
            val rails=tr.events.filter { it.kind==Impact.CUSHION }
            assertTrue(tr.stopped && tr.potted.isEmpty())
            assertEquals(listOf(if(mirror)0 else 1,3,if(mirror)1 else 0,2),rails.map{it.other})
            assertEquals(1.12,abs(rails[1].outgoing.x),.15)
            assertTrue((tr.end.single().p-point(target)).length()<.30)
            assertTrue(rails.all{it.outgoing.length()<=it.incoming.length()+1e-7})
        }
    }

    /** A later actual 31.498-second practice recording, app 1.4.13.
     * Both shots used a single white ball. Recorded endpoints are
     * used only here, never as inputs to the forecast. */
    @Test fun actualStraight25AndSquare50HistoryForecastsImprove() {
        val latestHoles=holes.toMutableList().also{it[0]=V(-.00758,-.03188)}
        fun play(start:V,power:Double,angle:Double,speed:Double)=PoolPhysics.play(
            listOf(Ball(0,start,.0295)),Shot(angle,power),k,holes=latestHoles,
            launch=MeasuredLaunch(speed,13))
        val end25=V(1.8819,.49871)
        val start25=V(.0308,.49357)
        val a25=.13597716614202682
        val historical25=play(start25,.22581/GaugeSample.ACTIVE_FRACTION,a25,.51609)
        val optical25=play(start25,.2482687,a25,.51609)
        val old25=(V(1.45174,.49695)-end25).length()
        assertTrue(historical25.stopped && historical25.events.isEmpty())
        assertTrue((historical25.end.single().p-end25).length()<old25*.60)
        assertTrue(optical25.stopped && optical25.events.isEmpty())
        assertTrue((optical25.end.single().p-end25).length()<old25*.30)
        // 50% was a long first short-rail return. Its independently
        // measured rolling speed at x=.87034H was .29407H/s, implying
        // sqrt(v²+2*a*d) ~= .524H/s at the rail. No stop in this input.
        val end50=V(.35944,.50129)
        val start50=V(.0308,.50129)
        val tr=play(start50,.45878/GaugeSample.ACTIVE_FRACTION,.08835402800525571,1.27427)
        val old50=(V(.85270,.50769)-end50).length()
        val bank=tr.events.single{it.kind==Impact.CUSHION}
        assertEquals(1,bank.other)
        assertEquals(.524,bank.outgoing.length(),.025)
        assertTrue(tr.stopped && tr.potted.isEmpty())
        assertTrue((tr.end.single().p-end50).length()<old50*.20)
        assertTrue(bank.outgoing.length()<=bank.incoming.length())
    }
}
