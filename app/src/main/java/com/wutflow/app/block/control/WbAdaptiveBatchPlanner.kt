package com.wutflow.app.block.control

import com.wutflow.app.block.simulator.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

/** The context is the *exact* reviewed corpus/weight revision, not a network
 * RNG claim. The adaptive job is keyed by current target, profile, board
 * occupancy and normalized slot masks; a stale result cannot be retrieved
 * under a changed key. No background job directly calls a gesture port. */
internal data class WbSearchContext(
    val profileId:String,val revision:String,val shapes:List<SimShape>,val weights:EvalWeights,val assistPace:WbAssistPace?=null,val comboPolicy:WbComboPolicy?=null,val allowPlanMemory:Boolean=false
)
internal class WbAdaptiveBatchPlanner(
    private val context:()->WbSearchContext?,
    private val trace:(String?)->Unit={},
    private val planCache:WbExactPlanCache?=null,
    private val solver:(SimBoard,List<SimPiece>,SearchOptions,List<SimShape>)->SearchPlan=WbSolver::plan
):WbControlPlanner,AutoCloseable {
    private data class Key(val target:WbLiveTarget?,val profileId:String,val board:Long,
        val pieces:List<Pair<Int,String>>,val revision:String,val masks:List<String>,val weights:List<Int>,val assistPace:WbAssistPace?,val comboPolicy:WbComboPolicy?,val allowPlanMemory:Boolean)
    private val executor=ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue<Runnable>(1))
    private val generation=AtomicLong(0)
    private var key:Key?=null
    private var future:Future<*>?=null
    private var outcome:WbPlanDecision?=null
    private var attempt=0
    private var lastNodes=0
    private var shut=false
    private val defaultBudgets=listOf(350L to 150_000,1200L to 500_000,4000L to 1_500_000,12_000L to 4_000_000,20_000L to 10_000_000)

    @Synchronized override fun plan(state:WbPlanInput):WbPlanDecision{
        val current=context()?:run{cancel();return WbPlanDecision.Unavailable}
        val c=current.copy(shapes=current.shapes.toList(),weights=EvalWeights(current.weights.values.toList()))
        if(shut || c.profileId!=state.profileId || state.pieces.isEmpty() || state.pieces.size>3 ||
            state.pieces.keys.any{it !in 0..2}){cancel();return WbPlanDecision.Unavailable}
        val byMask=c.shapes.associateBy{it.mask}
        if(state.pieces.values.any{it !in byMask}){cancel();return WbPlanDecision.Unavailable}
        val next=Key(state.target,state.profileId,state.board,state.pieces.toSortedMap().toList(),c.revision,c.shapes.map{it.mask}.sorted(),c.weights.values.toList(),c.assistPace,c.comboPolicy,c.allowPlanMemory)
        if(next!=key){cancel();key=next}
        outcome?.let{return it}
        if(future?.isDone==false)return thinking()
        // After a cutoff, only a subsequent fresh stable request may start
        // a deeper pass. The largest bounded pass is not repeated endlessly
        // on an unchanged game screen; it is unknown, never a loss or move.
        val budgets=c.assistPace?.budgets?:defaultBudgets
        if(attempt>=budgets.size)return WbPlanDecision.Thinking("ยังไม่ยืนยันวิธีครบชุดในงบค้นหา • รอตรวจภาพใหม่ ไม่กดบล็อก")
        val firstAttempt=attempt==0
        val (ms,nodes)=budgets[attempt++]
        val lease=generation.get()
        val cacheInput=state.copy(pieces=next.pieces.toMap())
        val pieces=next.pieces.map{(slot,mask)->SimPiece(slot,byMask.getValue(mask))}
        future=try{executor.submit{
            // All disk I/O takes place on this background worker, never
            // on the capture/UI thread. Only the first pass probes disk.
            val recalled=if(firstAttempt&&c.allowPlanMemory)planCache?.lookup(cacheInput,c)else null
            if(recalled!=null){
                synchronized(this){
                    if(!shut&&generation.get()==lease&&key==next){
                        trace(null);outcome=recalled
                    }
                }
                return@submit
            }
            val result=runCatching{
                solver(SimBoard(next.board),pieces,SearchOptions(timeBudgetMs=ms,nodeBudget=nodes,maxMemoStates=50_000,
                    weights=c.weights,comboPolicy=c.comboPolicy,cancel={generation.get()!=lease || Thread.currentThread().isInterrupted}),c.shapes)
            }.getOrNull()
            synchronized(this){
                if(shut || generation.get()!=lease || key!=next)return@synchronized
                if(result==null){outcome=WbPlanDecision.Unavailable;return@synchronized}
                lastNodes=result.visitedNodes
                trace(result.toTraceJson().takeIf{it.toByteArray(Charsets.UTF_8).size<=32_768})
                // A complete found sequence is a constructive proof under
                // current observed board/rules, even if other branches were
                // cut off. Not a claim that the best global move was found.
                outcome=when{
                    result.completeBatch && result.steps.size==pieces.size &&
                        result.steps.map{it.action.slot}.toSet()==next.pieces.map{it.first}.toSet()->
                        WbPlanDecision.Ready(result.steps.map{step->WbControlAction(step.action.slot,step.action.x,step.action.y,step.result.board.bits)},
                            emptySearchExhausted=result.termination==SearchTermination.EXHAUSTED||result.emptyFinish,
                            comboPlanned=result.comboUtility!=null)
                    result.provenNoCompleteBatch->WbPlanDecision.NoCompleteBatch
                    else->null // cutoff or partial: no move authority
                }
            }
            // Publish a current result first so fsync does not delay advice.
            if(result!=null&&c.allowPlanMemory&&generation.get()==lease)
                planCache?.remember(cacheInput,c,result)
        }}catch(_:RejectedExecutionException){attempt--;null}
        return thinking()
    }
    private fun thinking()=WbPlanDecision.Thinking("กำลังคิดให้วางครบทุกชิ้น • รอบค้นหา $attempt/${key?.assistPace?.budgets?.size?:defaultBudgets.size} • ตรวจแล้ว $lastNodes สถานะ")
    @Synchronized override fun cancel(){
        generation.incrementAndGet();future?.cancel(true);executor.purge();future=null;key=null;outcome=null;attempt=0;lastNodes=0
    }
    @Synchronized override fun close(){
        if(shut)return;shut=true;cancel();executor.shutdownNow()
    }
}
