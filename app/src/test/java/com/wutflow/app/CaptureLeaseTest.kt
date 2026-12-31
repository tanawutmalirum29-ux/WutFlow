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

    @Test fun captureModeBelongsToConsentNotLaterRequest() {
        val lease=CaptureLease()
        val debug=lease.reserve(CaptureMode.DEBUG)!!
        assertNull(lease.reserve(CaptureMode.NORMAL))
        assertNull(lease.claimMode(debug+1))
        assertEquals(CaptureMode.DEBUG,lease.claimMode(debug))
        assertNull(lease.claimMode(debug))
        assertTrue(lease.releaseActive(debug))
        val normal=lease.reserve()!!
        assertEquals(CaptureMode.NORMAL,lease.claimMode(normal))
    }
    @Test fun cancelledDebugConsentCannotLeakIntoNewNormalCapture() {
        val lease=CaptureLease()
        val debug=lease.reserve(CaptureMode.DEBUG)!!
        assertTrue(lease.cancelPending())
        val normal=lease.reserve()!!
        assertNull(lease.claimMode(debug))
        assertFalse(lease.releasePending(debug))
        assertEquals(CaptureMode.NORMAL,lease.claimMode(normal))
    }
    @Test fun repeatedShotsCanAlternateModesWithoutRetainingTheFirstLease() {
        val lease = CaptureLease()
        val normal = lease.reserve(CaptureMode.NORMAL)!!
        assertEquals(CaptureMode.NORMAL,lease.claimMode(normal))
        assertTrue(lease.releaseActive(normal))
        assertFalse(lease.inProgress)
        val debug = lease.reserve(CaptureMode.DEBUG)!!
        assertEquals(CaptureMode.DEBUG,lease.claimMode(debug))
        assertFalse(lease.releaseActive(normal))
        assertNull(lease.reserve())
        assertTrue(lease.releaseActive(debug))
        val next = lease.reserve(CaptureMode.NORMAL)!!
        assertNotEquals(normal,next)
        assertEquals(CaptureMode.NORMAL,lease.claimMode(next))
        assertTrue(lease.releaseActive(next))
    }
    @Test fun pendingShotCanBeCancelledBeforeServiceReceivesIt() {
        val lease = CaptureLease()
        val shot = lease.reserve(CaptureMode.DEBUG)!!
        assertTrue(lease.cancelPending())
        assertNull(lease.claimMode(shot))
        val next = lease.reserve(CaptureMode.NORMAL)!!
        assertFalse(lease.releasePending(shot))
        assertTrue(lease.isPending(next))
    }
    @Test fun gardensConsentCannotBeReusedForOtherGames() {
        val lease=CaptureLease()
        val wg=lease.reserve(CaptureMode.GARDENS)!!
        assertNull(lease.reserve(CaptureMode.POOL))
        assertEquals(CaptureMode.GARDENS,lease.claimMode(wg))
        assertTrue(lease.releaseActive(wg))
        val wp=lease.reserve(CaptureMode.POOL)!!
        assertNull(lease.claimMode(wg))
        assertFalse(lease.releasePending(wg))
        assertEquals(CaptureMode.POOL,lease.claimMode(wp))
        assertTrue(lease.releaseActive(wp))
        val wf=lease.reserve(CaptureMode.HARVEST)!!
        assertEquals(CaptureMode.HARVEST,lease.claimMode(wf))
    }
    @Test fun wbConsentIsExclusiveAndCannotClaimAsAnotherGame() {
        val lease=CaptureLease()
        val wb=lease.reserve(CaptureMode.BLOCK)!!
        assertNull(lease.reserve(CaptureMode.GARDENS))
        assertEquals(CaptureMode.BLOCK,lease.claimMode(wb))
        assertTrue(lease.releaseActive(wb))
        val wp=lease.reserve(CaptureMode.POOL)!!
        assertNull(lease.claimMode(wb))
        assertEquals(CaptureMode.POOL,lease.claimMode(wp))
    }
    @Test fun debugFilesAreExcludedFromAnalysisEvenAfterPublish() {
        assertEquals("",CaptureMode.NORMAL.suffix)
        assertEquals("-debug",CaptureMode.DEBUG.suffix)
        assertTrue(CaptureMode.analysisEligible("1700-abc.png"))
        assertFalse(CaptureMode.analysisEligible("1700-abc-debug.png"))
        assertFalse(CaptureMode.analysisEligible("1700-abc-debug.png.pending"))
        assertFalse(CaptureMode.analysisEligible("1700-abc.png.pending"))
        assertTrue(CaptureMode.isDebugFilename("1700-abc-debug.png"))
        assertTrue(CaptureMode.isDebugFilename("1700-abc-debug.png.pending"))
        assertFalse(CaptureMode.isDebugFilename("1700-abc.png"))
    }
}
