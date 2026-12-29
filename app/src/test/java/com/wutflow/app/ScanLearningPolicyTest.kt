package com.wutflow.app
import org.junit.Assert.*
import org.junit.Test

class ScanLearningPolicyTest {
    private val board=Identity("building.board","ป้ายคำสั่งซื้อ","Order board","building",Place.BOARD)
    private val point=LayoutPoint("order-board",board.id,board.th,-.64,-1.16,.69,.86)
    private val valid=ScanMatch(ScanBox(100,90,110,120,ScanHint.BOARD),board,.97,FloatArray(DIM){if(it==0)1f else 0f},point)
    private val pose=LayoutFit(300.0,150.0,100.0,3,.05,true)
    @Test fun onlyIndependentMappedCropsBecomeLocalSuggestions(){
        assertTrue(ScanLearningPolicy.eligible(valid,pose,640,360,null))
        assertFalse(ScanLearningPolicy.eligible(valid.copy(vector=null),pose,640,360,null))
        assertFalse(ScanLearningPolicy.eligible(valid.copy(layoutPoint=null),pose,640,360,null))
        assertFalse(ScanLearningPolicy.eligible(valid.copy(score=.90),pose,640,360,null))
        assertFalse(ScanLearningPolicy.eligible(valid,pose.copy(stable=false),640,360,null))
        assertFalse(ScanLearningPolicy.eligible(valid,pose,640,360,valid.box))
        assertFalse(ScanLearningPolicy.eligible(valid.copy(box=ScanBox(0,0,640,360)),pose,640,360,null))
        val truck=valid.copy(label=board.copy(id="building.truck"),layoutPoint=point.copy(id="building.truck"))
        assertFalse(ScanLearningPolicy.eligible(truck,pose,640,360,null))
    }
    @Test fun growingCropSpeciesIsNotSuggestedForCentralLearning(){
        val plot=FarmLayoutTemplate.starter.points.single{it.number==1}
        val label=Identity("crop.wheat","ข้าวสาลี","Wheat","crop",Place.PLOT,listOf("soil","planted","growing","ripe"),"growing")
        val hit=valid.copy(label=label,layoutPoint=plot)
        assertFalse(ScanLearningPolicy.eligible(hit,pose,640,360,null))
        assertFalse(ScanLearningPolicy.eligible(hit.copy(label=label.copy(state="planted")),pose,640,360,null))
        assertTrue(ScanLearningPolicy.eligible(hit.copy(label=label.copy(state="ripe")),pose,640,360,null))
    }
    @Test fun panDoesNotCreateMoreLearningBuckets(){
        val moved=valid.copy(box=valid.box.copy(x=240,y=130))
        assertEquals(ScanLearningPolicy.bucket(valid,640,360),ScanLearningPolicy.bucket(moved,640,360))
        val zoom=valid.copy(box=valid.box.copy(w=55,h=60))
        assertNotEquals(ScanLearningPolicy.bucket(valid,640,360),ScanLearningPolicy.bucket(zoom,640,360))
    }
}
