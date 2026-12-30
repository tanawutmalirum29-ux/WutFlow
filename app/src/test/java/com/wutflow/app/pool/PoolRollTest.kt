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
}
