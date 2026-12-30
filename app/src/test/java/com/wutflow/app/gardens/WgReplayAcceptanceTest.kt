package com.wutflow.app.gardens

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

/**
 * Deterministic, offline scenario harness against the actual WG planner.
 * A synthetic observation source is deliberately not a Gardenscapes emulator,
 * screenshot detector, purchase transport, or proof of real level wins.
 */
class WgReplayAcceptanceTest {
    private val gamePackage = WgEngine.PACKAGE
    private val controls = WgControl.entries.associateWith { WgPoint(.08 + it.ordinal * .055, .91) }
    private val goals = linkedMapOf("flower" to 1, "leaf" to 1)
    private val freeBoosters = mapOf(1 to 0, 2 to 0, 3 to 0)
    private val firstFlower = WgCell(0, 0, WgPoint(.40,.35), "flower", .99, 2, setOf("flower"))
    private val movedFlower = firstFlower.copy(row=2,col=2,point=WgPoint(.61,.57))
    private val leaf = WgCell(1, 0, WgPoint(.42,.47), "leaf", .97, 1, setOf("leaf"))
    private val board = listOf(firstFlower,leaf)
    private val forbidden = setOf(WgControl.RETRY,WgControl.CLOSE)

    private inner class Replay(val engine: WgEngine = WgEngine()) {
        var frame = 0L
        var emitted = 0
        fun observation(
            scene: WgScene,
            buttons: Set<WgControl> = emptySet(),
            selected: Set<Int> = emptySet(),
            targets: Map<String, Int> = emptyMap(),
            moves: Int? = null,
            darts: Int? = null,
            coins: Int? = null,
            cells: List<WgCell> = emptyList(),
            currency: WgCurrency = WgCurrency.UNKNOWN,
            price: Int? = null,
            level: Int? = 1,
            armed: Boolean = false,
            boosterPrices: Map<Int,Int> = emptyMap(),
            stable: Boolean = true,
            confidence: Double = .99,
            packageName: String = gamePackage
        ): WgObservation = WgObservation(
            frameId = ++frame, packageName = packageName, scene = scene,
            confidence = confidence, controls = controls.filterKeys { it in buttons },
            selectedBoosters = selected, targets = targets, moves = moves, darts = darts,
            coins = coins, board = cells.map { c ->
                if(c.bounds==null && c.point.valid()) c.copy(bounds=WgBounds((c.point.x-.02).coerceAtLeast(0.0),
                    (c.point.y-.02).coerceAtLeast(0.0),(c.point.x+.02).coerceAtMost(1.0),(c.point.y+.02).coerceAtMost(1.0))) else c
            }, currency = currency, price = price,
            stable = stable, level = level, dartArmed = armed, boosterPrices = boosterPrices,
            controlBounds = controls.filterKeys { it in buttons }.mapValues { (_,p) -> WgBounds(p.x-.02,p.y-.02,p.x+.02,p.y+.02) }
        )
        fun feed(o: WgObservation, expected: WgControl? = null): WgDecision {
            val result = engine.step(o)
            val action = result.action
            if (action != null) {
                emitted++
                assertFalse("no quit/close/retry",action.control in forbidden)
                assertNotNull("planner emitted an action rejected by independent last-mile policy: ${o.scene} ${result.reason}",
                    WgDispatchPolicy.points(o,action,720,1280,WgRect(0,0,20,20),requireBounds=true))
                when (action) {
                    is WgAction.Tap -> assertTrue(action.point.valid())
                    is WgAction.Swipe -> {
                        assertTrue(action.from.valid())
                        assertTrue(action.to.valid())
                        assertNotEquals(action.from, action.to)
                    }
                }
                // The repeated observation is a common capture retry, not a
                // fresh receipt. It must not authorize a second gesture.
                val duplicate = engine.step(o)
                assertNull("duplicate frame emitted another action: ${o.scene}",duplicate.action)
                assertEquals(result.stats.actions,duplicate.stats.actions)
            }
            if (expected != null) {
                assertEquals("control at ${o.scene}: ${result.reason}",expected,action?.control)
                assertEquals(controls[expected],(action as WgAction.Tap).point)
            }
            return result
        }
        fun quiet(o: WgObservation): WgDecision = feed(o).also {
            assertNull("unverified action on ${o.scene}: ${it.reason}",it.action)
        }
        fun board(
            level: Int = 1, targets: Map<String,Int> = goals, moves: Int? = 5,
            darts: Int? = 2, coins: Int? = 1000, cells: List<WgCell> = board,
            armed: Boolean = false, dartButton: Boolean = true
        ) = observation(WgScene.BOARD,if(dartButton)setOf(WgControl.DART)else emptySet(),
            targets=targets,moves=moves,darts=darts,coins=coins,cells=cells,level=level,armed=armed)
        fun out(scene: WgScene, coins: Int? = 1000, price: Int? = 80,
                currency: WgCurrency = WgCurrency.COINS, level: Int = 1,
                moves: Int? = 0, darts: Int? = 0) = observation(scene,
            setOf(if(scene==WgScene.OUT_OF_MOVES)WgControl.BUY_MOVES else WgControl.BUY_DARTS),
            moves=moves,darts=darts,coins=coins,price=price,currency=currency,level=level)
        fun confirm(coins:Int?,price:Int?,currency:WgCurrency=WgCurrency.COINS,level:Int=1) =
            observation(WgScene.COIN_CONFIRM,setOf(WgControl.CONFIRM_COINS),coins=coins,price=price,currency=currency,level=level)
    }

