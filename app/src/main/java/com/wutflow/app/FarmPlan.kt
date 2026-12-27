package com.wutflow.app

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** Screen fractions. World space is the original locking frame and has no screen edges. */
internal data class FarmPose(val x: Double = 0.0, val y: Double = 0.0, val scale: Double = 1.0) {
    fun then(next: FarmPose) = FarmPose(x * next.scale + next.x, y * next.scale + next.y, scale * next.scale)
    fun inverse() = FarmPose(-x / scale, -y / scale, 1.0 / scale)
    fun project(p: CalibrationPoint) = CalibrationPoint(
        (p.x * scale + x * 1e6).roundToInt(), (p.y * scale + y * 1e6).roundToInt())
    fun project(q: CalibrationQuad) = CalibrationQuad(q.corners.map(::project))
    fun project(p: OverlayPoint, w: Int, h: Int) =
        OverlayPoint((p.x * scale + x * w).roundToInt(), (p.y * scale + y * h).roundToInt())

    fun area(base: HarvestArea): HarvestArea? {
        if (base.centers.isEmpty()) {
            // A free scan still searches the visible screen. The measured preset has a moving lattice.
            return if (base == HarvestArea.redfinger) base.copy(lattice = FieldGrid(project(WheatGrid.tile))) else base
        }
        val quad = project(base.quad)
        if (!CalibrationGeometry.valid(quad)) return null
        return base.copy(quad = quad, centers = base.centers.map(::project),
            tileWidth = base.tileWidth * scale, tileHeight = base.tileHeight * scale)
    }
}

internal data class FarmCell(val col: Int, val row: Int)
internal enum class Place(val th: String, val en: String) {
    PLOT("แปลง", "Plot"), HOUSE("บ้าน", "House"), BOARD("ป้าย", "Board"),
    MACHINE("เครื่องผลิต", "Machine"), PEN("คอกสัตว์", "Pen"), TREE("ต้นไม้", "Tree"),
    STORAGE("โกดัง", "Storage"), SHOP("ร้านค้า", "Shop"), ROAD("ทาง", "Path"),
    WATER("น้ำ", "Water"), OTHER("อื่น ๆ", "Other")
}

internal data class FarmPlan(
    val field: FieldGrid, val aspect: Double, val board: BoardFrame? = null,
    val places: Map<FarmCell, Place> = emptyMap()
) {
    // Use the same averaged basis as FieldGrid.at, including the measured skew.
    private val origin = field.at(0.0, 0.0)
    private val u = field.at(1.0, 0.0)
    private val v = field.at(0.0, 1.0)
    private val ux = (u.x - origin.x).toDouble()
    private val uy = (u.y - origin.y).toDouble()
    private val vx = (v.x - origin.x).toDouble()
    private val vy = (v.y - origin.y).toDouble()
    private val det = ux * vy - uy * vx
    val usable get() = abs(det) >= 250_000_000.0 && aspect in 1.01..4.0
    fun cellAt(point: CalibrationPoint, pose: FarmPose): FarmCell {
        val world = pose.inverse().project(point)
        val x = world.x - origin.x
        val y = world.y - origin.y
        return FarmCell(((vy * x - vx * y) / det).roundToInt(), ((ux * y - uy * x) / det).roundToInt())
    }

    fun index(cell: FarmCell): Int? {
        if (cell.col !in field.left..field.right || cell.row !in field.top..field.bottom) return null
        val row = cell.row - field.top
        return row * field.columns + if (row % 2 == 0) cell.col - field.left else field.right - cell.col
    }

    fun mark(cell: FarmCell, place: Place?): FarmPlan? {
        if (!cell.allowed()) return null
        val next = if (place == null) places - cell else places + (cell to place)
        return if (next.size > MAX_PLACES) null else copy(places = next)
    }

    /** Numbered cells and marks appear in MediaProjection. Do not track their text as landmarks. */
    fun labelMask(pose: FarmPose, w: Int, h: Int): BooleanArray {
        val mask = BooleanArray(w*h)
        fun exclude(col: Int, row: Int, width: Int, height: Int) {
            val p = pose.project(field.at(col.toDouble(),row.toDouble()))
            val x = (p.x*w.toDouble()/1e6).roundToInt()
            val y = (p.y*h.toDouble()/1e6).roundToInt()
            val left = maxOf(x-width,0)
            val right = minOf(x+width+1,w)
            if (left >= right) return
            for (j in maxOf(y-height,0)..minOf(y+height,h-1)) mask.fill(true,j*w+left,j*w+right)
        }
        for (row in field.top..field.bottom) for (col in field.left..field.right) exclude(col,row,h/32,h/36)
        for (cell in places.keys) exclude(cell.col,cell.row,h/8,h/20)
        return mask
    }

    val hasObstruction get() = places.any { (cell, place) -> index(cell) != null && place != Place.PLOT }

    /** Private map metadata only. This is separate from transferable screen calibrations and paths. */
    fun encode(): String {
        val ref = requireNotNull(board)
        return JSONObject().put("version", 1).put("aspect", aspect)
            .put("seed", JSONArray(field.seed.corners.map { JSONArray(listOf(it.x, it.y)) }))
            .put("bounds", JSONArray(listOf(field.top, field.bottom, field.left, field.right)))
            .put("board", JSONArray(listOf(ref.cx, ref.cy, ref.width, ref.height)))
            .put("places", JSONArray(places.map { (cell, place) -> JSONArray(listOf(cell.col, cell.row, place.name)) }))
            .toString()
    }

    companion object {
        const val MAX_PLACES = 512
        private fun FarmCell.allowed() = col in -1000..1000 && row in -1000..1000
        fun decode(data: String?): FarmPlan? {
            if (data == null || data.length > 32_768) return null
            return runCatching {
                val json = JSONObject(data)
                require(json.getInt("version") == 1)
                val seed = json.getJSONArray("seed")
                val quad = CalibrationQuad(List(4) { i ->
                    val p = seed.getJSONArray(i)
                    CalibrationPoint(p.getInt(0), p.getInt(1))
                })
                val box = json.getJSONArray("bounds")
                val field = FieldGrid(quad, box.getInt(0), box.getInt(1), box.getInt(2), box.getInt(3))
                require(field.fits(LivePlotViewport(4096, 4096, 0, 0, 4096, 4096)))
                val b = json.getJSONArray("board")
                val board = BoardFrame(b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3))
                require(board.cx in -100.0..100.0 && board.cy in -100.0..100.0 &&
                    board.width in .005..1.0 && board.height in .01..2.0)
                val array = json.getJSONArray("places")
                require(array.length() <= MAX_PLACES)
                val places = (0 until array.length()).associate {
                    val a = array.getJSONArray(it)
                    val cell = FarmCell(a.getInt(0), a.getInt(1))
                    require(cell.allowed())
                    cell to Place.valueOf(a.getString(2))
                }
                FarmPlan(field, json.getDouble("aspect"), board, places).also { require(it.usable) }
            }.getOrNull()
        }
    }
}
