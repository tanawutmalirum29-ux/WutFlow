package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class HayDayWheatTest {
    @Test fun independentPlotsHarvestReplantAndSkipGrowing(){
        val initial=FarmState(plots=listOf(Plot.READY,Plot.EMPTY,Plot.GROWING,Plot.READY,Plot.EMPTY,Plot.READY),wheat=6)
        val run=HayDayWheatCycle.preview(initial,listOf(3,1,2,0,3))
        assertEquals(WheatRunStatus.COMPLETE,run.status)
        assertEquals(listOf(0,1,2,3),run.results.map{it.plotIndex})
        assertEquals(listOf(WheatOutcome.HARVESTED_AND_REPLANTED,WheatOutcome.PLANTED_EMPTY,
            WheatOutcome.SKIPPED_GROWING,WheatOutcome.HARVESTED_AND_REPLANTED),run.results.map{it.outcome})
        assertEquals(7,run.farm.wheat)
        assertEquals(listOf(Plot.GROWING,Plot.GROWING,Plot.GROWING,Plot.GROWING,Plot.EMPTY,Plot.READY),run.farm.plots)
        assertEquals(6,initial.wheat);assertEquals(0,initial.turns)
    }
    @Test fun storageBlocksWithoutHarvestOrReplant(){
        val state=FarmState(plots=listOf(Plot.READY,Plot.EMPTY),wheat=29)
        val run=HayDayWheatCycle.preview(state,listOf(0,1))
        assertEquals(WheatRunStatus.BLOCKED,run.status)
        assertEquals(WheatOutcome.BLOCKED_STORAGE,run.results.single().outcome)
        assertSame(state,run.farm)
        assertSame(run,HayDayWheatCycle.step(run))
    }
    @Test fun emptyNeedsSeedButRipeCanSupplySeed(){
        val empty=FarmState(plots=listOf(Plot.EMPTY),wheat=0)
        assertEquals(WheatOutcome.BLOCKED_SEED,HayDayWheatCycle.preview(empty,listOf(0)).results.single().outcome)
        val ripe=empty.copy(plots=listOf(Plot.READY))
        val run=HayDayWheatCycle.preview(ripe,listOf(0))
        assertEquals(1,run.farm.wheat);assertEquals(Plot.GROWING,run.farm.plots[0])
    }
    @Test fun selectionAndStopNeverRunLaterPlots(){
        val state=FarmState(plots=listOf(Plot.READY,Plot.READY,Plot.EMPTY))
        val first=HayDayWheatCycle.step(HayDayWheatCycle.start(state,listOf(0,1,2)))
        val stopped=HayDayWheatCycle.stop(first)
        assertEquals(WheatRunStatus.STOPPED,stopped.status)
        assertEquals(listOf(Plot.GROWING,Plot.READY,Plot.EMPTY),stopped.farm.plots)
        assertSame(stopped,HayDayWheatCycle.step(stopped))
        assertEquals(WheatRunStatus.COMPLETE,HayDayWheatCycle.preview(state,emptyList()).status)
    }
    @Test fun exactWheatCapacityAndBlockedFollowUp(){
        val state=FarmState(plots=listOf(Plot.READY,Plot.READY),wheat=28)
        val run=HayDayWheatCycle.preview(state,listOf(0,1))
        assertEquals(29,run.farm.wheat)
        assertEquals(Plot.READY,run.farm.plots[1])
        assertEquals(WheatRunStatus.BLOCKED,run.status)
    }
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
