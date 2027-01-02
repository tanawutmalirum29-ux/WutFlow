package com.wutflow.app

import com.wutflow.app.pool.*
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.SystemClock
import android.view.WindowManager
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
    private val bundledAiVersion by lazy { VisionReleases(context).original }
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val evidence = File(context.filesDir, "qa-device").apply { mkdirs() }

    private fun eventually(timeout: Long = 12_000, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeout
        do {
            // Window redraw can invalidate the accessibility node between
            // lookup and reading its enabled state. Repeat the same condition,
            // without accepting a stale result or suppressing other failures.
            try {
                if (condition()) return true
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            }
            SystemClock.sleep(250)
        } while (SystemClock.elapsedRealtime() < end)
        return false
    }
    // Older Android versions append the localized on/off state to Switch text.
    private fun textSelector(text: String) = if (android.os.Build.VERSION.SDK_INT<30 &&
        text in setOf("เก็บเกี่ยวอัตโนมัติ","ปลูกอัตโนมัติ","หน้าต่างประสิทธิภาพ"))
        By.clazz("android.widget.Switch").textStartsWith(text) else By.text(text)
    private fun findText(text: String): UiObject2 {
        return device.wait(Until.findObject(textSelector(text)), 20_000) ?: run {
            device.dumpWindowHierarchy(File(evidence, "missing-ui.xml"))
            error("Missing visible UI: " + text)
        }
    }
    private fun currentTab(label: String): UiObject2? {
        // Window child replacement leaves UiAutomation's cached overlay tree
        // stale on API 34+. Read the current tree, not a previous panel snapshot.
        if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        return device.findObject(By.desc(label).clazz("android.widget.ImageButton"))
    }
    private fun missingTab(label: String): Nothing {
        shot("missing-icon-tab")
        device.dumpWindowHierarchy(File(evidence, "missing-icon-tab.xml"))
        error("Missing/could not click icon tab: $label")
    }
    private fun findTab(label: String): UiObject2 {
        var current: UiObject2? = null
        if (!eventually(20_000) {
            current = currentTab(label)
            current != null
        }) missingTab(label)
        return requireNotNull(current)
    }
    private fun clickTab(label: String) {
        if (!eventually(20_000) {
            val tab = currentTab(label) ?: return@eventually false
            try {
                tab.click()
                true
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                false
            }
        }) missingTab(label)
        device.waitForIdle(1_000)
    }
    private fun performanceWindow():Boolean = device.executeShellCommand("dumpsys window windows")
        .lineSequence().any{it.contains("Window{") && it.contains("WutFlow Performance")}
    private fun performanceHandle():UiObject2 = requireNotNull(device.wait(
        Until.findObject(By.desc("หน้าต่างประสิทธิภาพ ลากเพื่อย้าย")),12_000))
    private fun click(text: String) {
        // An editor redraw can invalidate the accessibility node after lookup.
        // Retry only a stale/missing node for the exact same visible control.
        // The caller must still assert the resulting state after the click.
        val selector = textSelector(text)
        if (!eventually(20_000) {
            if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            try {
                val current = device.findObject(selector) ?: return@eventually false
                current.click()
                true
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                false
            }
        }) {
            shot("missing-click")
            device.dumpWindowHierarchy(File(evidence, "missing-click.xml"))
            error("Missing/could not click visible UI: $text")
        }
        device.waitForIdle(1_000)
    }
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
    private fun panelHandle(): UiObject2 = requireNotNull(device.wait(
        Until.findObject(By.descEndsWith(" • ลากย้าย / แตะย่อ")), 8_000))

    // Check the actual WindowManager identity, not just how many buttons are visible.
    private fun controlWindow(): String {
        val windows = device.executeShellCommand("dumpsys window windows")
        val ids = Regex("""Window\{(\S+) [^}\n]*WutFlow Floating\}""")
            .findAll(windows).map { it.groupValues[1] }.toSet()
        assertEquals("Exactly one floating control window", 1, ids.size)
        return ids.single()
    }

    private fun bubble(): UiObject2 = device.wait(
        Until.findObject(By.descContains("WutFlow เปิดแผงควบคุม")), 8_000)
        ?: error("Floating W bubble not accessible on emulator: " + device.currentPackageName + "; window=" + visibleOverlay())
    // Rotation, the IME and layout changes can move the W bubble between lookup
    // and click. An injected click is not proof that the panel actually opened.
    private fun openBubble() {
        val header = By.descEndsWith(" • ลากย้าย / แตะย่อ")
        val collapsed = By.descContains("WutFlow เปิดแผงควบคุม")
        assertTrue("Open the current W bubble and see the panel", eventually(25_000) {
            if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            if (device.hasObject(header) && !device.hasObject(collapsed)) return@eventually true
            val current = device.findObject(collapsed) ?: return@eventually false
            try {
                current.click()
                device.wait(Until.hasObject(header), 2_000) &&
                    device.wait(Until.gone(collapsed), 2_000)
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
    private fun verifyUpdateHandoff() {
        // Exercise FileProvider with disposable fixture bytes. Never launch the installer in CI.
        val root = File(context.cacheDir,"apk-updates")
        val pending = File(root,"pending").apply { mkdirs() }
        val part = File(pending,"provider-fixture.apk").apply { writeText("fixture") }
        assertTrue(runCatching { AppUpdates.installerFor(context,part) }.isFailure)
        val file = AppUpdates.retainVerified(root,part,"a".repeat(64))
        try {
            val intent = AppUpdates.installerFor(context,file)
            val uri = requireNotNull(intent.data)
            assertEquals(Intent.ACTION_VIEW,intent.action)
            assertEquals("content",uri.scheme)
            assertEquals(context.packageName+".apkupdate",uri.authority)
            assertEquals("application/vnd.android.package-archive",intent.type)
            assertEquals(0,intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals("fixture",context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() })
            assertTrue("Debug builds cannot install unverified data",runCatching {
                AppUpdates.installIntent(context,AppUpdates.Downloaded(AppUpdate("10.0.0",999),file,"a".repeat(64)))
            }.isFailure)
        } finally { file.delete() }
    }

    /** Exercise the production annotation window on our own activity. No game
     * package, accessibility grant, MediaProjection, or game gesture is involved. */
    private fun verifyWheatGuide() {
        val dw=device.displayWidth;val dh=device.displayHeight
        val target=VisibleWheatField(List(12){i->
            OverlayPoint(307+(i%4-i/4)*28,116+(i%4+i/4)*14)
        },4,3,56,28)
        val bed=WheatObservation(target,List(12){if(it%4<2)WheatTile.SHOOT else WheatTile.RIPE})
        val reading=WheatSearch.Reading(WheatMapNavigator.Step.WaitForCrop,WheatSearch.Status.NOT_READY,
            beds=listOf(bed),selected=bed,anchors=3)
        val baseline=BitmapFactory.decodeFile(shot("00-general-landscape").path)
        lateinit var overlay:ScreenScanOverlay
        val area=Rect(dw/3,dh/4,dw*2/3,dh*3/4)
        fun changed(name:String):Double{
            val bitmap=BitmapFactory.decodeFile(shot(name).path)
            return try { meanDifference(baseline,bitmap,area) } finally { bitmap.recycle() }
        }
        try {
            instrumentation.runOnMainSync {
                val display=context.getSystemService(android.hardware.display.DisplayManager::class.java)!!
                    .getDisplay(android.view.Display.DEFAULT_DISPLAY)!!
                val ui=if(android.os.Build.VERSION.SDK_INT>=30)context.createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null) else context
                overlay=ScreenScanOverlay(ui,ui.getSystemService(WindowManager::class.java)!!,true)
                overlay.showWheat(WheatGuide("แปลง 1  ·  #4  ·  พบแปลง • รอช่องพร้อม",reading),640,360,dw,dh)
            }
            try {
                // isShown() can already be true before SurfaceFlinger composites
                // the first frame. Wait for the actual pixels in the bed area.
                var shown=0.0
                assertTrue("The bed and tile markers must reach the display",eventually {
                    shown=changed("00-wheat-mixed")
                    shown>1.0
                })
                instrumentation.runOnMainSync {
                    val params=overlay.layoutParams as WindowManager.LayoutParams
                    assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE!=0)
                    assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE!=0)
                    assertTrue(overlay.beforeWheatCapture())
                }
                assertTrue("No visible markers during capture",eventually { changed("00-wheat-clean")<shown*.5 })
                val pending=reading.copy(status=WheatSearch.Status.UNREADABLE,beds=emptyList(),selected=null,
                    projected=bed.box.copy(hint=ScanHint.LAYOUT))
                instrumentation.runOnMainSync {
                    overlay.showWheat(WheatGuide("แปลง 1  ·  #4  ·  กำลังตรวจขอบแปลง",pending),640,360,dw,dh)
                }
                assertTrue(eventually { changed("00-wheat-projection")>.5 })
                instrumentation.runOnMainSync { assertTrue(overlay.beforeWheatCapture()) }
                assertTrue(eventually { changed("00-wheat-cleared")<.3 })
                instrumentation.runOnMainSync {
                    overlay.showWheat(WheatGuide("แปลง 2  ·  #5  ·  ลากไปหาแปลง",path=listOf(
                        OverlayPoint(255,210),OverlayPoint(381,142))),640,360,dw,dh)
                }
                assertTrue(eventually { changed("00-wheat-arrow")>.5 })
            } finally { instrumentation.runOnMainSync { overlay.hide() } }
            assertFalse(overlay.isAttachedToWindow)
        } finally { baseline.recycle() }
    }

    private fun wpMemory(whenMeasured: String) {
        val info=android.app.ActivityManager.MemoryInfo()
        requireNotNull(context.getSystemService(android.app.ActivityManager::class.java)).getMemoryInfo(info)
        val heap=Runtime.getRuntime().maxMemory()/1048576
        val screen="${device.displayWidth}x${device.displayHeight}"
        File(evidence,"wp-memory.txt").appendText(
            "$whenMeasured • Android ${android.os.Build.VERSION.SDK_INT} • $screen • guest ${info.totalMem/1048576} MiB • max heap $heap MiB • app PSS ${android.os.Debug.getPss()} KiB\n")
    }
    private fun wpBubble()=requireNotNull(
        device.wait(Until.findObject(By.descContains("WP เปิดแผงควบคุม")),12_000))

    private fun wpReveal(label:String) {
        val selector=By.text(label)
        for (direction in listOf(androidx.test.uiautomator.Direction.DOWN,androidx.test.uiautomator.Direction.UP)) {
            repeat(6) {
                if(android.os.Build.VERSION.SDK_INT>=34)instrumentation.uiAutomation.clearCache()
                val item=device.findObject(selector)
                if(item!=null && !item.visibleBounds.isEmpty) return
                // The launcher and expanded WP panel can both be visible
                // and belong to this same package. Scroll the panel below its
                // header, not the full-screen launcher behind it.
                val header=device.findObject(By.descEndsWith("ลากย้าย / แตะย่อ"))?.visibleBounds
                val candidates=device.findObjects(By.pkg(context.packageName).clazz("android.widget.ScrollView").scrollable(true))
                val scroll=if(header==null)candidates.firstOrNull() else candidates.filter {
                    val r=it.visibleBounds
                    !r.isEmpty && r.top>=header.bottom-8 && r.left<=header.left+8 && r.right>=header.right-8
                }.minByOrNull { it.visibleBounds.width().toLong()*it.visibleBounds.height() }
                scroll?.scroll(direction,.65f)
                device.waitForIdle(1_000)
            }
        }
    }
    private fun wpClick(label:String) { wpReveal(label);click(label) }
    private fun wpFind(label:String):UiObject2 { wpReveal(label);return findText(label) }

    private fun wpOpenHome() {
        wpBubble().click()
        // On API 35 the overlay header can be published before the newly
        // mounted ScrollView children. Refresh the accessibility cache and
        // wait for the actual record button, not merely a visible header.
        if (!eventually(20_000) {
            if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            device.hasObject(By.text("เปิดเส้นทำนาย"))
        }) {
            shot("wp-home-missing-before-teardown")
            device.dumpWindowHierarchy(File(evidence,"wp-home-missing.xml"))
            error("WP home record button was not visible")
        }
    }

    private fun hayDayReferences(): List<java.lang.ref.WeakReference<*>> {
        val active=requireNotNull(VisionBrain.state)
        return listOf(active,active.release,active.release.engine,active.release.screenPool)
            .map { java.lang.ref.WeakReference(it) }
    }

    @Test fun poolObservation() {
        // Production smoke verifies the actual Android capture lifecycle
        // without manufacturing any table images or accuracy claims.
        try {
            main(debug=false)
            device.setOrientationLeft()
            assertTrue(eventually { device.displayWidth>device.displayHeight })
            instrumentation.startActivitySync(Intent(context,MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
            click("8 Ball Pool • WP")
            click("เปิดหน้าต่าง WP")
            wpOpenHome()
            // No accessibility grant in this test. The power controls work
            // without granting permission or implicitly starting projection.
            val record=wpFind("อัดหน้าจอเมื่อเริ่มฟังก์ชัน")
            val manual=wpFind("เปิดเส้นทำนาย")
            assertTrue("Recorder precedes Start",record.visibleBounds.top < manual.visibleBounds.top)
            assertTrue(wpFind("เปิดตาราง 32×16").isEnabled)
            findText("เปิดสิทธิ์ W")
            assertFalse(device.hasObject(By.text("▶ อัตโนมัติ")))
            assertTrue(wpFind("แรงไม่เกิน").isSelected)
            wpFind("75%")
            wpClick("ใช้แรงตามนี้")
            assertTrue(wpFind("ใช้แรงตามนี้").isSelected)
            assertEquals(1,device.findObjects(By.clazz("android.widget.SeekBar")).size)
            assertNull(FloatingOverlayService.poolObserver())
            assertFalse(ScreenCaptureService.active)
            shot("wp-auto-start")
            wpClick("ตั้งค่าออโต้")
            wpFind("เล่นปกติ • เน้นลงหลุมและวางขาว")
            assertFalse(device.hasObject(By.text("เล่นสลับทดลอง")))
            wpClick("‹ เมนู WP")
            assertTrue(wpFind("ใช้แรงตามนี้").isSelected)
            wpClick("แรงไม่เกิน")
            wpClick("เพิ่มเติม")
            assertFalse(device.hasObject(By.text("คิวส่ง • Cloudflare")))
            assertFalse(device.hasObject(By.text("ยืนยันส่งชุดนี้")))
            wpClick("‹ เมนู WP")
            wpFind("อัดหน้าจอเมื่อเริ่มฟังก์ชัน").let { if(it.isChecked) it.click() }
            panelHandle().click()
            val recordButton=requireNotNull(device.wait(Until.findObject(By.desc("เริ่มอัดคลิป WP")),10_000))
            val idleShot=By.descStartsWith("W ยิงหนึ่งครั้ง")
            val idleW=requireNotNull(device.wait(Until.findObject(idleShot),5000))
            val idleWp=wpBubble().visibleBounds
            assertTrue("Recorder floats with idle WP",recordButton.visibleBounds.left>=idleWp.right-1)
            val idle75=requireNotNull(device.wait(Until.findObject(By.desc("แรงแทง 75 เปอร์เซ็นต์")),5000))
            assertTrue("Power floats next to idle W",idle75.visibleBounds.left>=idleW.visibleBounds.right-1)
            idle75.click()
            assertTrue(idle75.isSelected)
            assertFalse("Power setting does not implicitly record",ScreenCaptureService.active)
            idleW.click()
            consent()
            assertTrue("Android projection starts without recording",eventually { ScreenCaptureService.active })
            val owner=java.lang.ref.WeakReference(requireNotNull(FloatingOverlayService.poolObserver()))
            assertFalse(owner.get()?.share ?: true)
            requireNotNull(device.wait(Until.findObject(By.desc("เริ่มอัดคลิป WP")),5000)).click()
            assertTrue("Starts recording on the same consent and observer",eventually {
                owner.get()?.share==true && ScreenCaptureService.active && FloatingOverlayService.poolObserver()===owner.get()
            })
            val wpPrefs=context.getSharedPreferences("pool-settings",android.content.Context.MODE_PRIVATE)
            assertFalse(wpPrefs.getBoolean("live-route",false))
            assertFalse(wpPrefs.getBoolean("live-grid",false))
            wpBubble().click()
            wpClick("เปิดตาราง 32×16")
            assertTrue(eventually { wpPrefs.getBoolean("live-grid",false) && !wpPrefs.getBoolean("live-route",false) &&
                owner.get()?.share==true && ScreenCaptureService.active && FloatingOverlayService.poolObserver()===owner.get() })
            wpBubble().click()
            wpClick("เปิดเส้นทำนาย")
            assertTrue(eventually { wpPrefs.getBoolean("live-route",false) && wpPrefs.getBoolean("live-grid",false) && ScreenCaptureService.active &&
                FloatingOverlayService.poolObserver()===owner.get() })
            wpBubble().click()
            wpClick("ปิดเส้นทำนาย")
            assertTrue(eventually { !wpPrefs.getBoolean("live-route",true) && wpPrefs.getBoolean("live-grid",false) &&
                ScreenCaptureService.active && FloatingOverlayService.poolObserver()===owner.get() })
            wpBubble().click()
            wpClick("ปิดตาราง 32×16")
            assertTrue(eventually { !wpPrefs.getBoolean("live-grid",true) && owner.get()?.share==true &&
                ScreenCaptureService.active && FloatingOverlayService.poolObserver()===owner.get() })
            // No pool table on the real app page; never manufacture one.
            assertTrue("Non-table screen cannot produce a trusted detection",eventually(8_000) {
                owner.get()?.observationStatus?.startsWith("หลักฐานไม่พอ")==true
            })
            PoolStore(context).use { db ->
                assertEquals(0,db.count("local"))
                assertNull(db.nextBatch())
                assertEquals(0,db.progress().total)
            }
            val shotSelector=By.descStartsWith("W ยิงหนึ่งครั้ง")
            val w=requireNotNull(device.wait(Until.findObject(shotSelector),10_000))
            val start=w.visibleCenter
            val bar=wpBubble().visibleBounds
            val recorderSelector=By.desc("หยุดอัดคลิป WP")
            val recordBefore=requireNotNull(device.wait(Until.findObject(recorderSelector),5000)).visibleBounds
            val powerBefore=requireNotNull(device.wait(Until.findObject(By.desc("แรงแทง 75 เปอร์เซ็นต์")),5000)).visibleBounds
            assertFalse("W must be separate from status",Rect.intersects(bar,w.visibleBounds))
            assertTrue(recordBefore.left>=bar.right-1)
            assertTrue(device.swipe(start.x,start.y,start.x,device.displayHeight/2,24))
            assertTrue("W moves independently",eventually {
                val y=device.findObject(shotSelector)?.visibleCenter?.y ?: return@eventually false
                y>start.y+device.displayHeight/5 && wpBubble().visibleBounds==bar &&
                    device.findObject(recorderSelector)?.visibleBounds==recordBefore &&
                    (device.findObject(By.desc("แรงแทง 75 เปอร์เซ็นต์"))?.visibleBounds?.top ?: 0)>powerBefore.top+device.displayHeight/5
            })
            assertTrue(ScreenCaptureService.active)
            assertFalse(FloatingOverlayService.poolPaused())
            shot("wp-drag-w")
            val aimSelector=By.desc("WP เลือกลูกและหลุมเอง")
            val automaticSelector=By.desc("WP เลือกลูก หาหลุมให้อัตโนมัติ")
            assertNotNull("Automatic pocket selection button present",device.wait(Until.findObject(automaticSelector),5000))
            val cross=requireNotNull(device.wait(Until.findObject(aimSelector),5000)).visibleBounds
            assertTrue(bar.contains(cross) && cross.centerX()>bar.centerX())
            val fixedW=device.findObject(shotSelector).visibleBounds
            val travel=device.displayWidth/8
            assertTrue(device.swipe(bar.centerX(),bar.centerY(),bar.centerX()-travel,bar.centerY(),24))
            assertTrue("Crosshair follows the strip while W stays put",eventually {
                val moved=wpBubble().visibleBounds
                val button=device.findObject(aimSelector)?.visibleBounds ?: return@eventually false
                moved.contains(button) && moved.left<bar.left-travel/2 &&
                    abs((bar.right-cross.right)-(moved.right-button.right))<=1 &&
                    device.findObject(shotSelector)?.visibleBounds==fixedW
            })
            // No power permission or game on this device. The tap must
            // fail closed while keeping the original recording alive.
            assertTrue(eventually { !FloatingOverlayService.poolPaused() })
            device.findObject(aimSelector).click()
            assertTrue(eventually {
                owner.get()?.assist?.state==PoolAssistAim.State.FAILED &&
                    device.hasObject(shotSelector) && ScreenCaptureService.active &&
                    FloatingOverlayService.poolObserver()===owner.get()
            })
            shot("wp-assist-strip")
            for (pct in listOf(25,100,75,50)) {
                val preset=By.desc("แรงแทง $pct เปอร์เซ็นต์")
                val control=requireNotNull(device.wait(Until.findObject(preset),5000))
                val shotBounds=requireNotNull(device.findObject(shotSelector)).visibleBounds
                assertTrue("Power preset attached beside W",control.visibleBounds.left>=shotBounds.right-1 &&
                    abs(control.visibleBounds.centerY()-shotBounds.centerY())<shotBounds.height())
                control.click()
                assertTrue("Quick preset retains capture and changes next shot only",eventually {
                    val current=FloatingOverlayService.poolObserver()
                    current!=null && current===owner.get() && current.practice.target==pct &&
                        !current.practice.available() && ScreenCaptureService.active &&
                        device.findObject(preset)?.isSelected==true
                })
            }
            shot("wp-quick-power")
            wpBubble().click()
            assertTrue(device.wait(Until.gone(shotSelector),5000))
            wpClick("75%")
            assertTrue(device.wait(Until.hasObject(shotSelector),5000))
            assertTrue(eventually {
                val current=FloatingOverlayService.poolObserver()
                current!=null && current===owner.get() && current.practice.target==75 &&
                    !current.practice.available()
            })
            wpBubble().click()
            wpClick("ปรับแรง 75%")
            wpClick("+1")
            wpClick("ใช้แรงนี้แล้วกลับเกม")
            assertTrue(eventually { FloatingOverlayService.poolObserver()===owner.get() &&
                owner.get()?.practice?.target==76 && ScreenCaptureService.active })
            // The owner/target is updated on the worker before the resumed
            // overlay is attached on the main/UI thread. Await the actual
            // visible W then preserve the same position assertion.
            val resumedShot=requireNotNull(device.wait(Until.findObject(shotSelector),5000))
            assertTrue("Moving W cannot open settings or touch a game",
                resumedShot.visibleCenter.y>start.y+device.displayHeight/5)
            requireNotNull(device.wait(Until.findObject(By.desc("หยุดอัดคลิป WP")),5000)).click()
            assertTrue(device.wait(Until.gone(By.desc("หยุดอัดคลิป WP")),5000))
            assertTrue("Stopping recording leaves observation and W projection alive",eventually {
                ScreenCaptureService.active && FloatingOverlayService.poolObserver()===owner.get() && owner.get()?.share==false
            })
            assertNull(VisionBrain.state)
            assertTrue("Same WF send offer after verified recording",eventually(20_000) {
                if(android.os.Build.VERSION.SDK_INT>=34)instrumentation.uiAutomation.clearCache()
                device.hasObject(By.text("บันทึกวิดีโอสำเร็จแล้ว")) &&
                    device.hasObject(By.text("ส่งคลิปนี้")) && device.hasObject(By.text("ไม่ส่ง"))
            })
            val uri=requireNotNull(GameRecording.last(context))
            assertEquals(context.packageName+".recordings",uri.authority)
            assertNotNull(RecordedClip.inspect(context,uri))
            shot("wp-shared-video-offer")
            click("ไม่ส่ง")
            PoolStore(context).use { assertEquals(0,it.count("queued"));assertNull(it.nextBatch()) }
            // Close the send offer while keeping the original projection;
            // deliberately stop the manual observer only now.
            assertTrue(ScreenCaptureService.active)
            if(device.hasObject(By.descContains("WP เปิดแผงควบคุม")))wpBubble().click()
            wpClick("หยุด")
            assertTrue("Explicit stop ends projection",eventually { !ScreenCaptureService.active })
            assertTrue("WP observation session released",eventually {
                Runtime.getRuntime().gc();owner.get()==null
            })
        } finally {
            instrumentation.runOnMainSync { FloatingOverlayService.stop(context) }
            device.unfreezeRotation()
        }
    }

    /** Optional synthetic table replay, not selected by release CI. */
    @Test fun poolSyntheticObservation() {
        org.junit.Assume.assumeTrue("Synthetic image replay is opt-in",
            InstrumentationRegistry.getArguments().getString("syntheticImages")=="true")
        try {
            // Pixel Launcher is portrait-only on a freshly cleared guest.
            main(debug=false)
            device.setOrientationLeft()
            assertTrue(eventually { device.displayWidth>device.displayHeight })
            val activity=instrumentation.startActivitySync(Intent(context,MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
            click("8 Ball Pool • WP")
            click("เปิดหน้าต่าง WP")
            wpOpenHome()
            wpClick("เพิ่มเติม")
            assertFalse(device.hasObject(By.text("คิวส่ง • Cloudflare")))
            assertFalse(device.hasObject(By.text("ยืนยันส่งชุดนี้")))
            wpClick("‹ เมนู WP")
            wpFind("อัดหน้าจอเมื่อเริ่มฟังก์ชัน").let { if(it.isChecked) it.click() }
            panelHandle().click()
            val recordButton=requireNotNull(device.wait(Until.findObject(By.desc("เริ่มอัดคลิป WP")),10_000))
            recordButton.click()
            consent()
            assertTrue(eventually { ScreenCaptureService.active })
            lateinit var image: android.widget.ImageView
            instrumentation.runOnMainSync { image=android.widget.ImageView(activity) }
            // Exercise the real projection/overlay pipeline against known positions.
            // Only the test Activity's content changes. No external game is opened.
            fun display(x:Double) {
                val frame=PracticeTable.render(listOf(Ball(0,V(x,.4)),Ball(8,V(1.4,.61))))
                val bitmap=Bitmap.createBitmap(frame.rgb,frame.w,frame.h,Bitmap.Config.ARGB_8888)
                instrumentation.runOnMainSync { image.setImageBitmap(bitmap) }
            }
            instrumentation.runOnMainSync {
                image.setBackgroundColor(0xff50535c.toInt())
                activity.setContentView(image)
            }
            display(.53)
            wpBubble()
            val observation=java.lang.ref.WeakReference(requireNotNull(FloatingOverlayService.poolObserver()))
            // Do not move a fixture ball until the real projection pipeline
            // has confirmed a stationary start. A fixed sleep is racy under
            // emulator CPU load.
            assertTrue("WP confirms a still table",eventually(12_000) {
                observation.get()?.observationStatus?.startsWith("หยุดนิ่ง")==true
            })
            wpMemory("WP observation")
            shot("wp-observe-before")
            assertTrue("Status must leave all six pockets visible",
                device.wait(Until.hasObject(By.textContains("หลุม 6/6")),8000))
            display(.74)
            assertTrue("WP sees the moving ball",eventually(8_000) {
                observation.get()?.observationStatus?.startsWith("กำลังติดตาม")==true
            })
            display(.97)
            PoolStore(context).use { db ->
                assertTrue("Motion did not reach SQLite",eventually(15_000) { db.count("local")>0 })
                assertNull(db.nextBatch())
                assertEquals(0,db.progress().total)
                val record=db.readableDatabase.rawQuery("SELECT payload FROM records ORDER BY seq DESC LIMIT 1",null).use {
                    assertTrue(it.moveToFirst());org.json.JSONObject(it.getString(0))
                }
                assertFalse("Live observation cannot train without review",record.getBoolean("usable"))
                val end=record.getJSONObject("actual_results").getJSONArray("balls")
                val cue=(0 until end.length()).map{end.getJSONArray(it)}.single{it.getInt(0)==0}
                assertEquals(.97/2,cue.getDouble(1),.05)
                val failed=record.getString("failed_cases")
                if(failed=="uncertain") {
                    val data=record.getJSONArray("trajectories")
                    val times=(0 until data.length()).map{data.getJSONArray(it).getInt(0)}.distinct().sorted()
                    assertTrue("A slow capture must document the real gap",times.zipWithNext().any{(a,b)->b-a>500})
                    assertTrue(db.history().first().endsWith("ข้อมูลไม่ครบ"))
                } else {
                    assertEquals("none",failed)
                    assertTrue(db.history().first().endsWith("หยุดแล้ว"))
                }
            }
            val owner=observation
            assertNotNull(owner.get())
            wpBubble().click()
            shot("wp-observe-after")
            wpClick("เพิ่มเติม")
            wpClick("ตรวจจับล่าสุด")
            assertTrue(device.wait(Until.hasObject(By.textContains("บนโต๊ะ 2 ลูก")),5000))
            shot("wp-latest-diagram")
            wpClick("‹ เมนู WP")
            wpClick("หยุด")
            assertTrue(eventually { !ScreenCaptureService.active })
            assertNull(VisionBrain.state)
            assertTrue("WP observation session retained",eventually {
                Runtime.getRuntime().gc()
                owner.get()==null
            })
            wpMemory("WP observation stopped")
        } finally {
            instrumentation.runOnMainSync { FloatingOverlayService.stop(context) }
            device.unfreezeRotation()
        }
    }

    @Test fun poolSwitchAndRecovery() {
        try {
            device.setOrientationNatural()
            main(debug=false)
            assertTrue(eventually(30_000) { VisionBrain.state!=null })
            wpMemory("Hay Day loaded")
            val old=hayDayReferences()
            click("8 Ball Pool • WP")
            findText("เปิดหน้าต่าง WP")
            scrollTo("ตรวจสอบอัปเดต WP")
            assertTrue(findText("ตรวจสอบอัปเดต WP").isEnabled)
            // Return to the main start button after inspecting the separate WP update card.
            repeat(3) {
                if (!device.hasObject(By.text("เปิดหน้าต่าง WP"))) {
                    device.swipe(device.displayWidth/2,(device.displayHeight*.27).toInt(),
                        device.displayWidth/2,(device.displayHeight*.81).toInt(),18)
                }
            }
            assertNull(VisionBrain.state)
            assertTrue("A Hay Day runtime is retained",eventually {
                // A test-only reachability probe, never called in the app.
                Runtime.getRuntime().gc()
                old.all { it.get()==null }
            })
            wpMemory("Hay Day released")
            click("เปิดหน้าต่าง WP")
            wpOpenHome()
            wpFind("เพิ่มเติม")
            assertFalse(device.hasObject(By.text("สนามจำลอง")))
            assertFalse(device.hasObject(By.text("วิเคราะห์ฟิสิกส์")))
            shot("wp-record-home")
            wpClick("เพิ่มเติม")
            wpClick("แรงเล็งเอง 50%")
            wpClick("75%")
            wpFind("แรงเป้าหมาย 75%")
            wpClick("+1")
            wpFind("แรงเป้าหมาย 76%")
            assertNull(FloatingOverlayService.poolObserver())
            assertFalse(ScreenCaptureService.active)
            shot("wp-power")
            wpClick("ใช้แรงนี้")
            wpClick("เพิ่มเติม")
            wpFind("แรงเล็งเอง 76%")
            assertFalse(device.hasObject(By.text("สนามจำลอง")))
            wpClick("ฟิสิกส์")
            wpFind("‹ เมนู WP")
            shot("wp-physics")
            wpClick("‹ เมนู WP")
            panelHandle().click()
            assertFalse(ScreenCaptureService.active)
            click("Hay Day • WF")
            assertTrue(eventually(30_000) { VisionBrain.state!=null && !FloatingOverlayService.isRunning() })
            findText("เปิด W และเข้าเกม")
            click("8 Ball Pool • WP")
            findText("เปิดหน้าต่าง WP")
            assertNull(VisionBrain.state)
            val bytes=com.wutflow.app.pool.PoolStore(context).use { db ->
                // Legacy storage compatibility only: a deterministic host
                // physics record, never a training screen or game action.
                if(db.progress().total==0) db.experiment(false)
                val count=db.progress().total
                assertTrue(count>0)
                assertEquals(count,db.count("local"))
                assertNull(db.nextBatch())
                db.confirm(db.lastId())
                requireNotNull(db.nextBatch())
            }
            val replay=File(context.cacheDir,"wp-qa.mp4")
            try {
                val duration=com.wutflow.app.pool.PoolReplay.prepare(replay,bytes.decodeToString())
                assertTrue(duration>0)
                assertEquals(duration,com.wutflow.app.pool.PoolReplay.prepare(replay,bytes.decodeToString()))
            } finally { replay.delete() }
            com.wutflow.app.pool.PoolStore(context).use { db ->
                assertArrayEquals(bytes,db.nextBatch())
                db.experiment(false)
                assertArrayEquals(bytes,db.nextBatch())
                val receipt=org.json.JSONObject().put("key",bytes.sha256()).put("at",System.currentTimeMillis())
                    .put("encode_ms",1).put("send_ms",2)
                db.received(bytes.sha256(),receipt)
                assertEquals(1,db.receipts().size)
                assertTrue(db.count("received")>0)
                db.stored(db.receipts().single())
                assertEquals(0,db.count("received"))
                assertTrue(db.count("stored")>0)
                assertTrue(db.receipts().isEmpty())
                assertEquals(1,db.count("local"))
                assertNull(db.nextBatch())
                val baseline=db.model()
                val good=Model("1.2.0",Coefficients(2.24,.64,.82,.95,.12))
                assertTrue(db.install(good))
                assertFalse(db.install(baseline))
                // The live formula channel is independent of the signed
                // model revision. Opening WP above can install the current
                // global pack from GitHub, so model() intentionally overlays
                // it (and local values) on the newly activated raw model.
                // Installation must change the model version, but must not
                // discard the already-active formula or its coefficients.
                val expected=if(baseline.formulaVersion==null) good
                    else baseline.copy(version=good.version)
                assertEquals(expected,db.model())
                assertTrue(db.rollback())
                assertEquals(baseline,db.model())
                assertFalse(db.rollback())
            }
            shot("wp-home")
        } finally {
            instrumentation.runOnMainSync { FloatingOverlayService.stop(context) }
            device.unfreezeRotation()
        }
    }

    private fun openSingleBedDiagnostic() {
        // Plan list deliberately retains its scroll offset after returning from
        // status/editor. The diagnostic is above the plan rows; navigate there
        // like a user rather than resetting the saved scroll in production.
        repeat(5) {
            if (!device.hasObject(By.text("ทดสอบแปลงเดี่ยว"))) {
                device.findObject(By.pkg(context.packageName).clazz("android.widget.ScrollView").scrollable(true))
                    ?.scroll(androidx.test.uiautomator.Direction.UP,.85f)
            }
        }
        click("ทดสอบแปลงเดี่ยว")
    }

    @Test fun generalProfiles() {
        try {
            verifyUpdateHandoff()
            device.setOrientationNatural()
            main(debug = false)
            shot("00-start")
            findText("เปิด W และเข้าเกม")
            scrollTo("อัปเดตแอป WutFlow")
            click("อัปเดตแอป WutFlow")
            findText("รุ่นที่ติดตั้ง " + BuildConfig.VERSION_NAME)
            scrollTo("ตรวจอัปเดตแอป")
            assertTrue(findText("ตรวจอัปเดตแอป").isEnabled)
            shot("00-app-update")
            device.pressBack()
            main(debug = false)
            assertFalse(device.hasObject(By.text("เก็บเกี่ยวอัตโนมัติ")))
            device.setOrientationLeft()
            assertTrue(eventually { device.displayWidth > device.displayHeight })
            device.waitForIdle(2_500)
            findText("เปิด W และเข้าเกม")
            verifyWheatGuide()
            click("เปิด W และเข้าเกม")
            assertTrue(eventually { visibleOverlay() })
            // Pixel launchers may force portrait even after UiDevice locks rotation.
            // Keep the actual overlay on a landscape-capable, non-game fixture instead.
            // This exercises the production landscape guard rather than bypassing it.
            val fixture = listOf("com.google.android.calculator", "com.android.calculator2",
                "com.android.chrome").mapNotNull {
                context.packageManager.getLaunchIntentForPackage(it)
            }.firstOrNull()
            if (fixture != null) {
                context.startActivity(fixture.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                assertTrue("External fixture visible", eventually { device.currentPackageName == fixture.component?.packageName })
            }
            device.setOrientationLeft()
            assertTrue("Use a landscape foreground", eventually {
                device.displayWidth > device.displayHeight
            })
            assertFalse(HarvestAccess.foreground())
            device.waitForIdle(2_500)
            openBubble()
            findTab("สแกน")
            val firstWindow = controlWindow()
            val handleBounds = panelHandle().visibleBounds
            clickTab("อัปเดต AI")
            findText("AI ที่ใช้อยู่ $bundledAiVersion")
            assertTrue(findText("ตรวจอัปเดต AI").isEnabled)
            shot("00-floating-ai-update")
            assertEquals(firstWindow, controlWindow())
            assertEquals(handleBounds, panelHandle().visibleBounds)
            clickTab("สแกน")
            findText("สแกนทั้งจอ • อ่านภาพ")
            assertFalse(device.hasObject(By.text("ตรวจอัปเดต AI")))
            assertEquals(firstWindow, controlWindow())
            assertTrue("Still landscape before scanning", device.displayWidth > device.displayHeight)
            assertFalse(device.hasObject(By.text("Flow Studio")))
            assertFalse(device.hasObject(By.text("ครอบป้าย")))
            shot("00-general-window")
            assertNoGrid()
            click("สแกนทั้งจอ • อ่านภาพ")
            findText("เปิดการช่วยเหลือพิเศษให้ WutFlow ก่อน")
            assertFalse(ScreenCaptureService.active)
            assertEquals(firstWindow, controlWindow())
            clickTab("ฟังก์ชันหลักเกม")
            assertFalse(device.hasObject(By.text("โปรไฟล์")))
            assertFalse(device.hasObject(By.text("เก็บเกี่ยวอัตโนมัติ")))
            assertFalse(device.hasObject(By.text("เก็บต่อเนื่อง")))
            findText("การปลูก")
            assertFalse(requireNotNull(device.wait(Until.findObject(By.desc("เปิดฟังก์ชันการปลูก")), 5000)).isChecked)
            assertTrue(eventually { device.findObject(By.text("เริ่มทำงานเกม"))?.isEnabled == false })
            val sellToggle=By.desc("เปิดฟังก์ชันขายของ")
            requireNotNull(device.wait(Until.findObject(sellToggle),5000)).click()
            assertTrue(requireNotNull(device.wait(Until.findObject(sellToggle.checked(true)),5000)).isChecked)
            assertTrue(eventually { device.findObject(By.text("เริ่มทำงานเกม"))?.isEnabled == true })
            assertNull(FloatingOverlayService.harvestRequest());assertFalse(ScreenCaptureService.active)
            click("เริ่มทำงานเกม")
            findText("เปิดการช่วยเหลือพิเศษให้ WutFlow ก่อน")
            assertNull(FloatingOverlayService.harvestRequest());assertFalse(ScreenCaptureService.active)
            requireNotNull(device.wait(Until.findObject(sellToggle),5000)).click()
            assertTrue(eventually { device.findObject(By.text("เริ่มทำงานเกม"))?.isEnabled == false })
            requireNotNull(device.wait(Until.findObject(By.desc("เปิดฟังก์ชันการปลูก")),5000)).click()
            assertTrue(eventually { device.findObject(By.text("เริ่มทำงานเกม"))?.isEnabled == true })
            assertNull(FloatingOverlayService.harvestRequest());assertFalse(ScreenCaptureService.active)
            requireNotNull(device.wait(Until.findObject(By.desc("เปิดฟังก์ชันการปลูก")),5000)).click()
            assertTrue(eventually { device.findObject(By.text("เริ่มทำงานเกม"))?.isEnabled == false })
            val recordingToggle=findText("อัดหน้าจอเมื่อเริ่มฟังก์ชัน")
            assertFalse(recordingToggle.isChecked)
            recordingToggle.click()
            assertTrue(findText("อัดหน้าจอเมื่อเริ่มฟังก์ชัน").isChecked)
            findText("อัดหน้าจอเมื่อเริ่มฟังก์ชัน").click()
            shot("00-record-optional")
            shot("00-planting-home")
            click("การปลูก")
            fun plotSwitch() = requireNotNull(device.wait(Until.findObject(By.desc("เปิดใช้งาน แปลง 1")), 5000))
            findText("แปลง 1")
            assertFalse(plotSwitch().isChecked)
            assertFalse(device.hasObject(By.textContains("ข้าวสาลี")))
            assertFalse(device.hasObject(By.textContains("12 ช่อง")))
            shot("00-planting-plots")
            plotSwitch().click()
            assertTrue("The saved switch was re-rendered on",
                device.wait(Until.hasObject(By.desc("เปิดใช้งาน แปลง 1").checked(true)), 8000))
            device.waitForIdle(1000)
            click("แปลง 1")
            findText("ยังไม่มีพืช • AI จะข้ามแปลงนี้")
            assertFalse(device.hasObject(By.text("เปิดใช้งาน · 12 ช่อง")))
            click("+ ข้าวโพด  5 นาที")
            click("ความสำคัญ  ปกติ  ›")
            findText("ความสำคัญ  สูง  ›")
            shot("00-planting-rotation")
            click("บันทึก")
            // Scroll to the lower plots, then edit two adjacent rows. Their
            // switches and the viewport must stay put after disk commits.
            val list=requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.ScrollView")
                .hasDescendant(By.desc("เปิดใช้งาน แปลง 1"))),8_000))
            fun lowerSwitch(n:Int)=By.desc("เปิดใช้งาน แปลง $n")
            repeat(5) {
                if(!device.hasObject(lowerSwitch(8))) list.scroll(androidx.test.uiautomator.Direction.DOWN,.85f)
            }
            val seven=requireNotNull(device.wait(Until.findObject(lowerSwitch(7)),8_000))
            val eight=requireNotNull(device.wait(Until.findObject(lowerSwitch(8)),8_000))
            val beforeY=seven.visibleBounds.centerY()
            fun change(n:Int,checked:Boolean) {
                requireNotNull(device.findObject(lowerSwitch(n))).click()
                assertTrue("One plot saved without remounting the list",eventually(8_000) {
                    device.findObject(lowerSwitch(n))?.let{it.isEnabled&&it.isChecked==checked}==true
                })
            }
            val old7=seven.isChecked; val old8=eight.isChecked
            change(7,!old7)
            assertTrue("Plot 8 is still visible",device.hasObject(lowerSwitch(8)))
            change(8,!old8)
            assertTrue(kotlin.math.abs(requireNotNull(device.findObject(lowerSwitch(7))).visibleBounds.centerY()-beforeY)<=5)
            click("แปลง 7")
            click("‹ แปลง 7")
            val restored=requireNotNull(device.wait(Until.findObject(lowerSwitch(7)),8_000))
            assertTrue("Returning to the plot list retains the viewport",kotlin.math.abs(restored.visibleBounds.centerY()-beforeY)<=5)
            change(7,old7);change(8,old8)
            val restoredList=requireNotNull(device.findObject(By.clazz("android.widget.ScrollView")
                .hasDescendant(lowerSwitch(7))))
            repeat(5) {
                if(!device.hasObject(By.text("ดูสถานะ"))) restoredList.scroll(androidx.test.uiautomator.Direction.UP,.85f)
            }
            click("ดูสถานะ")
            findText("ตั้งค่าแปลง")
            shot("00-planting-status")
            click("‹ การปลูก")
            assertFalse(ScreenCaptureService.active)
            click("การปลูก")
            openSingleBedDiagnostic()
            click("ข้าวสาลี")
            val beforeReap=findText("เก็บเกี่ยวอัตโนมัติ").isChecked
            val beforeSow=findText("ปลูกอัตโนมัติ").isChecked
            if(!beforeReap)click("เก็บเกี่ยวอัตโนมัติ")
            if(!beforeSow)click("ปลูกอัตโนมัติ")
            val currentPlot=device.wait(Until.findObject(By.textStartsWith("เลือกแปลง • ")),8_000)
                ?:error("Missing map plot selector")
            currentPlot.click()
            click("แปลง 1")
            findText("เลือกแปลง • แปลง 1")
            assertTrue(findText("เริ่ม").isEnabled)
            click("เริ่ม")
            findText("เปิดการช่วยเหลือพิเศษให้ WutFlow ก่อน")
            assertFalse("Cannot act outside Hay Day",ScreenCaptureService.active)
            assertEquals(firstWindow,controlWindow())
            assertFalse(device.hasObject(By.text("เก็บต่อเนื่อง")))
            shot("00-game-functions")
            click("เก็บเกี่ยวอัตโนมัติ")
            click("ปลูกอัตโนมัติ")
            assertFalse(findText("เริ่ม").isEnabled)
            click("เก็บเกี่ยวอัตโนมัติ");click("ปลูกอัตโนมัติ")
            panelHandle().click();openBubble()
            click("การปลูก")
            openSingleBedDiagnostic();click("ข้าวสาลี")
            assertTrue(findText("เก็บเกี่ยวอัตโนมัติ").isChecked)
            assertTrue(findText("ปลูกอัตโนมัติ").isChecked)
            findText("เลือกแปลง • แปลง 1")
            if(!beforeReap)click("เก็บเกี่ยวอัตโนมัติ")
            if(!beforeSow)click("ปลูกอัตโนมัติ")
            // Remove our main task while the overlay is on another app.
            val manager = context.getSystemService(android.app.ActivityManager::class.java)
            val task = manager.appTasks.first { it.taskInfo?.baseIntent?.component?.className == MainActivity::class.java.name }
            task.finishAndRemoveTask()
            assertTrue("Removing WutFlow stops W", eventually { !visibleOverlay() && !FloatingOverlayService.isRunning() })
            device.setOrientationNatural()
            main(debug = false)
            click("เปิด W และเข้าเกม")
            assertTrue(eventually { visibleOverlay() })
            openBubble()
            findText("1 แปลง · 1 ชนิดพืช  •  ปิด AI")
            assertFalse(requireNotNull(device.wait(Until.findObject(By.desc("เปิดฟังก์ชันการปลูก")), 5000)).isChecked)
            assertNull(FloatingOverlayService.harvestRequest())
            assertFalse(ScreenCaptureService.active)
            shot("00-planting-restored")
            click("การปลูก")
            assertTrue(plotSwitch().isChecked)
            click("แปลง 1")
            findText("1   ข้าวโพด")
            findText("ความสำคัญ  สูง  ›")
            click("ปิด W")
            assertTrue(eventually { !visibleOverlay() })
            main(debug = false)
            click("ความจำ AI")
            findText("พร้อมใช้ออฟไลน์")
            assertTrue(device.hasObject(By.textContains("MobileNetV3 Small Vision")))
            shot("00-vision-offline")
            device.pressBack()
            scrollTo("คลังข้อมูลเกม")
            click("คลังข้อมูลเกม")
            findText("ตรวจเวอร์ชันจาก GitHub")
            findText("กดตรวจเวอร์ชันเพื่อรับรายการครั้งแรก")
            shot("00-offline-catalog")
            device.pressBack()
            scrollTo("ผลสแกน")
            click("ผลสแกน")
            findText("ผังฟาร์มมาตรฐาน")
            shot("00-scan-history")
        } finally { cleanup() }
    }

    // Real overlay and hit testing on the test app, with a synthetic camera pose. No game required.
    @Test fun migrationAndDraft() {
        val name = "upgrade-"+java.util.UUID.randomUUID()+".db"
        val draft = "staged-$name"
        val farm = FarmPlan(FieldGrid(WheatGrid.tile),16.0/9,BoardFrame(.5,.4,.13,.25))
        val tile = FarmCell(0,0)
        val barn = FarmCell(-2,-1)
        val empty = Scene(640,360,emptyList())
        val anchor = VisualAnchor(FarmPose(),empty,empty,emptySet())
        val path = File(context.filesDir,"$name-anchors/"+anchor.key+"/1/object.png")
        val snapshot=SurveySnapshot(setOf(tile),mapOf(tile to CropRecord(WheatVisualState.EMPTY,130L,92)),
            mapOf(anchor.key to ObjectVisit(151L,94,true)))
        try {
            path.parentFile!!.mkdirs()
            path.writeBytes(byteArrayOf(1,2,3))
            context.openOrCreateDatabase(name,0,null).use { db ->
                VisionStore.create(db)
                db.execSQL("CREATE TABLE farm (id INTEGER PRIMARY KEY, geometry TEXT NOT NULL)")
                db.execSQL("CREATE TABLE objects (x INTEGER, y INTEGER, kind TEXT, width INTEGER, height INTEGER, shape TEXT,features BLOB,anchor_id TEXT, identity TEXT,PRIMARY KEY(x,y))")
                db.execSQL("CREATE TABLE drift (id INTEGER PRIMARY KEY,anchor_id TEXT,time INTEGER,dx REAL,dy REAL,zoom REAL)")
                val old=org.json.JSONObject(farm.encode()).apply { remove("mapId") }
                db.execSQL("INSERT INTO farm VALUES(1,?)",arrayOf(old.toString()))
                db.execSQL("INSERT INTO objects VALUES(-2,-1,'BARN',1,1,'[]',?,?,NULL)",arrayOf<Any>(anchor.encode(),anchor.key))
                db.execSQL("INSERT INTO ai_samples VALUES(1,'BARN',?,?,'x','x','x','','{}',?,NULL,NULL,NULL,1,1,1)",
                    arrayOf(anchor.key,anchor.key,path.absolutePath))
                db.execSQL("INSERT INTO ai_vectors VALUES(1,'model','1','sha','v',1,X'01020304')")
                db.version=4
            }
            FarmStore(context,name).use { db ->
                val loaded=requireNotNull(db.load())
                assertEquals(5,db.readableDatabase.version)
                assertEquals(anchor.key,loaded.places.getValue(barn).uid)
                assertTrue(db.saveSurvey(loaded,snapshot))
                assertFalse(db.saveSurvey(farm,SurveySnapshot()))
            }
            FarmStore(context,draft).use { db -> db.save(farm.copy(board=null)) }
            FarmStore(context,name).use { db ->
                val loaded=requireNotNull(db.load())
                assertEquals(snapshot,loaded.survey)
                val item=loaded.places.getValue(barn)
                val moved=loaded.put(barn,null)!!.put(FarmCell(3,4),item.copy(rotation=2))!!
                db.save(moved)
                FarmStore(context,draft).use { staged ->
                    assertTrue(runCatching { db.publish(farm.copy(board=null),staged) }.isFailure)
                }
            }
            FarmStore(context,name).use { db ->
                val recovered=requireNotNull(db.load())
                val moved=recovered.places.getValue(FarmCell(3,4))
                assertEquals(anchor.key,moved.uid)
                assertEquals(2,moved.rotation)
                assertTrue(path.readBytes().contentEquals(byteArrayOf(1,2,3)))
                db.readableDatabase.rawQuery("SELECT hex(embedding_vector) FROM ai_vectors WHERE sample_id=1",null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("01020304",it.getString(0))
                }
                FarmStore(context,draft).use { staged ->
                    staged.save(farm)
                    db.publish(farm,staged)
                    assertTrue(staged.load()==null)
                    assertEquals(farm.mapId,db.load()?.mapId)
                    assertFalse(db.saveSurvey(recovered,snapshot))
                    // A new map may have two references before the user labels a single cell.
                    val flow = FarmSetup(LivePlotViewport(1280,720,0,0,1280,720))
                    repeat(4) { assertTrue(flow.advance(flow.outline())) }
                    val base = requireNotNull(flow.plan)
                    fun edges(): VisualAnchor {
                        val points = List(24) { j -> Feature(95+j*2,105+j,IntArray(25) { it+j }) }
                        return VisualAnchor(FarmPose(),Scene(640,360,points),empty,points.indices.toSet())
                    }
                    val marks = requireNotNull(base.alignment).copy(fenceEdges=edges(),fieldEdges=edges())
                    val fresh = base.copy(alignment=marks)
                    staged.save(fresh)
                    assertTrue(requireNotNull(staged.load()).restorable)
                    val changed = fresh.copy(alignment=marks.copy(fieldEdges=edges()))
                    assertTrue(runCatching { db.publish(changed,staged) }.isFailure)
                    assertEquals(farm.mapId,db.load()?.mapId)
                    db.publish(fresh,staged)
                    assertNull(staged.load())
                    FarmStore(context,name).use { reopened ->
                        val saved = requireNotNull(reopened.load())
                        assertEquals(fresh.mapId,saved.mapId)
                        assertTrue(saved.places.isEmpty())
                        assertEquals(fresh.field,saved.field)
                        assertEquals(fresh.references.map { it.second.anchor?.key },saved.references.map { it.second.anchor?.key })
                        assertTrue(saved.restorable)
                        assertNull(saved.board)
                    }
                }
            }
        } finally {
            for (db in listOf(name,draft)) {
                context.deleteDatabase(db)
                File(context.filesDir,"$db-anchors").deleteRecursively()
            }
        }
    }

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

    private fun assertNoGrid() {
        listOf("กริด", "ตั้งค่าผังใหม่", "เครื่องมือผังแบบเดิม", "กรอบแปลงใหญ่",
            "Debug • กรอบแปลงเดียว", "กู้ผังเมื่อเปิด W", "คลังกรอบแปลง / Calibration").forEach {
            assertFalse("Removed action visible: $it", device.hasObject(By.text(it)))
        }
        val windows = device.executeShellCommand("dumpsys window windows")
        assertFalse(windows.contains("WutFlow Plot Outline"))
        assertFalse(windows.contains("WutFlow Farm"))
    }

    private fun closeTeaching(window: String) {
        assertTrue("Close current teaching panel",eventually(8_000) {
            if(android.os.Build.VERSION.SDK_INT>=34)instrumentation.uiAutomation.clearCache()
            val button=device.findObject(By.desc("ปิดโหมดสอน AI และกลับแผง W")) ?: return@eventually false
            button.click()
            true
        })
        findText("สอน AI สด")
        assertEquals(window,controlWindow())
        assertTrue("Returns to W and ends the projection",eventually { !ScreenCaptureService.active })
        assertFalse(device.hasObject(By.desc("พื้นที่สอน AI สด")))
    }

    private fun teachOnScreen() {
        val store = CaptureStore(context)
        val before = store.captureFiles(includeDebug = true).toSet()
        assertFalse(ReviewInbox(context).enabled())
        click("สอน AI สด")
        consent()
        findText("วาดกรอบ")
        val drawButton=requireNotNull(device.findObject(By.text("วาดกรอบ")))
        val closeButton=requireNotNull(device.findObject(By.desc("ปิดโหมดสอน AI และกลับแผง W")))
        val density=context.resources.displayMetrics.density
        assertTrue("Compact teaching strip",closeButton.visibleBounds.right-drawButton.visibleBounds.left<=421*density)
        assertTrue("Compact control height",drawButton.visibleBounds.height()<=44*density)
        val window = controlWindow()
        val canvas = By.desc("พื้นที่สอน AI สด")
        assertTrue(device.hasObject(canvas))
        // Touch the Debug tab through the transparent draw surface. The underlying tab must not open.
        device.click(device.displayWidth * 3/4,device.displayHeight * 14/100)
        device.waitForIdle(1_000)
        assertTrue(device.hasObject(canvas))
        val w = device.displayWidth
        val h = device.displayHeight
        // Select the barn in WutFlow's own illustration on this disposable emulator.
        device.swipe(w*66/100,h*22/100,w*91/100,h*35/100,25)
        assertTrue(eventually { device.findObject(By.text("ปรับกรอบ"))?.isEnabled == true })
        shot("00-live-draw")
        click("ให้ AI ทาย")
        findText("แก้ชื่อ")
        shot("00-live-guess")
        click("แก้ชื่อ")
        findText("แปลงปลูกแล้ว")
        findText("แปลงว่าง")
        val field = requireNotNull(device.wait(Until.findObject(By.desc("ชื่อวัตถุสด")),8_000))
        field.text = "Sample barn"
        click("ใช้ชื่อ")
        findText("ชื่อที่เลือก • Sample barn")
        click("บันทึก")
        findText("บันทึกแล้ว 1 ภาพ • เลือกต่อได้")
        val saved = requireNotNull(VisionBrain.state).personal.single {
            it.reviewedPhoto && it.sample.label.th == "Sample barn"
        }
        val crop = requireNotNull(BitmapFactory.decodeFile(requireNotNull(saved.image).path))
        assertTrue(crop.width in 12 until w/2 && crop.height in 12 until h/2)
        crop.recycle()
        assertFalse(ReviewInbox(context).enabled())
        // Request another real projection frame without a second consent or saving the full image.
        device.swipe(w*66/100,h*22/100,w*91/100,h*35/100,25)
        click("ให้ AI ทาย")
        findText("AI ทายว่า Sample barn")
        shot("00-live-learned")
        click("ทิ้ง")
        click("เลื่อนจอ")
        assertTrue("The teaching surface must leave the screen in pan mode",device.wait(Until.gone(canvas),5_000))
        assertEquals(window,controlWindow())
        shot("00-live-pan")
        // Only in PAN can the user interact with the app behind W.
        click("EN")
        click("ไทย")
        click("วาดกรอบ")
        assertTrue(device.hasObject(canvas))
        assertFalse(findText("ปรับกรอบ").isEnabled)
        click("สลับขอบ")
        assertTrue("Teaching control remains in upper half",eventually {
            val fresh=device.findObject(By.text("ให้ AI ทาย")) ?: return@eventually false
            fresh.visibleBounds.centerY() < h/2
        })
        closeTeaching(window)
        findText("สแกนทั้งจอ • อ่านภาพ")
        assertEquals(before, store.captureFiles(includeDebug = true).toSet())
    }

    @Test fun overlayPortraitLandscape() {
        try {
            device.setOrientationNatural()
            main(debug = false)
            findText("เปิด W และเข้าเกม")
            context.getSharedPreferences("floating_overlay", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("resume_farm", true).putInt("grid_opacity", 70)
                .putBoolean("metrics",false).remove("performance_portrait_x").remove("performance_portrait_y").apply()
            assertNoGrid()
            val heroTitle = findText("Hay Day").visibleBounds
            assertTrue("Full game title fits beside illustration", heroTitle.width() > heroTitle.height() * 2)
            shot("00-general-home")
            click("เปิด W และเข้าเกม")
            assertTrue("General W visible", eventually { visibleOverlay() })
            openBubble()
            findTab("สแกน")
            assertNoGrid()
            shot("00-general-panel")
            val windowId = controlWindow()
            clickTab("ตั้งค่า")
            findText("เปลี่ยนหัวข้อ")
            shot("00-settings")
            click("หน้าต่างประสิทธิภาพ")
            assertTrue("Independent performance window",eventually{performanceWindow()})
            assertTrue("No visible text on tab",findTab("ตั้งค่า").text.isNullOrEmpty())
            val startHud=performanceHandle().visibleBounds
            assertTrue("Default near top right",startHud.centerX()>device.displayWidth/2 && startHud.top<device.displayHeight/4)
            assertTrue("Real process metrics and device RAM",eventually{
                device.hasObject(By.textStartsWith("W: CPU")) &&
                    device.hasObject(By.textContains("RAM เครื่อง"))
            })
            device.swipe(startHud.centerX(),startHud.centerY(),device.displayWidth/3,
                (device.displayHeight*.82).toInt(),25)
            assertTrue("Performance window moves independently",eventually{
                abs(performanceHandle().visibleBounds.centerX()-startHud.centerX())>20
            })
            val movedHud=performanceHandle().visibleBounds
            panelHandle().click()
            bubble()
            assertTrue("HUD remains with W minimized",performanceWindow())
            assertEquals(movedHud,performanceHandle().visibleBounds)
            shot("00-performance-hud")
            openBubble()
            val closeHud=requireNotNull(device.wait(Until.findObject(By.desc("ปิดหน้าต่างประสิทธิภาพ")),8_000))
            closeHud.click()
            assertTrue("HUD closes independently",eventually{!performanceWindow()})
            assertEquals(windowId,controlWindow())
            click("เปลี่ยนหัวข้อ")
            val title = requireNotNull(device.wait(Until.findObject(By.desc("ชื่อหัวแผง")), 8_000))
            title.text = "Farm 01"
            click("บันทึกชื่อ")
            assertTrue("Saved title in header", eventually {
                device.hasObject(By.descEndsWith(" • ลากย้าย / แตะย่อ").text("Farm 01"))
            })
            assertEquals(windowId, controlWindow())
            shot("00-renamed")
            val savedTitle = context.getSharedPreferences("floating_overlay", android.content.Context.MODE_PRIVATE)
            assertEquals("Persisted title before minimizing", "Farm 01", savedTitle.getString("panel_title", null))
            panelHandle().click()
            assertTrue("Panel actually minimized", eventually {
                if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
                device.hasObject(By.descContains("WutFlow เปิดแผงควบคุม")) &&
                    !device.hasObject(By.descEndsWith(" • ลากย้าย / แตะย่อ"))
            })
            assertEquals("Persisted title while minimized", "Farm 01", savedTitle.getString("panel_title", null))
            openBubble()
            val restoredTitle=eventually {
                if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
                device.hasObject(By.descEndsWith(" • ลากย้าย / แตะย่อ").text("Farm 01"))
            }
            if (!restoredTitle) {
                shot("00-reopen-title-failure")
                device.dumpWindowHierarchy(File(evidence, "00-reopen-title-failure.xml"))
            }
            assertTrue("Saved title in reopened header", restoredTitle)
            assertEquals("Title retained on reopen", "Farm 01", savedTitle.getString("panel_title", null))
            click("เปลี่ยนหัวข้อ")
            click("คืนชื่อ WutFlow")
            assertEquals("WutFlow", panelHandle().text)
            assertEquals(windowId, controlWindow())
            clickTab("สแกน")
            teachOnScreen()
            panelHandle().click()
            bubble()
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
            device.waitForIdle(1_000)
            val landscapeWidth = device.displayWidth
            fun dragBubble(fraction: Double) {
                val start = bubble().visibleBounds
                val x = (landscapeWidth*fraction).toInt()
                device.swipe(start.centerX(),start.centerY(),x,device.displayHeight/2,35)
                assertTrue("Bubble reaches $fraction across landscape", eventually {
                    abs(bubble().visibleBounds.centerX()-x) < landscapeWidth*.07
                })
            }
            dragBubble(.88)
            shot("02-floating-landscape-right")
            dragBubble(.16)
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
            migrationAndDraft()
            verifyAnchorStorage()
            verifyOfflineClassifier()
            openBubble()
            findText("แคป Debug • ติด W")
            val debugId = controlWindow()
            assertNoGrid()
            shot("02b-capture-landscape")
            clickTab("เครื่องมือ")
            findText("เลือกแอปเป้าหมาย")
            assertNoGrid()
            assertEquals(debugId,controlWindow())
            click("เลือกแอปเป้าหมาย")
            clickTab("ตั้งค่า")
            findText("เปลี่ยนหัวข้อ")
            assertEquals(debugId,controlWindow())
            clickTab("จับภาพ")
            click("สแกนทั้งจอ • อ่านภาพ")
            findText("เปิดการช่วยเหลือพิเศษให้ WutFlow ก่อน")
            assertFalse(ScreenCaptureService.active)
            shot("02c-scan-guard")
        } finally { cleanup() }
    }

    /** Exercise the real H.264 encoder, a private display, the live guide view,
     * and switches to and from an AI ImageReader. No external app or recording
     * permission is used for the synthetic display. */
    /** Synthetic display is only a codec/segmentation fixture. Never enters the learning queue. */
    @Test fun wpShotStreamCodec() {
        val w=640;val h=352
        val reports=java.util.concurrent.CopyOnWriteArrayList<org.json.JSONObject>()
        val bad=java.util.concurrent.atomic.AtomicBoolean(false)
        val recorder=com.wutflow.app.pool.WpShotRecorder(context,w,h) { file, report ->
            try {
                assertTrue(file.length()>0)
                assertTrue(report.getLong("video_duration_ms")>0)
                // This display has no game table: the stream encoder may
                // receive only black pixels, not the coloured QA input.
                val decoder=android.media.MediaMetadataRetriever()
                try {
                    decoder.setDataSource(file.absolutePath)
                    assertWpBlackFrame(requireNotNull(decoder.getFrameAtTime(0)))
                } finally { decoder.release() }
                reports.add(report)
            } finally { file.delete() }
        }
        val dm=context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val monitor=android.media.ImageReader.newInstance(w,h,android.graphics.PixelFormat.RGBA_8888,2)
        var vd:android.hardware.display.VirtualDisplay?=null
        var window:android.app.Presentation?=null
        lateinit var scene:android.view.View
        var started=false
        try {
            val display=requireNotNull(dm.createVirtualDisplay("WP stream codec QA",w,h,160,monitor.surface,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                    android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY))
            vd=display
            instrumentation.runOnMainSync {
                window=android.app.Presentation(context,display.display)
                scene=android.view.View(requireNotNull(window).context)
                requireNotNull(window).setContentView(scene)
                requireNotNull(window).show()
            }
            recorder.start { bad.set(true) };started=true
            display.surface=null;display.surface=recorder.surface
            fun frames(n:Int,base:Int) {
                repeat(n) { i->
                    instrumentation.runOnMainSync { scene.setBackgroundColor(0xff003000.toInt() or ((base+i*7) shl 16)) }
                    Thread.sleep(100)
                }
            }
            frames(20,10)
            repeat(2) { shot->
                recorder.begin(android.os.SystemClock.elapsedRealtime())
                frames(12,20+shot*40)
                recorder.end(android.os.SystemClock.elapsedRealtime(),org.json.JSONObject().put("test_only",true))
                frames(10,40+shot*40)
            }
            display.surface=null
            recorder.finish();started=false
            assertFalse(bad.get())
            assertEquals(2,reports.size)
            assertEquals(listOf(0,1),reports.map { it.getInt("sequence") })
            assertTrue(reports.all{it.getBoolean("test_only") && it.getInt("encoded_frames")>1})
        } finally {
            runCatching { vd?.surface=null }
            if(started)runCatching{recorder.finish()}
            instrumentation.runOnMainSync { window?.dismiss() }
            vd?.release();monitor.close()
        }
    }

    private fun assertWpBlackFrame(frame:android.graphics.Bitmap) {
        try {
            for(y in 0 until frame.height step 8)for(x in 0 until frame.width step 8) {
                val c=frame.getPixel(x,y)
                assertTrue("unmasked recording pixel at $x,$y",
                    maxOf(c shr 16 and 255,c shr 8 and 255,c and 255)<=20)
            }
        }finally{frame.recycle()}
    }

    @Test fun wpPrivacyLegacyCodec() {
        // Device transport QA only: an actual unmasked, coloured presentation
        // is fed through the same WP legacy MP4 route, never to a learner.
        val w=640;val h=352
        val movie=GameRecording(context,w,h,poolPrivacy=true)
        val failed=java.util.concurrent.atomic.AtomicBoolean(false)
        val dm=context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val reader=android.media.ImageReader.newInstance(w,h,android.graphics.PixelFormat.RGBA_8888,2)
        var vd:android.hardware.display.VirtualDisplay?=null
        var window:android.app.Presentation?=null
        var saved:android.net.Uri?=null
        lateinit var scene:android.view.View
        try {
            val display=requireNotNull(dm.createVirtualDisplay("WP legacy privacy QA",w,h,160,reader.surface,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                    android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY))
            vd=display
            instrumentation.runOnMainSync {
                window=android.app.Presentation(context,display.display)
                scene=android.view.View(requireNotNull(window).context)
                scene.setBackgroundColor(0xffff0000.toInt())
                requireNotNull(window).setContentView(scene);requireNotNull(window).show()
            }
            // The real AI reader still sees the red screen before switching
            // to the encoder. Only the MP4 input is redacted.
            assertTrue(eventually(5000){ reader.acquireLatestImage()?.use {
                val plane=it.planes[0]
                (plane.buffer.get((h/2)*plane.rowStride+(w/2)*plane.pixelStride).toInt() and 255)>180
            } ?: false })
            movie.start{failed.set(true)}
            display.surface=null;display.surface=movie.surface
            repeat(20){i->
                instrumentation.runOnMainSync{ scene.setBackgroundColor(0xff550000.toInt() or (i*8 shl 8)) }
                Thread.sleep(100)
            }
            display.surface=null
            saved=requireNotNull(movie.finish())
            assertFalse(failed.get())
            val decoder=android.media.MediaMetadataRetriever()
            try{
                decoder.setDataSource(context,requireNotNull(saved))
                assertWpBlackFrame(requireNotNull(decoder.getFrameAtTime(0)))
            } finally {decoder.release()}
        } finally {
            vd?.surface=null
            runCatching{movie.finish()}
            saved?.let{context.contentResolver.delete(it,null,null)}
            instrumentation.runOnMainSync{window?.dismiss()}
            vd?.release();reader.close()
        }
    }

    @Test fun recordingWithGuides() {
        val width = 640
        val height = 352
        val movie = GameRecording(context, width, height)
        val failed = java.util.concurrent.atomic.AtomicBoolean()
        val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val flags = android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        val monitor = android.media.ImageReader.newInstance(width,height,android.graphics.PixelFormat.RGBA_8888,2)
        var vd: android.hardware.display.VirtualDisplay? = null
        var presentation: android.app.Presentation? = null
        var saved: android.net.Uri? = null
        lateinit var scene: ScreenScanOverlay
        try {
            main(debug = false)
            // Match ScreenCaptureService: start with a reader, not the encoder.
            // API 28 may show an empty display for a second before Presentation draws.
            val display = requireNotNull(dm.createVirtualDisplay("WutFlow recorder QA",width,height,160,monitor.surface,flags))
            vd = display
            instrumentation.runOnMainSync {
                val window = android.app.Presentation(context, display.display)
                presentation = window
                scene = ScreenScanOverlay(window.context,requireNotNull(window.context.getSystemService(WindowManager::class.java)),true)
                window.setContentView(scene)
                window.show()
            }
            fun draw(stage: Int, i: Int) {
                instrumentation.runOnMainSync {
                    scene.setBackgroundColor(if (stage == 0) 0xff1b509a.toInt() else 0xff228042.toInt())
                    val route = listOf(OverlayPoint(146,210), OverlayPoint(364+8*i,152))
                    scene.showWheat(WheatGuide("แปลง 1  •  สแกน $stage/$i",path=route),width,height,width,height)
                }
            }
            var stamp = Long.MIN_VALUE
            fun readVisibleFrame() = eventually(5000) {
                monitor.acquireLatestImage()?.use { image ->
                    val plane = image.planes[0]
                    val visible = FrameSample.visibleRgba(plane.buffer, width, height, plane.rowStride, plane.pixelStride)
                    if (!visible || image.timestamp > 0 && image.timestamp <= stamp) false else {
                        stamp = image.timestamp
                        true
                    }
                } == true
            }
            draw(0,0)
            assertTrue("The source must already be visible before recording", readVisibleFrame())
            display.surface = null
            movie.start { failed.set(true) }
            display.surface = movie.surface
            for (stage in 0..2) {
                if (stage > 0) {
                    monitor.acquireLatestImage()?.close()
                    display.surface = monitor.surface
                    draw(stage,0)
                    assertTrue("Read an intervening frame", readVisibleFrame())
                    display.surface = null
                    display.surface = movie.surface
                }
                for (i in 0..9) {
                    draw(stage,i)
                    SystemClock.sleep(105)
                }
            }
            display.surface = null
            assertFalse(failed.get())
            val uri = requireNotNull(movie.finish())
            saved = uri
            assertNull(movie.finish())
            val verifiedClip=requireNotNull(RecordedClip.inspect(context,uri))
            assertTrue(verifiedClip.duration>0 && verifiedClip.bytes>0)
            // Exercise actual completed codec output with a same-session WB
            // diagnostic trace, through the private clip recovery path.
            val wbTrace=org.json.JSONObject().put("schema",1).put("recording_offset_ms",0)
                .put("dropped_events",0).put("settings",org.json.JSONObject().put("game_id","wb").put("mode","OBSERVE"))
                .put("events",org.json.JSONArray().put(org.json.JSONObject().put("t_ms",0).put("type","wb_collection_summary")
                    .put("plot",org.json.JSONObject.NULL).put("data",org.json.JSONObject().put("frames",3)))).toString()
            val wbClip=verifiedClip.copy(trace=wbTrace)
            val wbStore=com.wutflow.app.block.WbClipStore
            val wbSidecar=File(context.filesDir,"wb-clips/${uri.lastPathSegment}.json")
            try {
                assertTrue(wbStore.remember(context,wbClip))
                val recovered=requireNotNull(wbStore.latestUnsent(context))
                assertEquals(wbClip.uri,recovered.uri)
                assertEquals(wbClip.bytes,recovered.bytes)
                assertEquals(wbTrace,recovered.trace)
                wbStore.markSubmitted(context,recovered)
                assertNotEquals(wbClip.uri,wbStore.latestUnsent(context)?.uri)
            }finally{
                wbSidecar.delete();File(wbSidecar.path+".submitted").delete()
            }
            val gate=RecordingOfferGate<Any,RecordedClip>()
            val recorded=Any();val unrecorded=Any()
            gate.start(recorded,true)
            assertNull("No offer until stop",gate.published(recorded,verifiedClip))
            assertEquals(verifiedClip,gate.stopped(recorded))
            gate.start(unrecorded,false)
            assertNull("A subsequent unrecorded session never offers an old movie",gate.published(recorded,verifiedClip))
            assertNull(gate.stopped(unrecorded))
            assertEquals(context.packageName+".recordings",uri.authority)
            val name=requireNotNull(uri.lastPathSegment)
            assertTrue(name.startsWith("WutFlow-") && name.endsWith(".mp4"))
            val file=File(context.filesDir,"recordings/$name")
            assertTrue("Completed clip stays in private app storage",file.isFile && file.length()==verifiedClip.bytes)
            assertEquals("video/mp4",context.contentResolver.getType(uri))
            assertTrue("Private recorder has no unfinished output",
                File(context.filesDir,"recording-pending").listFiles().orEmpty().isEmpty())
            File(evidence,"movie-private.txt").writeText("Private provider • ${verifiedClip.bytes} bytes")
            val reader = android.media.MediaMetadataRetriever()
            try {
                reader.setDataSource(context,uri)
                assertEquals("yes",reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                assertNull(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                val duration = requireNotNull(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
                assertTrue("Recording continued after sampling: $duration",duration>=2200)
                fun frame(t:Long, name:String, green:Boolean) {
                    val b = requireNotNull(reader.getFrameAtTime(t*1000,android.media.MediaMetadataRetriever.OPTION_CLOSEST))
                    try {
                        File(evidence,"recording-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG,100,it) }
                        val c = b.getPixel(110,110)
                        assertEquals(green,android.graphics.Color.green(c)>android.graphics.Color.blue(c))
                        var yellow = 0
                        for(y in 140..229) for(x in 120..445) {
                            val pixel = b.getPixel(x,y)
                            if (android.graphics.Color.red(pixel)>185 && android.graphics.Color.green(pixel)>135 &&
                                android.graphics.Color.blue(pixel)<125) yellow++
                        }
                        assertTrue("Video contains visible gesture guide, $yellow pixels",yellow>100)
                    } finally { b.recycle() }
                }
                frame(550,"before", false)
                frame(duration-350,"after",true)
                println("Verified silent AVC guide recording after two display swaps, duration $duration ms")
            } finally { reader.release() }
        } finally {
            instrumentation.runOnMainSync { presentation?.dismiss() }
            vd?.release()
            monitor.close()
            (saved ?: movie.finish())?.let { context.contentResolver.delete(it,null,null) }
            cleanup()
        }
        if(android.os.Build.VERSION.SDK_INT>=35)wpShotStreamCodec()
    }

    /** The production panel remains attached while the layer behind it is
     * sampled. Compare real compositor pixels, then use the same control. */
    @androidx.annotation.RequiresApi(29)
    private fun verifyThroughPanel(reference: File, overlaid: File, bounds: Rect) {
        lateinit var panel: LiveControlWindow
        val latch = java.util.concurrent.CountDownLatch(1)
        val token = controlWindow()
        assertTrue(eventually {
            var started = false
            instrumentation.runOnMainSync {
                panel = android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .filterIsInstance<LiveControlWindow>().single()
                started = panel.sample { latch.countDown() }
            }
            started
        })
        val sample = try {
            assertTrue("Received callback for transparent frame", latch.await(3, java.util.concurrent.TimeUnit.SECONDS))
            shot("04-vision-under-w")
        } finally {
            instrumentation.runOnMainSync { panel.restore() }
        }
        val back = BitmapFactory.decodeFile(reference.path)
        val over = BitmapFactory.decodeFile(overlaid.path)
        val clean = BitmapFactory.decodeFile(sample.path)
        try {
            val underlying = meanDifference(back, clean, bounds)
            val controls = meanDifference(over, clean, bounds)
            assertTrue("Background visible through W", underlying < controls && controls > 8)
            // Accessibility can already be idle while SurfaceFlinger is still
            // showing the transparent frame. Check actual displayed pixels.
            assertTrue("Panel restored on the same page", eventually(2000) {
                val again = BitmapFactory.decodeFile(shot("04-restored-w").path)
                try {
                    val restoredDifference = meanDifference(over, again, bounds)
                    File(evidence, "under-w.txt").writeText(
                        "Background MAE $underlying, panel MAE $controls, restored MAE $restoredDifference")
                    restoredDifference < controls * .2
                } finally { again.recycle() }
            })
        } finally { back.recycle(); over.recycle(); clean.recycle() }
        assertEquals(token, controlWindow())
        assertEquals(bounds, panelHandle().visibleBounds)
        // The running AI path keeps W visible instead of blinking through the
        // compositor. Its bounds and window identity must remain unchanged.
        val visibleLatch=java.util.concurrent.CountDownLatch(1)
        instrumentation.runOnMainSync {
            assertTrue(panel.sampleVisible { visibleLatch.countDown() })
        }
        try {
            assertTrue("Visible sample callback",visibleLatch.await(3,java.util.concurrent.TimeUnit.SECONDS))
            val before=BitmapFactory.decodeFile(overlaid.path)
            val during=BitmapFactory.decodeFile(shot("04-visible-w-during-sample").path)
            try {
                assertTrue("W remains drawn during live sampling",meanDifference(before,during,bounds)<4.0)
            } finally { before.recycle();during.recycle() }
            assertEquals(token,controlWindow())
            assertEquals(bounds,panelHandle().visibleBounds)
        } finally { instrumentation.runOnMainSync { panel.restore() } }
        // A cancelled sample must never ask the reader for a late frame.
        val late = java.util.concurrent.atomic.AtomicBoolean()
        instrumentation.runOnMainSync {
            assertTrue(panel.sample { late.set(true) })
            panel.restore()
        }
        SystemClock.sleep(140)
        assertFalse("No capture after cancelling", late.get())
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
            val debugWindow = controlWindow()
            clickTab("ตั้งค่า")
            if(!findText("หน้าต่างประสิทธิภาพ").isChecked)click("หน้าต่างประสิทธิภาพ")
            assertTrue(eventually{performanceWindow()})
            val hudRect=Rect(performanceHandle().visibleBounds)
            clickTab("เครื่องมือ")
            findText("เลือกแอปเป้าหมาย")
            shot("03-debug-tools")
            clickTab("จับภาพ")
            assertEquals(debugWindow, controlWindow())
            val capture = findText("แคปปกติ • ซ่อน W")
            val header = panelHandle()
            val headerRect = Rect(header.visibleBounds)
            val overlaid = shot("04-overlay-on-target")
            if (android.os.Build.VERSION.SDK_INT >= 29) verifyThroughPanel(reference, overlaid, headerRect)
            val store = CaptureStore(context)
            val before = store.captureFiles().size
            capture.click()
            consent()
            assertTrue("One saved screen capture", eventually(18_000) {
                store.captureFiles().size == before + 1
            })
            assertTrue("Both overlays restored", eventually { visibleOverlay() && performanceWindow() })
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
                val hudTarget=meanDifference(back,cap,hudRect)
                val hudRendered=meanDifference(over,cap,hudRect)
                assertTrue("Capture excludes independent HUD ($hudTarget vs $hudRendered)",
                    hudTarget<hudRendered && hudRendered>=8)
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
            // Verify persisted screenshots directly instead of asking the
            // system gallery to publish them. Private capture is the feature.
            val privateFiles=store.captureFiles()
            assertEquals(before+2,privateFiles.size)
            assertTrue(privateFiles.all { it.canonicalPath.startsWith(context.filesDir.canonicalPath+"/") })
            ScreenCaptureService.stopSession(context)
            assertTrue("Explicit stop releases session", eventually { !ScreenCaptureService.active })
            FloatingOverlayService.stop(context)
            context.startActivity(Intent(context,CaptureStudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue(device.wait(Until.hasObject(By.text("Screen Capture Studio")), 8_000))
            shot("06-capture-studio")
            click("สอน AI • ให้ทายก่อน")
            assertTrue(device.wait(Until.hasObject(By.text("สอน AI • ตรวจแล้วก่อนบันทึก")), 8_000))
            assertTrue(device.wait(Until.hasObject(By.text("ตั้งค่าการส่งความรู้")),8_000))
            assertFalse(ReviewInbox(context).enabled())
            click("ตั้งค่าการส่งความรู้")
            assertTrue(device.wait(Until.hasObject(By.text("อนุญาตส่งและซิงก์")),8_000))
            assertFalse("Consent must not require account or token fields",device.hasObject(By.clazz("android.widget.EditText")))
            click("ยกเลิก")
            assertFalse("Cancelling consent keeps learning local",ReviewInbox(context).enabled())
            assertTrue(device.wait(Until.hasObject(By.desc("ภาพและกรอบ AI")),10_000))
            shot("06a-ai-review")
            val dbName="qa-reviewed-photo.db"
            context.deleteDatabase(dbName)
            VisionReleases(context).open(VisionReleases(context).original).use { release ->
                FarmStore(context,dbName).use { db ->
                    val store=VisionStore(db)
                    val frame=HarvestFrame(96,96,IntArray(96*96) { i ->
                        if ((i/96/4+i%96/4)%2==0) 0xffe9a131.toInt() else 0xff105ca1.toInt()
                    })
                    val label=ReviewImageScan.custom("QA review crop")
                    store.teachPhoto(context.cacheDir,frame,label,release,reviewed=true)
                    val item=store.list(release.key).single()
                    assertTrue(item.reviewedPhoto)
                    val active=VisionState(release,listOf(item))
                    assertTrue(active.index.labels.none{it.id==label.id})
                    assertTrue(active.reviewLive.labels.any{it.id==label.id})
                    val payload=org.json.JSONObject(ReviewInbox.payload(item,release.key,release.version).decodeToString())
                    assertTrue(payload.getBoolean("confirmed"))
                    assertFalse(payload.has("coordinates"));assertFalse(payload.has("screenshot"))
                    assertEquals(item.image!!.readBytes().sha256(),payload.getString("crop_sha256"))
                    store.delete(item.row)
                    assertTrue(store.list(release.key).isEmpty())
                }
            }
            context.deleteDatabase(dbName)


        } finally { cleanup() }
    }

    @Test fun flowStudioOpens() {
        try {
            device.setOrientationNatural()
            main()
            shot("07-debug-home")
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

    /** Signed OTA fixture: no production key, no network or personal data. */
    private fun checkAiUpdateTransaction() {
        assertEquals("release-public.der",VisionReleases.signerAsset("1.1.0"))
        assertEquals("release-public-v2.der",VisionReleases.signerAsset("1.2.0"))
        assertEquals("release-public-v3.der",VisionReleases.signerAsset("1.6.3"))
        assertEquals("release-public-v3.der",VisionReleases.signerAsset("2.0.0"))
        assertEquals("release-public-v2.der",VisionReleases.signerAsset("1.6.2"))
        val oldPin=context.assets.open("release-public.der").use { it.readBytes() }
        val newPin=context.assets.open("release-public-v2.der").use { it.readBytes() }
        assertFalse(oldPin.contentEquals(newPin))
        val epoch3=context.assets.open("release-public-v3.der").use { it.readBytes() }
        assertFalse(epoch3.contentEquals(oldPin))
        assertFalse(epoch3.contentEquals(newPin))
        val key=java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val original=context.assets.open("vision/manifest.json").use { org.json.JSONObject(it.readBytes().decodeToString()) }
        val inventory=original.getJSONObject("files")
        val sample=context.assets.open(BundledBakeryKnowledge.OCCLUSION_ASSET).use { it.readBytes() }
        val proposal=org.json.JSONObject().put("schema",1)
        for((name,model) in listOf("coop" to ScreenProposalModel.baseline.coop,"badge" to ScreenProposalModel.baseline.badge)) {
            proposal.put(name,org.json.JSONObject().put("weights",org.json.JSONArray(model.weights))
                .put("bias",model.bias).put("cutoff",model.cutoff))
        }
        val template=FarmLayoutTemplate.starter
        val layout=org.json.JSONObject().put("schema",1).put("version",template.version)
            .put("points",org.json.JSONArray(template.points.map { p ->
                org.json.JSONObject().put("slot",p.slot).put("id",p.id).put("name",p.name)
                    .put("x",p.x).put("y",p.y).put("w",p.w).put("h",p.h)
            }))
        val data=mapOf("reviewed.wfai" to sample,"proposals.json" to proposal.toString().toByteArray(),
            "layout.json" to layout.toString().toByteArray())
        for((name,bytes) in data) inventory.put(name,org.json.JSONObject().put("sha256",bytes.sha256()).put("bytes",bytes.size))
        original.put("ai_version","9.0.0").put("database_version","9.0.0").put("min_app_version_code",18)
        val manifest=original.toString().toByteArray()
        val sig=java.security.Signature.getInstance("SHA256withECDSA").apply {
            initSign(key.private);update(manifest)
        }.sign()
        val cache=File(context.cacheDir,"ota-fixture").apply { deleteRecursively();mkdirs() }
        val prefs=context.getSharedPreferences("vision-release-fixture",android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        var corrupt=true
        val repo=VisionReleases(context,fetch={url,offset,consume->
            val name=url.substringAfterLast('/')
            val bytes=when(name) {
                "latest-v5.json" -> """{"schema":5,"version":"9.0.0","min_app_version_code":34}""".toByteArray()
                "manifest.json" -> manifest
                "manifest.sig" -> sig
                "reviewed.wfai" -> if(corrupt) sample.copyOf().apply { this[0]=(this[0].toInt() xor 1).toByte() } else sample
                else -> data.getValue(name)
            }
            consume(bytes.copyOfRange(offset,bytes.size).inputStream(),offset>0)
        },fixtureKey=key.public.encoded,fixtureCache=cache)
        try {
            assertEquals("9.0.0",repo.latest())
            assertEquals(repo.original,repo.current)
            assertTrue(runCatching { repo.open("9.0.0",true).close() }.isFailure)
            assertEquals(repo.original,repo.current)
            corrupt=false
            repo.open("9.0.0",true).use { update ->
                assertEquals(100,update.reviewed?.size)
                assertEquals(ScreenProposalModel.baseline,update.proposals)
                assertEquals(template,update.layout)
                assertEquals("9.0.0",update.version)
            }
            repo.activate("9.0.0")
            assertEquals("9.0.0",repo.current)
            repo.open("9.0.0").use { assertEquals(100,it.reviewed?.size) }
            assertEquals(repo.original,repo.previous)
            repo.activate(repo.original)
            assertEquals(repo.original,repo.current)
        } finally { prefs.edit().clear().commit();cache.deleteRecursively() }
    }

    private fun checkProductionAiRelease() {
        val cache=File(context.cacheDir,"ota-production-fixture").apply { deleteRecursively();mkdirs() }
        val prefs=context.getSharedPreferences("vision-release-fixture",android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val repo=VisionReleases(context,fixtureCache=cache,fetch={url,offset,consume ->
            val bytes=instrumentation.context.assets.open("ai-1.2.0/"+url.substringAfterLast('/')).use { it.readBytes() }
            consume(bytes.copyOfRange(offset,bytes.size).inputStream(),offset>0)
        })
        try {
            assertEquals(repo.original,repo.latest())
            repo.open(repo.original).use {
                val labels = requireNotNull(it.reviewed).map { s -> s.label }
                assertTrue("Signed package contains usable reviewed knowledge", labels.isNotEmpty())
                for (id in listOf("machine.bakery", "building.silo", "crop.wheat", "crop.corn", "crop.soybean", "crop.carrot", "crop.sugarcane"))
                    assertTrue("Required knowledge $id", labels.any { label -> label.id == id })
                val cowSlots=requireNotNull(it.layout).points.filter { p -> p.id=="animal.cow" }.map { p -> p.slot }.toSet()
                assertTrue("Established cow slots preserved",(1..3).all { n -> "cow-$n" in cowSlots })
                assertTrue(it.layout?.points?.any { p -> p.id=="machine.salad_bar" }==true)
                assertTrue(it.layout?.points?.any { p -> p.id=="building.board" }==true)
            }
            repo.open("1.2.0",true).use { assertEquals(223,it.reviewed?.size) }
            repo.activate("1.2.0")
            repo.open("1.2.0").use { assertEquals(223,it.reviewed?.size) }
            repo.activate(repo.original)
            assertEquals(repo.original,repo.current)
        } finally { prefs.edit().clear().commit();cache.deleteRecursively() }
    }

    private fun checkLocalScanSuggestionTray(){
        val tray=ScanSuggestionStore(context)
        val sharing=ReviewInbox(context)
        assertFalse(sharing.enabled())
        tray.setEnabled(false);tray.clear()
        val label=Identity("building.board","ป้ายคำสั่งซื้อ","Order board","building",Place.BOARD)
        val key=java.util.UUID.randomUUID().toString().toByteArray().sha256()
        val crop=HarvestFrame(24,24,IntArray(24*24){i->if((i/24+i%24)%2==0)0xFF552299.toInt() else 0xFFEEEE00.toInt()})
        try{
            assertFalse(tray.add(key,label,.97,crop))
            assertTrue(tray.all().isEmpty())
            tray.setEnabled(true)
            assertTrue(tray.add(key,label,.97,crop))
            assertEquals(label,tray.all().single().label)
            assertFalse(tray.add(key,label,.98,crop))
            assertFalse(sharing.enabled())
            tray.remove(key)
            assertTrue(tray.all().isEmpty())
            assertFalse(tray.add(key,label,.98,crop))
        } finally{tray.clear();tray.setEnabled(false)}
    }

    @Test fun hayDayFeatureMenu() {
        try {
            device.setOrientationNatural()
            main()
            assertTrue("Bundled farm and bakery knowledge loaded from installed APK", eventually(30_000) {
                VisionBrain.state?.let { it.release.version == bundledAiVersion && it.bundledReview.isNotEmpty() } == true
            })
            val dbName = "qa-planting.db"
            val point = FarmLayoutTemplate.starter.points.single { it.number == 7 }
            val original = PlotPlan.from(point).copy(enabled = true,
                rotation = Rotation(listOf(Crop.CORN, Crop.CORN, Crop.SOYBEAN)), index = 1)
                .growing(10_000, 9_800).edit(Rotation(listOf(Crop.SUGARCANE)))
            try {
                context.openOrCreateDatabase(dbName, 0, null).use { db ->
                    db.execSQL("CREATE TABLE plans(slot TEXT PRIMARY KEY, payload TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY, event TEXT)")
                    val old = org.json.JSONObject(PlotCodec.encode(original.copy(pending = null)))
                        .put("index", 1).put("due", 200000).put("phase", "GROWING")
                        .put("pending", org.json.JSONObject(PlotCodec.encode(original)).getJSONObject("rotation"))
                    db.execSQL("INSERT INTO plans VALUES(?,?)", arrayOf(point.slot, old.toString()))
                    db.version = 1
                }
                PlantingStore(context, dbName).use {
                    assertEquals(PlotPlan.from(point).copy(enabled = true, rotation = original.pending!!), it.load()[point.slot])
                    it.save(original.copy(pending = null))
                }
                PlantingStore(context, dbName).use {
                    assertEquals(PlotPlan.from(point).copy(enabled = true, rotation = original.rotation), it.load()[point.slot])
                }
            } finally { context.deleteDatabase(dbName) }
            val memory = requireNotNull(VisionBrain.state)
            // Run the native TFLite test in the existing independent device job.
            VisionDeviceTest().parallelScreenInferenceMatchesSerialAndDoesNotReuseChangedPixels()
            assertTrue(memory.reviewLive.labels.any { it.id == "machine.bakery" })
            assertFalse(memory.live.labels.any { it.id == "machine.bakery" })
            assertTrue(memory.reviewLive.labels.any { it.id == "crop.wheat" && it.state == "ripe" })
            assertTrue(memory.reviewLive.labels.any { it.id == "crop.tomato" && it.state == "ripe" })
            assertTrue(memory.reviewLive.labels.any { it.id=="crop.field_empty" })
            assertTrue(memory.reviewLive.labels.any { it.id=="machine.sugar_mill" })
            assertTrue(memory.reviewLive.labels.any { it.id=="machine.popcorn_pot" })
            assertTrue(memory.reviewLive.labels.any { it.id=="machine.dairy" })
            assertTrue(memory.reviewLive.labels.any { it.id=="machine.salad_bar" })
            assertTrue(memory.reviewLive.labels.any { it.id=="animal.cow" })
            assertTrue(memory.reviewLive.labels.any { it.id=="building.board" })
            val menuLabels=SeedPickerKnowledge.ids+InventoryKnowledge.ids
            assertTrue(memory.explicitReview.labels.map{it.id}.containsAll(menuLabels))
            assertFalse(memory.reviewLive.labels.any{it.id in menuLabels})
            assertFalse(memory.live.labels.any{it.id in menuLabels})
            assertTrue(memory.reviewLive.labels.any{it.id=="building.silo" && it.name(true)=="ยุ้งฉาง"})
            assertEquals("ยุ้งฉาง",memory.release.layout?.points?.single{it.id=="building.silo"}?.name)
            for(id in listOf("crop.corn","crop.soybean","crop.carrot","crop.sugarcane"))
                assertTrue("Ripe crop $id",memory.reviewLive.labels.any { it.id==id && it.state=="ripe" })
            checkAiUpdateTransaction()
            checkProductionAiRelease()
            checkLocalScanSuggestionTray()
            // Seed only a disposable scan observation to verify the standard-layout/export UI.
            val scanToken=ScanLayoutJournal.begin()
            try {
                val soil=memory.reviewLive.labels.first { it.id=="crop.field_empty" }
                val t=requireNotNull(memory.release.layout)
                // A signed AI update may add or refine any number of reference
                // landmarks. Assert required identities, not mutable counts.
                val requiredSlots=(1..8).map{"field-%02d".format(it)}+
                    listOf("coop-1","coop-2","coop-3","bakery","silo","sugar-mill","popcorn-pot","dairy","salad-bar","order-board")
                assertTrue("Established landmark and field slots exist",t.points.map{it.slot}.containsAll(requiredSlots))
                assertEquals("Template follows bundled channel",memory.release.version,t.version)
                val beds=t.points.filter{it.field && (it.number?:99)<=6}.map { p ->
                    val w=(p.w*80).toInt();val h=(p.h*80).toInt()
                    ScanMatch(ScanBox((355+p.x*80-w*.5).toInt(),(18+p.y*80-h*.5).toInt(),w,h,ScanHint.FIELD),soil,.88)
                }
                val fitted=StandardFarmLayout.fit(t,beds,640,360)
                assertTrue(fitted?.stable==true)
                val numbered=StandardFarmLayout.assign(t,beds,640,360,fitted)
                ScanLayoutJournal.record(numbered,640,360,memory.release.version,memory.release.key,t,session=scanToken,registration=fitted)
                ScanLayoutJournal.seal(scanToken)
                // Audit diagnostics are separate from manual scan memory; the
                // test report contains no detected game objects or pixels.
                val audit=LayoutAudit(t,BuildConfig.VERSION_NAME,memory.release.version,CameraPanCalibration(),
                    {_,_->emptyList()},{_,_->emptyList()}).finish(0L,"QA_STOPPED")
                LayoutAuditStore.save(context,audit)
                assertEquals(0,LayoutAuditStore.read(context)?.getInt("found_slots"))
                val priorScanExport=ScanExportStore.lastSaved
                val auditSaved=ScanExportStore.save(context,audit.toString(2),session=-1,audit=true)
                assertTrue(auditSaved.name.startsWith("WutFlow-audit-"))
                val auditJson=org.json.JSONObject(requireNotNull(context.contentResolver.openInputStream(auditSaved.uri)).use{it.readBytes()}.decodeToString())
                assertEquals("wutflow-layout-audit",auditJson.getString("kind"))
                assertEquals(t.points.size,auditJson.getJSONArray("slots").length())
                assertEquals(priorScanExport,ScanExportStore.lastSaved)
                context.startActivity(Intent(context,LayoutMemoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                findText("ผังฟาร์มมาตรฐาน")
                scrollTo("รายงานสำรวจผังอัตโนมัติ")
                scrollTo("ส่งออกรายงานสำรวจ JSON")
                assertTrue(findText("ส่งออกรายงานสำรวจ JSON").isEnabled)
                scrollTo("ผังที่ AI พบจริงในรอบนี้")
                scrollTo("ยืนยันพิกัด 1/1 มุม • 6/${t.points.size} จุดอ้างอิงที่พบจริง")
                scrollTo("ดูรายการและคะแนนมุมนี้")
                click("ดูรายการและคะแนนมุมนี้")
                scrollTo("ซ่อนรายการมุมนี้")
                click("ซ่อนรายการมุมนี้")
                scrollTo("ส่งออก JSON • บันทึกและแชร์")
                assertTrue(findText("ส่งออก JSON • บันทึกและแชร์").isEnabled)
                val previous=ScanExportStore.lastSaved
                click("ส่งออก JSON • บันทึกและแชร์")
                assertTrue("Real export click created a file",eventually(15_000) {
                    val saved=ScanExportStore.lastSaved
                    saved!=null && saved!=previous
                })
                val saved=requireNotNull(ScanExportStore.lastSaved)
                val payload=requireNotNull(context.contentResolver.openInputStream(saved.uri)).use{it.readBytes()}
                assertEquals(saved.bytes,payload.size)
                val exported=org.json.JSONObject(payload.decodeToString())
                assertEquals("wutflow-layout-observations",exported.getString("kind"))
                assertEquals(1,exported.getJSONArray("frames").length())
                assertEquals(scanToken,exported.getInt("scan_session"))
                val obs=exported.getJSONArray("frames").getJSONObject(0).getJSONArray("observations")
                assertEquals((1..6).map{"field-%02d".format(it)}.toSet(),
                    (0 until obs.length()).map{obs.getJSONObject(it).getString("slot_id")}.toSet())
                val share=ScanExportStore.share(saved)
                assertEquals(Intent.ACTION_SEND,share.action)
                assertEquals("application/json",share.type)
                assertTrue(share.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION!=0)
                shot("10-layout-export-created")
                device.pressBack()
                val nextSession=ScanLayoutJournal.begin()
                assertTrue(nextSession!=scanToken)
                assertEquals(0,ScanLayoutJournal.count())
                assertNull(ScanExportStore.lastSaved)
                ScanLayoutJournal.record(numbered,640,360,memory.release.version,memory.release.key,t,session=scanToken,registration=fitted)
                assertEquals("Late old scan cannot enter new session",0,ScanLayoutJournal.count())
                ScanLayoutJournal.clear()
                main()
            } finally { ScanLayoutJournal.clear();File(context.filesDir,"wf-layout-audit.json").delete() }
            assertFalse(device.hasObject(By.text("จำลอง")))
            assertNoGrid()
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
            clickTab("เครื่องมือ")
            assertNoGrid()
            requireNotNull(device.wait(Until.findObject(By.textStartsWith("กลับแอป")), 8_000)).click()
            assertTrue("External fixture app visible", eventually { device.currentPackageName == target })
            openBubble()
            clickTab("จับภาพ")
            assertNoGrid()
            shot("09-debug-on-target")
            click("แคป Debug • ติด W")
            consent()
            val store=CaptureStore(context)
            assertTrue("Real debug capture stored", eventually(20_000) {
                store.captureFiles(includeDebug=true).any { it.name.endsWith("-debug.png") }
            })
            val file = store.captureFiles(includeDebug=true).first { it.name.endsWith("-debug.png") }
            assertFalse("Debug PNG excluded from analysis gallery", store.captureFiles().contains(file))
            file.copyTo(File(evidence,"10-debug-captured.png"),overwrite=true)
            assertTrue("Overlay restored after debug", eventually { visibleOverlay() })
            // Enter teaching from a previous projection, then return to the same tab over a real app.
            device.setOrientationLeft()
            assertTrue(eventually { device.displayWidth > device.displayHeight })
            clickTab("อัปเดต AI")
            click("สอน AI สด")
            findText("วาดกรอบ")
            val drawButton=requireNotNull(device.findObject(By.text("วาดกรอบ")))
            val closeButton=requireNotNull(device.findObject(By.desc("ปิดโหมดสอน AI และกลับแผง W")))
            val stripWidth=closeButton.visibleBounds.right-drawButton.visibleBounds.left
            assertTrue("Landscape strip does not fill the game",stripWidth<=421*context.resources.displayMetrics.density)
            assertTrue("Landscape strip remains shorter than display",stripWidth<device.displayWidth)
            val live = controlWindow()
            shot("11-live-landscape")
            click("ให้ AI ทาย")
            assertTrue("Search the live screen when there is no manual selection", eventually(65_000) {
                device.hasObject(By.textStartsWith("พบ ")) || device.hasObject(By.textStartsWith("ไม่พบวัตถุ"))
            })
            shot("11-live-scan")
            click("เลื่อนจอ")
            assertEquals(target,device.currentPackageName)
            closeTeaching(live)
            findText("ตรวจอัปเดต AI")
            assertEquals(target,device.currentPackageName)
        } finally { cleanup() }
    }

    private fun cleanup() {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
            context.stopService(Intent(context, ScreenCaptureService::class.java))
            device.setOrientationNatural()
            device.unfreezeRotation()
    }
}
