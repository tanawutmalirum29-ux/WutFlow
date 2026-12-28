package com.wutflow.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Coordinates are relative to the game display inside Android. */
data class HarvestArea(val id: String, val name: String, val quad: CalibrationQuad, val aspect: Double? = null,
    val centers: List<CalibrationPoint> = emptyList(), val tileWidth: Double = 0.0, val tileHeight: Double = 0.0,
    val lattice: FieldGrid? = null) {
    fun title(thai: Boolean) = when (this) {
        redfinger -> if (thai) "ข้าวสาลี • 160×90" else "Wheat • 160×90"
        screen -> if (thai) "ข้าวสาลี • ทั้งแปลง" else "Wheat • visible field"
        center -> if (thai) "ข้าวสาลี • กลางจอ" else "Wheat • center"
        else -> name
    }

    companion object {
        private fun rectangle(l: Int, t: Int, r: Int, b: Int) = CalibrationQuad(listOf(
            CalibrationPoint(l,t), CalibrationPoint(r,t), CalibrationPoint(r,b), CalibrationPoint(l,b)))
        fun field(group: CalibrationGroup, name: String, aspect: Double): HarvestArea {
            val (a,b,c,d) = group.quad.corners
            fun size(lt: Int,rt: Int,rb: Int,lb: Int): Double =
                (abs(rt-lt+rb-lb)/2.0/group.columns + abs(lb-lt+rb-rt)/2.0/group.rows)/1e6
            val centers = CalibrationGeometry.serpentine(group.copy(firstPlot=null)).map { it.point }
            return HarvestArea(group.id,name,group.quad,aspect,centers,
                size(a.x,b.x,c.x,d.x),size(a.y,b.y,c.y,d.y))
        }
        val screen = HarvestArea("visible", "", rectangle(125000,130000,875000,855000))
        val center = HarvestArea("middle", "", rectangle(300000,240000,700000,780000))
        val redfinger = HarvestArea("redfinger-160x90", "", screen.quad, 1280.0/720.0)
    }
}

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

data class HarvestFrame(val w: Int, val h: Int, val rgb: IntArray) {
    init { require(w in 1..1024 && h in 1..1024 && rgb.size == w*h) }
}

data class WheatPatch(val center: OverlayPoint, val cells: Int, val sweep: List<OverlayPoint>, val sickle: OverlayPoint?,
                      val indices: Set<Int> = emptySet())

/** Textured, contiguous gold heads, separately verified sickle. No saved frame or fixed device coordinate. */
object HarvestVision {
    internal fun wheat(c: Int): Boolean {
        val r = c shr 16 and 255
        val g = c shr 8 and 255
        val b = c and 255
        return r >= 192 && g >= 142 && r-g in -4..92 && g-b >= 74 && r-b >= 100
    }

