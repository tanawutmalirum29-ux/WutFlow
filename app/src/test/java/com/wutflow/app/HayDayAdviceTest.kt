package com.wutflow.app

import org.junit.Assert.assertEquals
import org.junit.Test
class HayDayAdviceTest {
    @Test fun unknownAlwaysRequiresObservation() {
        assertEquals(Advice.NEED_OBSERVATION, HayDayAdvice.suggest(ObservedFarm()))
        assertEquals(Advice.NEED_OBSERVATION, HayDayAdvice.suggest(ObservedFarm(true, true, null, true)))
    }
    @Test fun storagePriority() {
        assertEquals(Advice.MAKE_SPACE, HayDayAdvice.suggest(ObservedFarm(false, true, true, true)))
    }
    @Test fun cropAndHenRecommendations() {
        assertEquals(Advice.HARVEST, HayDayAdvice.suggest(ObservedFarm(true, true, true, true)))
        assertEquals(Advice.FEED, HayDayAdvice.suggest(ObservedFarm(true, false, true, true)))
        assertEquals(Advice.CHECK_PRODUCTION, HayDayAdvice.suggest(ObservedFarm(true, false, true, false)))
        assertEquals(Advice.NO_CLEAR_TASK, HayDayAdvice.suggest(ObservedFarm(true, false, false, false)))
    }
}
