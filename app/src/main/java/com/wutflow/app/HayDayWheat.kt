package com.wutflow.app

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
        return sets.size <= 6 && assigned.isNotEmpty() &&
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
