package com.wutflow.app.gardens

/** Pure, single-consumer planner. Every action must receive new, stable observed evidence
 * before another action is authorized. No platform APIs or speculative screen coordinates. */
internal class WgEngine(private val reserveCoins: Int = 0, private val knowledge: WgKnowledge = WgKnowledge()) {
    companion object { const val PACKAGE = "com.playrix.gardenscapes"; const val MIN_CONFIDENCE = .85 }
    private enum class Kind { START, BOOSTER, OPEN_BOOSTER_OFFER, BUY_BOOSTER_OFFER, PLAY, ARM, DART, SWAP, OPEN_DARTS, PURCHASE, REWARD }
    private data class Pending(val kind: Kind, val before: WgObservation, val control: WgControl? = null,
                               val booster: Int = 0, val price: Int = 0, val confirmed: Boolean = false,
                               val resource: WgScene? = null, val age: Int = 0, val cell: WgCell? = null)
    private var pending: Pending? = null
    private var lastFrame = Long.MIN_VALUE
    private var locked = false
    private var blocked: String? = null
    private var armed = false
    private var won = false
    private var failedRowSignature: String? = null
    private val failedRows = mutableSetOf<Int>()
    private val genericMisses = mutableMapOf<String,Int>()
    private var level: Int? = null
    private var stats = WgStats()
    private val goals = linkedMapOf<String, Int>()

