package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class ScreenProposalModelTest {
    @Test fun separatedCoopsNeverCollapseToOneProposal() {
        val a=ScreenProposalModel.project(102,103,37,36,ScanHint.COOP,960,540).first()
        val b=ScreenProposalModel.project(193,151,37,33,ScanHint.COOP,960,540).first()
        val c=ScreenProposalModel.project(283,204,38,26,ScanHint.COOP,960,540).first()
        assertFalse(a.sameObject(b))
        assertFalse(b.sameObject(c))
        assertTrue(listOf(a,b,c).all { it.fits(960,540) })
    }
    @Test fun borderProposalClipsAndProductProposalIsSmall() {
        val clipped=ScreenProposalModel.project(48,100,36,28,ScanHint.COOP,640,360).first()
        assertEquals(0,clipped.x)
        assertTrue(clipped.fits(640,360))
        val icon=ScreenProposalModel.project(151,56,47,25,ScanHint.PRODUCT,640,360).first()
        assertTrue(icon.w<75 && icon.h<75)
        assertEquals(ScanHint.PRODUCT,icon.hint)
    }
    @Test fun syntheticThreeRoofAnchorsAndEmptyField() {
        val pixels=IntArray(640*360){0x65ad36}
        for((x,y) in listOf(110 to 75,235 to 120,360 to 165)) {
            for(yy in y until y+30)for(xx in x until x+37) pixels[yy*640+xx]=0x202020
            for(yy in y+30 until y+52)for(xx in x until x+36) pixels[yy*640+xx]=0xd22020
            for(yy in y+30 until y+52)for(xx in x+36 until x+42) pixels[yy*640+xx]=0xf6f6e9
        }
        val results=ScreenProposalModel.propose(HarvestFrame(640,360,pixels)).filter{it.hint==ScanHint.COOP}
        assertTrue(results.size>=3)
        val distinct=mutableListOf<ScanBox>()
        for(box in results)if(distinct.none{it.sameObject(box)})distinct+=box
        assertEquals(3,distinct.size)
        assertTrue(ScreenProposalModel.propose(HarvestFrame(640,360,IntArray(640*360){0x65ad36})).isEmpty())
    }
}
