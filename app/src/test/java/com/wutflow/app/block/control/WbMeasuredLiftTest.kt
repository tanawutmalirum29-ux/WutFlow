package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import com.wutflow.app.block.WbRect
import org.junit.Assert.*
import org.junit.Test

/** Coordinates reconstructed from actual 1.4.5 owner clip, not an Android
 * dispatch replay. The new endpoint is a prediction, not a verified move. */
class WbMeasuredLiftTest {
    private val target=WbLiveTarget(WbGeometry("com.block.juggle",720,1280,0,WbRect(0.0,0.0,1.0,1.0)),42)
    private fun rect(l:Double,t:Double,r:Double,b:Double)=WbRect(l/576,t/1024,r/576,b/1024)
    private val board=WbRect(.05432098765432099,.175,.945679012345679,.6763888888888889)
    private val tray=rect(32.0,706.0,544.0,949.0)
    private val piece=WbObservedSlot.Piece("01/01/11",WbRect(.44907407407407407,.7799479166666666,.5625,.87109375))
    private val bits=0x27262601a7fefc1cL
    private fun frame(at:Long=1000L,b:WbRect=board,t:WbRect=tray,s:WbObservedSlot.Piece=piece)=
        WbLiveFrame(target,target.geometry.packageId,at,WbSurface.PLAYABLE,true,bits,b,t,
            listOf(WbObservedSlot.Empty,s,WbObservedSlot.Empty),0,"a".repeat(64),
            scoreContext=true,scoreHash="b".repeat(64),researchSceneSha256="c".repeat(64))
    @Test fun measuredNearZeroDragHasRealMotionAndPredictedCorrectedEndpoint(){
        val f=frame()
        val action=WbControlAction(1,3,5,0x3f363601a7fefc1cL)
        val request=WbDragRequest.forResearch(f,action,0.0,1000,{true},1)!!
        assertTrue(request.measuredLift)
        assertTrue(kotlin.math.abs(request.source.x-385)<=2)
        assertTrue(kotlin.math.abs(request.source.y-1018)<=2)
        assertTrue(kotlin.math.abs(request.destination.x-381)<=3)
        assertTrue(kotlin.math.abs(request.destination.y-1018)<=3)
        assertNotNull(request.waypoint)
        assertTrue(request.waypoint!!.y<request.source.y-50)
        assertTrue(request.destination.y>f.boardBounds!!.bottom*1280)
        assertTrue(request.claim(1000,target))
        assertFalse(request.claim(1000,target))
    }
    @Test fun bottomRowFitsRecognizedTrayButUnsafeExtensionAndRotatedLayoutAbstain(){
        val single=WbObservedSlot.Piece("1",rect(270.0,820.0,302.0,852.0))
        val f=frame(s=single)
        val action=WbControlAction(1,4,7,0)
        val request=WbDragRequest.forResearch(f,action,0.0,1000,{true})!!
        assertTrue(request.destination.y>board.bottom*1280)
        assertTrue(request.destination.y<tray.bottom*1280)
        assertNull(WbDragRequest.forResearch(f,action,2.0,1000,{true}))
        assertNull(WbDragRequest.forResearch(f.copy(rotationToUpright=1),action,0.0,1000,{true}))
        assertNull(WbDragRequest.forResearch(f.copy(trayBounds=rect(32.0,706.0,544.0,854.0)),action,0.0,1000,{true}))
        assertNull(WbDragRequest.forResearch(f,action,Double.NaN,1000,{true}))
    }
    @Test fun reportedTrayToTrayDragStartsUpwardBeforeReachingUnchangedRelease() {
        // Reconstructed geometry for the real log (not game pixels).
        // The 01/11 slot is picked at its occupied top-right cell.
        val l=WbObservedSlot.Piece("01/11",WbRect(325.0/720,1017.0/1280,405.0/720,1097.0/1280))
        val f=frame(s=l).copy(board=0x0000000000010101L)
        assertEquals("94fcfce887e58616e27dff8d925313c93e9d95e6941829ca987fb59857ed3501",f.target.geometrySha256)
        val action=WbControlAction(1,6,6,0xc080000000010101UL.toLong())
        assertEquals(action.expectedBoard,WbControlRule.apply(f.board!!,WbControlShape.parse(l.mask)!!,6,6)!!.board)
        val request=WbDragRequest.forResearch(f,action,0.0,1000,{true},7)!!
        assertEquals(WbDragPoint(385,1037),request.source)
        assertTrue(kotlin.math.abs(request.destination.x-621)<=2)
        assertTrue(kotlin.math.abs(request.destination.y-1077)<=2)
        assertTrue(request.destination.y>request.source.y)
        val lift=requireNotNull(request.waypoint)
        assertEquals(request.source.x,lift.x)
        assertTrue(lift.y<board.bottom*1280)
        assertTrue(lift.y<request.source.y-80)
        assertTrue(request.claim(1000,target))
        assertFalse(request.claim(1000,target))
    }

    @Test fun upperBoardDragStaysDirectAndBottomReleaseRemainsBounded(){
        val l=WbObservedSlot.Piece("01/11",WbRect(325.0/720,1017.0/1280,405.0/720,1097.0/1280))
        val f=frame(s=l)
        val upper=WbDragRequest.forResearch(f,WbControlAction(1,0,0,0),0.0,1000,{true})!!
        assertNull(upper.waypoint)
        assertTrue(upper.destination.y<upper.source.y-80)
        val lower=WbControlAction(1,6,6,0)
        assertNull(WbDragRequest.forResearch(f,lower,2.0,1000,{true}))
    }

    @Test fun sameGameMeasuredGestureDoesNotPermitSecondActionWithoutVerifiedMove(){
        val action=WbControlAction(1,3,5,0x3f363601a7fefc1cL)
        var now=1000L
        val clock=object:WbControlClock{override fun elapsedMs()=now;override fun epochMs()=now}
        var dispatched=0
        var callback:((Boolean)->Unit)?=null
        val port=object:WbGesturePort{
            override fun currentTarget()=target
            override fun dispatch(request:WbDragRequest,finished:(Boolean)->Unit):Boolean{
                assertTrue(request.claim(now,target));assertNotNull(request.waypoint)
                dispatched++;callback=finished;return true
            }
        }
        val c=WbLiveController(clock,port,WbControlPlanner{WbPlanDecision.Ready(listOf(action))},{true})
        assertTrue(c.beginResearch(0.0,target))
        c.onFrame(frame(now));now+=400;c.onFrame(frame(now));assertEquals(1,dispatched)
        now+=700;callback!!(true)
        now+=500;c.onFrame(frame(now));now+=500;c.onFrame(frame(now))
        assertEquals(1,dispatched)
    }
}
