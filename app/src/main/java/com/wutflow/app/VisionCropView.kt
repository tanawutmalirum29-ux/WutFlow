package com.wutflow.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/** The file picker grants read access only. Draw in view space, copy from untouched image pixels. */
internal class VisionCropView(context: Context, private val frame: HarvestFrame) : View(context) {
    private val bitmap = Bitmap.createBitmap(frame.rgb,frame.w,frame.h,Bitmap.Config.ARGB_8888)
    private val bounds = RectF()
    private val selection = Rect()
    private var startX = 0
    private var startY = 0
    private val line = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2*resources.displayMetrics.density
        color = Color.CYAN
    }

    override fun onSizeChanged(w: Int,h: Int,oldw: Int,oldh: Int) {
        val scale = minOf(w.toFloat()/frame.w,h.toFloat()/frame.h)
        val left = (w-frame.w*scale)/2
        val top = (h-frame.h*scale)/2
        bounds.set(left,top,w-left,h-top)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawBitmap(bitmap,null,bounds,null)
        if (!selection.isEmpty) {
            canvas.save()
            canvas.translate(bounds.left,bounds.top)
            canvas.scale(bounds.width()/frame.w,bounds.height()/frame.h)
            canvas.drawRect(selection,line)
            canvas.restore()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = ((event.x-bounds.left)*frame.w/bounds.width()).roundToInt().coerceIn(0,frame.w)
        val y = ((event.y-bounds.top)*frame.h/bounds.height()).roundToInt().coerceIn(0,frame.h)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = x; startY = y; selection.setEmpty()
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP -> {
                selection.set(minOf(startX,x),minOf(startY,y),maxOf(startX,x),maxOf(startY,y))
                if (event.actionMasked == MotionEvent.ACTION_UP) parent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> selection.setEmpty()
        }
        invalidate()
        return true
    }

    fun crop(): HarvestFrame? {
        val w = selection.width()
        val h = selection.height()
        if (w < 12 || h < 12) return null
        val pixels = IntArray(w*h)
        for (y in 0 until h) {
            val from = (y+selection.top)*frame.w+selection.left
            frame.rgb.copyInto(pixels,y*w,from,from+w)
        }
        return HarvestFrame(w,h,pixels)
    }

    fun clear() { selection.setEmpty(); invalidate() }
    fun release() = bitmap.recycle()
}
