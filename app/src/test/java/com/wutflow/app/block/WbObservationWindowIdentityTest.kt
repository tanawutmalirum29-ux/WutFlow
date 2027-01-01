package com.wutflow.app.block

import org.junit.Assert.*
import org.junit.Test

class WbObservationWindowIdentityTest {
    private val g=WbGeometry("com.block.juggle",720,1280,0,WbRect(0.0,0.0,1.0,1.0))
    @Test fun sameVerifiedGameKeepsMovieOwnerDuringOwnGhostWindowEvents(){
        val tracker=WbObservationWindowIdentity()
        val movieTarget=tracker.observe(42,g)
        assertTrue(tracker.active)
        // Legacy global accessibility window epoch changes as ghost is
        // added/updated/hidden; verified app window stays unchanged.
        repeat(100){assertEquals(movieTarget,tracker.observe(42,g))}
        assertTrue(movieTarget>Int.MAX_VALUE.toLong()) // distinct gesture namespace
    }
    @Test fun foreignForegroundOrServiceLossInvalidatesEvenSameWindowOnReturn(){
        val tracker=WbObservationWindowIdentity()
        val original=tracker.observe(42,g)
        tracker.invalidate()
        assertFalse(tracker.active)
        assertNotEquals(original,tracker.observe(42,g))
    }
    @Test fun differentApplicationWindowOrGeometryInvalidatesRecordingIdentity(){
        val tracker=WbObservationWindowIdentity()
        val a=tracker.observe(42,g)
        val b=tracker.observe(43,g)
        val c=tracker.observe(43,g.copy(rotation=1))
        assertNotEquals(a,b);assertNotEquals(b,c)
        // Returning to previous geometry is a new identity, not old authority.
        assertNotEquals(b,tracker.observe(43,g))
    }
}
