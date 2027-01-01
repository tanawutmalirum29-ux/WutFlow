package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class CleanWindowPolicyTest {
    @Test fun onlyOptedInSupportedObservationUsesWindowCapture() {
        CaptureMode.entries.forEach { mode ->
            val supported=mode in setOf(CaptureMode.POOL,CaptureMode.BLOCK,CaptureMode.GARDENS,CaptureMode.HARVEST)
            assertEquals(supported,CleanWindowPolicy.eligible(34,true,mode,true))
            assertFalse(CleanWindowPolicy.eligible(33,true,mode,true))
            assertFalse(CleanWindowPolicy.eligible(35,false,mode,true))
            assertFalse(CleanWindowPolicy.eligible(35,true,mode,false))
        }
    }
    @Test fun rejectsCropOrWrongDisplaySizeRatherThanStretching() {
        val g=CleanWindowPolicy.Geometry(0,24,1080,1872,1080,1920)
        assertTrue(g.valid)
        assertTrue(g.accepts(1080,1848))
        assertFalse(g.accepts(1080,1920))
        assertFalse(g.copy(right=400).valid)
        assertFalse(g.copy(top=-1).valid)
        assertFalse(g.copy(bottom=1921).valid)
        assertFalse(g.copy(screenW=0).valid)
    }
    @Test fun acceptsLandscapeAndPortraitButNotStaleOrReorderedSnapshots() {
        val g=CleanWindowPolicy.Geometry(0,0,1920,1080,1920,1080)
        assertTrue(g.accepts(1920,1080))
        assertFalse(g.accepts(1080,1920))
        assertTrue(CleanWindowPolicy.fresh(1000,1010,1400))
        assertFalse(CleanWindowPolicy.fresh(1000,999,1010))
        assertFalse(CleanWindowPolicy.fresh(1000,1001,1501))
        assertFalse(CleanWindowPolicy.fresh(1000,1020,1010))
    }
}
