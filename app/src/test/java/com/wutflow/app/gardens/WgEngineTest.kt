package com.wutflow.app.gardens

import org.junit.Assert.*
import org.junit.Test

class WgEngineTest {
    private val point = WgPoint(.5,.5)
    private val target = WgCell(2,2,point,"apple",.98,targetIds=setOf("apple"))
    private fun obs(n: Long, scene: WgScene, vararg controls: WgControl) =
        WgObservation(n,WgEngine.PACKAGE,scene,.99,controls.associateWith { point },
            stable=true,level=1)
    private fun board(n: Long, darts: Int=1, armed: Boolean=false, moves: Int=6) =
        obs(n,WgScene.BOARD,WgControl.DART).copy(targets=mapOf("apple" to 1),
            darts=darts, moves=moves, board=listOf(target),dartArmed=armed,coins=5000)
    private fun control(d: WgDecision,c: WgControl) = assertEquals(c,d.action?.control)
    @Test fun prepVerifiesEveryBoosterBeforePlay() {
        val e = WgEngine()
        control(e.step(obs(1,WgScene.HOME,WgControl.START)),WgControl.START)
        val p = obs(2,WgScene.LEVEL_PREP,WgControl.BOOSTER_1,WgControl.BOOSTER_2,WgControl.BOOSTER_3,WgControl.PLAY).copy(boosterPrices=mapOf(1 to 0,2 to 0,3 to 0))
        control(e.step(p),WgControl.BOOSTER_1)
        assertNull(e.step(p.copy(frameId=3)).action)
        control(e.step(p.copy(frameId=4,selectedBoosters=setOf(1))),WgControl.BOOSTER_2)
        control(e.step(p.copy(frameId=5,selectedBoosters=setOf(1,2))),WgControl.BOOSTER_3)
        control(e.step(p.copy(frameId=6,selectedBoosters=setOf(1,2,3))),WgControl.PLAY)
        val d=e.step(board(7)); assertTrue(d.victoryLocked); assertEquals(1,d.stats.roundsStarted)
    }
    @Test fun unlimitedAutoSelectedMiddleIsNeverTappedOrPurchased() {
        val e=WgEngine()
        val prep=obs(1,WgScene.LEVEL_PREP,WgControl.BOOSTER_1,WgControl.BOOSTER_2,
            WgControl.BOOSTER_3,WgControl.PLAY).copy(selectedBoosters=setOf(2),
            boosterPrices=mapOf(1 to 0,3 to 0))
        control(e.step(prep),WgControl.BOOSTER_1)
        assertNull(e.step(prep.copy(frameId=2)).action)
        control(e.step(prep.copy(frameId=3,selectedBoosters=setOf(1,2))),WgControl.BOOSTER_3)
        val ready=e.step(prep.copy(frameId=4,selectedBoosters=setOf(1,2,3)))
        control(ready,WgControl.PLAY)
        assertTrue(ready.victoryLocked)
        assertEquals(0,ready.stats.coinPurchases)
        assertEquals(0L,ready.stats.coinsSpent)
    }
    @Test fun unreadableOrExpiredMiddleCannotBeTreatedAsAutoSelected() {
        val e=WgEngine()
        val prep=obs(1,WgScene.LEVEL_PREP,WgControl.BOOSTER_1,WgControl.BOOSTER_2,
            WgControl.BOOSTER_3,WgControl.PLAY).copy(selectedBoosters=setOf(1,3))
        val result=e.step(prep)
        assertNull(result.action)
        assertEquals(WgState.WAITING,result.state)
    }
    @Test fun victoryContinueOnlyOnceThenReadNewHomeLevel() {
        val e=WgEngine()
        val first=e.step(board(1).copy(level=19001,targets=emptyMap()))
        assertTrue(first.victoryLocked)
        val victory=obs(2,WgScene.VICTORY,WgControl.CONTINUE).copy(level=null)
        val completed=e.step(victory)
        control(completed,WgControl.CONTINUE)
        assertEquals(1,completed.stats.wins)
        assertNull(e.step(victory.copy(frameId=3)).action)
        assertEquals(1,e.step(victory.copy(frameId=4)).stats.wins)
        val next=e.step(obs(5,WgScene.HOME,WgControl.START).copy(level=19002))
        control(next,WgControl.START)
        assertEquals(1,next.stats.wins)
        assertNull(e.step(obs(6,WgScene.HOME,WgControl.START).copy(level=19002)).action)
    }
    @Test fun dartUsesExplicitArmAndVerifiedDepletion() {
        val e=WgEngine()
        control(e.step(board(1)),WgControl.DART)
        assertNull(e.step(board(2)).action)
        val selected=e.step(board(3,armed=true))
        assertEquals(WgAction.Tap(point),selected.action)
        assertNull(e.step(board(4,armed=true)).action)
        val d=e.step(board(5,darts=0).copy(targets=mapOf("apple" to 0)))
        assertNull(d.action); assertEquals(1,d.stats.dartsUsed); assertTrue(d.victoryLocked)
        val win=e.step(obs(6,WgScene.VICTORY,WgControl.CONTINUE))
        assertFalse(win.victoryLocked); assertEquals(1,win.stats.wins)
    }
    @Test fun dartProgressUsesGoalCountWithoutRequiringVisualDestructionOrInventory() {
        val e=WgEngine()
        control(e.step(board(1)),WgControl.DART)
        assertNotNull(e.step(board(2,armed=true)).action)
        // A target decrease observed while the dart mode is still active is
        // not a completion receipt. Never send a duplicate board tap.
        val active=e.step(board(3,armed=true).copy(targets=mapOf("apple" to 0),darts=null))
        assertNull(active.action)
        assertEquals(0,active.stats.dartsUsed)
        // A positive checkmark decoded as explicit zero on the fresh unarmed
        // board is progress even with an unreadable inventory badge.
        val done=e.step(board(4).copy(targets=mapOf("apple" to 0),darts=null))
        assertNull(done.action)
        assertEquals(1,done.stats.dartsUsed)
        assertTrue(done.victoryLocked)
    }
    @Test fun missingGoalIsNotCompletedAndNeverAuthorizesDuplicateDart() {
        val e=WgEngine()
        control(e.step(board(1)),WgControl.DART)
        assertNotNull(e.step(board(2,armed=true)).action)
        val unknown=e.step(board(3).copy(targets=emptyMap(),darts=null))
        assertNull(unknown.action)
        assertEquals(0,unknown.stats.dartsUsed)
        assertTrue(unknown.victoryLocked)
    }
    @Test fun purchaseConfirmsCoinPriceResourceAndExactBalanceDelta() {
        val e=WgEngine(100)
        e.step(board(1).copy(targets=emptyMap()))
        val out=obs(2,WgScene.OUT_OF_MOVES,WgControl.BUY_MOVES)
            .copy(currency=WgCurrency.COINS,price=900,coins=5000,moves=0)
        control(e.step(out),WgControl.BUY_MOVES)
        control(e.step(out.copy(frameId=3,scene=WgScene.COIN_CONFIRM,controls=mapOf(WgControl.CONFIRM_COINS to point))),WgControl.CONFIRM_COINS)
        val receipt=e.step(board(4,moves=5).copy(coins=4100,targets=emptyMap()))
        assertEquals(900L,receipt.stats.coinsSpent); assertEquals(1,receipt.stats.coinPurchases)
    }
    @Test fun plusOpensOfferThenBuysWithCoinsThenSelectsAndPlays() {
        val e=WgEngine()
        val prep=obs(1,WgScene.LEVEL_PREP,WgControl.BOOSTER_1,WgControl.BOOSTER_2,WgControl.BOOSTER_3,WgControl.PLAY)
            .copy(boosterNeedsOffer=setOf(1,3),boosterPrices=mapOf(2 to 0))
        control(e.step(prep),WgControl.BOOSTER_1)
        val offer=obs(2,WgScene.BOOSTER_OFFER,WgControl.CONFIRM_COINS)
            .copy(offerBooster=1,price=1300,currency=WgCurrency.COINS)
        assertNull(e.step(offer).action) // balance was covered
        val buy=e.step(offer.copy(frameId=3,coins=5000))
        control(buy,WgControl.CONFIRM_COINS)
        assertNull(e.step(offer.copy(frameId=4,coins=5000)).action)
        val stocked=prep.copy(frameId=5,boosterNeedsOffer=setOf(3),boosterPrices=mapOf(1 to 0,2 to 0))
        val select=e.step(stocked)
        assertEquals(1300L,select.stats.coinsSpent)
        control(select,WgControl.BOOSTER_1)
        control(e.step(stocked.copy(frameId=6,selectedBoosters=setOf(1))),WgControl.BOOSTER_2)
        control(e.step(stocked.copy(frameId=7,selectedBoosters=setOf(1,2))),WgControl.BOOSTER_3)
        val dynamite=offer.copy(frameId=8,offerBooster=3,price=1900,coins=3700)
        control(e.step(dynamite),WgControl.CONFIRM_COINS)
        val all=stocked.copy(frameId=9,selectedBoosters=setOf(1,2,3),boosterNeedsOffer=emptySet(),boosterPrices=emptyMap())
        val play=e.step(all)
        assertEquals(3200L,play.stats.coinsSpent)
        assertEquals(2,play.stats.coinPurchases)
        control(play,WgControl.PLAY)
    }

