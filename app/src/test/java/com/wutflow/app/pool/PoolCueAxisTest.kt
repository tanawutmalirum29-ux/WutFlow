package com.wutflow.app.pool

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class PoolCueAxisTest {
    private val centre=V(220.0,220.0)
    private fun shaft(angle:Double,halfWidth:Double,length:Int=140):Pixels {
        val v=V.direction(angle)
        val n=v.normal()
        return Pixels(440,440,IntArray(440*440) { i ->
            val p=V((i%440).toDouble(),(i/440).toDouble())-centre
            if ((p dot v) in 18.0..length.toDouble() && abs((p dot n)-1.0)<=halfWidth)
                0xcd8831 else 0x128eb5
        })
    }

    @Test fun thinShaftFitIsIndependentOfCueBallOffsetAndWrapsAtZero() {
        for (angle in listOf(0.5,35.0,90.0,164.0,273.0,359.5)) {
            val pixels=shaft(angle,2.0)
            val measured=PoolVision.cueAxis(pixels,220,220,12,(angle+2.0)%360 to 135)
            assertTrue(measured in .0..360.0)
            assertEquals(.0,PoolAutoAim.error(angle,measured),.35)
        }
    }

    @Test fun broadRailAndShortPatchCannotEstablishANewDirection() {
        for (pixels in listOf(shaft(.0,18.0),shaft(.0,2.0,37))) {
            assertEquals(2.0,PoolVision.cueAxis(pixels,220,220,12,2.0 to 135),.0)
        }
    }

    @Test fun cushionRequiresAHollowOutlinedRingAndSeparateWoodAwayFromOtherBalls() {
        val table=Bounds(50,60,850,460)
        val cue=Reading(0,V(1.3,.075),.03,.94)
        val target=Reading(null,V(.5,.61),.03,.35)
        val ui=Indicators(cueAngle=270.0,meter=Bounds(8,110,13,350))
        val d=Detection(table,PoolPhysics.pockets,listOf(cue,target),ui,positionsOnly=true)
        fun sample(wood:Boolean=true,ring:Boolean=true)=Pixels(900,520,IntArray(900*520) { i ->
            val x=i%900-570
            val y=i/900-72
            val dist=x*x+y*y
            when {
                wood && y in 42..290 && abs(x)<=3 -> 0xcd8831
                ring && dist in 120..170 -> 0xffffff
                ring && dist in 90..225 -> 0x101010
                else -> 0x128eb5
            }
        })
        val image=sample()
        assertTrue(PoolVision.shortRailRing(image,d))
        assertFalse(PoolVision.shortRailRing(sample(wood=false),d))
        assertFalse(PoolVision.shortRailRing(sample(ring=false),d))
        for (change in listOf(d.copy(ui=ui.copy(prohibited=cue.center)),d.copy(ui=ui.copy(placing=true)),
            d.copy(ui=ui.copy(cueAngle=240.0)),d.copy(balls=listOf(cue,target.copy(center=V(1.38,.04)))),
            d.copy(balls=listOf(cue.copy(confidence=.6),target)),d.copy(positionsOnly=false)))
            assertFalse(PoolVision.shortRailRing(image,change))
    }
}
