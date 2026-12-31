package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolClipTraceTest {
    @Test fun trimmingRollsAlsoDropsDependentExamplesOnlyFromTheSharedShot() {
        val trace=PoolClipTrace()
        val shot=JSONObject().put("id","early")
            .put("roll_predictions",JSONArray().put(JSONObject().put("ball",0).put("status","MEASURED")))
            .put("physics_session","session").put("physics_expert_outputs",2)
            .put("physics_examples",JSONArray().put(JSONObject().put("ball",0).put("kind","DRAG")))
        trace.shot(shot,0)
        repeat(10) { i ->
            trace.shot(JSONObject().put("id","later-$i").put("roll_predictions","x".repeat(6000)),i*1000L+1)
        }
        trace.shot(shot,12000)
        val rows=trace.finish(JSONObject()).getJSONArray("shot_records")
        assertEquals(12,rows.length())
        for (key in listOf("roll_predictions","physics_session","physics_examples","physics_expert_outputs")) {
            assertFalse(rows.getJSONObject(0).has(key))
            assertTrue(shot.has(key))
            assertTrue(rows.getJSONObject(11).has(key))
        }
    }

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

    @Test fun longSessionReclaimsPathsBeforeDiscardingLaterForecasts() {
        val trace=PoolClipTrace()
        val forecast=JSONObject().put("end",JSONArray().put(JSONArray(listOf(0,.8,.6,.03))))
            .put("motion",JSONObject().put("paths","x".repeat(1400)))
        val result=JSONObject().put("balls",JSONArray().put(JSONArray(listOf(0,.7,.5,.03,.98))))
        repeat(46) { i ->
            val shot=JSONObject().put("id","shot-$i").put("forecast",forecast)
                .put("actual_results",result).put("roll_predictions","x".repeat(if (i==0) 9000 else 2000))
            trace.shot(shot,i*15000L)
        }
        val item=trace.finish(JSONObject())
        val shots=item.getJSONArray("shot_records")
        assertEquals(46,shots.length())
        assertEquals(0,item.getInt("omitted_shot_details"))
        assertTrue(shots.toString().toByteArray().size<=59_000)
        for (i in 0 until shots.length()) {
            val row=shots.getJSONObject(i)
            assertEquals("shot-$i",row.getString("id"))
            assertEquals(i*15000L,row.getLong("t_ms"))
            assertTrue(row.getJSONObject("forecast").has("end"))
            assertTrue(row.getJSONObject("actual_results").has("balls"))
        }
        assertFalse(shots.getJSONObject(0).getJSONObject("forecast").has("motion"))
        assertTrue(forecast.has("motion"))
    }
}
