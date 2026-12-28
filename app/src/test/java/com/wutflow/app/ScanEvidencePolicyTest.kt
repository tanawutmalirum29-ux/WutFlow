package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class ScanEvidencePolicyTest {
    private val oven=Identity("machine.bakery","เตาอบ","Bakery","machine",Place.BAKERY)
    private val silo=Identity("building.silo","ไซโล","Silo","building",Place.SILO)
    private val base=ScanBox(10,20,100,120)
    private val t=Thresholds(.85,.70,.07)
    private fun rank(score:Double,other:Double)=VectorIndex.rank(listOf(Candidate(oven,score),Candidate(silo,other)),t)
    @Test fun lowerThresholdNeedsIndependentTypeEvidenceAndClearMargin() {
        assertNull(ScanEvidencePolicy.verify(base,rank(.86,.72),t))
        assertNotNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.BAKERY),rank(.86,.72),t))
        assertNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.BAKERY),rank(.86,.78),t))
        assertNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.BAKERY),rank(.849,.60),t))
        assertNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.SILO),rank(.96,.70),t))
    }
    @Test fun layoutMustHaveExactTypeAndMultipleAnchors() {
        val box=base.copy(hint=ScanHint.LAYOUT,expectedId=oven.id)
        assertNull(ScanEvidencePolicy.verify(box,rank(.86,.71),t))
        assertNotNull(ScanEvidencePolicy.verify(box.copy(strongLayout=true),rank(.86,.71),t))
        assertNull(ScanEvidencePolicy.verify(box.copy(strongLayout=true,expectedId=silo.id),rank(.96,.70),t))
        assertNull(ScanEvidencePolicy.verify(box.copy(strongLayout=true),Neighbors(emptyList(),null),t))
        assertNull(ScanEvidencePolicy.verify(box.copy(strongLayout=true),rank(.86,.71),Thresholds(.90,.70,.07)))
    }

    @Test fun fieldColorAndStructureMustMatchTheVerifiedCropType() {
        val soil=Identity("crop.field_empty","แปลงว่าง","Empty field","crop",Place.SOIL,listOf("empty"),"empty")
        val wheat=Identity("crop.wheat","ข้าวสาลี","Wheat","crop",Place.PLOT)
        val result=VectorIndex.rank(listOf(Candidate(soil,.87),Candidate(wheat,.72)),t)
        val field=base.copy(hint=ScanHint.FIELD,expectedId=soil.id)
        assertNotNull(ScanEvidencePolicy.verify(field,result,t))
        assertNull(ScanEvidencePolicy.verify(field.copy(expectedId=wheat.id),result,t))
        assertNull(ScanEvidencePolicy.verify(base,result,t))
        val layout=base.copy(hint=ScanHint.LAYOUT,expectedId="crop.*",strongLayout=true)
        assertNull(ScanEvidencePolicy.verify(layout,result,t))
        assertNotNull(ScanEvidencePolicy.verify(layout,result,t,true))
        assertNull(ScanEvidencePolicy.verify(layout.copy(strongLayout=false),result,t,true))
    }
    @Test fun genericSugarGuessNeedsIndependentShapeOrRegisteredSlot() {
        val sugar=Identity("machine.sugar_mill","เครื่องคั้นอ้อย","Sugar mill","machine",Place.MACHINE)
        val result=VectorIndex.rank(listOf(Candidate(sugar,.94),Candidate(oven,.78)),t)
        assertNull(ScanEvidencePolicy.verify(base,result,t))
        assertNotNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.SUGAR),result,t))
        assertNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.LAYOUT,expectedId=sugar.id),result,t))
        assertNotNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.LAYOUT,expectedId=sugar.id,strongLayout=true),result,t))
    }
    @Test fun verifiedLayoutAllowsPartlyObscuredOvenWithRealVisualMargin() {
        val cropped=rank(.862,.771)
        assertNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.BAKERY),cropped,t))
        assertNotNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.LAYOUT,expectedId=oven.id,strongLayout=true),cropped,t))
        assertNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.LAYOUT,expectedId=oven.id,strongLayout=true),rank(.82,.67),t))
    }

    @Test fun dairyMustMatchDistinctRoofOrVerifiedPlacement() {
        val milk=Identity("machine.dairy","โรงผลิตนม","Dairy","machine",Place.MACHINE)
        val choices=VectorIndex.rank(listOf(Candidate(milk,.93),Candidate(oven,.73)),t)
        assertNull(ScanEvidencePolicy.verify(base,choices,t))
        assertNotNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.DAIRY),choices,t))
        assertNull(ScanEvidencePolicy.verify(base.copy(hint=ScanHint.BAKERY),choices,t))
    }

    @Test fun translatedSugarNameDoesNotChangeIdentityOrTeachDifferentMachine() {
        val sugar=Identity("machine.sugar_mill","โรงงานน้ำตาล","Sugar mill","machine",Place.MACHINE)
        assertEquals("เครื่องคั้นอ้อย",sugar.name(true))
        assertEquals("Sugar mill",sugar.name(false))
        assertEquals("machine.sugar_mill",sugar.id)
    }

}
