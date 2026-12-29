package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BakeryEvidenceTest {
    private val bakery=Identity("machine.bakery","เตาอบ","Bakery","machine",Place.BAKERY)
    private val box=ScanBox(0,0,128,112,ScanHint.BAKERY)
    private val other=Identity("machine.pie_oven","เตาอบพาย","Pie oven","machine",Place.MACHINE)
    private val thresholds=Thresholds(.85,.70,.07)
    private fun rank(runner:Double)=VectorIndex.rank(listOf(Candidate(bakery,.96),Candidate(other,runner)),thresholds)

    @Test fun signedNamesAndOldSlotNamesRenderAsBakeryOnlyForTheBakeryId(){
        val th="เตาอบเบเกอรี่"
        val layout=FarmLayoutTemplate.decode(File("../wutflow-vision/releases/1.6.2/layout.json").readBytes())
        val slot=layout.points.single{it.id==bakery.id}
        assertEquals(th,slot.name)
        assertEquals(th,ScanMatch(box,bakery,.94,layoutPoint=slot.copy(name="เตาอบ")).title(true))
        assertEquals(th,bakery.name(true))
        assertEquals("Bakery oven",bakery.name(false))
        assertEquals("เตาอบ",bakery.json().getString("name_th"))
        assertEquals(th,GamePack(bakery.id,"เตาอบ","Bakery","machine",1,emptyList(),"").name(true))
        assertEquals("เตาอบพาย",other.name(true))
        val alternatives=ReviewImageScan.ovenCorrections
        assertEquals(setOf("เตาอบพาย","เตาอบเค้ก"),alternatives.map{it.name(true)}.toSet())
        assertEquals(2,alternatives.map{it.id}.toSet().size)
        assertTrue(alternatives.all{it.id.startsWith("review.") && it.kind!=Place.BAKERY})
    }

    @Test fun highGenericSimilarityOrAnotherCloseOvenIsNotEnough(){
        assertNull(ScanEvidencePolicy.verify(box.copy(hint=ScanHint.NONE),rank(.60),thresholds))
        assertNotNull(ScanEvidencePolicy.verify(box,rank(.60),thresholds))
        assertNull(ScanEvidencePolicy.verify(box,rank(.88),thresholds))
        assertNull(ScanEvidencePolicy.verify(box.copy(hint=ScanHint.LAYOUT,expectedId=other.id,strongLayout=true),rank(.60),thresholds))
    }

    @Test fun visibleDoorAndPaleDomeAboveBrickworkAreIndependentOfTheMap(){
        fun oven(dome:Boolean,door:Boolean,base:Boolean)=HarvestFrame(box.w,box.h,IntArray(box.w*box.h){i->
            val x=i%box.w; val y=i/box.w
            when {
                dome && x in 32..68 && y in 12..35 -> 0xECDCB5
                door && x in 58..84 && y in 30..51 -> 0x465E81
                base && x in 42..89 && y in 53..69 -> 0xBD7340
                else -> 0x74AA32
            }
        })
        val found=rank(.74)
        assertEquals(bakery,BakeryEvidence.review(oven(true,true,true),found).best)
        for(f in listOf(oven(false,true,true),oven(true,false,true),oven(true,true,false))){
            assertFalse(BakeryEvidence.visible(f,box.copy(hint=ScanHint.LAYOUT,strongLayout=true,expectedId=bakery.id)))
            val result=BakeryEvidence.review(f,found)
            assertNull(result.best)
            assertEquals(found.choices,result.choices)
        }
    }
}
