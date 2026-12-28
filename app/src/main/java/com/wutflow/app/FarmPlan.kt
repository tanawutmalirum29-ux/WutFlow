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
/** Relative weights for stationary edges only. A lone common pen is not a unique landmark. */
internal enum class Place(val th: String, val en: String, val weight: Int, val distinct: Boolean = false) {
    PLOT("แปลง", "Plot",2), HOUSE("บ้าน", "House",5,true), BOARD("ป้าย", "Board",5,true),
    BARN("โรงนา","Barn",6,true), SILO("ไซโล","Silo",6,true), MACHINE("เครื่องผลิต", "Machine",5),
    PEN("คอกสัตว์", "Pen",6), COW_PEN("คอกวัว","Cow pen",6), CHICKEN_PEN("คอกไก่","Chicken pen",6),
    TREE("ต้นไม้", "Tree",2), STORAGE("โกดัง", "Storage",5), SHOP("ร้านค้า", "Shop",5,true),
    ROAD("ถนน", "Road",1), WATER("น้ำ", "Water",1), OTHER("อื่น ๆ", "Other",1),
    SOIL("ดินว่าง", "Soil",0), RIPE("ข้าวสุก", "Ripe wheat",0), GROWING("กำลังโต", "Growing",0),
    FEED_MILL("เครื่องผลิตอาหาร","Feed mill",5), BAKERY("เตาอบ","Bakery",5), TRUCK("รถส่งของ","Truck",0),
    MENU("เมนู","Menu",0), TOMATO("มะเขือเทศ","Tomato",0);

    val plot get() = this == PLOT || this == SOIL || this == RIPE || this == GROWING || this == TOMATO
}

internal data class FarmObject(val kind: Place, val columns: Int = 1, val rows: Int = 1,
                              val anchor: VisualAnchor? = null, val shape: Set<FarmCell> = emptySet(),
                              val identity: Identity? = null,
                              val uid: String = java.util.UUID.randomUUID().toString(),
                              val rotation: Int = 0) {
    val label get() = identity ?: Identity.local(kind)
    init {
        require(rotation in 0..3 && uid.length in 1..64)
        require(columns in 1..128 && rows in 1..128)
        require(if (shape.isEmpty()) columns*rows <= 512 else shape.size <= 512 && shape.all {
            it.col in 0 until columns && it.row in 0 until rows
        })
    }
    val count get() = if (shape.isEmpty()) columns*rows else shape.size
    fun footprint(grid: FieldGrid, at: FarmCell) =
        grid.bounds(at.col,at.row,at.col+columns-1,at.row+rows-1)

    fun cells(at: FarmCell): List<FarmCell> = if (shape.isNotEmpty())
        shape.map { FarmCell(at.col+it.col,at.row+it.row) } else
        List(columns*rows) { FarmCell(at.col+it%columns,at.row+it/columns) }

    fun contains(at: FarmCell, point: FarmCell): Boolean {
        val x = point.col-at.col
        val y = point.row-at.row
        return x in 0 until columns && y in 0 until rows && (shape.isEmpty() || FarmCell(x,y) in shape)
    }

    fun overlaps(at: FarmCell, other: FarmCell, obj: FarmObject): Boolean {
        if (at.col >= other.col+obj.columns || other.col >= at.col+columns ||
            at.row >= other.row+obj.rows || other.row >= at.row+rows) return false
        if (shape.isEmpty() && obj.shape.isEmpty()) return true
        return cells(at).any { obj.contains(other,it) }
    }

    /** Signed distance in cells from the selected outline. Interior shared edges are skipped. */
    fun border(at: FarmCell, x: Double, y: Double): Double {
        val u = x-at.col+.5
        val v = y-at.row+.5
        if (shape.isEmpty()) return minOf(u,v,columns-u,rows-v)
        var best = Double.NEGATIVE_INFINITY
        for (p in shape) {
            val a = u-p.col
            val b = v-p.row
            if (a !in -.25..1.25 || b !in -.25..1.25) continue
            val d = minOf(
                if (FarmCell(p.col-1,p.row) in shape) 2.0 else a,
                if (FarmCell(p.col+1,p.row) in shape) 2.0 else 1-a,
                if (FarmCell(p.col,p.row-1) in shape) 2.0 else b,
                if (FarmCell(p.col,p.row+1) in shape) 2.0 else 1-b)
            best = maxOf(best,d)
        }
        return best
    }

    companion object {
        fun group(selected: Set<FarmCell>,kind: Place = Place.PLOT): Pair<FarmCell,FarmObject>? {
            if (selected.isEmpty() || selected.size > 512) return null
            val start = FarmCell(selected.minOf { it.col },selected.minOf { it.row })
            val w = selected.maxOf { it.col }-start.col+1
            val h = selected.maxOf { it.row }-start.row+1
            if (w !in 1..128 || h !in 1..128) return null
            val shape = if (w*h == selected.size) emptySet() else
                selected.mapTo(linkedSetOf()) { FarmCell(it.col-start.col,it.row-start.row) }
            return start to FarmObject(kind,w,h,shape=shape)
        }
    }
}

