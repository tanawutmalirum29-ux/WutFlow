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

    @Test fun anEarlySlideFitCannotStopACentreBankShortOfTheFirstRail() {
        val read=MeasuredLaunch(1.6546,4,1.18981)
        val model=Model("wp",k)
        val d=Detection(Bounds(0,0,780,390),holes,listOf(
            Reading(0,V(1.209,.864),.0295,.98),Reading(null,V(.116,.103),.0295,.35),
            Reading(null,V(.693,.486),.0295,.35)),Indicators(aimAngle=225.34,pull=.56631))
        fun predict(frame:Detection,launch:MeasuredLaunch=read,spin:V?=null)=
            requireNotNull(PoolForecast.make(frame,model,launch,selectedSpin=spin)).json(120)
        val prediction=predict(d)
        assertFalse(prediction.has("drag"))
        assertEquals(read.speed,prediction.getDouble("speed"),1e-6)
        assertEquals(2,prediction.getJSONArray("first_rail").getJSONArray(0).getInt(1))
        assertTrue(predict(d,spin=V(.1,.0)).has("drag"))
        assertTrue(predict(d.copy(pockets=PoolPhysics.pockets)).has("drag"))
        assertTrue(predict(d,read.copy(drag=.095)).has("drag"))
        assertEquals(1.18981,requireNotNull(read.drag),1e-8)
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val start=listOf(Ball(0,point(1.209,.864),.0295),Ball(1,point(.116,.103),.0295),
                Ball(2,point(.693,.486),.0295))
            val shot=Shot(if (mirror) 314.66 else 225.34,.60)
            val run=PoolPhysics.play(start,shot,k,hz,holes,previewSpeed=read.speed)
            assertTrue(run.stopped)
            assertTrue(run.events.all { it.kind==Impact.CUSHION && it.id==0 })
            assertEquals(listOf(2,if (mirror) 1 else 0,3),run.events.map { it.other })
            assertEquals(start.drop(1),run.end.drop(1))
            assertTrue((run.end.first().p-point(1.08,.676)).length()<.15)
        }
    }

    @Test fun lateSoftIntervalsDoNotApplyRollingDragFromTheTip() {
        val d=Detection(Bounds(0,0,780,390),holes,listOf(Reading(0,V(.12,.48),radius,.98)),
            Indicators(aimAngle=0.0,pull=.23656))
        val model=Model("wp",k)
        fun predict(frame:Detection,read:MeasuredLaunch,spin:V?=null)=
            requireNotNull(PoolForecast.make(frame,model,read,selectedSpin=spin)).json(100)
        val read=MeasuredLaunch(.39767,7,.10758)
        for ((pull,interval,distance) in listOf(Triple(.13978,MeasuredLaunch(.19067,3,.07760),.53),
            Triple(.23656,read,1.58))) {
            val frame=d.copy(ui=d.ui.copy(pull=pull))
            val prediction=predict(frame,interval)
            assertFalse(prediction.has("drag"))
            assertEquals(interval.speed,prediction.getDouble("speed"),1e-6)
            val stop=prediction.getJSONArray("end").getJSONArray(0).getDouble(1)*2
            assertEquals(distance,stop-.12,.025)
            val preview=PoolPhysics.play(frame.known,Shot(0.0,pull/GaugeSample.ACTIVE_FRACTION),k,
                holes=holes,previewSpeed=interval.speed)
            assertEquals(preview.end.single().p.x,stop,.00002)
        }
        assertEquals(.10758,requireNotNull(read.drag),1e-8)
        assertTrue(predict(d,read,V(.1,0.0)).has("drag"))
        assertTrue(predict(d.copy(ui=d.ui.copy(spin=V(.0,.2))),read).has("drag"))
        assertTrue(predict(d.copy(pockets=PoolPhysics.pockets),read).has("drag"))
        assertTrue(predict(d.copy(ui=d.ui.copy(pull=.46)),read).has("drag"))
        assertTrue(predict(d,read.copy(drag=.55)).has("drag"))
    }

    @Test fun calibratedSoftCentreRunsEndBeforeTheFarRail() {
        val ball=Ball(0,V(.12,.48),radius)
        // Measured distances in cloth heights, independent of screen size.
        val runs=listOf(Triple(.10,.26216,.23),Triple(.15,.36564,.53),
            Triple(.20,.48752,.99),Triple(.25,.60940,1.56))
        for ((power,speed,distance) in runs) {
            val shot=Shot(0.0,power)
            val trace=PoolPhysics.play(listOf(ball),shot,k,holes=holes,previewSpeed=speed)
            assertTrue(trace.stopped && trace.events.isEmpty())
            assertEquals(distance,trace.end.single().p.x-ball.p.x,.025)
            assertEquals(trace,PoolPhysics.play(listOf(ball),shot,k,holes=holes,launch=MeasuredLaunch(speed,3)))
        }
        val shot=Shot(0.0,.15)
        fun initial(s:Shot,l:MeasuredLaunch?,pockets:List<V> = holes)=
            PoolPhysics.play(listOf(ball),s,k,holes=pockets,launch=l).path.first().v.x
        val read=MeasuredLaunch(.36564,3)
        assertEquals(k.speed*shot.power,initial(shot,null),1e-8)
        assertEquals(read.speed,initial(shot.copy(spin=V(.1,.0)),read),1e-8)
        assertEquals(read.speed,initial(shot,read.copy(drag=.55)),1e-8)
        assertEquals(read.speed,initial(shot,read,PoolPhysics.pockets),1e-8)
    }

    @Test fun halfGaugeLateIntervalNeedsRoomToRollBeforeTheBank() {
        val shot=Shot(332.285,.487)
        val cue=Ball(0,V(.90886,.37018),.0295)
        val late=MeasuredLaunch(1.21788,5)
        for (hz in listOf(240,360,1200)) {
            val run=PoolPhysics.play(listOf(cue),shot,k,hz,holes,late)
            assertEquals(listOf(2,1),run.events.map { it.other })
            assertTrue((run.end.single().p-V(.947,.740)).length()<.06)
            assertEquals(run,PoolPhysics.play(listOf(cue),shot,k,hz,holes,previewSpeed=late.speed))
            val close=listOf(cue.copy(p=V(.91,.06)))
            val early=PoolPhysics.play(close,shot,k,hz,holes,late)
            assertEquals(PoolPhysics.play(close,shot.copy(power=.46),k,hz,holes,late),early)
        }
    }

    @Test fun fastAdjacentBanksReachTheObjectBeyondTheSecondRail() {
        val model=Coefficients(2.24,.64,.82,.95,.12)
        for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val balls=listOf(Ball(1,point(.55198,.08997),.0295),Ball(0,point(1.00128,.49871),.0295))
            val shot=Shot(if (mirror) 41.772 else 138.228,.734)
            val run=PoolPhysics.play(balls,shot,model,holes=holes,launch=MeasuredLaunch(2.58628,4))
            assertEquals(listOf(3,if (mirror) 1 else 0),run.events.take(2).map { it.other })
            assertEquals(Impact.BALL,run.events[2].kind)
            assertTrue(run.stopped && run.potted.isEmpty())
            assertTrue((run.end.single { it.id==0 }.p-point(.544,.067)).length()<.20)
        }
    }

    @Test fun fullGaugeRollingReturnAfterOppositeCushionsStaysOnTheCloth() {
        for (mirror in listOf(false,true)) {
            fun position(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val cue=Ball(0,position(1.57124,.75321),.0295)
            val shot=Shot(if (mirror) 357.6 else 182.4,1.0)
            val read=MeasuredLaunch(4.63393,10)
            val run=PoolPhysics.play(listOf(cue),shot,k,holes=holes,launch=read)
            assertEquals(if (mirror) listOf(1,0,1) else listOf(0,1,0),run.events.take(3).map { it.other })
            assertTrue(run.stopped && run.potted.isEmpty())
            assertTrue((run.end.single().p-position(1.8665,.12)).length()<.10)
            assertEquals(run,PoolPhysics.play(listOf(cue),shot,k,holes=holes,previewSpeed=read.speed))
        }
    }

    @Test fun fullGaugeGlancingReturnCanScratchInTheOppositeCorner() {
        for (mirror in listOf(false,true)) {
            val cue=Ball(0,V(if (mirror) .1181 else 1.8819,.49871),.0295)
            val shot=Shot(if (mirror) 340.7 else 199.3,1.0)
            val run=PoolPhysics.play(listOf(cue),shot,k,holes=holes,launch=MeasuredLaunch(4.60823,10))
            assertEquals(listOf(Impact.CUSHION,Impact.CUSHION,Impact.POCKET),run.events.map { it.kind })
            assertEquals(if (mirror) 3 else 5,run.events.last().other)
            assertEquals(setOf(0),run.potted)
        }
    }

    @Test fun firstObjectKeepsLaunchSlideAcrossTheTable() {
        val balls=listOf(Ball(0,V(1.87164,.34447),.0295),Ball(1,V(.94224,.47558),.0295))
        val guide=FirstWhiteContact(1,V(1.00512,.47872),null,V(-.99857,-.05354))
        val model=Coefficients(2.24,.64,.82,.95,.12)
        val shot=Shot(171.19318,1.0)
        fun run(input:List<Ball>)=PoolPhysics.play(input,shot,model,holes=holes,
            launch=MeasuredLaunch(4.60823,10),white=guide)
        for (trace in listOf(run(balls),run(balls.reversed()))) {
            val banks=trace.events.filter { it.kind==Impact.CUSHION && it.id==1 }
            assertTrue(trace.stopped && trace.potted.isEmpty())
            assertEquals(listOf(0,1,0,2,1),banks.map { it.other })
            assertTrue((trace.end.single { it.id==1 }.p-V(1.90,.16)).length()<.20)
        }
    }

    @Test fun shallowFullGaugeBankClearsTheCornerOnTheReturn() {
        for (mirror in listOf(false,true)) {
            val cue=Ball(0,V(if (mirror) 1.2914 else .7086,.15424),.0295)
            val shot=Shot(if (mirror) 210.297 else 329.703,1.0)
            val run=PoolPhysics.play(listOf(cue),shot,k,holes=holes,launch=MeasuredLaunch(4.67907,5))
            assertEquals(listOf(2,if (mirror) 0 else 1,3,if (mirror) 1 else 0),run.events.take(4).map { it.other })
            assertTrue(run.stopped && run.potted.isEmpty())
            assertTrue(run.events.all { it.outgoing.length()<=it.incoming.length() })
            assertTrue(run.events[1].contact.y in .55.. .64)
        }
    }

    @Test fun directReturnAndShortAdjacentBanksPreserveTheExitOnBothSides() {
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            fun run(x:Double,y:Double,angle:Double,power:Double,speed:Double):Trace {
                val ball=Ball(0,point(x,y),.0295)
                val shot=Shot(if (mirror) 180-angle else angle,power)
                return PoolPhysics.play(listOf(ball),shot,k,hz,holes,MeasuredLaunch(speed,5))
            }
            val side=if (mirror) 1 else 0
            val direct=run(.529,.506,180.0,.30,.73128)
            assertEquals(listOf(side),direct.events.map { it.other })
            assertEquals(point(.442,.506).x,direct.end.single().p.x,.035)
            val adjacent=run(.251,.111,118.78,.50,1.3108)
            assertTrue(adjacent.stopped && adjacent.potted.isEmpty())
            assertEquals(listOf(side,3,2),adjacent.events.map { it.other })
            assertTrue((adjacent.end.single().p-point(.76,.057)).length()<.045)
            for (hit in adjacent.events) assertTrue(hit.outgoing.length()<=hit.incoming.length())
        }
    }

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
