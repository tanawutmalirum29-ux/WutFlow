package com.wutflow.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecordingTraceTest {
    @Test fun onlyRecordedSessionsCaptureBoundedTimeline(){
        var time=100L
        val disabled=RecordingTrace(false){error("Disabled trace must not read clock")}
        disabled.event("scan",1); disabled.settings(JSONObject().put("mode","SCAN"))
        assertEquals(0,JSONObject(disabled.snapshot()).getJSONArray("events").length())
        val t=RecordingTrace(true){time}
        t.settings(JSONObject().put("mode","PLANTING"))
        time=350;t.recordingStarted()
        time=700;t.event("select_plot",7,JSONObject().put("slot","field-07"))
        time=800;t.event("crop_observation",7,JSONObject().put("state","MATURE").put("crop","crop.corn"))
        time=1000;t.event("harvest",7,JSONObject().put("count",4))
        val report=JSONObject(t.snapshot())
        assertEquals(250L,report.getLong("recording_offset_ms"))
        assertEquals("PLANTING",report.getJSONObject("settings").getString("mode"))
        val events=report.getJSONArray("events")
        assertEquals(4,events.length())
        assertEquals(600L,events.getJSONObject(1).getLong("t_ms"))
        assertEquals("harvest",events.getJSONObject(3).getString("type"))
        repeat(3000){time++;t.event("progress",7,JSONObject().put("status","x".repeat(120)))}
        val text=t.snapshot()
        val bounded=JSONObject(text)
        assertTrue(text.toByteArray().size<=RecordingTrace.MAX_BYTES)
        assertTrue(bounded.getInt("dropped_events")>0)
        assertEquals("PLANTING",bounded.getJSONObject("settings").getString("mode"))
    }
}
