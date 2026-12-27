package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class LivePlotMeasurementTest {
    @Test fun actualScreenOriginMattersForCaptureCoordinates() {
        val viewport = LivePlotViewport(1080, 1920, 0, 80, 1080, 1760)
        val point = viewport.fromScreen(540, 960)
        assertEquals(CalibrationPoint(500_000, 500_000), point)
        assertEquals(OverlayPoint(540, 960), viewport.pixel(point))
        assertEquals(OverlayPoint(540, 880), viewport.local(point))
        assertEquals(OverlayPoint(0, 80), viewport.pixel(viewport.fromScreen(-50, -50)))
        assertEquals(OverlayPoint(1079, 1839), viewport.pixel(viewport.fromScreen(5000, 5000)))
    }

    @Test fun normalizedCoordinatesProjectAcrossRotation() {
        val p = CalibrationPoint(250_000, 750_000)
        val portrait = LivePlotViewport(1000, 2000, 0, 50, 1000, 1850)
        val landscape = LivePlotViewport(2000, 1000, 80, 0, 1840, 950)
        assertEquals(OverlayPoint(250, 1500), portrait.pixel(p))
        assertEquals(OverlayPoint(500, 750), landscape.pixel(p))
        assertEquals(OverlayPoint(420, 750), landscape.local(p))
        assertEquals(p, landscape.fromScreen(500, 750))
    }

    @Test fun onePlotMeasurementExportsExactBoundsAndAllFourCoordinates() {
        val viewport = LivePlotViewport(1000, 2000, 0, 0, 1000, 2000)
        val quad = CalibrationQuad(listOf(
            viewport.fromScreen(400, 800), viewport.fromScreen(460, 820),
            viewport.fromScreen(440, 860), viewport.fromScreen(380, 840)
        ))
        val result = LivePlotMeasurement(viewport, quad)
        assertEquals(380, result.left)
        assertEquals(800, result.top)
        assertEquals(80, result.width)
        assertEquals(60, result.height)
        val json = result.json()
        assertTrue(json.contains("\"widthPx\":1000,\"heightPx\":2000"))
        assertTrue(json.contains("\"x\":380,\"y\":800,\"width\":80,\"height\":60"))
        assertTrue(json.contains("\"index\":1,\"xPx\":400,\"yPx\":800,\"xNormalized\":0.400000,\"yNormalized\":0.400000"))
        assertEquals(4, Regex("\"index\":").findAll(json).count())
        assertTrue(result.description(false).contains("Screen 1000 × 2000 px"))
    }

    @Test fun crossedOutlineCannotBeSavedAndResetRestoresConvexShape() {
        val viewport = LivePlotViewport(1080, 1920, 0, 80, 1080, 1760)
        val initial = viewport.defaultPlot()
        assertTrue(LivePlotMeasurement(viewport, initial).valid)
        val corners = initial.corners
        val crossed = CalibrationQuad(listOf(corners[0], corners[2], corners[1], corners[3]))
        assertFalse(LivePlotMeasurement(viewport, crossed).valid)
        assertTrue(LivePlotMeasurement(viewport, crossed).json().contains("\"valid\":false"))
    }
}
