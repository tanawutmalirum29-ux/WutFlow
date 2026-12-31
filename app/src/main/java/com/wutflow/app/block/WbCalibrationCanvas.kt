package com.wutflow.app.block

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** Frozen game-only preview from a stable accepted capture. Dragging edits a
 * rectangle in this View; it never sends a touch to the game. The exact
 * screenshot and normalized screen transform are retained together. */
internal class WbCalibrationCanvas(
    context:Context, private val preview:WbPreview, private val regions:MutableMap<WbRegion,WbRect>,
    private val selected:()->WbRegion, private val changed:()->Unit, private val editable:Boolean=true
):View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val fitted=RectF()
    private var startX=0f
    private var startY=0f
    private var drawing=false
    private var drag:WbRect?=null
    init { contentDescription="WB แก้กรอบพื้นที่เกมจากภาพจริง";isClickable=true }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        val b=preview.bitmap
        if(b.isRecycled || w<=0 || h<=0){fitted.setEmpty();return}
        val scale=min(w/b.width.toFloat(),h/b.height.toFloat())
        val dw=b.width*scale;val dh=b.height*scale
        fitted.set((w-dw)/2,(h-dh)/2,(w+dw)/2,(h+dh)/2)
    }
    private fun viewRect(area:WbRect):RectF {
        val v=preview.capture.geometry.viewport
        fun x(x:Double)=fitted.left+((x-v.left)/v.width*fitted.width()).toFloat()
        fun y(y:Double)=fitted.top+((y-v.top)/v.height*fitted.height()).toFloat()
        return RectF(x(area.left),y(area.top),x(area.right),y(area.bottom))
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)
        if(preview.bitmap.isRecycled || fitted.isEmpty)return
        paint.reset();paint.isFilterBitmap=true
        canvas.drawBitmap(preview.bitmap,null,fitted,paint)
        val shown=regions.toMutableMap()
        if(drag!=null)shown[selected()]=requireNotNull(drag)
        for((kind,area) in shown) {
            val rect=viewRect(area)
            val active=kind==selected()
            paint.style=Paint.Style.STROKE;paint.strokeWidth=if(active)3f else 1.5f
            paint.color=if(active)Color.YELLOW else Color.CYAN
            canvas.drawRect(rect,paint)
            if(kind==WbRegion.BOARD)for(i in 1..7){
                val x=rect.left+rect.width()*i/8f
                val y=rect.top+rect.height()*i/8f
                canvas.drawLine(x,rect.top,x,rect.bottom,paint)
                canvas.drawLine(rect.left,y,rect.right,y,paint)
            }
            paint.style=Paint.Style.FILL;paint.textSize=12*resources.displayMetrics.scaledDensity
            canvas.drawText(kind.name,rect.left+2,rect.top+paint.textSize,paint)
        }
        if(WbRegion.BOARD !in shown)preview.proposal?.let{
            paint.style=Paint.Style.STROKE;paint.strokeWidth=2f;paint.color=Color.MAGENTA
            canvas.drawRect(viewRect(it),paint)
        }
        preview.bubble?.let{
            paint.color=Color.RED;paint.style=Paint.Style.STROKE;paint.strokeWidth=2f
            canvas.drawRect(viewRect(it),paint)
        }
    }
    private fun area(x:Float,y:Float):WbRect? {
        if(fitted.isEmpty)return null
        val x0=((min(startX,x)-fitted.left)/fitted.width()).coerceIn(0f,1f).toDouble()
        val y0=((min(startY,y)-fitted.top)/fitted.height()).coerceIn(0f,1f).toDouble()
        val x1=((max(startX,x)-fitted.left)/fitted.width()).coerceIn(0f,1f).toDouble()
        val y1=((max(startY,y)-fitted.top)/fitted.height()).coerceIn(0f,1f).toDouble()
        val relative=WbRect(x0,y0,x1,y1)
        return if(relative.valid)preview.capture.geometry.viewport.within(relative) else null
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(!editable)return false
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN -> {
                if(!fitted.contains(event.x,event.y))return false
                parent?.requestDisallowInterceptTouchEvent(true)
                startX=event.x;startY=event.y;drawing=true;drag=null;return true
            }
            MotionEvent.ACTION_MOVE -> if(drawing){drag=area(event.x,event.y);invalidate();return true}
            MotionEvent.ACTION_UP -> if(drawing){
                area(event.x,event.y)?.let{regions[selected()]=it}
                drawing=false;drag=null;parent?.requestDisallowInterceptTouchEvent(false)
                invalidate();changed();performClick();return true
            }
            MotionEvent.ACTION_CANCEL -> {drawing=false;drag=null;parent?.requestDisallowInterceptTouchEvent(false);invalidate();return true}
        }
        return false
    }
    override fun performClick():Boolean {super.performClick();return true}
}
