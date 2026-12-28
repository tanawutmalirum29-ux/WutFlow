package com.wutflow.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Four measured corners, clockwise from the top. The anchor is a position, not a command to tap it. */
object WheatGrid {
    val tile = CalibrationQuad(listOf(
        CalibrationPoint(382031,669444), // (489,482) on 1280×720
        CalibrationPoint(445313,734722), // (570,529)
        CalibrationPoint(384375,794444), // (492,572)
        CalibrationPoint(320313,723611)  // (410,521)
    ))

    private val grid = FieldGrid(tile)
    fun point(width: Int,height: Int,col: Int,row: Int, field: FieldGrid = grid): OverlayPoint {
        val p = field.at(col.toDouble(),row.toDouble())
        return OverlayPoint((p.x*width.toDouble()/1_000_000).roundToInt(),(p.y*height.toDouble()/1_000_000).roundToInt())
    }

    fun route(w: Int,h: Int,field: FieldGrid = grid,ripe: (Int,Int) -> Boolean): List<OverlayPoint> {
        if (abs(w.toDouble()/h/(1280.0/720.0)-1) > .04) return emptyList()
        val points = ArrayList<OverlayPoint>()
        var reverse = false
        for (row in -14..14) {
            val line = ArrayList<OverlayPoint>()
            for (col in -14..14) {
                val p = point(w,h,col,row,field)
                if (p.x !in w/8 until w*7/8 || p.y !in h*13/100 until h*85/100 || !ripe(p.x,p.y)) continue
                // Check a cross inside this diamond. Empty neighbors must stay out of the path.
                val dx = max(1,w/80)
                val dy = max(1,h/72)
                val votes = listOf(ripe(p.x-dx,p.y),ripe(p.x+dx,p.y),ripe(p.x,p.y-dy),ripe(p.x,p.y+dy))
                if (votes.count { it } >= 3) line.add(p)
            }
            if (line.isNotEmpty()) {
                if (reverse) line.reverse()
                points += line
                reverse = !reverse
            }
        }
        return points.take(22)
    }
}