    fun inspect(frame: HarvestFrame, area: HarvestArea): WheatPatch? {
        val w = frame.w
        val h = frame.h
        if (w <= h || h < 140 || !CalibrationGeometry.valid(area.quad)) return null
        val tile = max(4,h/60)
        val cols = w/tile
        val rows = h/tile
        val mask = BooleanArray(cols*rows)
        val detail = BooleanArray(mask.size)
        val corners = area.quad.corners.map { OverlayPoint(it.x*w/1_000_000,it.y*h/1_000_000) }
        fun inside(x: Int,y: Int): Boolean {
            var left = false
            var right = false
            for (i in 0..3) {
                val a = corners[i]
                val b = corners[(i+1)%4]
                val cross = (b.x-a.x)*(y-a.y)-(b.y-a.y)*(x-a.x)
                if (cross < 0) left = true else if (cross > 0) right = true
            }
            return !left || !right
        }
        for (cy in 1 until rows-1) for (cx in 1 until cols-1) {
            val x = cx*tile
            val y = cy*tile
            if (x < w*.12 || x > w*.87 || y < h*.12 || y > h*.85 || !inside(x+tile/2,y+tile/2)) continue
            var count = 0
            var minG = 255
            var maxG = 0
            for (dy in 0 until tile) for (dx in 0 until tile) {
                val c = frame.rgb[(y+dy)*w+x+dx]
                if (!wheat(c)) continue
                count++
                val g = c shr 8 and 255
                minG = min(minG,g)
                maxG = max(maxG,g)
            }
            val index = cy*cols+cx
            mask[index] = count*100 >= tile*tile*58
            detail[index] = maxG-minG >= 18
        }
        val queue = IntArray(mask.size)
        val offsets = intArrayOf(-cols,-1,1,cols)
        val clusters = IntArray(mask.size)
        var best = IntArray(0)
        val calibrated = area.centers.isNotEmpty()
        for (start in mask.indices) {
            if (!mask[start]) continue
            var head = 0
            var end = 1
            var texture = 0
            queue[0] = start
            mask[start] = false
            // Perimeter tiles were left empty, so neighbors stay inside the buffer.
            while (head < end) {
                val idx = queue[head++]
                if (detail[idx]) texture++
                for (delta in offsets) {
                    val next = idx+delta
                    if (mask[next]) { mask[next] = false; queue[end++] = next }
                }
            }
            val minimumArea = if (calibrated) .0025 else .007
            if (end*tile*tile < w*h*minimumArea || texture*5 < end) continue
            val group = queue.copyOf(end)
            val spanX = group.maxOf { it%cols } - group.minOf { it%cols }
            val spanY = group.maxOf { it/cols } - group.minOf { it/cols }
            if (spanX < 5 || spanY < 4 || end*3 < (spanX+1)*(spanY+1)) continue
            for (idx in group) clusters[idx] = start+1
            if (end > best.size) best = group
        }
        if (best.isEmpty()) return null
        val indices = mutableSetOf<Int>()
        if (calibrated) {
            val byCluster = mutableMapOf<Int,Int>()
            area.centers.forEachIndexed { i,p ->
                val x = (p.x*w/1e6).roundToInt()
                val y = (p.y*h/1e6).roundToInt()
                if (x !in 0 until cols*tile || y !in 0 until rows*tile) return@forEachIndexed
                val group = clusters[(y/tile)*cols+x/tile]
                if (group > 0 && wheat(frame.rgb[y*w+x])) {
                    indices += i
                    byCluster[group] = (byCluster[group] ?: 0)+1
                }
            }
            val target = byCluster.maxByOrNull { it.value }?.key ?: return null
            best = clusters.indices.filter { clusters[it] == target }.toIntArray()
        }
        val left = best.minOf { it%cols }
        val right = best.maxOf { it%cols }
        val top = best.minOf { it/cols }
        val bottom = best.maxOf { it/cols }
        if (right-left < 5 || bottom-top < 4 || best.size*3 < (right-left+1)*(bottom-top+1)) return null
        fun point(idx: Int) = OverlayPoint((idx%cols)*tile+tile/2,(idx/cols)*tile+tile/2)
        val cx = (left+right)/2
        val cy = top+(bottom-top)*3/5
        val center = point(best.minBy { abs(it%cols-cx)+abs(it/cols-cy) })
        val tool = sickle(frame,left*tile,top*tile,(right+1)*tile,(bottom+1)*tile)
        if (area.id == HarvestArea.redfinger.id || area.centers.isNotEmpty()) {
            val ripe = BooleanArray(mask.size)
            for (index in best) ripe[index] = true
            fun mature(x: Int,y: Int) = x in 0 until cols*tile && y in 0 until rows*tile &&
                ripe[(y/tile)*cols+x/tile] && wheat(frame.rgb[y*w+x])
            val route = if (area.centers.isEmpty()) WheatGrid.route(w,h,area.lattice ?: FieldGrid(WheatGrid.tile),::mature) else {
                // Only generated centers of the saved grid are eligible, never imported gesture paths.
                area.centers.map { p -> OverlayPoint((p.x*w/1e6).roundToInt(),(p.y*h/1e6).roundToInt()) }
                    .filter { mature(it.x,it.y) }.distinct().take(22)
            }
            val first = route.minByOrNull { abs(it.x-center.x)+abs(it.y-center.y) } ?: return null
            return WheatPatch(first,best.size,route,tool,indices)
        }
        val path = ArrayList<OverlayPoint>()
        val stride = max(2,(bottom-top+8)/9)
        var reverse = false
        for (row in top+1..bottom step stride) {
            val line = best.filter { it/cols == row }.sorted()
            if (line.size < 3) continue
            var first = 0
            var last = 0
            var start = 0
            for (i in line.indices) {
                if (i > 0 && line[i]-line[i-1] > 1) start = i
                if (i-start > last-first) { first = start; last = i }
            }
            if (last-first < 2) continue
            path += point(line[if (reverse) last else first])
            path += point(line[if (reverse) first else last])
            reverse = !reverse
        }
        if (path.size < 4) return null
        return WheatPatch(center,best.size,path,tool)
    }

    // Relative positions along the silver crescent and the gold arrow pointing into the crop.
    private val blade = intArrayOf(-88,-20, -81,-42, -63,-59, -40,-76, -12,-84, 20,-86, 53,-78, -82,3, -71,22)
    private val arrow = intArrayOf(-4,49, 23,72, 47,87, 72,104, 88,119, 40,112)
    private fun silver(c: Int): Boolean {
        val a = c shr 16 and 255
        val g = c shr 8 and 255
        val blue = c and 255
        return blue > 171 && g > 166 && a > 156 && a-blue < 26 && abs(a-g)<42
    }

