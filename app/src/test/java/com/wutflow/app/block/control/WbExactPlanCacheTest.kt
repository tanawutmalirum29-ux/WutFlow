package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import com.wutflow.app.block.WbRect
import com.wutflow.app.block.simulator.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

class WbExactPlanCacheTest {
    private val corpus=listOf("1","11","1/1","11/11").map(SimShape::parse)
    private val context=WbSearchContext("test","fixture-v1",corpus,EvalWeights(),WbAssistPace.FAST,WbComboPolicy(2),true)
    private val input=WbPlanInput(127L,mapOf(0 to "1",2 to "11"),0,"test")

    private fun solve(i:WbPlanInput,c:WbSearchContext=context):SearchPlan =
        WbSolver.plan(SimBoard(i.board),i.pieces.map{(slot,mask)->SimPiece(slot,SimShape.parse(mask))},
            SearchOptions(timeBudgetMs=4000,nodeBudget=2_000_000,weights=c.weights,comboPolicy=c.comboPolicy),c.shapes)
            .also { assertEquals(SearchTermination.EXHAUSTED,it.termination);assertTrue(it.completeBatch) }

    private fun withDirectory(f:(File)->Unit){
        val path=Files.createTempDirectory("wb-plan-test").toFile()
        try{f(path)}finally{path.deleteRecursively()}
    }

    @Test fun remembersAcrossIndependentInstancesAndRejectsDifferentContext(){
        withDirectory{path->
            val first=solve(input)
            WbExactPlanCache(path).remember(input,context,first)
            val cache=WbExactPlanCache(path)
            val hit=requireNotNull(cache.lookup(input,context))
            assertTrue(hit.reusedMemory)
            assertTrue(hit.emptySearchExhausted)
            assertTrue(hit.comboPlanned)
            assertEquals(first.steps.map{WbControlAction(it.action.slot,it.action.x,it.action.y,it.result.board.bits)},hit.sequence)
            // Different foreground generation should not affect a logical
            // state cache. Controller must recheck target before any hint.
            val target=WbLiveTarget(WbGeometry("com.example",720,1280,0,WbRect(0.0,0.0,1.0,1.0)),567L)
            assertEquals(hit,cache.lookup(input.copy(target=target),context))
            assertEquals(hit,cache.lookup(input.copy(pieces=linkedMapOf(2 to "11",0 to "1")),context))
            assertNull(cache.lookup(input.copy(board=126L),context))
            assertNull(cache.lookup(input.copy(pieces=mapOf(2 to "1",0 to "11")),context))
            assertNull(cache.lookup(input.copy(pieces=mapOf(0 to "1",2 to "1/1")),context))
            assertNull(cache.lookup(input.copy(profileId="other"),context.copy(profileId="other")))
            assertNull(cache.lookup(input,context.copy(revision="new rule")))
            assertNull(cache.lookup(input,context.copy(shapes=corpus.dropLast(1))))
            assertNull(cache.lookup(input,context.copy(weights=EvalWeights(listOf(13,2,9,3,-20,-35,1)))))
            assertNull(cache.lookup(input,context.copy(comboPolicy=WbComboPolicy(3))))
            assertNull(cache.lookup(input,context.copy(assistPace=WbAssistPace.DEEP)))
            assertNull(cache.lookup(input,context.copy(allowPlanMemory=false)))
            assertEquals(1,path.listFiles()!!.count{it.name.endsWith(".plan")})
        }
    }

    @Test fun partialCutoffAndNonAdvisoryNeverPersist(){
        withDirectory{path->
            val cache=WbExactPlanCache(path)
            val first=solve(input)
            cache.remember(input,context,first.copy(termination=SearchTermination.TIME_BUDGET))
            cache.remember(input,context,first.copy(termination=SearchTermination.NODE_BUDGET))
            cache.remember(input,context,first.copy(steps=first.steps.take(1)))
            cache.remember(input,context.copy(allowPlanMemory=false),first)
            assertNull(cache.lookup(input,context));assertTrue(path.listFiles()!!.isEmpty())
        }
    }

