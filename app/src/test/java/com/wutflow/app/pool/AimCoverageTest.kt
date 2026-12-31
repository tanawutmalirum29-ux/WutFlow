package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AimCoverageTest {
    @Test fun everyBlockCoversTenSignedOffsetsIncludingBothBackTurns() {
        val c=AimCoverage(JSONObject(),AimLesson.BALL)
        val expected=setOf(-179.0,-140.0,-100.0,-60.0,-20.0,20.0,60.0,100.0,140.0,179.0)
        repeat(4) {
            val offsets=List(10){c.offset()}
            assertEquals(expected,offsets.toSet())
            assertEquals(10,offsets.map { AimCoverage.band(-it) }.toSet().size)
        }
    }

    @Test fun weakBackAngleGetsOneExtraOnlyAfterFullCoverage() {
        val memory=JSONObject()
        val c=AimCoverage(memory,AimLesson.BALL)
        c.record(179.0,0.0,"FAILED",6500,2,370.0,null)
        c.record(20.0,0.0,"LOCKED",1200,1,80.0,.08)
        repeat(10){c.offset()}
        assertEquals(179.0,c.offset(),0.0) // initial angle +179 -> negative rotation
        assertEquals(10,List(10){c.offset()}.toSet().size)
        val stats=memory.getJSONObject("coverage_v1").getJSONObject("BALL")
        val rear=stats.getJSONObject("9")
        assertEquals(1,rear.getInt("attempts"))
        assertEquals(0,rear.getInt("success"))
        assertEquals(370.0,rear.getDouble("mean_px"),.001)
        assertEquals(6500,rear.getInt("mean_ms"))
        assertFalse(rear.has("mean_error_deg"))
        val saved=c.summary()
        c.record(120.0,0.0,"CANCELLED",1000,0,0.0,null)
        assertEquals(saved,c.summary())
        assertEquals(saved,AimCoverage(JSONObject(memory.toString()),AimLesson.BALL).summary())
        assertEquals("มุม 0/10 • สำเร็จ 0/0",AimCoverage(memory,AimLesson.POCKET).summary())
    }

    @Test fun healthyBinsDoNotInsertExtraRepetitions() {
        val c=AimCoverage(JSONObject(),AimLesson.POCKET)
        repeat(10){i ->
            val off=c.offset()
            c.record((off+360)%360,0.0,"LOCKED",1400,1,80.0,.02)
        }
        val next=List(10){c.offset()}
        assertEquals(10,next.toSet().size)
        assertEquals("มุม 10/10 • สำเร็จ 10/10",c.summary())
    }
}
