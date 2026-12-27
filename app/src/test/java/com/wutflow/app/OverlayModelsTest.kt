package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class OverlayModelsTest {
    @Test fun normalizedPositionSurvivesRotationAndSizeChange() {
        val original = OverlayPosition(.75f, .4f)
        val portrait = OverlayBounds(1000, 1800, 100, 100)
        val landscape = OverlayBounds(1800, 1000, 400, 250)
        assertEquals(OverlayPoint(675, 680), portrait.project(original))
        assertEquals(OverlayPoint(1050, 300), landscape.project(original))
        val reprojected = portrait.normalize(portrait.project(original))
        assertEquals(original.x, reprojected.x, .001f)
        assertEquals(original.y, reprojected.y, .001f)
    }
    @Test fun oversizedPanelClampsAndPreservesStoredPosition() {
        val bounds = OverlayBounds(400, 200, 420, 300)
        val old = OverlayPosition(.1f, .9f)
        assertEquals(OverlayPoint(0, 0), bounds.project(old))
        assertEquals(old, bounds.normalize(OverlayPoint(40, 30), old))
    }
    @Test fun dragClampsAndDockMovesToNearestEdge() {
        val bounds = OverlayBounds(400, 800, 56, 56)
        assertEquals(OverlayPoint(0, 744), bounds.clamp(-10, 900))
        assertEquals(OverlayPosition(0f, .4f), bounds.dock(OverlayPosition(.49f, .4f)))
        assertEquals(OverlayPosition(1f, .5f), bounds.dock(OverlayPosition(.5f, .5f)))
        assertEquals(OverlayPosition(), OverlayPosition(Float.NaN, Float.NaN).safe())
    }
    @Test fun sandboxRunPausesResumesAndStopsWithoutExternalActions() {
        val run = OverlaySandboxRun()
        val plan = WorkflowPlan(listOf(FarmAction.PLANT, FarmAction.WAIT, FarmAction.HARVEST))
        assertTrue(run.start(plan))
        run.tick()
        assertEquals(1, run.completed)
        run.pause()
        run.tick()
        assertEquals(1, run.completed)
        assertTrue(run.resume())
        run.tick()
        assertEquals(2, run.completed)
        run.stop()
        val state = run.farm
        run.tick()
        assertEquals(state, run.farm)
        assertEquals(OverlayRunStatus.STOPPED, run.status)
    }
    @Test fun sandboxStopsOnFailureAndCompletesFinitePlan() {
        val run = OverlaySandboxRun()
        assertFalse(run.start(WorkflowPlan()))
        assertTrue(run.start(WorkflowPlan(listOf(FarmAction.HARVEST, FarmAction.PLANT))))
        run.tick()
        assertEquals(OverlayRunStatus.FAILED, run.status)
        assertEquals(0, run.completed)
        assertEquals(FarmMessage.NO_RIPE_PLOT, run.failure)
        run.tick()
        assertEquals(0, run.completed)
        assertTrue(run.start(WorkflowPlan(listOf(FarmAction.PLANT))))
        run.tick()
        assertEquals(OverlayRunStatus.COMPLETE, run.status)
        assertEquals(1, run.completed)
        assertFalse(run.resume())
    }
    @Test fun captureGateSurvivesOverlayServiceLifetimeAndRejectsDuplicateConsent() {
        val gate = OverlayCaptureGate()
        gate.hold() // Capture began before W was enabled.
        assertTrue(gate.isSuspended())
        assertNull(gate.requestConsent())
        assertTrue(gate.release())
        assertFalse(gate.isSuspended())
        val consent = requireNotNull(gate.requestConsent())
        assertTrue(gate.isConsentValid(consent))
        assertNull(gate.requestConsent())
        gate.hold()
        assertFalse(gate.abandonConsent(consent))
        assertTrue(gate.isConsentValid(consent))
        assertTrue(gate.release())
        assertFalse(gate.isConsentValid(consent))
    }
    @Test fun pendingConsentTimeoutAndEmergencyInvalidateStalePicker() {
        val gate = OverlayCaptureGate()
        val first = requireNotNull(gate.requestConsent())
        assertTrue(gate.abandonConsent(first))
        assertFalse(gate.isConsentValid(first))
        val second = requireNotNull(gate.requestConsent())
        assertNotEquals(first, second)
        assertFalse(gate.release()) // Stale callback with no actual gate must not clear new request.
        assertTrue(gate.isConsentValid(second))
        gate.invalidateConsent()
        assertFalse(gate.isConsentValid(second))
        assertNotEquals(second, gate.requestConsent())
    }
    @Test fun emergencyInvalidationDoesNotExposeOngoingCapture() {
        val gate = OverlayCaptureGate()
        val token = requireNotNull(gate.requestConsent())
        gate.hold()
        gate.invalidateConsent()
        assertFalse(gate.isConsentValid(token))
        assertTrue(gate.isSuspended())
        assertNull(gate.requestConsent())
        assertTrue(gate.release())
        assertNotNull(gate.requestConsent())
    }
    @Test fun changingProfileClearsPreviousRunButNeverInterruptsActiveRun() {
        val run = OverlaySandboxRun()
        assertTrue(run.start(WorkflowPlan(listOf(FarmAction.PLANT))))
        assertFalse(run.clearFinished())
        run.pause()
        assertFalse(run.clearFinished())
        run.stop()
        assertTrue(run.clearFinished())
        assertEquals(OverlayRunStatus.IDLE, run.status)
        assertEquals(FarmState(), run.farm)
        assertEquals(0, run.completed)
        assertTrue(run.plan.actions.isEmpty())
        assertNull(run.failure)
        assertTrue(run.start(WorkflowPlan(listOf(FarmAction.PLANT))))
        run.tick()
        assertEquals(OverlayRunStatus.COMPLETE, run.status)
        assertTrue(run.clearFinished())
        assertEquals(OverlayRunStatus.IDLE, run.status)
    }
}
