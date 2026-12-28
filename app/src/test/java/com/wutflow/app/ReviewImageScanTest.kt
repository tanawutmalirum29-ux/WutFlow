package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class ReviewImageScanTest {
    @Test fun cropUsesExactOriginalPixels() {
        val source=HarvestFrame(30,40,IntArray(1200){it})
        val crop=ReviewImageScan.crop(source,CropRegion(3,7,15,20))
        assertEquals(15,crop.w);assertEquals(20,crop.h)
        assertEquals(source.rgb[7*30+3],crop.rgb.first())
        assertEquals(source.rgb[26*30+17],crop.rgb.last())
        assertTrue(runCatching{ReviewImageScan.crop(source,CropRegion(20,20,20,20))}.isFailure)
    }
    @Test fun privateInboxNeverTargetsPublicAppRepositoryOrArbitraryHost(){
        assertTrue(ReviewInbox.validRepo("tanawutmalirum29-ux/WutFlow-Learning"))
        assertFalse(ReviewInbox.validRepo("tanawutmalirum29-ux/WutFlow"))
        assertFalse(ReviewInbox.validRepo("user/../other"))
        assertFalse(ReviewInbox.validRepo("https://example.com/x"))
        assertFalse(ReviewInbox.validRepo("user/repo?x=y"))
    }
    @Test fun customNamesRemainReviewOnlyAndRequireStrongVisualEvidence(){
        val label=ReviewImageScan.custom("เครื่องทดลอง")
        assertEquals(label,ReviewImageScan.custom(" เครื่องทดลอง "))
        assertEquals("review",label.category)
        val other=Identity("machine.bakery","เตาอบ","Oven","machine",Place.BAKERY)
        val t=Thresholds(.85,.66,.07);val b=ScanBox(0,0,60,70)
        fun score(value:Double)=VectorIndex.rank(listOf(Candidate(label,value),Candidate(other,.70)),t)
        assertNull(ScanEvidencePolicy.verify(b,score(.92),t))
        assertEquals(label,ScanEvidencePolicy.verify(b,score(.96),t)?.label)
    }
}
