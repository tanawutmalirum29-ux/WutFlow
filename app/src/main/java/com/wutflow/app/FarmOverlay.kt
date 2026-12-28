package com.wutflow.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.roundToInt

/** The map is normally pass-through. Only the explicit cell picker accepts a touch. */
@SuppressLint("ViewConstructor", "RtlHardcoded")
internal class FarmOverlay(
    context: Context, private val manager: WindowManager,
    private val viewport: LivePlotViewport, private val thai: Boolean,
    private val picked: (FarmCell?) -> Unit
) : View(context) {
    private val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
    private val window = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        title = "WutFlow Farm Grid"
        alpha = .53f
    }
    private var plan: FarmPlan? = null
    private var reading: FarmReading? = null
    private var crops=emptyMap<FarmCell,CropRecord>()
    private var ripe = emptySet<Int>()
    private var soil = emptySet<Int>()
    private val location = IntArray(2)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val density = resources.displayMetrics.density
    private val guide = DashPathEffect(floatArrayOf(5*density, 4*density), 0f)
    private var fieldCells = emptyList<FarmCell>()
    private val dw = viewport.displayWidth
    private val dh = viewport.displayHeight
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var selection = emptySet<FarmCell>()
    private var preview: Pair<FarmCell,FarmObject>? = null
    private var picking = false
    private val expire = Runnable { if (picking) picked(null) }

    var rangePicked: ((Set<FarmCell>) -> Unit)? = null
    private var downCell: FarmCell? = null
    private var dragCells = emptySet<FarmCell>()

    fun show(selecting: Boolean,opacity: Int = 50) {
        val alpha = if (selecting) .78f else opacity.coerceIn(20,70)/100f
        if (picking == selecting && parent != null && window.alpha==alpha) return
        dragCells=emptySet()
        picking = selecting
        removeCallbacks(expire)
        window.flags = if (picking) flags else flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        window.alpha = alpha
        if (parent == null) manager.addView(this, window) else manager.updateViewLayout(this, window)
        if (picking) postDelayed(expire, 12000)
        invalidate()
    }

    fun hide() {
        removeCallbacks(expire)
        picking = false
        if (parent != null) runCatching { manager.removeViewImmediate(this) }
    }

    fun preview(item: Pair<FarmCell,FarmObject>?, cells: Set<FarmCell>) {
        if (preview == item && selection == cells) return
        selection = cells
        preview = item
        invalidate()
    }

    fun update(plan: FarmPlan, reading: FarmReading?, ripe: Set<Int>, soil: Set<Int>,survey: SurveyFrame?=null) {
        val current=survey?.current.orEmpty()
        if (crops===current && this.plan === plan && this.reading == reading && this.ripe == ripe && this.soil == soil) return
        if (this.plan?.field != plan.field) {
            val grid = plan.field
            fieldCells = (grid.top..grid.bottom).flatMap { row ->
                (grid.left..grid.right).map { col -> FarmCell(col,row) }
            }
        }
        crops=current
        this.plan = plan
        this.reading = reading
        this.ripe = ripe
        this.soil = soil
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!picking) return false
        fun cellAtPointer(): FarmCell? {
            val farm=plan ?: return null
            val camera=reading?.takeIf { it.ready }?.pose ?: return null
            val point=viewport.fromScreen(event.rawX.roundToInt(),event.rawY.roundToInt())
            return if (farm.game.contains(point)) farm.cellAt(point,camera) else null
        }
        fun range(): Set<FarmCell> {
            if (rangePicked==null) return emptySet()
            return FarmSelection.rectangle(downCell,cellAtPointer())
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(expire)
                postDelayed(expire,20000)
                downX=event.rawX
                downY=event.rawY
                downCell=cellAtPointer()
                moved=false
            }
            MotionEvent.ACTION_POINTER_DOWN -> { moved=true; downCell=null }
            MotionEvent.ACTION_MOVE -> if (abs(event.rawX-downX)>slop || abs(event.rawY-downY)>slop) {
                moved=true
                dragCells=range()
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> picked(null)
            MotionEvent.ACTION_UP -> {
                val batch=if (moved) range() else emptySet()
                dragCells=emptySet()
                invalidate()
                if (batch.isNotEmpty()) rangePicked?.invoke(batch)
                else picked(if (!moved && downCell!=null) cellAtPointer()?.takeIf { it==downCell } else null)
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val farm = plan ?: return
        val state = reading ?: return
        if (!state.drawable) return
        val pose = state.pose ?: return
        getLocationOnScreen(location)
        canvas.save()
        canvas.translate(-location[0].toFloat(), -location[1].toFloat())
        fun px(p: CalibrationPoint) = (p.x * dw.toFloat() / 1e6f)
        fun py(p: CalibrationPoint) = (p.y * dh.toFloat() / 1e6f)
        fun at(c: Double, r: Double) = pose.project(farm.field.at(c,r))
        fun line(a: CalibrationPoint, b: CalibrationPoint) =
            canvas.drawLine(px(a),py(a),px(b),py(b),pen)
        fun polygon(q: CalibrationQuad) {
            path.reset()
            for ((i,p) in q.corners.withIndex()) {
                val s = pose.project(p)
                if (i == 0) path.moveTo(px(s),py(s)) else path.lineTo(px(s),py(s))
            }
            path.close()
            canvas.drawPath(path,pen)
        }
        fun drawObject(cell: FarmCell,item: FarmObject) {
            if (item.shape.isEmpty()) polygon(item.footprint(farm.field,cell))
            else for (p in item.cells(cell)) polygon(farm.field.cell(p.col,p.row))
        }
        val clip = farm.game.pixels(dw,dh)
        canvas.clipRect(clip.x,clip.y,clip.x+clip.width,clip.y+clip.height)
        val corners = farm.game.outline.corners.map { farm.cellAt(it,pose) }
        val left = corners.minOf { it.col }-1
        val right = corners.maxOf { it.col }+1
        val top = corners.minOf { it.row }-1
        val bottom = corners.maxOf { it.row }+1
        pen.style = Paint.Style.STROKE
        pen.color = Color.WHITE
        pen.alpha = if (picking) 220 else 116
        pen.strokeWidth = density
        for (c in left..right) line(at(c+.5,top.toDouble()), at(c+.5,bottom.toDouble()))
        for (r in top..bottom) line(at(left.toDouble(),r+.5), at(right.toDouble(),r+.5))
        farm.alignment?.let { marks ->
            pen.color = Color.rgb(255,216,89)
            pen.strokeWidth = 2.5f*density
            polygon(marks.fence)
            polygon(marks.tile)
        }
        val tint = if (state.zoomOK) Color.rgb(28,255,207) else Color.rgb(255,158,51)
        pen.color = tint
        pen.strokeWidth = 3*density
        polygon(farm.field.outer)
        pen.style = Paint.Style.FILL
        pen.textAlign = Paint.Align.CENTER
        pen.textSize = 11*density
        for (cell in fieldCells) {
            val (c,r) = cell
            val i = farm.index(cell) ?: continue
            pen.color = crops[cell]?.let { cropColor(it.state) } ?: when (i) {
                in ripe -> Color.rgb(79,255,98)
                in soil -> Color.rgb(75,182,255)
                else -> tint
            }
            pen.alpha = if (cell in crops || i in ripe || i in soil) 158 else 42
            polygon(farm.field.cell(c,r))
            if (farm.owner(cell)==null) {
                val p = at(c.toDouble(),r.toDouble())
                pen.color = Color.BLACK
                canvas.drawText((i+1).toString(),px(p),py(p)+4*density,pen)
            }
        }
        for ((cell,record) in crops) {
            if (farm.index(cell)!=null) continue
            pen.color=cropColor(record.state)
            pen.alpha=158
            polygon(farm.field.cell(cell.col,cell.row))
        }
        for ((cell,item) in farm.places) {
            if (cell.col+item.columns < left || cell.col > right ||
                cell.row+item.rows < top || cell.row > bottom || cell == preview?.first) continue
            pen.style = Paint.Style.STROKE
            pen.strokeWidth = 2*density
            pen.color = if (item.anchor?.usable == true) Color.rgb(52,209,255) else Color.WHITE
            drawObject(cell,item)
            pen.style = Paint.Style.FILL
            val p = at(cell.col+(item.columns-1)/2.0,cell.row+(item.rows-1)/2.0)
            val title = item.label.name(thai)
            val x = px(p)
            val y = py(p)
            val radius = pen.measureText(title)/2 + 5*density
            pen.color = Color.rgb(9,40,36)
            canvas.drawRoundRect(x-radius,y-10*density,x+radius,y+10*density,6*density,6*density,pen)
            pen.color = Color.WHITE
            canvas.drawText(title,x,y+4*density,pen)
        }
        pen.style = Paint.Style.FILL
        pen.color = Color.argb(155,64,212,255)
        for (p in selection+dragCells) polygon(farm.field.cell(p.col,p.row))
        preview?.let { (cell,item) ->
            pen.style = Paint.Style.STROKE
            val geometry = AnchorGeometry.from(farm,cell,pose,dw,dh,item)
            fun outline(box: CropRegion,color: Int) {
                pen.color = color
                pen.strokeWidth = 1.4f*density
                canvas.drawRect(box.x.toFloat(),box.y.toFloat(),(box.x+box.width).toFloat(),
                    (box.y+box.height).toFloat(),pen)
            }
            if (geometry != null) {
                outline(geometry.context,Color.rgb(46,175,255))
                outline(geometry.subject,Color.rgb(255,211,32))
            }
            pen.strokeWidth = 3*density
            pen.color = Color.rgb(35,255,147)
            drawObject(cell,item)
        }
        fun drawBoard(box: BoardFrame, color: Int, dashed: Boolean) {
            path.reset()
            BoardGuide.corners(box,viewport).forEachIndexed { i,p ->
                if (i == 0) path.moveTo(px(p),py(p)) else path.lineTo(px(p),py(p))
            }
            path.close()
            pen.style = Paint.Style.STROKE
            pen.color = color
            pen.strokeWidth = density * if (dashed) 2f else 1.5f
            pen.pathEffect = if (dashed) guide else null
            canvas.drawPath(path,pen)
            pen.pathEffect = null
        }
        val target = state.reference
        val seen = state.visible
        if (state.boardMatched && seen != null && target != null) {
            drawBoard(seen,Color.CYAN,false)
            drawBoard(target.copy(cx=seen.cx,cy=seen.cy),Color.YELLOW,true)
        } else {
            val expected = state.pendingBoard ?: target?.transform(pose)
            if (expected != null) drawBoard(expected,Color.rgb(38,183,255),true)
        }
        canvas.restore()
    }
}
