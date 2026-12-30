package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class PlantingTest {
    private val fields = FarmLayoutTemplate.starter.points.filter { it.field }.associateBy { it.slot }
    private fun point(n: Int) = fields.values.single { it.number == n }
    private fun plan(n: Int, crop: Crop = Crop.WHEAT) =
        PlotPlan.from(point(n)).copy(rotation = Rotation(listOf(crop)), enabled = true)
    private val rotation = Rotation(listOf(Crop.WHEAT, Crop.WHEAT, Crop.CORN, Crop.CARROT))

    @Test fun shopOnlyDuringConfirmedGrowthNotDeferredSow(){
        val growing=plan(1).growing(2000,1000)
        val pending=plan(2).awaitSowCheck(5000,4500)
        assertFalse(PlantingQueue.shopAllowed(listOf(growing,pending)))
        assertFalse(PlantingQueue.shopAllowed(listOf(growing,plan(2).copy(phase=PlotPhase.UNCLEAR))))
        assertTrue(PlantingQueue.shopAllowed(listOf(growing,plan(2).growing(5000,4500))))
        assertTrue(PlantingQueue.shopAllowed(listOf(growing,plan(2).copy(enabled=false))))
        assertTrue(PlantingQueue.shopAllowed(emptyList()))
    }

    @Test fun fiveCropsRepeatedAndReorderedWithoutReidentifyingSteps() {
        assertEquals(listOf(2, 5, 10, 20, 30), Crop.entries.map { it.minutes })
        assertEquals(19L, rotation.minutes)
        assertEquals(67L, Rotation(Crop.entries).minutes)
        val one = plan(1).edit(rotation).growing(1000, 750)
        assertEquals(120_750L, one.due)
        val two = one.mature(121_000, .94).empty(125_500)
        assertEquals(1, two.index)
        assertEquals(Crop.WHEAT, two.crop)
        assertEquals(Crop.CORN, two.nextCrop)
        assertEquals(1, two.completed)
        assertEquals(1, two.empty(126_000).completed)
        val reloaded = PlotCodec.decode(PlotCodec.encode(two))
        assertEquals(plan(1).edit(rotation), reloaded)
        val next = two.growing(130_500, 130_000).empty(252_000)
        assertEquals(2, next.index)
        assertEquals(Crop.CORN, next.crop)
        val reordered = rotation.copy(crops = rotation.crops.reversed())
        assertEquals(Crop.CARROT, next.edit(reordered).crop)
        assertEquals("01:24", plantingTime(83_001))
        assertEquals("00:00", plantingTime(-1))
    }

    @Test fun restartTakesLatestSettingsWhileThisSessionHonoursPendingEdits() {
        val original = plan(2, Crop.SOYBEAN).growing(1_000, 900)
        val pending = original.edit(rotation)
        assertEquals(original.crop, pending.crop)
        assertEquals(original.due, pending.due)
        assertEquals(Crop.WHEAT, pending.nextCrop)
        val interrupted = pending.mature(1_202_000, .96).copy(phase = PlotPhase.HARVESTING)
        val reloaded = PlotCodec.decode(PlotCodec.encode(interrupted))
        assertEquals(plan(2).edit(rotation), reloaded)
        val bad = interrupted.awaitHarvestCheck(1_204_000)
        assertTrue(bad.active)
        assertEquals(PlotPhase.HARVESTING,bad.phase)
        assertEquals(Crop.SOYBEAN.inField, bad.current)
        assertEquals(0L, bad.completed)
        val recovered = bad.retry().empty(1_220_000)
        assertEquals(1L, recovered.completed)
        assertEquals(0, recovered.index)
        assertEquals(rotation, recovered.rotation)
        assertNull(recovered.pending)
        assertNull(recovered.current)
        assertEquals(0L, recovered.due)
        assertEquals(0, original.edit(rotation).edit(original.rotation).index)
        assertNull(original.edit(rotation).edit(original.rotation).pending)
    }

    @Test fun manualHarvestWrapAndOneShotCompletionAreIdempotent() {
        val state = plan(3).copy(rotation = rotation, index = 3).growing(500, 100)
        assertEquals(0, state.empty(600_500).index)
        val finish = state.copy(rotation = rotation.copy(repeat = false)).empty(620_000)
        assertEquals(PlotPhase.FINISHED, finish.phase)
        assertFalse(finish.enabled)
        assertNull(finish.nextCrop)
        assertEquals(0, finish.retry().index)
        assertFalse(finish.active)
        val unknown = plan(1).growing(100)
        assertNull(unknown.current)
        assertEquals(0L, unknown.empty(30_500).completed)
    }

    @Test fun matureCropOffPlanIsHarvestedWithoutConsumingTheNextSeed() {
        val tomato = FieldCrop("crop.tomato", "มะเขือเทศ", "Tomato")
        for (wanted in Crop.entries) for (observed in Crop.entries.map { it.inField } + tomato) {
            if (observed.id == wanted.fieldId) continue
            val p = plan(4).edit(Rotation(listOf(Crop.CORN, wanted), repeat = false)).copy(index = 1)
                .growing(5000, 4500).mature(6000, .98, observed)
            assertEquals(0L, p.due)
            assertEquals(wanted, p.nextCrop)
            val checkpoint = p.copy(phase = PlotPhase.HARVESTING)
            assertEquals(observed, checkpoint.current)
            val done = checkpoint.empty(7000)
            assertEquals(wanted, done.crop)
            assertEquals(1, done.index)
            assertTrue(done.active)
            assertEquals(1L, done.empty(8000).completed)
            assertEquals(PlotPhase.FINISHED, done.mature(9000, .97).empty(10_000).phase)
            val edit = checkpoint.edit(rotation).empty(9000)
            assertEquals(rotation, edit.rotation)
            assertEquals(0, edit.index)
        }
    }

    @Test fun timeOnlySchedulesObservationAndDoesNotHarvest() {
        val field = plan(1).growing(1500, 1000)
        val wait = PlantingQueue.choose(120_999, listOf(field), fields, point(1))
        assertNull(wait.choice)
        assertEquals(121_000L, wait.wakeAt)
        assertEquals(point(1), PlantingQueue.choose(121_000, listOf(field), fields, point(2)).choice?.point)
        val late = field.growing(122_000)
        assertEquals(PlotPhase.GROWING, late.phase)
        assertEquals(132_000L, late.wake)
        assertEquals(0L, late.completed)
        val restart = PlantingQueue.choose(2_000, listOf(field), fields, null, setOf(field.slot))
        assertNotNull(restart.choice)
    }

    @Test fun imminentWheatWaitsForScreenWhileNearSoyAndRipeCarrotCompete() {
        val now = 1_000_000L
        val wheat = plan(1).growing(now, now - 112_000)
        val soy = plan(2, Crop.SOYBEAN).empty(now).copy(sowMs = 2500)
        val carrot = plan(3, Crop.CARROT).mature(now, .96)
        val cane = plan(4, Crop.SUGARCANE).growing(now, now - 480_000)
        val queue = listOf(wheat, soy, carrot, cane)
        val first = PlantingQueue.choose(now, queue, fields, point(2))
        assertEquals(point(2), first.choice?.point)
        assertEquals(now + 8000, first.wakeAt)
        val changed = listOf(wheat, soy.growing(now + 9000, now + 8100), carrot, cane)
        assertEquals(point(3), PlantingQueue.choose(now + 9000, changed, fields, point(2)).choice?.point)
        assertEquals(point(1), PlantingQueue.choose(now + 9000,
            changed.filter { it != carrot }, fields, point(2)).choice?.point)
    }

    @Test fun firstBlockedPlotDoesNotStopOthersAndOldJobsOverridePriority() {
        val now = 2_000_000L
        val wheat = plan(1).copy(priority = 2).mature(now, .99)
        val cane = plan(8, Crop.SUGARCANE).copy(priority = 0).mature(now - 45_000, .91)
        val result = PlantingQueue.choose(now, listOf(wheat, cane), fields, point(1))
        assertTrue(requireNotNull(result.choice).urgent)
        assertEquals(point(8), result.choice?.point)
        for (reason in listOf(PlotPhase.SEEDS, PlotPhase.CONFIRM, PlotPhase.MAP)) {
            val bad = cane.failed(reason, now)
            assertEquals(point(1), PlantingQueue.choose(now, listOf(bad, wheat), fields, point(8)).choice?.point)
            assertNull(PlantingQueue.choose(now, listOf(bad), fields, null).wakeAt)
        }
        val disabled = cane.copy(enabled = false)
        assertNull(PlantingQueue.choose(now, listOf(disabled, wheat.copy(geometry = "changed")), fields, null).choice)
        val blurry = wheat.failed(PlotPhase.UNCLEAR, now)
        assertEquals(now + 5000, blurry.wake)
        assertFalse(blurry.failed(PlotPhase.LOST, now + 5000).failed(PlotPhase.LOST, now + 15000).active)
        assertEquals(7000L, wheat.timed(false, 10_000).reapMs)
    }

    @Test fun blankPlansStayEmptyEvenIfSwitchedOnAndDoNotTakeScreenTime() {
        val empty = PlotPlan.from(point(1)).copy(enabled = true)
        assertTrue(empty.rotation.crops.isEmpty())
        assertFalse(empty.active)
        assertNull(empty.nextCrop)
        assertNull(PlantingQueue.choose(100, listOf(empty), fields, null).choice)
        assertEquals(point(2), PlantingQueue.choose(100, listOf(empty, plan(2)), fields, null).choice?.point)
        assertEquals(empty, PlotCodec.decode(PlotCodec.encode(empty)))
        assertEquals(empty, plan(1).growing(100,90).edit(Rotation(emptyList())))
    }

    @Test fun saveOnlySettingsAndMigrateLegacyRuntimeAndPendingPlans() {
        val user = plan(7).edit(rotation.copy(repeat = false)).copy(priority = 2)
        val runtime = user.copy(index = 2, completed = 49).growing(1000, 900)
        val data = PlotCodec.encode(runtime)
        val j = org.json.JSONObject(data)
        assertEquals(setOf("slot", "geometry", "rotation", "priority", "enabled"), j.keys().asSequence().toSet())
        assertEquals(user, PlotCodec.decode(data))
        j.put("index", 2).put("due", 100000).put("phase", "GROWING").put("current", "CORN")
        assertEquals(user, PlotCodec.decode(j.toString()))
        j.put("pending", org.json.JSONObject(PlotCodec.encode(plan(7, Crop.CARROT))).getJSONObject("rotation"))
        assertEquals(plan(7, Crop.CARROT).copy(priority = 2), PlotCodec.decode(j.toString()))
    }

    @Test fun noFixedPlotCountOrCropBias() {
        val many = List(128) { point(1).copy(slot = "field-${it + 1}") }.associateBy { it.slot }
        val plans = many.values.map { PlotPlan.from(it).edit(rotation).copy(enabled = true) }
        assertEquals("field-128", PlantingQueue.choose(70_000, plans.dropLast(1) + plans.last().copy(wake = 1),
            many, null).choice?.point?.slot)
        for (crop in Crop.entries) assertEquals(6000L, plan(1, crop).sowMs)
        assertEquals(4, point(7).wheatShape.tileCount)
        assertEquals(88, fields.values.sumOf { it.wheatShape.tileCount })
    }

    /** Discrete-event soak. Both harvest and replant occupy the only screen.
     * Clocks keep advancing during travel/work. Vision is simulated as successful. */
    @Test fun sixHoursOnEightPlotsAndFiveDifferentDurations() {
        val start = 1_000_000L
        var now = start
        var location: LayoutPoint? = null
        var busy = 0L
        var longest = 0L
        val queue = (1..8).associate { n ->
            val p = plan(n, Crop.entries[(n - 1) % 5]).empty(start)
            p.slot to p
        }.toMutableMap()
        while (now - start < 6 * 3600_000L) {
            val choice = PlantingQueue.choose(now, queue.values, fields, location)
            val job = choice.choice
            if (job == null) {
                now = requireNotNull(choice.wakeAt)
                continue
            }
            val slot = job.point.slot
            longest = maxOf(longest, job.waitedMs)
            val p = queue.getValue(slot)
            val cost = (if (location == job.point) 0L else 2300L) +
                if (p.current != null && p.due > now) 1200L else 6000L
            if (now + cost > start + 6 * 3600_000L) break
            now += cost
            busy += cost
            queue[slot] = when {
                p.current == null -> p.growing(now, now - 750)
                p.due <= now -> p.mature(now - 500, .96).empty(now)
                else -> p.growing(now)
            }
            location = job.point
        }
        println("Soak six hours per plot ${queue.values.map { it.completed }}. Screen busy $busy ms. Max queue wait $longest ms")
        assertTrue(queue.values.all { it.completed > 0 })
        assertTrue(queue.values.single { it.crop == Crop.SUGARCANE }.completed >= 11)
        assertTrue(busy < 6 * 3600_000L)
        assertTrue(longest < 100_000)
    }
}
