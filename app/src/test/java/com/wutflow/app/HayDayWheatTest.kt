package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class HayDayWheatTest {
    private val roi=NormalizedRoi(.1,.1,.3,.3)
    private fun info(id:String,region:NormalizedRoi=roi,profile:String="Hay Day")=WheatTemplateInfo(id,profile,.8,region)
    private val set=WheatTemplateSet("r","g","e")
    @Test fun templateSetRequiresThreeDistinctSemanticSamplesSamePlotRoi(){
        val valid=mapOf("r" to info("r"),"g" to info("g"),"e" to info("e"))
        assertNull(HayDayWheatInspector.validate(set,valid))
        assertEquals(WheatUnknownReason.MISSING_TEMPLATE,HayDayWheatInspector.validate(set.copy(ready=null),valid))
        assertEquals(WheatUnknownReason.DUPLICATE_TEMPLATE,HayDayWheatInspector.validate(set.copy(growing="r"),valid))
        assertEquals(WheatUnknownReason.INVALID_ROI,HayDayWheatInspector.validate(set,valid+("e" to info("e",NormalizedRoi.FULL))))
        assertEquals(WheatUnknownReason.DIFFERENT_PROFILE,HayDayWheatInspector.validate(set,valid+("e" to info("e",profile="Other"))))
    }
    @Test fun duplicateRoisNeverCountAsTwoPlots(){
        val same=mapOf("r" to info("r"),"g" to info("g"),"e" to info("e"))
        assertEquals(setOf(0,1),HayDayWheatInspector.overlappingSlots(listOf(set,set),same))
        val other=NormalizedRoi(.5,.5,.7,.7)
        val all=same+mapOf("r2" to info("r2",other),"g2" to info("g2",other),"e2" to info("e2",other))
        assertTrue(HayDayWheatInspector.overlappingSlots(listOf(set,WheatTemplateSet("r2","g2","e2")),all).isEmpty())
    }
    private fun evidence(r:Double,g:Double,e:Double)=listOf(
        WheatEvidence(WheatVisualState.READY,r,.8,r>=.8),
        WheatEvidence(WheatVisualState.GROWING,g,.8,g>=.8),
        WheatEvidence(WheatVisualState.EMPTY,e,.8,e>=.8))
    @Test fun readyGivesManualConditionalRecommendation(){
        val result=HayDayWheatInspector.classify(evidence(.91,.65,.7))
        assertEquals(WheatVisualState.READY,result.state)
        assertEquals(WheatRecommendation.CHECK_STORAGE_AND_HARVEST_REPLANT,result.recommendation)
        assertNull(result.reason)
    }
    @Test fun growingAndEmptyHaveDistinctAdvice(){
        assertEquals(WheatRecommendation.WAIT,HayDayWheatInspector.classify(evidence(.6,.9,.7)).recommendation)
        assertEquals(WheatRecommendation.CHECK_SEED_AND_PLANT,HayDayWheatInspector.classify(evidence(.6,.7,.9)).recommendation)
    }
    @Test fun noMatchConflictLowMarginAndMissingStayUnknown(){
        val no=HayDayWheatInspector.classify(evidence(.7,.75,.78))
        assertEquals(WheatVisualState.UNKNOWN,no.state);assertEquals(WheatUnknownReason.NO_MATCH,no.reason)
        assertEquals(WheatUnknownReason.CONFLICT,HayDayWheatInspector.classify(evidence(.9,.82,.6)).reason)
        assertEquals(WheatUnknownReason.LOW_MARGIN,HayDayWheatInspector.classify(evidence(.81,.79,.65)).reason)
        assertEquals(WheatUnknownReason.MATCH_UNAVAILABLE,HayDayWheatInspector.classify(evidence(.9,.65,.7).take(2)).reason)
    }
}
