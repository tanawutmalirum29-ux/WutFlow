package com.wutflow.app

import kotlin.math.hypot
import kotlin.math.roundToLong

/** A crop identified in the field need not be available in the first seed menu. */
internal data class FieldCrop(val id: String, val th: String, val en: String) {
    fun title(thai: Boolean) = if (thai) th else en
}

internal enum class Crop(val key: String, val th: String, val en: String, val minutes: Int) {
    WHEAT("wheat", "ข้าวสาลี", "Wheat", 2),
    CORN("corn", "ข้าวโพด", "Corn", 5),
    CARROT("carrot", "แครอท", "Carrot", 10),
    SOYBEAN("soybean", "ถั่วเหลือง", "Soybean", 20),
    SUGARCANE("sugarcane", "อ้อย", "Sugarcane", 30);

    val fieldId get() = "crop.$key"
    val inField get() = FieldCrop(fieldId, th, en)
    val pickerId get() = "review.seed_$key"
    val growthMs get() = minutes * 60_000L
    fun title(thai: Boolean) = if (thai) th else en
}

internal data class Rotation(val crops: List<Crop>, val repeat: Boolean = true) {
    val minutes get() = crops.sumOf { it.minutes.toLong() }
    fun next(index: Int): Int? = when {
        crops.isEmpty() -> null
        index < crops.lastIndex -> index + 1
        repeat -> 0
        else -> null
    }
}

internal enum class PlotPhase(val th: String, val en: String, val blocked: Boolean = false) {
    CHECK("รอตรวจภาพ", "Check field"),
    EMPTY("ดินว่าง", "Empty"),
    SOWING("รอยืนยันการปลูก", "Verify planting"),
    GROWING("กำลังเติบโต", "Growing"),
    MATURE("โตเต็มที่ • รอตรวจเคียว", "Mature • check sickle"),
    HARVESTING("รอยืนยันดินว่าง", "Verify harvest"),
    UNCLEAR("ภาพไม่ชัด • ตรวจซ้ำ", "Unclear • recheck"),
    LOST("ยังหาแปลงไม่พบ", "Plot not in view"),
    CONFIRM("ตรวจชนิดพืชหรือสิ่งบังแล้วลองใหม่", "Check crop or obstruction", true),
    SEEDS("ตรวจชนิดเมล็ด", "Check seed identity", true),
    POSITION("ตรวจมุมกล้อง • ยังยืนยันแปลงไม่ได้", "Check view • position unconfirmed", true),
    MAP("ผังเปลี่ยน • ยืนยันตำแหน่งใหม่", "Layout changed • confirm slot", true),
    FINISHED("ครบแผนแล้ว", "Plan complete", true);

    fun title(thai: Boolean) = if (thai) th else en
}

/** Runtime fields exist only for this W session. A due time can only make an inspection eligible.
 * The queue never returns an input gesture. */
internal data class PlotPlan(
    val slot: String,
    val geometry: String,
    val rotation: Rotation = Rotation(emptyList()),
    val enabled: Boolean = false,
    val priority: Int = 1,
    val index: Int = 0,
    val pending: Rotation? = null,
    val phase: PlotPhase = PlotPhase.CHECK,
    val current: FieldCrop? = null,
    val plantedAt: Long = 0,
    val due: Long = 0,
    val checkedAt: Long = 0,
    val similarity: Double? = null,
    val wake: Long = 0,
    val failures: Int = 0,
    val completed: Long = 0,
    val sowMs: Long = 6_000,
    val reapMs: Long = 6_000
) {
    init {
        require(slot.isNotBlank() && (index in rotation.crops.indices || (index == 0 && rotation.crops.isEmpty() && current == null)) && priority in 0..2)
        require(similarity == null || similarity in 0.0..1.0)
    }

    val configured get() = rotation.crops.isNotEmpty()
    val crop get() = rotation.crops[index]
    // The player may have planted something else while automation was off.
    // Keep the observed crop separate from the user's planned position.
    val unplanned get() = current != null && current.id != crop.fieldId
    val nextCrop get() = pending?.crops?.first() ?: if (unplanned) crop
        else rotation.next(index)?.let { rotation.crops[it] }
    val occupied get() = current != null || phase == PlotPhase.SOWING || phase == PlotPhase.GROWING
    val active get() = configured && enabled && !phase.blocked

    fun edit(value: Rotation): PlotPlan = when {
        value.crops.isEmpty() -> PlotPlan(slot, geometry, value, enabled, priority)
        value == rotation -> copy(pending = null)
        occupied -> copy(pending = value)
        else -> copy(rotation = value, index = 0, pending = null, phase = PlotPhase.CHECK, wake = 0, failures = 0)
    }

    fun retry() = copy(
        phase = PlotPhase.CHECK, wake = 0, failures = 0,
        index = if (phase == PlotPhase.FINISHED) 0 else index
    )

    /** Called after two positive occupancy frames. A seedling cannot identify a species.
     * Without a verified seed or previous plant, leave current unknown until maturity. */
    fun growing(now: Long, gestureAt: Long? = null): PlotPlan {
        val start = gestureAt ?: plantedAt
        val eta = if (gestureAt != null) gestureAt + crop.growthMs else due
        return copy(
            phase = PlotPhase.GROWING, current = if (gestureAt != null) crop.inField else current,
            plantedAt = start, due = eta, checkedAt = now, failures = 0,
            similarity = null, wake = if (eta > now) eta else now + if (eta == 0L) 30_000 else 10_000
        )
    }

    /** A completed but visually obscured sow needs another inspection,
     * not a permanent seed-identity error. The timer is only a tentative
     * estimate until the actual bed is inspected; no crop is invented. */
    fun awaitSowCheck(now:Long,completedAt:Long):PlotPlan {
        val estimate=if(completedAt>0)completedAt+crop.growthMs else 0L
        return copy(phase=PlotPhase.SOWING,current=null,plantedAt=completedAt,
            due=estimate,checkedAt=now,wake=now+30_000,failures=0,similarity=null)
    }

    /** An unclear harvest is not a full silo, a failed gesture, or an
     * empty bed. Keep the current crop and rotation until fresh evidence. */
    fun awaitHarvestCheck(now:Long):PlotPlan=copy(phase=PlotPhase.HARVESTING,
        checkedAt=now,wake=now+5_000L*(1L shl failures.coerceIn(0,3)),
        failures=(failures+1).coerceAtMost(3),similarity=null)

    fun mature(now: Long, score: Double, observed: FieldCrop = crop.inField) = copy(
        phase = PlotPhase.MATURE, current = observed, checkedAt = now,
        plantedAt = if (observed.id == current?.id) plantedAt else 0,
        due = if (observed.id == current?.id) due else 0,
        similarity = score, failures = 0, wake = now
    )

    /** A verified empty plot or a user-authorized full completed harvest route closes an identified crop.
     * Once closed, repeated empty observations are idempotent, even for [W,W]. */
    fun empty(now: Long): PlotPlan {
        val bare = copy(phase = PlotPhase.EMPTY, current = null, plantedAt = 0, due = 0,
            checkedAt = now, similarity = null, wake = now, failures = 0)
        if (current == null) return if (pending == null) bare
            else bare.copy(rotation = pending, index = 0, pending = null)
        val done = bare.copy(completed = completed + 1)
        if (pending != null) return done.copy(rotation = pending, index = 0, pending = null)
        if (unplanned) return done
        val next = rotation.next(index) ?: return done.copy(enabled = false, phase = PlotPhase.FINISHED)
        return done.copy(index = next)
    }

    fun failed(reason: PlotPhase, now: Long): PlotPlan {
        val n = (failures + 1).coerceAtMost(3)
        val problem = if (reason.blocked || n < 3) reason else PlotPhase.CONFIRM
        return copy(phase = problem, failures = n, checkedAt = now, similarity = null,
            wake = now + 5_000L * (1L shl (n - 1)))
    }

    fun timed(sow: Boolean, elapsed: Long): PlotPlan {
        val average = ((if (sow) sowMs else reapMs) * 3 + elapsed.coerceIn(1_000, 60_000)) / 4
        return if (sow) copy(sowMs = average) else copy(reapMs = average)
    }

    companion object {
        fun key(p: LayoutPoint) = listOf(p.x, p.y, p.w, p.h, p.wheatShape.name).joinToString("/")
        fun from(p: LayoutPoint) = PlotPlan(p.slot, key(p))
    }
}

