package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class OrderBoardEvidenceTest {
    /** Synthetic isometric gold border, tan panel and nine cream notes. */
    private fun scene(truck:Boolean):HarvestFrame {
        val w=640;val h=360;val px=IntArray(w*h){0x72A93A}
        for(x in 260 until 330){
            val top=128-(x-260)/2
            for(y in top until top+69){
                px[y*w+x]=when{
                    x<264 || x>=326 || y<top+4 || y>=top+65 -> 0xF5AA1A
                    (x-267)%20 in 1..11 && (y-top-8)%18 in 1..10 -> 0xF6F0D2
                    else -> 0xB89476
                }
            }
        }
        if(truck){
            for(y in 205 until 264)for(x in 258 until 360)px[y*w+x]=if(x<315)0xBE9A68 else 0x086BBA
        }
        return HarvestFrame(w,h,px)
    }
    @Test fun stationaryBoardIsVerifiedWithOrWithoutTheTruck(){
        val box=ScanBox(256,88,82,111,ScanHint.BOARD,OrderBoardEvidence.ID)
        val withTruck=scene(true);val withoutTruck=scene(false)
        assertTrue(OrderBoardEvidence.visible(withTruck,box))
        assertTrue(OrderBoardEvidence.visible(withoutTruck,box))
        assertFalse(OrderBoardEvidence.visible(withTruck,ScanBox(250,88,118,181)))
        assertFalse(OrderBoardEvidence.visible(withTruck,ScanBox(250,202,114,67)))
        val a=OrderBoardEvidence.proposals(withTruck)
        val b=OrderBoardEvidence.proposals(withoutTruck)
        assertEquals(1,a.size)
        assertEquals(a,b)
    }
}
