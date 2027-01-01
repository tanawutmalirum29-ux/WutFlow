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
import com.wutflow.app.WutStyle.styleButton
import com.wutflow.app.pool.PoolStore
import com.wutflow.app.pool.PoolUpdates
import com.wutflow.app.pool.parseModel
import org.json.JSONObject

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
    private val pool get() = Game.selected(this)==Game.POOL
    private val gardens get() = Game.selected(this)==Game.GARDENSCAPES
    private val blocks get() = Game.selected(this)==Game.BLOCK
    private val farm get() = Game.selected(this)==Game.HAYDAY
    private var importing=false
    private var wpAvailable:String?=null
    private var wpUpdateStatus="ตรวจสอบรุ่น WP จากช่องอัปเดตโดยตรง ไม่ต้องล็อกอิน"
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
        if (opened && (!debug || !farm)) enterGame(Game.selected(this))
    }

    private fun enterGame(selected: Game) {
        val intent = packageManager.getLaunchIntentForPackage(selected.packageName)
        if (intent != null && runCatching { startActivity(intent) }.isSuccess) return
        val bubble = when (selected) { Game.POOL -> "WP"; Game.GARDENSCAPES -> "WG"; Game.BLOCK -> "WB"; else -> "W" }
        Toast.makeText(this, tr("เปิด $bubble แล้ว • เปิด ${selected.launchTitle} บน Android เครื่องนี้",
            "$bubble is ready. Open ${selected.launchTitle} on this Android device."), Toast.LENGTH_SHORT).show()
    }

    private var observed = ObservedFarm()
    private var scroll: ScrollView? = null
    private val ink = WutStyle.ink
    private val primary = WutStyle.primary
    private val subtle = WutStyle.muted
    private val white = Color.WHITE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Let the launcher paint before the first LiteRT and SQLite warm-up.
        val app = applicationContext
        window.decorView.post { if (farm && VisionBrain.state == null) VisionBrain.refresh(app) }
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
        if (GameSession.switching) window.decorView.postDelayed(object : Runnable {
            override fun run() {
                if (isDestroyed) return
                if (GameSession.switching) window.decorView.postDelayed(this,150) else render()
            }
        },150)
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
        if (!farm) {
            if (useDebug && !GameSession.switching) switchGame(Game.HAYDAY,true)
            return
        }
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
        if (startingOverlay || GameSession.switching || importing) return
        if (!FloatingOverlayService.hasPermission(this)) {
            requestPermission(true)
            return
        }
        startingOverlay = FloatingOverlayService.start(this, debug && farm)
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
            textSize = 14f
            styleButton(if (active) primary else WutStyle.soft, if (active) white else ink)
            setOnClickListener { action() }
        }
    private fun LinearLayout.addCell(view: View, weight: Float = 1f, last: Boolean = false) {
        addView(view, LinearLayout.LayoutParams(0, -2, weight).apply {
            if (!last) marginEnd = dp(6)
        })
    }
    private fun card(parent: LinearLayout, title: String, body: LinearLayout.() -> Unit) {
        val c = column().apply {
            background = shape(white, 18).apply { setStroke(dp(1), WutStyle.line) }
            setPadding(dp(14), dp(14), dp(14), dp(14))
            addBlock(label(title, 17f, ink, true), 9)
            body()
        }
        parent.addBlock(c, 10)
    }
    private fun render(keepScroll: Boolean = true) {
        val previousY = if (keepScroll) scroll?.scrollY ?: 0 else 0
        val root = column().apply {
            setBackgroundColor(WutStyle.canvas)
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
        val config = resources.configuration
        val wide = config.screenWidthDp >= 680 && config.fontScale < 1.4f
        val margin = dp(maxOf(16, (config.screenWidthDp - if (wide) 980 else 520) / 2))
        val frame = ScrollView(this)
        scroll = frame
        val body = column().apply { setPadding(margin, 0, margin, dp(18)) }
        body.addBlock(ui.header(debug && farm, wide, {
            thai = !thai
            settings.edit().putBoolean("thai", thai).apply()
            render()
        }, ::changeMode), 0)
        frame.addView(body, android.widget.FrameLayout.LayoutParams(-1, -2))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addBlock(row().apply {
            for (game in Game.entries.filter{it!=Game.BLOCK}) {
                val selected=Game.selected(this@MainActivity)==game
                addCell(button(game.title,selected) { switchGame(game) }.apply {
                    isSelected=selected
                    isEnabled=!GameSession.switching && !startingOverlay && !importing
                }, last=game==Game.GARDENSCAPES)
            }
        },10)
        body.addBlock(button(Game.BLOCK.title,blocks){switchGame(Game.BLOCK)}.apply {
            isEnabled=!GameSession.switching && !startingOverlay && !importing
        },10)
        when {
            GameSession.switching -> body.addBlock(label("กำลังคืนทรัพยากรของเกมเดิม…"))
            pool -> poolHome(body,ui)
            gardens -> gardensHome(body,ui)
            blocks -> blockHome(body,ui)
            debug && page == 1 -> profile(body)
            debug && page == 2 -> diagnostics(body)
            else -> home(body, ui, wide)
        }
        if(!GameSession.switching){
            val supported=Build.VERSION.SDK_INT>=CleanWindowPolicy.MIN_API
            val enabled=settings.getBoolean(CleanWindowPolicy.PREFERENCE,false)
            body.addBlock(ui.row(tr("อ่านภาพเกมล้วน (ไม่เห็น Overlay)","Clean game-window vision"),R.drawable.ic_camera,
                if(!supported)tr("ต้องใช้ Android 14+ • ใช้วิธีเดิม","Android 14+ required • legacy source")
                else if(enabled)tr("เปิด • โหมดสังเกตเท่านั้น","On • observation only")
                else tr("ปิด • ใช้ระบบอ่านภาพเดิม","Off • standard source"),enabled && supported){
                if(!supported)Toast.makeText(this,tr("เครื่องนี้ใช้วิธีซ่อนหรือกรองชั้นวาดเดิม","This device uses legacy hiding or masking"),Toast.LENGTH_LONG).show()
                else if(ScreenCaptureService.active || ScreenCaptureService.captureInProgress)
                    Toast.makeText(this,tr("หยุดเซสชันจับภาพก่อนเปลี่ยนโหมด","Stop the capture session before changing source"),Toast.LENGTH_LONG).show()
                else{
                    settings.edit().putBoolean(CleanWindowPolicy.PREFERENCE,!enabled).apply()
                    if(!enabled)Toast.makeText(this,tr("อ่านภาพอย่างเดียว • ไม่ส่งคำสั่งแตะ • เปิด Accessibility ใหม่หากจำเป็น","Observation only. No injected touches. Re-enable Accessibility if needed."),Toast.LENGTH_LONG).show()
                    render()
                }
            },10)
        }
        if (debug && farm) root.addBlock(ui.nav(page) { page = it; render(false) }, 0)
        setContentView(root)
        root.requestApplyInsets()
        frame.post { frame.scrollTo(0, previousY) }
    }

    private fun switchGame(game: Game, showDebug: Boolean=false) {
        if (GameSession.switching || startingOverlay || importing) return
        resumeOverlay=false
        page=0
        if (showDebug) {
            debug=true
            settings.edit().putBoolean(FloatingOverlayService.DEBUG_MODE,true).apply()
        }
        GameSession.select(this,game) { if (!isDestroyed) render(false) }
        render(false)
    }

    private fun blockHome(body:LinearLayout,ui:LauncherViews) {
        val running=FloatingOverlayService.isRunning()
        card(body,"WB • Block Intelligence 0.1") {
            addBlock(label("อ่านภาพและกำหนดกรอบเกม 8×8 เท่านั้น • เปิดเกมด้วยตนเองและยืนยันแพ็กเกจที่แสดงก่อนจับภาพ",14f,subtle))
            addBlock(button(if(running)"ปิดหน้าต่าง WB" else "เปิดหน้าต่าง WB",true){
                if(running)FloatingOverlayService.stop(this@MainActivity) else startOverlay()
            }.apply{isEnabled=!startingOverlay && !importing})
            addBlock(ui.row("สิทธิ์หน้าต่างลอย",R.drawable.ic_settings,
                if(FloatingOverlayService.hasPermission(this@MainActivity))"อนุญาตแล้ว" else "ยังไม่อนุญาต"){requestPermission()})
            addBlock(ui.row("การช่วยเหลือพิเศษ",R.drawable.ic_settings,
                if(HarvestAccess.connected)"เชื่อมต่อแล้ว" else "เปิดสิทธิ์ WutFlow"){
                runCatching{startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))}
            })
        }
        body.addBlock(ui.row("อัปเดตแอป WutFlow",R.drawable.ic_update,BuildConfig.VERSION_NAME){open(AppUpdateActivity::class.java)})
    }

    private fun gardensHome(body: LinearLayout,ui: LauncherViews) {
        val running=FloatingOverlayService.isRunning()
        card(body,"WG • Gardenscapes") {
            addBlock(label(tr("เปิด WG แล้วเริ่มจากแผง WG ภายในเกม ระบบจะหยุดเมื่ออ่านไม่ชัดหรือพบการจ่ายเงินจริง",
                "Open WG, then explicitly start inside the game. Unclear screens and real-money payments stop automation."),14f,subtle))
            addBlock(button(if (running) "ปิดหน้าต่าง WG" else "เปิดหน้าต่าง WG",true) {
                if (running) FloatingOverlayService.stop(this@MainActivity) else startOverlay()
            }.apply { isEnabled=!startingOverlay && !importing })
            addBlock(ui.row("สิทธิ์หน้าต่างลอย",R.drawable.ic_settings,
                if(FloatingOverlayService.hasPermission(this@MainActivity)) "อนุญาตแล้ว" else "ยังไม่อนุญาต") { requestPermission() })
            addBlock(ui.row("การช่วยเหลือพิเศษ",R.drawable.ic_settings,
                if(HarvestAccess.connected) "เชื่อมต่อแล้ว" else "เปิดสิทธิ์ WutFlow") {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            })
        }
        body.addBlock(ui.row("อัปเดตแอป WutFlow",R.drawable.ic_update,BuildConfig.VERSION_NAME) { open(AppUpdateActivity::class.java) })
    }

    private fun poolHome(body: LinearLayout,ui: LauncherViews) {
        val running=FloatingOverlayService.isRunning()
        card(body,"WP • สนามฝึก 8 Ball Pool") {
            addBlock(label("เปิดโต๊ะฝึกเดี่ยวและแถบแรงซ้าย แตะ WP เลือกแรง แล้วกดเริ่มเล่นอัตโนมัติ เปิดเน็ตไว้ได้",14f,subtle))
            addBlock(button(if (running) "ปิดหน้าต่าง WP" else "เปิดหน้าต่าง WP",true) {
                if (running) FloatingOverlayService.stop(this@MainActivity) else startOverlay()
            }.apply { isEnabled=!startingOverlay && !importing })
            addBlock(label("เปิดสิทธิ์ WutFlow • WP ฝึกแรง ครั้งแรก เลือกแชร์ทั้งหน้าจอ แตะ ■ เพื่อหยุด ถ้าเล็งเอง ให้เลือก เริ่ม WP • เล็งเอง แล้วแตะ W ยิง",13f,subtle))
        }
        card(body,"อัปเดต AI • WP") {
            addBlock(label(wpUpdateStatus,13f,subtle))
            addBlock(button(if (importing) "กำลังตรวจสอบ…" else "ตรวจสอบอัปเดต WP") { remotePool(false) }
                .apply { isEnabled=!running && !importing })
            wpAvailable?.let { next ->
                addBlock(button("ดาวน์โหลด WP $next",true) { remotePool(true) }
                    .apply { isEnabled=!running && !importing })
            }
            if (running) addBlock(label("ขณะเปิดหน้าต่าง WP ให้ตรวจสอบในแผงตั้งค่าโมเดล",13f,subtle))
        }
        card(body,"โมเดลฟิสิกส์ WP") {
            addBlock(label(if (running) "ปิด WP ก่อนนำเข้าโมเดลหรือย้อนรุ่น" else
                "นำเข้าไฟล์ JSON จากการฝึก WP ระบบจะตรวจช่วงค่าและทดสอบกับชุดที่กันไว้ก่อนใช้",13f,subtle))
            addBlock(button(if (importing) "กำลังประเมิน…" else "นำเข้าโมเดล WP") {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/json")
                    .addCategory(Intent.CATEGORY_OPENABLE),811)
            }.apply { isEnabled=!running && !importing })
            addBlock(button("ย้อนกลับรุ่นก่อนหน้า") { updatePool(null) }.apply { isEnabled=!running && !importing })
        }
        body.addBlock(ui.row("อัปเดตแอป WutFlow",R.drawable.ic_update,BuildConfig.VERSION_NAME) {
            open(AppUpdateActivity::class.java)
        })
    }

    @Deprecated("Android activity result callback")
    override fun onActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode==811 && resultCode==RESULT_OK) data?.data?.let { updatePool(it) }
    }

    private fun remotePool(install:Boolean) {
        if (!pool || importing || GameSession.switching || FloatingOverlayService.isRunning()) return
        val next=wpAvailable
        if(install && next==null)return
        importing=true
        wpUpdateStatus=if(install) "กำลังดาวน์โหลด ตรวจลายเซ็น และทดสอบโมเดล…" else "กำลังตรวจสอบเวอร์ชัน WP…"
        render()
        val app=applicationContext
        GameSession.poolWorker.execute {
            val result=runCatching {
                PoolStore(app).use { store ->
                    val remote=PoolUpdates(app)
                    if(install) {
                        check(remote.install(store,requireNotNull(next)))
                        Triple(null,store.officialVersion(),store.model().version)
                    } else Triple(remote.available(store),store.officialVersion(),store.model().version)
                }
            }
            runOnUiThread {
                importing=false
                if(!isDestroyed) {
                    result.fold({(available,official,active)->
                        wpAvailable=available
                        wpUpdateStatus=if(install) "อัปเดตแล้ว • WP $active"
                            else if(available==null) "รุ่นทางการล่าสุด $official • ใช้งาน $active"
                            else "รุ่นทางการ $official • ใช้งาน $active • พบรุ่น $available"
                    }, {
                        wpAvailable=null
                        wpUpdateStatus=if(install) "ไม่ได้เปลี่ยนโมเดล • ตรวจลายเซ็นหรือผลทดสอบไม่ผ่าน"
                            else "ตรวจสอบ WP ไม่สำเร็จ • ลองใหม่เมื่อเชื่อมต่อ"
                    })
                    render()
                }
            }
        }
    }

    private fun updatePool(uri: android.net.Uri?) {
        if (!pool || importing || GameSession.switching || FloatingOverlayService.isRunning()) return
        importing=true
        wpAvailable=null
        wpUpdateStatus="ตรวจสอบรุ่น WP ใหม่หลังเปลี่ยนโมเดล"
        render()
        val app=applicationContext
        GameSession.poolWorker.execute {
            val result=runCatching {
                PoolStore(app).use { store ->
                    if (uri==null) check(store.rollback()) else {
                        require(uri.scheme=="content")
                        val raw=requireNotNull(app.contentResolver.openInputStream(uri)).use { it.limited(4096) }
                        check(store.install(parseModel(JSONObject(raw.decodeToString()))))
                    }
                    store.model().version
                }
            }
            runOnUiThread {
                importing=false
                if (!isDestroyed) {
                    val message=result.fold({ "ใช้งาน WP รุ่น $it" }, {
                        if (uri==null) "ยังไม่มีรุ่นก่อนหน้า" else "คงรุ่นเดิมไว้ • ไฟล์ไม่ถูกต้องหรือผลทดสอบไม่ดีขึ้น"
                    })
                    Toast.makeText(app,message,Toast.LENGTH_LONG).show()
                    render()
                }
            }
        }
    }

    private fun home(body: LinearLayout, ui: LauncherViews, wide: Boolean) {
        val launch = column()
        val tools = column()
        if (wide) {
            body.addBlock(row().apply {
                gravity = Gravity.TOP
                addView(launch, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(16) })
                addView(tools, LinearLayout.LayoutParams(0, -2, 1f))
            })
        } else {
            body.addBlock(launch, 0)
            body.addBlock(tools, 0)
        }
        val running = FloatingOverlayService.isRunning()
        val allowed = FloatingOverlayService.hasPermission(this)
        val access = HarvestAccess.connected
        val action = when {
            debug && running -> tr("หยุดหน้าต่างลอย", "Stop floating W")
            debug -> tr("เปิดหน้าต่างลอย", "Start floating W")
            running -> tr("กลับเข้า Hay Day", "Return to Hay Day")
            else -> tr("เปิด W และเข้าเกม", "Open W and game")
        }
        launch.addBlock(ui.banner(debug, running, action, !startingOverlay) {
            when {
                !running -> startOverlay()
                debug -> FloatingOverlayService.stop(this)
                else -> enterGame(Game.HAYDAY)
            }
        }, 10)
        if (!debug && running) launch.addBlock(button(tr("ปิดหน้าต่าง W", "Close W")) {
            FloatingOverlayService.stop(this)
        }.apply { setTextColor(WutStyle.rose) })

        if (debug) {
            launch.addBlock(ui.row(tr("ตั้งค่าสิทธิ์หน้าต่างลอย", "Overlay permission"), R.drawable.ic_settings,
                if (allowed) tr("อนุญาตแล้ว", "Allowed") else tr("ยังไม่อนุญาต", "Permission needed"), allowed) {
                requestPermission()
            })
            debugTools(tools, ui)
        } else {
            tools.addBlock(label(tr("เครื่องมือด่วน", "Quick tools"), 18f, ink, true))
            tools.addBlock(row().apply {
                addCell(ui.shortcut(tr("สอน AI", "Teach AI"), R.drawable.ic_ai, 0) { open(AIReviewActivity::class.java) })
                addCell(ui.shortcut(tr("ความจำ AI", "AI memory"), R.drawable.ic_archive, 1) { open(VisionMemoryActivity::class.java) })
                addCell(ui.shortcut(tr("ผลสแกน", "Scans"), R.drawable.ic_scan, 2) { open(LayoutMemoryActivity::class.java) })
                addCell(ui.shortcut(tr("คลังข้อมูลเกม", "Library"), R.drawable.ic_game, 3) { open(GameLibraryActivity::class.java) }, last = true)
            }, 16)
            tools.addBlock(label(tr("สิทธิ์ที่ต้องใช้", "Permissions") + "   " + listOf(allowed, access).count { it } + "/2",
                18f, ink, true))
            tools.addBlock(ui.row(tr("แสดง W เหนือเกม", "Display W over game"), R.drawable.ic_profiles,
                if (allowed) tr("อนุญาตแล้ว", "Allowed") else tr("อนุญาตหน้าต่างลอย", "Allow overlay"), allowed) {
                requestPermission()
            })
            tools.addBlock(ui.row(tr("การช่วยเหลือพิเศษ", "Accessibility"), R.drawable.ic_settings,
                if (access) tr("เชื่อมต่อ WutFlow แล้ว", "WutFlow connected") else tr("ตั้งค่าการช่วยเหลือพิเศษ", "Accessibility settings"), access) {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    .onFailure { Toast.makeText(this, tr("เปิดการตั้งค่า Android ด้วยตนเอง", "Open Android settings manually"), Toast.LENGTH_LONG).show() }
            }, 12)
        }
        tools.addBlock(ui.row(tr("อัปเดตแอป WutFlow", "Update WutFlow app"), R.drawable.ic_update,
            tr("รุ่นปัจจุบัน ", "Installed version ") + BuildConfig.VERSION_NAME) { open(AppUpdateActivity::class.java) })
        if (!debug) tools.addBlock(label(tr("สแกนจะอ่านภาพเมื่อ Hay Day อยู่ด้านหน้า เปิดเก็บเกี่ยวแยกในโปรไฟล์ การเล่นอัตโนมัติอาจทำให้บัญชีถูกระงับ",
            "Scan reads the screen while Hay Day is in front. Harvest is enabled separately in Profiles. Automation may result in account suspension."), 13f, subtle))
    }

    private fun open(screen: Class<out Activity>) {
        startActivity(Intent(this, screen).putExtra("thai", thai))
    }

    private fun debugTools(tools: LinearLayout, ui: LauncherViews) {
        fun section(title: String) {
            tools.addBlock(label(title, 18f, ink, true).apply { setPadding(0, dp(6), 0, 0) })
        }
        fun link(title: String, icon: Int, action: () -> Unit) {
            tools.addBlock(ui.row(title, icon, action = action), 5)
        }
        section(tr("ภาพและการทดสอบ", "Capture and testing"))
        link(tr("เปิดคลังภาพและตรวจจับ", "Open capture studio"), R.drawable.ic_archive) { open(CaptureStudioActivity::class.java) }
        link(tr("เปิด Flow Studio", "Open Flow Studio"), R.drawable.ic_tools) { open(FlowStudioActivity::class.java) }
        link(tr("ตั้งค่า Hay Day", "Hay Day settings"), R.drawable.ic_game) { open(HayDayProfileActivity::class.java) }
        link(tr("ถ่ายภาพหน้าจอ", "Capture screen"), R.drawable.ic_camera) {
            if (!ScreenCaptureService.requestShot(this)) open(CaptureConsentActivity::class.java)
        }
        link(tr("หยุดสิทธิ์แคปภาพ","End capture session"), R.drawable.ic_power) { ScreenCaptureService.stopSession(this) }
        link(tr("เทียบซูมจาก 2 ภาพ","Compare zoom from 2 images"), R.drawable.ic_scan) { open(ZoomCheckActivity::class.java) }
        section(tr("ข้อมูลเกมและ AI", "Game data and AI"))
        link(tr("สอน AI • ให้ทายก่อน", "Teach AI • review guesses"), R.drawable.ic_ai) { open(AIReviewActivity::class.java) }
        link(tr("ความจำ AI","AI memory"), R.drawable.ic_archive) { open(VisionMemoryActivity::class.java) }
        link(tr("คลังข้อมูลเกม","Game library"), R.drawable.ic_game) { open(GameLibraryActivity::class.java) }
        link(tr("ผังมาตรฐาน / ส่งออกข้อมูล", "Standard layout / export"), R.drawable.ic_export) { open(LayoutMemoryActivity::class.java) }
        link(tr("แชร์ / นำเข้าโปรไฟล์", "Share / import profiles"), R.drawable.ic_profiles) { open(ProfileTransferActivity::class.java) }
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
            }, 17f, primary, true))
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
            addBlock(label(tr("อินเทอร์เน็ต • ใช้ตรวจอัปเดต ดาวน์โหลด และส่งตัวอย่างที่คุณอนุญาต", "Internet • updates, downloads and examples you choose to share")))
            addBlock(label(tr("จับภาพหน้าจอ: ขออนุญาตครั้งเดียวต่อเซสชัน", "Screen capture: per-session Android consent")))
            addBlock(label(tr("หน้าต่างลอย: ", "Overlay: ") +
                if (FloatingOverlayService.hasPermission(this@MainActivity)) tr("อนุญาต", "granted") else tr("ยังไม่อนุญาต", "not granted")))
            addBlock(label("Accessibility • " + if (HarvestAccess.connected) tr("พร้อม", "Ready") else tr("ปิดอยู่", "Off")))
            addBlock(label(tr("ภาพที่แคปเก็บใน WutFlow ตรวจภาพตัดก่อนยืนยันส่งสอน AI", "Captures stay in WutFlow. Check crops before sending them to teach AI."), 13f, subtle), 0)
        }
        card(parent, tr("เครดิตภาพ", "Artwork credits")) {
            addBlock(label("Twemoji v14.0.2 © Twitter, Inc and other contributors • CC BY 4.0\n" +
                "https://github.com/twitter/twemoji\nhttps://creativecommons.org/licenses/by/4.0/", 13f, subtle).apply {
                setTextIsSelectable(true)
            }, 0)
        }
    }
}
