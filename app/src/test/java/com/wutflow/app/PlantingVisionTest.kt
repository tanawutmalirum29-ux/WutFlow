package com.wutflow.app

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlantingVisionTest {
    private fun ripe(crop: Crop, score: Double = .96) = Candidate(Identity(crop.fieldId, crop.th, crop.en,
        "crop", Place.PLOT, listOf("ripe"), "ripe"), score)
    private fun seed(crop: Crop) = Candidate(Identity(crop.pickerId, crop.th, crop.en, "picker", Place.MENU), .97)

    @Test fun signedSnapshotSeparatesAllFiveSeedsRipeCropsAndSilo() {
        val folder = File("../wutflow-vision/releases/1.7.1")
        val key = ModelKey.parse(JSONObject(File(folder, "manifest.json").readText()).getJSONObject("model"))
        val samples = Knowledge.read(File(folder, "reviewed.wfai").inputStream(), key)
        val thresholds = Thresholds(.90, .74, .07)
        // Exclude each query from the index. These are correlated samples from the
        // same release, a regression check rather than independent farm accuracy.
        fun accepted(queries: List<VectorSample>): Int {
            var count = 0
            for (sample in queries) {
                val index = VectorIndex(key, samples.filterNot { it === sample }, thresholds)
                val label = index.search(key, sample.vector).best ?: continue
                assertEquals(sample.label.id, label.id)
                count++
            }
            return count
        }
        for (crop in Crop.entries) {
            val field = samples.filter { it.label.id == crop.fieldId && it.label.state == "ripe" }
            assertTrue(field.isNotEmpty())
            val seeds = samples.filter { it.label.id == crop.pickerId }
            assertTrue(seeds.isNotEmpty())
            val inventory = samples.first { it.label.id == "review.inventory_" + crop.key }
            assertFalse(SeedPickerKnowledge.isLabel(inventory.label))
            val fieldsFound = accepted(field)
            val seedsFound = accepted(seeds)
            println("$crop ripe $fieldsFound/${field.size}, seed $seedsFound/${seeds.size}")
            assertTrue(fieldsFound * 100 >= 95 * field.size)
            assertEquals(seeds.size, seedsFound)
            assertTrue(seeds.all { SeedPickerKnowledge.isLabel(it.label) })
        }
    }

    @Test fun completePageFastPathRequiresEveryDistinctSeedAndNoConflictingBadge() {
        val pairs=Crop.entries.mapIndexed{i,crop->
            ScanBox(30+i*60,100,40,40) to seed(crop)
        }
        val badges=pairs.associate{(box,_)->box to SeedBadge(box.x+20,120,null)}
        assertTrue(PlantingVision.fullSeedPage(pairs,badges))
        assertFalse(PlantingVision.fullSeedPage(pairs.dropLast(1),badges))
        assertFalse(PlantingVision.fullSeedPage(pairs.dropLast(1)+
            (pairs.last().first to pairs.first().second),badges))
        val alternate=pairs.first().first.copy(w=42)
        assertFalse(PlantingVision.fullSeedPage(pairs+(alternate to pairs.last().second),
            badges+(alternate to badges.getValue(pairs.first().first))))
    }

    @Test fun oneContextCannotAuthorizeAnother() {
        assertNull(PlantingVision.fieldLabel(Crop.entries.map(::seed)))
        assertNull(PlantingVision.fieldLabel(listOf(ripe(Crop.CARROT, .899))))
        assertNull(PlantingVision.fieldLabel(listOf(ripe(Crop.WHEAT), ripe(Crop.CORN))))
        val a = ScanBox(100, 40, 48, 48)
        val b = ScanBox(200, 60, 48, 48)
        val badges = mapOf(a to SeedBadge(124, 64, 24), b to SeedBadge(224, 84, 2))
        val hits = listOf(a to seed(Crop.CORN), b to seed(Crop.CARROT))
        val corn = PlantingVision.uniqueSeed(Crop.CORN, hits, badges)
        assertEquals(OverlayPoint(124, 64), corn?.point)
        assertEquals(24, corn?.stock)
        assertEquals(2, PlantingVision.uniqueSeed(Crop.CARROT, hits, badges)?.stock)
        assertNull(PlantingVision.uniqueSeed(Crop.WHEAT, hits, badges))
        assertNull(PlantingVision.uniqueSeed(Crop.CORN, hits + (b to seed(Crop.CORN)), badges))
        assertNull(PlantingVision.uniqueSeed(Crop.CORN, listOf(a to ripe(Crop.CORN)), badges))
        assertNull(PlantingVision.uniqueSeed(Crop.CORN, hits, emptyMap()))
        val inventory = Candidate(Identity("review.inventory_corn","ข้าวโพด","Corn","inventory",Place.MENU), .97)
        val alternate = a.copy(w = 50)
        assertNull(PlantingVision.uniqueSeed(Crop.CORN, hits + (alternate to inventory),
            badges + (alternate to badges.getValue(a))))
        assertEquals(corn, PlantingVision.uniqueSeed(Crop.CORN, listOf(a to seed(Crop.CORN), b to inventory), badges))
    }

    @Test fun screenEvidenceCanVetoButCannotTurnSoilOrFoliageIntoRipeCrops() {
        val field = VisibleWheatVision.fields(synthetic { x, _ -> soil(x) }).single()
        val point = FarmLayoutTemplate.starter.points.single { it.number == 1 }
        val neighbor = FarmLayoutTemplate.starter.points.single { it.number == 2 }
        val corn = ScanMatch(field.bounds(), ripe(Crop.CORN).label, .96)
        val other = corn.copy(box = ScanBox(0,0,25,25), layoutPoint = neighbor)
        val ripeWheat = PlantingVision.Observation(PlantingVision.State.MATURE, .96, Crop.WHEAT.inField)
        val empty = PlantingVision.Observation(PlantingVision.State.EMPTY)
        val foliage = PlantingVision.Observation(PlantingVision.State.GROWING)
        val unclear = PlantingVision.Observation(PlantingVision.State.UNCLEAR)
        for (local in listOf(ripeWheat, empty, foliage, unclear)) {
            fun decide(hit: ScanMatch) = PlantingVision.reconcile(local, field, point.slot, listOf(hit))
            assertEquals(unclear, decide(corn))
            assertEquals(unclear, decide(other.copy(layoutPoint = point)))
            assertEquals(local, decide(other))
            assertEquals(local, decide(corn.copy(score = .899)))
            assertEquals(local, decide(corn.copy(label = seed(Crop.CORN).label)))
        }
        assertEquals(ripeWheat, PlantingVision.reconcile(ripeWheat, field, point.slot,
            listOf(corn.copy(label = ripe(Crop.WHEAT).label))))
    }

    @Test fun changingGrowthStageCanOnlyConfirmOccupancy() {
        val seedling = PlantingVision.Observation(PlantingVision.State.PLANTED)
        val leaves = PlantingVision.Observation(PlantingVision.State.GROWING)
        val corn = PlantingVision.Observation(PlantingVision.State.MATURE, .98, Crop.CORN.inField)
        val wheat = corn.copy(crop = Crop.WHEAT.inField)
        val soil = PlantingVision.Observation(PlantingVision.State.EMPTY)
        val unclear = PlantingVision.Observation(PlantingVision.State.UNCLEAR)
        assertTrue(seedling.agrees(leaves))
        assertTrue(leaves.agrees(seedling))
        assertTrue(corn.agrees(corn.copy(score = .94)))
        assertFalse(corn.agrees(wheat))
        assertFalse(unclear.agrees(unclear))
        for (other in listOf(soil, corn, wheat, unclear)) {
            assertFalse(other.agrees(seedling))
            assertFalse(leaves.agrees(other))
        }
    }

    @Test fun confirmedFirstPageFindsAllPaleBadgesWithoutReadingNumbers() {
        val f=HarvestFrame(640,360,IntArray(640*360){0x6caa39})
        // Two native badge-like localization cues, one deliberately unreadable.
        for(y in 105..121)for(x in 140..170)f.rgb[y*f.w+x]=0xfffce2
        for(y in 105..121)for(x in 235..265)f.rgb[y*f.w+x]=0xfffce2
        for(y in 108..118)for(x in 145..149)f.rgb[y*f.w+x]=0x191919
        val p=OverlayPoint(340,225)
        val page=SeedMenuPager.Page(OverlayPoint(120,245),1,ScanBox(75,50,360,240),40)
        val probes=PlantingVision.pageIconProbes(f,p,page,null)
        assertEquals(2,probes.values.distinct().size)
        assertNotEquals(probes.values.elementAt(0),probes.values.elementAt(1))
        assertTrue(probes.values.all{it.stock==null})
        val wheat=probes.entries.first{it.value.cx<220}
        val corn=probes.entries.first{it.value.cx>220}
        assertNotNull(PlantingVision.uniqueSeed(Crop.WHEAT,listOf(wheat.key to seed(Crop.WHEAT),
            corn.key to seed(Crop.CORN)),probes))
        assertNull(PlantingVision.uniqueSeed(Crop.WHEAT,listOf(wheat.key to seed(Crop.WHEAT),
            corn.key to seed(Crop.WHEAT)),probes))
        assertTrue(PlantingVision.pageIconProbes(f,p,page.copy(page=2),null).isEmpty())
        assertTrue(PlantingVision.pageIconProbes(f,p,page,ScanBox(0,0,f.w,f.h)).isEmpty())
        assertEquals(1,SeedBadge.find(f,p,20,null,readStock=false).size)
    }

    private fun synthetic(tile: (Int, Int) -> Int) = HarvestFrame(640, 360, IntArray(640 * 360) { i ->
        val x = i % 640
        val y = i / 640
        if (x + 2 * y in 520..840 && x - 2 * y in -120..120) tile(x, y) else 0x6CAA39
    })
    private fun soil(x: Int) = if ((x / 4) % 2 == 0) 0xB55124 else 0x8A5124

    @Test fun allCellsAreCheckedBeforeSpeciesAndSeedlingNamesAreNeverGuessed() {
        val earth = synthetic { x, _ -> soil(x) }
        val field = VisibleWheatVision.fields(earth).single()
        assertEquals(PlantingVision.State.EMPTY, PlantingVision.inspect(earth, field, null) { _, _ ->
            error("Do not run model for bare soil")
        }.state)
        val sprouts = synthetic { x, y -> if ((x / 3 + y / 3) % 2 == 0) 0x79B22E else soil(x) }
        assertEquals(PlantingVision.State.PLANTED, PlantingVision.inspect(sprouts, field, null) { _, _ ->
            error("No species guess for sprouts")
        }.state)
        val leaves = synthetic { x, _ -> if ((x / 3) % 2 == 0) 0x95BC26 else 0x4B8914 }
        for (crop in Crop.entries) {
            val result = PlantingVision.inspect(leaves, field, null) { _, boxes -> listOf(boxes[0] to ripe(crop)) }
            assertEquals(PlantingVision.State.MATURE, result.state)
            assertEquals(crop.inField, result.crop)
            assertNull(PlantingVision.sickle(leaves, field, 0, null))
            val masked = PlantingVision.inspect(leaves, field, field.bounds()) { _, _ -> error("Hidden") }
            assertEquals(PlantingVision.State.UNCLEAR, masked.state)
        }
        assertEquals(PlantingVision.State.UNCLEAR, PlantingVision.inspect(leaves, field, null) { _, boxes ->
            listOf(boxes[0] to ripe(Crop.CARROT), boxes[1] to ripe(Crop.CORN))
        }.state)
        assertEquals(PlantingVision.State.GROWING, PlantingVision.inspect(leaves, field, null) { _, _ ->
            emptyList()
        }.state)
        val partial = synthetic { x, _ -> if (x < 320) soil(x) else 0x999999 }
        assertEquals(PlantingVision.State.UNCLEAR, PlantingVision.inspect(partial, field, null).state)
    }

    @Test fun alertOrDarkSceneBlocksCommands() {
        assertTrue(PlantingVision.covered(HarvestFrame(320, 180, IntArray(320 * 180) { 0xffecd3 })))
        assertTrue(PlantingVision.covered(HarvestFrame(320, 180, IntArray(320 * 180))))
        assertFalse(PlantingVision.covered(synthetic { x, _ -> soil(x) }))
    }
}
