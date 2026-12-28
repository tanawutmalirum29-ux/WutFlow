package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

data class PlantScan(val points: List<OverlayPoint>, val empty: Set<Int>, val seeds: Map<Int,OverlayPoint>,
                     val pickerVisible: Boolean = seeds.isNotEmpty())

/** Soil is evaluated inside each calibrated diamond. A seed must be in an open crop picker. */
object PlantVision {
    fun inspect(frame: HarvestFrame, area: HarvestArea): PlantScan {
        val points = area.centers.map { OverlayPoint((it.x*frame.w/1e6).roundToInt(),(it.y*frame.h/1e6).roundToInt()) }
        val dw = (area.tileWidth*frame.w).roundToInt()
        val dh = (area.tileHeight*frame.h).roundToInt()
        val empty = mutableSetOf<Int>()
        val seeds = mutableMapOf<Int,OverlayPoint>()
        var pickerVisible = false
        if (dw !in 20..frame.w || dh !in 12..frame.h || frame.w <= frame.h) return PlantScan(points,empty,seeds)
        for ((i,p) in points.withIndex()) {
            if (p.x !in frame.w/9..frame.w*8/9 || p.y !in frame.h/9..frame.h*6/7 ||
                p.x-dw/2 < 0 || p.x+dw/2 >= frame.w || p.y-dh/2 < 0 || p.y+dh/2 >= frame.h) continue
            val outlined = selected(frame,p,dw,dh)
            if (outlined) pickerVisible = true
            if (!isSoil(frame,p,dw,dh)) continue
            empty.add(i)
            if (outlined) seedIcon(frame,p)?.let { seeds[i]=it }
        }
        return PlantScan(points,empty,seeds,pickerVisible)
    }

    internal fun isSoil(f: HarvestFrame,p: OverlayPoint,w: Int,h: Int): Boolean = soilTexture(f,p,w,h,false)

    /** Separate read-only bed check tolerates small occlusions from ornaments/clouds. */
    internal fun isBedSoil(f: HarvestFrame,p: OverlayPoint,w: Int,h: Int): Boolean = soilTexture(f,p,w,h,true)

    /** A bed may be L-shaped, partly planted, or visually clipped. Require texture in
     * separated parts of the visible component, not in the missing center. */
    internal fun isVisibleBed(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int):Boolean {
        if(isBedSoil(f,p,w,h))return true
        var votes=0
        for(iy in 1..3)for(ix in 1..3) {
            val q=OverlayPoint(p.x-w/2+w*ix/4,p.y-h/2+h*iy/4)
            if(isBedSoil(f,q,maxOf(20,w/2),maxOf(16,h/2)) && ++votes>=2)return true
        }
        return false
    }

    private fun soilTexture(f: HarvestFrame,p: OverlayPoint,w: Int,h: Int,bed:Boolean): Boolean {
        var earth = 0
        var samples = 0
        var plant = 0
        var ridged = 0
        // Look for repeated furrows along the center scanlines, not merely a brown average.
        for (row in -4..4) {
            var low = 255
            var high = 0
            var previous = 0
            var sign = 0
            var turns = 0
            for (col in -12..12) {
                if (abs(col)+abs(row)*2 > 12) continue
                val x=p.x+col*w/36; val y=p.y+row*h/16
                if(x !in 0 until f.w || y !in 0 until f.h) continue
                val c = f.rgb[y*f.w+x]
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                samples++
                if (g > r+6 && g > b+12 || r>195 && g>145 && g-b>65) plant++
                if (r !in 97..237 || g !in 33..144 || r-g !in 42..142 || g-b !in 14..91) continue
                earth++
                low = minOf(low,r)
                high = maxOf(high,r)
                if (previous > 0 && abs(r-previous) >= 7) {
                    val direction = if (r>previous) 1 else -1
                    if (sign != 0 && direction != sign) turns++
                    sign = direction
                }
                previous = r
            }
            if (high-low >= 21 && turns >= 2) ridged++
        }
        return samples>=64 && earth*100 >= samples*(if(bed)75 else 78) &&
            plant*100 < samples*(if(bed)12 else 3) && ridged >= 3
    }

