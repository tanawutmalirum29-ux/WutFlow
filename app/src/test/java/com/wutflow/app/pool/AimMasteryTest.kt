package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AimMasteryTest {
    private var number=0
    private fun row(b:Int,ms:Long=1000,drags:Int=1,error:Double=.05,status:String="LOCKED"):JSONObject {
        val magnitude=if(b%18==17)179.0 else (b%18+1)*10.0
        val signed=if(b<18)magnitude else -magnitude
        return JSONObject().put("round",++number).put("goal_deg",180.0).put("before_deg",180.0-signed)
            .put("actual_deg",180.0+error).put("error_deg",error).put("elapsed_ms",ms)
            .put("drags",drags).put("parts",drags).put("status",status)
    }
    private fun block(m:AimMastery,bad:Int=-1,slow:Int=1,multi:Int=3) {
        repeat(36){b->m.record(b,false,row(b,if(b<slow)4100 else 1000,if(b<multi)2 else 1,
            if(b==bad).3 else .05),50.0)}
    }
    @Test fun graduatesAtThirdConsecutiveCompleteBlockNotWarmupOrExtra() {
        val m=AimMastery()
        m.record(null,false,row(0),12.0)
        repeat(20){m.record(0,true,row(0),12.0)}
        block(m);assertEquals(1,m.streak)
        block(m);assertEquals(2,m.streak);assertFalse(m.complete)
        repeat(35){b->m.record(b,false,row(b),12.0)}
        assertFalse(m.complete)
        m.record(35,false,row(35),12.0)
        assertTrue(m.complete);assertEquals(3,m.streak)
        assertEquals(3,m.evidence().length())
        assertEquals(36,m.evidence().getJSONArray(2).length())
    }
    @Test fun failedOrWrongAngleOrSlowOrMultiDragBlockResetsOnlyStreak() {
        val m=AimMastery()
        block(m);block(m,bad=7);assertEquals(0,m.streak)
        block(m);block(m,slow=2);assertEquals(0,m.streak)
        block(m);block(m,multi=4);assertEquals(0,m.streak)
        block(m);repeat(36){b->m.record(b,false,row((b+1)%36),10.0)}
        assertEquals(0,m.streak)
        block(m);block(m);block(m);assertTrue(m.complete)
        assertEquals(11,m.evaluated)
    }
    @Test fun alignedWithoutRotationAndCancelledCannotGraduate() {
        val m=AimMastery()
        block(m)
        repeat(36){b->m.record(b,false,row(b,drags=0,status="ALIGNED"),0.0)}
        assertEquals(0,m.streak)
        block(m)
        m.record(2,true,row(2,status="FAILED"),12.0)
        assertEquals(0,m.streak)
        block(m);m.restart();assertEquals(0,m.streak);assertFalse(m.complete)
    }
}
