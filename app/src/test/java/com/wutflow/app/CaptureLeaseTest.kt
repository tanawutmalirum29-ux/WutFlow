package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class CaptureLeaseTest {
    @Test fun onlyOnePendingOrActive() {
        val lease=CaptureLease()
        val token=lease.reserve()!!
        assertTrue(lease.inProgress); assertFalse(lease.active)
        assertNull(lease.reserve())
        assertTrue(lease.claim(token))
        assertTrue(lease.active); assertNull(lease.reserve())
        assertFalse(lease.releasePending(token))
        assertTrue(lease.releaseActive(token))
        assertFalse(lease.inProgress)
    }
    @Test fun staleActivityCannotReleaseNewSession() {
        val lease=CaptureLease()
        val old=lease.reserve()!!
        assertTrue(lease.cancelPending())
        val next=lease.reserve()!!
        assertNotEquals(old,next)
        assertFalse(lease.claim(old))
        assertFalse(lease.releasePending(old))
        assertTrue(lease.isPending(next))
        assertTrue(lease.claim(next))
        assertFalse(lease.releaseActive(old))
        assertTrue(lease.active)
        assertTrue(lease.releaseActive(next))
    }
    @Test fun pendingStopDoesNotReleaseActiveService() {
        val lease=CaptureLease()
        val token=lease.reserve()!!
        assertTrue(lease.claim(token))
        assertFalse(lease.cancelPending())
        assertTrue(lease.active)
        assertFalse(lease.claim(token))
        assertTrue(lease.releaseActive(token))
        assertFalse(lease.releaseActive(token))
    }
}
