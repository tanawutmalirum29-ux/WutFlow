package com.wutflow.app

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VisionPacksTest {
    private val repository = listOf(File(".."),File(".")).map { File(it,"vision-library/hayday") }
        .first { File(it,"manifest.json").isFile }

    @Test fun installAllRealDefinitionsResumeAndReadOffline() {
        val dir = Files.createTempDirectory("vision").toFile()
        try {
            var broken = true
            var resumed = false
            var calls = 0
            val store = VisionPacks(dir) { url,offset,receive ->
                calls++
                val bytes = File(repository,url.substringAfter("/vision-library/hayday/")).readBytes()
                if (broken && !url.endsWith("manifest.json")) {
                    broken = false
                    receive(bytes.copyOf(53).inputStream(),false)
                } else {
                    if (offset == 53) resumed = true
                    receive(bytes.copyOfRange(offset,bytes.size).inputStream(),offset > 0)
                }
            }
            assertEquals(0,calls)
            store.refresh()
            val catalog = store.available()
            val pack = catalog.first()
            assertTrue(catalog.size >= 16)
            assertTrue(runCatching { store.install(pack) }.isFailure)
            assertTrue(store.local().isEmpty())
            catalog.forEach { store.install(it) }
            assertTrue(resumed)
            val end = calls
            val dairy = catalog.first { it.id == "machine.dairy" }
            store.install(dairy)
            assertEquals(end,calls)
            val offline = VisionPacks(dir) { _,_,_ -> error("Network access while offline") }
            assertEquals(catalog.size,offline.local().size)
            val name = offline.identity(dairy)
            assertEquals("เครื่องผลิตนม",name.th)
            assertEquals("Dairy",name.en)
            assertEquals(Place.MACHINE,name.kind)
            assertEquals(name,Identity.parse(name.json()))
            offline.remove(dairy)
            assertFalse(offline.local().any { it.id == name.id })
            assertEquals("machine.dairy",name.id)
        } finally { dir.deleteRecursively() }
    }

    @Test fun corruptedUpdatesDoNotReplaceWorkingPacks() {
        val dir = Files.createTempDirectory("vision").toFile()
        try {
            val store = VisionPacks(dir) { url,_,receive ->
                receive(File(repository,url.substringAfter("/vision-library/hayday/")).inputStream(),false)
            }
            store.refresh()
            val item = store.available().first()
            store.install(item)
            val bad = item.copy(version=2,files=listOf(item.files.first().copy(hash="0".repeat(64))))
            assertTrue(runCatching { store.install(bad) }.isFailure)
            assertEquals(item.id,store.identity(store.local().single()).id)
            val json = JSONObject(item.source)
            json.getJSONArray("files").getJSONObject(0).put("path","../invalid.json")
            assertTrue(runCatching { GamePack.parse(json) }.isFailure)
        } finally { dir.deleteRecursively() }
    }

    @Test fun suggestionsDoNotSubstituteForConfirmationOrOverrideConflicts() {
        val options = listOf(Place.BARN,Place.SILO,Place.MACHINE,Place.PEN).mapIndexed { i,kind ->
            Suggestion(Identity.local(kind),96-2*i)
        }
        val tied = SmartSelection.decide(options,null,emptyList())
        assertNull(tied.selected)
        assertEquals(3,tied.options.size)
        val good = options.take(1)
        assertEquals(Place.BARN,SmartSelection.decide(good,Place.BARN,emptyList()).selected?.kind)
        assertNull(SmartSelection.decide(good,Place.SILO,emptyList()).selected)
        assertNull(SmartSelection.decide(listOf(good.first().copy(shapeMatches=false)),null,emptyList()).selected)
    }

    @Test fun movingABuildingRequiresTwoSightingsAndNeverMutatesTheCamera() {
        val viewport = LivePlotViewport(1280,720,0,0,1280,720)
        val farm = FarmPlan(FieldGrid.begin(WheatGrid.tile,viewport)!!,16.0/9)
        val origin = FarmCell(-2,-2)
        val plan = farm.mark(origin,Place.BARN,2,2)!!
        val target = FarmCell(0,-3)
        val before = plan.field.at(-2.0,-2.0)
        val after = plan.field.at(0.0,-3.0)
        val change = FarmPose((after.x-before.x)/1e6,(after.y-before.y)/1e6)
        val camera = FarmPose(.12,-.07,1.08)
        val search = MapSearch()
        val seen = search.locate(plan,origin,camera,change.then(camera))
        assertEquals(target,seen)
        assertNull(search.confirm(origin,seen))
        assertEquals(target,search.confirm(origin,seen))
        assertNull(search.confirm(origin,null))
        assertNull(search.locate(plan.mark(target,Place.SILO)!!,origin,camera,change.then(camera)))
        assertNull(search.locate(plan,origin,camera,change.copy(scale=1.4).then(camera)))
        assertEquals(origin,plan.owner(origin))
        assertNull(plan.owner(target))
    }

    @Test fun tallObjectExtendsAboveBaseAndDoesNotChangeLockedCells() {
        val viewport = LivePlotViewport(1280,720,0,0,1280,720)
        val farm = FarmPlan(FieldGrid.begin(WheatGrid.tile,viewport)!!,16.0/9)
        val origin = FarmCell(-2,-2)
        val meta = Identity("machine.dairy","เครื่องผลิตนม","Dairy","machine",Place.MACHINE,listOf("idle"),"idle")
        val plan = farm.put(origin,FarmObject(Place.MACHINE,2,2,identity=meta))!!
        val g = AnchorGeometry.from(plan,origin,FarmPose(),640,360)!!
        assertTrue(g.subject.y < g.crop.y)
        assertTrue(g.context.y <= g.subject.y)
        assertEquals(4,g.polygons.size)
        assertEquals(meta,FarmPlan.decode(plan.encode())!!.places[origin]?.label)
    }
}
