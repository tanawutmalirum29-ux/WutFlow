package com.wutflow.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class TeachingHit(val box: CropRegion, val name: String)

@SuppressLint("ViewConstructor")
internal class TeachingCanvas(
    context: Context,
    private val selection: TeachingSelection,
    private val hits: List<TeachingHit>,
    private val changed: (Boolean) -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0
    private var downY = 0
    private var cancelled = false
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density*2
    }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12*density
        color = Color.WHITE
    }

    override fun onDraw(canvas: Canvas) {
        for (hit in hits) {
            val b = hit.box
            line.color = 0xFF80F1DE.toInt()
            canvas.drawRect(b.x.toFloat(),b.y.toFloat(),(b.x+b.width).toFloat(),(b.y+b.height).toFloat(),line)
            val y = maxOf(b.y.toFloat(),label.textSize+6*density)
            val x = b.x.toFloat().coerceAtMost((width-label.measureText(hit.name)-8*density).coerceAtLeast(0f))
            solid.color = 0xE6163043.toInt()
            canvas.drawRoundRect(x,y-label.textSize-6*density,x+label.measureText(hit.name)+8*density,y,4*density,4*density,solid)
            canvas.drawText(hit.name,x+4*density,y-4*density,label)
        }
        val b = selection.box ?: return
        val l = b.x.toFloat()
        val t = b.y.toFloat()
        val r = (b.x+b.width).toFloat()
        val bottom = (b.y+b.height).toFloat()
        line.color = OverlayPanelViews.INK
        line.strokeWidth = density*4
        canvas.drawRect(l,t,r,bottom,line)
        line.color = OverlayPanelViews.ACCENT
        line.strokeWidth = density*2
        canvas.drawRect(l,t,r,bottom,line)
        for (i in 0..3) {
            val x = if (i%2 == 0) l else r
            val y = if (i < 2) t else bottom
            solid.color = OverlayPanelViews.INK
            canvas.drawCircle(x,y,6*density,solid)
            solid.color = OverlayPanelViews.ACCENT
            canvas.drawCircle(x,y,4*density,solid)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return true
        val x = event.x.roundToInt().coerceIn(0,width)
        val y = event.y.roundToInt().coerceIn(0,height)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelled = false
                downX = x
                downY = y
                selection.begin(x,y,(24*density).roundToInt())
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                cancelled = true
                selection.cancel()
            }
            MotionEvent.ACTION_MOVE -> if (!cancelled) selection.move(x,y,width,height)
            MotionEvent.ACTION_UP -> if (!cancelled) {
                if (abs(x-downX) <= slop && abs(y-downY) <= slop) {
                    selection.cancel()
                    val hit = hits.filter { x in it.box.x..(it.box.x+it.box.width) &&
                        y in it.box.y..(it.box.y+it.box.height) }.minByOrNull { it.box.width*it.box.height }
                    if (hit != null) {
                        selection.select(hit.box)
                        changed(true)
                    }
                } else {
                    selection.move(x,y,width,height)
                    if (selection.finish((12*density).roundToInt())) changed(false)
                }
            }
        }
        invalidate()
        // The game must never receive a partial drawing gesture, even after a cancelled multi-touch.
        return true
    }
}
