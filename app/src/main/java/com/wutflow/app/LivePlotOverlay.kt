package com.wutflow.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Single tile or connected field grid. A single uninteractive translucent outline and four
 * small draggable buttons are the only windows: no full-display touch catcher.
 * Actual app input is never inspected, intercepted, or synthesized.
 */
internal class LivePlotOverlay(
    private val context: Context,
    private val windowManager: WindowManager,
    private val changed: () -> Unit
) {
    private var viewport = currentViewport()
    private var quad = viewport.defaultPlot()
    private var grid: FieldGrid? = null
    val tiled get() = grid != null
    private var checks: Set<Int> = emptySet()
    private var soil: Set<Int> = emptySet()
    private var outline: View? = null
    private var interactive = true
    private data class Handle(val view: TextView, val layout: WindowManager.LayoutParams)
    private val handles = mutableListOf<Handle>()

    private fun dp(value: Int) = (context.resources.displayMetrics.density * value).roundToInt().coerceAtLeast(1)

    fun measurement() = LivePlotMeasurement(viewport,quad,grid?.rows ?: 1,grid?.columns ?: 1)

    fun showDetected(indices: Set<Int>, empty: Set<Int> = emptySet()) {
        checks = indices
        soil = empty
        outline?.invalidate()
    }

    fun beginGrid(measured: Boolean = false): Boolean {
        val preset = if (measured && kotlin.math.abs(viewport.displayWidth.toDouble()/viewport.displayHeight-1280.0/720.0) < .07)
            WheatGrid.tile else quad
        return applyGrid(FieldGrid.begin(preset,viewport))
    }

    private fun applyGrid(next: FieldGrid?): Boolean {
        if (next == null) return false
        grid = next
        quad = next.outer
        showDetected(emptySet())
        refreshAll()
        return true
    }

    fun field() = grid
    fun scale(factor: Double) = applyGrid(grid?.scaled(factor, viewport))
    fun restore(field: FieldGrid) = applyGrid(field.takeIf { it.fits(viewport) })

    fun resize(edge: Int,delta: Int) = applyGrid(grid?.resize(edge,delta,viewport))

    fun single() {
        quad = grid?.seed ?: quad
        grid = null
        showDetected(emptySet())
        refreshAll()
    }

    private fun align() {
        val prior = grid
        if (prior != null && prior.fits(viewport)) return
        if (prior != null) single()
        quad = viewport.clamp(quad)
    }

    fun isAttached(): Boolean = outline?.isAttachedToWindow == true &&
        handles.size == 4 && handles.all { it.view.isAttachedToWindow }

    fun reset() {
        grid = null
        showDetected(emptySet())
        quad = viewport.defaultPlot()
        refreshAll()
    }

    fun rebuild() {
        val mode = interactive
        hide()
        show(mode)
    }

    fun show(allowDragging: Boolean = true) {
        if (outline != null && interactive == allowDragging) return
        if (outline != null) hide()
        interactive = allowDragging
        val next = currentViewport()
        viewport = next
        align()
        val surface = object : View(context) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val path = Path()
            init {
                isClickable = false
                isFocusable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val points = quad.corners.map(viewport::local)
                if (points.size != 4) return
                val tint = if (measurement().valid) Color.rgb(50, 255, 222) else Color.rgb(255, 177, 42)
                path.reset()
                path.moveTo(points[0].x.toFloat(), points[0].y.toFloat())
                for (i in 1..3) path.lineTo(points[i].x.toFloat(), points[i].y.toFloat())
                path.close()
                paint.style = Paint.Style.FILL
                paint.color = tint
                paint.alpha = 40
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.STROKE
                paint.alpha = 255
                paint.strokeWidth = dp(3).toFloat()
                canvas.drawPath(path, paint)
                grid?.let { field ->
                    paint.textAlign = Paint.Align.CENTER
                    paint.textSize = dp(12).toFloat()
                    for (row in field.top..field.bottom) for (col in field.left..field.right) {
                        val corners = field.cell(col,row).corners.map(viewport::local)
                        path.reset()
                        path.moveTo(corners[0].x.toFloat(),corners[0].y.toFloat())
                        for (i in 1..3) path.lineTo(corners[i].x.toFloat(),corners[i].y.toFloat())
                        path.close()
                        val center = viewport.local(field.at(col.toDouble(),row.toDouble()))
                        val localRow = row-field.top
                        val localCol = col-field.left
                        val index = localRow*field.columns + if (localRow%2==0) localCol else field.columns-1-localCol
                        if (index in checks || index in soil || (col==0 && row==0)) {
                            paint.style = Paint.Style.FILL
                            paint.color = when (index) {
                                in checks -> Color.rgb(59,255,90)
                                in soil -> Color.rgb(73,175,255)
                                else -> Color.rgb(255,182,29)
                            }
                            paint.alpha = 175
                            canvas.drawPath(path,paint)
                        }
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = dp(1).toFloat()
                        paint.color = tint
                        paint.alpha = 255
                        canvas.drawPath(path,paint)
                        val px = center.x.toFloat()
                        val py = center.y.toFloat()
                        paint.style = Paint.Style.FILL
                        paint.color = Color.BLACK
                        canvas.drawCircle(px,py,dp(10).toFloat(),paint)
                        paint.color = Color.WHITE
                        canvas.drawText((index+1).toString(),px,py+dp(4),paint)
                    }
                    paint.color = tint
                    paint.style = Paint.Style.STROKE
                }
                for ((index, p) in points.withIndex()) {
                    val h = handleCenter(index)
                    paint.strokeWidth = dp(2).toFloat()
                    canvas.drawLine(p.x.toFloat(), p.y.toFloat(), h.x.toFloat(), h.y.toFloat(), paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(p.x.toFloat(), p.y.toFloat(), dp(3).toFloat(), paint)
                    paint.style = Paint.Style.STROKE
                }
            }
        }
        outline = surface
        try {
            val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            // Android 12+ permits pass-through of TYPE_APPLICATION_OVERLAY only
            // below the platform obscuring-alpha threshold (.8 by default).
            val layout = layout(viewport.width, viewport.height, flags, "WutFlow Plot Outline", .45f)
            windowManager.addView(surface, layout)
            for (i in 0 until 4) addHandle(i)
            surface.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                alignToActualWindow(view)
            }
            surface.post { alignToActualWindow(surface) }
            changed()
        } catch (e: RuntimeException) {
            hide()
            throw e
        }
    }

    /** Immediately remove every calibration surface (also used before capture). */
    fun hide() {
        for (handle in handles.asReversed()) runCatching { windowManager.removeViewImmediate(handle.view) }
        handles.clear()
        outline?.let { runCatching { windowManager.removeViewImmediate(it) } }
        outline = null
    }

    private fun alignToActualWindow(view: View) {
        if (outline !== view || !view.isAttachedToWindow || view.width < 1 || view.height < 1) return
        val where = IntArray(2)
        view.getLocationOnScreen(where)
        val actual = viewport.copy(left = where[0], top = where[1], width = view.width, height = view.height)
        if (actual != viewport) {
            viewport = actual
            align()
            refreshAll()
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun layout(width: Int, height: Int, flags: Int, name: String, opacity: Float = 1f) =
        WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = 0
            y = 0
            title = name
            alpha = opacity
        }

    private fun handleSize(): Int = min(dp(32), min(viewport.width, viewport.height)).coerceAtLeast(1)

    /** Handles sit just outside the four actual vertices so a tiny plot's
     * corners remain separately draggable. The line ends at the true vertex. */
    private fun handleCenter(index: Int): OverlayPoint {
        val p = viewport.local(quad.corners[index])
        val shift = dp(20)
        val offset = when (index) {
            0 -> OverlayPoint(0, -shift)
            1 -> OverlayPoint(shift, 0)
            2 -> OverlayPoint(0, shift)
            else -> OverlayPoint(-shift, 0)
        }
        val size = handleSize()
        val x = (p.x + offset.x - size / 2).coerceIn(0, (viewport.width - size).coerceAtLeast(0))
        val y = (p.y + offset.y - size / 2).coerceIn(0, (viewport.height - size).coerceAtLeast(0))
        return OverlayPoint(x + size / 2, y + size / 2)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addHandle(index: Int) {
        val size = handleSize()
        val view = TextView(context).apply {
            text = (index + 1).toString()
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(Color.WHITE)
            contentDescription = "Plot corner " + (index + 1) + " • ลากจุดเพื่อปรับกรอบ"
            isClickable = true
            background = GradientDrawable().apply {
                setColor(Color.rgb(16, 81, 68))
                cornerRadius = dp(30).toFloat()
                setStroke(dp(2), Color.rgb(71, 255, 224))
            }
        }
        var downX = 0f
        var downY = 0f
        var anchor = viewport.pixel(quad.corners[index])
        var downGrid = grid
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downGrid = grid
                    downX = event.rawX
                    downY = event.rawY
                    anchor = viewport.pixel(quad.corners[index])
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    showDetected(emptySet())
                    val original = downGrid
                    if (original != null) {
                        val dx = ((event.rawX-downX)*1_000_000.0/viewport.displayWidth).roundToInt()
                        val dy = ((event.rawY-downY)*1_000_000.0/viewport.displayHeight).roundToInt()
                        applyGrid(original.move(dx,dy,viewport))
                        return@setOnTouchListener true
                    }
                    val next = viewport.fromScreen(anchor.x + (event.rawX - downX).roundToInt(),
                        anchor.y + (event.rawY - downY).roundToInt())
                    val corners = quad.corners.toMutableList()
                    corners[index] = next
                    quad = CalibrationQuad(corners.toList())
                    updateHandle(index)
                    outline?.invalidate()
                    changed()
                    true
                }
                MotionEvent.ACTION_UP -> { v.performClick(); true }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (interactive) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        val params = layout(size, size, flags, "WutFlow Plot Corner " + (index + 1))
        val center = handleCenter(index)
        params.x = center.x - size / 2
        params.y = center.y - size / 2
        handles += Handle(view, params)
        windowManager.addView(view, params)
    }

    private fun updateHandle(index: Int) {
        val handle = handles.getOrNull(index) ?: return
        val center = handleCenter(index)
        val size = handleSize()
        handle.layout.width = size
        handle.layout.height = size
        handle.layout.x = center.x - size / 2
        handle.layout.y = center.y - size / 2
        runCatching { windowManager.updateViewLayout(handle.view, handle.layout) }
    }

    private fun refreshAll() {
        handles.indices.forEach(::updateHandle)
        outline?.invalidate()
        changed()
    }

    private fun currentViewport(): LivePlotViewport {
        val real = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(real)
        val displayWidth = real.widthPixels.coerceAtLeast(1)
        val displayHeight = real.heightPixels.coerceAtLeast(1)
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return LivePlotViewport(displayWidth, displayHeight,
                metrics.bounds.left + insets.left, metrics.bounds.top + insets.top,
                (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1),
                (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1))
        }
        val app = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getMetrics(app)
        return LivePlotViewport(displayWidth, displayHeight, 0, 0,
            app.widthPixels.coerceAtLeast(1), app.heightPixels.coerceAtLeast(1))
    }
}
