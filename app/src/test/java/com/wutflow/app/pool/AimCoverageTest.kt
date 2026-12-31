package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AimCoverageTest {
    @Test fun everyBlockCovers36SignedOffsetsIncludingBothBackTurns() {
        val c=AimCoverage(JSONObject(),AimLesson.BALL)
        val expected=((1..17).map{it*10.0}+179.0).flatMap{listOf(it,-it)}.toSet()
        repeat(4) {
            val offsets=List(36){c.offset()}
            assertEquals(expected,offsets.toSet())
            assertEquals(36,offsets.map { AimCoverage.band(-it) }.toSet().size)
        }
    }

    @Test fun weakBackAngleGetsOneExtraOnlyAfterFullCoverage() {
        val memory=JSONObject()
        val c=AimCoverage(memory,AimLesson.BALL)
        c.record(179.0,0.0,"FAILED",6500,2,370.0,null)
        c.record(20.0,0.0,"LOCKED",1200,1,80.0,.08)
        repeat(36){c.offset()}
        assertEquals(179.0,c.offset(),0.0) // initial angle +179 -> negative rotation
        assertEquals(36,List(36){c.offset()}.toSet().size)
        val stats=memory.getJSONObject("coverage_v2").getJSONObject("BALL")
        val rear=stats.getJSONObject("35")
        assertEquals(1,rear.getInt("attempts"))
        assertEquals(0,rear.getInt("success"))
        assertEquals(370.0,rear.getDouble("mean_px"),.001)
        assertEquals(6500,rear.getInt("mean_ms"))
        assertFalse(rear.has("mean_error_deg"))
        val saved=c.summary()
        c.record(120.0,0.0,"CANCELLED",1000,0,0.0,null)
        assertEquals(saved,c.summary())
        assertEquals(saved,AimCoverage(JSONObject(memory.toString()),AimLesson.BALL).summary())
        assertEquals("มุม 0/36 • สำเร็จ 0/0",AimCoverage(memory,AimLesson.POCKET).summary())
    }

    @Test fun healthyBinsDoNotInsertExtraRepetitions() {
        val c=AimCoverage(JSONObject(),AimLesson.POCKET)
        repeat(36){i ->
            val off=c.offset()
            c.record((off+360)%360,0.0,"LOCKED",1400,1,80.0,.02)
        }
        val next=List(36){c.offset()}
        assertEquals(36,next.toSet().size)
        assertEquals("มุม 36/36 • สำเร็จ 36/36",c.summary())
    }
}
