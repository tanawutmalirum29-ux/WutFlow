package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class FarmEngineTest {
    @Test fun wheatCycleIsDeterministic() {
        val start = FarmState()
        val planted = FarmEngine.act(start, FarmAction.PLANT)
        assertTrue(planted.success)
        assertEquals(5, planted.state.wheat)
        assertEquals(Plot.GROWING, planted.state.plots[0])
        assertFalse(FarmEngine.act(planted.state, FarmAction.HARVEST).success)
        val ripe = FarmEngine.act(planted.state, FarmAction.WAIT)
        assertEquals(Plot.READY, ripe.state.plots[0])
        val harvested = FarmEngine.act(ripe.state, FarmAction.HARVEST)
        assertEquals(7, harvested.state.wheat)
        assertEquals(Plot.EMPTY, harvested.state.plots[0])
    }
    @Test fun henCycleProducesExactlyOneEggAndSells() {
        val feed = FarmEngine.act(FarmState(), FarmAction.MAKE_FEED).state
        val hen = FarmEngine.act(feed, FarmAction.FEED_HEN)
        assertTrue(hen.success)
        assertFalse(FarmEngine.act(hen.state, FarmAction.FEED_HEN).success)
        val ready = FarmEngine.act(hen.state, FarmAction.WAIT).state
        val eggs = FarmEngine.act(ready, FarmAction.COLLECT_EGG)
        assertEquals(1, eggs.state.eggs)
        assertFalse(FarmEngine.act(eggs.state, FarmAction.COLLECT_EGG).success)
        val sold = FarmEngine.act(eggs.state, FarmAction.SELL_EGG)
        assertEquals(0, sold.state.eggs)
        assertEquals(10, sold.state.coins)
    }
    @Test fun storageEnforcedAndRejectionIsNonMutating() {
        val full = FarmState(plots = listOf(Plot.READY), wheat = 30)
        val result = FarmEngine.act(full, FarmAction.HARVEST)
        assertFalse(result.success)
        assertSame(full, result.state)
        assertEquals(FarmMessage.STORAGE_FULL, result.message)
    }
    @Test fun seedAndPlotRequired() {
        val zero = FarmState(wheat = 0)
        assertEquals(FarmMessage.NO_SEED, FarmEngine.act(zero, FarmAction.PLANT).message)
        val growing = FarmState(plots = List(6) { Plot.GROWING })
        assertEquals(FarmMessage.NO_FREE_PLOT, FarmEngine.act(growing, FarmAction.PLANT).message)
    }
    @Test fun recommendationIsLegalAndDryRunIndependent() {
        var state = FarmState()
        repeat(40) {
            val recommended = FarmEngine.recommend(state) ?: return@repeat
            val result = FarmEngine.act(state, recommended)
            assertTrue(result.success)
            assertTrue(result.state.occupied <= result.state.capacity)
            assertTrue(result.state.wheat >= 0)
            state = result.state
        }
    }
}
