package com.wutflow.app

sealed class QuickProfile(val id: String) {
    data class Harvest(val area: HarvestArea) : QuickProfile("harvest-${area.id}")
    data class Observe(val captureName: String, val timestamp: Long, val flow: FlowProfile) :
        QuickProfile("studio-${flow.id}")
    data class Inspect(
        val captureName: String, val timestamp: Long, val sets: List<WheatTemplateSet>,
        val presetId: String? = null, val name: String? = null
    ) : QuickProfile(if (presetId == null) "hayday-image" else "preset-$presetId")

    companion object {
        val defaults: List<QuickProfile> = listOf(Harvest(HarvestArea.redfinger), Harvest(HarvestArea.screen), Harvest(HarvestArea.center))

        fun ready(flow: FlowProfile, samples: Set<String>): Boolean {
            if (flow.mode != FlowMode.OBSERVE_ONLY || !FlowCompiler.validate(flow).valid) return false
            val code = FlowCompiler.compile(flow)
            val ids = code.mapNotNull {
                when (it) {
                    is FlowInstruction.Check -> it.predicate.templateId
                    is FlowInstruction.Do -> (it.node as? FlowNode.Detect)?.templateId
                }
            }
            return ids.isNotEmpty() && samples.containsAll(ids)
        }
    }
}
