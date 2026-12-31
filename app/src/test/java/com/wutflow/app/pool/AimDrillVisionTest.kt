package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class AimDrillVisionTest {
    private val table=Bounds(122,136,902,526)
    private val white=Reading(0,V(.5,.5),.0295,.98)
    private val ring=V(1.0,.5)
    private val target=Reading(null,V(1.059,.5),.0295,.35,tint=6)
    private val small=Reading(null,V(1.0,.49),.021,.35,tint=6)
    private val ui=Indicators(.0,.0,ring,meter=Bounds(39,195,43,474),
        guide=WhiteContact(2,ring,null,V(1.0,.0)))
    private val d=Detection(table,PoolPhysics.pockets,listOf(white,small,target),ui,positionsOnly=true)
    private fun optics(clear:Boolean):AimDrillVision {
        val image=Pixels(1024,576,IntArray(1024*576) { if (clear) 0x268baa else 0x223811 })
        return AimDrillVision(image) { it==0x268baa }
    }

    @Test fun onlyUndersizedContactFragmentWithIndependentPaintAndClothIsRemoved() {
        val view=optics(true)
        val cleaned=view.read(d)
        assertEquals(listOf(white,target),cleaned.balls)
        assertEquals(1,cleaned.ui.guide?.target)
        assertEquals(1,PoolFocus.direction(cleaned)?.target)
        assertSame(d,optics(false).read(d))
        val guide=requireNotNull(ui.guide)
        val blocker=small.copy(center=V(.79,.5))
        for (frame in listOf(
            d.copy(positionsOnly=false),
            d.copy(ui=ui.copy(guide=null)),
            d.copy(ui=ui.copy(guide=guide.copy(objectExit=null))),
            d.copy(ui=ui.copy(cueAngle=3.0)),
            d.copy(balls=listOf(white,blocker,target)),
            d.copy(balls=listOf(white,small.copy(radius=white.radius),target)),
            d.copy(balls=listOf(white,small,target.copy(center=V(1.2,.5))))
        )) assertSame(frame,view.read(frame))
        val obstructed=view.read(d.copy(balls=d.balls+blocker))
        assertEquals(listOf(white,target,blocker),obstructed.balls)
        assertNull(AimDrill.centre(obstructed,1))
    }

    @Test fun missingRingDuringTwoFramesCannotLeaveAPermanentPhantomBlocker() {
        val memory=PoolTurnMemory()
        val image=Pixels(1024,576,IntArray(1024*576))
        for (y in 330..333) for (x in 505..519) image.rgb[y*1024+x]=0x268baa
        val view=AimDrillVision(image) { it==0x268baa }
        val obscured=d.copy(ui=ui.copy(guide=null,contact=null))
        repeat(2) { memory.project(obscured,view) }
        val clear=view.read(d)
        repeat(2) { assertTrue(memory.project(clear,view).balls.any { it.remembered }) }
        assertEquals(clear,memory.project(clear,view))
        assertFalse(view.vacant(clear,small.copy(radius=white.radius)))
    }

    @Test fun movingInEditorNeedsRepeatedEmptyClothBeforeForgettingOldSpot() {
        val m=PoolTurnMemory()
        val clear=optics(true)
        val covered=optics(false)
        val before=d.copy(balls=listOf(white,target))
        val moved=before.copy(balls=listOf(white,target.copy(center=V(1.059,.3))))
        repeat(3) { m.project(before,clear) }
        fun hidden(view:AimDrillVision?)=m.project(moved,view).balls.any { it.remembered }
        repeat(4) { assertTrue(hidden(null)) }
        repeat(2) { assertTrue(hidden(clear)) }
        assertTrue(hidden(covered))
        repeat(2) { assertTrue(hidden(clear)) }
        assertFalse(hidden(clear))
        assertEquals(moved,m.project(moved,clear))
    }
}
