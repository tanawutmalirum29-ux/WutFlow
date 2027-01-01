package com.wutflow.app.pool

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import kotlin.math.abs

internal inline fun Paint.guideStroke(ink:Int,width:Float,draw:()->Unit) {
    color=GuideInk.outline(ink)
    strokeWidth=width*GuideInk.OUTLINE_SCALE
    draw()
    color=ink
    strokeWidth=width
    draw()
}

/** Draw a whole connected path in each pass. Outlining each short segment
 * separately would leave dark seams at the joins and restart every dash. */
internal class GuidePainter {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style=Paint.Style.STROKE
        strokeCap=Paint.Cap.ROUND
        strokeJoin=Paint.Join.ROUND
    }
    private val path=Path()
    private val gridPaint=Paint().apply {
        color=PoolFineGrid.INK
        alpha=(255*PoolFineGrid.OPACITY/GuideInk.WINDOW_OPACITY+.5f).toInt()
    }

    fun drawGrid(canvas:Canvas,grid:PoolFineGrid) {
        // A single winding fill keeps intersections at the same opacity.
        path.rewind()
        for (s in grid.strips) path.addRect(s.l.toFloat(),s.t.toFloat(),s.r.toFloat(),s.b.toFloat(),Path.Direction.CW)
        canvas.drawPath(path,gridPaint)
    }

    fun draw(canvas:Canvas,d:RouteDrawing) {
        d.fineGrid?.let { drawGrid(canvas,it) }
        val width=GuideInk.width(d.table).toFloat()
        val dash=if (d.board!=null && d.rolls.isEmpty() && !d.hasMotion) null
            else DashPathEffect(floatArrayOf(width*4,width*3),0f)
        val gapDash=DashPathEffect(floatArrayOf(width*2,width*2),0f)
        GuideInk.lines(d) { a,b,color ->
            pen.color=color
            pen.strokeWidth=GuideInk.strokeWidth(d.table,color).toFloat()
            val mark=color==GuideInk.SELECTED || color==GuideInk.SELECTED_POCKET
            if (!mark) pen.alpha=(255*GuideInk.OPACITY/GuideInk.WINDOW_OPACITY+.5f).toInt()
            pen.pathEffect=if(color==GuideInk.GAP)gapDash else if (color==GuideInk.SURVEY) DashPathEffect(floatArrayOf(width*1.5f,width*2.5f),0f) else if (mark || GuideInk.observed(color)) null else dash
            canvas.drawLine(a.x.toFloat(),a.y.toFloat(),b.x.toFloat(),b.y.toFloat(),pen)
        }
        pen.pathEffect=null
        var last:V?=null
        var ink=0
        fun flush() {
            if (last==null) return
            pen.guideStroke(ink,GuideInk.rimWidth(d.table).toFloat()) { canvas.drawPath(path,pen) }
        }
        GuideInk.pocketArcs(d) { a,b,color ->
            if (last!=a || ink!=color) {
                flush()
                path.rewind()
                path.moveTo(a.x.toFloat(),a.y.toFloat())
                ink=color
            }
            path.lineTo(b.x.toFloat(),b.y.toFloat())
            last=b
        }
        flush()
    }
}

/** Normally display-only. During an explicit pick, shrink this same window
 * to the measured cloth and wells. A drag or second finger is consumed too. */
@SuppressLint("ViewConstructor")
internal class PoolGuideWindow(context:Context):View(context) {
    private val wm=requireNotNull(context.getSystemService(WindowManager::class.java))
    private val painter=GuidePainter()
    private val faces=Path()
    private val metrics=DisplayMetrics()
    private val offset=IntArray(2)
    private var shown:RouteDrawing?=null
    private var added=false
    private val expire=Runnable { hide() }
    @Volatile private var history=emptyList<RouteDrawing>()
    @Volatile private var hiddenAt:Long?=null
    val recent:List<RouteDrawing> get() {
        val hidden=hiddenAt
        return if (hidden!=null && android.os.SystemClock.elapsedRealtime()-hidden>250) emptyList() else history
    }

