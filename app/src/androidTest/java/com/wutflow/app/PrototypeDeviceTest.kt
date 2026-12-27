package com.wutflow.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.SystemClock
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicReference
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Genuine Android App/WindowManager/MediaProjection sanity check on a disposable,
 * explicitly permission-granted emulator. Does not automate any external game.
 */
@RunWith(AndroidJUnit4::class)
class PrototypeDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val evidence = File(context.filesDir, "qa-device").apply { mkdirs() }

    private fun eventually(timeout: Long = 12_000, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeout
        do {
            if (condition()) return true
            SystemClock.sleep(250)
        } while (SystemClock.elapsedRealtime() < end)
        return false
    }
    private fun findText(text: String): UiObject2 =
        device.wait(Until.findObject(By.text(text)), 8_000)
            ?: error("Missing visible UI: " + text)
    private fun click(text: String) { findText(text).click(); device.waitForIdle(1_000) }
    private fun main(debug: Boolean = true) {
        context.startActivity(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        findText("Debug")
        if (debug) {
            if (!device.hasObject(By.text("หน้าหลัก"))) click("Debug")
            assertTrue("Debug screen", device.wait(Until.hasObject(By.text("หน้าหลัก")), 8_000))
        }
    }
    private fun visibleOverlay(): Boolean =
        device.executeShellCommand("dumpsys window windows").lineSequence()
            .any { it.contains("Window{") && it.contains("WutFlow Floating") }
    private fun bubble(): UiObject2 = device.wait(
        Until.findObject(By.descContains("WutFlow เปิดแผงควบคุม")), 8_000)
        ?: error("Floating W bubble not accessible on emulator: " + device.currentPackageName + "; window=" + visibleOverlay())
    // Rotation and the launcher's insets can replace the overlay window between lookup and click.
    private fun openBubble() {
        assertTrue("Tap the current W bubble", eventually(8_000) {
            val current = device.findObject(By.descContains("WutFlow เปิดแผงควบคุม")) ?: return@eventually false
            try {
                current.click()
                true
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                false
            }
        })
    }

    private fun shot(name: String): File = File(evidence, "$name.png").also {
        assertTrue("Screenshot $name", device.takeScreenshot(it))
    }
    private fun consent() {
        // Android 14+ default-display configuration may show a selection
        // dropdown. Use only actual OS UI confirmation in this test.
        shot("consent-dialog")
        device.dumpWindowHierarchy(File(evidence, "consent-window.xml"))
        // API 35's observed OS dialog labels the positive button "Start".
        // Match SystemUI exact package to never click the overlay's own Start.
        for (label in listOf("Start", "Start now", "Start recording", "Share", "Start sharing", "Share screen")) {
            val button = device.wait(Until.findObject(By.pkg("com.android.systemui").text(label)), 2_000)
            if (button != null && button.isEnabled) { button.click(); return }
        }
        error("MediaProjection confirmation not found")
    }
    private fun meanDifference(a: Bitmap, b: Bitmap, r: Rect): Double {
        require(a.width == b.width && a.height == b.height)
        var error = 0L; var count = 0L
        val left = r.left.coerceIn(0, a.width - 1)
        val top = r.top.coerceIn(0, a.height - 1)
        val right = r.right.coerceIn(left + 1, a.width)
        val bottom = r.bottom.coerceIn(top + 1, a.height)
        for (y in top until bottom step 4) for (x in left until right step 4) {
            val p = a.getPixel(x, y); val q = b.getPixel(x, y)
            error += abs((p shr 16 and 255) - (q shr 16 and 255))
            error += abs((p shr 8 and 255) - (q shr 8 and 255))
            error += abs((p and 255) - (q and 255))
            count += 3
        }
        return error.toDouble() / count.coerceAtLeast(1)
    }
    @Test fun generalProfiles() {
        try {
            device.setOrientationNatural()
            main(debug = false)
            assertFalse(device.hasObject(By.text("เก็บเกี่ยวอัตโนมัติ")))
            findText("เปิด W และเข้าเกม")
            click("เปิด W และเข้าเกม")
            assertTrue(eventually { visibleOverlay() })
            device.setOrientationLeft()
            assertTrue(eventually { device.displayWidth > device.displayHeight })
            device.pressHome()
            device.waitForIdle(1_000)
            openBubble()
            findText("วางผังฟาร์ม")
            assertFalse(device.hasObject(By.text("เก็บเกี่ยวอัตโนมัติ")))
            assertFalse(device.hasObject(By.text("Flow Studio")))
            findText("ครอบป้าย")
            findText("จัดการ AI • MobileNetV3")
            shot("00-general-window")
            click("ครอบป้าย")
            findText("ใช้กรอบป้ายนี้")
            assertTrue(device.wait(Until.hasObject(By.descStartsWith("Board corner ")),6000))
            shot("00-board")
            click("ใช้กรอบป้ายนี้")
            findText("ล็อกผังกับเกม")
            click("ปิดกรอบ")
            click("โปรไฟล์เดิม • พิกัดจอ")
            findText("เก็บเกี่ยวอัตโนมัติ")
            device.wait(Until.findObject(By.descStartsWith("เลือกโปรไฟล์ • ")), 5_000)!!.click()
            click("ข้าวสาลี • กลางจอ")
            click("เก็บต่อเนื่อง")
            click("เก็บเกี่ยวอัตโนมัติ")
            findText("เปิดการช่วยเหลือพิเศษให้ WutFlow ก่อน")
            assertFalse(ScreenCaptureService.active)
            assertFalse(HarvestAccess.foreground())
            click("WutFlow • ลากย้าย / แตะย่อ")
            openBubble()
            findText("ข้าวสาลี • กลางจอ   ▾")
            assertFalse(findText("เก็บต่อเนื่อง").isChecked)
            click("ปิด W")
            assertTrue(eventually { !visibleOverlay() })
            device.setOrientationNatural()
            main(debug = false)
            click("จัดการ AI • MobileNetV3")
            findText("พร้อมใช้ออฟไลน์ • มีโมเดลใน APK")
            findText("ดาวน์โหลดโมเดลซ้ำจาก Google")
            shot("00-vision")
            device.pressBack()
            scrollTo("คลังข้อมูลเกม")
            click("คลังข้อมูลเกม")
            findText("ตรวจเวอร์ชันจาก GitHub")
            findText("กดตรวจเวอร์ชันเพื่อรับรายการครั้งแรก")
            shot("00-offline-catalog")
            device.pressBack()
            scrollTo("คลังภาพอ้างอิงฟาร์ม")
            click("คลังภาพอ้างอิงฟาร์ม")
            findText("+ เพิ่มจุดอ้างอิงในเกม")
            shot("00-private-library")
        } finally { cleanup() }
    }

    // Real overlay and hit testing on the test app, with a synthetic camera pose. No game required.
    /** Exercise Canvas clipping, PNG decoding and SQLite together in a disposable private map. */
    private fun verifyAnchorStorage() {
        val view = LivePlotViewport(1280,720,0,0,1280,720)
        val farm = FarmPlan(requireNotNull(FieldGrid.begin(WheatGrid.tile,view)),16.0/9)
        val pose = FarmPose(.08,-.03)
        val frame = HarvestFrame(640,360,IntArray(640*360) { 0xff498d26.toInt() })
        val reading = FarmReading(pose,null,null,true,30,false)
        val database = "test-${java.util.UUID.randomUUID()}.db"
        try {
            for (cells in listOf(setOf(FarmCell(0,0)),setOf(FarmCell(-2,-2),FarmCell(-1,-2),FarmCell(-2,-1)))) {
                val (cell,item) = requireNotNull(FarmObject.group(cells,Place.COW_PEN))
                val plan = requireNotNull(farm.put(cell,item))
                val trainer = FarmLearning()
                val sample = (1..5).firstNotNullOf { trainer.observe(frame,reading,plan,cell,1280,720) }
                assertEquals(5,sample.pictures.size)
                assertFalse("Flat grass must not become a landmark",sample.anchor.usable)
                val id = sample.anchor.key
                FarmStore(context,database).use { db ->
                    db.save(requireNotNull(plan.put(cell,item.copy(anchor=sample.anchor))),sample)
                    db.log(mapOf(id to Drift(1L,14.0,10.0,1.1)))
                }
                FarmStore(context,database).use { db ->
                    val loaded = requireNotNull(db.load())
                    val examples = db.memory(loaded)
                    assertEquals("MobileNet vector persisted in SQLite",1,examples.size)
                    val packed = VectorMemory.pack(examples)
                    assertFalse(String(packed).contains(id))
                    val imported = VectorMemory.read(packed.inputStream())
                    assertEquals(Place.COW_PEN,imported.single().label.kind)
                    assertEquals(cells,loaded.places.getValue(cell).cells(cell).toSet())
                    assertEquals(id,loaded.places[cell]?.anchor?.key)
                    assertEquals(14.0,db.history(id).single().dx,.001)
                    val folder = File(db.directory(id),"1")
                    val meta = org.json.JSONObject(File(folder,"anchor.json").readText())
                    assertEquals(cells.size,meta.getJSONObject("worldGrid").getJSONArray("cells").length())
                    fun read(name: String) = requireNotNull(BitmapFactory.decodeFile(File(folder,name).absolutePath))
                    val original = read("original.png")
                    val grid = read("grid_overlay.png")
                    assertEquals(original.width,grid.width)
                    assertFalse(grid.sameAs(original))
                    assertEquals(original.height,read("edges.png").height)
                    val subject = read("object.png")
                    assertTrue(subject.height > original.height)
                    assertTrue(read("context.png").height >= subject.height)
                    assertTrue(read("context.png").width > original.width)
                    assertEquals(0,original.getPixel(0,0))
                    val polygon = sample.pictures.first().geometry.polygons.first()
                    val crop = sample.pictures.first().geometry.crop
                    assertEquals(frame.rgb[0],original.getPixel(polygon.corners.sumOf { it.x }/4-crop.x,
                        polygon.corners.sumOf { it.y }/4-crop.y))
                    val archive = java.io.ByteArrayOutputStream()
                    FarmModels.export(db,archive)
                    java.util.zip.ZipInputStream(archive.toByteArray().inputStream()).use { input ->
                        val paths = generateSequence { input.nextEntry?.name }.toList()
                        assertEquals(5,paths.count { it.startsWith("images/COW_PEN/") })
                        assertEquals("examples.csv",paths.last())
                        assertEquals(6,paths.size)
                    }
                    val full = java.io.ByteArrayOutputStream()
                    FarmModels.exportReferences(db,full)
                    java.util.zip.ZipInputStream(full.toByteArray().inputStream()).use { input ->
                        val files = generateSequence { input.nextEntry?.name }.toList()
                        assertEquals(5,files.count { it.endsWith("/anchor.json") })
                        assertEquals(5,files.count { it.endsWith("/grid_overlay.png") })
                        assertEquals(5,files.count { it.endsWith("/object.png") })
                    }
                    db.save(farm)
                    assertFalse(db.directory(id).exists())
                    assertTrue(db.history(id).isEmpty())
                }
            }
        } finally {
            context.deleteDatabase(database)
            File(context.filesDir,"$database-anchors").deleteRecursively()
        }
    }

    /** Synthetic mean of the three RGB channels. Only the test APK contains this 512-byte graph. */
    private fun verifyOfflineClassifier() {
        MobileVision.open(context).use { engine ->
            val crop = CropRegion(0,0,96,96)
            fun vector(dx: Int,vertical: Boolean) = engine.encode(HarvestFrame(96,96,IntArray(96*96) {
                val p = if (vertical) it%96 else it/96
                if ((p+dx)%24<12) 0xffddaa33.toInt() else 0xff1f7031.toInt()
            }),crop)
            val a = vector(0,true)
            val b = vector(1,true)
            val c = vector(0,false)
            assertEquals(1024,a.size)
            assertEquals(1.0,VectorMemory.cosine(a,a),1e-5)
            val one = MemorySample(Identity.local(Place.BARN),a)
            val other = MemorySample(Identity.local(Place.TREE),c)
            val imported = VectorMemory.read(VectorMemory.pack(listOf(one,other)).inputStream())
            assertEquals(Place.BARN,VectorMemory.nearest(imported) { b }.first().identity.kind)
        }
        val root = File(context.cacheDir,"model-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            val labels = listOf(Place.BARN,Place.TREE,Place.WATER).map { Identity.local(it).json() }
            val metadata = Identity("ai.rgb","ทดสอบ","Test","ai",Place.OTHER).json().put("version",1)
                .put("labels",org.json.JSONArray(labels)).toString().toByteArray()
            val graph = instrumentation.context.assets.open("mean_rgb.tflite").use { it.readBytes() }
            val content = mapOf("object.json" to metadata,"mean_rgb.tflite" to graph)
            val files = content.map { (name,data) ->
                val hash = java.security.MessageDigest.getInstance("SHA-256").digest(data)
                    .joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
                org.json.JSONObject().put("path","models/$name").put("bytes",data.size).put("sha256",hash)
                    .put("role",if (name.endsWith(".json")) "definition" else "classifier")
            }
            val pack = GamePack.parse(org.json.JSONObject(String(metadata)).put("files",org.json.JSONArray(files))
                .put("bytes",metadata.size+graph.size))
            val store = VisionPacks(root) { url,_,receive ->
                receive(content.getValue(url.substringAfterLast('/')).inputStream(),false)
            }
            store.install(pack)
            LiteClassifier(root).use { classifier ->
                fun read(rgb: Int,ms: Long) = classifier.predict(HarvestFrame(64,48,IntArray(64*48) { rgb }),
                    CropRegion(4,4,36,32),ms)?.identity?.kind
                assertEquals(Place.BARN,read(0xff0000,1000))
                assertNull(read(0x00ff00,1001))
                assertEquals(Place.TREE,read(0x00ff00,1500))
                assertNull(read(0x999999,2000))
            }
            store.remove(pack)
        } finally { root.deleteRecursively() }
    }

    private fun verifyFarmOverlay() {
        val display = requireNotNull(context.getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.getDisplay(android.view.Display.DEFAULT_DISPLAY))
        val base = context.createDisplayContext(display)
        val ui = if (android.os.Build.VERSION.SDK_INT >= 30)
            base.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null) else base
        val manager = requireNotNull(ui.getSystemService(WindowManager::class.java))
        val w = device.displayWidth
        val h = device.displayHeight
        val view = LivePlotViewport(w,h,0,0,w,h)
        val farm = FarmPlan(requireNotNull(FieldGrid.begin(WheatGrid.tile,view)),w.toDouble()/h)
            .mark(FarmCell(1,-3),Place.HOUSE)!!
        val pose = FarmPose(.08,-.12)
        val hit = AtomicReference<FarmCell?>()
        lateinit var layer: FarmOverlay
        instrumentation.runOnMainSync {
            layer = FarmOverlay(ui, manager, view, true) { hit.set(it) }
            layer.update(farm,FarmReading(pose,null,null,true,24,false),emptySet(),emptySet())
            layer.show(false)
        }
        try {
            assertTrue(eventually { layer.isAttachedToWindow && layer.width > 0 })
            fun passThrough() = (layer.layoutParams as WindowManager.LayoutParams).flags and
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0
            assertTrue(passThrough())
            // Being attached does not mean SurfaceFlinger has presented this translucent frame.
            // Look for the green-blue field outline in the actual composited display.
            val screen = view.pixel(pose.project(farm.field.at(0.0,0.0)))
            assertTrue("Visible grid in Android screenshot",eventually {
                val image = BitmapFactory.decodeFile(shot("02a-locked-grid").path)
                try {
                    var outline = 0
                    for (y in maxOf(0,screen.y-h/3) until minOf(image.height,screen.y+h/3) step 2)
                        for (x in maxOf(0,screen.x-w/4) until minOf(image.width,screen.x+w/4) step 2) {
                            val rgb = image.getPixel(x,y)
                            val red = rgb shr 16 and 255
                            val green = rgb shr 8 and 255
                            val blue = rgb and 255
                            if (green-red > 76 && blue-red > 55 && green > 135) outline++
                        }
                    outline > 80
                } finally { image.recycle() }
            })
            instrumentation.runOnMainSync { layer.show(true) }
            instrumentation.waitForIdleSync()
            assertFalse(passThrough())
            val center = view.pixel(pose.project(farm.field.at(0.0,0.0)))
            device.click(center.x,center.y)
            assertTrue("Cell ID survives camera shift",eventually { hit.get() == FarmCell(0,0) })
            instrumentation.runOnMainSync { layer.show(false) }
            assertTrue(passThrough())
        } finally { instrumentation.runOnMainSync { layer.hide() } }
    }

    @Test fun overlayPortraitLandscape() {
        try {
            device.setOrientationNatural()
            main(debug = false)
            findText("เปิด W และเข้าเกม")
            shot("00-general-home")
            click("เปิด W และเข้าเกม")
            assertTrue("General W visible", eventually { visibleOverlay() })
            openBubble()
            findText("ครอบป้าย")
            findText("จัดการ AI • MobileNetV3")
            shot("00-general-panel")
            click("WutFlow • ลากย้าย / แตะย่อ")
            click("Debug")
            assertTrue("Changing modes closes W", eventually { !visibleOverlay() })
            click("เปิดหน้าต่างลอย")
            assertTrue("Real overlay window", eventually { visibleOverlay() })
            assertTrue(device.displayHeight > device.displayWidth)
            shot("01-floating-portrait")
            val first = bubble().visibleBounds
            device.swipe(first.centerX(), first.centerY(),
                (device.displayWidth * .33).toInt(), (device.displayHeight * .42).toInt(), 25)
            assertTrue("Bubble moved", eventually { abs(bubble().visibleBounds.centerX() - first.centerX()) > 30 })
            device.setOrientationLeft()
            assertTrue("Rotated landscape", eventually { device.displayWidth > device.displayHeight && visibleOverlay() })
            shot("02-floating-landscape")
            device.setOrientationNatural()
            assertTrue("Returned to portrait", eventually { device.displayHeight > device.displayWidth && visibleOverlay() })
            // Underlying app remains touchable outside the floating window.
            click("โปรไฟล์")
            assertTrue(device.wait(Until.hasObject(By.text("Hay Day")), 5_000))
            click("หน้าหลัก")
            click("หยุดหน้าต่างลอย")
            assertTrue("Overlay actually closed", eventually { !visibleOverlay() })
            click("เปิดหน้าต่างลอย")
            assertTrue(eventually { visibleOverlay() })
            device.setOrientationLeft()
            assertTrue(eventually { device.displayWidth > device.displayHeight })
            device.waitForIdle(1_000)
            verifyFarmOverlay()
            verifyAnchorStorage()
            verifyOfflineClassifier()
            openBubble()
            click("กรอบแปลงใหญ่")
            assertTrue(eventually { device.executeShellCommand("dumpsys window windows").contains("WutFlow Plot Outline") })
            shot("02b-field")
            openBubble()
            findText("เก็บจริง 1 รอบ")
            click("ล็อกผังกับเกม")
            assertTrue(eventually { device.hasObject(By.textContains("เปิดการช่วยเหลือพิเศษให้ WutFlow ก่อน")) })
            assertFalse(ScreenCaptureService.active)
            click("ตรวจปลูก • ข้าวสาลี")
            assertTrue(eventually { device.hasObject(By.textContains("เปิดการช่วยเหลือพิเศษให้ WutFlow ก่อน")) })
            assertFalse(ScreenCaptureService.active)
            click("ตรวจภาพสด")
            consent()
            assertTrue("Read-only result",eventually(20_000) { device.hasObject(By.textContains("ไม่ได้แตะ")) })
            assertTrue(device.hasObject(By.textContains("ดินว่าง")))
            assertFalse(ScreenCaptureService.active)
            shot("02c-field-result")
        } finally { cleanup() }
    }

    @Test fun captureWithoutOverlay() {
        try {
            device.setOrientationNatural()
            device.pressHome()
            assertTrue("Disposable emulator launcher visible", eventually { device.currentPackageName != context.packageName })
            device.waitForIdle(1_000)
            device.waitForIdle(1_000)
            val reference = shot("03-launcher-reference")
            main()
            click("เปิดหน้าต่างลอย")
            assertTrue(eventually { visibleOverlay() })
            device.pressHome()
            assertTrue("Disposable emulator launcher visible", eventually { device.currentPackageName != context.packageName })
            device.waitForIdle(1_000)
            openBubble()
            val capture = findText("แคปปกติ • ซ่อน W")
            val header = findText("WutFlow • ลากย้าย / แตะย่อ")
            val headerRect = Rect(header.visibleBounds)
            val overlaid = shot("04-overlay-on-target")
            val store = CaptureStore(context)
            val before = store.captureFiles().size
            capture.click()
            consent()
            assertTrue("One saved screen capture", eventually(18_000) {
                store.captureFiles().size == before + 1
            })
            assertTrue("Overlay restored", eventually { visibleOverlay() })
            assertTrue("Capture returns to external launcher, not WutFlow main", eventually {
                device.currentPackageName != context.packageName
            })
            val saved = store.lastCapture() ?: error("Missing persisted capture")
            val copy = File(evidence, "05-captured-target.png")
            saved.copyTo(copy, overwrite=true)
            val back = BitmapFactory.decodeFile(reference.path)
            val over = BitmapFactory.decodeFile(overlaid.path)
            val cap = BitmapFactory.decodeFile(copy.path)
            try {
                assertNotNull(back); assertNotNull(over); assertNotNull(cap)
                val targetDifference = meanDifference(back, cap, headerRect)
                val overlayDifference = meanDifference(over, cap, headerRect)
                File(evidence, "capture-difference.txt").writeText(
                    "Target reference vs capture MAE: $targetDifference\nOverlay visible vs capture MAE: $overlayDifference\n")
                assertTrue("Capture must resemble underlying target not overlay ($targetDifference vs $overlayDifference)",
                    targetDifference < overlayDifference && overlayDifference >= 8)
            } finally { back.recycle(); over.recycle(); cap.recycle() }
            // Projection must remain alive after the first frame. Request a
            // second frame from the same actual overlay UI without consent.
            assertTrue("Persistent projection consent remains active", ScreenCaptureService.active)
            if(!device.hasObject(By.text("แคปปกติ • ซ่อน W"))) openBubble()
            click("แคปปกติ • ซ่อน W")
            assertTrue("Second capture uses the same permission", eventually(18_000) {
                store.captureFiles().size == before + 2
            })
            assertTrue("Projection still active after second frame", ScreenCaptureService.active)
            assertTrue("System gallery publication", eventually {
                val uri=android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                context.contentResolver.query(uri,arrayOf(android.provider.MediaStore.Images.Media.DISPLAY_NAME),
                    android.provider.MediaStore.Images.Media.RELATIVE_PATH+" LIKE ?",arrayOf("%WutFlow%"),null)
                    ?.use { it.count>=2 } ?: false
            })
            ScreenCaptureService.stopSession(context)
            assertTrue("Explicit stop releases session", eventually { !ScreenCaptureService.active })
            FloatingOverlayService.stop(context)
            context.startActivity(Intent(context,CaptureStudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue(device.wait(Until.hasObject(By.text("Screen Capture Studio")), 8_000))
            shot("06-capture-studio")
        } finally { cleanup() }
    }

    @Test fun flowStudioOpens() {
        try {
            device.setOrientationNatural()
            main()
            // Flow Studio is below the capture card. Scroll just until visible.
            repeat(4) {
                if (device.hasObject(By.text("เปิด Flow Studio"))) return@repeat
                device.swipe(device.displayWidth / 2, (device.displayHeight * .8).toInt(),
                    device.displayWidth / 2, (device.displayHeight * .3).toInt(), 20)
            }
            click("เปิด Flow Studio")
            // The launcher has the same title. Wait for controls unique to the editor.
            findText("ตัวแก้ไขลำดับ • ในเครื่องเท่านั้น")
            findText("คลังโปรไฟล์")
            device.waitForIdle(1_000)
            shot("07-flow-studio")
        } finally { cleanup() }
    }

    @Test fun hayDayFeatureMenu() {
        try {
            device.setOrientationNatural()
            main()
            assertFalse(device.hasObject(By.text("จำลอง")))
            scrollTo("ตั้งค่า Hay Day")
            click("ตั้งค่า Hay Day")
            click("วิเคราะห์ภาพ Hay Day ที่บันทึกไว้")
            findText("อ่านภาพเท่านั้น • ไม่ควบคุมเกม")
            assertFalse(device.hasObject(By.textContains("ฟาร์มจำลอง")))
            scrollTo("วิเคราะห์ 6 แปลง")
            click("วิเคราะห์ 6 แปลง")
            assertTrue("No image stays unknown", eventually {
                device.hasObject(By.text("ไม่มีภาพที่เลือก"))
            })
            shot("08-hayday-first-feature")
        } finally { cleanup() }
    }

    private fun scrollTo(label: String) {
        repeat(6) {
            if(device.hasObject(By.text(label))) return
            device.swipe(device.displayWidth / 2, (device.displayHeight * .81).toInt(),
                device.displayWidth / 2, (device.displayHeight * .27).toInt(), 18)
        }
        assertTrue("Missing " + label, device.hasObject(By.text(label)))
    }

    @Test fun plotDebugCapture() {
        try {
            device.setOrientationNatural()
            val target = listOf("com.google.android.calculator", "com.android.calculator2",
                "com.google.android.deskclock", "com.android.deskclock", "com.android.chrome")
                .firstOrNull { context.packageManager.getLaunchIntentForPackage(it) != null }
                ?: error("No launchable emulator fixture app")
            // Disposable emulator test preference only; normal users select their app in W.
            context.getSharedPreferences("floating_overlay", android.content.Context.MODE_PRIVATE)
                .edit().putString("target",target).putString("target_label","Emulator fixture").commit()
            main()
            click("เปิดหน้าต่างลอย")
            assertTrue(eventually { visibleOverlay() })
            openBubble()
            click("Debug • กรอบแปลงเดียว")
            assertTrue("Live calibration outline attached", eventually {
                device.executeShellCommand("dumpsys window windows").contains("WutFlow Plot Outline")
            })
            assertTrue("External fixture app visible", eventually { device.currentPackageName != context.packageName })
            shot("09-debug-live-outline")
            openBubble()
            click("แคป Debug • ติด W/กรอบ")
            consent()
            val store=CaptureStore(context)
            assertTrue("Real debug capture stored", eventually(20_000) {
                store.captureFiles(includeDebug=true).any { it.name.endsWith("-debug.png") }
            })
            val file = store.captureFiles(includeDebug=true).first { it.name.endsWith("-debug.png") }
            assertFalse("Debug PNG excluded from analysis gallery", store.captureFiles().contains(file))
            file.copyTo(File(evidence,"10-debug-captured.png"),overwrite=true)
            assertTrue("Overlay restored after debug", eventually { visibleOverlay() })
        } finally { cleanup() }
    }

    private fun cleanup() {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
            context.stopService(Intent(context, ScreenCaptureService::class.java))
            device.setOrientationNatural()
            device.unfreezeRotation()
    }
}
