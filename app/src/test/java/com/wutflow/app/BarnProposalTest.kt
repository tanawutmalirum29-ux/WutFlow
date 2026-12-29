package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class BarnProposalTest {
    private val barn=Identity("building.barn","โรงนา","Barn","building",Place.BARN)
    private val coop=Identity("animal.chicken","เล้าไก่","Chicken pen","animal",Place.CHICKEN_PEN)
    private val house=Identity("building.house","บ้าน","House","building",Place.HOUSE)
    private val truck=Identity("building.truck","รถ","Truck","building",Place.TRUCK)
    private val thresholds=Thresholds(.85,.66,.07)
    private fun scene(clipped:Boolean=false, red:Boolean=true, trim:Boolean=true):HarvestFrame {
        val pixels=IntArray(640*360){0x65ad36}
        fun box(x:Int,y:Int,w:Int,h:Int,c:Int) {
            for(yy in maxOf(0,y) until minOf(360,y+h))for(xx in x until x+w)pixels[yy*640+xx]=c
        }
        val top=if(clipped)-25 else 60
        // Tall charcoal roof plus connected dark second tier and red side walls.
        box(365,top,156,111,0x302f2e)
        box(380,top+90,140,48,0x302f2e)
        box(357,top+111,23,107,if(red)0xc52118 else 0x68ac39)
        box(380,top+138,140,80,if(red)0xc52118 else 0x68ac39)
        if(trim) {
            box(357,top+110,8,107,0xf6eddb)
            box(510,top+139,10,80,0xf6eddb)
            box(380,top+138,140,6,0xf6eddb)
        }
        // Separate low chicken house, truck and pale home. None is a barn.
        box(80,250,32,22,0x292828);box(80,272,32,25,0xb92118)
        box(91,274,9,22,0xf1ecdc)
        box(150,260,52,22,0x1268a0);box(170,245,23,30,0x1268a0)
        box(236,45,80,54,0xb4b62b);box(242,99,68,70,0xf5f0e2)
        return HarvestFrame(640,360,pixels)
    }
    @Test fun largeBarnGetsEarlyWholeStructureProposalAtCloseScale() {
        val hits=ScreenProposalModel.propose(scene())
        val target=hits.filter{it.expectedId==barn.id}
        assertTrue(target.isNotEmpty())
        assertTrue(target.any{it.x<365 && it.right>=520 && it.y<=76 && it.bottom>=245})
        assertTrue(hits.indexOfFirst{it.expectedId==barn.id} < 12)
        assertFalse(target.any{96 in it.x until it.right && 272 in it.y until it.bottom})
        assertFalse(target.any{175 in it.x until it.right && 260 in it.y until it.bottom})
        assertFalse(target.any{275 in it.x until it.right && 100 in it.y until it.bottom})
    }
    @Test fun shapeNeedsRedWallAndWhiteTrimAndTopClippedBoxStaysClipped() {
        assertTrue(ScreenProposalModel.propose(scene(red=false)).none{it.expectedId==barn.id})
        assertTrue(ScreenProposalModel.propose(scene(trim=false)).none{it.expectedId==barn.id})
        val edge=ScreenProposalModel.propose(scene(clipped=true)).filter{it.expectedId==barn.id}
        assertTrue(edge.isNotEmpty())
        assertTrue(edge.all{it.y==0})
    }
    @Test fun barnProposalStillNeedsExactHighConfidenceVisualResult() {
        val b=ScanBox(10,20,160,160,ScanHint.OBJECT,barn.id)
        fun rank(vararg candidates:Candidate)=VectorIndex.rank(candidates.asList(),thresholds)
        assertNotNull(ScanEvidencePolicy.verify(b,rank(Candidate(barn,.95),Candidate(coop,.81)),thresholds))
        assertNull(ScanEvidencePolicy.verify(b,rank(Candidate(barn,.899),Candidate(coop,.70)),thresholds))
        assertNull(ScanEvidencePolicy.verify(b,rank(Candidate(barn,.95),Candidate(coop,.92)),thresholds))
        for(other in listOf(coop,house,truck)) {
            assertNull(ScanEvidencePolicy.verify(b,rank(Candidate(other,.98),Candidate(barn,.80)),thresholds))
        }
    }
}
