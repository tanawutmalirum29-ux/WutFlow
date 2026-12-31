package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Controlled layouts check the solver and release gates. They are never
 * evidence for a measured game coefficient. */
class PoolCombinationTest {
    private val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
        V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
    private val k=PoolCourse.baseline.k
    private val ratio=PoolPhysics.RAIL_TANGENT/PoolPhysics.RAIL_NORMAL
    private fun balls(vararg points:V)=points.mapIndexed { id,p -> Ball(id,p,.03) }
    private fun table(bodies:List<Ball>,angle:Double)=Detection(Bounds(122,136,902,526),holes,
        bodies.map { Reading(if (it.id==0) 0 else null,it.p,it.radius,.96) },
        Indicators(angle,angle,spin=V.ZERO,meter=Bounds(39,195,43,474),pull=.0),positionsOnly=true)

    @Test fun kickLocksOnTheCorrectRailAndRechecksTheFirstBallAtRelease() {
        val bodies=balls(V(.55,.85),V(.75,.25),V(.5,.65),V(.4,.35))
        val d=table(bodies,0.0)
        val solver=PoolShotOptimizer(d,LabSettings(cap=90,depth=1,fixed=true),
            PoolCourse.baseline,PullHistory(),PoolExpertModel(),PoolExperiment(),highlighted=listOf(d.balls[1]))
        repeat(40) { solver.step() }
        assertTrue(solver.done)
        val choice=requireNotNull(solver.winner)
        val r=choice.route
        assertEquals(2,r.kick)
        assertEquals(1,r.ball)
        assertTrue(choice.stablePots>=2)
        val aligned=table(bodies,r.angle)
        val aimed=PoolAutoAim()
        repeat(3) { assertEquals(AimStep.Wait,aimed.read(aligned,r.angle,1,r.kick)) }
        assertEquals(AimStep.Locked,aimed.read(aligned,r.angle,1,r.kick))
        val trace=requireNotNull(solver.freeze(aligned,choice))
        assertTrue(solver.safe(trace,choice))
        assertFalse(solver.safe(trace,choice.copy(route=r.copy(kick=3))))
        assertEquals(AimStep.Abort,aimed.read(aligned,r.angle,1,3))
        val blocker=bodies.first().p+V.direction(r.angle)*.4
        val blocked=table(bodies+Ball(5,blocker,.03),r.angle)
        assertEquals(AimStep.Abort,aimed.read(blocked,r.angle,1,r.kick))
        assertNull(solver.freeze(blocked,choice))
        val red=aligned.copy(ui=aligned.ui.copy(prohibited=blocker))
        assertNull(solver.freeze(red,choice))
        assertEquals(AimStep.Wait,aimed.read(red,r.angle,1,r.kick))
    }

    @Test fun nominateReceiverOrDeflectedFirstBallOnMixedRoutes() {
        fun verify(b:List<Ball>,kind:String,pocket:Int,finish:Int) {
            val routes=PoolCombinations(b,holes,ratio).routes(b.drop(1)) { true }
            val candidates=routes.filter { it.kind==kind && it.pocket==pocket && it.finisher==finish }
            assertTrue(kind,candidates.any { r ->
                val runs=listOf(.0,-.2,.2).map { delta ->
                    PoolPhysics.play(b,Shot(r.angle+delta,.90),k,holes=holes,recordPath=false)
                }
                runs.all { PoolUncertainty.safe(it,r,LabGroup.SOLID) } &&
                    PoolUncertainty.pot(runs.first(),r) && runs.count { PoolUncertainty.pot(it,r) }>=2 &&
                    !PoolUncertainty.pot(runs.first(),r.copy(pocket=(pocket+1)%6))
            })
        }
        val pair=balls(V(1.1,.35),V(.2,.9),V(.7,.55))
        verify(pair,"combo",3,1)
        verify(pair,"relay+carom",3,2)
        verify(balls(V(.65,.4),V(1.1,.5),V(1.1,.4)),"kick+combo",1,2)
        verify(balls(V(.55,.5),V(.25,.2),V(.1,.9)),"kick+relay+carom",3,1)
    }