    init { require(reserveCoins >= 0) }
    /** Explicit manual session reset; never called by autonomous loop. */
    fun reset() {
        pending = null; lastFrame = Long.MIN_VALUE; locked = false; blocked = null; armed = false
        won = false; level = null; stats = WgStats(); goals.clear(); failedRowSignature = null; failedRows.clear(); genericMisses.clear()
    }
    private fun result(state: WgState, reason: String, action: WgAction? = null) =
        WgDecision(action, state, reason, locked, stats)
    private fun stop(reason: String): WgDecision {
        if (blocked == null) stats = stats.copy(blocked = stats.blocked + 1)
        blocked = reason
        return result(WgState.BLOCKED, reason)
    }
    private fun emit(action: WgAction, p: Pending, state: WgState, reason: String): WgDecision {
        pending = p
        if (p.kind == Kind.PLAY) { locked = true; level = p.before.level }
        stats = stats.copy(actions = stats.actions + 1)
        return result(state, reason, action)
    }
    private fun tap(o: WgObservation, control: WgControl, p: Pending, state: WgState): WgDecision {
        val point = o.controls[control]?.takeIf(WgPoint::valid)
            ?: return result(WgState.WAITING, "Missing verified control: $control")
        return emit(WgAction.Tap(point, control), p, state, control.name)
    }
    fun step(o: WgObservation): WgDecision {
        blocked?.let { return result(WgState.BLOCKED, it) }
        if (o.packageName != PACKAGE) return stop("Wrong or unverified foreground package")
        if (o.frameId <= lastFrame) return result(WgState.WAITING, "Duplicate or stale frame")
        lastFrame = o.frameId
        if (!o.stable || !o.confidence.isFinite() || o.confidence < MIN_CONFIDENCE)
            return result(WgState.WAITING, "Awaiting stable high-confidence observation")
        if (o.scene == WgScene.PAYMENT || o.currency == WgCurrency.REAL_MONEY)
            return stop("Real-money or external payment; manual intervention required")
        if (o.scene == WgScene.DEFEAT) {
            stats = stats.copy(losses = stats.losses + 1); return stop("Defeat observed; no retry or exit")
        }
        if (locked && (o.scene == WgScene.HOME || o.scene == WgScene.LEVEL_PREP && pending?.kind != Kind.PLAY))
            return stop("Level exited without verified victory")
        if (o.targets.any { it.key.isBlank() || it.value < 0 } || listOfNotNull(o.moves,o.darts,o.coins,o.price).any { it < 0 } || o.boosterPrices.any { it.key !in 1..3 || it.value < 0 } ||
            o.boosterNeedsOffer.any{it !in 1..3 || it in o.boosterPrices || it in o.selectedBoosters})
            return result(WgState.WAITING, "Invalid count evidence")
        if (locked && level != null && o.level != null && level != o.level)
            return stop("Unexpected level change before verified victory")
        if (o.scene in setOf(WgScene.UNKNOWN, WgScene.PAUSED, WgScene.LOADING))
            return result(WgState.WAITING, "Scene not actionable")
        val p = pending
        if (p != null) {
            if(p.kind==Kind.OPEN_BOOSTER_OFFER && o.scene in setOf(WgScene.BOOSTER_OFFER,WgScene.COIN_CONFIRM)){
                if(o.offerBooster!=p.booster)return stop("Wrong booster offer; refusing purchase")
                val price=o.price
                // Opening a dialog does not spend. Only buy after the fresh
                // offer identifies the requested booster, coin glyph, price and balance.
                if(price==null || o.coins==null)return result(WgState.WAITING,"Booster offer: waiting for visible coin price/balance")
                if(!coinSafe(o,price))return stop("Booster coin price or reserve not verified")
                return tap(o,WgControl.CONFIRM_COINS,Pending(Kind.BUY_BOOSTER_OFFER,o,booster=p.booster,price=price,confirmed=true),WgState.BUYING)
            }
            if (p.kind == Kind.PURCHASE && !p.confirmed && o.scene == WgScene.COIN_CONFIRM) {
                val price = o.price
                if (price != p.price || !coinSafe(o, p.price) || o.coins != p.before.coins ||
                    o.offerBooster!=null && o.offerBooster!=p.booster) return stop("Coin confirmation does not match quoted purchase")
                return tap(o, WgControl.CONFIRM_COINS, p.copy(confirmed = true, age = 0), WgState.BUYING)
            }
            // Victory is an independent authoritative terminal observation, even if the
            // board counters disappeared. Do not award unverified spend/action receipts.
            if (o.scene == WgScene.VICTORY && locked && p.kind in setOf(Kind.DART, Kind.SWAP, Kind.ARM)) {
                pending = null
            } else if (!verified(p, o)) {
                if (p.age >= 7) return stop("Action unverified: ${p.kind}; refusing repeat")
                pending = p.copy(age = p.age + 1)
                return result(WgState.VERIFYING, "Awaiting evidence for ${p.kind}")
            }
            else {
            pending = null
            when (p.kind) {
                Kind.PLAY -> { locked = true; won = false; level = o.level; goals.clear(); genericMisses.clear(); stats = stats.copy(roundsStarted = stats.roundsStarted + 1) }
                Kind.ARM -> armed = true
                Kind.DART -> {
                    armed = false; stats = stats.copy(dartsUsed = stats.dartsUsed + 1)
                    p.cell?.let { cell ->
                        if (signature(p.before) == signature(o)) {
                            failedRowSignature = signature(o)
                            failedRows += cell.row
                        }
                        // Goal HUD is the progress receipt. Falling pieces, explosions
                        // and individual cell movement are not success by themselves.
                        // Learn only from the complete left-side counters before/after.
                        if (completeTargetReceipt(p.before,o)) {
                            for (id in cell.targetIds) {
                                val before = p.before.targets[id]
                                val after = o.targets[id]
                                if (before != null && after != null && before > 0)
                                    knowledge.record(cell.label,setOf(id),after < before)
                            }
                            // A whole row/cascade is not causal proof. Only learn a weak
                            // correlation for a unique observed non-labelled appearance,
                            // excluding goals already associated with an object in the row.
                            val row = p.before.board.filter { it.row == cell.row && it.confidence >= MIN_CONFIDENCE }
                            val candidates = row.filter { WgDartPlanner.isDiscovery(it) }.map { it.label }.distinct()
                            val known = row.flatMap { it.targetIds }.toSet()
                            if (candidates.size == 1) for ((id,before) in p.before.targets) {
                                if (before > 0 && id !in known)
                                    knowledge.record(candidates.single(),setOf(id),o.targets.getValue(id)<before)
                            }
                            if (goalProgress(p.before,o)) genericMisses.clear()
                            else if (WgDartPlanner.isGenericObstacle(cell)) {
                                genericMisses[cell.label] = (genericMisses[cell.label] ?: 0) + 1
                                while (genericMisses.size>256) genericMisses.remove(genericMisses.keys.first())
                            }
                        }
                    }
                }
                Kind.SWAP -> stats = stats.copy(fallbackMoves = stats.fallbackMoves + 1)
                Kind.PURCHASE,Kind.BUY_BOOSTER_OFFER -> stats = stats.copy(coinPurchases = stats.coinPurchases + 1, coinsSpent = stats.coinsSpent + p.price)
                else -> Unit
            }
            }
        }
        return when (o.scene) {
            WgScene.HOME -> { won = false; tap(o, WgControl.START, Pending(Kind.START, o), WgState.PREPARING) }
            WgScene.LEVEL_PREP -> {
                val missing = (1..3).firstOrNull { it !in o.selectedBoosters }
                if (missing != null) {
                    val c = listOf(WgControl.BOOSTER_1, WgControl.BOOSTER_2, WgControl.BOOSTER_3)[missing - 1]
                    // A positively detected + badge is an entry to the item's
                    // offer, not a direct coin debit. Never probe unknown badges.
                    if(missing in o.boosterNeedsOffer && missing !in o.boosterPrices)
                        return tap(o,c,Pending(Kind.OPEN_BOOSTER_OFFER,o,c,booster=missing),WgState.PREPARING)
                    val price = o.boosterPrices[missing] ?: return result(WgState.WAITING, "Booster stock/price unknown")
                    if (price == 0 && (o.price ?: 0) > 0) return stop("Unattributed booster price")
                    if (price > 0) {
                        if (!coinSafe(o,price)) return stop("Booster coin price or reserve not verified")
                        tap(o,c,Pending(Kind.PURCHASE,o,c,booster=missing,price=price),WgState.BUYING)
                    } else tap(o, c, Pending(Kind.BOOSTER, o, c, missing), WgState.PREPARING)
                } else tap(o, WgControl.PLAY, Pending(Kind.PLAY, o), WgState.PREPARING)
            }
            WgScene.BOARD -> {
                if (!locked) { locked = true; won = false; level = o.level; goals.clear(); genericMisses.clear(); stats = stats.copy(roundsStarted = stats.roundsStarted + 1) }
                board(o)
            }
            WgScene.OUT_OF_MOVES, WgScene.OUT_OF_DARTS -> {
                if (!locked) return stop("Purchase prompt outside active level")
                armed = false
                val price = o.price ?: return stop("Unknown coin price")
                if (!coinSafe(o, price)) return stop("Coins, price or reserve not verified")
                if (if (o.scene == WgScene.OUT_OF_MOVES) o.moves == null else o.darts == null)
                    return stop("Resource count not verified before purchase")
                val c = if (o.scene == WgScene.OUT_OF_MOVES) WgControl.BUY_MOVES else WgControl.BUY_DARTS
                tap(o, c, Pending(Kind.PURCHASE, o, c, price = price, resource = o.scene), WgState.BUYING)
            }
            WgScene.COIN_CONFIRM,WgScene.BOOSTER_OFFER -> stop("Unsolicited purchase confirmation")
            WgScene.VICTORY -> {
                if (!won) { if (!locked) return stop("Victory without active tracked level")
                    locked = false; won = true; armed = false; stats = stats.copy(wins = stats.wins + 1) }
                tap(o, WgControl.CONTINUE, Pending(Kind.REWARD, o), WgState.VICTORY)
            }
            WgScene.REWARD -> {
                if (!won || locked) return stop("Reward before verified victory")
                val c = listOf(WgControl.CLAIM, WgControl.NEXT, WgControl.CONTINUE).firstOrNull { it in o.controls }
                    ?: return result(WgState.REWARD, "Waiting for reward control")
                tap(o, c, Pending(Kind.REWARD, o), WgState.REWARD)
            }
            else -> result(WgState.WAITING, "No authorized action")
        }
    }
    private fun coinSafe(o: WgObservation, price: Int) =
        o.currency == WgCurrency.COINS && price > 0 && o.coins != null && o.coins.toLong() >= price.toLong() + reserveCoins
    private fun increased(a: Int?, b: Int?) = a != null && b != null && b > a
    private fun decreased(a: Int?, b: Int?) = a != null && b != null && b < a
    private fun completeTargetReceipt(before:WgObservation,after:WgObservation):Boolean =
        before.targets.isNotEmpty() && before.targets.keys==after.targets.keys &&
            before.targets.values.all { it>=0 } && after.targets.all { (id,n)->n>=0 && n<=before.targets.getValue(id) }
    private fun goalProgress(before:WgObservation,after:WgObservation):Boolean =
        completeTargetReceipt(before,after) && after.targets.any { (id,n)->n<before.targets.getValue(id) }
    private fun verified(p: Pending, o: WgObservation): Boolean = when (p.kind) {
        Kind.START -> o.scene == WgScene.LEVEL_PREP
        Kind.BOOSTER -> o.scene == WgScene.LEVEL_PREP && p.booster in o.selectedBoosters
        Kind.OPEN_BOOSTER_OFFER -> false // only matched priced offer can advance
        // The prep screen hides the balance. A fresh positive stock badge or
        // selected check on the exact formerly unavailable item is a receipt.
        // If balance is visible, it must also reflect the exact quote.
        Kind.BUY_BOOSTER_OFFER -> o.scene==WgScene.LEVEL_PREP && p.booster !in o.boosterNeedsOffer &&
            (p.booster in o.selectedBoosters || o.boosterPrices[p.booster]==0) &&
            (o.coins==null || p.before.coins?.toLong()?.minus(o.coins.toLong())==p.price.toLong())
        Kind.PLAY -> o.scene == WgScene.BOARD
        Kind.ARM -> o.scene == WgScene.BOARD && o.dartArmed && o.darts == p.before.darts
        Kind.OPEN_DARTS -> o.scene == WgScene.OUT_OF_DARTS
        // The confirmed goal counter can finish verification even if the
        // inventory badge is temporarily unreadable. An unarmed stable frame
        // is mandatory; coin purchase receipts remain separately strict.
        Kind.DART -> !o.dartArmed && o.scene in setOf(WgScene.BOARD, WgScene.VICTORY, WgScene.OUT_OF_DARTS) &&
            (p.cell?.let { !WgDartPlanner.isGenericObstacle(it) || completeTargetReceipt(p.before,o) } ?: true) &&
            (decreased(p.before.darts, o.darts) || (o.scene==WgScene.BOARD && goalProgress(p.before,o)))
        Kind.SWAP -> o.scene in setOf(WgScene.BOARD, WgScene.OUT_OF_MOVES, WgScene.VICTORY) && decreased(p.before.moves, o.moves)
        Kind.PURCHASE -> o.coins != null && p.before.coins != null &&
            p.before.coins.toLong() - o.coins == p.price.toLong() &&
            (if (p.booster > 0) o.scene == WgScene.LEVEL_PREP && p.booster in o.selectedBoosters
            else o.scene == WgScene.BOARD && if (p.resource == WgScene.OUT_OF_MOVES) increased(p.before.moves, o.moves) else increased(p.before.darts, o.darts))
        Kind.REWARD -> o.scene in setOf(WgScene.REWARD, WgScene.HOME, WgScene.LEVEL_PREP) && o.scene != p.before.scene
    }
    private fun signature(o: WgObservation): String = buildString {
        for (c in o.board.sortedWith(compareBy<WgCell> { it.row }.thenBy { it.col })) {
            append(c.row).append(',').append(c.col).append(':').append(c.label).append(':')
                .append(c.obstacleLayers).append(':').append(c.targetIds.sorted()).append(';')
        }
        append(o.targets.toSortedMap())
    }
    private fun board(o: WgObservation): WgDecision {
        // A missing goal is not zero. Only explicitly observed counts update memory.
        for ((id, remaining) in o.targets) if (id.isNotBlank() && remaining >= 0) goals[id] = remaining
        if (o.targets.isEmpty() || goals.isEmpty() || goals.keys.any { it !in o.targets })
            return result(WgState.WAITING, "Incomplete target readout")
        if (goals.values.all { it == 0 }) return result(WgState.WAITING, "Targets cleared; awaiting victory")
        val cells = o.board.filter { it.confidence.isFinite() && it.confidence >= MIN_CONFIDENCE && it.point.valid() && it.row >= 0 && it.col >= 0 }
        if (cells.map { it.row to it.col }.distinct().size != cells.size) return stop("Ambiguous duplicate board cells")
        if (signature(o) != failedRowSignature) { failedRows.clear(); failedRowSignature = signature(o) }
        val target = WgDartPlanner.choose(cells, goals, failedRows, knowledge, genericMisses.filterValues { it >= 3 }.keys)
        // A previous arm receipt is not authority to tap an unarmed
        // fresh frame (e.g. the overlay was dismissed while goals were hidden).
        if (armed && !o.dartArmed)
            return result(WgState.WAITING, "Awaiting current dart-armed evidence")
        if (o.dartArmed) {
            if (target == null || (o.darts ?: 0) <= 0) return stop("Armed dart with no verified target")
            return emit(WgAction.Tap(target.point), Pending(Kind.DART, o, cell=target), WgState.TARGETING, "Target ${target.row},${target.col}")
        }
        if (target != null && (o.darts ?: 0) > 0 && WgControl.DART in o.controls)
            return tap(o, WgControl.DART, Pending(Kind.ARM, o), WgState.TARGETING)
        if (target != null && o.darts == 0 && WgControl.DART in o.controls)
            return tap(o, WgControl.DART, Pending(Kind.OPEN_DARTS,o), WgState.BUYING)
        if (o.moves == null || o.moves <= 0) return result(WgState.WAITING, "No verified legal move or purchase prompt")
        val swap = WgFallbackPlanner.choose(cells, goals) ?: return result(WgState.WAITING, "No verified matching swap")
        return emit(WgAction.Swipe(swap.first.point, swap.second.point), Pending(Kind.SWAP, o), WgState.PLAYING, "Verified adjacent match")
    }
}

