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
    @Test fun storageCropBoundsLargeImagesWithoutTouchingSmallSamples(){
        val small=HarvestFrame(20,20,IntArray(400){it});assertSame(small,ReviewImageScan.forStorage(small))
        val large=HarvestFrame(1024,512,IntArray(524288){it});val c=ReviewImageScan.forStorage(large)
        assertEquals(512,c.w);assertEquals(256,c.h);assertEquals(0,c.rgb.first());assertTrue(c.rgb.last()<large.rgb.last())
        assertTrue(ReviewInbox.RELAY.startsWith("https://wutflow-learning-inbox."))
        assertTrue(ReviewInbox.RELAY.endsWith(".workers.dev/v1/submit"))
    }
    @Test fun receiptRequiresExactHashAndAcceptedState(){
        val hash="a".repeat(64);val body="""{"accepted":true,"sha256":"$hash","status":"queued"}"""
        assertTrue(ReviewInbox.accepted(hash,201,body));assertTrue(ReviewInbox.accepted(hash,200,body.replace("queued","stored")))
        assertFalse(ReviewInbox.accepted(hash,429,body));assertFalse(ReviewInbox.accepted("b".repeat(64),201,body))
        assertFalse(ReviewInbox.accepted(hash,201,body.replace("queued","unknown")))
        assertFalse(ReviewInbox.accepted(hash,200,"{}"))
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
