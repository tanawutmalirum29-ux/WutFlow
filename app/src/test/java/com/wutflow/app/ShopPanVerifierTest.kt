package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class ShopPanVerifierTest {
    private val w=1024
    private val h=576
    private fun scene(dx:Int=0,dy:Int=0)=HarvestFrame(w,h,IntArray(w*h){i->
        val n=(i/w-dy)*4096+i%w-dx
        val z=n*0x632be5ab
        val mixed=(z xor (z ushr 16))*0x45d9f3b
        (mixed xor (mixed ushr 16)) and 0xffffff
    })
    private val drag=OverlayPoint(60,-18)

    @Test fun coastingCameraNeedsTwoFreshAgreeingReadings() {
        val check=ShopPanVerifier()
        val before=scene()
        val first=scene(140,-42)
        assertEquals(ShopPanVerifier.Result.Waiting,check.observe(before,first,null,drag))
        assertEquals(ShopPanVerifier.Result.Waiting,check.observe(before,first,null,drag))
        val result=check.observe(before,scene(140,-42),null,drag)
        assertTrue(result is ShopPanVerifier.Result.Confirmed)
        result as ShopPanVerifier.Result.Confirmed
        assertTrue(result.extended)
        assertEquals(140,result.motion.dx)
        assertEquals(-42,result.motion.dy)
    }

    @Test fun ambiguousAndWrongWayFramesNeverConfirmAndTerminate() {
        val before=scene()
        for (frames in listOf(listOf(-140,-145,-140,-145,-140),listOf(100,160,100,160,100))) {
            val check=ShopPanVerifier()
            frames.forEachIndexed { i,x ->
                val result=check.observe(before,scene(x,(-x*.3).toInt()),null,drag)
                assertEquals(if(i<4)ShopPanVerifier.Result.Waiting else ShopPanVerifier.Result.Unverified,result)
            }
        }
    }
    @Test fun stationarySceneIsNotAMovementAndDoesNotLearn() {
        val before=scene()
        val check=ShopPanVerifier()
        repeat(4){assertEquals(ShopPanVerifier.Result.Waiting,check.observe(before,scene(),null,drag))}
        assertEquals(ShopPanVerifier.Result.Stationary,check.observe(before,scene(),null,drag))
    }
}