    @Test fun replay120SequentialSyntheticLevelsAcrossVirtual24HourSpan() {
        val sim = Replay(WgEngine(reserveCoins = 100))
        var cash = 100_000
        var purchases = 0
        var spent = 0L
        var last: WgDecision? = null
        // Frame IDs are monotonic simulated milliseconds; WG currently uses
        // them for ordering only. This is NOT 24 hours of elapsed execution.
        for (level in 1..120) {
            sim.frame = (level-1L) * 720_000L
            sim.feed(sim.observation(WgScene.HOME,setOf(WgControl.START),level=level),WgControl.START)
            val prepButtons = setOf(WgControl.BOOSTER_1,WgControl.BOOSTER_2,WgControl.BOOSTER_3,WgControl.PLAY)
            val paid = level % 3 == 0
            val prices = freeBoosters + (2 to if(paid)25 else 0)
            sim.feed(sim.observation(WgScene.LEVEL_PREP,prepButtons,coins=cash,currency=WgCurrency.COINS,
                boosterPrices=prices,level=level),WgControl.BOOSTER_1)
            sim.feed(sim.observation(WgScene.LEVEL_PREP,prepButtons,selected=setOf(1),coins=cash,
                currency=WgCurrency.COINS,boosterPrices=prices,level=level),WgControl.BOOSTER_2)
            if(paid) {
                sim.feed(sim.confirm(cash,25,level=level),WgControl.CONFIRM_COINS)
                cash -= 25;spent += 25;purchases++
            }
            sim.feed(sim.observation(WgScene.LEVEL_PREP,prepButtons,selected=setOf(1,2),coins=cash,
                currency=WgCurrency.COINS,boosterPrices=prices,level=level),WgControl.BOOSTER_3)
            sim.feed(sim.observation(WgScene.LEVEL_PREP,prepButtons,selected=setOf(1,2,3),coins=cash,
                currency=WgCurrency.COINS,boosterPrices=prices,level=level),WgControl.PLAY)
            val entering = sim.quiet(sim.board(level,moves=0,darts=0,coins=cash,cells=emptyList(),dartButton=false))
            assertTrue(entering.victoryLocked)
            assertEquals(level,entering.stats.roundsStarted)
            sim.feed(sim.out(WgScene.OUT_OF_MOVES,cash,90,level=level),WgControl.BUY_MOVES)
            if(level%2==0)sim.feed(sim.confirm(cash,90,level=level),WgControl.CONFIRM_COINS)
            cash -= 90;spent += 90;purchases++
            // Only an exact virtual-coin debit AND more moves releases the pending buy.
            sim.feed(sim.board(level,moves=5,darts=0,coins=cash),WgControl.DART)
            sim.feed(sim.out(WgScene.OUT_OF_DARTS,cash,40,level=level,moves=5,darts=0),WgControl.BUY_DARTS)
            if(level%2!=0)sim.feed(sim.confirm(cash,40,level=level),WgControl.CONFIRM_COINS)
            cash -= 40;spent += 40;purchases++
            sim.feed(sim.board(level,moves=5,darts=2,coins=cash),WgControl.DART)
            // A genuinely different board is reported after arming. The
            // latest target coordinate, not the earlier location, is required.
            val selected = sim.feed(sim.board(level,moves=5,darts=2,coins=cash,
                cells=listOf(movedFlower,leaf),armed=true,dartButton=false)).action as WgAction.Tap
            assertNull(selected.control)
            assertEquals(movedFlower.point,selected.point)
            val remaining = linkedMapOf("flower" to 0,"leaf" to 1)
            sim.feed(sim.board(level,remaining,5,1,cash,listOf(leaf)),WgControl.DART)
            val leafTap = sim.feed(sim.board(level,remaining,5,1,cash,listOf(leaf),
                armed=true,dartButton=false)).action as WgAction.Tap
            assertEquals(leaf.point,leafTap.point)
            val cleared = sim.quiet(sim.board(level,mapOf("flower" to 0,"leaf" to 0),5,0,cash,emptyList(),dartButton=false))
            assertTrue("cleared goals do not unlock victory",cleared.victoryLocked)
            assertEquals(level-1,cleared.stats.wins)
            val won = sim.feed(sim.observation(WgScene.VICTORY,setOf(WgControl.CONTINUE,WgControl.RETRY,WgControl.CLOSE),level=level),WgControl.CONTINUE)
            assertFalse(won.victoryLocked)
            assertEquals(level,won.stats.wins)
            last = sim.feed(sim.observation(WgScene.REWARD,setOf(WgControl.CLAIM),level=level),WgControl.CLAIM)
            assertEquals(0,last.stats.losses)
            assertEquals(0,last.stats.blocked)
            assertEquals(purchases,last.stats.coinPurchases)
            assertEquals(spent,last.stats.coinsSpent)
        }
        sim.frame = 86_400_000L
        val end = sim.quiet(sim.observation(WgScene.PAUSED,level=120))
        assertEquals(120,end.stats.roundsStarted)
        assertEquals(120,end.stats.wins)
        assertEquals(0,end.stats.losses)
        assertEquals(240,end.stats.dartsUsed)
        assertEquals(280,end.stats.coinPurchases)
        assertEquals(16_600L,end.stats.coinsSpent)
        assertEquals(0,end.stats.fallbackMoves)
        assertEquals(0,end.stats.blocked)
        assertEquals(sim.emitted,end.stats.actions)
        println("WG replay: 120 synthetic level outcomes, 24h virtual frame-id span, ${end.stats.actions} authorized gestures, ${end.stats.coinPurchases} verified simulated coin receipts, ${end.stats.coinsSpent} virtual coins; zero emitted quit/retry/close or real purchase")
    }

