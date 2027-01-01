package com.wutflow.app.pool

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PoolPrizeTest {
    private val box=Bounds(122,136,902,526)
    private fun image(cx:Int=610,cy:Int=260,rings:Boolean=true,balls:Boolean=true,wells:Int=6):Pixels {
        val f=Pixels(1024,576,IntArray(1024*576){0x162539})
        fun rect(l:Int,t:Int,r:Int,b:Int,c:Int) {
            for (y in t..b) f.rgb.fill(c,y*f.w+l,y*f.w+r+1)
        }
        fun disk(x:Int,y:Int,r:Int,c:Int) {
            for (j in -r..r) {
                val d=sqrt((r*r-j*j).toDouble()).toInt()
                rect(x-d,y+j,x+d,y+j,c)
            }
        }
        rect(105,119,919,543,0x646464)
        rect(box.l,box.t,box.r,box.b,0x181819)
        for (i in 0 until wells) {
            val dy=if (i%3==1) 13 else 5
            disk(listOf(117,512,907)[i%3],if(i<3) box.t-dy else box.b+dy,16,0x010101)
        }
        if (rings) {
            disk(cx,cy,104,0x494949)
            disk(cx,cy,78,0x284863)
            disk(cx,cy,51,0x733a35)
        }
        disk(cx,cy,25,0xfbd332)
        if (balls) {
            disk(288,406,11,0xfff4ce)
            disk(322,363,11,0xe9a817)
            // Both centres are masked by a narrow outlined guide.
            for ((x,y) in listOf(288 to 406,322 to 363)) {
                rect(x-3,y-14,x+3,y+14,0x000000)
                rect(x-1,y-14,x+1,y+14,0xffffff)
            }
        }
        return f
    }

    @Test fun darkTargetTableDoesNotFeedPrizeRingsOrBallsIntoPotSolver() {
        val scratch=PoolVision.Scratch(PoolTableLock())
        for ((x,y) in listOf(610 to 260,720 to 348,450 to 251)) {
            val a=FrameAudit()
            assertNull(PoolVision.detect(image(x,y),a,scratch,positionsOnly=true))
            assertEquals(FrameIssue.OVERLAY,a.issue)
            assertEquals(63,a.mask)
            val prize=requireNotNull(a.prize)
            fun near(p:V?,u:Int,v:Int)=assertTrue("$p near $u,$v",
                (requireNotNull(p)-box.point(u.toDouble(),v.toDouble())).length()<.01)
            near(prize.centre,x,y)
            near(prize.cue,288,406)
            near(prize.gold,322,363)
        }
    }

    @Test fun aYellowDiscAloneCannotEstablishTheTargetOrEitherBall() {
        assertNull(PoolPrize.read(image(rings=false),box))
        val prize=requireNotNull(PoolPrize.read(image(balls=false),box))
        assertNull(prize.cue)
        assertNull(prize.gold)
        val audit=FrameAudit()
        assertNull(PoolVision.detect(image(wells=5),audit,positionsOnly=true))
        assertEquals(FrameIssue.POCKETS,audit.issue)
        assertNull(audit.prize)
    }
}
