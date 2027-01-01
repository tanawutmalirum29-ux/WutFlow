package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import com.wutflow.app.block.WbRect
import org.junit.Assert.*
import org.junit.Test

class WbResearchHudGuardTest {
    private val w=240;private val h=100;private val score=WbRect(0.0,0.0,1.0,1.0)
    private fun pixels(glow:Int,variant:Boolean=false):IntArray{
        val a=IntArray(w*h){glow}
        fun line(l:Int,t:Int,r:Int,b:Int){for(y in t until b)for(x in l until r)a[y*w+x]=0xf8f8f8}
        // Simulated bright digit strokes on a colored animated backdrop.
        for(i in 0..4){val x=40+31*i;line(x,48,x+5,82);line(x,48,x+18,53)
            if(variant)line(x,76,x+18,82)else line(x,60,x+18,65)
        }
        return a
    }
    @Test fun colorGlowChangeDoesNotBlockRecognizableHudButBlankAndChangedStrokesDo(){
        val a=requireNotNull(WbResearchHudGuard.capture(w,h,pixels(0xc23a69),score))
        val b=requireNotNull(WbResearchHudGuard.capture(w,h,pixels(0xc74d82),score))
        assertTrue(a.compatible(b))
        val other=requireNotNull(WbResearchHudGuard.capture(w,h,pixels(0xc23a69,true),score))
        assertFalse(a.compatible(other))
        assertNull(WbResearchHudGuard.capture(w,h,IntArray(w*h){0x555555},score))
        assertNull(WbResearchHudGuard.capture(w,h,IntArray(w*h){0xffffff},score))
    }
    @Test fun hudReadinessDoesNotRewriteExactScoreEvidenceHash(){
        val g=WbGeometry("com.block.juggle",405,720,0,score)
        val f=WbLiveFrame(WbLiveTarget(g,4),g.packageId,1000,WbSurface.PLAYABLE,true,0,
            WbRect(.1,.2,.9,.65),WbRect(.1,.7,.9,.9),listOf(WbObservedSlot.Empty,WbObservedSlot.Empty,WbObservedSlot.Empty),
            0,"a".repeat(64),scoreContext=true,scoreHash="a".repeat(64),
            researchHudGuard=WbResearchHudGuard.capture(w,h,pixels(0xc23a69),score))
        val b=f.copy(scoreHash="b".repeat(64),researchHudGuard=WbResearchHudGuard.capture(w,h,pixels(0xc74d82),score))
        assertNotEquals(f.scoreHash,b.scoreHash)
        assertTrue(f.researchHudMatches(b))
        assertFalse(f.researchHudMatches(b.copy(scoreContext=false)))
        assertFalse(f.researchHudMatches(b.copy(researchHudGuard=null)))
    }
}
