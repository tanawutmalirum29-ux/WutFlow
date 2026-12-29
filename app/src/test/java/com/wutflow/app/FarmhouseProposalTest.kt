package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class FarmhouseProposalTest {
    private val house=Identity("building.farmhouse","บ้านกลาง","Farmhouse","building",Place.HOUSE)
    private val barn=Identity("building.barn","โรงนา","Barn","building",Place.BARN)
    private val thresholds=Thresholds(.85,.66,.07)
    private fun scene(s:Int=1,wall:Boolean=true):HarvestFrame {
        val rgb=IntArray(640*360){0x65ad36}
        fun box(x:Int,y:Int,w:Int,h:Int,c:Int) {
            for(yy in y until minOf(360,y+h))for(xx in x until minOf(640,x+w))rgb[yy*640+xx]=c
        }
        val w=100*s
        box(230,40,w,60*s,0xa7ac34)
        if(wall)box(225,40+60*s,w+5,65*s,0xefead8)
        return HarvestFrame(640,360,rgb)
    }
    @Test fun houseGetsEarlyProposalAtBothScalesAndRequiresWalls(){
        for(s in 1..2){
            val hits=ScreenProposalModel.propose(scene(s))
            val first=hits.firstOrNull{it.expectedId==house.id}
            assertNotNull(first);assertTrue(hits.indexOf(first)<12)
            assertTrue(first!!.x<230 && first.right>=230+100*s && first.bottom>=40+100*s)
            assertTrue(ScreenProposalModel.propose(scene(s,false)).none{it.expectedId==house.id})
        }
    }
    @Test fun signedVisualHouseMustMatchAtHighConfidence(){
        val box=ScanBox(70,40,200,180,ScanHint.OBJECT,house.id)
        fun rank(vararg c:Candidate)=VectorIndex.rank(c.asList(),thresholds)
        assertNotNull(ScanEvidencePolicy.verify(box,rank(Candidate(house,.96),Candidate(barn,.80)),thresholds))
        assertNull(ScanEvidencePolicy.verify(box,rank(Candidate(barn,.98),Candidate(house,.80)),thresholds))
        assertNull(ScanEvidencePolicy.verify(box,rank(Candidate(house,.94),Candidate(barn,.86)),thresholds))
        assertNull(ScanEvidencePolicy.verify(box,rank(Candidate(house,.895),Candidate(barn,.70)),thresholds))
        assertNull(ScanEvidencePolicy.verify(box.copy(expectedId=null),rank(Candidate(house,.98),Candidate(barn,.80)),thresholds))
    }
    @Test fun uniqueHouseProvidesBearingButNotStableFarmPosition(){
        val t=FarmLayoutTemplate("1.7.5",FarmLayoutTemplate.starter.points+
            LayoutPoint("farmhouse",house.id,house.th,.93,-1.8,1.65,1.55))
        val f=scene()
        val b=ScanBox(220,40,165,155,ScanHint.OBJECT,house.id)
        val hit=ScanMatch(b,house,.97)
        val bearing=FarmCamera.bearing(t,listOf(hit),f)
        assertNotNull(bearing);assertEquals(1,bearing!!.anchors);assertFalse(bearing.stable)
        assertFalse(StandardFarmLayout.fit(t,listOf(hit),f.w,f.h)?.stable ?: false)
        val target=t.points.single{it.slot=="field-03"}
        val goal=CameraGoal.of(f,target,bearing)
        assertTrue(goal.dy>0)
        assertNull(FarmCamera.bearing(t,listOf(hit.copy(box=b.copy(x=0))),f))
    }
}
