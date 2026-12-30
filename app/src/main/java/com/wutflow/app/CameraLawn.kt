package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** One clean frame. Only inspect tiles reached by a candidate. Unknown pixels
 * are never a free pass, even when the layout says the ground should be clear. */
internal class CameraLawn(private val f: HarvestFrame, blocked: List<ScanBox>) {
    private val unit = maxOf(3, f.h / 120)
    private val cols = (f.w + unit - 1) / unit
    private val rows = (f.h + unit - 1) / unit
    private val tiles = ByteArray(cols * rows)
    // Separate caches: a failed grass test must not permanently veto a real
    // dirt road. Explicit obstacles still veto both kinds of corridor.
    private val terrain = ByteArray(cols * rows)
    private val roadLow = ShortArray(cols * rows)
    private val roadHigh = ShortArray(cols * rows)
    private val pad = maxOf(5, f.h / 45)
    private val left = f.w * 13 / 100
    private val right = f.w * 87 / 100
    private val top = f.h * 15 / 100
    private val bottom = f.h * 81 / 100

    init {
        for (b in blocked) {
            val x0 = b.x.coerceIn(0, f.w) / unit
            val x1 = (b.right.coerceIn(0, f.w) + unit - 1) / unit
            val y0 = b.y.coerceIn(0, f.h) / unit
            val y1 = (b.bottom.coerceIn(0, f.h) + unit - 1) / unit
            if (x1 > x0) for (y in y0 until y1) {
                tiles.fill(-1, y * cols + x0, y * cols + x1)
                terrain.fill(-1, y * cols + x0, y * cols + x1)
            }
        }
    }

    /** Grass has a narrow lime hue and little local contrast. Reject dark
     * leaves, yellow plants, saturated green placement tints and hard edges. */
    private fun grassTile(x: Int, y: Int): Boolean {
        var low = 255
        var high = 0
        for (row in y until minOf(y + unit, f.h)) {
            var i = row * f.w + x
            val end = minOf(i + unit, (row + 1) * f.w)
            while (i < end) {
                val c = f.rgb[i++]
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                if (g !in 132..223 || r < 75 || g-r !in 33..94 || g-b < 63 || r-b < 13) return false
                low = minOf(low, g)
                high = maxOf(high, g)
            }
        }
        return high - low <= 36
    }

    /** The entire padded sweep must be clear. The gap between fingers
     * isn't touched and can contain a road, bed or structure. */
    fun clear(x: Int, y: Int, x2: Int = x, y2: Int = y): Boolean {
        val l = minOf(x,x2) - pad
        val t = minOf(y,y2) - pad
        val r = maxOf(x,x2) + pad
        val b = maxOf(y,y2) + pad
        if (l < left || r > right || t < top || b > bottom) return false
        for (ty in t / unit..b / unit) for (tx in l / unit..r / unit) {
            val i = ty * cols + tx
            if (tiles[i].toInt() == 0) tiles[i] = if (grassTile(tx * unit, ty * unit)) 1 else -1
            if (tiles[i] < 0) return false
        }
        return true
    }

    /** Textured, orange-brown farm road, not yellow plants, solid UI or
     * an arbitrary unknown surface. A road corridor must contain real
     * luminance variation across its full padded surface. */
    private fun terrainTile(tx:Int,ty:Int):Int {
        val k=ty*cols+tx
        if(terrain[k].toInt()!=0)return terrain[k].toInt()
        if(tiles[k].toInt()==1 || tiles[k].toInt()==0 && grassTile(tx*unit,ty*unit)){
            tiles[k]=1;terrain[k]=1;return 1
        }
        var lo=765;var hi=0;var hits=0;var count=0
        for(y in ty*unit until minOf((ty+1)*unit,f.h))for(x in tx*unit until minOf((tx+1)*unit,f.w)){
            val c=f.rgb[y*f.w+x];val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
            count++
            if(r in 145..245 && g in 70..160 && b in 20..100 && r-g>=35 && g-b>=25){
                hits++;val light=r+g+b;lo=minOf(lo,light);hi=maxOf(hi,light)
            }
        }
        if(hits*100<count*90){terrain[k]=-1;return -1}
        roadLow[k]=lo.toShort();roadHigh[k]=hi.toShort();terrain[k]=2;return 2
    }

    fun clearTerrain(x:Int,y:Int,x2:Int=x,y2:Int=y):Boolean {
        val l=minOf(x,x2)-pad;val t=minOf(y,y2)-pad
        val r=maxOf(x,x2)+pad;val b=maxOf(y,y2)+pad
        if(l<left || r>right || t<top || b>bottom)return false
        var low=765;var high=0;var road=false
        for(ty in t/unit..b/unit)for(tx in l/unit..r/unit){
            when(terrainTile(tx,ty)){
                -1 -> return false
                2 -> {val k=ty*cols+tx;road=true;low=minOf(low,roadLow[k].toInt());high=maxOf(high,roadHigh[k].toInt())}
            }
        }
        return !road || high-low>=14
    }