/** A dart clears a horizontal row, so rank whole observed rows, not individual cells. */
internal object WgDartPlanner {
    private val appearance = Regex("(?:visual|obstacle)_[0-9a-f]{12}")
    private val obstacle = Regex("obstacle_[0-9a-f]{12}")
    private val fish = listOf("fish_locked","fish_closed","fish_open","fish_loose","fish_packet_open","fish_individual")
    fun isDiscovery(c:WgCell):Boolean = c.targetIds.isEmpty() && c.bounds?.contains(c.point)==true &&
        (appearance.matches(c.label) || c.label == "purple_lock")
    fun isGenericObstacle(c:WgCell):Boolean = isDiscovery(c) && (obstacle.matches(c.label) || c.label == "purple_lock")
    fun choose(cells: List<WgCell>, goals: Map<String, Int>, excluded: Set<Int> = emptySet(),
               knowledge: WgKnowledge = WgKnowledge(), excludedGeneric: Set<String> = emptySet()): WgCell? {
        val ranked = cells.groupBy { it.row }.filterKeys { it !in excluded }.mapNotNull { (row, contents) ->
            val eligible = contents.filter { it.targetIds.any { id -> (goals[id] ?: 0) > 0 } }
            if (eligible.isEmpty()) return@mapNotNull null
            val count = goals.entries.sumOf { (id, needed) -> minOf(needed.coerceAtLeast(0),eligible.count { id in it.targetIds }) }
            val layers = eligible.sumOf {
                // Six visible fish stages are purely an ordinal tie-break,
                // not a promised number of hits or collected fish.
                if(it.label in fish) fish.indexOf(it.label)
                else it.obstacleLayers.coerceIn(0,3)
            }
            val learning = eligible.sumOf { knowledge.score(it.label,it.targetIds) }
            val anchor = eligible.sortedWith(compareByDescending<WgCell> { it.confidence }.thenBy { it.col }).first()
            Triple(anchor,count * 100 + layers * 10 + learning,row)
        }
        val known = ranked.sortedWith(compareByDescending<Triple<WgCell,Int,Int>> { it.second }.thenBy { it.third }).firstOrNull()?.first
        if (known != null || goals.values.none { it>0 }) return known
        if (cells.any { c -> c.targetIds.any { (goals[it] ?: 0)>0 } }) return null
        // No visible confirmed target: try a positively identified nonordinary
        // obstacle, never a normal fruit, unclassified patch or inferred lattice point.
        // Learned correlations only rank already eligible objects.
        val active = goals.filterValues { it>0 }.keys
        return cells.filter { it.row !in excluded && it.label !in excludedGeneric &&
            it.confidence >= WgEngine.MIN_CONFIDENCE && isGenericObstacle(it) }
            .groupBy { it.row }.values.map { row ->
                val anchor = row.sortedWith(compareByDescending<WgCell> { knowledge.score(it.label,active) }
                    .thenByDescending { it.confidence }.thenBy { it.col }).first()
                anchor to (row.size * 10 + row.sumOf { knowledge.score(it.label,active) })
            }.sortedWith(compareByDescending<Pair<WgCell,Int>> { it.second }.thenBy { it.first.row }).firstOrNull()?.first
    }
}