    internal fun sickle(f: HarvestFrame, l: Int, t: Int, r: Int, b: Int): OverlayPoint? {
        var best = 0
        var handle: OverlayPoint? = null
        for (radius in max(8,f.h/25)..min(f.h/8,f.w/12) step 2) {
            val step = max(1,radius/10)
            val x0 = max(radius+1,l-radius*4)
            val y0 = max(radius+1,t-radius*4)
            val x1 = min(f.w-2*radius-1,r-radius)
            val y1 = min(f.h-2*radius-1,b-radius)
            for (y in y0..y1 step step) for (x in x0..x1 step step) {
                fun pixel(dx: Int,dy: Int) = f.rgb[(y+dy*radius/100)*f.w+x+dx*radius/100]
                if (!silver(pixel(-81,-42)) || silver(pixel(0,-12))) continue
                var white = 0
                for (i in blade.indices step 2) if (silver(pixel(blade[i],blade[i+1]))) white++
                if (white < 6) continue
                var gold = 0
                for (i in arrow.indices step 2) {
                    val c = pixel(arrow[i],arrow[i+1])
                    val red = c shr 16 and 255
                    val green = c shr 8 and 255
                    val blue = c and 255
                    if (red >= 215 && green >= 166 && red-green in 4..73 && blue in 67..179 && green-blue >= 37) gold++
                }
                if (gold < 4 || white+gold <= best) continue
                var hits = 0
                for (dx in 145..195 step 25) for (dy in 110..180 step 20) if (wheat(pixel(dx,dy))) hits++
                if (hits < 3) continue
                best = white+gold
                handle = OverlayPoint(x-radius/4,y+radius/6)
            }
        }
        return handle
    }
}

/** Confirm both the field and tool across fresh frames. Never retry a stalled gesture. */
class HarvestCycle(private val repeat: Boolean) {
    sealed class Step {
        data object Scan : Step()
        data object Confirm : Step()
        data class Touch(val points: List<OverlayPoint>) : Step()
        data class Stop(val reason: String) : Step()
    }
    private var candidate: WheatPatch? = null
    private var tapped = false
    private var swept = false
    private var attempts = 0
    private var ended: Step.Stop? = null
    private fun stop(reason: String) = Step.Stop(reason).also { ended = it }

    /** Recheck the tool in two fresh frames, keeping the same selected world patch. */
    internal fun relocate(motion: FarmPose, w: Int, h: Int) {
        val prior = candidate ?: return
        candidate = prior.copy(center = motion.project(prior.center,w,h), sickle = null)
    }

    fun inspect(patch: WheatPatch?, height: Int): Step {
        ended?.let { return it }
        val previous = candidate
        if (swept && previous != null) {
            val stalled = if (previous.indices.isNotEmpty()) {
                patch != null && patch.indices.containsAll(previous.indices)
            } else patch != null && patch.cells*10 >= previous.cells*8
            if (stalled)
                return if (++attempts < 3) Step.Confirm else stop("unchanged")
            if (!repeat) return stop("done")
            candidate = null
            tapped = false
            swept = false
            attempts = 0
            return Step.Scan
        }
        if (patch == null) {
            if (tapped) return if (++attempts < 3) Step.Confirm else stop("tool")
            candidate = null
            return Step.Scan
        }
        if (previous == null) { candidate = patch; return Step.Confirm }
        if (tapped && previous.indices.isNotEmpty() && patch.indices.none { it in previous.indices })
            return stop("moved")
        val shifted = abs(patch.center.x-previous.center.x)+abs(patch.center.y-previous.center.y)
        if (shifted > height/9 || patch.cells !in previous.cells/2..previous.cells*2) {
            if (tapped) return stop("moved")
            candidate = patch
            return Step.Confirm
        }
        if (patch.sickle != null) {
            if (previous.sickle == null) { candidate = patch; return Step.Confirm }
            if (abs(previous.sickle.x-patch.sickle.x)+abs(previous.sickle.y-patch.sickle.y) > height/22) return stop("moved")
            swept = true
            attempts = 0
            candidate = patch
            return Step.Touch(listOf(patch.sickle,patch.center)+patch.sweep)
        }
        if (tapped || previous.sickle != null) return if (++attempts < 3) Step.Confirm else stop("tool")
        tapped = true
        return Step.Touch(listOf(patch.center))
    }
}
