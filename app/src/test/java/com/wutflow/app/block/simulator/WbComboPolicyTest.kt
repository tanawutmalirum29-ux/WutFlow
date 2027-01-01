package com.wutflow.app.block.simulator

import org.junit.Assert.*
import org.junit.Test

class WbComboPolicyTest {
    @Test fun prefersMultiLineAndLateClearWhenOtherFactorsEqual(){
        val p=WbComboPolicy()
        assertTrue(p.utility(listOf(3,0,0))>p.utility(listOf(1,1,1)))
        assertTrue(p.utility(listOf(0,0,2))>p.utility(listOf(2,0,0)))
        assertEquals(0L,p.utility(listOf(0,0,0)))
        assertTrue(p.utility(listOf(8,8,8))<=600)
    }

    @Test fun fullTrayProofAndAllClearRemainHigherPriority(){
        val b=SimBoard.fromRows(listOf("11111110","00000000","00000000","00000000","00000000","00000000","00000000","00000000"))
        val a=SimShape.parse("1")
        val pieces=listOf(SimPiece(0,a))
        val p=WbSolver.plan(b,pieces,SearchOptions(timeBudgetMs=10000,comboPolicy=WbComboPolicy()),listOf(a))
        assertTrue(p.completeBatch)
        assertTrue(p.emptyFinish)
        assertEquals(1,p.steps.single().result.clearedLines)
        assertTrue(p.comboUtility!!>0)
        assertTrue(p.toTraceJson().contains("combo_policy_utility"))
        val cutoff=WbSolver.plan(b,pieces,SearchOptions(timeBudgetMs=10000,nodeBudget=1,comboPolicy=WbComboPolicy()),listOf(a))
        assertFalse(cutoff.completeBatch)
        assertFalse(cutoff.provenNoCompleteBatch)
    }
    @Test fun independentReplayOnHardOrderCase(){
        val b=SimBoard.fromRows(listOf("11111110","00101010","10101010","01010101","10101010","01010101","10101010","01010101"))
        val a=SimShape.parse("1")
        val s=SimShape.parse("11/11")
        val pieces=listOf(SimPiece(0,s),SimPiece(1,a))
        val p=WbSolver.plan(b,pieces,SearchOptions(timeBudgetMs=10000,comboPolicy=WbComboPolicy()),listOf(a,s))
        assertTrue(p.completeBatch)
        assertEquals(1,p.steps.first().action.slot)
        var cur=b
        p.steps.forEach{step->
            val independent=WbReference.apply(cur,step.shape,step.action.x,step.action.y)
            assertEquals(step.result,independent)
            cur=step.result.board
        }
    }
}
