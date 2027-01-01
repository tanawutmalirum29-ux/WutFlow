package com.wutflow.app.block

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/** Optional frozen screen annotation; capture stays paused while this view exists.
 * Not touchable, not focusable and below Android's untrusted touch opacity limit. */
internal class WbGuideOverlay(private val context:Context,private val manager:WindowManager,
    private val geometry:WbGeometry,regions:Map<WbRegion,WbRect>) {
    private val rectangles=regions.toMap()
    private val view=object:View(context){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            val xy=IntArray(2);getLocationOnScreen(xy)
            for((kind,rect) in rectangles){
                val r=RectF((rect.left*geometry.screenWidth-xy[0]).toFloat(),
                    (rect.top*geometry.screenHeight-xy[1]).toFloat(),
                    (rect.right*geometry.screenWidth-xy[0]).toFloat(),
                    (rect.bottom*geometry.screenHeight-xy[1]).toFloat())
                paint.color=if(kind==WbRegion.BOARD)Color.MAGENTA else Color.CYAN
                paint.style=Paint.Style.STROKE;paint.strokeWidth=4f*resources.displayMetrics.density
                canvas.drawRect(r,paint)
                if(kind==WbRegion.BOARD){
                    paint.strokeWidth=resources.displayMetrics.density
                    for(i in 1..7){
                        val x=r.left+r.width()*i/8f;val y=r.top+r.height()*i/8f
                        canvas.drawLine(x,r.top,x,r.bottom,paint);canvas.drawLine(r.left,y,r.right,y,paint)
                    }
                }
            }
        }
    }
    fun show():Boolean=runCatching {
        manager.addView(view,WindowManager.LayoutParams(-1,-1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT).apply{
            gravity=Gravity.TOP or Gravity.START
            alpha=.35f
        });true
    }.getOrDefault(false)
    fun hide(){runCatching{manager.removeViewImmediate(view)}}
}
