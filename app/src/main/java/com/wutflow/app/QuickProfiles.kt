package com.wutflow.app

import java.util.Locale

/** Stable IDs are persisted. A running session is never restored from preferences. */
enum class Crop(val minutes: Int) { WHEAT(2), CORN(5), CARROT(10) }

/** Start and sample against Android elapsedRealtime, independent of wall clock changes and delayed callbacks. */
data class CropTimer(val crop: Crop, val startedMs: Long) {
    fun remainingSeconds(nowMs: Long): Long {
        val elapsed = (nowMs - startedMs).coerceAtLeast(0)
        return (crop.minutes * 60_000L - elapsed + 999L).coerceAtLeast(0) / 1000
    }
    fun display(nowMs: Long): String {
        val seconds = remainingSeconds(nowMs)
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }
}

sealed class QuickProfile(val id: String) {
    data class Timer(val crop: Crop) : QuickProfile("timer-${crop.name}")
    data class Observe(val captureName: String, val timestamp: Long, val flow: FlowProfile) :
        QuickProfile("studio-${flow.id}")
    data class Inspect(
        val captureName: String, val timestamp: Long, val sets: List<WheatTemplateSet>,
        val presetId: String? = null, val name: String? = null
    ) : QuickProfile(if (presetId == null) "hayday-image" else "preset-$presetId")

    companion object {
        val defaults: List<QuickProfile> = Crop.entries.map { Timer(it) }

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

fun Crop.label(thai: Boolean) = when (this) {
    Crop.WHEAT -> if (thai) "ข้าวสาลี" else "Wheat"
    Crop.CARROT -> if (thai) "แครอต" else "Carrot"
    Crop.CORN -> if (thai) "ข้าวโพด" else "Corn"
}
