package com.wutflow.app.pool

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

/** WP 1.4.0. Freeze the pre-release inputs. The observed directions,
 * pot results and cue stops are used only to score the simulation. */
class PoolKickForecastTest {
    private val model=Model("1.0.2",Coefficients(2.24,.64,.82,.95,.12001))
    private val holes=listOf(V(-.02026,-.01378),V(.99872,-.04627),V(2.01972,-.01327),
        V(-.02008,1.02171),V(.9994,1.03775),V(2.0077,1.01542))
    private val middle=MeasuredLaunch(1.6546,4)
    private val drive=MeasuredLaunch(4.76669,24)
    private data class Run(val cue:V,val obj:V,val angle:Double,val pull:Double,val launch:MeasuredLaunch,
        val exit:Double,val stop:V,val tolerance:Double,val rails:List<Int>,val pot:Int?=null,val hits:Int=1)
    private val shots=listOf(
        Run(V(1.67138,.65810),V(1.28626,.46787),255.94536,.56989,middle,
            164.6,V(1.36842,.76350),.09,listOf(2,3)),
        Run(V(1.36842,.76350),V(.71630,.62982),185.19715,.94265,drive,
            54.2,V(1.10142,.14139),.10,listOf(0,2,1,3,0,2),pot=4),
        Run(V(1.10142,.13882),V(.49294,.15938),205.38495,.94265,drive,
            187.0,V(.26958,.19537),.28,listOf(2,3,2,0),hits=2),
        Run(V(.18486,.90488),V(.21566,.73265),203.55810,.62007,middle,
            318.7,V(1.61746,.87404),.18,listOf(0,3))
    )
    private fun Run.shot()=Shot(angle,(pull/GaugeSample.ACTIVE_FRACTION).coerceAtMost(1.0))

    @Test fun kickExitAndCueReturnSurviveMirroringOrderAndStepSize() {
        for (s in shots) for (mirror in listOf(false,true)) for (hz in listOf(360,720,1200)) {
            fun point(p:V)=if (mirror) V(2-p.x,p.y) else p
            fun angle(a:Double)=if (mirror) 180-a else a
            val balls=listOf(Ball(0,point(s.cue),.0295),Ball(1,point(s.obj),.0295))
            val input=if (mirror) balls.reversed() else balls
            val shot=s.shot().copy(angle=angle(s.angle))
            val trace=PoolPhysics.play(input,shot,model.k,hz,holes.map(::point),launch=s.launch)
            val message="angle=${s.angle}, hz=$hz, mirror=$mirror"
            assertTrue(message,trace.stopped)
            assertEquals(message,Impact.CUSHION,trace.events.first().kind)
            assertEquals(message,Impact.BALL,trace.events[1].kind)
            assertEquals(message,s.hits,trace.events.count { it.kind==Impact.BALL })
            val rails=trace.events.filter { it.id==0 && it.kind==Impact.CUSHION }
            assertEquals(message,s.rails.map { if (mirror && it<2) it xor 1 else it },rails.map { it.other })
            assertTrue(message,rails.all { it.outgoing.length()<=it.incoming.length()+1e-7 })
            val departure=trace.path.first { it.id==1 && it.v.length()>.001 }.v
            assertTrue(message,abs(PoolAutoAim.error(angle(s.exit),departure.degrees()))<5)
            val stop=trace.end.single { it.id==0 }.p
            assertTrue("$message stop=$stop",(stop-point(s.stop)).length()<s.tolerance)
            assertEquals(message,if (s.pot==null) emptySet<Int>() else setOf(1),trace.potted)
            assertEquals(message,s.pot,trace.events.firstOrNull { it.kind==Impact.POCKET }?.other)
        }
    }

    @Test fun forecastPreviewAndPathFreeSearchShareTheMeasuredKick() {
        for (s in shots) {
            val d=Detection(Bounds(122,136,901,525),holes,
                listOf(Reading(null,s.obj,.0295,.35),Reading(0,s.cue,.0295,.98)),
                Indicators(aimAngle=s.angle,pull=s.pull),positionsOnly=true)
            val launch=PoolPreviewPhysics.Launch(s.launch.speed,null)
            val shot=s.shot()
            val view=PoolPreviewPhysics.play(d.positionBodies(),shot,model,holes,null,launch,fixedStep=true)
            val search=PoolPreviewPhysics.play(d.positionBodies(),shot,model,holes,null,launch,
                recordPath=false,rejectEvent={_,_->false})
            val forecast=requireNotNull(PoolForecast.make(d,model,s.launch))
            val ends=forecast.json(120).getJSONArray("end")
            assertEquals(1,ends.length()) // anonymous object remains anonymous
            val cue=ends.getJSONArray(0)
            val point=V(cue.getDouble(1)*2,cue.getDouble(2))
            assertTrue((point-view.end.single { it.id==0 }.p).length()<.00002)
            assertTrue((point-search.end.single { it.id==0 }.p).length()<.00002)
            assertEquals(view.potted,search.potted)
            assertEquals(view.events.map { it.kind },search.events.map { it.kind })
        }
    }

    @Test fun highPowerKickCanScratchWithoutAConfirmedLocalLaunch() {
        val balls=listOf(Ball(0,V(.26958,.19537),.0295),Ball(1,V(.82156,.51671),.0295))
        val shot=Shot(163.3914,.85)
        val launch=PoolPreviewPhysics.launch(requireNotNull(PoolMouths.read(holes)),shot,model,PullHistory(),85)
        assertNull(launch.speed)
        val trace=PoolPreviewPhysics.play(balls,shot,model,holes,null,launch,fixedStep=true)
        assertEquals(setOf(0),trace.potted)
        assertEquals(2,trace.events.first { it.kind==Impact.POCKET }.other)
        assertTrue(1 !in trace.potted)
    }

    @Test fun earlyDiagonalCutReturnsBothBallsToTheCloth() {
        // A disconnected cue trace cannot be used to score the stop. The
        // initial object heading and the missed middle pocket are visible.
        val balls=listOf(Ball(0,V(.19768,.38303),.0295),Ball(1,V(.95764,.43702),.0295))
        for (hz in listOf(360,720,1200)) {
            val shot=Shot(316.87969,.89247/GaugeSample.ACTIVE_FRACTION)
            val trace=PoolPhysics.play(balls,shot,model.k,hz,holes,drive)
            assertTrue(trace.stopped && trace.potted.isEmpty())
            assertEquals(Impact.BALL,trace.events[1].kind)
            assertEquals(92.1,trace.path.first { it.id==1 && it.v.length()>.001 }.v.degrees(),5.0)
            assertEquals(listOf(2,1,3,0),trace.events.filter { it.id==0 && it.kind==Impact.CUSHION }
                .take(4).map { it.other })
        }
    }
}