/** One non-preemptive screen lease. Re-evaluate after each visit instead of keeping
 * stale commands. Once a job has waited 45 s the oldest eligible job wins. */
internal object PlantingQueue {
    data class Choice(val point: LayoutPoint, val costMs: Long, val waitedMs: Long, val urgent: Boolean)
    data class Decision(val choice: Choice?, val wakeAt: Long?)

    /** A backed-off sow/harvest verification is NOT a growing crop. The
     * shop may use spare time only once all enabled planned fields have
     * confirmed growth or finished their rotation. */
    fun shopAllowed(plans:Collection<PlotPlan>):Boolean =
        plans.filter{it.enabled && it.configured}.all{it.phase==PlotPhase.GROWING || it.phase==PlotPhase.FINISHED}

    fun choose(now: Long, plans: Collection<PlotPlan>, points: Map<String, LayoutPoint>,
               location: LayoutPoint?, unseen: Set<String> = emptySet(), startedAt: Long = now): Decision {
        val jobs = plans.mapNotNull { plan ->
            val point = points[plan.slot] ?: return@mapNotNull null
            if (!plan.active || !point.field || plan.geometry != PlotPlan.key(point)) return@mapNotNull null
            val ready = if (plan.slot in unseen || plan.wake == 0L) startedAt else plan.wake
            Triple(plan, point, ready)
        }
        val future = jobs.map { it.third }.filter { it > now }.minOrNull()
        val choices = jobs.mapNotNull { (plan, p, ready) ->
            if (ready > now) return@mapNotNull null
            val age = now - ready
            val distance = location?.let { hypot(it.x - p.x, it.y - p.y) } ?: 0.0
            val travel = (distance * 1_500).roundToLong().coerceAtMost(12_000)
            val work = when {
                plan.phase == PlotPhase.EMPTY -> plan.sowMs
                plan.current != null -> plan.reapMs
                else -> 3_000L
            }
            val busy = travel + work
            val delay = if (future == null) 0L else (busy - (future - now)).coerceAtLeast(0L)
            val bonus = when (plan.phase) {
                PlotPhase.MATURE -> 3_000L
                PlotPhase.HARVESTING, PlotPhase.SOWING -> 4_000L
                PlotPhase.GROWING -> if (plan.due in 1..now) 2_000L else 0L
                else -> 0L
            }
            val uncertainty = ((1 - (plan.similarity ?: .85)) * 2_000).roundToLong()
            Choice(p, busy + delay + uncertainty - age - bonus - (plan.priority - 1) * 4_000,
                age, age >= 45_000)
        }
        val selected = choices.minWithOrNull(compareBy<Choice>(
            { !it.urgent }, { if (it.urgent) -it.waitedMs else it.costMs }, { it.point.slot }
        ))
        return Decision(selected, future)
    }
}

internal fun plantingTime(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0) + 999) / 1000
    return (seconds / 60).toString().padStart(2, '0') + ":" + (seconds % 60).toString().padStart(2, '0')
}