    @Test fun corruptedDigestAndValidDigestButIllegalMoveBothMiss(){
        withDirectory{path->
            val cache=WbExactPlanCache(path)
            val first=solve(input)
            cache.remember(input,context,first)
            val file=path.listFiles()!!.single()
            val original=file.readBytes()
            file.writeBytes(original.copyOfRange(0,original.size-1))
            assertNull(cache.lookup(input,context))
            // Deliberately recompute digest of corrupted body: digest alone
            // is insufficient; controller-rule replay rejects invalid action.
            val body=original.copyOfRange(0,original.size-32)
            body[35]=8 // x out of range (first entry starts at byte 34)
            file.writeBytes(body+MessageDigest.getInstance("SHA-256").digest(body))
            assertNull(cache.lookup(input,context))
            // Valid key but wrong expected board is independently replayed.
            val wrongBoard=original.copyOfRange(0,original.size-32)
            wrongBoard[37]=(wrongBoard[37].toInt() xor 1).toByte()
            file.writeBytes(wrongBoard+MessageDigest.getInstance("SHA-256").digest(wrongBoard))
            assertNull(cache.lookup(input,context))
            cache.remember(input,context,first)
            assertNotNull(cache.lookup(input,context))
        }
    }

    @Test fun boundedEntriesAndCorruptOversizedData(){
        withDirectory{path->
            val cache=WbExactPlanCache(path,2)
            for(i in 0..3){
                val test=input.copy(board=127L xor (1L shl i))
                cache.remember(test,context,solve(test))
                Thread.sleep(5)
            }
            assertTrue(path.listFiles()!!.count{it.name.endsWith(".plan")}<=2)
            val latest=input.copy(board=127L xor (1L shl 3))
            assertNotNull(cache.lookup(latest,context))
            val file=File(path,WbExactPlanCache.key(latest,context)+".plan")
            file.writeBytes(ByteArray(129))
            assertNull(cache.lookup(latest,context))
        }
    }

    @Test fun actualPlannerReusesOnlyAdvisoryAfterRestartAndReportsMeasuredLatency(){
        withDirectory{path->
            val calls=AtomicInteger(0)
            val i=input.copy(pieces=mapOf(0 to "1"))
            fun awaitReady(p:WbAdaptiveBatchPlanner):WbPlanDecision.Ready{
                val until=System.nanoTime()+5_000_000_000L
                while(System.nanoTime()<until){
                    val d=p.plan(i)
                    if(d is WbPlanDecision.Ready)return d
                    assertTrue(d is WbPlanDecision.Thinking)
                    Thread.sleep(1)
                }
                error("planner deadline")
            }
            fun planner(c:WbSearchContext)=WbAdaptiveBatchPlanner({c},planCache=WbExactPlanCache(path),
                solver={b,ps,o,co->calls.incrementAndGet();WbSolver.plan(b,ps,o,co)})
            val start=System.nanoTime()
            val cold=planner(context).use{p->
                val d=awaitReady(p)
                val until=System.nanoTime()+2_000_000_000L
                while(path.listFiles()?.none{it.name.endsWith(".plan")}!=false && System.nanoTime()<until)Thread.sleep(1)
                assertTrue(path.listFiles()!!.any{it.name.endsWith(".plan")})
                d
            }
            val coldMs=(System.nanoTime()-start)/1_000_000.0
            assertFalse(cold.reusedMemory);assertEquals(1,calls.get())
            val hitTimes=(1..20).map{
                val t=System.nanoTime()
                planner(context).use{p->
                    val d=awaitReady(p)
                    assertTrue(d.reusedMemory);assertEquals(cold.sequence,d.sequence)
                }
                (System.nanoTime()-t)/1_000_000.0
            }.sorted()
            assertEquals(1,calls.get())
            println("WB exact planner test cold-including-persist-ms=$coldMs restart-hit-median-ms=${hitTimes[10]} restart-hit-max-ms=${hitTimes.last()}, avoided 20 solver calls")
            planner(context.copy(allowPlanMemory=false)).use{p->assertFalse(awaitReady(p).reusedMemory)}
            assertEquals(2,calls.get())
        }
    }
}
