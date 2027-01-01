package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import com.wutflow.app.block.WbRect
import com.wutflow.app.block.simulator.*
import org.junit.Assert.*
import org.junit.Test

/** Actual image was privately replayed through vision. This fixture retains
 * only the reconstructed logical board/mask, not the owner's screenshot.
 * Transport and continuation tests use a fake gesture port, not a device. */
class WbResearchAutoStartTest {
    private val viewport=WbRect(0.0,0.0,1.0,1.0)
    private val geo=WbGeometry("com.block.juggle",405,720,0,viewport)
    private val target=WbLiveTarget(geo,27L)
    private val boardBits=0x27262601a7e2e000L
    private val piece=WbObservedSlot.Piece("111/111/111",WbRect(.13,.57,.29,.66))
    private val empty=WbObservedSlot.Empty
    private val slots=listOf(piece,empty,empty)
    private val hash="a".repeat(64)
    private fun frame(at:Long=1000L,bits:Long=boardBits,items:List<WbObservedSlot> =slots)=WbLiveFrame(
        target,geo.packageId,at,WbSurface.PLAYABLE,true,bits,WbRect(.05,.176,.95,.676),
        WbRect(.05,.69,.95,.92),items.map{
            if(it===piece)piece.copy(bounds=WbRect(.13,.76,.29,.85))else it
        },0,hash,scoreContext=true,scoreHash=hash,researchSceneSha256=hash)
    private class Clock(var at:Long=1000):WbControlClock{
        override fun elapsedMs()=at
        override fun epochMs()=at
    }
    private class Port(private val clock:Clock,var target:WbLiveTarget?):WbGesturePort{
        var dispatches=0;var callback:((Boolean)->Unit)?=null
        override fun currentTarget()=target
        override fun dispatch(request:WbDragRequest,finished:(Boolean)->Unit):Boolean{
            assertTrue(request.claim(clock.elapsedMs(),target))
            assertFalse(request.claim(clock.elapsedMs(),target))
            dispatches++;callback=finished;return true
        }
    }

    @Test fun explicitTapWaitsForFreshStrictGameAfterAndroidConsent(){
        val req=requireNotNull(WbResearchAutoStart.fromExplicitTap(geo,0.0,850))
        // Generation can change while the user's actual Android permission
        // dialog is open. A request has no action until post-consent proof.
        assertEquals(WbResearchAutoStart.Result.REJECT,req.review(frame(),WbLiveTarget(geo,26),1000))
        assertEquals(WbResearchAutoStart.Result.READY,req.review(frame(),target,1000))
        assertEquals(WbResearchAutoStart.Result.REJECT,req.review(frame(800),target,1000))
        assertEquals(WbResearchAutoStart.Result.REJECT,req.review(frame(),null,1000))
        assertEquals(WbResearchAutoStart.Result.REJECT,req.review(frame().copy(origin=WbFrameOrigin.SYNTHETIC_TEST),target,1000))
        assertEquals(WbResearchAutoStart.Result.REJECT,req.review(frame(),target,121_000))
        assertEquals(WbResearchAutoStart.Result.WAIT,req.review(frame().copy(scoreContext=false),target,1000))
        assertEquals(WbResearchAutoStart.Result.WAIT,req.review(frame().copy(surface=WbSurface.UNSAFE_POPUP),target,1000))
        assertEquals(WbResearchAutoStart.Result.WAIT,req.review(frame(items=listOf(piece,empty,WbObservedSlot.Unknown)),target,1000))
        assertEquals(WbResearchAutoStart.Result.WAIT,req.review(frame(items=listOf(empty,empty,empty)),target,1000))
        assertNull(WbResearchAutoStart.fromExplicitTap(geo,Double.NaN,850))
        val clock=Clock();val port=Port(clock,target)
        val controller=WbLiveController(clock,port,WbControlPlanner{WbPlanDecision.Thinking()},{true})
        assertFalse(controller.beginResearch(0.0,WbLiveTarget(geo,26)))
        assertEquals(WbControlState.SAFE_PAUSE,controller.status.state)
        assertEquals(0,port.dispatches)
    }