    @Test fun offerRequiresMatchingItemBalanceAndCoinCurrency() {
        val prep=obs(1,WgScene.LEVEL_PREP,WgControl.BOOSTER_1,WgControl.PLAY).copy(boosterNeedsOffer=setOf(1))
        val offer=obs(2,WgScene.BOOSTER_OFFER,WgControl.CONFIRM_COINS)
            .copy(offerBooster=1,price=1300,coins=5000,currency=WgCurrency.COINS)
        fun attempt(o:WgObservation):WgDecision {
            val e=WgEngine();control(e.step(prep),WgControl.BOOSTER_1);return e.step(o)
        }
        for (bad in listOf(offer.copy(offerBooster=3),offer.copy(currency=WgCurrency.REAL_MONEY),offer.copy(coins=100))){
            val result=attempt(bad); assertNull(result.action);assertEquals(WgState.BLOCKED,result.state)
        }
        assertNull(WgEngine().step(offer).action) // unsolicited
        assertNull(attempt(offer.copy(coins=null)).action)
        val clear=WgRect(0,0,50,50)
        assertNotNull(WgDispatchPolicy.points(prep,WgAction.Tap(point,WgControl.BOOSTER_1),1280,720,clear))
        assertNull(WgDispatchPolicy.points(prep.copy(boosterNeedsOffer=emptySet()),WgAction.Tap(point,WgControl.BOOSTER_1),1280,720,clear))
        assertNull(WgDispatchPolicy.points(prep,WgAction.Tap(point,WgControl.PLAY),1280,720,clear))
        assertNull(WgDispatchPolicy.points(offer.copy(coins=null),WgAction.Tap(point,WgControl.CONFIRM_COINS),1280,720,clear))
        assertNotNull(WgDispatchPolicy.points(offer,WgAction.Tap(point,WgControl.CONFIRM_COINS),1280,720,clear))
    }

