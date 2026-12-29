package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class TeachingLabelsTest {
    private val wheat=Identity("crop.wheat","ข้าวสาลี","Wheat","crop",Place.PLOT,listOf("soil","planted","growing","ripe"),"ripe")
    private val icon=Identity("review.inventory_wheat","ข้าวสาลีในยุ้งฉาง","Inventory wheat","inventory",Place.MENU)
    private val seed=Identity("review.seed_wheat","เมล็ดข้าวสาลี","Wheat seed","picker",Place.MENU)
    @Test fun oneCropNameButDistinctUnderlyingContexts() {
        val labels=TeachingLabels.options(listOf(wheat,icon,seed,wheat.copy(state="growing")))
        assertEquals(1,labels.count{TeachingLabels.optionName(it,true)=="ข้าวสาลี"})
        assertTrue(labels.none{TeachingLabels.optionName(it,true).contains("ในยุ้งฉาง")})
        assertTrue(labels.any{it==seed})
        assertEquals(icon,TeachingLabels.context(wheat,true))
        assertEquals(wheat,TeachingLabels.context(icon,false))
        assertEquals(icon,TeachingLabels.choose(wheat,icon))
        assertEquals(wheat,TeachingLabels.choose(icon,wheat))
        assertEquals(wheat,TeachingLabels.choose(icon,null))
    }
    @Test fun plantedAndEmptyAvailableEvenWithoutSamples() {
        val labels=TeachingLabels.options(emptyList())
        assertEquals(listOf(TeachingLabels.planted,TeachingLabels.empty),labels)
        assertEquals(TeachingLabels.planted,TeachingLabels.normalize(wheat.copy(state="growing")))
        assertEquals(TeachingLabels.planted,TeachingLabels.normalize(wheat.copy(state="planted")))
        assertEquals(TeachingLabels.empty,TeachingLabels.normalize(wheat.copy(state="soil")))
        assertEquals("แปลงปลูกแล้ว",TeachingLabels.planted.name(true))
        assertEquals("planted",TeachingLabels.planted.state)
        assertEquals("crop.field_planted",TeachingLabels.planted.id)
    }
    @Test fun nameConfidencePoolsOnlySameCropAndKeepsRepresentation() {
        val t=Thresholds(.90,.70,.06)
        val result=Neighbors(listOf(Candidate(icon,.95),Candidate(wheat,.94),Candidate(seed,.80)),null)
        val reviewed=TeachingLabels.nameNeighbors(result,t)
        assertEquals(icon,reviewed.best)
        assertEquals(listOf(icon,seed),reviewed.choices.map{it.label})
        val ambiguous=Neighbors(listOf(Candidate(icon,.95),Candidate(wheat,.94),Candidate(seed,.93)),null)
        assertNull(TeachingLabels.nameNeighbors(ambiguous,t).best)
    }
    @Test fun genericPlantedIsOnlyReadOnlyRegisteredFieldEvidence() {
        val t=Thresholds(.85,.70,.05)
        val result=Neighbors(listOf(Candidate(TeachingLabels.planted,.95),Candidate(wheat,.70)),TeachingLabels.planted)
        val box=ScanBox(10,10,100,60)
        assertNull(ScanEvidencePolicy.verify(box,result,t))
        assertNull(ScanEvidencePolicy.verify(box.copy(hint=ScanHint.LAYOUT,expectedId="crop.*"),result,t))
        assertNotNull(ScanEvidencePolicy.verify(box.copy(hint=ScanHint.LAYOUT,expectedId="crop.*",strongLayout=true),result,t))
    }
}
