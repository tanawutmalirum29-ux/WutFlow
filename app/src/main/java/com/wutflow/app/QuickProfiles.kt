package com.wutflow.app

import java.util.Locale

/** Stable IDs are persisted. A running session is never restored from preferences. */
enum class Crop(val minutes: Int) { WHEAT(2), CORN(5) }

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
    data class Sandbox(val key: String, val plan: WorkflowPlan, val name: String? = null) : QuickProfile(key)
    data class Inspect(
        val captureName: String, val timestamp: Long, val sets: List<WheatTemplateSet>,
        val presetId: String? = null, val name: String? = null
    ) : QuickProfile(if (presetId == null) "hayday-image" else "preset-$presetId")

    companion object {
        val defaults = Crop.entries.map { Timer(it) } + Sandbox("farm", WorkflowPlan(listOf(
            FarmAction.PLANT, FarmAction.WAIT, FarmAction.HARVEST, FarmAction.MAKE_FEED,
            FarmAction.FEED_HEN, FarmAction.WAIT, FarmAction.COLLECT_EGG, FarmAction.SELL_EGG
        )))

        // Only complete, deterministic farm plans that succeed from the same fresh state as the runner.
        // Never strip unsupported instructions from a saved workflow to make it appear runnable.
        fun saved(plan: WorkflowPlan?, library: List<FlowProfile>): List<Sandbox> = buildList {
            fun ready(p: WorkflowPlan) = p.actions.isNotEmpty() && p.execute(FarmState()).failure == null
            if (plan != null && ready(plan)) add(Sandbox("saved", plan))
            for (flow in library) {
                if (flow.mode != FlowMode.SANDBOX || !FlowCompiler.validate(flow).valid) continue
                val code = FlowCompiler.compile(flow)
                if (code.size !in 1..WorkflowPlan.MAX_STEPS) continue
                val actions = code.mapNotNull { ((it as? FlowInstruction.Do)?.node as? FlowNode.Action)?.action }
                if (actions.size != code.size) continue
                val p = WorkflowPlan(actions)
                if (ready(p)) add(Sandbox("studio-${flow.id}", p, flow.name))
            }
        }
    }
}

fun Crop.label(thai: Boolean) = when (this) {
    Crop.WHEAT -> if (thai) "ข้าวสาลี" else "Wheat"
    Crop.CORN -> if (thai) "ข้าวโพด" else "Corn"
}
