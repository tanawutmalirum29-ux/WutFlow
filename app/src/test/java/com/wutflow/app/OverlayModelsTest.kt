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
    @Test fun landscapeBubbleAndExpandedPanelReachRightEdgeAndKeepTheirOrientationKey() {
        val portrait = OverlayBounds(720,1280,84,84)
        val bubble = OverlayBounds(1280,720,84,84)
        val panel = OverlayBounds(1280,720,474,624)
        assertEquals("portrait",portrait.orientationKey)
        assertEquals("landscape",bubble.orientationKey)
        val right = bubble.clamp(1300,350)
        assertEquals(1196,right.x)
        val saved = bubble.normalize(right)
        assertEquals(806,panel.project(saved).x)
        assertEquals(right.x,bubble.project(panel.normalize(panel.project(saved))).x)
        assertEquals(1196,bubble.project(bubble.dock(saved)).x)
        assertEquals(0,bubble.clamp(-10,350).x)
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
}
