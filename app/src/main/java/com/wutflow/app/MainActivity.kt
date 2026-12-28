package com.wutflow.app

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    // Activity.getPreferences() uses the fully-qualified class name in suffixed APKs.
    // Keep the service, launcher and libraries on the same file in every build variant.
    private val settings by lazy {
        val shared = getSharedPreferences("MainActivity",MODE_PRIVATE)
        if (localClassName != "MainActivity") {
            val legacy = getPreferences(MODE_PRIVATE)
            for (key in listOf("thai",FloatingOverlayService.DEBUG_MODE)) {
                if (!shared.contains(key) && legacy.contains(key))
                    shared.edit().putBoolean(key,legacy.getBoolean(key,false)).apply()
            }
        }
        shared
    }
    private var page = 0
    private var thai = true
    private var debug = false
    private var resumeOverlay = false
    private var startingOverlay = false
    private val overlayListener = FloatingOverlayService.Listener {
        val opened = startingOverlay && FloatingOverlayService.isRunning()
        if (startingOverlay && !opened) overlayError()
        startingOverlay = false
        render()
        if (opened && !debug) enterGame()
    }

    private fun enterGame() {
        val game = packageManager.getLaunchIntentForPackage(HarvestAccess.GAME)
        if (game != null && runCatching { startActivity(game) }.isSuccess) return
        Toast.makeText(this, tr("เปิด W แล้ว • เปิด Hay Day บน Android เครื่องนี้",
            "W is ready. Open Hay Day on this Android device."), Toast.LENGTH_SHORT).show()
    }

    private var observed = ObservedFarm()
    private var scroll: ScrollView? = null
    private val ink = Color.rgb(16, 38, 33)
    private val green = Color.rgb(30, 121, 83)
    private val subtle = Color.rgb(83, 108, 98)
    private val cream = Color.rgb(241, 246, 242)
    private val white = Color.WHITE
    private val softGreen = Color.rgb(216, 238, 226)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Let the launcher paint before the first LiteRT and SQLite warm-up.
        val app = applicationContext
        window.decorView.post { if (VisionBrain.state == null) VisionBrain.refresh(app) }
        thai = settings.getBoolean("thai", true)
        debug = settings.getBoolean(FloatingOverlayService.DEBUG_MODE, false)
        savedInstanceState?.let { b ->
            resumeOverlay = b.getBoolean("resumeOverlay")
            page = b.getInt("page").coerceIn(0, 2)
            fun saved(name: String): Boolean? = when (b.getInt(name, 0)) {
                1 -> true
                2 -> false
                else -> null
            }
            observed = ObservedFarm(saved("space"), saved("crop"), saved("animal"), saved("feedAvailable"))
        }
        if (debug && intent.getIntExtra(FloatingOverlayService.EXTRA_PAGE, -1) == 2) page = 1
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (debug && intent.getIntExtra(FloatingOverlayService.EXTRA_PAGE, -1) == 2) {
            page = 1
            render(false)
        }
    }

    override fun onResume() {
        super.onResume()
        FloatingOverlayService.observe(overlayListener)
        startingOverlay = false
        if (resumeOverlay) {
            resumeOverlay = false
            if (FloatingOverlayService.hasPermission(this)) startOverlay() else overlayError()
        }
        render()
    }

    override fun onPause() {
        FloatingOverlayService.unobserve(overlayListener)
        super.onPause()
    }

    private fun changeMode(useDebug: Boolean) {
        if (debug == useDebug || startingOverlay) return
        resumeOverlay = false
        FloatingOverlayService.stop(this)
        if (debug && (ScreenCaptureService.active || ScreenCaptureService.captureInProgress)) {
            ScreenCaptureService.stopSession(this)
        }
        debug = useDebug
        page = 0
        settings.edit().putBoolean(FloatingOverlayService.DEBUG_MODE, debug).apply()
        render(false)
    }

    private fun overlayError() {
        Toast.makeText(this, tr("เปิดหน้าต่างลอยไม่ได้ ตรวจสิทธิ์แสดงเหนือแอปอื่น",
            "Could not start. Check display over other apps permission."), Toast.LENGTH_LONG).show()
    }

    private fun requestPermission(resume: Boolean = false) {
        resumeOverlay = resume
        try {
            startActivity(FloatingOverlayService.permissionIntent(this))
        } catch (_: RuntimeException) {
            resumeOverlay = false
            overlayError()
        }
    }

    private fun startOverlay() {
        if (startingOverlay) return
        if (!FloatingOverlayService.hasPermission(this)) {
            requestPermission(true)
            return
        }
        startingOverlay = FloatingOverlayService.start(this, debug)
        if (!startingOverlay) overlayError()
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("resumeOverlay", resumeOverlay)
        outState.putInt("page", page)
        fun encode(v: Boolean?) = when (v) { true -> 1; false -> 2; null -> 0 }
        outState.putInt("space", encode(observed.storageFree))
        outState.putInt("crop", encode(observed.cropReady))
        outState.putInt("animal", encode(observed.animalHungry))
        outState.putInt("feedAvailable", encode(observed.feedAvailable))
        super.onSaveInstanceState(outState)
    }

    private fun tr(th: String, en: String) = if (thai) th else en
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun shape(color: Int, radius: Int = 14) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun label(value: String, size: Float = 14f, color: Int = ink, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            setLineSpacing(dp(2).toFloat(), 1f)
        }
    private fun LinearLayout.addBlock(view: View, margin: Int = 7) {
        addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(margin) })
    }
    private fun button(value: String, active: Boolean = false, action: () -> Unit): Button =
        Button(this).apply {
            text = value
            isAllCaps = false
            textSize = 13f
            minHeight = dp(48)
            minimumHeight = dp(48)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(7), dp(8), dp(7), dp(8))
            background = shape(if (active) green else softGreen, 10)
            setTextColor(if (active) white else ink)
            setOnClickListener { action() }
        }
    private fun LinearLayout.addCell(view: View, weight: Float = 1f, last: Boolean = false) {
        addView(view, LinearLayout.LayoutParams(0, -2, weight).apply {
            if (!last) marginEnd = dp(6)
        })
    }
    private fun card(parent: LinearLayout, title: String, body: LinearLayout.() -> Unit) {
        val c = column().apply {
            background = shape(white)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            addBlock(label(title, 17f, ink, true), 9)
            body()
        }
        parent.addBlock(c, 10)
    }
    private fun render(keepScroll: Boolean = true) {
        val previousY = if (keepScroll) scroll?.scrollY ?: 0 else 0
        val root = column().apply {
            setBackgroundColor(cream)
            // targetSdk 36 draws edge-to-edge. Protect every control from system bars/cutouts.
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    view.setPadding(i.left, i.top, i.right, i.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
        val ui = LauncherViews(this, thai)
        val header = ui.header(debug, {
            thai = !thai
            settings.edit().putBoolean("thai", thai).apply()
            render()
        }, ::changeMode)
        val config = resources.configuration
        val compact = config.screenHeightDp < 500 || config.fontScale > 1.4f
        val frame = ScrollView(this).apply { isFillViewport = true }
        scroll = frame
        val body = column()
        (if (compact) body else root).addBlock(header, 0)
        val margin = maxOf(16, (config.screenWidthDp - 520) / 2)
        val content = column().apply { setPadding(dp(margin), dp(2), dp(margin), dp(12)) }
        body.addBlock(content, 0)
        frame.addView(body, android.widget.FrameLayout.LayoutParams(-1, -2))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        if (debug) {
            val nav = row()
            listOf(tr("หน้าหลัก", "Home"), tr("โปรไฟล์", "Profile"), tr("ระบบ", "System")).forEachIndexed { i, name ->
                nav.addCell(button(name, page == i) { page = i; render(false) }, last = i == 2)
            }
            content.addBlock(nav, 12)
            when (page) {
                0 -> home(content)
                1 -> profile(content)
                else -> diagnostics(content)
            }
        } else {
            content.addBlock(ui.banner(), 14)
            val running = FloatingOverlayService.isRunning()
            card(content, tr("ผังฟาร์มและ AI", "Farm map and AI") + "  ·  " + BuildConfig.VERSION_NAME) {
                addBlock(label(tr("แตะ W → สแกนทั้งจอ AI อ่านสิ่งที่เห็นและกรอบจะติดตามภาพเมื่อเลื่อน ผังมาตรฐานช่วยหาวัตถุข้างเคียง ไม่ต้องตั้งกริด",
                    "Tap W → Scan screen. AI reads visible objects and tracks them as you pan. Standard layout helps locate neighbors; no grid setup required."), 15f, subtle), 14)
                addBlock(button(if (running) tr("กลับเข้า Hay Day", "Return to Hay Day")
                    else tr("เปิด W และเข้าเกม", "Open W and game"), true) {
                    if (running) enterGame() else startOverlay()
                }.apply { isEnabled = !startingOverlay }, 0)
                addBlock(button(tr("ความจำ AI","AI memory")) {
                    startActivity(Intent(this@MainActivity,VisionMemoryActivity::class.java))
                })
                addBlock(button(tr("อัปเดตแอป WutFlow","Update WutFlow app")) {
                    startActivity(Intent(this@MainActivity,AppUpdateActivity::class.java))
                })
                if (running) addBlock(button(tr("ปิดหน้าต่าง W", "Close W")) {
                    FloatingOverlayService.stop(this@MainActivity)
                }, 0)
            }
            card(content, tr("เตรียมเครื่องครั้งแรก", "First-time setup")) {
                val overlay = FloatingOverlayService.hasPermission(this@MainActivity)
                val access = HarvestAccess.connected
                addBlock(label((if (overlay) "✓  " else "1.  ") + tr("แสดง W เหนือเกม", "Display W over the game"), 15f, ink, true))
                if (!overlay) addBlock(button(tr("อนุญาตหน้าต่างลอย", "Allow overlay")) { requestPermission() })
                addBlock(label((if (access) "✓  " else "2.  ") + tr("การช่วยเหลือพิเศษ • WutFlow", "Accessibility • WutFlow"), 15f, ink, true))
                addBlock(label(tr("W ตรวจว่า Hay Day อยู่ด้านหน้าและวิเคราะห์ภาพสดในเครื่อง สแกนและผังมาตรฐานอ่านภาพเท่านั้น ส่งออกข้อมูลเมื่อคุณกดเอง เครื่องมือเก็บหรือปลูกเป็นเมนูแยก",
                    "W reads visible objects locally when Hay Day is in front. Scan and standard layout are read-only; export only on request. Harvest and sow tools are separate."), 13f, subtle))
                addBlock(button(tr("ตั้งค่าการช่วยเหลือพิเศษ", "Accessibility settings")) {
                    runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                        .onFailure { Toast.makeText(this@MainActivity, tr("เปิดการตั้งค่า Android ด้วยตนเอง", "Open Android settings manually"), Toast.LENGTH_LONG).show() }
                }, 0)
            }
            content.addBlock(button(tr("คลังข้อมูลเกม","Game library")) {
                startActivity(Intent(this@MainActivity,GameLibraryActivity::class.java))
            })
            content.addBlock(button(tr("คลังภาพอ้างอิงฟาร์ม","Farm anchor library")) {
                startActivity(Intent(this,AnchorLibraryActivity::class.java))
            })
            content.addBlock(label(tr("ใช้ใน Android เครื่องเดียวกับเกม • การเล่นอัตโนมัติอาจทำให้บัญชีเกมถูกระงับ",
                "Install on the same Android device as the game. Automation may result in account suspension."), 13f, subtle))
        }
        if(debug)content.addBlock(button(tr("อัปเดตแอป WutFlow","Update WutFlow app")+" • "+BuildConfig.VERSION_NAME) {
            startActivity(Intent(this,AppUpdateActivity::class.java))
        })
        setContentView(root)
        root.requestApplyInsets()
        frame.post { frame.scrollTo(0, previousY) }
    }

    private fun home(parent: LinearLayout) {
        card(parent, tr("หน้าต่างลอย W", "Floating W")) {
            val allowed = FloatingOverlayService.hasPermission(this@MainActivity)
            val running = FloatingOverlayService.isRunning()
            addBlock(label(if (running) tr("เปิดหน้าต่างลอยแล้ว", "Floating panel is running")
                else if (allowed) tr("อนุญาตแล้ว • ยังไม่เปิด", "Permission granted • not running")
                else tr("ต้องอนุญาตให้แสดงเหนือแอปอื่นก่อน", "Allow display over other apps first"), 14f, subtle))
            addBlock(button(tr("ตั้งค่าสิทธิ์หน้าต่างลอย", "Overlay permission")) {
                requestPermission()
            })
            addBlock(button(if (running) tr("หยุดหน้าต่างลอย", "Stop floating W")
                else tr("เปิดหน้าต่างลอย", "Start floating W"), true) {
                if (running) FloatingOverlayService.stop(this@MainActivity)
                else startOverlay()
            }.apply { isEnabled = !startingOverlay }, 0)
        }
        card(parent, tr("ผังฟาร์ม", "Farm map")) {
            addBlock(button(tr("เทียบซูมจาก 2 ภาพ","Compare zoom from 2 images"),true) {
                startActivity(Intent(this@MainActivity,ZoomCheckActivity::class.java))
            })
            addBlock(button(tr("คลังข้อมูลเกม","Game library")) {
                startActivity(Intent(this@MainActivity,GameLibraryActivity::class.java))
            })
            addBlock(button(tr("ความจำ AI","AI memory")) {
                startActivity(Intent(this@MainActivity,VisionMemoryActivity::class.java))
            })
            addBlock(button(tr("คลังภาพอ้างอิงฟาร์ม","Farm anchor library")) {
                startActivity(Intent(this@MainActivity,AnchorLibraryActivity::class.java))
            })
        }
        card(parent, tr("Screen Capture Studio", "Screen Capture Studio")) {
            addBlock(button(tr("สอน AI • ให้ทายก่อน", "Teach AI • review guesses"), true) {
                startActivity(Intent(this@MainActivity, AIReviewActivity::class.java))
            })
            addBlock(label(tr("Android 10 ขึ้นไปบันทึกในแอปและ Pictures/WutFlow", "Android 10+ saves to the app and Pictures/WutFlow."), 14f, subtle))
            addBlock(button(tr("เปิดคลังภาพและตรวจจับ", "Open capture studio"), true) {
                startActivity(Intent(this@MainActivity, CaptureStudioActivity::class.java))
            })
            addBlock(button(tr("ถ่ายภาพหน้าจอ", "Capture screen")) {
                if (!ScreenCaptureService.requestShot(this@MainActivity)) startActivity(Intent(this@MainActivity, CaptureConsentActivity::class.java))
            })
            addBlock(button(tr("หยุดสิทธิ์แคปภาพ","End capture session")) { ScreenCaptureService.stopSession(this@MainActivity) })
            addBlock(button(tr("คลังกรอบแปลง / Calibration", "Plot calibration library")) {
                startActivity(Intent(this@MainActivity, PlotCalibrationActivity::class.java).putExtra("thai", thai))
            }, 0)
        }
        card(parent, tr("Flow Studio", "Flow Studio")) {
            addBlock(label(tr("สร้างขั้นตอนตรวจภาพ กำหนดเงื่อนไข และทดสอบทีละขั้น", "Build and test image checks and conditions step by step."), 14f, subtle))
            addBlock(button(tr("เปิด Flow Studio", "Open Flow Studio"), true) {
                startActivity(Intent(this@MainActivity, FlowStudioActivity::class.java).putExtra("thai", thai))
            }, 0)
        }
        card(parent, tr("เกมและโปรไฟล์", "Games and profiles")) {
            addBlock(label(tr("กรอกสิ่งที่เห็นหรือใช้คลังภาพช่วยตรวจสอบ เพื่อรับคำแนะนำ ไม่แตะเกมจริง", "Enter observations or inspect captured templates for recommendations. No game input."), 14f))
            addBlock(button(tr("ตั้งค่า Hay Day", "Hay Day settings"), true) {
                startActivity(Intent(this@MainActivity, HayDayProfileActivity::class.java).putExtra("thai", thai))
            })
            addBlock(button(tr("แชร์ / นำเข้าโปรไฟล์", "Share / import profiles")) {
                startActivity(Intent(this@MainActivity, ProfileTransferActivity::class.java).putExtra("thai", thai))
            })
            addBlock(button(tr("เปิดตัวช่วยวางแผน", "Open observation planner")) { page = 1; render(false) }, 0)
        }
        card(parent, tr("ข้อมูลและสิทธิ์", "Privacy and permissions")) {
            addBlock(label(tr("ตรวจภาพในเครื่อง ไม่มีการส่งภาพฟาร์ม เชื่อมต่อ GitHub เมื่อกดตรวจคลังหรือดาวน์โหลดเท่านั้น", "On-device vision. No game image uploads. Explicit catalog requests contact GitHub."), 14f))
            addBlock(button(tr("ตรวจสถานะเครื่อง", "View diagnostics")) { page = 2; render(false) }, 0)
        }
    }

    private fun profile(parent: LinearLayout) {
        parent.addBlock(label("Hay Day", 23f, ink, true))
        parent.addBlock(button(tr("เครื่องมือตรวจภาพ Hay Day", "Hay Day image tools"), true) {
            startActivity(Intent(this@MainActivity, HayDayProfileActivity::class.java).putExtra("thai", thai))
        })
        parent.addBlock(label(tr("วางแผนจากข้อมูลที่กรอกเอง", "Manual observations"), 13f, subtle))
        card(parent, tr("สิ่งที่สังเกตได้", "Observed farm")) {
            addBlock(label(tr("เลือก ไม่ทราบ / ใช่ / ไม่ใช่ ตามสิ่งที่คุณเห็น", "Choose Unknown / Yes / No based on what you actually see."), 13f, subtle))
            observationRow(this, tr("คลังมีที่ว่าง", "Storage has free space"), observed.storageFree) { observed = observed.copy(storageFree = it) }
            observationRow(this, tr("พืชพร้อมเก็บ", "Crop ready"), observed.cropReady) { observed = observed.copy(cropReady = it) }
            observationRow(this, tr("สัตว์ต้องให้อาหาร", "Animal hungry"), observed.animalHungry) { observed = observed.copy(animalHungry = it) }
            observationRow(this, tr("มีอาหารสัตว์", "Feed available"), observed.feedAvailable) { observed = observed.copy(feedAvailable = it) }
        }
        card(parent, tr("คำแนะนำ", "Recommendation")) {
            val advice = HayDayAdvice.suggest(observed)
            addBlock(label(when (advice) {
                Advice.NEED_OBSERVATION -> tr("ข้อมูลยังไม่ครบ อย่าเพิ่งทำงาน", "Observations are incomplete. Do not act yet.")
                Advice.MAKE_SPACE -> tr("ตรวจและจัดพื้นที่คลังก่อน", "Check storage and make space first.")
                Advice.HARVEST -> tr("พืชพร้อมเก็บเกี่ยว", "Harvest the ready crop.")
                Advice.FEED -> tr("ตรวจและให้อาหารสัตว์", "Check and feed the animal.")
                Advice.CHECK_PRODUCTION -> tr("ตรวจวัตถุดิบสำหรับผลิตอาหารสัตว์", "Check ingredients for producing feed.")
                Advice.NO_CLEAR_TASK -> tr("ยังไม่พบงานที่ชัดเจน", "No clear task from these observations.")
            }, 17f, green, true))
            addBlock(label(tr("หน้านี้ให้คำแนะนำเท่านั้น", "This page provides advice only."), 13f, subtle))
            addBlock(button(tr("ล้างข้อมูล", "Clear observations")) { observed = ObservedFarm(); render(false) }, 0)
        }
    }
    private fun observationRow(parent: LinearLayout, name: String, current: Boolean?, change: (Boolean?) -> Unit) {
        parent.addBlock(label(name, 14f, ink, true), 4)
        val line = row()
        listOf<Pair<String, Boolean?>>(
            tr("ไม่ทราบ", "Unknown") to null, tr("ใช่", "Yes") to true, tr("ไม่ใช่", "No") to false
        ).forEachIndexed { i, (caption, answer) ->
            line.addCell(button(caption, answer == current) { change(answer); render() }, last = i == 2)
        }
        parent.addBlock(line, 9)
    }
    private fun diagnostics(parent: LinearLayout) {
        parent.addBlock(label(tr("สถานะและสิทธิ์", "Diagnostics"), 23f, ink, true))
        card(parent, tr("เครื่องนี้", "This device")) {
            val manager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            addBlock(label("${Build.MANUFACTURER} ${Build.MODEL}"))
            addBlock(label("Android ${Build.VERSION.RELEASE}  •  API ${Build.VERSION.SDK_INT}"))
            addBlock(label(tr("RAM ที่ระบบรายงาน ", "Reported RAM ") + "${info.totalMem / (1024 * 1024)} MB"))
            addBlock(label("WutFlow ${BuildConfig.VERSION_NAME}"), 0)
        }
        card(parent, tr("สิทธิ์และความเป็นส่วนตัว", "Permissions and privacy")) {
            addBlock(label(tr("อินเทอร์เน็ต • ใช้เมื่อตรวจคลังหรือดาวน์โหลดจาก GitHub", "Internet • explicit GitHub catalog checks and downloads")))
            addBlock(label(tr("จับภาพหน้าจอ: ขออนุญาตครั้งเดียวต่อเซสชัน", "Screen capture: per-session Android consent")))
            addBlock(label(tr("หน้าต่างลอย: ", "Overlay: ") +
                if (FloatingOverlayService.hasPermission(this@MainActivity)) tr("อนุญาต", "granted") else tr("ยังไม่อนุญาต", "not granted")))
            addBlock(label("Accessibility • " + if (HarvestAccess.connected) tr("พร้อม", "Ready") else tr("ปิดอยู่", "Off")))
            addBlock(label(tr("ภาพอยู่ในเครื่องและอาจปรากฏในแกลเลอรี ไม่เก็บรหัสผ่าน", "Images stay on this device and may appear in the gallery. No passwords are stored."), 13f, subtle), 0)
        }
        card(parent, tr("เครดิตภาพ", "Artwork credits")) {
            addBlock(label("Twemoji v14.0.2 © Twitter, Inc and other contributors • CC BY 4.0\n" +
                "https://github.com/twitter/twemoji\nhttps://creativecommons.org/licenses/by/4.0/", 13f, subtle).apply {
                setTextIsSelectable(true)
            }, 0)
        }
    }
}