    /** Positive post-action evidence: alternating green shoots and brown soil inside the
     * same diamond, rather than simply assuming absence of bare soil means success. */
    internal fun isSprouting(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int):Boolean {
        var n=0;var green=0;var earth=0;var rows=0
        for(row in -4..4){
            var gr=0;var br=0
            for(col in -12..12){
                if(abs(col)+abs(row)*2>12)continue
                val x=p.x+col*w/36;val y=p.y+row*h/16
                if(x !in 0 until f.w || y !in 0 until f.h)return false
                val c=f.rgb[y*f.w+x];val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;n++
                if(g>=r+6 && g>=b+12 && g>=95 || g>=130 && r>=90 && g>=r-8 && g-b>=45){green++;gr++}
                if(r in 97..237 && g in 33..144 && r-g in 42..142 && g-b in 14..91){earth++;br++}
            }
            if(gr>=2 && br>=2)rows++
        }
        return n>=64 && green*100>=n*18 && earth*100>=n*12 && green*100<=n*72 && rows>=5
    }

    internal fun selected(f: HarvestFrame,p: OverlayPoint,w: Int,h: Int): Boolean {
        var edges = 0
        for (sx in intArrayOf(-1,1)) for (sy in intArrayOf(-1,1)) {
            var hits = 0
            for (i in 2..8) {
                for (shift in -2..2) {
                    val x = p.x + sx*i*w/20
                    val y = p.y + sy*((10-i)*h/20+shift*h/40)
                    val color = f.rgb[y*f.w+x]
                    if ((color shr 16 and 255) > 225 && (color shr 8 and 255) > 218 && (color and 255) > 187) {
                        hits++
                        break
                    }
                }
            }
            if (hits >= 3) edges++
        }
        return edges >= 3
    }

    // Wheat is the gold diagonal ear above the selected tile. Require the pale quantity
    // badge with dark numerals to its left and the down-right arrow, and reject green husks.
    /** One additional native-size fingerprint (learned from the user's wheat picker image).
     * Legacy calibrated profiles keep their historical behavior. The new uncalibrated action
     * requires both the badge/arrow/ear heuristic and this independent icon appearance. */
    internal fun verifiedWheatSeed(f:HarvestFrame,p:OverlayPoint)=seedIcon(f,p,true)
    private fun seedIcon(f: HarvestFrame,p: OverlayPoint,requireNativePattern:Boolean=false): OverlayPoint? {
        var best = 0
        var seed: OverlayPoint? = null
        for (u in maxOf(7,f.h/24)..f.h/13) {
            for (dx in -3..3) for (dy in -3..3) {
                val x = p.x - 2*u + dx*u/5
                val y = p.y - 4*u + dy*u/5
                if (x-3*u<0 || x+2*u>=f.w || y-2*u<0 || y+2*u>=f.h) continue
                var gold = 0
                var green = 0
                var shine = 0
                var pale = 0
                var dark = 0
                var arrow = 0
                for (a in -10..7) for (b in -6..6) {
                    val c = f.rgb[(y+b*u/4)*f.w+x+a*u/4]
                    val red = c shr 16 and 255
                    val g = c shr 8 and 255
                    val blue = c and 255
                    if (a in -4..4 && b in -4..4) {
                        if (g > red+6 || (g>110 && red<145 && blue<85)) green++
                        if (abs(a+b)<=3 && red>=192 && g>=148 && g-blue>=65 && red>=g-10) gold++
                        if (red>240 && g>216 && blue>110) shine++
                    }
                    if (a in -10..-4 && b in -4..0) {
                        if (red>211 && g>198 && blue>146) pale++
                        if (red<99 && g<99 && blue<99) dark++
                    }
                    if (a in 3..6 && b in 2..5 && red>=214 && g>=167 && blue in 67..181 && red-g in 6..74) arrow++
                }
                if (gold>=18 && green<=6 && shine>=3 && pale>=11 && dark>=1 && arrow>=4 && gold+arrow>best &&
                    (!requireNativePattern || WheatSeedFingerprint.matches(f,x,y,u))) {
                    seed = OverlayPoint(x,y)
                    best = gold+arrow
                }
            }
        }
        return seed
    }
}

