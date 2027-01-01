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
import com.wutflow.app.block.control.WbAssistHint

/** Non-touchable advisory drawing. Temporarily invisible for a clean
 * compositor-fenced capture, retained as a view so an identical confirmed
 * hint can be restored without window recreation. */
internal class WbAssistGhostOverlay(context:Context,private val manager:WindowManager,hint:WbAssistHint){
    private var hint=hint
    private val geometry=hint.target.geometry
    private val view=object:View(context){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas);val xy=IntArray(2);getLocationOnScreen(xy)
            fun rect(r:WbRect)=RectF((r.left*geometry.screenWidth-xy[0]).toFloat(),(r.top*geometry.screenHeight-xy[1]).toFloat(),(r.right*geometry.screenWidth-xy[0]).toFloat(),(r.bottom*geometry.screenHeight-xy[1]).toFloat())
            val accent=if(hint.emptyFinish)Color.rgb(102,255,175)else Color.rgb(80,210,255)
            for(cell in hint.cells){
                val r=rect(cell);r.inset(r.width()*.055f,r.height()*.055f)
                paint.style=Paint.Style.FILL;paint.color=accent;paint.alpha=160;canvas.drawRoundRect(r,4f,4f,paint)
                paint.style=Paint.Style.STROKE;paint.alpha=255;paint.strokeWidth=3f*resources.displayMetrics.density;canvas.drawRoundRect(r,4f,4f,paint)
            }
            val src=rect(hint.source);paint.style=Paint.Style.STROKE;paint.strokeWidth=3f*resources.displayMetrics.density;paint.alpha=255;paint.color=accent
            canvas.drawRoundRect(src,8f,8f,paint)
        }
    }
    val visible get()=view.visibility==View.VISIBLE
    fun show():Boolean=runCatching{
        if(view.isAttachedToWindow){view.visibility=View.VISIBLE;view.invalidate();return@runCatching true}
        view.visibility=View.VISIBLE
        manager.addView(view,WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT).apply{gravity=Gravity.TOP or Gravity.START;alpha=.40f;title="WB placement hint"})
        true
    }.getOrDefault(false)
    fun update(next:WbAssistHint):Boolean {
        if(next.target.geometry!=geometry||!view.isAttachedToWindow)return false
        hint=next;return show()
    }
    fun suspendForCapture():Boolean=runCatching{view.visibility=View.INVISIBLE;view.invalidate();view.visibility==View.INVISIBLE}.getOrDefault(false)
    fun hide():Boolean=runCatching{manager.removeViewImmediate(view);!view.isAttachedToWindow}.getOrElse{!view.isAttachedToWindow}
}
