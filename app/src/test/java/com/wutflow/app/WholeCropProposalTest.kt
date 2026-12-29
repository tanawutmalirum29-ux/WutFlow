package com.wutflow.app
import org.junit.Assert.*
import org.junit.Test

class WholeCropProposalTest {
    private val cotton=Identity("crop.cotton","ฝ้ายโตเต็มที่","Mature cotton","crop",Place.PLOT,listOf("recognized"),"recognized")
    private val pumpkin=Identity("crop.pumpkin","ฟักทองโตเต็มที่","Mature pumpkin","crop",Place.PLOT,listOf("recognized"),"recognized")
    private val salad=Identity("machine.salad_bar","สลัดบาร์","Salad bar","machine",Place.MACHINE)
    private val popcorn=Identity("machine.popcorn_pot","เตาป๊อปคอน","Popcorn pot","machine",Place.MACHINE)
    private val thresholds=Thresholds(.85,.66,.07)
    @Test fun cottonAndPumpkinRequireWholeBedEvidenceNotTinyGenericWindows(){
        for(c in listOf(cotton,pumpkin)){
            val result=VectorIndex.rank(listOf(Candidate(c,.97),Candidate(salad,.8)),thresholds)
            val small=ScanBox(100,100,60,45)
            assertNull(ScanEvidencePolicy.verify(small,result,thresholds))
            val complete=ScanBox(80,80,220,120,ScanHint.FIELD,c.id)
            assertNotNull(ScanEvidencePolicy.verify(complete,result,thresholds))
            assertNull(ScanEvidencePolicy.verify(complete.copy(expectedId=salad.id),result,thresholds))
            assertNotNull(ScanEvidencePolicy.verify(complete.copy(hint=ScanHint.LAYOUT,expectedId="crop.*",strongLayout=true),result,thresholds))
            assertNull(ScanEvidencePolicy.verify(complete.copy(hint=ScanHint.LAYOUT,expectedId="crop.*"),result,thresholds))
        }
    }
    @Test fun saladProposalRequiresActualIdentity(){
        val b=ScanBox(490,170,90,80,ScanHint.OBJECT,salad.id)
        assertNotNull(ScanEvidencePolicy.verify(b,VectorIndex.rank(listOf(Candidate(salad,.94),Candidate(popcorn,.81)),thresholds),thresholds))
        assertNull(ScanEvidencePolicy.verify(b,VectorIndex.rank(listOf(Candidate(popcorn,.98),Candidate(salad,.79)),thresholds),thresholds))
    }
    @Test fun distinctAnchorsAndFullBedsBeforeRepeatedHypotheses(){
        val a=ScanBox(200,50,95,85,ScanHint.POPCORN)
        val av=a.copy(x=202,y=49,w=92)
        val b=ScanBox(490,180,90,80,ScanHint.OBJECT,salad.id)
        val c=ScanBox(260,170,180,100,ScanHint.FIELD,cotton.id)
        val g=ScanBox(100,100,50,50)
        val input=listOf(g,a,av,b,c)
        val actual=ScreenObjectScan.prioritizeVisual(input)
        assertEquals(listOf(a,b,c,av,g),actual)
        assertEquals(input.toSet(),actual.toSet())
    }
    @Test fun fixedPopcornAndSaladPairWinsAgainstInterchangeableFields(){
        val t=FarmLayoutTemplate("1.7.5",FarmLayoutTemplate.starter.points+
            LayoutPoint("salad-bar",salad.id,salad.th,5.9,4.0,1.01,.84))
        val empty=Identity("crop.field_empty","ว่าง","Empty","crop",Place.SOIL)
        val hits=listOf(ScanMatch(ScanBox(435,98,164,140,ScanHint.POPCORN),popcorn,.962),
            ScanMatch(ScanBox(857,287,149,133,ScanHint.OBJECT,salad.id),salad,.931),
            ScanMatch(ScanBox(437,286,306,181,ScanHint.FIELD,cotton.id),cotton,.957),
            ScanMatch(ScanBox(242,201,283,167,ScanHint.FIELD,pumpkin.id),pumpkin,.968),
            ScanMatch(ScanBox(613,243,201,75,ScanHint.FIELD,empty.id),empty,.938))
        val fit=StandardFarmLayout.fit(t,hits,1024,576)
        assertTrue(fit?.stable==true)
        val assigned=StandardFarmLayout.assign(t,hits,1024,576,fit)
        assertEquals("field-08",assigned.single{it.label.id==cotton.id}.layoutPoint?.slot)
        assertEquals("field-06",assigned.single{it.label.id==pumpkin.id}.layoutPoint?.slot)
        assertEquals("field-07",assigned.single{it.label.id==empty.id}.layoutPoint?.slot)
    }
    @Test fun sushiBarCannotBeConfusedWithNearbyMachines(){
        val sushi=Identity("machine.sushi_bar","ซูชิบาร์","Sushi bar","machine",Place.MACHINE)
        val box=ScanBox(330,60,90,85,ScanHint.OBJECT,sushi.id)
        fun rank(vararg c:Candidate)=VectorIndex.rank(c.asList(),thresholds)
        assertNotNull(ScanEvidencePolicy.verify(box,rank(Candidate(sushi,.96),Candidate(salad,.80)),thresholds))
        assertNull(ScanEvidencePolicy.verify(box,rank(Candidate(salad,.98),Candidate(sushi,.81)),thresholds))
        assertNull(ScanEvidencePolicy.verify(box.copy(expectedId=null),rank(Candidate(sushi,.96),Candidate(salad,.80)),thresholds))
    }
}
