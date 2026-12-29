package com.wutflow.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

/** The editor owns only a draft. Running timers and plans live outside the view. */
internal class PlantingPanel(
    private val context: Context,
    private val ui: OverlayPanelViews,
    private val book: PlantingBook,
    private val language: () -> Boolean,
    private val request: () -> HarvestRequest?,
    private val navigate: (OverlayEditor?) -> Unit,
    private val power: (Boolean) -> Unit,
    private val toggle: (String, Boolean, (Boolean) -> Unit) -> View
) {
    private val thai get() = language()
    private fun tr(th: String, en: String) = if (thai) th else en
    private val slots get() = VisionBrain.farmTemplate().points.filter { it.field }.sortedBy { it.number }
    private fun name(p: LayoutPoint) = if (thai) p.name else "Plot " + (p.number ?: p.slot)
    private fun dp(n: Int) = (context.resources.displayMetrics.density * n + .5f).toInt()
    private var target: LayoutPoint? = null
    private var draft = Rotation(listOf(Crop.WHEAT))
    private var priority = 1
    private var enabled = false
    private var copied: Rotation? = null
    private val live = mutableListOf<Pair<TextView, () -> String>>()
    private val clock = DateFormat.getTimeInstance(DateFormat.MEDIUM)

    private var screen = 0L
    fun detach() {
        screen++
        live.clear()
    }
    fun tick() {
        for ((view, value) in live) {
            val next = value()
            if (view.text.toString() != next) view.text = next
        }
    }

    private fun LinearLayout.add(view: View) = addView(view, LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = dp(5)
    })

    private fun LinearLayout.row(vararg items: Pair<View, Int>) {
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        for ((i, entry) in items.withIndex()) {
            val (v, width) = entry
            row.addView(v, LinearLayout.LayoutParams(dp(width), -2, if (width == 0) 1f else 0f).apply {
                if (i != 0) marginStart = dp(4)
            })
        }
        add(row)
    }

    private fun LinearLayout.status(value: () -> String) {
        val note = ui.note(value())
        live += note to value
        add(note)
    }

    private fun label(message: String) = TextView(context).apply {
        text = message
        textSize = 14f
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(6), 0, 0, 0)
    }

    private fun button(text: String, color: Int = OverlayPanelViews.SURFACE, action: () -> Unit) =
        ui.button(text, color, action)

    private fun Rotation.line() = crops.joinToString(" → ") { it.title(thai) } + if (repeat) "  ↻" else ""
    private fun PlotPlan.status(): String {
        val now = System.currentTimeMillis()
        val phaseName = if (!enabled && !phase.blocked) tr("ปิด", "Off") else phase.title(thai)
        val countdown = when {
            phase != PlotPhase.GROWING || due == 0L -> ""
            due <= now -> tr(" • ถึงเวลาตรวจภาพ", " • Check due")
            else -> "  " + plantingTime(due - now)
        }
        return phaseName + countdown
    }

    fun home(body: LinearLayout) = with(body) {
        val running = request() != null
        row(button(tr("การปลูก", "Planting"), OverlayPanelViews.ACCENT) {
            request()?.paused = true
            navigate(OverlayEditor.PLANS)
        }.withIcon(R.drawable.ic_profiles) to 0, toggle("AI", running, power).apply {
            contentDescription = tr("เปิดหรือหยุดการปลูก", "Start or stop planting")
            isEnabled = book.ready && !book.failed
        } to 92)
        status {
            val active = slots.map(book::plan).filter { it.enabled }
            val n = active.size
            val kinds = active.flatMap { it.rotation.crops + it.pending?.crops.orEmpty() }.distinct().size
            when {
                book.failed -> tr("เปิดฐานข้อมูลแผนไม่ได้", "Plan storage unavailable")
                !book.ready -> tr("กำลังอ่านแผน…", "Loading plans…")
                active.isEmpty() -> tr("แตะการปลูกเพื่อเลือกแปลงจากผังฟาร์ม", "Tap Planting to choose plots from your map")
                else -> tr("$n แปลง · $kinds ชนิดพืช", "$n plots · $kinds crops") + "  •  " +
                    if (running) activity() else tr("ปิด AI", "AI off")
            }
        }
        add(button(tr("สถานะการปลูก", "Planting status"), OverlayPanelViews.PRIMARY) {
            navigate(OverlayEditor.LIVE)
        })
    }

    private fun save(point: LayoutPoint, plan: PlotPlan) {
        val origin = screen
        // Do not acknowledge Save or leave the editor until the SQLite commit.
        book.save(plan, name(point) + tr(" • บันทึกแผน", " • Plan saved"), edit = true) {
            if (screen == origin) navigate(OverlayEditor.PLANS)
        }
    }

    fun plans(body: LinearLayout) = with(body) {
        row(button(tr("‹ การปลูก", "‹ Planting")) { navigate(null) } to 0,
            button(tr("ดูสถานะ", "Status"), OverlayPanelViews.PRIMARY) { navigate(OverlayEditor.LIVE) } to 0)
        if (!book.ready || book.failed) {
            add(ui.note(tr("ยังอ่านแผนไม่ได้", "Plan storage not ready"), true))
            return@with
        }
        if (request()?.paused == true) add(ui.note(tr("พักการควบคุม • กดทำต่อในหน้าสถานะ", "Paused • Resume under Status")))
        for (p in slots) {
            val plan = book.plan(p)
            val tiles = p.wheatShape.tileCount
            val title = name(p) + tr(" · $tiles ช่อง", " · $tiles tiles")
            val pick = button(title, if (plan.enabled) OverlayPanelViews.PRIMARY else OverlayPanelViews.SURFACE) {
                target = p
                draft = plan.pending ?: plan.rotation
                priority = plan.priority
                enabled = plan.enabled
                navigate(OverlayEditor.ROTATION)
            }
            row(pick to 0, toggle("", plan.enabled) {
                val updated = if (it) plan.retry() else plan
                save(p, updated.copy(enabled = it))
            }.apply {
                contentDescription = tr("เปิดใช้งาน ", "Enable ") + name(p)
                isEnabled = plan.phase != PlotPhase.MAP
            } to 72)
            status {
                val now = book.plan(p)
                (now.index + 1).toString() + "/" + now.rotation.crops.size + "  " + now.rotation.line() +
                    "\n" + now.status() + (now.pending?.let { tr("\nรอบถัดไป  ", "\nNext  ") + it.line() } ?: "")
            }
        }
    }

    fun editor(body: LinearLayout) = with(body) {
        val p = target ?: return@with
        if (book.failed) {
            add(ui.note(tr("บันทึกแผนไม่ได้ ตรวจพื้นที่จัดเก็บแล้วเปิด W ใหม่", "Save failed. Check storage and reopen W."), true))
            return@with
        }
        val plan = book.plan(p)
        fun redraw() = navigate(OverlayEditor.ROTATION)
        fun set(items: List<Crop>) { draft = draft.copy(crops = items); redraw() }
        fun move(i: Int, by: Int) {
            val list = draft.crops.toMutableList()
            val item = list.removeAt(i)
            list.add(i + by, item)
            set(list)
        }
        fun commit() {
            val edited = plan.edit(draft).copy(priority = priority, enabled = enabled)
            val retry = if (enabled && (!plan.enabled || plan.phase.blocked)) edited.retry() else edited
            save(p, retry)
        }
        row(button("‹ " + name(p)) { navigate(OverlayEditor.PLANS) } to 0,
            button(tr("บันทึก", "Save"), OverlayPanelViews.ACCENT, ::commit).apply {
                isEnabled = plan.phase != PlotPhase.MAP
            } to 0)
        if (plan.phase == PlotPhase.MAP) {
            add(ui.note(plan.phase.title(thai), true))
            add(button(tr("ยืนยันแปลงตามผังใหม่", "Confirm new layout")) {
                save(p, plan.copy(geometry = PlotPlan.key(p), enabled = false).retry())
            })
            return@with
        }
        val tiles = p.wheatShape.tileCount
        add(toggle(tr("เปิดใช้งาน · $tiles ช่อง", "Enabled · $tiles tiles"), enabled) { enabled = it })
        val level = listOf(tr("ต่ำ", "Low"), tr("ปกติ", "Normal"), tr("สูง", "High"))[priority]
        add(button(tr("ความสำคัญ  ", "Priority  ") + level + "  ›") { priority = (priority + 1) % 3; redraw() })
        if (plan.occupied) add(ui.note(tr("แผนใหม่เริ่มหลังยืนยันการเก็บ", "New plan starts after harvesting") +
            (plan.current?.let { " " + it.title(thai) } ?: "")))
        if (plan.phase.blocked) add(ui.note(plan.phase.title(thai) +
            tr(" • เปิดใช้งานแล้วบันทึกเพื่อตรวจอีกครั้ง", " • Enable and save to inspect again"), true))
        if (plan.phase == PlotPhase.CONFIRM && plan.current != null) {
            val manual = tr("ฉันเปลี่ยนพืชเอง • ตรวจตามแผนใหม่", "I changed crops • recheck new plan")
            add(button(manual) {
                save(p, PlotPlan.from(p).copy(rotation = draft, enabled = enabled, priority = priority,
                    completed = plan.completed, sowMs = plan.sowMs, reapMs = plan.reapMs))
            })
        }
        add(label(tr("ลำดับการปลูก", "Rotation")))
        for ((i, crop) in draft.crops.withIndex()) {
            fun control(text: String, description: String, active: Boolean, action: () -> Unit) =
                button(text, action = action).apply {
                    contentDescription = description + " " + (i + 1)
                    isEnabled = active
                    if (!active) alpha = .4f
                } to 44
            row(label("${i + 1}   " + crop.title(thai)) to 0,
                control("↑", tr("เลื่อนขึ้น", "Move up"), i > 0) { move(i, -1) },
                control("↓", tr("เลื่อนลง", "Move down"), i < draft.crops.lastIndex) { move(i, 1) },
                control("×", tr("ลบ", "Remove"), draft.crops.size > 1) {
                    set(draft.crops.toMutableList().apply { removeAt(i) })
                })
        }
        add(toggle(tr("วนซ้ำเมื่อครบลำดับ", "Repeat rotation"), draft.repeat) { draft = draft.copy(repeat = it) })
        add(ui.note(tr("เวลาเติบโตรวม ${draft.minutes} นาที • ไม่รวมเวลาทำงาน",
            "Growth ${draft.minutes} min • excludes work")))
        add(label(tr("เพิ่มพืชในลำดับ", "Add crop")))
        for (pair in Crop.entries.chunked(2)) row(*pair.map { c ->
            button("+ " + c.title(thai) + tr("  ${c.minutes} นาที", "  ${c.minutes}m"), OverlayPanelViews.PRIMARY) {
                set(draft.crops + c)
            } to 0
        }.toTypedArray())
        row(button(tr("คัดลอกแผน", "Copy plan")) { copied = draft; redraw() } to 0,
            button(tr("วางแผนที่คัดลอก", "Paste plan")) { copied?.let { draft = it; redraw() } }
                .apply { isEnabled = copied != null } to 0)
        add(button(tr("บันทึกแผน", "Save plan"), OverlayPanelViews.ACCENT, ::commit))
    }

    private fun activity(): String {
        val r = request() ?: return tr("หยุดแล้ว", "Stopped")
        if (r.paused) return tr("พักชั่วคราว", "Paused")
        r.wakeAt?.let { return tr("ตรวจอีกใน ", "Next check ") + plantingTime(it - System.currentTimeMillis()) }
        return listOfNotNull(r.plotNumber?.let { tr("แปลง $it", "Plot $it") }, r.progress).joinToString(" · ")
    }

    fun monitor(body: LinearLayout) = with(body) {
        val session = request()
        row(button(tr("‹ การปลูก", "‹ Planting")) { navigate(null) } to 0,
            button(tr("ตั้งค่าแปลง", "Edit plots")) {
                session?.paused = true
                navigate(OverlayEditor.PLANS)
            } to 0)
        if (session != null) {
            row(button(if (session.paused) tr("ทำต่อ", "Resume") else tr("หยุดชั่วคราว", "Pause"),
                OverlayPanelViews.PRIMARY) { session.paused = !session.paused; navigate(OverlayEditor.LIVE) } to 0,
                button(tr("หยุด AI", "Stop AI"), 0xffad2b4c.toInt()) { power(false) } to 0)
        }
        status {
            val all = slots.map(book::plan).filter { it.enabled }
            val growing = all.count { it.phase == PlotPhase.GROWING }
            val mature = all.count { it.phase == PlotPhase.MATURE || it.phase == PlotPhase.HARVESTING }
            activity() + "\n" + tr("เปิด ${all.size} · กำลังโต $growing · โตเต็มที่ $mature",
                "${all.size} on · $growing growing · $mature mature")
        }
        for (p in slots) {
            val plan = book.plan(p)
            if (!plan.enabled && plan.completed == 0L && !plan.phase.blocked) continue
            status {
                val a = book.plan(p)
                val score = a.similarity?.let { tr(" · คล้าย ", " · similarity ") + "%.2f".format(it) } ?: ""
                val time = if (a.checkedAt > 0) tr(" · ตรวจ ", " · seen ") + clock.format(Date(a.checkedAt)) else ""
                val label = if (a.current == null && a.phase == PlotPhase.GROWING)
                    tr("ยังไม่ทราบชนิด", "Unknown crop") else a.current?.title(thai) ?: a.crop.title(thai)
                name(p) + "  " + label + "  ${a.index + 1}/${a.rotation.crops.size}" +
                    " → " + (a.nextCrop?.title(thai) ?: tr("จบ", "End")) + "\n" + a.status() + score +
                    tr(" · สำเร็จ ${a.completed}", " · ${a.completed} harvested") + time
            }
        }
        add(label(tr("การตัดสินใจล่าสุด", "Recent decisions")))
        status { book.recent.joinToString("\n").ifBlank { "—" } }
    }
}
