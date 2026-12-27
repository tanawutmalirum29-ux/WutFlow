package com.wutflow.app

/** The wheat cycle acts only on FarmState, our deterministic in-app sandbox.
 * No Android gesture API, display input or network calls exist here.
 */
enum class WheatOutcome {
    HARVESTED_AND_REPLANTED, PLANTED_EMPTY, SKIPPED_GROWING, BLOCKED_STORAGE, BLOCKED_SEED
}
enum class WheatRunStatus { RUNNING, COMPLETE, BLOCKED, STOPPED }
data class WheatPlotResult(val plotIndex: Int, val outcome: WheatOutcome, val wheatBefore: Int, val wheatAfter: Int)
data class WheatCycle(
    val farm: FarmState,
    val selected: List<Int>,
    val cursor: Int = 0,
    val results: List<WheatPlotResult> = emptyList(),
    val status: WheatRunStatus = WheatRunStatus.RUNNING
)
object HayDayWheatCycle {
    const val MAX_PLOTS = 6
    fun start(farm: FarmState, selected: Collection<Int>): WheatCycle {
        require(farm.plots.size in 1..MAX_PLOTS)
        require(selected.all { it in farm.plots.indices })
        require(farm.wheat >= 0 && farm.feed >= 0 && farm.eggs >= 0 && farm.occupied <= farm.capacity)
        val unique = selected.distinct().sorted()
        return WheatCycle(farm, unique, status = if (unique.isEmpty()) WheatRunStatus.COMPLETE else WheatRunStatus.RUNNING)
    }
    fun step(run: WheatCycle): WheatCycle {
        if (run.status != WheatRunStatus.RUNNING) return run
        val index = run.selected.getOrNull(run.cursor) ?: return run.copy(status = WheatRunStatus.COMPLETE)
        val state = run.farm
        val startWheat = state.wheat
        fun finish(outcome: WheatOutcome, updated: FarmState = state, blocked: Boolean = false): WheatCycle {
            val cursor = run.cursor + 1
            return run.copy(
                farm = updated, cursor = cursor,
                results = run.results + WheatPlotResult(index, outcome, startWheat, updated.wheat),
                status = when {
                    blocked -> WheatRunStatus.BLOCKED
                    cursor >= run.selected.size -> WheatRunStatus.COMPLETE
                    else -> WheatRunStatus.RUNNING
                }
            )
        }
        fun planted(wheat: Int): FarmState = state.copy(
            plots = state.plots.mapIndexed { i,p -> if (i == index) Plot.GROWING else p },
            wheat = wheat
        )
        return when (state.plots[index]) {
            Plot.GROWING -> finish(WheatOutcome.SKIPPED_GROWING)
            Plot.EMPTY -> if (state.wheat < 1) finish(WheatOutcome.BLOCKED_SEED, blocked = true)
                else finish(WheatOutcome.PLANTED_EMPTY, planted(state.wheat - 1))
            Plot.READY -> {
                // Harvest grants two wheat into actual storage before replanting one.
                // If storage cannot hold both, stop without changing this plot.
                if (state.free < 2) finish(WheatOutcome.BLOCKED_STORAGE, blocked = true)
                else finish(WheatOutcome.HARVESTED_AND_REPLANTED, planted(state.wheat + 2 - 1))
            }
        }
    }
    fun stop(run: WheatCycle): WheatCycle = if (run.status == WheatRunStatus.RUNNING)
        run.copy(status = WheatRunStatus.STOPPED) else run
    fun preview(farm: FarmState, selected: Collection<Int>): WheatCycle {
        var run = start(farm, selected)
        repeat(MAX_PLOTS) {
            if (run.status != WheatRunStatus.RUNNING) return run
            run = step(run)
        }
        return run
    }
}

/** Local template evidence only. Scores are matcher similarity, not a calibrated
 * probability or proof of game state. UNKNOWN is not treated as EMPTY.
 */
