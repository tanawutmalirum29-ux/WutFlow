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

    @Test fun parallelScreenInferenceMatchesSerialAndDoesNotReuseChangedPixels() {
        val repo=VisionReleases(app)
        repo.open(repo.original).use { release ->
            val frame=HarvestFrame(128,64,IntArray(128*64){i->(i*64513) and 0xffffff})
            val boxes=listOf(ScanBox(0,0,64,64),ScanBox(64,0,64,64))
            val serialStart=System.nanoTime()
            val expected=boxes.map { release.engine.extract(frame,it.crop()) }
            val serialNs=System.nanoTime()-serialStart
            ScreenInferencePool(release.engine,2,4*1024*1024).use { pool ->
                assertEquals(2,pool.parallelism)
                val parallelStart=System.nanoTime()
                val actual=pool.classify(frame,boxes){_,vector->vector}
                val parallelNs=System.nanoTime()-parallelStart
                actual.forEachIndexed { i,v -> assertEquals(1.0,expected[i].dot(requireNotNull(v)),.001) }
                val cacheStart=System.nanoTime()
                val cached=pool.classify(frame,boxes){_,vector->vector}
                val cacheNs=System.nanoTime()-cacheStart
                android.util.Log.i("WFAI","scan speed serial_ms=${serialNs/1e6} parallel_ms=${parallelNs/1e6} exact_cache_ms=${cacheNs/1e6}")
                cached.forEachIndexed { i,v -> assertSame(actual[i],v) }
                val changed=frame.copy(rgb=IntArray(frame.rgb.size){i->frame.rgb[i] xor 0x00ffffff})
                val output=pool.classify(changed,boxes){_,vector->vector}
                output.forEachIndexed { i,v ->
                    assertNotSame(actual[i],v)
                    assertEquals(1.0,release.engine.extract(changed,boxes[i].crop()).dot(requireNotNull(v)),.001)
                }
            }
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

    /** Inject the byte transport only. The release, signature and interpreter are real. */
    @Test fun signedUpdate() {
        assumeTrue(args.getString("phase") == "update")
        val source = File(app.filesDir,"upgrade")
        val target = "1.0.2"
        var fault = "signature"
        var resumed = false
        val requests = mutableListOf<String>()
        val repo = VisionReleases(app) { url,offset,receive ->
            val name = url.substringAfterLast('/')
            requests += name
            val data = File(source,name).readBytes()
            if (name == "manifest.sig" && fault == "signature") data[0] = 0
            if (name == "thresholds.json" && fault == "checksum") data[0] = 0
            val length = if (name == "thresholds.json" && fault == "disconnect") 10 else data.size-offset
            if (offset > 0) resumed = true
            receive(data.inputStream(offset,length),offset > 0)
        }
        val baseline = repo.original
        repo.activate(baseline,true)
        for (mode in listOf("signature","checksum","disconnect")) {
            fault = mode
            assertTrue(runCatching { repo.open(target,true).close() }.isFailure)
            assertEquals(baseline,repo.current)
        }
        fault = ""
        repo.open(target,true).use { newer ->
            assertTrue(resumed)
            assertFalse("unchanged model must not download","model.tflite" in requests)
            repo.open(baseline).use { old ->
                assertNotEquals(old.key,newer.key)
                assertEquals(old.key.checksum,newer.key.checksum)
                FarmStore(app,"qa-vision.db").use { farm ->
                    val store = VisionStore(farm)
                    val oldRow = store.list(old.key).single()
                    store.index(newer,false)
                    val row = store.list(newer.key).single()
                    assertEquals(oldRow.instance,row.instance)
                    assertEquals(oldRow.sample.label,row.sample.label)
                    assertEquals(1.0,oldRow.sample.vector.dot(row.sample.vector),.001)
                    assertTrue(runCatching {
                        File(app.filesDir,"qa.wfai").inputStream().use { Knowledge.read(it,newer.key) }
                    }.isFailure)
                }
            }
            repo.activate(target)
        }
        repo.open(repo.current).use { assertEquals(target,it.version) }
        repo.activate(repo.previous)
        assertEquals(baseline,repo.current)
        repo.activate(baseline,true)
        assertTrue(runCatching { repo.open(target).close() }.isFailure)
        repo.open(target,true).use { assertEquals(target,it.version) }
        repo.activate(baseline,true)
    }

    @Test fun separateTrialSchemaIsPreserved() {
        val name = "qa-legacy-grid.db"
        app.deleteDatabase(name)
        FarmStore(app,name).use { db ->
            db.writableDatabase.apply {
                execSQL("DROP TABLE ai_vectors")
                execSQL("DROP TABLE ai_scanned")
                execSQL("DROP TABLE ai_samples")
                execSQL("CREATE TABLE embeddings(anchor_id TEXT PRIMARY KEY,fingerprint TEXT NOT NULL,features BLOB NOT NULL)")
                execSQL("INSERT INTO embeddings VALUES('legacy','incompatible',zeroblob(4096))")
                version = 3
            }
        }
        FarmStore(app,name).use { db ->
            assertEquals(4,db.readableDatabase.version)
            assertTrue(db.readableDatabase.rawQuery("SELECT 1 FROM embeddings",null).use { it.moveToFirst() })
            assertEquals(0,db.readableDatabase.rawQuery("SELECT * FROM ai_vectors",null).use { it.count })
        }
        app.deleteDatabase(name)
    }

    @Test fun publicGameCrops() {
        assumeTrue(args.getString("phase") == "web")
        val name = "qa-public-images.db"
        app.deleteDatabase(name)
        val repo = VisionReleases(app)
        fun region(file: String, left: Int, top: Int, right: Int, bottom: Int): HarvestFrame {
            val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeFile(File(app.filesDir,file).path))
            try {
                fun px(n: Int) = (n*bitmap.width+400)/800
                val w = px(right)-px(left)
                val h = px(bottom)-px(top)
                val rgb = IntArray(w*h)
                bitmap.getPixels(rgb,0,w,px(left),px(top),w,h)
                return HarvestFrame(w,h,rgb)
            } finally { bitmap.recycle() }
        }
        repo.open(repo.original).use { release ->
            val engine = release.engine
            val truck = Identity.local(Place.TRUCK)
            val example = VectorSample(truck,engine.extract(region("farm1.jpg",309,170,437,271)),1.0)
            val live = VectorIndex(release.key,listOf(example),release.thresholds)
            val held = live.search(release.key,engine.extract(region("farm4.jpg",576,271,683,353)))
            android.util.Log.i("WFAI","truck cosine=${held.choices.firstOrNull()?.cosine} ms=${engine.elapsedMs}")
            assertEquals(truck,held.best)
            val type = release.global.labels.single { it.kind == Place.CHICKEN_PEN }
            val preview = type.copy(state="preview",states=(type.states+"preview").distinct())
            val first = region("farm7.jpg",350,31,686,225)
            val second = region("farm7.jpg",122,92,456,298)
            FarmStore(app,name).use { db ->
                val store = VisionStore(db)
                store.teachPhoto(app.cacheDir,first,preview,release)
                store.teachPhoto(app.cacheDir,second,preview,release)
                assertTrue(runCatching { store.teachPhoto(app.cacheDir,first,preview,release) }.isFailure)
                val state = VisionState(release,store.list(release.key))
                assertEquals(2,state.personal.distinctBy { it.instance }.size)
                assertEquals(1,state.personal.map { it.sample.label.id }.distinct().size)
                assertEquals((release.global.samples.map { it.label.id } + preview.id).toSet(),
                    state.index.labels.map { it.id }.toSet())
                assertTrue(state.live.samples.none { it.label.state == "preview" })
                assertNull(db.load())
                val samples = state.personal.map { it.sample }
                android.util.Log.i("WFAI","pens same scene cosine=${samples[0].vector.dot(samples[1].vector)}")
                for (row in state.personal) {
                    store.delete(row.row)
                    assertFalse(requireNotNull(row.image).exists())
                }
            }
        }
        app.deleteDatabase(name)
    }

    /** Optional, locally supplied reference and probe crops. No real farm files in the test APK. */
    @Test fun teachPreviewTypes() {
        assumeTrue(args.getString("phase") == "pensA")
        val name = "qa-pens.db"
        app.deleteDatabase(name)
        val repo = VisionReleases(app)
        repo.open(repo.original).use { release ->
            FarmStore(app,name).use { db ->
                val store = VisionStore(db)
                for (kind in listOf("chicken","cow")) {
                    val type = release.global.labels.single { it.id == "animal.$kind" }
                    val preview = type.copy(state="preview",states=(type.states+"preview").distinct())
                    store.teachPhoto(app.cacheDir,photo("${kind}1.png"),preview,release)
                }
                val rows = store.list(release.key)
                assertEquals(2,rows.size)
                assertNull(db.load())
                File(app.filesDir,"pens.wfai").outputStream().use { output ->
                    Knowledge.write(output,release.key,rows.map { it.sample })
                }
                for (row in rows) store.delete(row.row)
            }
        }
        app.deleteDatabase(name)
    }

    @Test fun recognizeOtherPensOffline() {
        assumeTrue(args.getString("phase") == "pensB")
        val state = VisionBrain.load(app)
        assertTrue(state.personal.isEmpty())
        assertTrue(state.live.samples.isEmpty())
        FarmStore(app).use { assertNull(it.load()) }
        val engine = state.release.engine
        for (kind in listOf("chicken","cow")) {
            assertFalse(File(app.filesDir,"${kind}1.png").exists())
            for (i in 2..3) {
                val feature = engine.extract(photo("$kind$i.png"))
                val result = state.index.search(state.release.key,feature)
                android.util.Log.i("WFAI","$kind$i: ${result.choices.map { it.cosine }} ms=${engine.elapsedMs}")
                assertEquals("animal.$kind",result.best?.id)
            }
        }
        val unknown = state.index.search(state.release.key,engine.extract(photo("other.png")))
        assertTrue(unknown.choices.isEmpty())
    }
}
