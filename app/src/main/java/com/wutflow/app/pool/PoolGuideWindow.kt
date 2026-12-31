package com.wutflow.app.pool

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import kotlin.math.abs

/** Display-only surface. No input listener, accessibility actions or
 * injected touches. Remove the window on pause, expiry and session end. */
@SuppressLint("ViewConstructor")
internal class PoolGuideWindow(context:Context):View(context) {
    private val wm=requireNotNull(context.getSystemService(WindowManager::class.java))
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND }
    private val faces=Path()
    private val metrics=DisplayMetrics()
    private val offset=IntArray(2)
    private var shown:RouteDrawing?=null
    private var added=false
    private val expire=Runnable { hide() }
    @Volatile var recent=emptyList<RouteDrawing>()
        private set

    @Suppress("DEPRECATION")
    fun update(next:RouteDrawing?):Boolean {
        if (next==null) { hide(); return true }
        wm.defaultDisplay.getRealMetrics(metrics)
        val sx=metrics.widthPixels.toFloat()/next.width
        val sy=metrics.heightPixels.toFloat()/next.height
        if (abs(sx/sy-1f)>.012f) { hide(); return false }
        if (!added) {
            val params=LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT,
                LayoutParams.TYPE_APPLICATION_OVERLAY,LayoutParams.FLAG_NOT_TOUCHABLE or
                    LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    LayoutParams.FLAG_LAYOUT_NO_LIMITS,PixelFormat.TRANSLUCENT).apply {
                // Below Android 12's maximum obscuring opacity for pass-through.
                alpha=.65f
                gravity=Gravity.TOP or Gravity.LEFT
                if (Build.VERSION.SDK_INT>=28) layoutInDisplayCutoutMode=LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                if (Build.VERSION.SDK_INT>=30) setFitInsetsTypes(0)
                title="WP trajectory"
            }
            if (runCatching { wm.addView(this,params) }.isFailure) return false
            added=true
        }
        recent=if (next==shown) listOf(next) else listOfNotNull(next,shown)
        shown=next
        removeCallbacks(expire)
        postDelayed(expire,450)
        invalidate()
        return true
    }

    fun hide() {
        removeCallbacks(expire)
        shown=null
        recent=emptyList()
        if (added) {
            added=false
            runCatching { wm.removeViewImmediate(this) }
        }
    }

    override fun onDraw(canvas:Canvas) {
        val d=shown ?: return
        getLocationOnScreen(offset)
        canvas.save()
        canvas.translate(-offset[0].toFloat(),-offset[1].toFloat())
        canvas.scale(metrics.widthPixels.toFloat()/d.width,metrics.heightPixels.toFloat()/d.height)
        val t=d.table
        canvas.clipRect(t.l,t.t,t.r,t.b)
        // Keep the current disk faces visible even when the frozen line
        // or a measured trail runs straight through a moving ball.
        // Leave the fitted rim and the white highlight clear as well.
        // A projected destination circle can otherwise shift a stationary
        // dark disk by four pixels and invalidate the next aim frame.
        faces.rewind()
        for (ball in d.disks) {
            val p=GuideInk.pixel(t,ball.center)
            faces.addCircle(p.x.toFloat(),p.y.toFloat(),(ball.radius*t.h*1.55).toFloat(),Path.Direction.CW)
        }
        if (!faces.isEmpty) canvas.clipOutPath(faces)
        val width=GuideInk.width(t).toFloat()
        val dash=if (d.board!=null && d.rolls.isEmpty()) null else DashPathEffect(floatArrayOf(width*4,width*3),0f)
        GuideInk.segments(d) { a,b,color ->
            pen.color=color
            pen.strokeWidth=if (color==GuideInk.PREDICTED) width else width*.72f
            pen.pathEffect=if (color!=GuideInk.OBSERVED) dash else null
            canvas.drawLine(a.x.toFloat(),a.y.toFloat(),b.x.toFloat(),b.y.toFloat(),pen)
        }
        canvas.restore()
    }
}