internal fun FarmObject.shapeJson() = JSONArray(shape.map { JSONArray(listOf(it.col,it.row)) })
internal fun decodeShape(data: JSONArray): Set<FarmCell> {
    require(data.length() <= 512)
    return (0 until data.length()).mapTo(linkedSetOf()) {
        val p = data.getJSONArray(it)
        FarmCell(p.getInt(0),p.getInt(1))
    }
}

internal data class FarmPlan(
    val field: FieldGrid, val aspect: Double, val board: BoardFrame? = null,
    val places: Map<FarmCell, FarmObject> = emptyMap(),
    val mapId: String = java.util.UUID.randomUUID().toString(),
    val survey: SurveySnapshot = SurveySnapshot(),
    val alignment: FarmAlignment? = null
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
    fun coordinates(point: CalibrationPoint, pose: FarmPose): Pair<Double,Double> {
        val world = pose.inverse().project(point)
        val x = world.x - origin.x
        val y = world.y - origin.y
        return (vy * x - vx * y) / det to (ux * y - uy * x) / det
    }

    fun cellAt(point: CalibrationPoint, pose: FarmPose): FarmCell {
        val (x,y) = coordinates(point,pose)
        return FarmCell(x.roundToInt(), y.roundToInt())
    }

    fun index(cell: FarmCell): Int? {
        if (cell.col !in field.left..field.right || cell.row !in field.top..field.bottom) return null
        val row = cell.row - field.top
        return row * field.columns + if (row % 2 == 0) cell.col - field.left else field.right - cell.col
    }

    fun cellForIndex(index: Int): FarmCell {
        require(index in 0 until field.columns*field.rows)
        val r = index / field.columns
        val c = index % field.columns
        return FarmCell(if (r%2 == 0) field.left+c else field.right-c,field.top+r)
    }

    fun owner(cell: FarmCell) = places.entries.firstOrNull { (key,obj) -> obj.contains(key,cell) }?.key

    fun mark(cell: FarmCell, place: Place?, columns: Int = 1, rows: Int = 1): FarmPlan? =
        put(cell,place?.let { FarmObject(it,columns,rows) })

    fun put(cell: FarmCell, obj: FarmObject?): FarmPlan? {
        if (!cell.allowed()) return null
        if (obj != null && places.any { (key,other) ->
                cell != key && other.overlaps(key,cell,obj)
            }) return null
        val next = if (obj == null) places - cell else places + (cell to obj)
        return if (next.size > MAX_PLACES) null else copy(places = next)
    }

    val landmarks = places.filterValues { it.kind.weight > 0 && it.anchor?.usable == true }
    val game get() = alignment?.game ?: GameBounds.FULL
    val references by lazy { alignment?.references(this).orEmpty() }
    val cameraLandmarks by lazy {
        val edges = references.filter { it.second.anchor?.usable == true }
        // A label on the same fence is not an independent second camera vote.
        edges + landmarks.toList().filterNot { (at,item) ->
            edges.any { (cell,reference) -> reference.overlaps(cell,at,item) }
        }
    }
    // A road, a single movable barn, or one crop with many edges is not a cold-start fix.
    val restorable get() = board != null || (alignment != null && survey.keys.isNotEmpty()) ||
        (cameraLandmarks.size >= 2 && cameraLandmarks.any { it.second.kind.weight >= 4 } &&
            cameraLandmarks.map { it.second.anchor?.key }.distinct().size >= 2)
    val wheatCells by lazy {
        buildSet {
            for (i in 0 until field.columns * field.rows) add(cellForIndex(i))
            for ((cell,item) in places) {
                if (item.kind.plot) addAll(item.cells(cell)) else removeAll(item.cells(cell).toSet())
            }
        }
    }

    /** Numbered cells and marks appear in MediaProjection. Do not track their text as landmarks. */
    fun labelMask(pose: FarmPose, w: Int, h: Int): BooleanArray {
        val mask = BooleanArray(w*h)
        fun exclude(col: Double, row: Double, width: Int, height: Int) {
            val p = pose.project(field.at(col,row))
            val x = (p.x*w.toDouble()/1e6).roundToInt()
            val y = (p.y*h.toDouble()/1e6).roundToInt()
            val left = maxOf(x-width,0)
            val right = minOf(x+width+1,w)
            if (left >= right) return
            for (j in maxOf(y-height,0)..minOf(y+height,h-1)) mask.fill(true,j*w+left,j*w+right)
        }
        for (row in field.top..field.bottom) for (col in field.left..field.right) exclude(col.toDouble(),row.toDouble(),h/32,h/36)
        for ((cell,obj) in places) exclude(cell.col+(obj.columns-1)/2.0,cell.row+(obj.rows-1)/2.0,h/8,h/20)
        return mask
    }

    val hasObstruction get() = places.any { (cell, obj) ->
        !obj.kind.plot && obj.overlaps(cell,FarmCell(field.left,field.top),FarmObject(Place.PLOT,field.columns,field.rows))
    }

    /** Private map metadata only. This is separate from transferable screen calibrations and paths. */
    fun encode(): String {
        return JSONObject().put("version", 1).put("mapId",mapId).put("aspect", aspect)
            .put("alignment",alignment?.json())
            .put("seed", JSONArray(field.seed.corners.map { JSONArray(listOf(it.x, it.y)) }))
            .put("bounds", JSONArray(listOf(field.top, field.bottom, field.left, field.right)))
            .put("board", board?.let { JSONArray(listOf(it.cx,it.cy,it.width,it.height)) } ?: JSONObject.NULL)
            .put("places", JSONArray(places.map { (cell, place) -> JSONArray(listOf(cell.col,cell.row,place.kind.name,place.columns,place.rows,place.shapeJson(),place.identity?.json() ?: JSONObject.NULL,place.uid,place.rotation)) }))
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
                val board = json.optJSONArray("board")?.let { b ->
                    BoardFrame(b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3)).also {
                        require(it.cx in -100.0..100.0 && it.cy in -100.0..100.0 &&
                            it.width in .005..1.0 && it.height in .01..2.0)
                    }
                }
                val array = json.getJSONArray("places")
                require(array.length() <= MAX_PLACES)
                val id = json.optString("mapId","legacy-v4")
                require(id.length in 1..64)
                var plan = FarmPlan(field,json.getDouble("aspect"),board,mapId=id,
                    alignment=json.optJSONObject("alignment")?.let(FarmAlignment::parse))
                require(plan.usable)
                for (i in 0 until array.length()) {
                    val a = array.getJSONArray(i)
                    val cell = FarmCell(a.getInt(0),a.getInt(1))
                    plan = requireNotNull(plan.put(cell,FarmObject(Place.valueOf(a.getString(2)),a.getInt(3),a.getInt(4),shape=decodeShape(a.getJSONArray(5)),identity=a.optJSONObject(6)?.let(Identity::parse),
                        uid=a.optString(7,"cell-"+cell.col+"-"+cell.row),rotation=a.optInt(8,0))))
                }
                plan
            }.getOrNull()
        }
    }
}
