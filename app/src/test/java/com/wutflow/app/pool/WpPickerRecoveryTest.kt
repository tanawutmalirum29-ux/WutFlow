package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

/** The measured two-ball layout in the 17.264-second WP 1.3.4 clip.
 * The third contour and timing injection are controlled regression cases;
 * the original JSON did not preserve the reference's extra disk. */
class WpPickerRecoveryTest {
    private val screen=LabScreen(1024,576,1024,576)
    private val cue=Reading(0,V(.67009*2,.10797),.0295,.98)
    private val target=Reading(null,V(.26059*2,.37532),.0295,.35,tint=3)
    private val ring=V(.29027*2,.39984)
    private val holes=listOf(V(-.0101*2,-.02147),V(.49973*2,-.03805),V(1.00972*2,-.02066),
        V(-.01004*2,1.02171),V(.4997*2,1.03775),V(1.00385*2,1.01542))
    private val board=Detection(Bounds(122,136,901,525),holes,listOf(cue,target),
        Indicators(159.1154613853846,158.9822680312684,ring,meter=Bounds(39,195,43,474),pull=0.0),positionsOnly=true)
    private val a=PoolAssistAim()
    private fun frame(at:Long,d:Detection=board)=AssistFrame(screen,at,d,true,true,true)
    private fun tap(p:V,at:Long)=a.tap(screen.project(GuideInk.pixel(board.table,p)),at)
    private fun open(d:Detection) {
        a.start(frame(1000,d),50,1000)
        assertEquals(PoolAssistAim.State.SELECT_BALL,a.state)
        tap(target.center,1000)
        assertEquals(PoolAssistAim.State.SELECT_POCKET,a.state)
        assertNull(a.preparation)
    }
    private fun read(at:Long,d:Detection=board,signal:PoolTurnGuard.Signal=PoolTurnGuard.Signal.UNKNOWN) {
        // No game gesture may be dispatched while selecting/recovering.
        assertNull(a.observe(frame(at,d),signal,at))
    }
    @Test fun leftControlIsTheStationarySignalWhilePullAndPlacementBlockRotation() {
        assertTrue(board.ui.manualAimRest())
        assertFalse(board.ui.copy(meter=null).manualAimRest())
        assertFalse(board.ui.copy(pull=.10).manualAimRest())
        assertFalse(board.ui.copy(placing=true).manualAimRest())
    }
    @Test fun whenLeftControlDisappearsTheOldNominationIsNotReused() {
        open(board)
        read(1200,board.copy(ui=board.ui.copy(meter=null)))
        assertEquals(PoolAssistAim.State.SELECT_BALL,a.state)
        assertNull(a.ball); assertNull(a.work)
        read(1400); read(1550)
        assertEquals(PoolAssistAim.State.SELECT_BALL,a.state)
        assertNull(a.work)
    }
    @Test fun disappearingContactContourWaitsAndConsumesOnlyExplicitPocketTap() {
        val extra=Reading(null,ring,.0295,.35)
        val reference=board.copy(balls=board.balls+extra)
        assertTrue(frame(1000,reference).pickerContactRefit(frame(1200),target))
        open(reference)
        read(1200)
        assertEquals("BALL_COUNT",a.traceState(1200).getString("reason"))
        tap(holes[0],1250)
        assertNull(a.work)
        read(1842)
        assertNull(a.work)
        read(2000)
        assertEquals(PoolAssistAim.State.CALCULATING,a.state)
        assertEquals(0,requireNotNull(a.work).pocket)
        assertEquals(1,requireNotNull(a.work).target)
        assertEquals(2,requireNotNull(a.work).frame.balls.size)
        assertTrue(a.blocksShot)
        assertNull(a.turnFrame)
    }
    @Test fun a873msGapDoesNotDropTheNominationOrUseTheOldFrame() {
        open(board)
        a.checkTime(1700)
        tap(holes[4],1750)
        assertNull(a.work)
        read(1873)
        assertNull(a.work)
        read(1873) // duplicate cannot be independent evidence
        assertNull(a.work)
        read(2023)
        // The duplicate causes the two-frame candidate to restart; allow
        // one more real sample if needed, but never a stale one.
        if(a.work==null)read(2183)
        assertEquals(PoolAssistAim.State.CALCULATING,a.state)
        assertEquals(4,requireNotNull(a.work).pocket)
        assertTrue(a.blocksShot)
    }
    @Test fun missingRealBlockerCannotBeErasedByRefittingTheSelection() {
        val blocker=Reading(null,V(1.0,.70),.0295,.35,tint=2)
        val reference=board.copy(balls=board.balls+blocker)
        assertFalse(frame(1000,reference).pickerContactRefit(frame(1200),target))
        open(reference)
        read(1200)
        tap(holes[0],1250)
        read(1360)
        assertEquals(PoolAssistAim.State.SELECT_BALL,a.state)
        assertNull(a.ball)
        assertNull(a.work)
        assertTrue(a.blocksShot)
    }
    @Test fun cannotRetainAChangedCueOrProceedOnUnverifiedOrOpponentFrame() {
        open(board)
        a.checkTime(1700)
        tap(holes[4],1750)
        val moved=board.copy(balls=listOf(cue.copy(center=V(1.1,.2)),target))
        read(1873,moved)
        assertNull(a.work)
        read(2023,moved)
        assertEquals(PoolAssistAim.State.SELECT_BALL,a.state)
        assertNull(a.ball)
        assertNull(a.work)
        a.reset()
        open(board)
        read(1100,signal=PoolTurnGuard.Signal.RIGHT)
        assertEquals(PoolAssistAim.State.FAILED,a.state)
        assertNull(a.work)
        a.reset()
        open(board)
        a.checkTime(2801)
        assertEquals(PoolAssistAim.State.FAILED,a.state)
        assertNull(a.work)
    }
}
