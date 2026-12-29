package com.wutflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.wutflow.app.OverlayPanelViews.Companion.ACCENT
import com.wutflow.app.OverlayPanelViews.Companion.CORAL
import com.wutflow.app.OverlayPanelViews.Companion.INK
import com.wutflow.app.OverlayPanelViews.Companion.LINE
import com.wutflow.app.OverlayPanelViews.Companion.PRIMARY
import com.wutflow.app.OverlayPanelViews.Companion.SECONDARY
import com.wutflow.app.OverlayPanelViews.Companion.SURFACE
import com.wutflow.app.WutStyle.px
import com.wutflow.app.WutStyle.symbol

/**
 * Content of the existing W window. Draw over the real app, never over a replayed bitmap.
 * A projection is read only on an explicit guess. PAN physically shrinks the window so the
 * other app receives the user's own gestures, without an accessibility gesture dispatcher.
 */
internal class LiveTeacher(
    private val context: Context,
    private val thai: Boolean,
    private val redraw: () -> Unit,
    private val close: () -> Unit
) {
    private fun tr(th: String, en: String) = if (thai) th else en
    private fun dp(n: Int) = context.px(n)
    private val ui = OverlayPanelViews(context) { thai }
    private val handler = Handler(Looper.getMainLooper())
    private val selection = TeachingSelection()
    private var hits = emptyList<TeachingHit>()
    private var prompt = tr("ลากกรอบ หรือให้ AI ทายทั้งจอ", "Draw a box or ask AI to scan")
    private var generation = 0
    private var closed = false
    private var busy = false
    private var saved = 0
    private var dockTop = false
    private var typed = ""
    private var editing = false
    private var pending: CropRegion? = null
    private var requestFrame: (() -> Unit)? = null
    private var chosen: Identity? = null
    private var suggestions = emptyList<Identity>()
    private var sample: HarvestFrame? = null
    private var preview: Bitmap? = null
    private var wide = false
    val root = FrameLayout(context).apply {
        isClickable = true
        isMotionEventSplittingEnabled = false
    }
    val ready get() = !closed && requestFrame != null
    val awaitingFrame get() = ready && pending != null
    val typing get() = editing
    val atTop get() = dockTop
    val panning get() = selection.panning
    val barHeight get() = dp(44)
    fun barWidth(width:Int)=minOf(width,dp(420))

    fun bind(request: () -> Unit) {
        check(!closed && requestFrame == null)
        requestFrame = request
    }

    fun release() {
        closed = true
        generation++
        requestFrame = null
        pending = null
        hideKeyboard()
        clearReview()
        root.removeAllViews()
    }

    private fun hideKeyboard() {
        if (editing) context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(root.windowToken,0)
        editing = false
    }

    private fun clearReview() {
        sample = null
        preview = null
        chosen = null
        suggestions = emptyList()
        typed = ""
    }

    private fun reset() {
        clearReview()
        selection.reset()
        hits = emptyList()
    }

    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun col() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun text(value: String, color: Int = Color.WHITE, size: Float = 13f) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        setPadding(dp(6),dp(3),dp(6),dp(3))
    }
    private fun button(value: String, fill: Int = SURFACE, action: () -> Unit) =
        ui.button(value,fill,action).apply {
            isEnabled = !busy
            minHeight = 0; minimumHeight = 0
            textSize = 12f
            setPadding(dp(3),dp(2),dp(3),dp(2))
        }
    private fun LinearLayout.cell(v: View, weight: Float = 1f) {
        addView(v, LinearLayout.LayoutParams(0,-1,weight).apply {
            if (childCount > 0) marginStart = dp(4)
        })
    }

    private fun selectTool(tool: TeachingTool) {
        if (busy) return
        clearReview()
        if (tool == TeachingTool.PAN) hits = emptyList()
        selection.choose(tool)
        prompt = if (selection.tool == TeachingTool.ADJUST)
            tr("ลากในกรอบเพื่อย้าย ลากมุมเพื่อย่อขยาย","Drag the box or resize its corners")
        else tr("ลากกรอบ หรือให้ AI ทายทั้งจอ","Draw a box or ask AI to scan")
        redraw()
    }

    private fun toolbar() = row().apply {
        background = ui.shape(INK, 10, LINE)
        setPadding(dp(3),dp(2),dp(3),dp(2))
        fun tool(value: String, icon: Int, active: Boolean = false, available: Boolean = true,
                 fill: Int = if (active) PRIMARY else SURFACE, action: () -> Unit): Button {
            val v = button(value,fill,action).apply {
                isSelected = active
                isEnabled = available && !busy
                textSize = if (wide) 11f else 10f
                setPadding(dp(1),dp(1),dp(1),dp(1))
                symbol(icon,currentTextColor,14,top = !wide)
                if (!wide) compoundDrawablePadding = 0
                maxLines = 2
                if (!isEnabled) alpha = .55f
            }
            cell(v, if (icon == R.drawable.ic_ai) 1.22f else 1f)
            return v
        }
        tool(tr("วาดกรอบ","Draw"),R.drawable.ic_draw,selection.tool == TeachingTool.DRAW) {
            selectTool(TeachingTool.DRAW)
        }
        tool(tr("ปรับกรอบ","Adjust"),R.drawable.ic_resize,selection.tool == TeachingTool.ADJUST,
            selection.box != null) { selectTool(TeachingTool.ADJUST) }
        tool(tr("เลื่อนจอ","Pan"),R.drawable.ic_pan,panning) {
            selectTool(if (panning) TeachingTool.DRAW else TeachingTool.PAN)
        }
        tool(tr("ให้ AI ทาย","Guess"),R.drawable.ic_ai, available = !panning,fill = ACCENT) { guess() }
        tool(tr("ล้าง","Clear"),R.drawable.ic_erase,available = !panning && (selection.box != null || hits.isNotEmpty())) {
            clearReview()
            selection.select(null)
            hits = emptyList()
            prompt = tr("ล้างแล้ว • ลากเพื่อเลือกใหม่","Cleared • draw a new box")
            redraw()
        }
        tool(tr("ปิด","Close"),R.drawable.ic_close,fill = 0xFF80304A.toInt()) { close() }.apply {
            isEnabled = true
            alpha = 1f
            contentDescription = tr("ปิดโหมดสอน AI และกลับแผง W","Close live teaching and return to W")
        }
    }

    private fun notice() = row().apply {
        background = ui.shape(INK,9,LINE)
        setPadding(dp(3),0,dp(3),0)
        addView(text(prompt,if (busy) ACCENT else Color.WHITE,11f).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, LinearLayout.LayoutParams(0,-2,1f))
        if (selection.canUndo) addView(button(tr("ย้อน","Undo")) {
            clearReview()
            selection.undo()
            selectTool(TeachingTool.ADJUST)
        })
        addView(button(tr("สลับขอบ","Flip")) { dockTop = !dockTop; redraw() }.apply {
            setTextColor(SECONDARY)
        }, LinearLayout.LayoutParams(dp(58),dp(30)).apply { marginStart = dp(4) })
    }

    /** Keep the picture and the label together until the user explicitly confirms them. */
    private fun review() = col().apply {
        background = ui.shape(INK,10,LINE)
        setPadding(dp(5),dp(4),dp(5),dp(4))
        val header = row()
        header.addView(ImageView(context).apply {
            setImageBitmap(preview)
            background = ui.shape(OverlayPanelViews.INSET)
            clipToOutline = true
            contentDescription = tr("ภาพตัดที่จะบันทึก","Crop to be saved")
        },dp(42),dp(42))
        val result = col()
        result.addView(text(prompt,ACCENT,12f).apply {
            typeface = Typeface.DEFAULT_BOLD
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        result.addView(text(if (ReviewInbox(context).enabled())
            tr("ส่งเฉพาะภาพตัดที่ยืนยัน","Sync confirmed crops")
        else tr("เก็บภาพตัดในเครื่อง","Save crop locally"),SECONDARY,10f))
        header.addView(result,LinearLayout.LayoutParams(0,-2,1f))
        addView(header,-1,-2)
        // Keep one crop name; the representation is a separate, visible
        // choice so a clear inventory icon cannot become ripe-bed evidence.
        chosen?.takeIf(TeachingLabels::hasContext)?.let { label ->
            addView(row().apply {
                cell(button(tr("ผลโตในแปลง","Ripe in field"),if(!TeachingLabels.inventory(label))PRIMARY else SURFACE) {
                    chosen=TeachingLabels.context(label,false); redraw()
                }.apply { isSelected=!TeachingLabels.inventory(label) })
                cell(button(tr("ไอคอนสินค้า","Item icon"),if(TeachingLabels.inventory(label))PRIMARY else SURFACE) {
                    chosen=TeachingLabels.context(label,true); redraw()
                }.apply { isSelected=TeachingLabels.inventory(label) })
            },-1,dp(31))
        }
        addView(row().apply {
            cell(button(tr("บันทึก","Save"),PRIMARY) { chosen?.let(::save) }.apply {
                isEnabled = chosen != null && !busy
                if (!isEnabled) alpha = .55f
            })
            cell(button(tr("แก้ชื่อ","Edit name")) { editing = true; redraw() })
            cell(button(tr("ทิ้ง","Discard")) {
                reset()
                prompt = tr("ทิ้งแล้ว • ไม่ได้บันทึก","Discarded without saving")
                redraw()
            }.apply { setTextColor(CORAL) })
        }, LinearLayout.LayoutParams(-1,dp(36)).apply { topMargin = dp(3) })
    }

    private fun names(height: Int) = col().apply {
        background = ui.shape(INK,10,LINE)
        setPadding(dp(5),dp(4),dp(5),dp(4))
        val known = VisionBrain.state?.explicitReview?.samples.orEmpty().map { it.label }
            .distinctBy { it.id to it.state }.sortedBy { it.name(thai) }
        val names = TeachingLabels.options(ReviewImageScan.ovenCorrections + known,suggestions)
        val title = text(tr("เลือกชื่อ หรือเพิ่มชื่อใหม่","Choose or add a name"),ACCENT,12f)
        addView(row().apply {
            addView(title,LinearLayout.LayoutParams(0,-2,1f))
            addView(button(tr("ปิด","Close"),0xFF80304A.toInt()) { close() },dp(50),dp(30))
        })
        fun pick(label: Identity) {
            chosen = TeachingLabels.choose(label,chosen)
            prompt = tr("ชื่อที่เลือก • ","Selected • ") + TeachingLabels.canonicalName(label,thai)
            hideKeyboard()
            redraw()
        }
        fun chooseText() {
            val match = names.firstOrNull { TeachingLabels.canonicalName(it,thai).equals(typed.trim(),true) }
            runCatching { match ?: ReviewImageScan.custom(typed) }.onSuccess(::pick)
                .onFailure { title.text = tr("กรอกชื่อวัตถุ 1–70 ตัวอักษร","Enter a name of 1–70 characters") }
        }
        // Personal libraries can contain thousands of examples. Bind only visible rows.
        val matches = object : BaseAdapter() {
            var items = names
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val label = getItem(position)
                val value = TeachingLabels.optionName(label,thai)
                return ((convertView as? Button) ?: button("") {}).apply {
                    text = value
                    layoutParams=android.widget.AbsListView.LayoutParams(-1,dp(34))
                    setOnClickListener { pick(label) }
                }
            }
        }
        val list = ListView(context).apply { adapter = matches; dividerHeight = dp(3) }
        fun filter() {
            val query = typed.trim()
            matches.items = names.filter { TeachingLabels.optionName(it,thai).contains(query,ignoreCase = true) }
            matches.notifyDataSetChanged()
            list.setSelection(0)
        }
        val field = EditText(context).apply {
            setSingleLine()
            hint = tr("ค้นหาหรือตั้งชื่อ","Search or name")
            contentDescription = tr("ชื่อวัตถุสด","Live object name")
            setTextColor(Color.WHITE)
            setHintTextColor(SECONDARY)
            background = ui.shape(OverlayPanelViews.INSET,12,LINE)
            setPadding(dp(10),0,dp(8),0)
            textSize = 13f
            filters = arrayOf(InputFilter.LengthFilter(70))
            setText(typed)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_DONE) { chooseText(); true } else false
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    typed = s.toString()
                    filter()
                }
            })
        }
        addView(row().apply {
            cell(field,2f)
            cell(button(tr("ใช้ชื่อ","Use"),PRIMARY) { chooseText() })
            cell(button(tr("กลับ","Back")) { hideKeyboard(); redraw() })
        },-1,dp(36))
        filter()
        addView(list,-1,minOf(dp(135),height/4))
    }

    fun layout(width: Int, height: Int) {
        if (closed || pending != null) return
        wide = width >= dp(400)
        root.removeAllViews()
        val topEdge = if (dockTop) Gravity.TOP else Gravity.BOTTOM
        val farEdge = if (dockTop) Gravity.BOTTOM else Gravity.TOP
        if (!panning) {
            val surface = TeachingCanvas(context,selection,hits) { tapped ->
                clearReview()
                prompt = tr("ลากกรอบหรือมุมเพื่อปรับ แล้วให้ AI ทาย","Drag the box or corners, then ask AI")
                if (tapped) guess() else redraw()
            }
            surface.contentDescription = tr("พื้นที่สอน AI สด","Live teaching canvas")
            root.addView(surface,-1,-1)
            val edge = if (sample != null) review() else notice()
            root.addView(edge,FrameLayout.LayoutParams(minOf(width,dp(if(sample!=null)300 else 290)),-2,farEdge or Gravity.CENTER_HORIZONTAL))
        }
        root.addView(toolbar(),FrameLayout.LayoutParams(barWidth(width),barHeight,topEdge or Gravity.CENTER_HORIZONTAL))
        if (editing) {
            val shield = FrameLayout(context).apply {
                isClickable = true
                setBackgroundColor(Color.TRANSPARENT)
                addView(names(height),FrameLayout.LayoutParams(minOf(width,dp(320)),-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            }
            root.addView(shield,-1,-1)
        } else if (busy) {
            // Leave the close control reachable even while inference is running.
            root.getChildAt(0)?.isEnabled = false
        }
    }

    private fun guess() {
        if (!ready || busy || panning || pending != null || !root.isAttachedToWindow) return
        val box = selection.box
        if (box != null && box.width.toLong()*box.height >= root.width.toLong()*root.height*.85) {
            prompt = tr("กรอบใหญ่เกินไป • เลือกวัตถุเดียว","Too large • choose a single object")
            redraw()
            return
        }
        clearReview()
        val offset = IntArray(2)
        root.getLocationOnScreen(offset)
        pending = CropRegion(offset[0],offset[1],root.width,root.height)
        busy = true
        generation++
        // Retain the touch shield while removing every drawn label and control from the next frame.
        root.addView(View(context).apply { isClickable = true },-1,-1)
        root.alpha = 0f
        requestFrame?.invoke()
    }

    fun receive(bitmap: Bitmap, displayWidth: Int, displayHeight: Int) {
        val bounds = pending
        if (closed || bounds == null) { bitmap.recycle(); return }
        pending = null
        root.alpha = 1f
        val selected = selection.box
        val input = try {
            runCatching {
                val viewport = TeachingViewport(bounds,displayWidth,displayHeight,bitmap.width,bitmap.height)
                val crop = viewport.source(selected)
                val pixels = IntArray(crop.width*crop.height)
                bitmap.getPixels(pixels,0,crop.width,crop.x,crop.y,crop.width,crop.height)
                viewport to HarvestFrame(crop.width,crop.height,pixels)
            }
        } finally { bitmap.recycle() }
        val (viewport,frame) = input.getOrElse {
            busy = false
            prompt = tr("ตรวจขนาดกรอบแล้วลองอีกครั้ง","Check the box size and try again")
            redraw()
            return
        }
        prompt = if (selected == null) tr("AI กำลังหาวัตถุ…","Looking for objects…") else tr("AI กำลังทาย…","Guessing…")
        redraw()
        val token = generation
        if (selected == null) {
            VisionBrain.task(context,{ _,_ ->
                ReviewImageScan.scan(frame).map { TeachingHit(viewport.fromScan(it.box),it.title(thai)) }.take(30)
            }) { result -> handler.post {
                if (closed || generation != token) return@post
                busy = false
                hits = result.getOrDefault(emptyList())
                prompt = when {
                    result.isFailure -> tr("สแกนไม่สำเร็จ • ลากกรอบเองได้","Scan failed • draw a box")
                    hits.isEmpty() -> tr("ไม่พบวัตถุ • ลากกรอบเองได้","No matches • draw a box")
                    else -> tr("พบ ${hits.size} จุด • แตะกรอบเพื่อตรวจ","Found ${hits.size} • tap a box to review")
                }
                redraw()
            } }
        } else {
            VisionBrain.task(context,{ _,state ->
                val crop = ReviewImageScan.forStorage(frame)
                val prediction=ReviewImageScan.guess(crop,state)
                crop to prediction
            }) { result -> handler.post {
                if (closed || generation != token) return@post
                busy = false
                result.onSuccess { (crop,prediction) ->
                    sample = crop
                    preview = Bitmap.createBitmap(crop.rgb,crop.w,crop.h,Bitmap.Config.ARGB_8888)
                    suggestions = prediction.choices.map { it.label }
                    chosen = (prediction.best ?: suggestions.firstOrNull())?.let(TeachingLabels::normalize)
                    prompt = when {
                        chosen == null -> tr("ยังไม่รู้จัก • เลือกแก้ชื่อ","Unknown • edit name")
                        prediction.best == null -> tr("ไม่แน่ใจ • ","Uncertain • ") + chosen?.let { TeachingLabels.canonicalName(it,thai) }
                        else -> tr("AI ทายว่า ","AI suggests ") + TeachingLabels.canonicalName(requireNotNull(chosen),thai)
                    }
                }.onFailure { prompt = tr("ทายไม่ได้ • ลองปรับกรอบ","Guess failed • adjust the box") }
                redraw()
            } }
        }
    }

    private fun save(label: Identity) {
        val frame = sample ?: return
        if (busy || closed) return
        val token = ++generation
        busy = true
        prompt = tr("กำลังบันทึก…","Saving…")
        redraw()
        VisionBrain.task(context,{ app,state ->
            FarmStore(app).use { VisionStore(it).teachPhoto(app.filesDir,frame,label,state.release,reviewed = true) }
            VisionBrain.load(app)
        }) { result -> handler.post {
            if (closed || token != generation) return@post
            busy = false
            result.onSuccess {
                saved++
                reset()
                prompt = tr("บันทึกแล้ว $saved ภาพ • เลือกต่อได้","Saved $saved • choose another object")
            }.onFailure { prompt = tr("ภาพซ้ำหรือไม่ชัด • ลองเลือกใหม่","Duplicate or unclear • try again") }
            redraw()
        } }
    }
}
