package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WpShotTraceTest {
    private class Sink:WpShotSink {
        val begins=mutableListOf<Long>()
        val reports=mutableListOf<JSONObject>()
        override fun begin(at:Long){begins.add(at)}
        override fun end(at:Long,report:JSONObject){reports.add(report)}
    }
    private fun shot()=JSONObject().put("failed_cases","none").put("actual_results",JSONObject())
    @Test fun waitsForLeftControlAndStartsNextShot() {
        val s=Sink();val t=WpShotTrace(s,JSONObject())
        t.boundary(1000,true,false,false,null)
        t.boundary(1200,false,true,false,null)
        t.boundary(2400,false,false,false,shot())
        assertEquals(0,s.reports.size)
        t.boundary(2500,false,false,true,null)
        assertEquals(1,s.reports.size)
        assertTrue(s.reports[0].getBoolean("confirmed"))
        t.boundary(3000,true,false,false,null)
        t.boundary(3500,false,true,false,null)
        t.boundary(4500,false,false,true,shot())
        assertEquals(listOf(1000L,3000L),s.begins)
        assertEquals(2,s.reports.size)
    }
    @Test fun gridConfirmationRequiresTheSameEvidenceAsTheJournal() {
        val sink=Sink()
        val trace=WpShotTrace(sink,JSONObject().put("grid_lab",true))
        trace.boundary(10,false,false,true,shot())
        assertFalse(sink.reports.single().getBoolean("confirmed"))
        val result=shot().put("grid_result",JSONObject()).put("stop_basis","LEFT_CONTROL")
            .put("power_action",JSONObject().put("status","MEASURED"))
        trace.boundary(20,false,false,true,result)
        assertTrue(sink.reports.last().getBoolean("confirmed"))
    }
    @Test fun uncertainAndAimRoundsStaySeparate() {
        val s=Sink();val t=WpShotTrace(s,JSONObject())
        t.boundary(1000,true,false,false,null)
        t.boundary(1200,false,true,false,null)
        t.boundary(2500,false,false,true,null)
        assertEquals("UNCONFIRMED_SHOT",s.reports.single().getString("kind"))
        assertFalse(s.reports.single().getBoolean("confirmed"))
        t.begin(3000);t.aim(3000,5000,JSONObject().put("status","FAILED"))
        assertEquals("AIM_ROUND",s.reports.last().getString("kind"))
        assertFalse(s.reports.last().getBoolean("confirmed"))
    }
}