    @Test fun noRealMoneyOrUncertainCurrencyPriceOrReservePurchase() {
        val cases = listOf(
            Triple(WgCurrency.REAL_MONEY,80,1000),
            Triple(WgCurrency.UNKNOWN,80,1000),
            Triple(WgCurrency.COINS,null,1000),
            Triple(WgCurrency.COINS,80,null),
            Triple(WgCurrency.COINS,80,100)
        )
        for ((currency,price,coins) in cases) {
            val replay=Replay(WgEngine(reserveCoins=50))
            replay.quiet(replay.board(moves=0,darts=0,cells=emptyList(),dartButton=false))
            val result=replay.quiet(replay.out(WgScene.OUT_OF_MOVES,coins,price,currency))
            assertEquals(WgState.BLOCKED,result.state)
            assertEquals(0,result.stats.coinPurchases)
            assertEquals(0L,result.stats.coinsSpent)
            replay.quiet(replay.confirm(coins,price,currency))
        }
        val unsolicited=Replay()
        assertEquals(WgState.BLOCKED,unsolicited.quiet(unsolicited.confirm(1000,80)).state)
    }

    @Test fun unverifiedBoosterPriceDoesNotTapAndPaidBoosterRequiresCoinEvidence() {
        val replay=Replay()
        val all=setOf(WgControl.BOOSTER_1,WgControl.BOOSTER_2,WgControl.BOOSTER_3,WgControl.PLAY)
        val unknown=replay.quiet(replay.observation(WgScene.LEVEL_PREP,all,boosterPrices=mapOf(2 to 0,3 to 0)))
        assertEquals(WgState.WAITING,unknown.state)
        // Eligibility changes only after a later explicitly observed price.
        replay.feed(replay.observation(WgScene.LEVEL_PREP,all,boosterPrices=freeBoosters),WgControl.BOOSTER_1)
        val paidUnknown=Replay()
        val bad=paidUnknown.quiet(paidUnknown.observation(WgScene.LEVEL_PREP,all,coins=500,
            currency=WgCurrency.UNKNOWN,boosterPrices=mapOf(1 to 25,2 to 0,3 to 0)))
        assertEquals(WgState.BLOCKED,bad.state)
    }

