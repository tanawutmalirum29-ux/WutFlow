package com.wutflow.app.pool

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wutflow.app.sha256
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class PoolRemoteStoreTest {
    @Suppress("DEPRECATION")
    @Test fun guideIsTouchThroughAndRemovedEveryTime() {
        val runner=InstrumentationRegistry.getInstrumentation()
        val context=runner.targetContext
        runner.runOnMainSync {
            val view=PoolGuideWindow(context)
            val wm=requireNotNull(context.getSystemService(android.view.WindowManager::class.java))
            val display=android.util.DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(display)
            val w=display.widthPixels
            val h=display.heightPixels
            val d=RouteDrawing(Bounds(0,0,w,w/2),w,h,PoolRoute(listOf(V(.2,.2),V(.8,.4)),"LIMIT"))
            repeat(3) {
                try {
                    assertTrue(view.update(d))
                    val params=view.layoutParams as android.view.WindowManager.LayoutParams
                    assertTrue(params.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE!=0)
                    assertTrue(params.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE!=0)
                    assertTrue(params.alpha<=.8f)
                    assertEquals(d,view.recent.first())
                } finally { view.hide() }
                assertFalse(view.isAttachedToWindow)
                assertTrue(view.recent.isEmpty())
            }
            assertFalse(view.update(d.copy(width=w/2)))
        }
    }

    @Test fun migrateAndReconcilePendingReceiptsWithoutReset() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="pool-migration-${java.util.UUID.randomUUID()}.db"
        val key="a".repeat(64)
        val lost="b".repeat(64)
        val another="c".repeat(64)
        fun ticket(hash:String)=JSONObject().put("key",hash).put("at",1L)
            .put("sha256","d".repeat(64)).put("bytes",100L)
        try {
            context.openOrCreateDatabase(name,0,null).use { db ->
                db.execSQL("CREATE TABLE state (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
                db.execSQL("CREATE TABLE records (seq INTEGER PRIMARY KEY,id TEXT UNIQUE,summary TEXT,payload TEXT,sharing TEXT,batch TEXT)")
                db.execSQL("CREATE TABLE outbox (digest TEXT PRIMARY KEY,bytes BLOB)")
                db.version=1
                for ((n,batch) in listOf(lost,key,key,another).withIndex()) {
                    val item=JSONObject().put("source",if (n==0) "screen" else "observation")
                    db.execSQL("INSERT INTO records(id,summary,payload,sharing,batch) VALUES(?,'old',?,'received',?)",
                        arrayOf(n.toString(),item.toString(),batch))
                }
                for (hash in listOf(lost,key)) db.execSQL("INSERT INTO state VALUES(?,?)",
                    arrayOf("receipt-$hash",ticket(hash).toString()))
                db.execSQL("INSERT INTO state VALUES('progress',?)",arrayOf(JSONObject().put("total",123).toString()))
            }
            PoolStore(context,name).use { db ->
                assertEquals(123,db.progress().total)
                assertTrue(db.delivery().contains("รอซิงก์ 3"))
                assertTrue(db.delivery().contains("ไม่มีใบรับหรือรหัสเดิม 1 รายการ"))
                db.checked(ticket(lost),null,missingSession=true)
                assertEquals(key,db.receipts().first().getString("key"))
                db.checked(ticket(key),"queued")
                assertTrue(db.delivery().contains("รอตรวจ 1 ชุด • 2 รายการ"))
                assertTrue(db.delivery().contains("สังเกต 2"))
            }
            PoolStore(context,name).use { db ->
                assertEquals(4,db.count("received"))
                db.checked(ticket(key),"cleanup")
                assertTrue(db.delivery().contains("กำลังปิด 2 • รอซิงก์ 0"))
                assertTrue(db.delivery().contains("ไม่มีใบรับหรือรหัสเดิม 2 รายการ"))
                db.stored(ticket(key))
                db.stored(ticket(key))
                check(!db.received(key,ticket(key))) // late worker, already closed
                db.checked(ticket(key),"queued")
                assertEquals(2,db.count("received"))
                assertEquals(2,db.count("stored"))
                assertEquals(lost,db.receipts().single().getString("key"))
                assertEquals(123,db.progress().total)
                assertEquals(4,db.history().size)
                assertNull(db.nextBatch())
            }
        } finally { context.deleteDatabase(name) }
    }

    private fun verified(model:Model):PoolRelease.Verified {
        val key=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val data=model.json().toString().toByteArray()
        val manifest=JSONObject().put("game_id","pool").put("schema",1).put("kind","pool-physics-model")
            .put("version",model.version).put("min_app_version_code",52)
            .put("model",JSONObject().put("bytes",data.size).put("sha256",PoolRelease.digest(data)))
            .toString().toByteArray()
        val signature=Signature.getInstance("SHA256withECDSA").apply{initSign(key.private);update(manifest)}.sign()
        return PoolRelease.verify(model.version,manifest,signature,key.public.encoded,data,52)
    }
    @Test fun activationPersistsAndRollsBackWithoutChangingLocalRecords(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="pool-remote-update-test.db"
        context.deleteDatabase(name)
        try{
            // Exercise the same screen encoder, database, outbox and timing
            // on an isolated test database. Never schedule a real device upload.
            val captureName="wp-private-frames.db"
            context.deleteDatabase(captureName)
            try {
                PoolStore(context,captureName).use { store ->
                    var scheduled=0
                    val start=android.os.SystemClock.elapsedRealtime()
                    val tracker=PoolTracker("0.14.4",PoolCourse.baseline)
                    PoolScreenClip(context,store) { scheduled++ }.use { clip ->
                        repeat(12) { i ->
                            val f=PracticeTable.render(listOf(Ball(0,V(.4+i*.04,.5))),256)
                            val dt=if (i<10) i*80 else 12000+(i-10)*97
                            val result=tracker.feed(f,500L+dt,1000L+dt,blank=i==0 || i==10)
                            clip.append(f,500L+dt,1000L+dt,tracker.latest,tracker.audit,tracker.decision(100,result))
                        }
                        // Pause the same session and reference an already sealed
                        // frame in the next part, without changing the first two.
                        clip.close()
                        clip.mark(1,"TARGET",V(1.5,.6))
                        val frame=PracticeTable.render(listOf(Ball(0,V(.4,.5))),256)
                        val still=Detection(Bounds(32,32,544,288),PoolPhysics.pockets,
                            listOf(Reading(0,V(.4,.5),.025,.95)),Indicators(aimAngle=0.0))
                        repeat(2) { i -> clip.append(frame,14000L+i*90,15000L+i*90,still) }
                        val original=frame.rgb.clone()
                        InstrumentationRegistry.getInstrumentation().runOnMainSync {
                            val sample=FocusFrame(frame,still,PoolFocus.direction(still),12,14000)
                            val board=FocusTable(context,sample)
                            board.layout(0,0,600,400)
                            val p=requireNotNull(board.tablePoint(450f,230f))
                            assertEquals(1.5,p.x,.0001)
                            assertEquals(.6,p.y,.0001)
                            assertNull(board.tablePoint(300f,10f))
                            val output=Bitmap.createBitmap(600,400,Bitmap.Config.ARGB_8888)
                            board.draw(Canvas(output))
                            val raw=output.copy(Bitmap.Config.ARGB_8888,false)
                            board.showLines=false
                            board.draw(Canvas(output))
                            assertFalse(output.sameAs(raw))
                            assertArrayEquals(original,frame.rgb)
                            raw?.recycle()
                            output.recycle()
                        }
                    }
                    val elapsed=android.os.SystemClock.elapsedRealtime()-start
                    assertEquals(3,scheduled)
                    assertEquals(0,store.progress().total)
                    assertEquals(3,store.count("queued"))
                    val bytes=requireNotNull(store.nextBatch())
                    val event=JSONObject(bytes.decodeToString()).getJSONArray("events").getJSONObject(0)
                    assertEquals("pool_screen",event.getString("type"))
                    val data=event.getJSONObject("data")
                    val movie=PoolScreenClip.path(context,data)
                    try {
                        assertFalse(data.getBoolean("usable"))
                        assertEquals(10,data.getJSONArray("frames").length())
                        assertEquals(10,data.getJSONArray("diagnostics").length())
                        assertTrue(data.getJSONArray("frames").getJSONArray(0).isNull(1))
                        assertEquals(0L,data.getLong("session_ms"))
                        assertEquals(0L,data.getLong("first_frame"))
                        assertEquals(10,data.getJSONArray("decisions").length())
                        assertEquals("RETRY",data.getJSONArray("decisions").getJSONObject(0).getString("state"))
                        assertEquals(1,data.getJSONArray("decisions").getJSONObject(1).getJSONArray("tracks").length())
                        assertEquals("BLANK",data.getJSONArray("diagnostics").getJSONArray(0).getString(0))
                        assertEquals(720L,data.getJSONArray("frames").getJSONArray(9).getLong(0))
                        assertTrue(PoolReplay.duration(movie)>=720)
                        assertArrayEquals(bytes,store.nextBatch())
                        val report=java.io.File(context.filesDir,"qa-device").apply { mkdirs() }
                        java.io.File(report,"wp-encode.txt").writeText(
                            "First part, 10 frames, 576x320, MediaCodec + mux ${data.getLong("encode_ms")} ms, full run $elapsed ms, ${movie.length()} B")
                    } finally { movie.delete() }
                    val key=bytes.sha256()
                    check(store.received(key,JSONObject().put("key",key)))
                    val secondBatch=requireNotNull(store.nextBatch())
                    val next=JSONObject(secondBatch.decodeToString())
                        .getJSONArray("events").getJSONObject(0).getJSONObject("data")
                    val second=PoolScreenClip.path(context,next)
                    try {
                        assertEquals(data.getString("session_id"),next.getString("session_id"))
                        assertEquals(1,next.getInt("part"))
                        assertEquals(12000L,next.getLong("session_ms"))
                        assertEquals(10L,next.getLong("first_frame"))
                        val frames=next.getJSONArray("frames")
                        assertEquals(2,frames.length())
                        assertEquals(0L,frames.getJSONArray(0).getLong(0))
                        assertTrue(frames.getJSONArray(0).isNull(1))
                        assertEquals("RETRY",next.getJSONArray("decisions").getJSONObject(0).getString("state"))
                        assertEquals(97L,frames.getJSONArray(1).getLong(0))
                        assertTrue(PoolReplay.duration(second)>=97)
                    } finally { second.delete() }
                    val digest=secondBatch.sha256()
                    store.received(digest,JSONObject().put("key",digest))
                    val third=JSONObject(requireNotNull(store.nextBatch()).decodeToString())
                        .getJSONArray("events").getJSONObject(0).getJSONObject("data")
                    try {
                        assertFalse(data.has("focus_review"))
                        assertFalse(next.has("focus_review"))
                        assertEquals(12L,third.getLong("first_frame"))
                        val mark=third.getJSONObject("focus_review")
                        assertEquals(1L,mark.getLong("frame"))
                        assertEquals("TARGET",mark.getString("kind"))
                        assertEquals(.75,mark.getJSONArray("point").getDouble(0),.0001)
                    } finally { PoolScreenClip.path(context,third).delete() }
                }
            } finally { context.deleteDatabase(captureName) }
            val original=PoolCourse.baseline
            val candidate=verified(Model("1.0.1",Coefficients(2.24,.64,.82,.95,.12)))
            PoolStore(context,name).use{store->
                assertEquals(original,store.model())
                assertTrue(store.installOfficial(candidate))
                assertEquals(candidate.model,store.model())
                assertEquals("1.0.1",store.officialVersion())
                assertFalse(store.installOfficial(candidate))
                assertFalse(store.installOfficial(verified(Model("1.0.2",original.k))))
                assertEquals(0,store.progress().total)
            }
            PoolStore(context,name).use{store->
                assertEquals(candidate.model,store.model())
                assertTrue(store.rollback())
                assertEquals(original,store.model())
                assertEquals("1.0.0",store.officialVersion())
                // The signed version-to-hash binding survives explicit rollback.
                assertFalse(store.installOfficial(verified(Model("1.0.1",Coefficients(2.23,.64,.82,.95,.12)))))
                assertTrue(store.installOfficial(candidate))
            }
        } finally { context.deleteDatabase(name) }
    }
}
