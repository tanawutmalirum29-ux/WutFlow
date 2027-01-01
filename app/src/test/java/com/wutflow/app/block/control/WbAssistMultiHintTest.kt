package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import com.wutflow.app.block.WbRect
import org.junit.Assert.*
import org.junit.Test

class WbAssistMultiHintTest {
    private val geometry=WbGeometry("com.block.juggle",720,1280,0,WbRect(0.0,0.0,1.0,1.0))
    private val target=WbLiveTarget(geometry,1)
    private val board=WbRect(.1,.2,.9,.65)
    private val tray=WbRect(.05,.7,.95,.9)
    private fun piece(slot:Int,mask:String="1")=WbObservedSlot.Piece(mask,WbRect(.1+slot*.27,.75,.25+slot*.27,.85))
    private fun frame(bits:Long,slots:List<WbObservedSlot> = (0..2).map{piece(it)},stamp:Long=1000L)=
        WbLiveFrame(target,geometry.packageId,stamp,WbSurface.PLAYABLE,true,bits,board,tray,slots,0,"a".repeat(64))
    private fun sequence(start:WbLiveFrame,vararg positions:Triple<Int,Int,Int>):List<WbControlAction>{
        var b=start.board!!
        val masks=start.masks()!!
        return positions.map{(slot,x,y)->
            b=requireNotNull(WbControlRule.apply(b,WbControlShape.parse(masks[slot]!!)!!,x,y)).board
            WbControlAction(slot,x,y,b)
        }
    }
    @Test fun onlyFirstGhostIsNumberedByPlanNotTraySlotEvenWhenAllFit(){
        val f=frame(0)
        val seq=sequence(f,Triple(2,0,0),Triple(0,1,0),Triple(1,2,0))
        val hint=requireNotNull(WbAssistHint.fromPlan(f,seq))
        assertEquals(listOf(1),hint.placements.map{it.order})
        assertEquals(listOf(2),hint.placements.map{it.slot})
        assertEquals(3,hint.remainingSteps)
        assertEquals(1,hint.placements.flatMap{it.cells}.distinct().size)
        assertEquals(piece(2).bounds,hint.placements.first().source)
        assertTrue(hint.placements.size==1)
    }
    @Test fun clearDependentAndOverlappingFutureGhostsStayHiddenUntilActualDrop(){
        val f=frame(127)
        val seq=sequence(f,Triple(2,7,0),Triple(0,0,0),Triple(1,7,0))
        val first=requireNotNull(WbAssistHint.fromPlan(f,seq))
        assertEquals(listOf(1),first.placements.map{it.order})
        val memory=WbAssistPlanMemory()
        memory.remember(f,WbPlanDecision.Ready(seq,comboPlanned=true))
        val after=frame(0,listOf(piece(0),piece(1),WbObservedSlot.Empty),1400)
        val retained=requireNotNull(memory.resolve(after))
        assertEquals(2,retained.firstOrder)
        val next=requireNotNull(WbAssistHint.fromPlan(after,retained.decision.sequence,retained.firstOrder))
        assertEquals(listOf(2),next.placements.map{it.order})
        assertEquals(listOf(0),next.placements.map{it.slot})
        val afterSecond=frame(seq[1].expectedBoard,listOf(WbObservedSlot.Empty,piece(1),WbObservedSlot.Empty),1700)
        val final=requireNotNull(memory.resolve(afterSecond))
        assertEquals(3,final.firstOrder)
        val third=requireNotNull(WbAssistHint.fromPlan(afterSecond,final.decision.sequence,final.firstOrder))
        assertEquals(listOf(3),third.placements.map{it.order})
        assertEquals(listOf(1),third.placements.map{it.slot})
    }
    @Test fun doNotShowThirdWhenSecondRequiresClearEvenIfThirdFitsInitially(){
        val f=frame(127)
        val seq=sequence(f,Triple(2,7,0),Triple(0,0,0),Triple(1,1,1))
        assertEquals(1,WbAssistHint.fromPlan(f,seq)!!.placements.size)
    }
    @Test fun unchangedFramesRetainOrderAndDeviationOrNewTrayRestarts(){
        val f=frame(0)
        val seq=sequence(f,Triple(2,0,0),Triple(0,1,0),Triple(1,2,0))
        val memory=WbAssistPlanMemory()
        memory.remember(f,WbPlanDecision.Ready(seq))
        assertEquals(seq,memory.resolve(f.copy(capturedAtMs=1200))!!.decision.sequence)
        val wrong=frame(8,listOf(piece(0),piece(1),WbObservedSlot.Empty),1400)
        assertNull(memory.resolve(wrong))
        memory.remember(f,WbPlanDecision.Ready(seq))
        assertNull(memory.resolve(f.copy(target=target.copy(generation=2))))
        memory.remember(f,WbPlanDecision.Ready(seq))
        assertNull(memory.resolve(frame(7,stamp=1500))) // new full tray, not retained
    }
    @Test fun refusesInvalidOrIncompletePlanAndSupportsRotatedMask(){
        val f=frame(0)
        val seq=sequence(f,Triple(2,0,0),Triple(0,1,0),Triple(1,2,0))
        assertNull(WbAssistHint.fromPlan(f,seq.take(2)))
        assertNull(WbAssistHint.fromPlan(f,seq.mapIndexed{i,s->if(i==1)s.copy(expectedBoard=0)else s}))
        val rotated=f.copy(rotationToUpright=1)
        val hint=requireNotNull(WbAssistHint.fromPlan(rotated,seq))
        assertEquals(listOf(1),hint.placements.map{it.order})
        assertTrue(hint.placements.flatMap{it.cells}.all(board::contains))
    }
}
