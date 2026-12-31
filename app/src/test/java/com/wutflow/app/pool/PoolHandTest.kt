package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

/** Analytic silhouettes only. Keep the private screen recordings out of tests. */
class PoolHandTest {
    private val box=Bounds(122,136,902,526)
    private val cloth=PoolVision.Cloth()
    private val disk=Reading(null,box.point(145.0,327.0),.0295,.35)
    private val fragment=Reading(0,box.point(162.0,337.0),.024,.91)
    private val objectBall=Reading(null,V(1.2,.5),.0295,.35)

    private fun scene(ring:Boolean=true,stick:Boolean=true,bar:Boolean=true,ivory:Boolean=true):Pixels {
        val f=Pixels(1024,576,IntArray(1024*576) { 0x2986ad })
        fun fill(x:Int,y:Int,w:Int,h:Int,c:Int) {
            for (j in y until y+h) f.rgb.fill(c,j*f.w+x,j*f.w+x+w)
        }
        if (bar) {
            fill(39,192,5,4,0xffffff)
            fill(39,196,5,279,0xcb904b)
        }
        if (stick) fill(172,328,295,5,0xc6874c)
        for (x in 117..175) for (y in 313..352) {
            val rho=hypot(x-134.0,y-330.0)
            val u=(x-147)/11.5
            val v=(y-330)/11.5
            val edge=minOf(.72+.4*u,3.2-u)
            val colour=when {
                u in .0..2.31 && v>u-1.5 && v<=edge -> 0xe5e8ed
                u in .0..2.41 && v>edge && v<=edge+.35 -> 0x293338
                ring && abs(rho-11.5)<1.5 -> 0xffffff
                ring && rho<15 -> 0x22333e
                hypot(u,v)<1.12 -> 0x293338
                else -> continue
            }
            f.rgb[y*f.w+x]=colour
        }
        if (ivory) fill(138,324,4,3,0xf5e5bd)
        return f
    }

    @Test fun partialCrescentAndCuffCanOnlyEstablishARotation() {
        val image=scene()
        assertFalse(PoolVision.handOnCue(image,box,disk))
        for (split in listOf(false,true)) {
            val balls=mutableListOf(disk,objectBall)
            if (split) balls.add(0,fragment)
            val ui=requireNotNull(PoolVision.readHand(image,box,balls,cloth))
            assertTrue(ui.aimOnly)
            assertNull(ui.contact)
            assertEquals(180.0,requireNotNull(ui.aimAngle),1.0)
            val cue=balls.single { it.number==0 }
            assertTrue((cue.center-box.point(147.0,330.0)).length()*box.h<2)
            assertEquals(listOf(objectBall),balls.filter { it.number!=0 })
        }
    }

    @Test fun missingEvidenceOrASeparateWhiteDiskCannotPromoteTheHand() {
        for (image in listOf(scene(ring=false),scene(stick=false),scene(bar=false),scene(ivory=false))) {
            val balls=mutableListOf(disk,objectBall)
            assertNull(PoolVision.readHand(image,box,balls,cloth))
            assertEquals(listOf(disk,objectBall),balls)
        }
        for (other in listOf(fragment.copy(center=V(.6,.5)),fragment.copy(radius=.0295))) {
            val balls=mutableListOf(disk,other)
            assertNull(PoolVision.readHand(scene(),box,balls,cloth))
            assertEquals(listOf(disk,other),balls)
        }
    }

    @Test fun movingGloveBeforeHaloCannotStartATrajectory() {
        val f=scene(ring=false,stick=false,bar=false)
        val cue=disk.copy(number=0,confidence=.98)
        val ui=Indicators()
        assertFalse(PoolVision.placementHalo(f,box,145,327))
        assertFalse(PoolVision.draggingHand(f,box,cue,ui.copy(meter=Bounds(39,195,43,474))))
        assertFalse(PoolVision.draggingHand(f,box,cue,ui.copy(cueAngle=180.0)))
        assertFalse(PoolVision.draggingHand(f,box,cue.copy(center=V(.8,.5)),ui))
        val drag=ui.copy(placing=PoolVision.draggingHand(f,box,cue,ui))
        assertTrue(drag.placing)
        val tracker=PoolTracker("test",PoolCourse.baseline,positionsOnly=true)
        val current=Detection(box,PoolPhysics.pockets,listOf(cue,objectBall),drag,positionsOnly=true)
        val prior=current.copy(balls=listOf(cue.copy(center=cue.center+V(.03,.01)),objectBall),ui=ui)
        repeat(4) { tracker.observe(prior,it*140L,it*140L,f.w,f.h) }
        assertNull(tracker.observe(current,560,560,f.w,f.h))
        assertFalse(tracker.moving)
        assertNull(tracker.confirmed)
    }
}
