package com.wutflow.app.gardens

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WgJournalDeviceTest {
    @Test fun privateTraceLabelsActualDispatchedPixelsInSharedRecordingSchema() {
        val journal=WgActionJournal()
        journal.configureRecording(false)
        journal.recordingStarted()
        val p=WgPoint(.5,.6)
        val bounds=WgBounds(.4,.5,.6,.7)
        val first=WgObservation(1,WgEngine.PACKAGE,WgScene.HOME,.99,
            mapOf(WgControl.START to p),stable=true,controlBounds=mapOf(WgControl.START to bounds))
        journal.recordObservation(first,128,128)
        journal.recordDispatch(first,WgAction.Tap(p,WgControl.START),listOf(WgPixel(64,76)),128,128)
        journal.recordResult(true,"Android callback completed")
        journal.recordObservation(first.copy(frameId=2,scene=WgScene.LEVEL_PREP),128,128)
        val root=JSONObject(journal.recordingFinished())
        assertEquals("gardenscapes",root.getJSONObject("settings").getString("game_id"))
        assertEquals("WG_SESSION",root.getJSONObject("settings").getString("mode"))
        val events=root.getJSONArray("events")
        val data=(0 until events.length()).map { events.getJSONObject(it) }.associateBy { it.getString("type") }
        assertEquals(64,data.getValue("wg_gesture_result").getJSONObject("data")
            .getJSONArray("completedDispatchPixels").getJSONObject(0).getInt("x"))
        assertEquals(2L,data.getValue("wg_next_observation").getJSONObject("data").getLong("frameId"))
        assertEquals("pending",data.getValue("wg_dispatch").getJSONObject("data").getString("gestureResult"))
        assertFalse(root.toString().contains("before-1.jpg"))
    }
}
