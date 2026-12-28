package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** All four measurements use the same stationary view. Only the final review starts capture. */
internal class FarmSetup(private val view: LivePlotViewport) {
    enum class Step { SCREEN, FENCE, TILE, FIELD, REVIEW }
    var step = Step.SCREEN
        private set
    private val start = view.fromScreen(view.left,view.top)
    private val end = view.fromScreen(view.left+view.width-1,view.top+view.height-1)
    private var game = GameBounds(start.x,start.y,end.x,end.y)
    private var fence: CalibrationQuad? = null
    private var tile: CalibrationQuad? = null
    private var field: CalibrationQuad? = null
    var plan: FarmPlan? = null
        private set
    private var manualCounts: Pair<Int,Int>? = null

    // Starting handles are only hints. The user measures all four outlines.
    fun outline(): CalibrationQuad {
        fun suggested(x: Double,y: Double,w: Double,h: Double): CalibrationQuad {
            fun pt(dx: Double,dy: Double) = CalibrationPoint(
                game.left+((x+dx)*(game.right-game.left)).roundToInt(),
                game.top+((y+dy)*(game.bottom-game.top)).roundToInt())
            return CalibrationQuad(listOf(pt(0.0,-h/2),pt(w/2,0.0),pt(0.0,h/2),pt(-w/2,0.0)))
        }
        return when (step) {
            Step.SCREEN -> game.outline
            Step.FENCE -> fence ?: suggested(.28,.31,.30,.27)
            Step.TILE -> tile ?: suggested(.58,.635,.075,.067)
            Step.FIELD -> field ?: suggested(.58,.635,.525,.469)
            Step.REVIEW -> requireNotNull(plan).field.outer
        }
    }

    fun guides() = when (step) {
        Step.SCREEN, Step.FENCE -> emptyList()
        Step.TILE -> listOfNotNull(fence)
        Step.FIELD -> listOfNotNull(fence,tile)
        Step.REVIEW -> emptyList()
    }

    fun counts(q: CalibrationQuad): Pair<Int,Int> {
        manualCounts?.let { return it }
        val reference = FarmPlan(FieldGrid(requireNotNull(tile)),aspect)
        val (a,b,c,d) = q.corners.map { reference.coordinates(it,FarmPose()) }
        return ((b.first+c.first-a.first-d.first)/2).roundToInt().coerceIn(1,20) to
            ((c.second+d.second-a.second-b.second)/2).roundToInt().coerceIn(1,20)
    }

    fun adjust(q: CalibrationQuad,dc: Int,dr: Int) {
        val (c,r) = counts(q)
        manualCounts = (c+dc).coerceIn(1,20) to (r+dr).coerceIn(1,20)
    }

    fun autoCount() { manualCounts = null }
    private val aspect = view.displayWidth.toDouble()/view.displayHeight

    fun back() {
        if (step != Step.SCREEN) step = Step.entries[step.ordinal-1]
    }

    fun advance(q: CalibrationQuad): Boolean {
        if (step!=Step.SCREEN && (!diamond(q) || !q.corners.all(game::contains))) return false
        when (step) {
            Step.SCREEN -> {
                val next = GameBounds.from(q) ?: return false
                if (next!=game) { fence=null; tile=null; field=null; autoCount() }
                game = next
            }
            Step.FENCE -> {
                val box = LivePlotMeasurement(view,q)
                if (box.width < 40 || box.height < 24) return false
                fence = q
            }
            Step.TILE -> {
                if (!FarmPlan(FieldGrid(q),aspect).usable) return false
                if (tile!=q) autoCount()
                tile = q
            }
            Step.FIELD -> {
                val (cols,rows) = counts(q)
                val marks = FarmAlignment(game,requireNotNull(fence),requireNotNull(tile),q)
                plan = fit(marks,cols,rows,view) ?: return false
                field = q
            }
            Step.REVIEW -> return false
        }
        step = Step.entries[step.ordinal+1]
        return true
    }

    companion object {
        fun diamond(q: CalibrationQuad) = FarmAlignment.diamond(q)

        /** Fit opposite long edges, then locate the original single cell within the large field.
         * This avoids multiplying a one-pixel error on the short edge across the whole farm. */
        fun fit(marks: FarmAlignment,columns: Int,rows: Int,view: LivePlotViewport): FarmPlan? {
            if (columns !in 1..20 || rows !in 1..20 || columns*rows !in 2..CalibrationGeometry.MAX_GRID_POINTS) return null
            val aspect = view.displayWidth.toDouble()/view.displayHeight
            val whole = FieldGrid(marks.field)
            fun at(c: Double,r: Double) = whole.at(c/columns-.5,r/rows-.5)
            fun tile(c: Int,r: Int) = CalibrationQuad(listOf(at(c.toDouble(),r.toDouble()),at(c+1.0,r.toDouble()),
                at(c+1.0,r+1.0),at(c.toDouble(),r+1.0)))
            val corner = FarmPlan(FieldGrid(tile(0,0)),aspect)
            if (!corner.usable) return null
            val (col,row) = corner.cellAt(FieldGrid(marks.tile).at(0.0,0.0),FarmPose())
            if (col !in 0 until columns || row !in 0 until rows) return null
            val grid = FieldGrid(tile(col,row),-row,rows-row-1,-col,columns-col-1)
            if (!grid.fits(view) || !grid.outer.corners.all(marks.game::contains)) return null
            val plan = FarmPlan(grid,aspect,alignment=marks)
            fun error(a: CalibrationQuad,b: CalibrationQuad) = a.corners.zip(b.corners).maxOf { (p,q) ->
                val u = plan.coordinates(p,FarmPose())
                val v = plan.coordinates(q,FarmPose())
                hypot(u.first-v.first,u.second-v.second)
            }
            if (error(marks.tile,grid.seed)>.38 || error(marks.field,grid.outer)>.38) return null
            // Reject a wrong count even if the seed happens to lie at the centre.
            val sample = FarmPlan(FieldGrid(marks.tile),aspect)
            if (!sample.usable) return null
            val (a,b,c,d) = grid.seed.corners.map { sample.coordinates(it,FarmPose()) }
            if (abs(b.first-a.first-1)>.23 || abs(d.second-a.second-1)>.23 ||
                abs(c.first-b.first)>.18 || abs(c.second-d.second)>.18) return null
            val (pen,plot) = plan.references
            if (pen.second.overlaps(pen.first,plot.first,plot.second)) return null
            return plan
        }
    }
}

internal object FarmSelection {
    fun rectangle(start: FarmCell?,end: FarmCell?): Set<FarmCell> {
        if (start==null || end==null) return emptySet()
        val width = abs(start.col.toLong()-end.col)+1
        val height = abs(start.row.toLong()-end.row)+1
        if (width>128 || height>128 || width*height>512) return emptySet()
        return buildSet {
            for (y in minOf(start.row,end.row)..maxOf(start.row,end.row))
                for (x in minOf(start.col,end.col)..maxOf(start.col,end.col)) add(FarmCell(x,y))
        }
    }
}