    @Test fun wrongConfirmationPriceOrBalanceDoesNotAuthorizeConfirmationTap() {
        for ((quotedBalance,price) in listOf(1000 to 81,999 to 80)) {
            val replay=Replay()
            replay.quiet(replay.board(moves=0,darts=0,cells=emptyList(),dartButton=false))
            replay.feed(replay.out(WgScene.OUT_OF_MOVES),WgControl.BUY_MOVES)
            val result=replay.quiet(replay.confirm(quotedBalance,price))
            assertEquals(WgState.BLOCKED,result.state)
            assertEquals(0,result.stats.coinPurchases)
        }
    }

    @Test fun unchangedOrWrongPurchaseReceiptNeverRepeatsCharge() {
        val replay=Replay()
        replay.quiet(replay.board(moves=0,darts=0,cells=emptyList(),dartButton=false))
        replay.feed(replay.out(WgScene.OUT_OF_MOVES),WgControl.BUY_MOVES)
        repeat(8) {
            replay.quiet(replay.board(moves=5,darts=0,coins=1000,cells=emptyList(),dartButton=false))
        }
        val result=replay.quiet(replay.out(WgScene.OUT_OF_MOVES))
        assertEquals(WgState.BLOCKED,result.state)
        assertEquals(1,result.stats.actions)
        assertEquals(0,result.stats.coinPurchases)
        assertEquals(0L,result.stats.coinsSpent)
    }

    @Test fun pausedOrLoadingNetworkKeepsPendingReceiptAcross86400VirtualTicks() {
        val replay=Replay()
        replay.quiet(replay.board(moves=0,darts=0,cells=emptyList(),dartButton=false))
        replay.feed(replay.out(WgScene.OUT_OF_MOVES),WgControl.BUY_MOVES)
        repeat(86_400) {
            // One synthetic second per frame. No real wait or Android service.
            replay.frame += 999
            replay.quiet(replay.observation(if(it%2==0)WgScene.PAUSED else WgScene.LOADING))
        }
        val complete=replay.quiet(replay.board(moves=5,darts=0,coins=920,cells=emptyList(),dartButton=false))
        assertEquals(1,complete.stats.coinPurchases)
        assertEquals(80L,complete.stats.coinsSpent)
        assertEquals(0,complete.stats.blocked)
    }

    @Test fun defeatOrUnexpectedHomeNeverRetriesOrStartsAnotherRound() {
        for (scene in listOf(WgScene.DEFEAT,WgScene.HOME,WgScene.LEVEL_PREP)) {
            val replay=Replay()
            replay.quiet(replay.board(moves=0,darts=0,cells=emptyList(),dartButton=false))
            val result=replay.quiet(replay.observation(scene,setOf(WgControl.RETRY,WgControl.START,WgControl.PLAY,WgControl.CLOSE)))
            assertEquals(WgState.BLOCKED,result.state)
            repeat(3){ replay.quiet(replay.observation(WgScene.HOME,setOf(WgControl.START))) }
            assertEquals(0,result.stats.actions)
            assertEquals(if(scene==WgScene.DEFEAT)1 else 0,result.stats.losses)
        }
    }

    @Test fun malformedForegroundUnstableAndStaleFramesNeverAct() {
        val replay=Replay()
        replay.quiet(replay.observation(WgScene.HOME,setOf(WgControl.START),stable=false))
        replay.quiet(replay.observation(WgScene.HOME,setOf(WgControl.START),confidence=.50))
        replay.quiet(replay.observation(WgScene.HOME,setOf(WgControl.START),confidence=Double.NaN))
        val ok=replay.observation(WgScene.HOME,setOf(WgControl.START))
        replay.feed(ok,WgControl.START)
        replay.quiet(ok.copy(frameId=ok.frameId-1))
        val wrong=replay.quiet(replay.observation(WgScene.HOME,setOf(WgControl.START),packageName="com.example.notgame"))
        assertEquals(WgState.BLOCKED,wrong.state)
    }