    @Test fun paidBoosterMustHaveVerifiedPriceAndSelectionReceipt() {
        val e=WgEngine()
        val p=obs(1,WgScene.LEVEL_PREP,WgControl.BOOSTER_1,WgControl.BOOSTER_2)
            .copy(currency=WgCurrency.COINS,coins=1000,boosterPrices=mapOf(1 to 300,2 to 0))
        control(e.step(p),WgControl.BOOSTER_1)
        val post=e.step(p.copy(frameId=2,coins=700,selectedBoosters=setOf(1)))
        control(post,WgControl.BOOSTER_2); assertEquals(300L,post.stats.coinsSpent)
    }
    @Test fun stopOnWrongPackagePaymentReserveOrExit() {
        val e=WgEngine()
        assertEquals(WgState.BLOCKED,e.step(board(1).copy(packageName="other")).state)
        assertNull(e.step(board(2)).action)
        val pay=WgEngine()
        assertEquals(WgState.BLOCKED,pay.step(obs(1,WgScene.PAYMENT)).state)
        val reserve=WgEngine(100)
        reserve.step(board(1).copy(targets=emptyMap()))
        assertEquals(WgState.BLOCKED,reserve.step(obs(2,WgScene.OUT_OF_MOVES,WgControl.BUY_MOVES)
            .copy(currency=WgCurrency.COINS,price=900,coins=950,moves=0)).state)
        val exit=WgEngine()
        exit.step(board(1))
        val d=exit.step(obs(2,WgScene.HOME,WgControl.START)); assertTrue(d.victoryLocked); assertNull(d.action)
    }
    @Test fun staleUnknownAndNegativeEvidenceNeverDispatch() {
        val e=WgEngine()
        assertNull(e.step(board(1).copy(stable=false)).action)
        assertNull(e.step(board(1)).action)
        assertNull(e.step(board(2).copy(targets=mapOf("apple" to -1))).action)
        assertNull(e.step(board(3).copy(confidence=Double.NaN)).action)
        control(e.step(board(4)),WgControl.DART)
        for (n in 5L..12L) assertNull(e.step(board(n)).action)
        assertEquals(WgState.BLOCKED,e.step(board(13)).state)
    }
    @Test fun fallbackOnlyMovesAdjacentKnownPiecesCreatingMatch() {
        val cells=listOf(
            WgCell(0,0,WgPoint(.2,.2),"red",.99),WgCell(0,1,WgPoint(.3,.2),"blue",.99),
            WgCell(0,2,WgPoint(.4,.2),"red",.99),WgCell(1,1,WgPoint(.3,.3),"red",.99))
        val e=WgEngine()
        val d=e.step(board(1,darts=0).copy(board=cells,controls=emptyMap()))
        assertTrue(d.action is WgAction.Swipe)
        assertNull(WgFallbackPlanner.choose(cells.map { it.copy(label="unknown") },emptyMap()))
    }
    @Test fun dartRanksEntireRowAndExcludesFailedRows() {
        val a=target.copy(row=1,col=1,obstacleLayers=3)
        val b=target.copy(row=2,col=1)
        val c=target.copy(row=2,col=2)
        val goals=mapOf("apple" to 2)
        assertEquals(2,WgDartPlanner.choose(listOf(a,b,c),goals)?.row)
        assertEquals(1,WgDartPlanner.choose(listOf(a,b,c),goals,setOf(2))?.row)
    }
    @Test fun fishStageIsOrdinalTieBreakNotCountOfHits() {
        val stages=listOf("fish_locked","fish_closed","fish_open","fish_loose","fish_packet_open","fish_individual")
            .mapIndexed { i,label -> target.copy(row=i,label=label,targetIds=setOf("fish"),obstacleLayers=5-i) }
        assertEquals(5,WgDartPlanner.choose(stages,mapOf("fish" to 1))?.row)
        assertEquals(4,WgDartPlanner.choose(stages,mapOf("fish" to 1),setOf(5))?.row)
        assertNull(WgDartPlanner.choose(stages,mapOf("fish" to 0)))
    }
    @Test fun unidentifiedFruitNeverBecomesAnObstacleAndKnownGoalsTakePriority() {
        val box=WgBounds(.1,.1,.9,.9)
        val special=target.copy(row=2,label="obstacle_123456abcdef",targetIds=emptySet(),bounds=box)
        val unknown=special.copy(row=3,label="visual_123456abcdef")
        val ordinary=special.copy(row=4,label="orange")
        val noBounds=special.copy(row=5,bounds=null)
        assertEquals(special,WgDartPlanner.choose(listOf(special,unknown,ordinary,noBounds),mapOf("owl" to 2)))
        assertNull(WgDartPlanner.choose(listOf(unknown,ordinary,noBounds),mapOf("owl" to 2)))
        assertNull(WgDartPlanner.choose(listOf(special),mapOf("owl" to 2),excludedGeneric=setOf(special.label)))
        assertNull(WgDartPlanner.choose(listOf(special),mapOf("owl" to 0)))
        assertEquals(target,WgDartPlanner.choose(listOf(target,special),mapOf("apple" to 2)))
        val observed=board(1,armed=true).copy(targets=mapOf("owl" to 2),board=listOf(special))
        val bubble=WgRect(0,0,20,20)
        assertNotNull(WgDispatchPolicy.points(observed,WgAction.Tap(special.point),1000,1000,bubble,true))
        assertNull(WgDispatchPolicy.points(observed.copy(board=listOf(unknown)),WgAction.Tap(unknown.point),1000,1000,bubble,true))
        assertNull(WgDispatchPolicy.points(observed.copy(board=listOf(special,target.copy(row=1,point=WgPoint(.7,.7))),targets=mapOf("apple" to 2)),WgAction.Tap(special.point),1000,1000,bubble,true))
    }
    @Test fun genericObstacleStopsRepeatingAfterThreeConfirmedMisses() {
        val e=WgEngine()
        val cell=target.copy(label="obstacle_123456abcdef",targetIds=emptySet(),bounds=WgBounds(.1,.1,.9,.9))
        fun scene(n:Long,darts:Int,row:Int,armed:Boolean=false)=board(n,darts,armed)
            .copy(targets=mapOf("fish" to 3),board=listOf(cell.copy(row=row)))
        control(e.step(scene(1,5,0)),WgControl.DART)
        assertTrue(e.step(scene(2,5,0,true)).action is WgAction.Tap)
        control(e.step(scene(3,4,1)),WgControl.DART)
        assertTrue(e.step(scene(4,4,1,true)).action is WgAction.Tap)
        control(e.step(scene(5,3,2)),WgControl.DART)
        assertTrue(e.step(scene(6,3,2,true)).action is WgAction.Tap)
        val paused=e.step(scene(7,2,3))
        assertNull(paused.action); assertTrue(paused.victoryLocked)
    }
    @Test fun unsolicitedConfirmationAndUnknownCurrencyNeverBuy() {
        val e=WgEngine()
        assertEquals(WgState.BLOCKED,e.step(obs(1,WgScene.COIN_CONFIRM,WgControl.CONFIRM_COINS)
            .copy(currency=WgCurrency.COINS,coins=5000,price=900)).state)
        val unknown=WgEngine()
        unknown.step(board(1).copy(targets=emptyMap()))
        assertNull(unknown.step(obs(2,WgScene.OUT_OF_DARTS,WgControl.BUY_DARTS)
            .copy(coins=5000,price=900,darts=0)).action)
    }
}
