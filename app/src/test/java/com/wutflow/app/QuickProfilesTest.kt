package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class QuickProfilesTest {
    @Test fun countdownUsesActualElapsedTimeAndRoundsUpTheLastSecond() {
        val clock = CropTimer(Crop.WHEAT, 500)
        assertEquals("2:00", clock.display(500))
        assertEquals("2:00", clock.display(1499))
        assertEquals("1:59", clock.display(1500))
        assertEquals("0:46", clock.display(75000))
        assertEquals("0:01", clock.display(120499))
        assertEquals("0:00", clock.display(120500))
        assertEquals(0L, clock.remainingSeconds(1_000_000))
        assertEquals("5:00", CropTimer(Crop.CORN, 500).display(500))
    }

    @Test fun defaultsAreUniqueAndFarmCompletesWithoutSetup() {
        val profiles = QuickProfile.defaults
        assertEquals(profiles.size, profiles.distinctBy { it.id }.size)
        val farm = profiles.filterIsInstance<QuickProfile.Sandbox>().single()
        val run = farm.plan.execute(FarmState())
        assertNull(run.failure)
        assertEquals(farm.plan.actions.size, run.completed)
        assertEquals(10, run.state.coins)
    }

    @Test fun onlyRunnableSavedWorkflowsAreOfferedAndNoNodesAreSilentlyDropped() {
        val plant = FlowNode.Action(FarmAction.PLANT)
        val repeat = FlowNode.Repeat(2, listOf(plant))
        val ok = FlowProfile("farm", "Test", nodes = listOf(repeat))
        val list = listOf(ok, ok.copy(id = "invalid", name = ""),
            ok.copy(id = "empty", nodes = emptyList()),
            ok.copy(id = "observe", mode = FlowMode.OBSERVE_ONLY, nodes = listOf(FlowNode.Detect("id"))),
            ok.copy(id = "wait", nodes = listOf(plant, FlowNode.Wait(100))),
            ok.copy(id = "tap", nodes = listOf(FlowNode.Tap(0, 1), plant)),
            ok.copy(id = "unknown", nodes = listOf(plant, FlowNode.Detect("id"))),
            ok.copy(id = "fails", nodes = listOf(FlowNode.Action(FarmAction.HARVEST))),
            ok.copy(id = "long", nodes = List(13) { FlowNode.Action(FarmAction.WAIT) }))
        val saved = QuickProfile.saved(WorkflowPlan(listOf(FarmAction.SELL_EGG)), list)
        assertEquals(listOf("studio-farm"), saved.map { it.id })
        assertEquals(listOf(FarmAction.PLANT, FarmAction.PLANT), saved.single().plan.actions)
        assertTrue(QuickProfile.saved(WorkflowPlan(), emptyList()).isEmpty())
        assertEquals("saved", QuickProfile.saved(WorkflowPlan(listOf(FarmAction.PLANT)), emptyList()).single().id)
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
