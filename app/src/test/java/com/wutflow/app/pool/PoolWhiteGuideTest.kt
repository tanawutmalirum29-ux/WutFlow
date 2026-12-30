package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class PoolWhiteGuideTest {
    private val table=Bounds(0,0,800,400)
    private val cue=Reading(0,V(.2,.5),.03,.98)
    private val target=Reading(6,V(.8,.53),.03,.98)
    private val ghost=V(.8-sqrt(.06*.06-.03*.03),.5)
    private val cueAxis=V.direction(304.0)
    private val targetAxis=V.direction(34.0)
    private val guide=WhiteContact(1,ghost,cueAxis,targetAxis)
    private fun frame(pull:Double?=null) = Detection(table,PoolPhysics.pockets,listOf(cue,target),
        Indicators(aimAngle=0.0,contact=ghost,pull=pull,guide=guide))

    @Test fun directionContinuesBothObservedBranchesWithNoInventedStop() {
        val d=frame()
        val f=requireNotNull(PoolFocus.direction(d))
        assertEquals(ghost,f.path.last())
        assertEquals(1,f.target)
        val tail=f.cueTail
        assertEquals(ghost,tail.first())
        assertTrue(((tail.last()-tail.first()).unit() dot cueAxis)>.9999)
        val obj=requireNotNull(f.route)
        assertTrue(((obj.points.last()-obj.points.first()).unit() dot targetAxis)>.9999)
        assertFalse(obj.calibrated)
        assertNull(BoardPlan.estimate(d,PoolCourse.baseline))
    }

    @Test fun verifiedFirstContactLocksDirectionsButInsufficientPowerNeverMovesTarget() {
        val b=listOf(Ball(0,cue.center,cue.radius),Ball(6,target.center,target.radius))
        val hint=FirstWhiteContact(6,ghost,cueAxis,targetAxis)
        val slow=PoolPhysics.play(b,Shot(0.0,.1),PoolCourse.baseline.k,white=hint)
        assertEquals(target.center,slow.end.single{it.id==6}.p)
        assertTrue(slow.events.none{it.kind==Impact.BALL})
        val strong=PoolPhysics.play(b,Shot(0.0,1.0),PoolCourse.baseline.k,white=hint)
        val impact=strong.events.first{it.kind==Impact.BALL}
        val exit=strong.path.first{it.id==6 && it.ms==impact.ms && it.v.length()>0}
        val cueExit=strong.path.first{it.id==0 && it.ms==impact.ms && it.v.length()>0}
        assertTrue((exit.v.unit() dot targetAxis)>.9999)
        assertTrue((cueExit.v.unit() dot cueAxis)>.9999)
        val invalid=PoolPhysics.play(b,Shot(0.0,1.0),PoolCourse.baseline.k,white=hint.copy(target=9))
        val bare=PoolPhysics.play(b,Shot(0.0,1.0),PoolCourse.baseline.k)
        assertEquals(bare,invalid)
    }

    @Test fun existingWhiteShaftIsNotPaintedOverInUnpoweredPreview() {
        val d=frame()
        val f=requireNotNull(PoolFocus.direction(d))
        val route=requireNotNull(RouteHistory().update(d,800,400,0L,f,listOf(1,2),false))
        val cyan=mutableListOf<Pair<V,V>>()
        GuideInk.segments(route){a,b,color->if(color==GuideInk.CUE)cyan.add(a to b)}
        assertTrue(cyan.isNotEmpty())
        assertTrue(cyan.all{(it.first-GuideInk.pixel(table,cue.center)).length()>100})
    }

    @Test fun cueOnlyLineRemainsVisibleWithNoTarget() {
        val d=frame().copy(balls=listOf(cue),ui=Indicators(aimAngle=0.0))
        val f=requireNotNull(PoolFocus.direction(d))
        val route=RouteHistory().update(d,800,400,0L,f,listOf(1),false)
        assertNotNull(route)
        assertEquals("LIMIT",f.end)
        assertEquals(1.97,f.path.last().x,.001)
    }
}