    @Test fun firstHitRestrictionNeverTurnsAnOpponentPotIntoAFoul() {
        val r=LabRoute(1,4,90.0,.0,.8,.5,false,second=9)
        val first=Event(80,Impact.BALL,0,1,V.ZERO,V.ZERO,V.ZERO)
        val transfer=first.copy(ms=150,id=9,other=1)
        val down=first.copy(ms=210,kind=Impact.POCKET,id=9,other=4)
        val shot=Trace(emptyList(),listOf(first,transfer,down),emptyList(),setOf(9),300,true)
        assertTrue(PoolUncertainty.safe(shot,r,LabGroup.SOLID))
        assertTrue(PoolUncertainty.pot(shot,r))
        assertTrue(PoolUncertainty.safe(shot,r,LabGroup.OPEN,setOf(9)))
        assertFalse(PoolUncertainty.safe(shot,r,LabGroup.OPEN,setOf(1)))
        val wrong=shot.copy(events=listOf(first.copy(other=9),transfer,down))
        assertFalse(PoolUncertainty.safe(wrong,r.copy(ball=9,second=1),LabGroup.SOLID))
        assertFalse(PoolUncertainty.safe(shot.copy(potted=setOf(9,0)),r,LabGroup.SOLID))
        assertFalse(PoolUncertainty.safe(shot.copy(potted=setOf(9,8)),r,LabGroup.SOLID))
        // Slot 8 is anonymous. Only a visually identified black is protected.
        assertTrue(PoolUncertainty.safe(shot.copy(potted=setOf(9,8)),r,LabGroup.OPEN,setOf(8,9),setOf(4)))
        assertFalse(PoolUncertainty.safe(shot.copy(potted=setOf(9,4)),r,LabGroup.OPEN,setOf(8,9),setOf(4)))
        val both=shot.copy(events=shot.events+down.copy(ms=240,id=1,other=2),potted=setOf(1,9))
        assertTrue(PoolUncertainty.pot(both,r.copy(pocket=2,second=null)))
        assertTrue(PoolUncertainty.safe(both,r.copy(pocket=2,second=null),LabGroup.SOLID))
    }

    @Test fun followAndDrawSurviveAShortFullHitAndSideSpinChangesTheRebound() {
        for (hz in listOf(240,360,1200)) {
            val b=balls(V(.62,.76),V(.62,.54))
            fun travel(y:Double):Double {
                val t=PoolPhysics.play(b,Shot(270.0,.90,V(0.0,y)),k,hz,holes)
                val hit=t.events.first()
                assertEquals(Impact.BALL,hit.kind)
                return t.path.first { it.id==0 && it.ms>=hit.ms+130 }.p.y
            }
            val elastic=PoolPhysics.play(b,Shot(270.0,.90,V(.0,-.55)),k.copy(restitution=1.0),hz,holes)
            val hit=elastic.events.first()
            assertTrue(elastic.path.first { it.id==0 && it.ms>=hit.ms+130 }.v.y>.1)
            val middle=travel(.0)
            assertTrue(travel(-.55)>middle+.02)
            assertTrue(travel(.55)<middle-.02)
            fun bounce(x:Double):Event {
                val t=PoolPhysics.play(b.take(1),Shot(270.0,.75,V(x,.0)),k,hz,holes)
                return t.events.first().also { hit ->
                    assertEquals(Impact.CUSHION,hit.kind)
                    assertEquals(.62,hit.contact.x,1e-6)
                    assertTrue(hit.outgoing.length()<=hit.incoming.length())
                }
            }
            val left=bounce(-.35)
            val right=bounce(.35)
            assertTrue(right.outgoing.x>0 && left.outgoing.x<0)
            assertEquals(-left.outgoing.x,right.outgoing.x,1e-7)
        }
    }

    @Test fun cueLearningSeparatesSpinAndRouteAndUsesOnlyContinuousMeasuredShots() {
        val m=PoolExperiment()
        val r=LabRoute(1,4,90.0,.0,.8,.5,false)
        val spins=listOf(V.ZERO,V(.25,.0),V(-.25,.0),V(.0,.25),V(.0,-.25),V(.0,-.55))
        val types=listOf(r,r.copy(bank=true),r.copy(kick=1),r.copy(second=9))
        val keys=types.flatMap { route -> spins.map { m.key(route,70,it) } }
        assertEquals(24,keys.distinct().size)
        val c=LabChoice(r,70,spins[1],.0,keys[1],false)
        val record=JSONObject().put("source","observation")
            .put("power_action",JSONObject().put("status","MEASURED").put("measured_pct",70).put("target_pct",70))
            .put("observations",JSONObject().put("spin",c.spin.vector()).put("aim_deg",90))
            .put("stroke",JSONObject().put("cue_continuous",true).put("samples",5))
            .put("actual_results",JSONObject().put("balls",JSONArray().put(JSONArray(listOf(0,.6,.5,.03,.9)))))
        repeat(3) { assertTrue(m.observeCue(c,V(.6,.5),record)) }
        assertTrue(m.cuePenalty(c.key)>0)
        assertEquals(.0,m.cuePenalty(keys[2]),.0)
        assertEquals(0,m.trials)
        assertTrue(m.curve.anchors().isEmpty())
        assertFalse(m.observeCue(c.copy(spin=V.ZERO),V.ZERO,record))
        record.getJSONObject("stroke").put("cue_continuous",false)
        assertFalse(m.observeCue(c,V.ZERO,record))
        record.getJSONObject("stroke").put("cue_continuous",true)
        record.getJSONObject("actual_results").put("balls",JSONArray())
        assertFalse(m.observeCue(c,V.ZERO,record))
        assertTrue(abs(PoolExperiment(m.state).cuePenalty(c.key)-m.cuePenalty(c.key))<1e-9)
    }
}