    @Test fun armRequiresIndependentEvidenceAndTargetReadoutMustBeCompleteNonnegative() {
        val replay=Replay()
        replay.feed(replay.board(),WgControl.DART)
        // Merely hiding the toolbar or a stale frame does not prove targeting.
        replay.quiet(replay.board(armed=false,dartButton=false))
        replay.quiet(replay.board(armed=true,dartButton=false,darts=2,targets=mapOf("flower" to -1,"leaf" to 1)))
        val partial=replay.quiet(replay.board(armed=true,dartButton=false,darts=2,targets=mapOf("flower" to 1)))
        assertEquals(WgState.WAITING,partial.state)
        // The fresh frame must still prove the targeting mode. An earlier
        // arm receipt alone is not permission to tap after it disappears.
        replay.quiet(replay.board(armed=false,dartButton=false,cells=listOf(movedFlower,leaf)))
        val tap=replay.feed(replay.board(armed=true,dartButton=false,cells=listOf(movedFlower,leaf))).action as WgAction.Tap
        assertEquals(movedFlower.point,tap.point)
    }

    @Test fun ambiguousOrUnobservableTargetsNeverTapCoordinates() {
        val replay=Replay()
        replay.quiet(replay.board(moves=0,darts=0,cells=emptyList(),dartButton=false))
        val duplicate=replay.quiet(replay.board(cells=listOf(firstFlower,firstFlower.copy(point=WgPoint(.2,.2)))))
        assertEquals(WgState.BLOCKED,duplicate.state)
        val unknown=Replay()
        unknown.quiet(unknown.board(moves=0,cells=listOf(firstFlower.copy(confidence=.3)),dartButton=true))
        val nan=Replay()
        nan.quiet(nan.board(moves=0,cells=listOf(firstFlower.copy(point=WgPoint(Double.NaN,.2))),dartButton=true))
    }

    @Test fun fallbackUsesOnlyObservedAdjacentMatchAndRequiresMoveReceipt() {
        val replay=Replay()
        val colors=listOf(listOf("red","blue","red"),listOf("green","red","green"))
        val cells=colors.flatMapIndexed{ r,row -> row.mapIndexed{ c, color ->
            WgCell(r,c,WgPoint(.3+c*.1,.3+r*.1),color,.99,
                targetIds=if(color=="red")setOf("flower")else emptySet())
        }}
        val decision=replay.feed(replay.board(targets=mapOf("flower" to 1),moves=5,darts=0,cells=cells,dartButton=false))
        val swap=decision.action as WgAction.Swipe
        val a=cells.single{it.point==swap.from};val b=cells.single{it.point==swap.to}
        assertEquals(1,kotlin.math.abs(a.row-b.row)+kotlin.math.abs(a.col-b.col))
        replay.quiet(replay.board(targets=mapOf("flower" to 1),moves=5,darts=0,cells=cells,dartButton=false))
        val receipt=replay.quiet(replay.board(targets=mapOf("flower" to 0),moves=4,darts=0,cells=emptyList(),dartButton=false))
        assertEquals(1,receipt.stats.fallbackMoves)
        assertEquals(0,receipt.stats.wins)
        assertTrue(receipt.victoryLocked)
    }

    private fun dispatch(o:WgObservation,a:WgAction,w:Int,h:Int,bubble:WgRect?) =
        WgDispatchPolicy.points(o,a,w,h,bubble,requireBounds=true)

