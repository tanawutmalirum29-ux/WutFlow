package com.wutflow.app.gardens

enum class WgScene { UNKNOWN, HOME, LEVEL_PREP, BOARD, OUT_OF_MOVES, OUT_OF_DARTS, COIN_CONFIRM, BOOSTER_OFFER, VICTORY, REWARD, DEFEAT, PAYMENT, PAUSED, LOADING }
enum class WgControl { START, PLAY, BOOSTER_1, BOOSTER_2, BOOSTER_3, DART, BUY_MOVES, BUY_DARTS, CONFIRM_COINS, CONTINUE, CLAIM, NEXT, RETRY, CLOSE }
enum class WgCurrency { UNKNOWN, COINS, REAL_MONEY, FREE }
enum class WgState { WAITING, PREPARING, PLAYING, TARGETING, BUYING, VERIFYING, VICTORY, REWARD, BLOCKED }
data class WgPoint(val x: Double, val y: Double) {
    fun valid() = x.isFinite() && y.isFinite() && x in 0.0..1.0 && y in 0.0..1.0
}
data class WgBounds(val left:Double,val top:Double,val right:Double,val bottom:Double) {
    fun valid()=listOf(left,top,right,bottom).all { it.isFinite() && it in 0.0..1.0 } && left<right && top<bottom
    fun contains(point:WgPoint)=valid() && point.valid() && point.x in left..right && point.y in top..bottom
}
data class WgCell(val row: Int, val col: Int, val point: WgPoint, val label: String, val confidence: Double,
                  val obstacleLayers: Int = 0, val targetIds: Set<String> = emptySet(), val bounds: WgBounds? = null)
data class WgObservation(
    val frameId: Long, val packageName: String, val scene: WgScene, val confidence: Double,
    val controls: Map<WgControl, WgPoint>, val selectedBoosters: Set<Int> = emptySet(),
    val targets: Map<String, Int> = emptyMap(), val moves: Int? = null, val darts: Int? = null,
    val coins: Int? = null, val board: List<WgCell> = emptyList(), val currency: WgCurrency = WgCurrency.UNKNOWN,
    val price: Int? = null, val stable: Boolean = false, val level: Int? = null,
    val dartArmed: Boolean = false, val boosterPrices: Map<Int,Int> = emptyMap(),
    val controlBounds: Map<WgControl, WgBounds> = emptyMap(),
    val boosterNeedsOffer:Set<Int> = emptySet(), val offerBooster:Int?=null
)
sealed interface WgAction {
    val control: WgControl?
    data class Tap(val point: WgPoint, override val control: WgControl? = null) : WgAction
    data class Swipe(val from: WgPoint, val to: WgPoint, override val control: WgControl? = null) : WgAction
}
data class WgStats(val roundsStarted: Int = 0, val wins: Int = 0, val losses: Int = 0,
                   val coinPurchases: Int = 0, val coinsSpent: Long = 0, val dartsUsed: Int = 0,
                   val fallbackMoves: Int = 0, val actions: Int = 0, val blocked: Int = 0)
data class WgDecision(val action: WgAction?, val state: WgState, val reason: String,
                      val victoryLocked: Boolean, val stats: WgStats)
