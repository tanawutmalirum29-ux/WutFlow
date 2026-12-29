package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class OverlayMenuTest {
    @Test fun livePanelAllowsVisionButBlocksAnyTapOrSwipeThroughItsBounds() {
        val w = ScanBox(240, 40, 180, 240)
        fun point(x: Int) = OverlayPoint(x, 130)
        assertTrue(ControlPaths.intersects(w, listOf(listOf(point(300)))))
        assertTrue(ControlPaths.intersects(w, listOf(listOf(point(200),point(500)))))
        assertTrue(ControlPaths.intersects(w, listOf(listOf(point(201),point(239)))))
        assertFalse(ControlPaths.intersects(w, listOf(listOf(point(200),point(135)), listOf(point(460),point(532)))))
        assertFalse(ControlPaths.intersects(ScanBox(540,60,80,60), listOf(listOf(point(300)))))
    }

    @Test fun oneTopicAtATimeAndNoDebugToolsInGeneralMode() {
        val general = OverlayMenu(false)
        assertEquals(listOf(OverlayTopic.SCAN, OverlayTopic.GAME_FEATURES, OverlayTopic.AI, OverlayTopic.SETTINGS),
            general.topics)
        assertEquals(OverlayTopic.SCAN, general.topic)
        assertThrows(IllegalArgumentException::class.java) { general.select(OverlayTopic.CAPTURE) }
        assertThrows(IllegalArgumentException::class.java) { general.edit(OverlayEditor.TARGET) }
        val debug = OverlayMenu(true)
        assertEquals(OverlayTopic.CAPTURE, debug.topic)
        assertThrows(IllegalArgumentException::class.java) { debug.select(OverlayTopic.GAME_FEATURES) }
        for (topic in debug.topics + general.topics) {
            assertTrue(topic.label(true).isNotBlank() && topic.label(false).isNotBlank())
        }
    }

    @Test fun changingTabsDismissesInlineEditorsWithoutStacking() {
        val general = OverlayMenu(false)
        general.select(OverlayTopic.GAME_FEATURES)
        general.edit(OverlayEditor.WHEAT)
        general.select(OverlayTopic.SETTINGS)
        assertNull(general.editor)
        general.edit(OverlayEditor.TITLE)
        general.dismissEditor()
        assertEquals(OverlayTopic.SETTINGS, general.topic)
        assertNull(general.editor)

        val debug = OverlayMenu(true)
        debug.select(OverlayTopic.TOOLS)
        debug.edit(OverlayEditor.TARGET)
        debug.select(OverlayTopic.AI)
        assertNull(debug.editor)
        assertEquals(OverlayTopic.AI, debug.topic)
    }

    @Test fun everyTopicLivesInOneOfTheTwoMenus() {
        val available = (OverlayMenu(false).topics + OverlayMenu(true).topics).toSet()
        assertEquals(OverlayTopic.entries.toSet(), available)
        assertEquals(6, available.size)
    }

    @Test fun titlesAreSingleLineAndBlankResetsToBrand() {
        assertEquals("WutFlow", overlayTitle(" \n\t"))
        assertEquals("ฟาร์ม 01", overlayTitle("  ฟาร์ม\n 01  "))
    }
}
