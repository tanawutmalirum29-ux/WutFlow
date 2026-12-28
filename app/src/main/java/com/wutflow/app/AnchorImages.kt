package com.wutflow.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class CropRegion(val x: Int,val y: Int,val width: Int,val height: Int)
internal data class GridPolygon(val cell: FarmCell,val corners: List<OverlayPoint>)

/** Pixel coordinates are in the analysis frame until explicitly translated to the crop origin. */
internal class AnchorGeometry private constructor(
    val cell: FarmCell, val item: FarmObject, val pose: FarmPose, val w: Int, val h: Int,
    val polygons: List<GridPolygon>, val boundary: List<OverlayPoint>, val crop: CropRegion,
    val context: CropRegion, val margin: Int, val subject: CropRegion
) {
    // Low pens need the fence and coop. Exclude the extra sky used for tall machinery.
    // This only changes the suggestion crop, never the stored anchor or projection.
    fun penPreview(): CropRegion {
        val height = (crop.width*.7).roundToInt().coerceIn(crop.height,subject.height)
        return CropRegion(crop.x,crop.y+crop.height-height,crop.width,height)
    }

    fun metadata(displayWidth: Int, displayHeight: Int): String {
        fun pair(x: Int,y: Int) = JSONArray(listOf(x,y))
        fun points(p: List<OverlayPoint>) = JSONArray(p.map { pair(it.x-crop.x,it.y-crop.y) })
        val corners = JSONObject()
        for ((i,p) in boundary.withIndex()) corners.put("ABCD"[i].toString(),pair(p.x-crop.x,p.y-crop.y))
        val center = pair((boundary.sumOf { it.x }/4.0).roundToInt()-crop.x,
            (boundary.sumOf { it.y }/4.0).roundToInt()-crop.y)
        val grid = JSONObject().put("x",cell.col).put("y",cell.row).put("locked",true)
            .put("width",item.columns).put("height",item.rows)
            .put("cells",JSONArray(polygons.map { JSONObject().put("x",it.cell.col).put("y",it.cell.row)
                .put("corners",points(it.corners)) }))
        val ref = JSONObject().put("zoom",pose.scale).put("translation",JSONArray(listOf(pose.x,pose.y)))
            .put("corners",corners).put("center",center).put("cropOrigin",pair(crop.x,crop.y))
            .put("cropSize",pair(crop.width,crop.height)).put("contextOrigin",pair(context.x,context.y))
            .put("objectOrigin",pair(subject.x,subject.y)).put("objectSize",pair(subject.width,subject.height))
            .put("contextSize",pair(context.width,context.height)).put("searchMargin",margin)
            .put("coordinates","corners and center in crop pixels, origins in frame pixels, translation in frame fractions")
        return JSONObject().put("version",1).put("id","grid_${cell.col}_${cell.row}").put("type",item.kind.name).put("object",item.label.json())
            .put("displayPx",pair(displayWidth,displayHeight)).put("framePx",pair(w,h))
            .put("worldGrid",grid).put("reference",ref)
            .put("instanceId",item.uid).put("rotationDegrees",item.rotation*90)
            .put("images",JSONObject().put("original","original.png").put("overlay","grid_overlay.png")
                .put("object","object.png").put("context","context.png").put("edges","edges.png")).toString(2)
    }

    companion object {
        fun from(plan: FarmPlan,cell: FarmCell,pose: FarmPose,w: Int,h: Int,
                 item: FarmObject? = plan.places[cell]): AnchorGeometry? {
            val obj = item ?: return null
            fun project(q: CalibrationQuad) = pose.project(q).corners.map {
                OverlayPoint((it.x*w.toDouble()/1e6).roundToInt(),(it.y*h.toDouble()/1e6).roundToInt())
            }
            val polygons = obj.cells(cell).map { GridPolygon(it,project(plan.field.cell(it.col,it.row))) }
            val points = polygons.flatMap { it.corners }
            val left = points.minOf { it.x }
            val right = points.maxOf { it.x }
            val top = points.minOf { it.y }
            val bottom = points.maxOf { it.y }
            val game = plan.game.pixels(w,h)
            if (left < game.x || right >= game.x+game.width || top < game.y || bottom >= game.y+game.height ||
                right-left < 8 || bottom-top < 6) return null
            val crop = CropRegion(left,top,right-left+1,bottom-top+1)
            val pad = maxOf(6,maxOf(crop.width,crop.height)/4)
            val x = maxOf(game.x,left-pad)
            // The upright part of a machine may rise above its ground footprint.
            val lift = if (obj.kind.plot || obj.kind == Place.ROAD || obj.kind == Place.WATER) 0
                else minOf(top-game.y,maxOf(crop.height*3/4,crop.width/2))
            val subject = CropRegion(left,top-lift,crop.width,crop.height+lift)
            val y = maxOf(game.y,subject.y-pad)
            val context = CropRegion(x,y,minOf(game.x+game.width,right+pad+1)-x,minOf(game.y+game.height,bottom+pad+1)-y)
            return AnchorGeometry(cell,obj,pose,w,h,polygons,project(obj.footprint(plan.field,cell)),crop,context,pad,subject)
        }
    }
}