    @Test fun independentDispatchValidatesScenePackagePriceExactPointAndOverlayClearance() {
        val replay=Replay()
        val home=replay.observation(WgScene.HOME,setOf(WgControl.START))
        val point=controls.getValue(WgControl.START)
        val action=WgAction.Tap(point,WgControl.START)
        val clear=WgRect(0,0,20,20)
        for((w,h) in listOf(720 to 1280,1080 to 1920,1920 to 1080,1536 to 2048)) {
            val expected=WgPixel((point.x*(w-1)).roundToInt(),(point.y*(h-1)).roundToInt())
            assertEquals(listOf(expected),dispatch(home,action,w,h,clear))
            assertNull(dispatch(home,action,w,h,null))
            assertNull(dispatch(home,action,w,h,WgRect(expected.x-20,expected.y-20,expected.x+20,expected.y+20)))
        }
        assertNull(dispatch(home,action,0,1280,clear))
        assertNull(dispatch(home.copy(packageName="com.example.wrong"),action,720,1280,clear))
        assertNull(dispatch(home.copy(stable=false),action,720,1280,clear))
        assertNull(dispatch(home.copy(confidence=.2),action,720,1280,clear))
        assertNull(dispatch(home.copy(controlBounds=emptyMap()),action,720,1280,clear))
        assertNull(dispatch(home.copy(controlBounds=mapOf(WgControl.START to WgBounds(.5,.5,.8,.8))),action,720,1280,clear))
        assertNull(dispatch(home,WgAction.Tap(WgPoint(.99,.99),WgControl.START),720,1280,clear))
        assertNull(dispatch(home,WgAction.Tap(point,WgControl.RETRY),720,1280,clear))
        val purchase=replay.out(WgScene.OUT_OF_MOVES,coins=100,price=80)
        val buy=WgAction.Tap(controls.getValue(WgControl.BUY_MOVES),WgControl.BUY_MOVES)
        assertNotNull(dispatch(purchase,buy,720,1280,clear))
        for(o in listOf(
            purchase.copy(currency=WgCurrency.REAL_MONEY),purchase.copy(currency=WgCurrency.UNKNOWN),
            purchase.copy(price=null),purchase.copy(price=0),purchase.copy(coins=null),purchase.copy(coins=79),
            purchase.copy(scene=WgScene.PAYMENT)
        ))assertNull(dispatch(o,buy,720,1280,clear))
        val prep=replay.observation(WgScene.LEVEL_PREP,setOf(WgControl.BOOSTER_1),boosterPrices=mapOf(1 to 0))
        val booster=WgAction.Tap(controls.getValue(WgControl.BOOSTER_1),WgControl.BOOSTER_1)
        assertNotNull(dispatch(prep,booster,720,1280,clear))
        assertNull(dispatch(prep.copy(boosterPrices=emptyMap()),booster,720,1280,clear))
        assertNull(dispatch(prep.copy(boosterPrices=mapOf(1 to 25),coins=100),booster,720,1280,clear))
        assertNotNull(dispatch(prep.copy(boosterPrices=mapOf(1 to 25),coins=100,currency=WgCurrency.COINS),booster,720,1280,clear))
    }

    @Test fun dispatchBoardRequiresCurrentArmedTargetAndConservativeLegalSwipe() {
        val replay=Replay()
        val clear=WgRect(0,0,20,20)
        val armed=replay.board(cells=listOf(firstFlower,leaf),armed=true,dartButton=false)
        val target=WgAction.Tap(firstFlower.point)
        assertNotNull(dispatch(armed,target,720,1280,clear))
        assertNull(dispatch(armed.copy(dartArmed=false),target,720,1280,clear))
        assertNull(dispatch(armed.copy(darts=0),target,720,1280,clear))
        assertNull(dispatch(armed.copy(targets=mapOf("flower" to 0,"leaf" to 1)),target,720,1280,clear))
        assertNull(dispatch(armed.copy(board=listOf(firstFlower.copy(confidence=.2))),target,720,1280,clear))
        assertNull(dispatch(armed.copy(board=armed.board.map{it.copy(bounds=null)}),target,720,1280,clear))
        assertNull(dispatch(armed.copy(board=armed.board.map{it.copy(bounds=WgBounds(.8,.8,.9,.9))}),target,720,1280,clear))
        assertNull(dispatch(armed,WgAction.Tap(WgPoint(.99,.99)),720,1280,clear))
        val colors=listOf(listOf("red","blue","red"),listOf("green","red","green"))
        val cells=colors.flatMapIndexed { r,row -> row.mapIndexed{c,color ->
            WgCell(r,c,WgPoint(.3+c*.1,.3+r*.1),color,.99)
        }}
        val neutral=replay.board(targets=mapOf("flower" to 1),moves=5,darts=0,cells=cells,dartButton=false)
        val pair=WgFallbackPlanner.choose(cells,neutral.targets)!!
        val action=WgAction.Swipe(pair.first.point,pair.second.point)
        assertNotNull(dispatch(neutral,action,720,1280,clear))
        assertNull(dispatch(neutral.copy(moves=0),action,720,1280,clear))
        assertNull(dispatch(neutral.copy(dartArmed=true),action,720,1280,clear))
        assertNull(dispatch(neutral,WgAction.Swipe(cells.first().point,cells.last().point),720,1280,clear))
        val x=((pair.first.point.x+pair.second.point.x)/2*719).roundToInt()
        val y=((pair.first.point.y+pair.second.point.y)/2*1279).roundToInt()
        assertNull(dispatch(neutral,action,720,1280,WgRect(x-5,y-5,x+5,y+5)))
    }

