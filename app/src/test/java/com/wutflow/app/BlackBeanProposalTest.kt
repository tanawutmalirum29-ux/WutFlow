package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class BlackBeanProposalTest {
    private val id="crop.black_bean"
    private fun scene(pods:Boolean, canopies:Boolean=true, clustered:Boolean=false):HarvestFrame {
        val w=640;val h=360
        val pixels=IntArray(w*h){0x65ad36}
        for(y in 55..275)for(x in 90..510) {
            val diamond=kotlin.math.abs(x-300)/210.0+kotlin.math.abs(y-165)/110.0
            if(diamond<=1.0) {
                pixels[y*w+x]=when {
                    diamond>.91 -> 0xb45125
                    !canopies -> if((x+2*y)%16==0)0xc9a86b else 0xb45125
                    pods && (!clustered || x<290 && y<165) && x%20 in 3..5 && y%14 in 3..8 -> 0xc9a86b
                    (x/2+y/3)%2==0 -> 0x89a030
                    else -> 0x718c25
                }
            }
        }
        // Neighboring orange soil, short immature stalks and ordinary grass.
        for(y in 20..64)for(x in 30..120)pixels[y*w+x]=0xb45125
        for(y in 282..339)for(x in 450..592)pixels[y*w+x]=
            if(x%13==0 && y%10 in 0..5)0xcaaa65 else 0xb45125
        return HarvestFrame(w,h,pixels)
    }
    @Test fun maturePodsAndCoherentFoliageYieldNearWholeFieldEarly() {
        val boxes=ScreenProposalModel.propose(scene(true))
        val beans=boxes.filter{it.expectedId==id}
        assertTrue(beans.isNotEmpty())
        val truth=ScanBox(90,55,420,220)
        assertTrue(beans.any{it.hint==ScanHint.FIELD && it.iou(truth)>=.75})
        assertTrue(boxes.indexOfFirst{it.expectedId==id}<25)
        assertTrue(beans.size<=6)
        assertFalse(beans.any{it.x<70 && it.right>70 && it.y<40 && it.bottom>40})
        assertFalse(beans.any{500 in it.x until it.right && 320 in it.y until it.bottom})
    }
    @Test fun leavesWithoutPodsOrStalksWithoutCanopyAreNotBeanProposals() {
        val variants=listOf(scene(false),scene(true,false),scene(true,true,true),
            HarvestFrame(640,360,IntArray(640*360){0x65ad36}))
        for(frame in variants)assertTrue(ScreenProposalModel.propose(frame).none{it.expectedId==id})
    }
    @Test fun beanProposalNeedsExactSignedVisualWinnerAndCannotAuthorizeHarvest() {
        val b=ScanBox(90,55,420,220,ScanHint.FIELD,id)
        val bean=Identity(id,"ถั่วดำโตเต็มที่","Mature black bean","crop",Place.PLOT,listOf("recognized"),"recognized")
        val soy=Identity("crop.soybean","ถั่วเหลือง","Soybean","crop",Place.PLOT,listOf("ripe"),"ripe")
        val thresholds=Thresholds(.85,.74,.07)
        fun rank(a:Double,z:Double)=VectorIndex.rank(listOf(Candidate(bean,a),Candidate(soy,z)),thresholds)
        val accepted=ScanEvidencePolicy.verify(b,rank(.95,.81),thresholds)
        assertEquals(id,accepted?.label?.id)
        assertNull(ScanEvidencePolicy.verify(b,rank(.91,.95),thresholds))
        assertNull(ScanEvidencePolicy.verify(b,rank(.91,.87),thresholds))
        assertNull(PlantingVision.fieldLabel(listOf(requireNotNull(accepted))))
    }
}