/** Verify the ground twice before opening a picker. The picker can cover adjacent plots.
 * Only preconfirmed cells may be traversed and each cell can be attempted at most once. */
class PlantCycle {
    private var previous: PlantScan? = null
    private var selected = -1
    private var route = emptyList<Int>()
    private var lastSeed: OverlayPoint? = null
    private var polls = 0
    private val attempted = mutableSetOf<Int>()
    private var initial: Set<Int>? = null
    private var confirmed = emptySet<Int>()
    private var terminal: HarvestCycle.Step.Stop? = null
    private fun stop(reason: String) = HarvestCycle.Step.Stop(reason).also { terminal = it }

    /** Only a verified camera transform may change points without changing cell identities. */
    internal fun relocate(points: List<OverlayPoint>) {
        val prior = previous ?: return
        if (points.size != prior.points.size || points == prior.points) return
        previous = prior.copy(points = points)
        lastSeed = null
    }

    fun inspect(scan: PlantScan): HarvestCycle.Step {
        terminal?.let { return it }
        val prior = previous
        if (prior != null && prior.points != scan.points) return stop("moved")
        if (route.isNotEmpty()) {
            if (scan.pickerVisible || route.all { it in scan.empty })
                return if (++polls < 3) HarvestCycle.Step.Confirm else stop("soil_unchanged")
            if (route.any { it in scan.empty }) return stop("partial")
            attempted.addAll(route)
            route = emptyList()
            if (scan.empty.none { it in initial.orEmpty() && it !in attempted }) return stop("planted")
            selected = -1
            lastSeed = null
            polls = 0
            previous = scan
            return HarvestCycle.Step.Confirm
        }
        if (selected < 0) {
            if (scan.empty.isEmpty()) return stop(if (attempted.isEmpty()) "no_soil" else "planted")
            if (prior == null) { previous = scan; return HarvestCycle.Step.Confirm }
            if (scan.seeds.size > 1 || (scan.pickerVisible && scan.seeds.isEmpty())) return stop("seed")
            if (prior.pickerVisible != scan.pickerVisible) return stop("moved")
            val stable = scan.empty.intersect(prior.empty)
            if (initial == null) initial = stable
            confirmed = stable.intersect(initial.orEmpty()) - attempted
            if (confirmed.isEmpty()) return stop("moved")
            val pick = scan.seeds.keys.firstOrNull() ?: confirmed.maxOrNull()!!
            if (pick !in confirmed) return stop("moved")
            selected = pick
            if (scan.seeds.isEmpty()) return HarvestCycle.Step.Touch(listOf(scan.points[pick]))
        }
        val seed = scan.seeds[selected]
        if (seed == null || selected !in scan.empty || scan.seeds.size != 1) {
            lastSeed = null
            return if (++polls < 3) HarvestCycle.Step.Confirm else stop("seed")
        }
        val last = lastSeed
        lastSeed = seed
        if (last == null) return HarvestCycle.Step.Confirm
        if (abs(last.x-seed.x)+abs(last.y-seed.y)>7) return stop("moved")
        val p = scan.points[selected]
        val unit = maxOf(1,(p.y-seed.y)/4)
        fun underPicker(pt: OverlayPoint) = pt.x in p.x-12*unit..p.x && pt.y in p.y-9*unit..p.y+2*unit
        val direction = if (selected-1 in confirmed) -1 else 1
        val path = mutableListOf<Int>()
        var i = selected
        while (i in confirmed && path.size < 22) {
            if (i !in scan.empty && !underPicker(scan.points[i])) return stop("moved")
            path += i
            i += direction
        }
        route = path
        polls = 0
        return HarvestCycle.Step.Touch(listOf(seed)+path.map { scan.points[it] })
    }
}
