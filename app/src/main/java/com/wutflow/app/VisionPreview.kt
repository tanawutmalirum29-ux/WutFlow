package com.wutflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.min

internal fun Identity.visionName(thai: Boolean) =
    MachineVision.describe(this,thai)

internal fun Detection.title(thai: Boolean): String {
    val name = label?.visionName(thai) ?: if (thai) "ไม่รู้จัก" else "Unknown"
    val number = id?.toString()?.padStart(3,'0') ?: "?"
    val evidence = when {
        score==0 -> ""
        state!=WheatVisualState.UNKNOWN -> if (thai) " · สี $score%" else " · pixels $score%"
        else -> if (thai) " · คล้าย $score%" else " · similarity $score%"
    }
    return "#$number  $name$evidence"
}

internal fun VisionScan.summary(thai: Boolean): String {
    fun n(state: WheatVisualState) = objects.count { it.state==state }
    val ripe = n(WheatVisualState.READY)
    val growing = n(WheatVisualState.GROWING)
    val soil = n(WheatVisualState.EMPTY)
    val unknown = objects.count { it.label==null }
    val tomatoes = objects.count { it.label?.kind==Place.TOMATO }
    val other = if (tomatoes==0) "" else if (thai) "   มะเขือเทศ $tomatoes" else "   Tomato $tomatoes"
    return if (thai) "พบ ${objects.size} บริเวณ · ไม่รู้จัก $unknown\nสุก $ripe   กำลังโต $growing   ดินว่าง $soil$other"
        else "${objects.size} regions · $unknown unknown\nRipe $ripe   Growing $growing   Empty $soil$other"
}

internal fun fieldColor(kind: Place?) = when (kind) {
    Place.RIPE -> Color.rgb(255,222,72)
    Place.SOIL -> Color.rgb(65,227,255)
    Place.TOMATO -> Color.rgb(255,103,165)
    else -> Color.rgb(89,221,225)
}

/** One frozen frame with its own annotations, or the world map when no pixels are supplied.
 * Never draws into the next input frame. */
@android.annotation.SuppressLint("ViewConstructor")
internal class VisionPreview(context: Context, private val atlas: ObjectAtlas,
                             private val scan: VisionScan? = null, image: HarvestFrame? = null) : View(context) {
    private val rect = RectF()
    private class Outline(shape: FieldShape) {
        val fill = Path()
        val edge = Path()
        val center: Int
        init {
            val cols = shape.columns
            val cells = shape.cells
            val meanX = cells.sumOf { it%cols }/cells.size
            val meanY = cells.sumOf { it/cols }/cells.size
            center = cells.minBy { val dx=it%cols-meanX; val dy=it/cols-meanY; dx*dx+dy*dy }
            fun line(x: Float,y: Float,x2: Float,y2: Float) {
                edge.moveTo(x,y)
                edge.lineTo(x2,y2)
            }
            for (c in cells) {
                val x = (c%cols).toFloat()
                val y = (c/cols).toFloat()
                fill.addRect(x,y,x+1,y+1,Path.Direction.CW)
                if (cells.binarySearch(c-1)<0) line(x,y,x,y+1)
                if (cells.binarySearch(c+1)<0) line(x+1,y,x+1,y+1)
                if (cells.binarySearch(c-cols)<0) line(x,y,x+1,y)
                if (cells.binarySearch(c+cols)<0) line(x,y+1,x+1,y+1)
            }
        }
    }
    private val outlines = scan?.objects?.map { it.shape?.let(::Outline) }
    private val bitmap = image?.let { Bitmap.createBitmap(it.rgb,it.w,it.h,Bitmap.Config.ARGB_8888) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scale = resources.displayMetrics.density
    private val boxes = if (scan==null) atlas.objects.map { it.world } else scan.objects.map { it.box }
    private val left = minOf(0.0,boxes.minOfOrNull { it.cx-it.width/2 } ?: 0.0)
    private val top = minOf(0.0,boxes.minOfOrNull { it.cy-it.height/2 } ?: 0.0)
    private val aspect = atlas.keys.firstOrNull()?.scene?.let { it.w.toDouble()/it.h } ?: (16.0/9)
    private val spanX = maxOf(1.0,boxes.maxOfOrNull { it.cx+it.width/2 } ?: 1.0)-left
    private val spanY = maxOf(1.0,boxes.maxOfOrNull { it.cy+it.height/2 } ?: 1.0)-top

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.rgb(17,39,34))
        val ratio = bitmap?.let { it.width.toFloat()/it.height } ?: (spanX/spanY*aspect).toFloat()
        val w = min(width.toFloat(),height*ratio)
        val h = w/ratio
        canvas.translate((width-w)/2,(height-h)/2)
        rect.set(0f,0f,w,h)
        bitmap?.let { canvas.drawBitmap(it,null,rect,paint) }
        paint.textSize = 11f*scale
        paint.isFakeBoldText = true
        for ((index,b) in boxes.withIndex()) {
            val obj = scan?.objects?.get(index)
            val item = if (scan==null) atlas.objects[index] else null
            val state = obj?.state ?: item?.state
            val id = (obj?.id ?: item?.id)?.toString() ?: "?"
            val color = if (obj?.label==null && item?.label==null) Color.WHITE
                else if (obj?.shape!=null || item?.label?.kind==Place.TOMATO) fieldColor(obj?.label?.kind ?: item?.label?.kind)
                else if (state==WheatVisualState.UNKNOWN) Color.rgb(89,221,225) else cropColor(state)
            val x = ((b.cx-b.width/2-left)*w/spanX).toFloat()
            val y = ((b.cy-b.height/2-top)*h/spanY).toFloat()
            var labelX = x
            var labelY = y
            val outline = outlines?.get(index)
            if (outline!=null && obj?.shape!=null && bitmap!=null) {
                val unit = w*obj.shape.step/bitmap.width
                canvas.save()
                canvas.scale(unit,unit)
                paint.style = Paint.Style.FILL
                paint.color = color
                paint.alpha = 46
                canvas.drawPath(outline.fill,paint)
                paint.style = Paint.Style.STROKE
                paint.color = Color.rgb(18,39,35)
                paint.strokeWidth = 3*scale/unit
                canvas.drawPath(outline.edge,paint)
                paint.color = color
                paint.strokeWidth = 1.6f*scale/unit
                canvas.drawPath(outline.edge,paint)
                canvas.restore()
                labelX = (outline.center%obj.shape.columns+.5f)*unit-paint.measureText(id)/2-3*scale
                labelY = (outline.center/obj.shape.columns+.5f)*unit+7*scale
            } else {
                rect.set(x,y,x+(b.width*w/spanX).toFloat(),y+(b.height*h/spanY).toFloat())
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2*scale
                paint.color = color
                canvas.drawRect(rect,paint)
            }
            paint.style = Paint.Style.FILL
            if (boxes.size>48) continue
            val baseline = maxOf(labelY,15*scale)
            canvas.drawRect(labelX,baseline-15*scale,labelX+paint.measureText(id)+7*scale,baseline,paint)
            paint.color = Color.rgb(16,32,28)
            canvas.drawText(id,labelX+3*scale,baseline-3*scale,paint)
        }
    }
}
