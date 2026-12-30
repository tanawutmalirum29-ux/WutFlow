package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Geometry and continuity checks, never calibration samples. */
class PoolBankTest {
    private val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
        V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
    private val k=Coefficients(cushion=.82)
    private val launch=MeasuredLaunch(1.45,6)
    private val radius=.03

    @Test fun fastObliqueBankSlidesBeforeRollingAndClearsTheNearbyDisk() {
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val start=Ball(0,point(.285,.761),.0295)
            val near=Ball(1,point(1.756,.266),.029)
            val shot=Shot(if (mirror) 221.82 else 318.18,.46)
            val speed=MeasuredLaunch(1.31,3)
            val run=PoolPhysics.play(listOf(start,near),shot,k,hz,holes,speed)
            assertTrue(run.stopped)
            assertEquals(near,run.end.last())
            val hit=run.events.first()
            assertEquals(Impact.CUSHION,hit.kind)
            assertEquals(2,hit.other)
            assertTrue(hit.outgoing.length()<hit.incoming.length())
            val rolled=run.path.first { it.id==0 && it.ms-hit.ms>=220 }
            assertTrue(abs(rolled.v.y/rolled.v.x)<abs(hit.outgoing.y/hit.outgoing.x)*.55)
            assertEquals(if (mirror) 0 else 1,run.events[1].other)
            assertEquals(run,PoolPhysics.play(listOf(start,near),shot,k,hz,holes,previewSpeed=speed.speed))
        }
    }

    @Test fun intervalCorrectionIsMonotoneAndDoesNotAffectSpinOrExplicitDrag() {
        val start=listOf(Ball(0,V(.25,.5),radius))
        fun initial(v:Double,spin:V=V.ZERO,drag:Double?=null)=PoolPhysics.play(start,
            Shot(0.0,.46,spin),k,holes=holes,launch=MeasuredLaunch(v,3,drag)).path.first().v.x
        val curve=(110..145).map { initial(it*.01) }
        assertTrue(curve.zipWithNext().all { (a,b) -> a<b })
        assertTrue(initial(1.31) in 1.46..1.50)
        assertEquals(1.31,initial(1.31,V(.15,.0)),1e-8)
        assertEquals(1.31,initial(1.31,drag=.54),1e-8)
    }

    @Test fun grazingThenAdjacentCushionClearsTheNearMissInEitherDirection() {
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val cue=Ball(0,point(1.62,.83),radius)
            val nearby=Ball(9,point(.25,.59),radius)
            val shot=Shot(if (mirror) 21.7 else 158.3,.5)
            val trace=PoolPhysics.play(listOf(nearby,cue),shot,k,hz,holes,launch)
            assertTrue(trace.stopped)
            assertEquals(listOf(3,if (mirror) 1 else 0),trace.events.map { it.other })
            assertTrue(trace.events.all { it.kind==Impact.CUSHION && it.outgoing.length()<it.incoming.length() })
            assertEquals(nearby,trace.end.first())
            val (first,second)=trace.events
            assertTrue(first.outgoing.x/first.incoming.x in .97..1.0)
            assertTrue(second.outgoing.y/second.incoming.y in .75.. .79)
            assertTrue((trace.end.last().p-point(.98,.46)).length()<.06)
            val preview=PoolPhysics.play(listOf(nearby,cue),shot,k,hz,holes,previewSpeed=launch.speed)
            assertEquals(trace,preview)
        }
    }

    @Test fun cueAtTheSlideTransitionHasNoOneTickJumpAndOppositeBankIsUnchanged() {
        val slide=launch.speed*launch.speed*(12.0/49)/2.1
        for (hz in listOf(240,360,1200)) {
            val traces=listOf(-.003,.003).map { delta ->
                val cue=Ball(0,V(1.45,1-radius-slide+delta),radius)
                PoolPhysics.play(listOf(cue),Shot(90.0,.5),k,hz,holes,launch)
            }
            for (trace in traces) {
                assertEquals(listOf(3,2),trace.events.take(2).map { it.other })
                val (first,second)=trace.events
                assertTrue(-first.outgoing.y/first.incoming.y in .63.. .66)
                assertEquals(-second.incoming.y*.46,second.outgoing.y,1e-8)
                assertTrue(trace.stopped)
            }
            assertTrue(abs(traces.first().events[1].ms-traces.last().events[1].ms)<45)
            assertTrue((traces.first().end.single().p-traces.last().end.single().p).length()<.02)
        }
    }

    @Test fun spinMeasuredDragAndSimulatorRetainTheirOwnRebound() {
        val balls=listOf(Ball(0,V(.55,.7),radius))
        val shot=Shot(90.0,.5)
        val spin=PoolPhysics.play(balls,shot.copy(spin=V(0.0,.3)),k,holes=holes,launch=launch).events.first()
        assertEquals(-spin.incoming.y*.46,spin.outgoing.y,1e-8)
        val measured=PoolPhysics.play(balls,shot,k,holes=holes,launch=launch.copy(drag=.55)).events.first()
        val simulated=PoolPhysics.play(balls,shot,k,launch=launch).events.first()
        for (hit in listOf(measured,simulated)) assertEquals(-hit.incoming.y*k.cushion,hit.outgoing.y,1e-8)
    }
}
