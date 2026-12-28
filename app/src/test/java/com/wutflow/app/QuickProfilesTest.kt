package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class QuickProfilesTest {
    @Test fun defaultProfilesHaveDistinctIds() {
        assertEquals(QuickProfile.defaults.size, QuickProfile.defaults.distinctBy { it.id }.size)
        assertEquals(listOf(HarvestArea.screen, HarvestArea.center),
            QuickProfile.defaults.map { (it as QuickProfile.Harvest).area })
    }

    @Test fun rejectOldLocationsBeforeStartingLiveCapture() {
        val retired = HarvestArea.screen.copy(id = "redfinger-160x90")
        val calibrated = HarvestArea.center.copy(centers = listOf(CalibrationPoint(500000, 400000)))
        for (area in listOf(retired, calibrated)) {
            for (mode in HarvestMode.entries) {
                assertThrows(IllegalArgumentException::class.java) { HarvestRequest(area, false, true, mode) }
            }
        }
    }

    @Test fun savedProfilesRequireACompleteReadOnlyImageFlow() {
        val ids = setOf("ready", "plant")
        val flow = FlowProfile("one", "Check", nodes = listOf(
            FlowNode.If(FlowPredicate("ready"), listOf(FlowNode.Repeat(2, listOf(FlowNode.Detect("plant")))))
        ))
        assertTrue(QuickProfile.ready(flow, ids))
        assertFalse(QuickProfile.ready(flow, setOf("ready")))
        assertFalse(QuickProfile.ready(flow, setOf("plant")))
        assertFalse(QuickProfile.ready(flow.copy(nodes = emptyList()), ids))
        assertFalse(QuickProfile.ready(flow.copy(nodes = listOf(FlowNode.Wait(100))), ids))
        assertFalse(QuickProfile.ready(flow.copy(nodes = listOf(FlowNode.Tap(10, 10))), ids))
        assertFalse(QuickProfile.ready(flow.copy(mode = FlowMode.SANDBOX), ids))
    }

    @Test fun imageProfileRejectsPartialOrOverlappingSetsAndMixedProfiles() {
        val first = WheatTemplateSet("a", "b", "c")
        val second = WheatTemplateSet("d", "e", "f")
        val info = listOf("a","b","c","d","e","f").associateWith {
            val start = if (it <= "c") .1 else .5
            WheatTemplateInfo(it, "Farm", .9, NormalizedRoi(start,.1,start + .2,.3))
        }
        fun ready(vararg sets: WheatTemplateSet) = HayDayWheatInspector.ready(sets.toList(), info)
        assertFalse(ready(WheatTemplateSet()))
        assertFalse(ready(first, WheatTemplateSet("unknown")))
        assertFalse(ready(first, first))
        assertTrue(ready(first, WheatTemplateSet(), second))
        val mixed = info.mapValues { (key, value) -> if (key <= "c") value else value.copy(profile = "Other") }
        assertFalse(HayDayWheatInspector.ready(listOf(first, second), mixed))
    }
}