internal data class ReferencePicture(val geometry: AnchorGeometry, val files: Map<String,ByteArray>)

/** Make every variant from the same clean frame. Debug markings never feed the matcher. */
internal object AnchorImages {
    private fun png(bitmap: Bitmap): ByteArray {
        val data = ByteArrayOutputStream()
        try { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,data)) } finally { bitmap.recycle() }
        return data.toByteArray()
    }

    fun render(f: HarvestFrame,g: AnchorGeometry,dw: Int,dh: Int): ReferencePicture {
        val box = g.crop
        val c = g.context
        val objectBox = g.subject
        val files = mutableMapOf<String,ByteArray>()
        files["object.png"] = png(Bitmap.createBitmap(f.rgb,objectBox.y*f.w+objectBox.x,f.w,
            objectBox.width,objectBox.height,Bitmap.Config.ARGB_8888))
        files["context.png"] = png(Bitmap.createBitmap(f.rgb,c.y*f.w+c.x,f.w,c.width,c.height,Bitmap.Config.ARGB_8888))
        val region = Path()
        for (poly in g.polygons) {
            for ((i,p) in poly.corners.withIndex()) {
                val x = (p.x-box.x).toFloat()
                val y = (p.y-box.y).toFloat()
                if (i == 0) region.moveTo(x,y) else region.lineTo(x,y)
            }
            region.close()
        }
        fun clipped(data: IntArray): Bitmap {
            val target = Bitmap.createBitmap(box.width,box.height,Bitmap.Config.ARGB_8888)
            val image = Bitmap.createBitmap(data,box.width,box.height,Bitmap.Config.ARGB_8888)
            Canvas(target).apply { clipPath(region); drawBitmap(image,0f,0f,null) }
            image.recycle()
            return target
        }
        val raw = IntArray(box.width*box.height) { i ->
            f.rgb[(box.y+i/box.width)*f.w+box.x+i%box.width] or Color.BLACK
        }
        val source = clipped(raw)
        val overlay = source.copy(Bitmap.Config.ARGB_8888,true)!!
        files["original.png"] = png(source)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.CYAN
            style = Paint.Style.STROKE
            strokeWidth = 1.3f
        }
        Canvas(overlay).apply {
            drawPath(region,line)
            line.style = Paint.Style.FILL
            line.color = Color.YELLOW
            for (p in g.polygons.flatMap { it.corners }.distinct())
                drawCircle((p.x-box.x).toFloat(),(p.y-box.y).toFloat(),2f,line)
        }
        files["grid_overlay.png"] = png(overlay)
        files["edges.png"] = png(clipped(edges(raw,box.width,box.height)))
        files["anchor.json"] = g.metadata(dw,dh).toByteArray()
        return ReferencePicture(g,files)
    }

    // Differentiate the raw source before applying the polygon, so the crop itself is not an edge.
    fun edges(rgb: IntArray,w: Int,h: Int): IntArray {
        val gray = IntArray(rgb.size) { i ->
            val c = rgb[i]
            ((c shr 16 and 255)+2*(c shr 8 and 255)+(c and 255))/4
        }
        val output = IntArray(rgb.size) { 0xff000000.toInt() }
        for (y in 1 until h-1) for (x in 1 until w-1) {
            val i = y*w+x
            val gx = gray[i-w+1]+2*gray[i+1]+gray[i+w+1]-gray[i-w-1]-2*gray[i-1]-gray[i+w-1]
            val gy = gray[i+w-1]+2*gray[i+w]+gray[i+w+1]-gray[i-w-1]-2*gray[i-w]-gray[i-w+1]
            output[i] = output[i] or ((abs(gx)+abs(gy)).coerceAtMost(255)*0x10101)
        }
        return output
    }
}