enum class WheatVisualState { READY, GROWING, EMPTY, UNKNOWN }
enum class WheatUnknownReason { MISSING_TEMPLATE, DUPLICATE_TEMPLATE, INVALID_ROI, DIFFERENT_PROFILE, OVERLAPPING_PLOTS, NO_IMAGE, MATCH_UNAVAILABLE, NO_MATCH, CONFLICT, LOW_MARGIN }
enum class WheatRecommendation { CHECK_STORAGE_AND_HARVEST_REPLANT, WAIT, CHECK_SEED_AND_PLANT, OBSERVE_AGAIN }
data class WheatTemplateInfo(val id: String, val profile: String, val threshold: Double, val roi: NormalizedRoi)
data class WheatTemplateSet(val ready: String? = null, val growing: String? = null, val empty: String? = null) {
    fun idFor(state: WheatVisualState): String? = when(state) {
        WheatVisualState.READY -> ready
        WheatVisualState.GROWING -> growing
        WheatVisualState.EMPTY -> empty
        WheatVisualState.UNKNOWN -> null
    }
    fun assign(state: WheatVisualState, id: String?): WheatTemplateSet = when(state) {
        WheatVisualState.READY -> copy(ready=id)
        WheatVisualState.GROWING -> copy(growing=id)
        WheatVisualState.EMPTY -> copy(empty=id)
        WheatVisualState.UNKNOWN -> this
    }
}
data class WheatEvidence(val state: WheatVisualState, val score: Double, val threshold: Double, val found: Boolean)
data class WheatPlotAnalysis(
    val state: WheatVisualState,
    val recommendation: WheatRecommendation,
    val reason: WheatUnknownReason? = null,
    val evidence: List<WheatEvidence> = emptyList()
)
object HayDayWheatInspector {
    val knownStates = listOf(WheatVisualState.READY, WheatVisualState.GROWING, WheatVisualState.EMPTY)
    private const val MIN_MARGIN = .04
    private fun area(roi:NormalizedRoi)=(roi.right-roi.left)*(roi.bottom-roi.top)
    private fun overlap(a:NormalizedRoi,b:NormalizedRoi):Double {
        val w=(minOf(a.right,b.right)-maxOf(a.left,b.left)).coerceAtLeast(0.0)
        val h=(minOf(a.bottom,b.bottom)-maxOf(a.top,b.top)).coerceAtLeast(0.0)
        return w*h/minOf(area(a),area(b))
    }
    private fun validPlotRoi(r:NormalizedRoi)=r.valid()&&r.right-r.left<=.55&&r.bottom-r.top<=.55&&area(r)<=.25
    private fun sameRoi(a:NormalizedRoi,b:NormalizedRoi):Boolean =
        kotlin.math.abs(a.left-b.left)<=.02&&kotlin.math.abs(a.top-b.top)<=.02&&
        kotlin.math.abs(a.right-b.right)<=.02&&kotlin.math.abs(a.bottom-b.bottom)<=.02
    fun validate(set: WheatTemplateSet, templates: Map<String,WheatTemplateInfo>): WheatUnknownReason? {
        val ids=knownStates.map{set.idFor(it)?:return WheatUnknownReason.MISSING_TEMPLATE}
        if(ids.distinct().size!=ids.size)return WheatUnknownReason.DUPLICATE_TEMPLATE
        val list=ids.map{templates[it]?:return WheatUnknownReason.MISSING_TEMPLATE}
        if(list.map{it.profile}.distinct().size!=1)return WheatUnknownReason.DIFFERENT_PROFILE
        if(list.any{!validPlotRoi(it.roi)}||list.any{!sameRoi(it.roi,list[0].roi)})return WheatUnknownReason.INVALID_ROI
        if(list.any{!it.threshold.isFinite()||it.threshold !in .5..1.0})return WheatUnknownReason.MATCH_UNAVAILABLE
        return null
    }
    fun overlappingSlots(sets: List<WheatTemplateSet>, templates: Map<String,WheatTemplateInfo>): Set<Int> {
        val rois=sets.mapIndexedNotNull{i,set->
            if(validate(set,templates)==null) i to templates.getValue(set.ready!!).roi else null
        }
        val out=mutableSetOf<Int>()
        for(i in rois.indices)for(j in i+1 until rois.size){
            if(overlap(rois[i].second,rois[j].second)>.25){out+=rois[i].first;out+=rois[j].first}
        }
        return out
    }
    // An unused slot may be empty. A partially configured or ambiguous plot is never ready.
    fun ready(sets: List<WheatTemplateSet>, templates: Map<String, WheatTemplateInfo>): Boolean {
        val assigned = sets.filter { it != WheatTemplateSet() }
        return sets.size <= HayDayWheatCycle.MAX_PLOTS && assigned.isNotEmpty() &&
            assigned.all { validate(it, templates) == null } &&
            assigned.map { templates.getValue(it.ready!!).profile }.distinct().size == 1 &&
            overlappingSlots(assigned, templates).isEmpty()
    }

    fun unknown(reason: WheatUnknownReason, evidence:List<WheatEvidence> = emptyList()) =
        WheatPlotAnalysis(WheatVisualState.UNKNOWN,WheatRecommendation.OBSERVE_AGAIN,reason,evidence)
    fun classify(evidence: List<WheatEvidence>): WheatPlotAnalysis {
        if(evidence.size!=knownStates.size||evidence.map{it.state}.toSet()!=knownStates.toSet()||
            evidence.any{!it.score.isFinite()||it.score !in 0.0..1.0||!it.threshold.isFinite()||it.threshold !in .5..1.0})
            return unknown(WheatUnknownReason.MATCH_UNAVAILABLE,evidence)
        val matches=evidence.filter{it.found&&it.score>=it.threshold}
        if(matches.isEmpty())return unknown(WheatUnknownReason.NO_MATCH,evidence)
        if(matches.size!=1)return unknown(WheatUnknownReason.CONFLICT,evidence)
        val winner=matches[0]
        val runnerUp=evidence.filter{it.state!=winner.state}.maxOf{it.score}
        if(winner.score-runnerUp<MIN_MARGIN)return unknown(WheatUnknownReason.LOW_MARGIN,evidence)
        val recommendation=when(winner.state){
            WheatVisualState.READY->WheatRecommendation.CHECK_STORAGE_AND_HARVEST_REPLANT
            WheatVisualState.GROWING->WheatRecommendation.WAIT
            WheatVisualState.EMPTY->WheatRecommendation.CHECK_SEED_AND_PLANT
            WheatVisualState.UNKNOWN->WheatRecommendation.OBSERVE_AGAIN
        }
        return WheatPlotAnalysis(winner.state,recommendation,evidence=evidence)
    }
}
