package com.wutflow.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Optional photos supplied to the test process only. See docs/SMART_VISION_TH.md. */
@RunWith(AndroidJUnit4::class)
class VisionDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val identity = Identity("test.sunflower","ทานตะวัน","Sunflower","flower",Place.OTHER)
    private fun photo(name: String) = File(app.filesDir,name).inputStream().use(::readObject)

    @Test fun bundledReleaseOpens() {
        val repo = VisionReleases(app)
        repo.open(repo.original).use {
            assertEquals(DIM,it.key.dimension)
            assertTrue(it.global.labels.isNotEmpty())
        }
    }

    @Test fun teachAndExport() {
        assumeTrue(args.getString("phase") == "A")
        val name = "qa-vision.db"
        app.deleteDatabase(name)
        val base = FarmPlan(requireNotNull(FieldGrid.begin(WheatGrid.tile,LivePlotViewport(1280,720,0,0,1280,720))),16.0/9)
        val pose = FarmPose(.08,-.03)
        val frame = HarvestFrame(640,360,IntArray(640*360) { 0xff498d26.toInt() })
        val train = File(app.filesDir,"train.jpg").readBytes()
        var plan = base
        FarmStore(app,name).use { db ->
            for (at in listOf(FarmCell(0,0),FarmCell(-2,-2))) {
                val item = FarmObject(Place.OTHER,identity=identity)
                val scene = Scene(frame.w,frame.h,emptyList())
                val anchor = VisualAnchor(pose,scene,scene,emptySet())
                plan = requireNotNull(plan.put(at,item.copy(anchor=anchor)))
                val geometry = requireNotNull(AnchorGeometry.from(plan,at,pose,frame.w,frame.h))
                // Real object photograph with synthetic grid/context. Repeated frames must deduplicate.
                val crop = AnchorImages.render(frame,geometry,1280,720)
                val example = crop.copy(files=crop.files+("object.png" to train))
                db.save(plan,LearnedObject(at,anchor,List(3) { example }))
                db.log(mapOf(anchor.key to Drift(1L,3.0,4.0,1.1)))
            }
            // Recreate the v2 layout in this isolated fixture.
            db.writableDatabase.apply {
                execSQL("DROP TABLE ai_samples")
                execSQL("DROP TABLE ai_vectors")
                execSQL("DROP TABLE ai_scanned")
                version = 2
            }
        }
        val repo = VisionReleases(app)
        repo.open(repo.original).use { release ->
            FarmStore(app,name).use { db ->
                val migrated = requireNotNull(db.load())
                assertEquals(plan.places.keys,migrated.places.keys)
                for (obj in migrated.places.values) assertEquals(1,db.history(obj.anchor!!.key).size)
                val store = VisionStore(db)
                store.index(release,false)
                val rows = store.list(release.key)
                assertEquals(2,rows.size)
                assertEquals(2,rows.distinctBy { it.instance }.size)
                assertEquals(1,rows.distinctBy { it.sample.label.id }.size)
                assertTrue(store.list(release.key.copy(version="2.0.0")).isEmpty())
                val sample = rows.first().sample
                val probe = release.engine.extract(photo("train.jpg"))
                assertEquals(1.0,sample.vector.dot(probe),.001)
                File(app.filesDir,"qa.wfai").outputStream().use { Knowledge.write(it,release.key,listOf(sample)) }
                val incoming = File(app.filesDir,"qa.wfai").inputStream().use { Knowledge.read(it,release.key) }
                assertEquals(0,store.import(incoming,release.key))
                store.delete(rows.last().row)
                store.index(release,true)
                assertEquals(1,store.list(release.key).size)
            }
        }
    }

    @Test fun reopenPersonal() {
        assumeTrue(args.getString("phase") == "restart")
        val repo = VisionReleases(app)
        repo.open(repo.original).use { release ->
            FarmStore(app,"qa-vision.db").use { db ->
                val store = VisionStore(db)
                val rows = store.list(release.key)
                assertEquals(1,rows.size)
                val index = VectorIndex(release.key,rows.map { it.sample },release.thresholds)
                assertEquals(identity,index.search(release.key,release.engine.extract(photo("held.jpg"))).best)
            }
        }
    }

    @Test fun freshOfflineInstall() {
        assumeTrue(args.getString("phase") == "B")
        assertFalse(app.getDatabasePath("qa-vision.db").exists())
        assertFalse(File(app.filesDir,"train.jpg").exists())
        val state = VisionBrain.load(app)
        assertTrue(state.personal.isEmpty())
        FarmStore(app).use { assertNull(it.load()) }
        val key = state.release.key
        val engine = state.release.engine
        val result = state.index.search(key,engine.extract(photo("held.jpg")))
        android.util.Log.i("WFAI","held=${result.choices.firstOrNull()?.cosine} ms=${engine.elapsedMs} native=${android.os.Debug.getNativeHeapAllocatedSize()}")
        assertEquals(identity,result.best)
        val medium = state.index.search(key,engine.extract(photo("medium.jpg")))
        assertNull(medium.best)
        assertEquals(identity,medium.choices.first().label)
        assertTrue(state.index.search(key,engine.extract(photo("unknown.jpg"))).choices.isEmpty())
    }
}
