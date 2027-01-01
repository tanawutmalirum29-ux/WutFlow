package com.wutflow.app.block.simulator

/** Metadata is not cryptographic proof of an external game by itself.
 * Caller must supply reviewed evidence records from the authorized real game.
 * Never convert test fixtures or synthetic replay into real observations. */
data class ConfirmedMask(
    val profileId:String,val mask:String,val status:String,val source:String,val evidenceSha256:String
)
data class ObservedRuleTransition(
    val profileId:String,val sessionId:String,val evidenceId:String,val evidenceSha256:String,
    val source:String,val before:SimBoard,val shapeMask:String,val x:Int,val y:Int,val after:SimBoard,
    val observedRowsMask:Int?,val observedColsMask:Int?
)
enum class RuleCoverage { NO_CLEAR,ROW_ONLY,COLUMN_ONLY,SIMULTANEOUS_INTERSECTION }
data class RuleGateReport(
    val ready:Boolean,val coverage:Set<RuleCoverage>,val replayed:Int,val issues:List<String>
)
class VerifiedCorpus private constructor(val profileId:String,val shapes:List<SimShape>) {
    companion object {
        internal fun create(profile:String,shapes:List<SimShape>)=VerifiedCorpus(profile,shapes.toList())
    }
}
data class CorpusGateResult(val report:RuleGateReport,val corpus:VerifiedCorpus?)
object WbRuleGate {
    private val hashPattern=Regex("[a-f0-9]{64}")
    private fun validId(id:String)=id.isNotBlank()&&id.length<=256
    /** Only after all four independent real-event classes match both simulators
     * with known masks. Divergent or malformed evidence blocks promotion.
     * Rule verification covers line clears only; refill/game-over are not
     * established by this check. Evidence must be independently reviewed. */
    fun verify(profileId:String,registry:List<ConfirmedMask>,transitions:List<ObservedRuleTransition>):CorpusGateResult {
        val issues=mutableListOf<String>()
        val coverage=mutableSetOf<RuleCoverage>()
        val shapes=linkedMapOf<String,SimShape>()
        if(!validId(profileId))issues+="invalid_profile"
        for(r in registry) {
            if(r.profileId!=profileId){issues+="shape_profile_mismatch";continue}
            if(r.status!="confirmed")continue
            if(r.source!="user_tap_on_game_overlay" || !hashPattern.matches(r.evidenceSha256)){issues+="invalid_shape_evidence";continue}
            val shape=try{SimShape.parse(r.mask)}catch(_:IllegalArgumentException){null}
            if(shape==null){issues+="invalid_shape_mask";continue}
            shapes.putIfAbsent(r.mask,shape)
        }
        if(shapes.isEmpty())issues+="no_confirmed_shapes"
        val ids=mutableSetOf<String>();val hashes=mutableSetOf<String>()
        var replayed=0
        for(t in transitions) {
            if(t.profileId!=profileId || t.source!="real" || !validId(t.sessionId) ||
                !validId(t.evidenceId) || !hashPattern.matches(t.evidenceSha256)) {
                issues+="invalid_transition_provenance";continue
            }
            if(!ids.add(t.evidenceId) || !hashes.add(t.evidenceSha256)){issues+="duplicate_transition_evidence";continue}
            val s=shapes[t.shapeMask]
            if(s==null){issues+="unconfirmed_transition_shape";continue}
            val a=WbBitboard.apply(t.before,s,t.x,t.y)
            val b=WbReference.apply(t.before,s,t.x,t.y)
            if(a==null || a!=b || a.board!=t.after) {issues+="replay_mismatch:${t.evidenceId}";continue}
            val r=t.observedRowsMask;val c=t.observedColsMask
            if(r==null || c==null || r !in 0..255 || c !in 0..255 ||
                a.clearedRowsMask!=r || a.clearedColsMask!=c) {issues+="unverified_axis_evidence:${t.evidenceId}";continue}
            replayed++
            coverage+=when {
                r!=0 && c!=0->RuleCoverage.SIMULTANEOUS_INTERSECTION
                r!=0->RuleCoverage.ROW_ONLY
                c!=0->RuleCoverage.COLUMN_ONLY
                else->RuleCoverage.NO_CLEAR
            }
        }
        val missing=RuleCoverage.entries.toSet()-coverage
        if(missing.isNotEmpty())issues+="missing_coverage:${missing.joinToString(",")}"
        val ready=issues.isEmpty()
        return CorpusGateResult(RuleGateReport(ready,coverage.toSet(),replayed,issues.toList()),
            if(ready)VerifiedCorpus.create(profileId,shapes.values.toList()) else null)
    }
}

