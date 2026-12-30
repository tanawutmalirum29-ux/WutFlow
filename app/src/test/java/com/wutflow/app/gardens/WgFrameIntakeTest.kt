package com.wutflow.app.gardens
import org.junit.Assert.*
import org.junit.Test
class WgFrameIntakeTest {
    @Test fun firstSlowFrameDoesNotPermanentlyPauseAndFreshFrameResets() {
        val gate=WgFrameIntake()
        assertEquals("stale",WgFrameIntake.issue(1001,20,0,true,true));assertFalse(gate.reject())
        assertNull(WgFrameIntake.issue(999,21,20,true,true));gate.accepted();assertEquals(0,gate.consecutive)
        repeat(7){assertFalse(gate.reject())};assertTrue(gate.reject())
        gate.accepted();assertEquals(0,gate.consecutive)
    }
    @Test fun unchangedFreshnessAndWindowRequirements() {
        assertEquals("stale",WgFrameIntake.issue(1001,21,20,true,true))
        assertEquals("duplicate",WgFrameIntake.issue(10,20,20,true,true))
        assertEquals("window_changed",WgFrameIntake.issue(10,21,20,true,false))
        assertEquals("dimensions_changed",WgFrameIntake.issue(10,21,20,false,true))
        assertNull(WgFrameIntake.issue(1000,21,20,true,true))
    }
}