    @Test fun learnedPreferenceCannotRelaxVisionOrPurchaseSafety() {
        val knowledge=WgKnowledge()
        repeat(100){knowledge.record("flower",setOf("flower"),true)}
        assertTrue(knowledge.score("flower",setOf("flower"))>0)
        val replay=Replay(WgEngine(knowledge=knowledge))
        replay.quiet(replay.board(moves=0,darts=2,cells=listOf(firstFlower.copy(confidence=.2))))
        val blocked=replay.quiet(replay.out(WgScene.OUT_OF_MOVES,currency=WgCurrency.UNKNOWN))
        assertEquals(WgState.BLOCKED,blocked.state)
        assertEquals(0,blocked.stats.actions)
        assertEquals(0,blocked.stats.coinPurchases)
    }

    @Test fun levelIdentityAndPlayReceiptCannotBeBypassedByUncertainNavigation() {
        val active=Replay()
        active.quiet(active.board(level=10,moves=0,darts=0,cells=emptyList(),dartButton=false))
        val different=active.quiet(active.board(level=11,moves=0,darts=0,cells=emptyList(),dartButton=false))
        assertEquals(WgState.BLOCKED,different.state)
        assertEquals(1,different.stats.roundsStarted)
        val prep=Replay()
        val play=prep.feed(prep.observation(WgScene.LEVEL_PREP,setOf(WgControl.PLAY),
            selected=setOf(1,2,3),boosterPrices=freeBoosters),WgControl.PLAY)
        assertTrue(play.victoryLocked)
        val home=prep.quiet(prep.observation(WgScene.HOME,setOf(WgControl.START)))
        assertEquals(WgState.BLOCKED,home.state)
        assertEquals(0,home.stats.wins)
    }

    @Test fun syntheticBlankMalformedAndExternalPaymentScreenCannotBecomeActionableGame() {
        val vision=WgVision()
        val invalid=vision.observe(WgFrame(240,240,IntArray(10),gamePackage,1))
        assertEquals(WgScene.UNKNOWN,invalid.scene)
        assertFalse(invalid.stable)
        val blank=IntArray(240*240){0xff101010.toInt()}
        repeat(4){
            val o=vision.observe(WgFrame(240,240,blank,gamePackage,2L+it))
            assertEquals(WgScene.UNKNOWN,o.scene)
            assertFalse(o.stable)
            assertTrue(o.controls.isEmpty())
            assertNull(WgEngine().step(o).action)
        }
        // An external checkout overlay must never reach an eligible action.
        val payment=vision.observe(WgFrame(240,240,blank,"com.android.vending",8))
        assertNull(WgEngine().step(payment).action)
        val decoy=IntArray(480*480){0xff203030.toInt()}
        fun rect(x0:Int,y0:Int,x1:Int,y1:Int,c:Int){
            for(y in y0 until y1)for(x in x0 until x1)decoy[y*480+x]=c
        }
        rect(130,95,350,390,0xffd52020.toInt())
        rect(165,305,315,350,0xff36b322.toInt())
        rect(178,315,200,338,0xffeac23a.toInt())
        // Generic shape/colour lookalike deliberately lacks authentic coin,
        // amount and control art. Two repeated decoy frames are still unsafe.
        val a=vision.observe(WgFrame(480,480,decoy,gamePackage,9))
        val b=vision.observe(WgFrame(480,480,decoy,gamePackage,10))
        assertFalse(a.scene in setOf(WgScene.COIN_CONFIRM,WgScene.OUT_OF_DARTS,WgScene.OUT_OF_MOVES) && a.currency==WgCurrency.COINS && a.price!=null)
        assertFalse(b.scene in setOf(WgScene.COIN_CONFIRM,WgScene.OUT_OF_DARTS,WgScene.OUT_OF_MOVES) && b.currency==WgCurrency.COINS && b.price!=null)
        assertNull(WgEngine().step(b).action)
    }
}
