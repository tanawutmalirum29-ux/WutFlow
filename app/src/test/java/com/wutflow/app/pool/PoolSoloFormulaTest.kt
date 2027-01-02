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
        val v=9.08*.10.pow(1.65)/1.27
        val a=.20*9.81/1.27
        val t=minOf(.25,v/a)
        val after=max(0.0,v-a*t)
        val distance=v*t-.5*a*t*t+after*after/(2*.0115*9.81/1.27)
        assertTrue(trace.stopped)
        assertEquals(.1+distance,trace.end.single().p.x,1e-8)
        assertEquals(.5,trace.end.single().p.y,1e-8)
        assertTrue(trace.events.isEmpty())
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
    @Test fun replayKeepsOldAndNewPhysicsSeparate() {
        val b=Ball(0,V(.1,.5),.0295)
        val reading=Reading(0,b.p,b.radius,.95)
        val raw=PoolShotReplayInput(Bounds(122,136,901,525),listOf(reading),listOf(b),holes,
            Shot(0.0,.10),.1,.10,null,null,"assumed_center",false,model,true)
        val restored=PoolShotReplayInput.read(raw.freeze(182,"1.4.18",1,"solo-test")).second
        assertTrue(restored.soloFormula)
        assertEquals(raw.predict(),restored.predict())
        val legacy=PoolShotReplayInput(Bounds(122,136,901,525),listOf(reading),listOf(b),holes,
            Shot(0.0,.10),.1,.10,null,null,"assumed_center",false,model)
        val old=PoolShotReplayInput.read(legacy.freeze(180,"1.4.16",1,"old-test")).second
        assertFalse(old.soloFormula)
        assertEquals(legacy.predict(),old.predict())
    }
}
