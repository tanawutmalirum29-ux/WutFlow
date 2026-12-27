package com.wutflow.app

enum class Plot { EMPTY, GROWING, READY }
enum class FarmAction {
    PLANT, WAIT, HARVEST, MAKE_FEED, FEED_HEN, COLLECT_EGG, SELL_EGG
}
enum class FarmMessage {
    PLANTED, TIME_PASSED, HARVESTED, FEED_MADE, HEN_FED, EGG_COLLECTED, EGG_SOLD,
    NO_FREE_PLOT, NO_SEED, NO_RIPE_PLOT, STORAGE_FULL, NEED_WHEAT,
    NEED_FEED, HEN_BUSY, EGG_NOT_READY, NO_EGG
}
data class FarmState(
    val plots: List<Plot> = List(6) { Plot.EMPTY },
    val wheat: Int = 6,
    val feed: Int = 0,
    val eggs: Int = 0,
    val henFed: Boolean = false,
    val henEggReady: Boolean = false,
    val coins: Int = 0,
    val turns: Int = 0,
    val capacity: Int = 30
) {
    val occupied: Int get() = wheat + feed + eggs
    val free: Int get() = capacity - occupied
}
data class FarmResult(val state: FarmState, val message: FarmMessage, val success: Boolean)

// Deterministic local simulator. No package inspection, capture, or gesture API.
object FarmEngine {
    fun act(state: FarmState, action: FarmAction): FarmResult {
        fun ok(next: FarmState, message: FarmMessage) = FarmResult(next, message, true)
        fun no(message: FarmMessage) = FarmResult(state, message, false)
        fun replace(index: Int, plot: Plot) = state.plots.toMutableList().apply { this[index] = plot }.toList()
        return when (action) {
            FarmAction.PLANT -> {
                val empty = state.plots.indexOf(Plot.EMPTY)
                when {
                    empty < 0 -> no(FarmMessage.NO_FREE_PLOT)
                    state.wheat < 1 -> no(FarmMessage.NO_SEED)
                    else -> ok(state.copy(plots = replace(empty, Plot.GROWING), wheat = state.wheat - 1), FarmMessage.PLANTED)
                }
            }
            FarmAction.WAIT -> ok(
                state.copy(
                    plots = state.plots.map { if (it == Plot.GROWING) Plot.READY else it },
                    henFed = false,
                    henEggReady = state.henEggReady || state.henFed,
                    turns = state.turns + 1
                ), FarmMessage.TIME_PASSED
            )
            FarmAction.HARVEST -> {
                val ripe = state.plots.indexOf(Plot.READY)
                when {
                    ripe < 0 -> no(FarmMessage.NO_RIPE_PLOT)
                    state.free < 2 -> no(FarmMessage.STORAGE_FULL)
                    else -> ok(state.copy(plots = replace(ripe, Plot.EMPTY), wheat = state.wheat + 2), FarmMessage.HARVESTED)
                }
            }
            FarmAction.MAKE_FEED -> if (state.wheat < 2) no(FarmMessage.NEED_WHEAT)
                else ok(state.copy(wheat = state.wheat - 2, feed = state.feed + 1), FarmMessage.FEED_MADE)
            FarmAction.FEED_HEN -> when {
                state.henFed || state.henEggReady -> no(FarmMessage.HEN_BUSY)
                state.feed < 1 -> no(FarmMessage.NEED_FEED)
                else -> ok(state.copy(feed = state.feed - 1, henFed = true), FarmMessage.HEN_FED)
            }
            FarmAction.COLLECT_EGG -> when {
                !state.henEggReady -> no(FarmMessage.EGG_NOT_READY)
                state.free < 1 -> no(FarmMessage.STORAGE_FULL)
                else -> ok(state.copy(eggs = state.eggs + 1, henEggReady = false), FarmMessage.EGG_COLLECTED)
            }
            FarmAction.SELL_EGG -> if (state.eggs == 0) no(FarmMessage.NO_EGG)
                else ok(state.copy(eggs = state.eggs - 1, coins = state.coins + 10), FarmMessage.EGG_SOLD)
        }
    }
    fun recommend(state: FarmState): FarmAction? = when {
        state.eggs > 0 -> FarmAction.SELL_EGG
        state.henEggReady && state.free >= 1 -> FarmAction.COLLECT_EGG
        state.plots.contains(Plot.READY) && state.free >= 2 -> FarmAction.HARVEST
        !state.henFed && !state.henEggReady && state.feed > 0 -> FarmAction.FEED_HEN
        !state.henFed && !state.henEggReady && state.wheat >= 3 -> FarmAction.MAKE_FEED
        state.plots.contains(Plot.EMPTY) && state.wheat > 0 -> FarmAction.PLANT
        state.henFed || state.plots.contains(Plot.GROWING) -> FarmAction.WAIT
        else -> null
    }
}