    private var picking:Rect?=null
    private var tapped:((V)->Unit)?=null
    private val touch=ShotTouch(ViewConfiguration.get(context).scaledTouchSlop)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event:MotionEvent):Boolean {
        val tap=tapped ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touch.down(event.rawX,event.rawY)
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                for (i in 0 until event.historySize)
                    touch.move(event.getHistoricalX(i)+event.rawX-event.x,event.getHistoricalY(i)+event.rawY-event.y)
                touch.move(event.rawX,event.rawY)
                if (event.actionMasked==MotionEvent.ACTION_UP && touch.up())
                    tap(V(event.rawX.toDouble(),event.rawY.toDouble()))
            }
            else -> touch.cancel()
        }
        return true
    }

    @Suppress("DEPRECATION")
    fun update(next:RouteDrawing?,region:Rect?=null,onTap:((V)->Unit)?=null):Boolean {
        if (next==null) { hide(); return true }
        wm.defaultDisplay.getRealMetrics(metrics)
        val sx=metrics.widthPixels.toFloat()/next.width
        val sy=metrics.heightPixels.toFloat()/next.height
        if (abs(sx/sy-1f)>.012f) { hide(); return false }
        if (!added || picking!=region) {
            val params=LayoutParams(region?.width() ?: LayoutParams.MATCH_PARENT,region?.height() ?: LayoutParams.MATCH_PARENT,
                LayoutParams.TYPE_APPLICATION_OVERLAY,
                    (if (region==null) LayoutParams.FLAG_NOT_TOUCHABLE else LayoutParams.FLAG_NOT_TOUCH_MODAL) or
                    LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    LayoutParams.FLAG_LAYOUT_NO_LIMITS,PixelFormat.TRANSLUCENT).apply {
                // Below Android 12's maximum obscuring opacity for pass-through.
                x=region?.left ?: 0
                y=region?.top ?: 0
                alpha=GuideInk.WINDOW_OPACITY
                gravity=Gravity.TOP or Gravity.LEFT
                if (Build.VERSION.SDK_INT>=28) layoutInDisplayCutoutMode=LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                if (Build.VERSION.SDK_INT>=30) setFitInsetsTypes(0)
                title="WP trajectory"
            }
            if (runCatching {
                if (added) wm.updateViewLayout(this,params) else wm.addView(this,params)
            }.isFailure) { hide();return false }
            added=true
            picking=region
            touch.cancel()
        }
        tapped=onTap
        history=if (next==shown) listOf(next) else listOfNotNull(next,shown)
        hiddenAt=null
        shown=next
        removeCallbacks(expire)
        // The assist watchdog owns expiry while the player is picking.
        if (region==null) postDelayed(expire,450)
        invalidate()
        return true
    }

    fun hide() {
        removeCallbacks(expire)
        // A full-screen projection can still deliver the last painted frame.
        if (shown?.fineGrid!=null) hiddenAt=android.os.SystemClock.elapsedRealtime()
        else if (shown!=null) history=emptyList()
        shown=null
        picking=null
        tapped=null
        touch.cancel()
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
        val area=GuideInk.bounds(d)
        canvas.clipRect(area.l,area.t,area.r,area.b)
        // Keep the current disk faces visible even when the frozen line
        // or a measured trail runs straight through a moving ball.
        // Leave the fitted rim and the white highlight clear as well.
        // A projected destination circle can otherwise shift a stationary
        // dark disk by four pixels and invalidate the next aim frame.
        faces.rewind()
        for (ball in d.disks) {
            val p=GuideInk.pixel(t,ball.center)
            faces.addCircle(p.x.toFloat(),p.y.toFloat(),(ball.radius*t.h*GuideInk.FACE_CLEARANCE).toFloat(),Path.Direction.CW)
        }
        if (!faces.isEmpty) canvas.clipOutPath(faces)
        painter.draw(canvas,d)
        canvas.restore()
    }
}
