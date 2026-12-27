package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class WorkflowPlanTest {
    @Test fun planDryRunAndStopOnFailure() {
        val plan = WorkflowPlan(listOf(FarmAction.PLANT, FarmAction.HARVEST, FarmAction.WAIT))
        val original = FarmState()
        val run = plan.execute(original)
        assertEquals(1, run.completed)
        assertEquals(FarmMessage.NO_RIPE_PLOT, run.failure)
        assertEquals(6, original.wheat)
        assertEquals(5, run.state.wheat)
    }
    @Test fun boundedAndRoundTrips() {
        var plan = WorkflowPlan()
        repeat(100) { plan = plan.append(FarmAction.WAIT) }
        assertEquals(12, plan.actions.size)
        assertEquals(plan, WorkflowPlan.decode(plan.encode()))
        assertEquals(11, plan.undo().actions.size)
        assertNull(WorkflowPlan.decode("UNKNOWN"))
        assertNull(WorkflowPlan.decode(List(13) { "WAIT" }.joinToString(",")))
    }
}
