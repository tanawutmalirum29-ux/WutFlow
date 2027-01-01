package com.wutflow.app.block.simulator

/** Integer feature contract shared by offline training. Evaluation is not the
 * game's score: larger values are a survival/space preference only. */
data class EvalWeights(val values:List<Int> = DEFAULT) {
    init { require(values.size==FEATURE_NAMES.size && values.all{it in -10000..10000}) }
    fun evaluate(features:List<Int>):Long = values.indices.sumOf { values[it].toLong()*features[it] }
    companion object {
        val FEATURE_NAMES=listOf("empty_cells","mobility_permille","largest_empty_rectangle","open_3x3_windows",
            "isolated_empty_cells","empty_components","line_readiness")
        val DEFAULT=listOf(12,2,9,3,-20,-35,1)
    }
}
object WbBoardEvaluation {
    private const val LEFT=0x0101010101010101L
    private val RIGHT=LEFT shl 7
    private val windows=buildList {
        for(y in 0..5)for(x in 0..5)add((0x070707L shl (8*y+x)))
    }
    private fun neighbors(bits:Long):Long = ((bits and RIGHT.inv()) shl 1) or
        ((bits and LEFT.inv()) ushr 1) or (bits shl 8) or (bits ushr 8)
    fun features(board:SimBoard,corpus:List<SimShape>):List<Int> {
        val empty=board.bits.inv()
        val shapes=corpus.distinct()
        var anchors=0L;var legal=0L
        for(s in shapes) {
            anchors+=s.anchors.size
            legal+=s.anchors.count{it.bits and board.bits==0L}
        }
        var rectangle=0
        for(y0 in 0..7) {
            var cols=255
            for(y1 in y0..7) {
                cols=cols and ((empty ushr (8*y1)).toInt() and 255)
                if(cols==0)break
                var run=0;var longest=0
                for(x in 0..7) if(cols and (1 shl x)!=0){run++;longest=maxOf(longest,run)}else run=0
                rectangle=maxOf(rectangle,longest*(1+y1-y0))
            }
        }
        val open=windows.count{it and board.bits==0L}
        val isolated=java.lang.Long.bitCount(empty and neighbors(empty).inv())
        var rest=empty;var components=0
        while(rest!=0L) {
            components++
            var connected=rest and -rest
            while(true){
                val next=connected or (neighbors(connected) and rest)
                if(next==connected)break
                connected=next
            }
            rest=rest and connected.inv()
        }
        return listOf(java.lang.Long.bitCount(empty),if(anchors==0L)0 else (1000L*legal/anchors).toInt(),
            rectangle,open,isolated,components,WbBitboard.lineReadiness(board.bits))
    }
}
data class SearchOptions(
    val timeBudgetMs:Long=350L,
    val nodeBudget:Int=200_000,
    val maxMemoStates:Int=50_000,
    val maxAlternatives:Int=4,
    val weights:EvalWeights=EvalWeights(),
    val cancel:()->Boolean={false},
    val comboPolicy:WbComboPolicy?=null
) {
    init {
        require(timeBudgetMs in 1L..3_600_000L)
        require(nodeBudget in 1..10_000_000)
        require(maxMemoStates in 0..1_000_000)
        require(maxAlternatives in 0..16)
    }
}
enum class SearchTermination { EXHAUSTED,EMPTY_GOAL,TIME_BUDGET,NODE_BUDGET,CANCELLED }
data class PlanStep(val action:SimAction,val shape:SimShape,val before:SimBoard,val placed:SimBoard,val result:SimResult)
data class PlanAlternative(val steps:List<PlanStep>,val evaluation:Long)
data class SearchPlan(
    val steps:List<PlanStep>,val requestedPieces:Int,val evaluation:Long,
    val termination:SearchTermination,val visitedNodes:Int,val elapsedMs:Long,
    val alternatives:List<PlanAlternative>,
    val comboUtility:Long?=null
) {
    val completed:Int get()=steps.size
    val completeBatch:Boolean get()=completed==requestedPieces
    val provenNoCompleteBatch:Boolean get()=!completeBatch && termination==SearchTermination.EXHAUSTED
    val emptyFinish:Boolean get()=completeBatch && steps.lastOrNull()?.result?.board?.bits==0L
    /** Structured actual search trace, independent of Android/JSON dependency. */
    fun toTraceJson():String {
        fun trace(seq:List<PlanStep>)=seq.joinToString(prefix="[",postfix="]"){s->
            "{\"slot\":${s.action.slot},\"x\":${s.action.x},\"y\":${s.action.y},\"mask\":\"${s.shape.mask}\","+
                "\"before\":\"${s.before.toHex()}\",\"placed\":\"${s.placed.toHex()}\",\"after\":\"${s.result.board.toHex()}\","+
                "\"cleared_rows_mask\":${s.result.clearedRowsMask},\"cleared_cols_mask\":${s.result.clearedColsMask},"+
                "\"removed_cells\":${s.result.removedCells}}"
        }
        val others=alternatives.joinToString(prefix="[",postfix="]"){"{\"steps\":${trace(it.steps)},\"evaluation\":${it.evaluation}}"}
        return "{\"schema_version\":1,\"source\":\"solver_search_trace\",\"steps\":${trace(steps)},\"completed\":$completed,"+
            "\"requested_pieces\":$requestedPieces,\"complete_batch\":$completeBatch,\"termination\":\"${termination.name}\","+
            "\"visited_nodes\":$visitedNodes,\"elapsed_ms\":$elapsedMs,\"evaluation\":$evaluation,\"alternatives\":$others,"+
            "\"combo_policy_utility\":${comboUtility ?: "null"},\"proven_no_complete_batch\":$provenNoCompleteBatch}"
    }
}