    @Test fun realDerivedPartialTrayHasUniqueCompletePlanAndOnlyVerifiedDispatch(){
        val shape=SimShape.parse("111/111/111")
        val legal=shape.anchors.filter{WbBitboard.applyAnchor(SimBoard(boardBits),it)!=null}
        assertEquals(1,legal.size)
        assertEquals(2,legal.single().x);assertEquals(0,legal.single().y)
        val solved=WbSolver.plan(SimBoard(boardBits),listOf(SimPiece(0,shape)),SearchOptions(timeBudgetMs=3000),listOf(shape))
        assertTrue(solved.completeBatch);assertEquals(SearchTermination.EXHAUSTED,solved.termination)
        val step=solved.steps.single()
        val action=WbControlAction(0,step.action.x,step.action.y,step.result.board.bits)
        val clock=Clock();val port=Port(clock,target)
        val planner=WbControlPlanner{input->
            val pieces=input.pieces.map{(slot,mask)->SimPiece(slot,SimShape.parse(mask))}
            val p=WbSolver.plan(SimBoard(input.board),pieces,SearchOptions(timeBudgetMs=3000),pieces.map{it.shape})
            if(!p.completeBatch)WbPlanDecision.Unavailable else WbPlanDecision.Ready(p.steps.map{
                WbControlAction(it.action.slot,it.action.x,it.action.y,it.result.board.bits)})
        }
        val controller=WbLiveController(clock,port,planner,{true})
        fun offer(f:WbLiveFrame){clock.at=f.capturedAtMs;controller.onFrame(f)}
        offer(frame());offer(frame(1300));assertEquals(0,port.dispatches)
        assertTrue(controller.beginResearch(0.0))
        offer(frame(1600));assertEquals(0,port.dispatches)
        controller.researchUnsettled()
        offer(frame(1900));assertEquals(0,port.dispatches)
        offer(frame(2200));assertEquals(1,port.dispatches)
        assertEquals(WbControlState.EXECUTING,controller.status.state)
        clock.at=2400;port.callback!!.invoke(true)
        val after=frame(2700,action.expectedBoard,listOf(empty,empty,empty))
        offer(after);assertEquals(WbControlState.VERIFYING,controller.status.state)
        controller.researchUnsettled()
        offer(after.copy(capturedAtMs=3000));assertEquals(WbControlState.VERIFYING,controller.status.state)
        offer(after.copy(capturedAtMs=3300));assertEquals(WbControlState.WAIT_REFILL,controller.status.state)
        assertEquals(1,port.dispatches)
        // The subsequent full tray is reconstructed from IMG_4585; its board
        // equals the observed result of the last 3x3, no gesture attribution.
        assertEquals(0x27262601a7fefc1cL,action.expectedBoard)
        val refill=listOf(
            WbObservedSlot.Piece("100/100/111",WbRect(.13,.76,.29,.85)),
            WbObservedSlot.Piece("01/01/11",WbRect(.4,.76,.5,.85)),
            WbObservedSlot.Piece("1/1/1/1",WbRect(.77,.74,.82,.87)))
        offer(frame(3600,action.expectedBoard,refill));assertEquals(1,port.dispatches)
        offer(frame(3900,action.expectedBoard,refill));assertEquals(2,port.dispatches)
        controller.stop();offer(frame(4200));assertEquals(2,port.dispatches)
    }

    @Test fun noProofOrNoProgressStopsAndNeverRestartsItself(){
        val clock=Clock();val port=Port(clock,target)
        val controller=WbLiveController(clock,port,WbControlPlanner{WbPlanDecision.Thinking()},{true})
        assertTrue(controller.beginResearch(0.0))
        clock.at=17_000;controller.tick()
        assertEquals(WbControlState.SAFE_PAUSE,controller.status.state)
        assertFalse(controller.researchActive);assertEquals(0,port.dispatches)
        clock.at=18_000;controller.onFrame(frame(18_000));clock.at=19_000;controller.onFrame(frame(19_000))
        assertEquals(0,port.dispatches)
        controller.invalidate("passive frame read missed")
        assertEquals(WbControlState.SAFE_PAUSE,controller.status.state)
        assertTrue(controller.beginResearch(0.0,target))
        repeat(18){i->clock.at=20_000L+i*3500;controller.onFrame(frame(clock.at))}
        assertEquals(WbControlState.SAFE_PAUSE,controller.status.state)
        assertFalse(controller.researchActive);assertEquals(0,port.dispatches)
    }

    @Test fun exhaustedNoPlanDisarmsInsteadOfClickingRestart(){
        val clock=Clock();val port=Port(clock,target)
        val controller=WbLiveController(clock,port,WbControlPlanner{WbPlanDecision.NoCompleteBatch},{true})
        assertTrue(controller.beginResearch(0.0))
        controller.onFrame(frame());clock.at=1300;controller.onFrame(frame(1300))
        assertEquals(WbControlState.SAFE_PAUSE,controller.status.state)
        assertEquals(0,port.dispatches)
    }
}