    fun clear(pinch: Pinch): Boolean = listOf(pinch.first, pinch.second).all { (a,b) ->
        if(pinch.terrain)clearTerrain(a.x,a.y,b.x,b.y) else clear(a.x,a.y,b.x,b.y)
    }

    /** Only a hint in farm coordinates survives a frame. No pixels, old masks
     * or screen coordinates can authorize another gesture. */
    class Memory {
        // A failed view is a veto only. Prevent the next plot from trying
        // the same ineffective zoom until the textured camera view changes.
        private var failed: HarvestFrame? = null
        private var direction = false
        fun reject(f: HarvestFrame, enlarge: Boolean) {
            failed = f
            direction = enlarge
        }
        fun rejected(f: HarvestFrame, mask: ScanBox?, enlarge: Boolean): Boolean {
            val prior = failed ?: return false
            if (direction != enlarge) return false
            return ScreenCameraMotion.stationary(prior,f,mask)
        }
        private var x = 0.0
        private var y = 0.0
        private var known = false
        fun project(fit: LayoutFit): OverlayPoint? = if (!known) null else
            OverlayPoint((fit.ox + fit.scale*x).roundToInt(), (fit.oy + fit.scale*y).roundToInt())
        fun remember(fit: LayoutFit, cx: Int, cy: Int) {
            x = (cx - fit.ox) / fit.scale
            y = (cy - fit.oy) / fit.scale
            known = true
        }
    }

    fun find(enlarge: Boolean, center: OverlayPoint?, pose: LayoutFit?, memory: Memory?): Pinch? {
        val fit = pose?.takeIf { it.stable && it.anchors >= 2 && it.residual <= .20 && it.scale > 0 }
        val near = (f.h * .17).roundToInt()
        val far = (f.h * .25).roundToInt()
        // Precompute offsets once. No lists, points, sorting or full-image
        // detectors inside the search. Allocate a gesture only on success.
        val rays = Array(axes.size * spans.size) { i ->
            val (x,y) = axes[i % axes.size]
            val scale = spans[i / axes.size]
            intArrayOf((near*x*scale).roundToInt(), (near*y*scale).roundToInt(),
                (far*x*scale).roundToInt(), (far*y*scale).roundToInt())
        }
        fun tryCenter(x: Int, y: Int, useTerrain:Boolean): Pinch? {
            for ((nx,ny,fx,fy) in rays) {
                fun corridor(a:Int,b:Int,c:Int,d:Int)=if(useTerrain)clearTerrain(a,b,c,d) else clear(a,b,c,d)
                if (!corridor(x-fx,y-fy,x-nx,y-ny) || !corridor(x+fx,y+fy,x+nx,y+ny)) continue
                fun finger(sign: Int): List<OverlayPoint> {
                    val a = OverlayPoint(x+sign*nx, y+sign*ny)
                    val b = OverlayPoint(x+sign*fx, y+sign*fy)
                    return if (enlarge) listOf(a,b) else listOf(b,a)
                }
                if (fit != null) memory?.remember(fit,x,y)
                return Pinch(finger(-1),finger(1),enlarge,useTerrain)
            }
            return null
        }
        val cx = center?.x ?: f.w/2
        val cy = center?.y ?: (f.h*.48).roundToInt()
        val step = maxOf(4, f.h/72, f.w/128)
        // Expand in rings. Each center is visited once, including on a
        // completely blocked screen. A failed pan stays local to its origin.
        val radius = if (center != null) near else maxOf(cx-left,right-cx,cy-top,bottom-cy)
        for(useTerrain in listOf(false,true)) {
            if (fit != null && center == null) memory?.project(fit)?.let {
                if (it.x in left..right && it.y in top..bottom) tryCenter(it.x,it.y,useTerrain)?.let { p -> return p }
            }
        for (ring in 0..radius/step) for (dy in -ring..ring) {
            val y = cy+dy*step
            if (y !in top..bottom) continue
            val stride = if (abs(dy) == ring) 1 else ring*2
            for (dx in -ring..ring step stride) {
                val x = cx+dx*step
                if (x !in left..right || center != null && (dx*dx+dy*dy)*step*step > near*near) continue
                tryCenter(x,y,useTerrain)?.let { return it }
            }
        }
        }
        return null
    }

    private companion object {
        val axes = arrayOf(1.0 to 0.0, .8 to .6, .8 to -.6, 0.0 to 1.0, .6 to .8, .6 to -.8)
        val spans = doubleArrayOf(1.0,.80,.65,.50)
    }
}
