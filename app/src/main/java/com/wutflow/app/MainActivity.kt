package com.wutflow.app

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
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
    private var page = 0
    private var thai = true
    private var debug = false
    private var pendingCrop: Crop? = null
    private var startingOverlay = false
    private var quickStatus: TextView? = null
    private val general by lazy {
        GeneralSession(applicationContext, { render() }, { quickStatus?.text = generalStatus() })
    }
    private fun generalStatus(): String = if (startingOverlay) tr("กำลังเปิด…", "Starting…") else general.status(thai)

    private val overlayListener: () -> Unit = {
        if (startingOverlay && !FloatingOverlayService.isRunning()) overlayError()
        startingOverlay = false
        if (debug) render() else general.overlayChanged()
    }

    private var farm = FarmState()
    private var lastResult: FarmMessage? = null
    private var lastSuccess = true
    private var dryRun: FarmAction? = null
    private var observed = ObservedFarm()
    private var workflow = WorkflowPlan()
    private var studioChoice = FarmAction.PLANT
    private var studioStatus: String? = null
    private var scroll: ScrollView? = null
    private val ink = Color.rgb(16, 38, 33)
    private val green = Color.rgb(30, 121, 83)
    private val subtle = Color.rgb(83, 108, 98)
    private val cream = Color.rgb(241, 246, 242)
    private val white = Color.WHITE
    private val warm = Color.rgb(255, 240, 211)
    private val softGreen = Color.rgb(216, 238, 226)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        thai = getPreferences(Context.MODE_PRIVATE).getBoolean("thai", true)
        debug = getPreferences(MODE_PRIVATE).getBoolean(FloatingOverlayService.DEBUG_MODE, false)
        savedInstanceState?.let { b ->
            pendingCrop = Crop.entries.firstOrNull { it.name == b.getString("pendingCrop") }
            page = b.getInt("page").coerceIn(0, 3)
            val plots = b.getStringArrayList("plots")?.mapNotNull { raw ->
                Plot.entries.firstOrNull { it.name == raw }
            }
            if (plots?.size == 6) {
                farm = FarmState(
                    plots = plots, wheat = b.getInt("wheat"), feed = b.getInt("feed"),
                    eggs = b.getInt("eggs"), henFed = b.getBoolean("henFed"),
                    henEggReady = b.getBoolean("henEggReady"), coins = b.getInt("coins"),
                    turns = b.getInt("turns")
                )
            }
            lastResult = FarmMessage.entries.firstOrNull { it.name == b.getString("message") }
            lastSuccess = b.getBoolean("lastSuccess", true)
            dryRun = FarmAction.entries.firstOrNull { it.name == b.getString("dry") }
            fun saved(name: String): Boolean? = when (b.getInt(name, 0)) {
                1 -> true
                2 -> false
                else -> null
            }
            observed = ObservedFarm(saved("space"), saved("crop"), saved("animal"), saved("feedAvailable"))
            workflow = WorkflowPlan.decode(b.getString("workflow", "")) ?: WorkflowPlan()
            studioChoice = FarmAction.entries.firstOrNull { it.name == b.getString("studioChoice") } ?: FarmAction.PLANT
        }
        if (debug && intent.getIntExtra(FloatingOverlayService.EXTRA_PAGE, -1) == 2) page = 2
        render(false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (debug && intent.getIntExtra(FloatingOverlayService.EXTRA_PAGE, -1) == 2) {
            page = 2
            render(false)
        }
    }

    override fun onResume() {
        super.onResume()
        FloatingOverlayService.observe(overlayListener)
        startingOverlay = false
        if (!debug) {
            general.resume()
            val requested = pendingCrop
            pendingCrop = null
            if (requested != null) {
                if (FloatingOverlayService.hasPermission(this)) startOverlay(requested)
                else overlayError()
            }
        }
        render()
    }

    override fun onPause() {
        FloatingOverlayService.unobserve(overlayListener)
        general.pause()
        super.onPause()
    }

    override fun onDestroy() {
        general.destroy()
        super.onDestroy()
    }

    private fun changeMode(useDebug: Boolean) {
        if (debug == useDebug || startingOverlay) return
        general.pause()
        pendingCrop = null
        FloatingOverlayService.stop(this)
        if (debug && (ScreenCaptureService.active || ScreenCaptureService.captureInProgress)) {
            ScreenCaptureService.stopSession(this)
        }
        debug = useDebug
        page = 0
        getPreferences(MODE_PRIVATE).edit().putBoolean(FloatingOverlayService.DEBUG_MODE, debug).apply()
        if (!debug) general.resume()
        render(false)
    }

    private fun overlayError() {
        Toast.makeText(this, tr("เปิดหน้าต่างลอยไม่ได้ ตรวจสิทธิ์แสดงเหนือแอปอื่น",
            "Could not start. Check display over other apps permission."), Toast.LENGTH_LONG).show()
    }

    private fun requestPermission(crop: Crop? = null) {
        pendingCrop = crop
        try {
            startActivity(FloatingOverlayService.permissionIntent(this))
        } catch (_: RuntimeException) {
            pendingCrop = null
            overlayError()
        }
    }

    private fun startOverlay(crop: Crop? = null) {
        if (startingOverlay) return
        if (!FloatingOverlayService.hasPermission(this)) {
            requestPermission(crop)
            return
        }
        startingOverlay = FloatingOverlayService.start(this, crop)
        if (!startingOverlay) overlayError()
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingCrop", pendingCrop?.name)
        outState.putInt("page", page)
        outState.putString("workflow", workflow.encode())
        outState.putString("studioChoice", studioChoice.name)
        outState.putStringArrayList("plots", ArrayList(farm.plots.map { it.name }))
        outState.putInt("wheat", farm.wheat)
        outState.putInt("feed", farm.feed)
        outState.putInt("eggs", farm.eggs)
        outState.putBoolean("henFed", farm.henFed)
        outState.putBoolean("henEggReady", farm.henEggReady)
        outState.putInt("coins", farm.coins)
        outState.putInt("turns", farm.turns)
        outState.putString("message", lastResult?.name)
        outState.putBoolean("lastSuccess", lastSuccess)
        outState.putString("dry", dryRun?.name)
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
            getPreferences(MODE_PRIVATE).edit().putBoolean("thai", thai).apply()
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
        quickStatus = null
        if (debug) {
            val nav = row()
            listOf(tr("หน้าหลัก", "Home"), tr("จำลอง", "Farm"), tr("โปรไฟล์", "Profile"), tr("ระบบ", "System")).forEachIndexed { i, name ->
                nav.addCell(button(name, page == i) { page = i; render(false) }, last = i == 3)
            }
            content.addBlock(nav, 12)
            when (page) {
                0 -> home(content)
                1 -> simulator(content)
                2 -> profile(content)
                else -> diagnostics(content)
            }
        } else {
            content.addBlock(ui.banner(), 14)
            val active = general.active
            val ready = !general.loading && !startingOverlay
            general.profiles.forEach { profile ->
                content.addBlock(ui.profileCard(profile, general.selected == profile, ready && !active) {
                    general.select(profile)
                }, 10)
            }
            val controls = column().apply {
                setPadding(dp(margin), dp(8), dp(margin), dp(16))
                quickStatus = label(generalStatus(), 14f, if (active) green else subtle, active).apply {
                    gravity = Gravity.CENTER
                    includeFontPadding = true
                }
                addBlock(quickStatus!!, 9)
                addBlock(ui.power(active, ready) { toggleProfile() }, 0)
            }
            (if (compact) body else root).addBlock(controls, 0)
        }
        setContentView(root)
        root.requestApplyInsets()
        frame.post { frame.scrollTo(0, previousY) }
    }

    private fun toggleProfile() {
        if (startingOverlay || general.loading) return
        if (general.active) {
            if (FloatingOverlayService.currentTimer() != null) FloatingOverlayService.stop(this)
            else general.pause()
            render()
            return
        }
        val selected = general.selected
        if (selected is QuickProfile.Timer) startOverlay(selected.crop) else general.startLocal()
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
        card(parent, tr("Screen Capture Studio", "Screen Capture Studio")) {
            addBlock(label(tr("จับภาพด้วยสิทธิ์ Android ตามที่เลือก • ภาพอยู่ในเครื่องเท่านั้น", "Capture with Android consent • Images stay on this device."), 14f, subtle))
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
            addBlock(label(tr("จัดชุดคำสั่งด้วยขั้นตอน เงื่อนไข และภาพตัวอย่าง ทดลองก่อนรันในฟาร์มจำลอง", "Edit steps, conditions and image templates. Preview before running in the sandbox."), 14f, subtle))
            addBlock(button(tr("เปิด Flow Studio", "Open Flow Studio"), true) {
                startActivity(Intent(this@MainActivity, FlowStudioActivity::class.java).putExtra("thai", thai))
            }, 0)
        }
        card(parent, tr("ฟาร์มจำลอง WutFlow", "WutFlow farm sandbox")) {
            addBlock(label(tr("ทดลองปลูก เก็บเกี่ยว ผลิตอาหารสัตว์ เก็บไข่และขายด้วยข้อมูลจำลองในเครื่อง", "Plant, harvest, make feed, collect and sell eggs in a local sandbox."), 14f))
            addBlock(button(tr("เปิดฟาร์มจำลอง", "Open farm sandbox"), true) { page = 1; render(false) }, 0)
        }
        card(parent, tr("เลือกเกมและโปรไฟล์", "Choose game and profile")) {
            addBlock(label(tr("กรอกสิ่งที่เห็นหรือใช้คลังภาพช่วยตรวจสอบ เพื่อรับคำแนะนำ ไม่แตะเกมจริง", "Enter observations or inspect captured templates for recommendations. No game input."), 14f))
            addBlock(button(tr("เลือกเกม", "Choose a game"), true) {
                startActivity(Intent(this@MainActivity, HayDayProfileActivity::class.java).putExtra("thai", thai))
            })
            addBlock(button(tr("แชร์ / นำเข้าโปรไฟล์", "Share / import profiles")) {
                startActivity(Intent(this@MainActivity, ProfileTransferActivity::class.java).putExtra("thai", thai))
            })
            addBlock(button(tr("เปิดตัวช่วยวางแผน", "Open observation planner")) { page = 2; render(false) }, 0)
        }
        card(parent, tr("ข้อมูลและสิทธิ์", "Privacy and permissions")) {
            addBlock(label(tr("ทำงานในเครื่อง ไม่ใช้บัญชีเกม ไม่ส่งภาพ ขอสิทธิ์จับภาพและหน้าต่างลอยเฉพาะเมื่อคุณเลือก", "Local only: no game account, no image uploads. Overlay and capture require your explicit consent."), 14f))
            addBlock(button(tr("ตรวจสถานะเครื่อง", "View diagnostics")) { page = 3; render(false) }, 0)
        }
    }

    private fun simulator(parent: LinearLayout) {
        parent.addBlock(label(tr("ฟาร์มจำลอง", "Farm sandbox"), 23f, ink, true))
        parent.addBlock(label(tr("ใช้ข้อมูลจำลอง ไม่ใช่เกมจริง • เวลาเดินเมื่อกดปุ่มเท่านั้น", "Simulated state only • time advances only when you press Next turn"), 13f, subtle))
        card(parent, tr("คลัง", "Storage")) {
            val metrics = row()
            metrics.addCell(label(tr("ข้าว ", "Wheat ") + farm.wheat, 15f, green, true))
            metrics.addCell(label(tr("อาหาร ", "Feed ") + farm.feed, 15f, ink, true))
            metrics.addCell(label(tr("ไข่ ", "Eggs ") + farm.eggs, 15f, ink, true), last = true)
            addBlock(metrics, 8)
            addBlock(label(tr("พื้นที่ ", "Used ") + "${farm.occupied}/${farm.capacity}" + tr("  •  เหรียญ ", "  •  Coins ") + farm.coins), 3)
            addBlock(label(tr("รอบเวลา ", "Turn ") + farm.turns + "  •  " + henLabel(), 13f, subtle), 0)
        }
        card(parent, tr("แปลงเพาะปลูก", "Crop plots")) {
            for (base in farm.plots.indices step 3) {
                val cropRow = row()
                farm.plots.drop(base).take(3).forEachIndexed { idx, plot ->
                    val color = when (plot) {
                        Plot.EMPTY -> cream
                        Plot.GROWING -> softGreen
                        Plot.READY -> warm
                    }
                    val name = when (plot) {
                        Plot.EMPTY -> tr("ว่าง", "Empty")
                        Plot.GROWING -> tr("กำลังโต", "Growing")
                        Plot.READY -> tr("พร้อมเก็บ", "Ready")
                    }
                    val cell = label("${base + idx + 1}\n$name", 13f, ink, true).apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(4), dp(14), dp(4), dp(14))
                        background = shape(color, 10)
                    }
                    cropRow.addCell(cell, last = idx == 2)
                }
                addBlock(cropRow, 7)
            }
            actionRow(this, FarmAction.PLANT, FarmAction.HARVEST)
            actionRow(this, FarmAction.WAIT, FarmAction.MAKE_FEED)
            actionRow(this, FarmAction.FEED_HEN, FarmAction.COLLECT_EGG)
            actionRow(this, FarmAction.SELL_EGG, null)
            lastResult?.let { addBlock(label(messageLabel(it), 13f, if (lastSuccess) green else Color.rgb(154, 51, 35), true), 0) }
        }
        card(parent, tr("แนะนำขั้นต่อไป", "Next recommendation")) {
            val recommendation = FarmEngine.recommend(farm)
            addBlock(label(recommendation?.let(::actionLabel) ?: tr("ไม่พบขั้นที่ทำได้ในตอนนี้", "No valid step right now"), 16f, green, true))
            val controls = row()
            controls.addCell(button(tr("ทดลองโดยไม่เปลี่ยน", "Dry run")) {
                dryRun = recommendation
                render()
            }.apply { isEnabled = recommendation != null })
            controls.addCell(button(tr("ทำขั้นแนะนำ", "Execute in sandbox"), true) {
                recommendation?.let(::act)
            }.apply { isEnabled = recommendation != null }, last = true)
            addBlock(controls)
            dryRun?.let { preview ->
                val hypothetical = FarmEngine.act(farm, preview)
                addBlock(label(tr("ผลจำลอง: ", "Preview: ") + messageLabel(hypothetical.message) +
                    tr(" • ข้อมูลจริงไม่เปลี่ยน", " • Current state unchanged"), 13f, subtle))
            }
            addBlock(button(tr("เริ่มใหม่", "Reset sandbox")) { farm = FarmState(); lastResult = null; dryRun = null; render(false) }, 0)
        }
        studio(parent)
    }

    private fun studio(parent: LinearLayout) {
        card(parent, tr("Flow Studio • พื้นที่ทดลอง", "Flow Studio • sandbox")) {
            addBlock(label(tr("จัดลำดับได้สูงสุด 12 ขั้น หยุดทันทีเมื่อขั้นใดทำไม่ได้ ไม่สั่งงานนอกแอป", "Build up to 12 steps. Stop on first failure. No external app actions."), 13f, subtle))
            val choice = row()
            choice.addCell(button(actionLabel(studioChoice)) {
                studioChoice = FarmAction.entries[(studioChoice.ordinal + 1) % FarmAction.entries.size]
                render()
            })
            choice.addCell(button(tr("เพิ่มขั้น", "Add step"), true) {
                workflow = workflow.append(studioChoice); studioStatus = null; render()
            }.apply { isEnabled = workflow.actions.size < WorkflowPlan.MAX_STEPS }, last = true)
            addBlock(choice)
            val actions = workflow.actions
            addBlock(label(if (actions.isEmpty()) tr("ยังไม่มีขั้นตอน", "No steps yet")
                else actions.mapIndexed { index, action -> "${index + 1}. ${actionLabel(action)}" }.joinToString("\n"), 14f, ink), 8)
            val edit = row()
            edit.addCell(button(tr("ย้อน 1 ขั้น", "Undo step")) {
                workflow = workflow.undo(); studioStatus = null; render()
            }.apply { isEnabled = actions.isNotEmpty() })
            edit.addCell(button(tr("ล้างลำดับ", "Clear")) {
                workflow = WorkflowPlan(); studioStatus = null; render()
            }, last = true)
            addBlock(edit)
            val runControls = row()
            runControls.addCell(button(tr("ทดลองลำดับ", "Preview steps")) {
                studioResult(false)
            }.apply { isEnabled = actions.isNotEmpty() })
            runControls.addCell(button(tr("รันในฟาร์มจำลอง", "Run in sandbox"), true) {
                studioResult(true)
            }.apply { isEnabled = actions.isNotEmpty() }, last = true)
            addBlock(runControls)
            val prefs = getPreferences(Context.MODE_PRIVATE)
            addBlock(label(tr("โปรไฟล์ลำดับงานส่วนตัว", "Saved local workflow"), 14f, ink, true))
            addBlock(label(if (prefs.contains("saved_workflow")) tr("มีโปรไฟล์ที่บันทึกในเครื่อง", "One local saved profile") else tr("ยังไม่มีโปรไฟล์", "No saved profile"), 13f, subtle))
            val profiles = row()
            profiles.addCell(button(tr("บันทึก", "Save")) {
                prefs.edit().putString("saved_workflow", workflow.encode()).apply()
                studioStatus = tr("บันทึกในแอปแล้ว", "Saved locally"); render()
            })
            profiles.addCell(button(tr("โหลด", "Load")) {
                val saved = WorkflowPlan.decode(prefs.getString("saved_workflow", "").orEmpty())
                if (saved != null) {
                    workflow = saved; studioStatus = tr("โหลดแล้ว", "Loaded")
                } else studioStatus = tr("ข้อมูลไม่ถูกต้อง", "Invalid profile")
                render()
            }.apply { isEnabled = prefs.contains("saved_workflow") })
            profiles.addCell(button(tr("ลบโปรไฟล์", "Delete")) {
                prefs.edit().remove("saved_workflow").apply()
                studioStatus = tr("ลบโปรไฟล์แล้ว", "Profile deleted"); render()
            }.apply { isEnabled = prefs.contains("saved_workflow") }, last = true)
            addBlock(profiles, 3)
            studioStatus?.let { addBlock(label(it, 14f, green, true), 0) }
        }
    }
    private fun studioResult(commit: Boolean) {
        val result = workflow.execute(farm)
        if (commit) { farm = result.state; lastResult = result.failure; lastSuccess = result.failure == null; dryRun = null }
        studioStatus = tr("สำเร็จ ", "Completed ") + "${result.completed}/${workflow.actions.size}" +
            if (result.failure != null) " • " + messageLabel(result.failure) else ""
        if (!commit) studioStatus = studioStatus.orEmpty() + tr(" • ยังไม่เปลี่ยนฟาร์ม", " • Farm unchanged")
        render()
    }
    private fun actionRow(parent: LinearLayout, a: FarmAction, b: FarmAction?) {
        val actions = row()
        actions.addCell(button(actionLabel(a)) { act(a) }, last = b == null)
        if (b != null) actions.addCell(button(actionLabel(b)) { act(b) }, last = true)
        parent.addBlock(actions, 6)
    }
    private fun act(action: FarmAction) {
        val result = FarmEngine.act(farm, action)
        farm = result.state
        lastResult = result.message
        lastSuccess = result.success
        dryRun = null
        render()
    }
    private fun actionLabel(action: FarmAction) = when (action) {
        FarmAction.PLANT -> tr("ปลูกข้าว", "Plant wheat")
        FarmAction.WAIT -> tr("เดินเวลา 1 รอบ", "Next turn")
        FarmAction.HARVEST -> tr("เก็บเกี่ยว", "Harvest")
        FarmAction.MAKE_FEED -> tr("ผลิตอาหาร", "Make feed")
        FarmAction.FEED_HEN -> tr("ให้อาหารไก่", "Feed hen")
        FarmAction.COLLECT_EGG -> tr("เก็บไข่", "Collect egg")
        FarmAction.SELL_EGG -> tr("ขายไข่", "Sell egg")
    }
    private fun henLabel() = when {
        farm.henEggReady -> tr("ไก่: ไข่พร้อม", "Hen: egg ready")
        farm.henFed -> tr("ไก่: รอเวลา", "Hen: waiting")
        else -> tr("ไก่: หิว", "Hen: hungry")
    }
    private fun messageLabel(message: FarmMessage) = when(message) {
        FarmMessage.PLANTED -> tr("ปลูกข้าว 1 แปลงแล้ว", "Planted one plot")
        FarmMessage.TIME_PASSED -> tr("ผ่านไป 1 รอบเวลา", "Advanced one turn")
        FarmMessage.HARVESTED -> tr("เก็บข้าวได้ 2 หน่วย", "Harvested two wheat")
        FarmMessage.FEED_MADE -> tr("ผลิตอาหาร 1 หน่วย", "Made one feed")
        FarmMessage.HEN_FED -> tr("ให้อาหารไก่แล้ว", "Hen fed")
        FarmMessage.EGG_COLLECTED -> tr("เก็บไข่ 1 ฟองแล้ว", "Collected one egg")
        FarmMessage.EGG_SOLD -> tr("ขายไข่ได้ 10 เหรียญ", "Sold egg for 10 coins")
        FarmMessage.NO_FREE_PLOT -> tr("ไม่มีแปลงว่าง", "No empty plot")
        FarmMessage.NO_SEED -> tr("ไม่มีเมล็ดข้าว", "No wheat seed")
        FarmMessage.NO_RIPE_PLOT -> tr("ข้าวยังไม่พร้อมเก็บ", "No ripe plot")
        FarmMessage.STORAGE_FULL -> tr("คลังไม่พอ", "Insufficient storage")
        FarmMessage.NEED_WHEAT -> tr("ต้องใช้ข้าว 2 หน่วย", "Requires two wheat")
        FarmMessage.NEED_FEED -> tr("ไม่มีอาหารไก่", "No feed available")
        FarmMessage.HEN_BUSY -> tr("ไก่ยังรอหรือมีไข่", "Hen busy or egg ready")
        FarmMessage.EGG_NOT_READY -> tr("ไข่ยังไม่พร้อม", "Egg is not ready")
        FarmMessage.NO_EGG -> tr("ไม่มีไข่ให้ขาย", "No egg to sell")
    }

    private fun profile(parent: LinearLayout) {
        parent.addBlock(label("Hay Day", 23f, ink, true))
        parent.addBlock(button(tr("เลือกเกมและเมนูฟังก์ชัน", "Choose game and features"), true) {
            startActivity(Intent(this@MainActivity, HayDayProfileActivity::class.java).putExtra("thai", thai))
        })
        parent.addBlock(label(tr("วางแผนจากข้อมูลที่กรอกเอง • ยังไม่รองรับการอ่านหน้าจออัตโนมัติ", "Manual observations • automatic screen recognition is not included yet"), 13f, subtle))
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
            addBlock(label(tr("คำแนะนำเท่านั้น คุณเป็นผู้ตัดสินใจและลงมือในเกมเอง WutFlow ไม่ส่งการแตะไปยังเกม", "Advice only. You decide and act in the game yourself; WutFlow does not send game input."), 13f, subtle))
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
            addBlock(label(tr("อินเทอร์เน็ต: ไม่ร้องขอ", "Internet: not requested")))
            addBlock(label(tr("จับภาพหน้าจอ: ขออนุญาตครั้งเดียวต่อเซสชัน", "Screen capture: per-session Android consent")))
            addBlock(label(tr("หน้าต่างลอย: ", "Overlay: ") +
                if (FloatingOverlayService.hasPermission(this@MainActivity)) tr("อนุญาต", "granted") else tr("ยังไม่อนุญาต", "not granted")))
            addBlock(label(tr("แตะหน้าจอผ่าน Accessibility: ยังไม่เปิดใช้ (P3)", "Accessibility gestures: not available (P3)")))
            addBlock(label(tr("ข้อมูลและภาพที่คุณเลือกบันทึกอยู่ในแอป ไม่เก็บรหัสผ่าน", "State and explicitly saved images remain local. No passwords are stored."), 13f, subtle), 0)
        }
        card(parent, tr("เครดิตภาพ", "Artwork credits")) {
            addBlock(label("Twemoji v14.0.2 © Twitter, Inc and other contributors • CC BY 4.0\n" +
                "https://github.com/twitter/twemoji\nhttps://creativecommons.org/licenses/by/4.0/", 13f, subtle).apply {
                setTextIsSelectable(true)
            }, 0)
        }
        card(parent, tr("แผนงาน", "Milestones")) {
            addBlock(label(tr("P0: ต้นแบบ Android / ฟาร์มจำลอง / Floating W", "P0: Android prototype / farm sandbox"), 14f, green, true))
            addBlock(label(tr("P1: จับภาพและตรวจภาพ • P2: Flow Studio • P3: ทดสอบการสัมผัสในพื้นที่ที่อนุญาต • P4: โปรไฟล์อ่านอย่างเดียว", "P1: capture/vision • P2: Flow Studio • P3: permitted touch testing • P4: read-only profile"), 13f, subtle), 0)
        }
    }
}
