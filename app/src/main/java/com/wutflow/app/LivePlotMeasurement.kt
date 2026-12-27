package com.wutflow.app

import java.util.Locale
import kotlin.math.roundToInt

/** Full physical capture-display coordinates, with the actual overlay window origin. */
data class LivePlotViewport(
    val displayWidth: Int, val displayHeight: Int,
    val left: Int, val top: Int, val width: Int, val height: Int
) {
    init { require(displayWidth > 0 && displayHeight > 0 && width > 0 && height > 0) }

    fun pixel(point: CalibrationPoint): OverlayPoint = OverlayPoint(
        (point.x.toLong() * displayWidth / SCALE.toDouble()).roundToInt().coerceIn(0, displayWidth - 1),
        (point.y.toLong() * displayHeight / SCALE.toDouble()).roundToInt().coerceIn(0, displayHeight - 1)
    )

    fun fromScreen(x: Int, y: Int): CalibrationPoint {
        val minX = left.coerceIn(0, displayWidth - 1)
        val minY = top.coerceIn(0, displayHeight - 1)
        val maxX = (left + width - 1).coerceIn(minX, displayWidth - 1)
        val maxY = (top + height - 1).coerceIn(minY, displayHeight - 1)
        return CalibrationPoint(
            (x.coerceIn(minX, maxX).toLong() * SCALE / displayWidth.toDouble()).roundToInt(),
            (y.coerceIn(minY, maxY).toLong() * SCALE / displayHeight.toDouble()).roundToInt()
        )
    }

    fun local(point: CalibrationPoint): OverlayPoint {
        val p = pixel(point)
        return OverlayPoint(p.x - left, p.y - top)
    }

    fun clamp(quad: CalibrationQuad): CalibrationQuad = CalibrationQuad(quad.corners.map {
        val p = pixel(it)
        fromScreen(p.x, p.y)
    })

    fun defaultPlot(): CalibrationQuad {
        val cx = left + width / 2
        val cy = top + height / 2
        val dx = (width * .09f).roundToInt().coerceAtLeast(2)
        val dy = (height * .06f).roundToInt().coerceAtLeast(2)
        return CalibrationQuad(listOf(
            fromScreen(cx, cy - dy), fromScreen(cx + dx, cy),
            fromScreen(cx, cy + dy), fromScreen(cx - dx, cy)
        ))
    }

    companion object { const val SCALE = 1_000_000 }
}

data class LivePlotMeasurement(val viewport: LivePlotViewport, val quad: CalibrationQuad,
                               val rows: Int = 1, val columns: Int = 1) {
    val points: List<OverlayPoint> get() = quad.corners.map(viewport::pixel)
    val left: Int get() = points.minOf { it.x }
    val top: Int get() = points.minOf { it.y }
    val width: Int get() = points.maxOf { it.x } - left
    val height: Int get() = points.maxOf { it.y } - top
    val valid: Boolean get() = CalibrationGeometry.valid(quad) && width > 0 && height > 0 &&
        rows in 1..20 && columns in 1..20 && rows*columns <= CalibrationGeometry.MAX_GRID_POINTS

    fun group(id: String,name: String): CalibrationGroup {
        require(valid)
        val group = CalibrationGroup(id,name,quad,rows=rows,columns=columns)
        return group.copy(pathKind=CalibrationPathKind.SERPENTINE,path=CalibrationGeometry.serpentine(group))
    }

    fun area(): HarvestArea {
        val group = group("debug","Live")
        return HarvestArea.field(group,group.name,viewport.displayWidth.toDouble()/viewport.displayHeight)
    }

    private fun fraction(value: Int) = String.format(Locale.US, "%.6f", value / LivePlotViewport.SCALE.toDouble())

    fun description(thai: Boolean): String = buildString {
        append(if (thai) "จอจริง " else "Screen ")
        append(viewport.displayWidth).append(" × ").append(viewport.displayHeight).append(" px\n")
        append(if (thai) "กรอบ (กว้าง × สูง) " else "Bounds (W × H) ")
        append(width).append(" × ").append(height).append(" px\n")
        points.forEachIndexed { index, p ->
            val norm = quad.corners[index]
            append(index + 1).append(": ").append(p.x).append(", ").append(p.y).append(" px")
            append("  (").append(fraction(norm.x)).append(", ").append(fraction(norm.y)).append(")\n")
        }
        if (!valid) append(if (thai) "กรอบทับซ้อนหรือเล็กเกินไป ปรับจุดก่อนบันทึก" else "Crossed or too-small outline: adjust before saving")
    }.trimEnd()

    /** No imagery, app data, or credentials in clipboard; only user-measured geometry. */
    fun json(): String = buildString {
        append("{\"viewport\":{\"widthPx\":").append(viewport.displayWidth)
        append(",\"heightPx\":").append(viewport.displayHeight).append("},")
        append("\"boundsPx\":{\"x\":").append(left).append(",\"y\":").append(top)
        append(",\"width\":").append(width).append(",\"height\":").append(height).append("},")
        append("\"valid\":").append(valid).append(",\"corners\":[")
        points.forEachIndexed { index, p ->
            if (index > 0) append(',')
            val norm = quad.corners[index]
            append("{\"index\":").append(index + 1).append(",\"xPx\":").append(p.x)
            append(",\"yPx\":").append(p.y).append(",\"xNormalized\":").append(fraction(norm.x))
            append(",\"yNormalized\":").append(fraction(norm.y))
            append(",\"xMillionths\":").append(norm.x).append(",\"yMillionths\":").append(norm.y).append('}')
        }
        append("],\"rows\":").append(rows).append(",\"columns\":").append(columns)
        append(",\"centers\":[")
        if (valid) group("debug","Live").path.forEachIndexed { i,s ->
            val px = viewport.pixel(s.point)
            if (i > 0) append(',')
            append("{\"order\":").append(i+1).append(",\"xPx\":").append(px.x)
            append(",\"yPx\":").append(px.y).append(",\"xMillionths\":").append(s.point.x)
            append(",\"yMillionths\":").append(s.point.y).append('}')
        }
        append("]}")
    }
}
