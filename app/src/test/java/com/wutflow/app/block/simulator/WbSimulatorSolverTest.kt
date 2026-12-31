package com.wutflow.app.block.simulator

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** All masks and boards here are synthetic test fixtures, not discovered
 * real shapes or verified game evidence. No fixture is shipped into a registry. */
class WbSimulatorSolverTest {
    private val single=SimShape.parse("1")
    private val square=SimShape.parse("11/11")
    private fun board(vararg rows:String)=SimBoard.fromRows(rows.toList())
    private val empty="00000000"
    @Test fun exactOrientationAndSignedBit63() {
        val a=SimShape.parse("111/001")
        val b=SimShape.parse("11/10/10")
        assertNotEquals(a,b)
        assertEquals(4,a.cellCount)
        val at=WbBitboard.apply(SimBoard.EMPTY,single,7,7)!!
        assertEquals(Long.MIN_VALUE,at.board.bits)
        assertEquals("8000000000000000",at.board.toHex())
        assertEquals(at.board,SimBoard.fromHex(at.board.toHex()))
        assertNull(WbBitboard.apply(at.board,single,7,7))
        assertNull(WbBitboard.apply(at.board,a,6,7))
        for(mask in listOf("","0","01","10/00","1/01","100/001","2")) try {
            SimShape.parse(mask);fail("Accepted malformed mask $mask")
        }catch(_:IllegalArgumentException){}
    }
    @Test fun simultaneousRowColumnUnionRemovesExactlyFifteen() {
        val before=board("11111110","00000001","00000001","00000001","00000001","00000001","00000001","00000001")
        val result=WbBitboard.apply(before,single,7,0)!!
        assertEquals(1,result.clearedRowsMask)
        assertEquals(128,result.clearedColsMask)
        assertEquals(15,result.removedCells)
        assertEquals(SimBoard.EMPTY,result.board)
        assertEquals(result,WbReference.apply(before,single,7,0))
        assertEquals(14,before.occupiedCells)
    }
    @Test fun clearsMultipleRowsAndColumnsFromSamePlacedBoard() {
        val before=board("11111100","11111100","00000011","00000011","00000011","00000011","00000011","00000011")
        val a=WbBitboard.apply(before,square,6,0)!!
        assertEquals(3,a.clearedRowsMask);assertEquals(192,a.clearedColsMask)
        assertEquals(28,a.removedCells);assertEquals(0L,a.board.bits)
        assertEquals(a,WbReference.apply(before,square,6,0))
    }
    @Test fun randomizedDifferentialApplyAndReplay() {
        val rng=Random(8817)
        val shapes=listOf(single,square,SimShape.parse("111/001/001"),SimShape.parse("11111111"),
            SimShape.parse("1/1/1"),SimShape.parse("010/111"))
        repeat(6000) {
            val b=SimBoard(rng.nextLong() and rng.nextLong())
            val shape=shapes[rng.nextInt(shapes.size)]
            val x=rng.nextInt(-1,9);val y=rng.nextInt(-1,9)
            val expected=WbReference.apply(b,shape,x,y)
            assertEquals(expected,WbBitboard.apply(b,shape,x,y))
        }
        val pieces=listOf(SimPiece(0,shapes[3]),SimPiece(1,square))
        val actions=listOf(SimAction(0,0,0),SimAction(1,0,0))
        val steps=WbBitboard.replay(SimBoard.EMPTY,pieces,actions)!!
        assertEquals(SimBoard.EMPTY,steps[0].result.board)
        assertEquals(4,steps[1].result.board.occupiedCells)
        assertEquals(SimBoard.EMPTY,steps[0].before)
        assertNull(WbBitboard.replay(SimBoard.EMPTY,pieces,actions+actions.first()))
    }
    @Test fun sharedEvaluationContract() {
        assertEquals(listOf(64,1000,64,36,0,1,0),WbBoardEvaluation.features(SimBoard.EMPTY,listOf(single,square,square)))
        assertEquals(3417L,EvalWeights().evaluate(WbBoardEvaluation.features(SimBoard.EMPTY,listOf(single,square))))
        assertEquals(listOf(0,0,0,0,0,0,1024),WbBoardEvaluation.features(SimBoard(-1),listOf(single)))
        val isolated=SimBoard(-1L xor 1L xor (1L shl 63))
        assertEquals(2,WbBoardEvaluation.features(isolated,listOf(single))[4])
        assertEquals(2,WbBoardEvaluation.features(isolated,listOf(single))[5])
    }
    @Test fun solverChecksRemainingOrderRatherThanGreedyFirstPiece() {
        val b=board("11111110","00101010","10101010","01010101","10101010","01010101","10101010","01010101")
        assertTrue(WbBitboard.legalActions(b,listOf(SimPiece(0,square))).isEmpty())
        val pieces=listOf(SimPiece(0,square),SimPiece(1,single))
        val p=WbSolver.plan(b,pieces,SearchOptions(timeBudgetMs=10_000,nodeBudget=100_000),listOf(single,square))
        assertTrue(p.completeBatch);assertEquals(SearchTermination.EXHAUSTED,p.termination)
        assertEquals(1,p.steps.first().action.slot)
        assertEquals(p.steps,WbBitboard.replay(b,pieces,p.steps.map{it.action}))
        assertTrue(p.toTraceJson().contains("\"source\":\"solver_search_trace\""))
        assertEquals(b,p.steps.first().before)
    }
    @Test fun truncatedOrCancelledDoesNotClaimGameOver() {
        val pieces=listOf(SimPiece(0,single),SimPiece(1,square),SimPiece(2,single))
        val p=WbSolver.plan(SimBoard.EMPTY,pieces,SearchOptions(timeBudgetMs=10_000,nodeBudget=2))
        assertEquals(SearchTermination.NODE_BUDGET,p.termination);assertFalse(p.provenNoCompleteBatch)
        assertNotNull(WbBitboard.replay(SimBoard.EMPTY,pieces,p.steps.map{it.action}))
        val cancelled=WbSolver.plan(SimBoard.EMPTY,pieces,SearchOptions(cancel={true}))
        assertEquals(SearchTermination.CANCELLED,cancelled.termination);assertTrue(cancelled.steps.isEmpty())
        assertFalse(cancelled.provenNoCompleteBatch)
        val full=SimBoard(-1)
        val lost=WbSolver.plan(full,pieces,SearchOptions(timeBudgetMs=10_000))
        assertTrue(lost.provenNoCompleteBatch);assertTrue(WbBitboard.gameOver(full,pieces))
        assertFalse(WbBitboard.gameOver(SimBoard.EMPTY,listOf()))
    }
    @Test fun emptyTrayAndDuplicateSlotsHandled() {
        assertTrue(WbSolver.plan(SimBoard.EMPTY,emptyList()).completeBatch)
        try{WbSolver.plan(SimBoard.EMPTY,listOf(SimPiece(0,single),SimPiece(0,square)));fail("duplicate slot")}
        catch(_:IllegalArgumentException){}
    }
    private fun fakeHash(i:Int)=i.toString(16).padStart(64,'0')
    private fun fakeTransitions():List<ObservedRuleTransition> {
        val samples=listOf(
            Triple(SimBoard.EMPTY,0,0),
            Triple(board("11111110",empty,empty,empty,empty,empty,empty,empty),7,0),
            Triple(board("00000000","10000000","10000000","10000000","10000000","10000000","10000000","10000000"),0,0),
            Triple(board("11111110","00000001","00000001","00000001","00000001","00000001","00000001","00000001"),7,0)
        )
        // Synthetic mock "real"-tagged payload to exercise gate logic only.
        // No data here is valid evidence from the real game.
        return samples.mapIndexed{i,(before,x,y)->
            val a=WbReference.apply(before,single,x,y)!!
            ObservedRuleTransition("wb_test","synthetic-session","synthetic-event-$i",fakeHash(i+2),"real",
                before,single.mask,x,y,a.board,a.clearedRowsMask,a.clearedColsMask)
        }
    }
    @Test fun gateRequiresReviewedKnownGeometryAndIndependentReplay() {
        val registry=listOf(ConfirmedMask("wb_test","1","confirmed","user_tap_on_game_overlay",fakeHash(1)))
        val transitions=fakeTransitions()
        assertFalse(WbRuleGate.verify("wb_test",emptyList(),transitions).report.ready)
        assertFalse(WbRuleGate.verify("wb_test",registry,transitions.take(3)).report.ready)
        assertFalse(WbRuleGate.verify("wb_test",registry,transitions.map{it.copy(source="synthetic")}).report.ready)
        assertFalse(WbRuleGate.verify("wb_test",registry,transitions+transitions.last()).report.ready)
        assertFalse(WbRuleGate.verify("wb_test",registry,transitions+transitions.last().copy(
            evidenceId="bad",evidenceSha256=fakeHash(6),after=SimBoard(1L))).report.ready)
        assertFalse(WbRuleGate.verify("wb_test",registry,transitions.map{it.copy(observedRowsMask=null)}).report.ready)
        val good=WbRuleGate.verify("wb_test",registry,transitions)
        assertTrue(good.report.ready);assertEquals(4,good.report.replayed)
        assertEquals(listOf(single),good.corpus!!.shapes)
    }
    @Test fun futureUsesOnlySuppliedVerifiedBatchesAndCensorsCancelledTrials() {
        val corpus=WbRuleGate.verify("wb_test",listOf(ConfirmedMask("wb_test","1","confirmed","user_tap_on_game_overlay",fakeHash(1))),
            fakeTransitions()).corpus!!
        val plan=WbSolver.plan(SimBoard.EMPTY,listOf(SimPiece(0,single)),SearchOptions(timeBudgetMs=10_000),corpus.shapes)
        val accepted=ObservedBatchSeries("wb_test","synthetic-mock","real",listOf("b1","b2"),listOf(listOf("1","1","1"),listOf("1","1","1")))
        val bad=accepted.copy(evidenceIds=listOf("bad1","bad2"),batches=listOf(listOf("11","1","1"),listOf("1","1","1")))
        val comparison=WbFuturePlanner.compare(plan,corpus,listOf(accepted,bad,accepted.copy(sessionId="duplicate")),2,cancel={true})
        assertEquals(2,comparison.rejectedSamples)
        assertTrue(comparison.results.isNotEmpty())
        comparison.results.forEach{r->assertEquals(1,r.risk.censoredTrials);assertEquals(0,r.risk.completedTrials);assertNull(r.risk.survivalRate)}
    }
}
