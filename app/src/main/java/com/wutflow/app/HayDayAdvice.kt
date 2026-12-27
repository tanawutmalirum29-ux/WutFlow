package com.wutflow.app

// These values are entered by the user; no claim that P0 recognizes a game screen.
// A null answer means unknown, not false. Recommendations never execute actions.
data class ObservedFarm(
    val storageFree: Boolean? = null,
    val cropReady: Boolean? = null,
    val animalHungry: Boolean? = null,
    val feedAvailable: Boolean? = null
)
enum class Advice { NEED_OBSERVATION, MAKE_SPACE, HARVEST, FEED, CHECK_PRODUCTION, NO_CLEAR_TASK }
object HayDayAdvice {
    fun suggest(farm: ObservedFarm): Advice {
        if (farm.storageFree == null || farm.cropReady == null ||
            farm.animalHungry == null || farm.feedAvailable == null) {
            return Advice.NEED_OBSERVATION
        }
        return when {
            !farm.storageFree -> Advice.MAKE_SPACE
            farm.cropReady -> Advice.HARVEST
            farm.animalHungry && farm.feedAvailable -> Advice.FEED
            farm.animalHungry -> Advice.CHECK_PRODUCTION
            else -> Advice.NO_CLEAR_TASK
        }
    }
}