/** Conservative match-3 fallback: no diagonal, obstacle/unknown swaps or pre-existing-match credit. */
object WgFallbackPlanner {
    fun choose(cells: List<WgCell>, goals: Map<String, Int>): Pair<WgCell,WgCell>? {
        val byPos = cells.associateBy { it.row to it.col }
        fun movable(c: WgCell) = c.obstacleLayers == 0 && c.label in setOf("red","blue","green","yellow","purple","orange")
        val labels = cells.filter(::movable).associate { (it.row to it.col) to it.label }
        fun matches(m: Map<Pair<Int,Int>,String>, at: Pair<Int,Int>): Set<Pair<Int,Int>> {
            val label = m[at] ?: return emptySet()
            val result = mutableSetOf<Pair<Int,Int>>()
            for ((dr, dc) in listOf(1 to 0, 0 to 1)) {
                val line = mutableSetOf(at)
                for (sign in listOf(-1,1)) {
                    var i = 1
                    while (m[(at.first + i*dr*sign) to (at.second + i*dc*sign)] == label) {
                        line += (at.first + i*dr*sign) to (at.second + i*dc*sign); i++
                    }
                }
                if (line.size >= 3) result += line
            }
            return result
        }
        var best: Pair<WgCell,WgCell>? = null
        var bestScore = 0
        for (a in cells.filter(::movable).sortedWith(compareBy<WgCell> { it.row }.thenBy { it.col })) {
            val ap = a.row to a.col
            for (bp in listOf(a.row+1 to a.col, a.row to a.col+1)) {
                val b = byPos[bp] ?: continue
                if (!movable(b) || a.label == b.label) continue
                val swapped = labels.toMutableMap().apply { put(ap,b.label); put(bp,a.label) }
                val newMatches = (matches(swapped,ap) + matches(swapped,bp)) - (matches(labels,ap) + matches(labels,bp))
                if (newMatches.isEmpty()) continue
                val score = newMatches.size + newMatches.sumOf { pos ->
                    val matched = byPos[pos]!!
                    5 * matched.targetIds.count { (goals[it] ?: 0) > 0 } +
                        listOf(pos.first+1 to pos.second,pos.first-1 to pos.second,pos.first to pos.second+1,pos.first to pos.second-1)
                        .sumOf { byPos[it]?.obstacleLayers?.coerceIn(0,3) ?: 0 }
                }
                if (score > bestScore) { bestScore = score; best = a to b }
            }
        }
        return best
    }
}
