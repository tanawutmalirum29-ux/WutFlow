package com.wutflow.app.block.control

import com.wutflow.app.block.simulator.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Synthetic planner tests: a cutoff with a legal partial move is NOT an
 * authority, deeper fresh requests may eventually obtain a full proof. */
class WbAdaptiveBatchPlannerTest {
    @Test fun cutoffDeeperSearchAndChangedKeyNeverReturnsOldMove(){
        val shape=SimShape.parse("1")
        val ctx=WbSearchContext("test", "reviewed-fixture",listOf(shape),EvalWeights())
        val calls=AtomicInteger(0);val complete=CountDownLatch(1)
        val planner=WbAdaptiveBatchPlanner({ctx},solver={board,pieces,options,_->
            val n=calls.incrementAndGet()
            val plan=WbSolver.plan(board,pieces,SearchOptions(timeBudgetMs=500,nodeBudget=100_000),listOf(shape))
            if(n==1)plan.copy(steps=plan.steps.take(1),termination=SearchTermination.TIME_BUDGET)
            else {complete.countDown();plan}
        })
        try{
            val input=WbPlanInput(0,mapOf(0 to "1",1 to "1",2 to "1"),0,"test")
            assertTrue(planner.plan(input) is WbPlanDecision.Thinking)
            val until=System.nanoTime()+3_000_000_000L
            var found:WbPlanDecision?=null
            while(System.nanoTime()<until){
                val d=planner.plan(input)
                if(d is WbPlanDecision.Ready){found=d;break}
                assertTrue(d is WbPlanDecision.Thinking)
                Thread.sleep(10)
            }
            assertTrue(complete.await(1,TimeUnit.SECONDS))
            assertTrue(found is WbPlanDecision.Ready)
            assertEquals(3,(found as WbPlanDecision.Ready).sequence.size)
            assertTrue(calls.get()>=2)
            // New board invalidates the former complete cached sequence.
            assertTrue(planner.plan(input.copy(board=1)) is WbPlanDecision.Thinking)
        }finally{planner.close()}
    }
    @Test fun paceChangeUsesNewBudgetAndNeverReturnsCachedPlan(){
        val shape=SimShape.parse("1")
        var ctx=WbSearchContext("test","reviewed",listOf(shape),EvalWeights(),WbAssistPace.FAST)
        val calls=java.util.concurrent.LinkedBlockingQueue<Long>()
        val planner=WbAdaptiveBatchPlanner({ctx},solver={b,ps,opts,_->
            calls.offer(opts.timeBudgetMs);WbSolver.plan(b,ps,SearchOptions(timeBudgetMs=1000,nodeBudget=20000),listOf(shape))
        })
        try{
            val input=WbPlanInput(0,mapOf(0 to "1"),0,"test")
            assertTrue(planner.plan(input) is WbPlanDecision.Thinking)
            assertEquals(100L,calls.poll(2,TimeUnit.SECONDS))
            ctx=ctx.copy(assistPace=WbAssistPace.DEEP)
            assertTrue(planner.plan(input) is WbPlanDecision.Thinking)
            assertEquals(1000L,calls.poll(2,TimeUnit.SECONDS))
        }finally{planner.close()}
    }
    @Test fun comboPolicyFlowsThroughActualPlannerAndInvalidatesCache(){
        val shape=SimShape.parse("1")
        var ctx=WbSearchContext("test","verified",listOf(shape),EvalWeights(),WbAssistPace.BALANCED,WbComboPolicy(2))
        val planner=WbAdaptiveBatchPlanner({ctx})
        try{
            val input=WbPlanInput(127,mapOf(0 to "1"),0,"test")
            assertTrue(planner.plan(input) is WbPlanDecision.Thinking)
            val deadline=System.nanoTime()+3_000_000_000L
            var result:WbPlanDecision=planner.plan(input)
            while(result is WbPlanDecision.Thinking && System.nanoTime()<deadline){
                Thread.sleep(10)
                result=planner.plan(input)
            }
            assertTrue(result is WbPlanDecision.Ready)
            result as WbPlanDecision.Ready
            assertTrue(result.comboPlanned)
            assertEquals(0L,result.sequence.single().expectedBoard)
            ctx=ctx.copy(comboPolicy=null)
            assertTrue(planner.plan(input) is WbPlanDecision.Thinking)
        }finally{planner.close()}
    }
}