/** Search over all legal positions and every permutation of remaining actual
 * slots. If two masks are identical their symmetric order is visited once.
 * An exhausted search certifies completeness/no completion only under these
 * exact rules and current supplied batch; a truncated search does not. */
object WbSolver {
    private data class Key(val bits:Long,val remaining:Int,val clearSequence:Int)
    private data class Candidate(val pieceIndex:Int,val anchor:SimShape.Anchor,val result:SimResult)
    fun plan(board:SimBoard,pieces:List<SimPiece>,options:SearchOptions=SearchOptions(),corpus:List<SimShape> = emptyList()):SearchPlan {
        require(pieces.size<=3 && pieces.map{it.slot}.distinct().size==pieces.size)
        val start=System.nanoTime()
        val shapeCorpus=corpus.distinct()
        fun elapsed()=(System.nanoTime()-start)/1_000_000L
        val memo=HashSet<Key>()
        val evalCache=HashMap<Long,Long>()
        val comboCache=HashMap<Int,Long>()
        var visited=0
        var termination=SearchTermination.EXHAUSTED
        fun stopped():Boolean {
            if(termination!=SearchTermination.EXHAUSTED)return true
            termination=when {
                options.cancel()->SearchTermination.CANCELLED
                elapsed()>=options.timeBudgetMs->SearchTermination.TIME_BUDGET
                visited>=options.nodeBudget->SearchTermination.NODE_BUDGET
                else->return false
            }
            return true
        }
        fun evaluate(b:SimBoard):Long {
            evalCache[b.bits]?.let{return it}
            val v=options.weights.evaluate(WbBoardEvaluation.features(b,shapeCorpus))
            if(evalCache.size<options.maxMemoStates)evalCache[b.bits]=v
            return v
        }
        var best=PlanAlternative(emptyList(),Long.MIN_VALUE)
        val alternatives=mutableListOf<PlanAlternative>()
        val path=ArrayList<PlanStep>(3)
        fun compare(a:PlanAlternative,b:PlanAlternative):Int {
            val depth=a.steps.size.compareTo(b.steps.size)
            if(depth!=0)return depth
            // Empty after ALL requested pieces outranks every nonempty legal finish.
            // Partial clears remain ordinary partial states.
            if(a.steps.size==pieces.size && pieces.isNotEmpty()){
                val ea=a.steps.last().result.board.bits==0L;val eb=b.steps.last().result.board.bits==0L
                if(ea!=eb)return ea.compareTo(eb)
            }
            return a.evaluation.compareTo(b.evaluation)
        }
        fun offer(b:SimBoard){
            if(path.size<best.steps.size) return
            val combo=options.comboPolicy?.let{policy->
                val sequence=path.fold(1){a,s->a*17+s.result.clearedLines}
                comboCache.getOrPut(sequence){policy.utility(path.map{it.result.clearedLines})}
            }?:0L
            val v=evaluate(b)+combo
            val candidate=PlanAlternative(path.toList(),v)
            if(compare(candidate,best)>0)best=candidate
            if(options.maxAlternatives==0||candidate.steps.isEmpty())return
            // Keep the best actual trace for each different first action, not
            // arbitrary millions of duplicated branches.
            val i=alternatives.indexOfFirst{it.steps.first().action==candidate.steps.first().action}
            if(i>=0){
                if(compare(candidate,alternatives[i])<=0)return
                alternatives[i]=candidate
            }else{
                if(alternatives.size>=options.maxAlternatives+1&&compare(candidate,alternatives.last())<=0)return
                alternatives+=candidate
            }
            alternatives.sortWith{a,b->compare(b,a)}
            if(alternatives.size>options.maxAlternatives+1)alternatives.removeAt(alternatives.lastIndex)
        }
        fun dfs(b:SimBoard,remaining:Int) {
            if(stopped())return
            visited++
            offer(b)
            if(remaining==0){
                if(options.comboPolicy==null&&pieces.isNotEmpty()&&b.bits==0L)termination=SearchTermination.EMPTY_GOAL
                return
            }
            // Same terminal board can have a different combo trajectory;
            // never prune a distinct line-clear sequence as equivalent.
            val clearSequence=if(options.comboPolicy==null)0 else path.fold(1){a,s->a*17+s.result.clearedLines}
            val key=Key(b.bits,remaining,clearSequence)
            if(key in memo)return
            if(memo.size<options.maxMemoStates)memo.add(key)
            val candidates=ArrayList<Candidate>()
            val seenShapes=HashSet<SimShape>()
            // Include all permutations, except exact shape duplicates.
            for(i in pieces.indices.sortedBy{pieces[it].slot}) {
                if(remaining and (1 shl i)==0 || !seenShapes.add(pieces[i].shape))continue
                val shape=pieces[i].shape
                for(anchor in shape.anchors){
                    if(stopped())return
                    val result=WbBitboard.applyAnchor(b,anchor)?:continue
                    candidates+=Candidate(i,anchor,result)
                }
            }
            // Clearing more cells and opening space first gives legal complete
            // candidates early. Ranking does not prune non-equivalent orders.
            candidates.sortWith(compareByDescending<Candidate>{it.result.removedCells}
                .thenBy{it.result.board.occupiedCells}.thenByDescending{pieces[it.pieceIndex].shape.cellCount}
                .thenBy{pieces[it.pieceIndex].slot}.thenBy{it.anchor.y}.thenBy{it.anchor.x})
            for(c in candidates){
                if(stopped())return
                val p=pieces[c.pieceIndex]
                path+=PlanStep(SimAction(p.slot,c.anchor.x,c.anchor.y),p.shape,b,SimBoard(b.bits or c.anchor.bits),c.result)
                dfs(c.result.board,remaining and (1 shl c.pieceIndex).inv())
                path.removeAt(path.lastIndex)
            }
        }
        // No partial action is returned for an immediate cancellation.
        dfs(board,(1 shl pieces.size)-1)
        if(best.evaluation==Long.MIN_VALUE)best=PlanAlternative(emptyList(),0L)
        val others=alternatives.filter{it.steps!=best.steps}.take(options.maxAlternatives)
        return SearchPlan(best.steps,pieces.size,best.evaluation,termination,visited,elapsed(),others,options.comboPolicy?.utility(best.steps.map{it.result.clearedLines}))
    }
}
