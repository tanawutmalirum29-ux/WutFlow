package com.wutflow.app.block
import org.junit.Assert.*
import org.junit.Test
class WbGestureWindowIdentityTest {
    @Test fun ownOverlayChangesDoNotCreateNewEpochButForeignAndGeometryDo(){
        val g=WbGeometry("com.block.juggle",720,1280,0,WbRect(0.0,0.0,1.0,1.0))
        val t=WbGestureWindowIdentity()
        val first=t.observe(10,g,setOf(20))
        assertTrue(t.knownWindow(10));assertTrue(t.knownWindow(20));assertFalse(t.knownWindow(99))
        assertEquals(first,t.observe(10,g,setOf(21)))
        assertFalse(t.knownWindow(20));assertTrue(t.knownWindow(21))
        t.invalidate();assertFalse(t.active)
        val second=t.observe(10,g,setOf(21));assertTrue(second>first)
        assertTrue(t.observe(11,g,setOf(21))>second)
        assertTrue(t.observe(11,g.copy(rotation=1),setOf(21))>second)
    }
}
