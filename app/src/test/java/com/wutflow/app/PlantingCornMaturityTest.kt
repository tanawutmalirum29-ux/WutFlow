package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class PlantingCornMaturityTest {
    private val field = VisibleWheatField(
        (0..2).flatMap { row -> (0..3).map { col -> OverlayPoint(120 + col * 110, 105 + row * 85) } },
        4, 3, 80, 40
    )
    private fun fixture(tall: Boolean, absent: Int = -1, texture: Boolean = true): HarvestFrame {
        val pixels = IntArray(640 * 360) { 0x6caa39 }
        for ((i, p) in field.points.withIndex()) {
            // Soil and short green shoots at the measured ground level.
            for (y in p.y - 11..p.y + 11) for (x in p.x - 29..p.x + 29)
                pixels[y * 640 + x] = if ((x / 3 + y / 3) % 2 == 0) 0x79b22e else 0xb55124
            if (tall && i != absent) for (y in p.y - 42..p.y - 12) for (x in p.x - 23..p.x + 23)
                pixels[y * 640 + x] = if (texture && x % 5 < 2) 0xb9af0b else 0xddcc13
        }
        return HarvestFrame(640, 360, pixels)
    }
    private fun ripe(crop: Crop, score: Double = .96, state: String = "ripe") =
        Candidate(Identity(crop.fieldId, crop.th, crop.en, "crop", Place.PLOT, listOf("ripe", "growing"), state), score)

    @Test fun tallCornWithMisleadingGroundShootsRequiresAgreementOfTwoDistinctProbes() {
        val frame = fixture(true)
        assertEquals(12, field.points.count { PlantingVision.matureCornTile(frame, it, field.tileW, field.tileH) })
        assertTrue(field.points.any { WheatSurvey.shoots(frame, it, field.tileW, field.tileH) })
        fun check(candidates: (List<ScanBox>) -> List<Pair<ScanBox,Candidate>>) =
            PlantingVision.inspect(frame, field, null) { _, boxes -> candidates(boxes) }.state
        assertEquals(PlantingVision.State.MATURE, check { listOf(it[0] to ripe(Crop.CORN), it[1] to ripe(Crop.CORN)) })
        assertEquals(PlantingVision.State.UNCLEAR, check { listOf(it[0] to ripe(Crop.CORN)) })
        assertEquals(PlantingVision.State.UNCLEAR, check { listOf(it[0] to ripe(Crop.CORN), it[0] to ripe(Crop.CORN)) })
        assertEquals(PlantingVision.State.UNCLEAR, check { listOf(it[0] to ripe(Crop.CORN), it[1] to ripe(Crop.CORN, .899)) })
        assertEquals(PlantingVision.State.UNCLEAR, check { listOf(it[0] to ripe(Crop.CORN), it[1] to ripe(Crop.WHEAT)) })
        assertEquals(PlantingVision.State.UNCLEAR, check { listOf(it[0] to ripe(Crop.WHEAT), it[1] to ripe(Crop.WHEAT)) })
        assertEquals(PlantingVision.State.UNCLEAR, check { listOf(it[0] to ripe(Crop.CORN, state = "growing"), it[1] to ripe(Crop.CORN, state = "growing")) })
        assertNull(PlantingVision.sickle(frame, field, 0, null))
    }

    @Test fun shortSeedlingsAndMissingOrFlatCanopyNeverAuthorizeHarvest() {
        val shoots = fixture(false)
        assertEquals(PlantingVision.State.PLANTED, PlantingVision.inspect(shoots, field, null) { _, _ ->
            error("Ordinary shoots must not run a species guess")
        }.state)
        assertEquals(0, field.points.count { PlantingVision.matureCornTile(shoots, it, field.tileW, field.tileH) })
        val missing = fixture(true, absent = 3)
        assertEquals(11, field.points.count { PlantingVision.matureCornTile(missing, it, field.tileW, field.tileH) })
        assertNotEquals(PlantingVision.State.MATURE, PlantingVision.inspect(missing, field, null) { _, boxes ->
            boxes.map { it to ripe(Crop.CORN) }
        }.state)
        val flat = fixture(true, texture = false)
        assertEquals(0, field.points.count { PlantingVision.matureCornTile(flat, it, field.tileW, field.tileH) })
        assertNotEquals(PlantingVision.State.MATURE, PlantingVision.inspect(flat, field, null) { _, boxes ->
            boxes.map { it to ripe(Crop.CORN) }
        }.state)
        val p = field.points.first()
        assertNotEquals(PlantingVision.State.MATURE, PlantingVision.inspect(fixture(true), field,
            ScanBox(p.x - 20, p.y - 40, 40, 20)) { _, boxes -> boxes.map { it to ripe(Crop.CORN) } }.state)
    }

    @Test fun yellowCanopyProposesWholeCropButNotDullBrownRoofs() {
        val pixels = IntArray(640 * 360) { 0x65ad36 }
        for (y in 110..230) for (x in 170..420) {
            if (kotlin.math.abs(x-295)/125.0 + kotlin.math.abs(y-170)/60.0 < 1)
                pixels[y * 640 + x] = if (x % 5 < 2) 0xb9af0b else 0xddcc13
        }
        for (y in 18..72) for (x in 450..565) pixels[y * 640 + x] = 0xb58922
        val boxes = ScreenProposalModel.propose(HarvestFrame(640,360,pixels)).filter {
            it.hint == ScanHint.FIELD && it.expectedId == Crop.CORN.fieldId
        }
        assertTrue(boxes.any { it.x < 210 && it.right > 390 && it.y < 130 && it.bottom > 210 })
        assertFalse(boxes.any { 500 in it.x until it.right && 50 in it.y until it.bottom })
    }
}
