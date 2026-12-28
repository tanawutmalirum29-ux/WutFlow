package com.wutflow.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import kotlin.math.roundToInt

/** Fixed on the display. The other three outlines move in world space. */
internal data class GameBounds(val left: Int = 0, val top: Int = 0,
                               val right: Int = 1_000_000, val bottom: Int = 1_000_000) {
    init {
        require(left in 0..right && top in 0..bottom && right <= 1_000_000 && bottom <= 1_000_000)
        require(right-left >= 300_000 && bottom-top >= 300_000)
    }

    fun contains(p: CalibrationPoint) = p.x in left..right && p.y in top..bottom

    val outline get() = CalibrationQuad(listOf(CalibrationPoint(left,top),CalibrationPoint(right,top),
        CalibrationPoint(right,bottom),CalibrationPoint(left,bottom)))

    fun pixels(w: Int,h: Int): CropRegion {
        val x = (left*w.toDouble()/1e6).roundToInt()
        val y = (top*h.toDouble()/1e6).roundToInt()
        return CropRegion(x,y,(right*w.toDouble()/1e6).roundToInt()-x,
            (bottom*h.toDouble()/1e6).roundToInt()-y)
    }

    // A descriptor samples up to nine pixels either side of its center.
    fun mask(w: Int,h: Int,bubble: FrameMask?): FrameMask? {
        if (this == FULL) return bubble
        return (bubble ?: FrameMask(-1,-1,-1,-1)).copy(game = pixels(w,h))
    }

    companion object {
        val FULL = GameBounds()
        fun from(q: CalibrationQuad): GameBounds? {
            if (!CalibrationGeometry.valid(q)) return null
            val (a,_,c) = q.corners
            return runCatching { GameBounds(a.x,a.y,c.x,c.y) }.getOrNull()?.takeIf { it.outline == q }
        }
    }
}

/** The registration marks never own or block editable cells. No full image is serialized. */
internal data class FarmAlignment(
    val game: GameBounds, val fence: CalibrationQuad, val tile: CalibrationQuad, val field: CalibrationQuad,
    val fenceEdges: VisualAnchor? = null, val fieldEdges: VisualAnchor? = null
) {
    init {
        require(listOf(fence,tile,field).all { diamond(it) && it.corners.all(game::contains) })
    }

    fun references(plan: FarmPlan): List<Pair<FarmCell,FarmObject>> {
        val p = fence.corners.map { plan.coordinates(it,FarmPose()) }
        val left = (p.minOf { it.first }+.5).roundToInt()
        val top = (p.minOf { it.second }+.5).roundToInt()
        val width = (p.maxOf { it.first }+.5-left).roundToInt().coerceIn(1,20)
        val height = (p.maxOf { it.second }+.5-top).roundToInt().coerceIn(1,20)
        val grid = plan.field
        return listOf(
            FarmCell(left,top) to FarmObject(Place.COW_PEN,width,height,fenceEdges,uid="fence"),
            FarmCell(grid.left,grid.top) to FarmObject(Place.PLOT,grid.columns,grid.rows,fieldEdges,uid="field")
        )
    }

    fun json(): JSONObject {
        fun points(q: CalibrationQuad) = JSONArray(q.corners.flatMap { listOf(it.x,it.y) })
        fun bytes(a: VisualAnchor?) = a?.let { Base64.getEncoder().encodeToString(it.encode()) }
        return JSONObject().put("game",points(game.outline)).put("fence",points(fence))
            .put("tile",points(tile)).put("field",points(field))
            .put("fenceEdges",bytes(fenceEdges)).put("fieldEdges",bytes(fieldEdges))
    }

    companion object {
        fun diamond(q: CalibrationQuad): Boolean {
            if (!CalibrationGeometry.valid(q)) return false
            val (a,b,c,d) = q.corners
            return a.y < minOf(b.y,d.y) && c.y > maxOf(b.y,d.y) &&
                d.x < minOf(a.x,c.x) && b.x > maxOf(a.x,c.x)
        }

        fun parse(data: JSONObject): FarmAlignment {
            fun quad(name: String): CalibrationQuad {
                val array = data.getJSONArray(name)
                require(array.length()==8)
                return CalibrationQuad(List(4) { CalibrationPoint(array.getInt(it*2),array.getInt(it*2+1)) })
            }
            fun edges(name: String) = if (data.isNull(name)) null else
                VisualAnchor.decode(Base64.getDecoder().decode(data.getString(name)))
            return FarmAlignment(requireNotNull(GameBounds.from(quad("game"))),quad("fence"),quad("tile"),
                quad("field"),edges("fenceEdges"),edges("fieldEdges"))
        }
    }
}