/** A sequence of recorded complete trays from a real session. No random piece
 * generation; caller records observed tray order and provides evidence IDs. */
data class ObservedBatchSeries(val profileId:String,val sessionId:String,val source:String,
    val evidenceIds:List<String>,val batches:List<List<String>>)
data class FutureRisk(
    val completedTrials:Int,val censoredTrials:Int,val requestedTrials:Int,val horizon:Int,
    val survivedHorizon:Int,val meanCompletedBatches:Double?,val worstCompletedBatches:Int?,
    val varianceCompletedBatches:Double?
) {
    val survivalRate:Double? get()=if(completedTrials==0)null else survivedHorizon.toDouble()/completedTrials
}
data class FuturePlanResult(val plan:PlanAlternative,val risk:FutureRisk)
data class FutureComparison(val results:List<FuturePlanResult>,val rejectedSamples:Int,val source:String="observed_batch_replay")

/** Evaluate complete current-batch alternatives against the same actual future
 * sequences. A truncated failed search is censored, not counted as loss.
 * Outcome rate is empirical for those samples; never a game RNG guarantee. */
object WbFuturePlanner {
    fun compare(
        plan:SearchPlan,corpus:VerifiedCorpus,series:List<ObservedBatchSeries>,
        horizon:Int,timeBudgetMs:Long=3000L,nodeBudgetPerBatch:Int=50_000,
        weights:EvalWeights=EvalWeights(),cancel:()->Boolean={false}
    ):FutureComparison {
        require(horizon in 1..10 && timeBudgetMs in 1..3_600_000L && nodeBudgetPerBatch in 1..1_000_000)
        val start=System.nanoTime()
        fun elapsed()=(System.nanoTime()-start)/1_000_000L
        val verified=corpus.shapes.associateBy{it.mask}
        val seen=HashSet<String>()
        val usable=series.asSequence().filter { s ->
            s.profileId==corpus.profileId && s.sessionId.isNotBlank() && s.source=="real" &&
                s.batches.size>=horizon && s.evidenceIds.size==s.batches.size &&
                s.evidenceIds.all{it.isNotBlank()} && s.evidenceIds.distinct().size==s.evidenceIds.size &&
                s.batches.all{batch->batch.size==3 && batch.all{it in verified}} &&
                s.evidenceIds.none{it in seen}
        }.map { sample -> seen.addAll(sample.evidenceIds);sample }.toList()
        val candidates=(listOf(PlanAlternative(plan.steps,plan.evaluation))+plan.alternatives)
            .filter{it.steps.size==plan.requestedPieces && it.steps.isNotEmpty() && it.steps.all{s->s.shape.mask in verified}}
            .distinctBy{it.steps.map { s->s.action }}
        // Allocate a shared budget, cycling alternatives so the first one
        // cannot monopolize all samples. Incomplete outcomes stay censored.
        val outcomes=Array(candidates.size){mutableListOf<Int>()}
        val censored=IntArray(candidates.size)
        for(sample in usable)for(i in candidates.indices) {
            if(cancel() || elapsed()>=timeBudgetMs){censored[i]++;continue}
            var board=candidates[i].steps.last().result.board
            var survived=0;var unknown=false
            for(batch in sample.batches.take(horizon)){
                val remaining=timeBudgetMs-elapsed()
                if(cancel() || remaining<1){unknown=true;break}
                val pieces=batch.mapIndexed { slot,mask->SimPiece(slot,verified.getValue(mask)) }
                val search=WbSolver.plan(board,pieces,SearchOptions(timeBudgetMs=minOf(remaining,350),
                    nodeBudget=nodeBudgetPerBatch,weights=weights,cancel=cancel),corpus.shapes)
                if(!search.completeBatch){
                    if(!search.provenNoCompleteBatch)unknown=true
                    break
                }
                board=search.steps.last().result.board
                survived++
            }
            if(unknown)censored[i]++ else outcomes[i]+=survived
        }
        val results=candidates.mapIndexed{i,c->
            val n=outcomes[i].size
            val avg=if(n==0)null else outcomes[i].average()
            val variance=avg?.let{a->outcomes[i].sumOf{(it-a)*(it-a)}/n}
            FuturePlanResult(c,FutureRisk(n,censored[i],usable.size,horizon,outcomes[i].count{it==horizon},
                avg,outcomes[i].minOrNull(),variance))
        }
        return FutureComparison(results,series.size-usable.size)
    }
}
