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
    var reference: CropRegion? = null
    var changed: ((CropRegion?) -> Unit)? = null
    fun box(): CropRegion? = if (selection.isEmpty) null else
        CropRegion(selection.left,selection.top,selection.width(),selection.height())
    var reviewMatches: List<ScanMatch> = emptyList()
        set(value) { field = value; invalidate() }
    fun select(region: CropRegion?) {
        if (region == null) selection.setEmpty() else selection.set(region.x,region.y,region.x+region.width,region.y+region.height)
        invalidate()
    }
    private val guide = android.graphics.DashPathEffect(floatArrayOf(10f,6f),0f)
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
        val sxAll = bounds.width()/frame.w; val syAll = bounds.height()/frame.h
        val names = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=12*resources.displayMetrics.scaledDensity; color=Color.WHITE }
        for (m in reviewMatches) {
            val b=m.box; val l=bounds.left+b.x*sxAll; val t=bounds.top+b.y*syAll
            line.color=Color.rgb(39,230,100); canvas.drawRect(l,t,bounds.left+b.right*sxAll,bounds.top+b.bottom*syAll,line)
            val title=m.label.name(true); val ty=(t+names.textSize).coerceAtMost(bounds.bottom)
            val bg=Paint().apply { color=0xcc16462a.toInt() }; canvas.drawRect(l,ty-names.textSize,l+names.measureText(title)+6,ty+3,bg)
            canvas.drawText(title,l+3,ty,names)
        }
        line.color=Color.CYAN
        if (!selection.isEmpty) {
            val sx = bounds.width()/frame.w
            val sy = bounds.height()/frame.h
            canvas.drawRect(bounds.left+selection.left*sx,bounds.top+selection.top*sy,
                bounds.left+selection.right*sx,bounds.top+selection.bottom*sy,line)
            reference?.let { ref ->
                val cx = bounds.left+selection.exactCenterX()*sx
                val cy = bounds.top+selection.exactCenterY()*sy
                line.color = Color.YELLOW
                line.pathEffect = guide
                canvas.drawRect(cx-ref.width*sx/2,cy-ref.height*sy/2,cx+ref.width*sx/2,cy+ref.height*sy/2,line)
                line.color = Color.CYAN
                line.pathEffect = null
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bounds.isEmpty || !isEnabled) return false
        val x = ((event.x-bounds.left)*frame.w/bounds.width()).roundToInt().coerceIn(0,frame.w)
        val y = ((event.y-bounds.top)*frame.h/bounds.height()).roundToInt().coerceIn(0,frame.h)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = x; startY = y; selection.setEmpty()
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP -> {
                selection.set(minOf(startX,x),minOf(startY,y),maxOf(startX,x),maxOf(startY,y))
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (selection.width() < 12 && selection.height() < 12) {
                        reviewMatches.filter { x in it.box.x..it.box.right && y in it.box.y..it.box.bottom }
                            .minByOrNull { it.box.w*it.box.h }?.let { b -> select(b.box.crop()) }
                    }
                    parent.requestDisallowInterceptTouchEvent(false)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                selection.setEmpty()
                parent.requestDisallowInterceptTouchEvent(false)
            }
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE) changed?.invoke(box())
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
