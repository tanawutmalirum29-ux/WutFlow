package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolClipTraceTest {
    @Test fun resultOnlyScoresTheCueWhenItWasTrackedThroughToRest() {
        fun cue(x:Double)=JSONObject().put("balls",JSONArray().put(JSONArray(listOf(0,x,.4,.03,.94))))
        val log=WpEventLog(100)
        val shot=JSONObject().put("observations",cue(.4)).put("potted",JSONArray())
        log.result(10,shot)
        shot.put("actual_results",cue(.6))
        log.result(20,shot)
        shot.put("forecast",JSONObject().put("lead_ms",90).put("potted",JSONArray())
            .put("end",JSONArray().put(JSONArray(listOf(0,.55,.4,.03)))))
        log.result(30,shot)
        shot.put("stroke",JSONObject().put("cue_continuous",true).put("samples",4))
        log.result(40,shot)
        shot.put("actual_results",cue(.56))
        log.result(50,shot)
        val item=JSONObject()
        log.finish(item)
        val results=item.getJSONObject("wp_events").getJSONArray("entries")
        assertEquals(listOf("NO_STOP","NO_FORECAST","UNSCORED","CUE_MISS","CUE_STOP"),
            (0 until results.length()).map { results.getJSONObject(it).getString("code") })
        assertFalse(results.getJSONObject(2).has("cue_error_h"))
        assertEquals(.1,results.getJSONObject(3).getDouble("cue_error_h"),1e-6)
        assertEquals(5,results.getJSONObject(4).getInt("shot_index"))
        assertEquals(50,results.getJSONObject(4).getInt("t_ms"))
    }

    @Test fun transitionsUseTheVideoClockAndPreserveFailureContextBetweenSamples() {
        val log=WpEventLog(1000L)
        val a=PoolAssistAim()
        a.requestManual(1010L)
        log.assist(a.traceState(1010L))
        log.assist(a.traceState(1015L))
        log.notice(999L,"SYSTEM","ก่อนเริ่ม")
        a.fail("รอภาพโต๊ะใหม่")
        log.assist(a.traceState(1040L))
        // Vision and panel events can arrive out of order.
        repeat(2) { log.notice(1020L+it,"VISION",FrameIssue.CUE.label,"CUE") }
        repeat(2) { log.notice(1100L+it,"SHOT","ส่งคำสั่ง W",power=50) }
        val report=PoolClipTrace().finish(JSONObject(),events=log).getJSONObject("wp_events")
        assertEquals(5,report.getInt("count"))
        assertEquals(0,report.getInt("omitted"))
        val entries=report.getJSONArray("entries")
        assertEquals(listOf(10L,20L,40L,100L,101L),(0 until entries.length()).map { entries.getJSONObject(it).getLong("t_ms") })
        assertFalse(entries.getJSONObject(0).has("at_ms"))
        assertEquals("CUE",entries.getJSONObject(1).getString("code"))
        val failure=entries.getJSONObject(2)
        assertEquals("ACQUIRING",failure.getString("from_state"))
        assertEquals("FAILED",failure.getString("assist_state"))
        assertEquals("รอภาพโต๊ะใหม่",failure.getString("label"))
        assertEquals(50,entries.getJSONObject(4).getInt("power_pct"))
        assertFalse(PoolClipTrace().finish(JSONObject()).has("wp_events"))
    }

    @Test fun gaugeFlickerDoesNotDisplaceAnEarlierFailure() {
        val a=PoolAssistAim()
        val log=WpEventLog(0)
        a.requestManual(1)
        a.fail("รอภาพโต๊ะใหม่")
        log.assist(a.traceState(2))
        repeat(2000) { log.notice(3L+it,"POWER",if(it%2==0)"พร้อม" else "ค้าง",power=50) }
        val item=JSONObject()
        log.finish(item)
        val events=item.getJSONObject("wp_events")
        assertTrue(events.getInt("omitted")>0)
        assertEquals("FAILED",events.getJSONArray("entries").getJSONObject(0).getString("assist_state"))
    }

    @Test fun boundedEventLogCountsDroppedEntriesAndKeepsShotAndVideoCoverage() {
        val trace=PoolClipTrace()
        val log=WpEventLog(0)
        repeat(5000) { i ->
            log.notice(i.toLong(),"SHOT","ส่งคำสั่ง W",power=50)
            trace.frame(i.toLong(),i.toLong(),JSONObject().put("evidence","x".repeat(180)),JSONArray().put("OK"),null)
        }
        trace.shot(JSONObject().put("id","shot"),123)
        val item=trace.finish(JSONObject(),events=log)
        val report=item.getJSONObject("wp_events")
        val entries=report.getJSONArray("entries")
        val omitted=report.getInt("omitted")
        assertTrue(omitted>0)
        assertEquals(5000,report.getInt("count"))
        assertEquals(5000,entries.length()+omitted)
        assertEquals(4999,entries.getJSONObject(entries.length()-1).getInt("t_ms"))
        assertEquals(1,item.getJSONArray("shot_records").length())
        val indexes=item.getJSONArray("frame_indices")
        assertEquals(0,indexes.getInt(0))
        assertEquals(4999,indexes.getInt(indexes.length()-1))
        assertTrue(item.toString().toByteArray().size<198000)
    }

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
