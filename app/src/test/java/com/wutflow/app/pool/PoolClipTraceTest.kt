package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolClipTraceTest {
    @Test fun longRecordingKeepsOneReportWithFirstAndLastFrame() {
        val t=PoolClipTrace()
        repeat(5000) { i ->
            t.frame(i.toLong(),i*100L,JSONObject().put("evidence","x".repeat(700)),
                JSONArray().put("OK"),JSONObject().put("state","TRACK"))
            if(i%1000==0) t.shot(JSONObject().put("id","shot-$i").put("stroke",JSONObject().put("pull",.5)),i*100L)
        }
        val data=t.finish(JSONObject())
        val frames=data.getJSONArray("frames")
        val indices=data.getJSONArray("frame_indices")
        assertEquals(5000L,data.getLong("captured_frames"))
        assertTrue(frames.length()<5000)
        assertEquals(frames.length(),data.getJSONArray("diagnostics").length())
        assertEquals(frames.length(),data.getJSONArray("decisions").length())
        assertEquals(0L,indices.getLong(0))
        assertEquals(4999L,indices.getLong(indices.length()-1))
        assertEquals(499900L,frames.getJSONArray(frames.length()-1).getLong(0))
        assertEquals(5,data.getJSONArray("shot_records").length())
        assertTrue(data.toString().toByteArray().size<198000)
    }
}
