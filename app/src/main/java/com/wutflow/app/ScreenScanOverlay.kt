package com.wutflow.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/** Non-interactive, transient annotations. No click-through coordinates are exported. */
@SuppressLint("ViewConstructor", "RtlHardcoded")
internal class ScreenScanOverlay(context: Context,private val manager: WindowManager,private val thai: Boolean): View(context) {
    private val layout=WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT).apply {
        gravity=Gravity.TOP or Gravity.LEFT
        alpha=.55f
        title="WutFlow read-only screen scan"
    }
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
    private val at=IntArray(2)
    private var hits=emptyList<ScanMatch>()
    private var fw=1;private var fh=1;private var dw=1;private var dh=1
    fun update(matches: List<ScanMatch>,frameWidth: Int,frameHeight: Int,displayWidth: Int,displayHeight: Int) {
        hits=matches;fw=frameWidth;fh=frameHeight;dw=displayWidth;dh=displayHeight
        if(hits.isNotEmpty() && parent==null) manager.addView(this,layout)
        if(hits.isEmpty()) hide()
        invalidate()
    }
    fun hide() { if(parent!=null) runCatching { manager.removeViewImmediate(this) } }
    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(at)
        canvas.save();canvas.translate(-at[0].toFloat(),-at[1].toFloat())
        val sx=dw.toFloat()/fw;val sy=dh.toFloat()/fh
        val size=resources.displayMetrics.scaledDensity
        for(m in hits) {
            val b=m.box
            val l=b.x*sx;val t=b.y*sy;val r=b.right*sx;val bot=b.bottom*sy
            pen.style=Paint.Style.STROKE;pen.strokeWidth=2.5f*size;pen.color=Color.rgb(30, 255, 124)
            canvas.drawRect(l,t,r,bot,pen)
            pen.style=Paint.Style.FILL;pen.textSize=13*size
            val title=m.label.name(thai)+if(m.label.category=="crop" && m.label.state=="ripe")
                if(thai) " • โตเต็มที่" else " • ripe" else ""
            val textY=(t-4*size).coerceAtLeast(15*size)
            pen.color=Color.rgb(8,45,28)
            canvas.drawRect(l,textY-14*size,minOf(dw.toFloat(),l+pen.measureText(title)+8*size),textY+3*size,pen)
            pen.color=Color.WHITE
            canvas.drawText(title,l+4*size,textY,pen)
        }
        canvas.restore()
    }
}
