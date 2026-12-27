package com.wutflow.app

import kotlin.math.roundToInt

/** Assemble whole cells by moving one shared lattice edge at a time. Row and column zero
 * contain the measured seed. Skew at hand-placed corners is averaged, not compounded. */
data class FieldGrid(
    val seed: CalibrationQuad,
    val top: Int = 0, val bottom: Int = 0, val left: Int = 0, val right: Int = 0
) {
    val rows get() = bottom-top+1
    val columns get() = right-left+1

    fun at(col: Double,row: Double): CalibrationPoint {
        fun axis(a: Int,b: Int,c: Int,d: Int): Int {
            val u = (b-a+c-d)/2.0
            val v = (d-a+c-b)/2.0
            return ((a+b+c+d)/4.0 + col*u + row*v).roundToInt()
        }
        val (a,b,c,d) = seed.corners
        return CalibrationPoint(axis(a.x,b.x,c.x,d.x),axis(a.y,b.y,c.y,d.y))
    }

    internal fun bounds(l: Int,t: Int,r: Int,b: Int) = CalibrationQuad(listOf(
        at(l-.5,t-.5), at(r+.5,t-.5), at(r+.5,b+.5), at(l-.5,b+.5)
    ))
    val outer get() = bounds(left,top,right,bottom)
    fun cell(col: Int,row: Int) = bounds(col,row,col,row)

    // North-west and south-east change columns. North-east and south-west change rows.
    fun resize(edge: Int,delta: Int,view: LivePlotViewport): FieldGrid? {
        if (delta != 1 && delta != -1) return null
        val next = when (edge) {
            0 -> copy(left=left-delta)
            1 -> copy(top=top-delta)
            2 -> copy(right=right+delta)
            3 -> copy(bottom=bottom+delta)
            else -> return null
        }
        return next.takeIf { it.fits(view) }
    }

    fun fits(view: LivePlotViewport): Boolean {
        if (top > 0 || left > 0 || bottom < 0 || right < 0 ||
            rows !in 1..20 || columns !in 1..20 || rows*columns > CalibrationGeometry.MAX_GRID_POINTS ||
            !CalibrationGeometry.valid(seed) || !CalibrationGeometry.valid(outer)) return false
        return outer.corners.all { p ->
            val pos = view.local(p)
            pos.x in 0 until view.width && pos.y in 0 until view.height
        }
    }

    fun scaled(factor: Double, view: LivePlotViewport): FieldGrid? {
        if (factor !in 0.5..2.0) return null
        val anchor = at(0.0,0.0)
        val pose = FarmPose((1-factor)*anchor.x/1e6, (1-factor)*anchor.y/1e6, factor)
        val next = copy(seed = pose.project(seed))
        val m = LivePlotMeasurement(view, next.seed)
        return next.takeIf { it.fits(view) && m.width >= 32 && m.height >= 20 }
    }

    fun move(dx: Int,dy: Int,view: LivePlotViewport): FieldGrid {
        val bounds = outer.corners + seed.corners
        val start = view.fromScreen(view.left,view.top)
        val end = view.fromScreen(view.left+view.width-1,view.top+view.height-1)
        val loX = start.x-bounds.minOf { it.x }
        val hiX = end.x-bounds.maxOf { it.x }
        val loY = start.y-bounds.minOf { it.y }
        val hiY = end.y-bounds.maxOf { it.y }
        if (loX > hiX || loY > hiY) return this
        val shifted = CalibrationGeometry.translate(seed,dx.coerceIn(loX,hiX),dy.coerceIn(loY,hiY))
        return copy(seed=shifted).takeIf { it.fits(view) } ?: this
    }

    companion object {
        fun begin(seed: CalibrationQuad, view: LivePlotViewport): FieldGrid? {
            if (!CalibrationGeometry.valid(seed)) return null
            var grid = FieldGrid(seed)
            if (!grid.fits(view)) return null
            // The supplied plot is close to the bottom of the viewport. Grow upwards first.
            repeat(2) {
                grid = grid.resize(1,1,view) ?: grid.resize(3,1,view) ?: grid
                grid = grid.resize(0,1,view) ?: grid.resize(2,1,view) ?: grid
            }
            return grid
        }
    }
}
