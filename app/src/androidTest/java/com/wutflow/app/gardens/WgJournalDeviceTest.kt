package com.wutflow.app.gardens

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WgJournalDeviceTest {
    @Test fun startupRejectionIsVisibleEvenWithoutAnyObservation() {
        var now=1000L
        val journal=WgActionJournal{now}
        journal.configureRecording(true);journal.recordingStarted()
        now+=700;journal.recordRuntime("recording_warmup","fresh frame after recorder start")
        now+=700;journal.recordRuntime("after_read","stale",1301L,1)
        now+=700;journal.recordRuntime("pause","WG receive timeout")
        val root=JSONObject(journal.recordingFinished())
        val events=root.getJSONArray("events")
        val list=(0 until events.length()).map{events.getJSONObject(it)}
        val runtime=list.filter{it.getString("type")=="wg_runtime"}.map{it.getJSONObject("data")}
        assertEquals(listOf("recording_warmup","after_read","pause"),runtime.map{it.getString("phase")})
        assertEquals(1301L,runtime[1].getLong("age_ms"));assertEquals(1,runtime[1].getInt("consecutive"))
        assertFalse(list.any{it.getString("type")=="wg_dispatch"})
    }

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
