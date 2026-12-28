package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.max

/** Only confirmed observations survive a restart. Visibility always belongs to the current frame. */
internal data class CropRecord(val state: WheatVisualState, val observed: Long, val score: Int,
                               val expectedAt: Long? = null)
internal data class ObjectVisit(val seen: Long, val positionScore: Int, val typeConfirmed: Boolean)
internal data class SurveySnapshot(
    val explored: Set<FarmCell> = emptySet(),
    val crops: Map<FarmCell,CropRecord> = emptyMap(),
    val visits: Map<String,ObjectVisit> = emptyMap(),
    val keys: List<SceneKey> = emptyList(),
    val rails: RailSample? = null
)
internal data class SurveyFrame(
    val memory: SurveySnapshot, val current: Map<FarmCell,CropRecord>, val outside: Set<FarmCell>,
    val obscured: Set<FarmCell>, val visible: Set<FarmCell>, val direction: String,
    val time: Long
) {
    fun count(state: WheatVisualState) = current.values.count { it.state == state }
    val unknown get() = visible.size - current.size
    fun summary(thai: Boolean): String {
        val ready = count(WheatVisualState.READY)
        val empty = count(WheatVisualState.EMPTY)
        val growing = count(WheatVisualState.GROWING)
        val next = current.values.mapNotNull { it.expectedAt }.minOrNull()
        val seconds = next?.let { max(0,(it-time+999)/1000) }
        val summary = if (thai) "สุก $ready · โต $growing · ว่าง $empty · ? $unknown\nถูกบัง ${obscured.size} · นอกจอ ${outside.size}"
            else "Ripe $ready · Growing $growing · Empty $empty · ? $unknown\nObscured ${obscured.size} · Offscreen ${outside.size}"
        return if (seconds == null) summary else summary + if (thai) "\nตรวจซ้ำใน ≈ $seconds วิ" else "\nRecheck in ≈ ${seconds}s"
    }
}

/** A tiny RGB strip along each of the four fixed rails, omitting the changing order cards.
 * The midpoint of the lower rail is retained in world-grid coordinates. */
internal data class RailSample(val col: Double,val row: Double,val rgb: List<Int>) {
    companion object {
        const val LENGTH = 32
        fun capture(plan: FarmPlan,reading: FarmReading,frame: HarvestFrame,mask: FrameMask?): RailSample? {
            val box = reading.visible ?: return null
            val camera = reading.pose ?: return null
            if (!reading.ready || !reading.boardMatched) return null
            val v=LivePlotViewport(frame.w,frame.h,0,0,frame.w,frame.h)
            val corners=BoardGuide.corners(box,v)
            val result=ArrayList<Int>(LENGTH*4)
            for (edge in 0..3) {
                val a=corners[edge]
                val b=corners[(edge+1)%4]
                for (i in 0 until LENGTH) {
                    val t=(i+.5)/LENGTH
                    val x=(((a.x+(b.x-a.x)*t)*.96/1e6+box.cx*.04)*frame.w).roundToInt()
                    val y=(((a.y+(b.y-a.y)*t)*.96/1e6+box.cy*.04)*frame.h).roundToInt()
                    if (x !in 0 until frame.w || y !in 0 until frame.h || mask?.contains(x,y)==true) return null
                    result.add(frame.rgb[y*frame.w+x] and 0xffffff)
                }
            }
            val base=CalibrationPoint((corners[2].x+corners[3].x)/2,(corners[2].y+corners[3].y)/2)
            val (x,y)=plan.coordinates(base,camera)
            return RailSample(x,y,result)
        }
    }
}

/** Conservative image gate in addition to Android foreground, orientation and capture timestamps. */
internal object FarmScreen {
    fun obscured(frame: HarvestFrame, mask: FrameMask?): Boolean {
        val w = frame.w
        val h = frame.h
        if (w <= h || h < 120) return true
        var n = 0
        var dark = 0
        var paper = 0
        var flat = 0
        for (y in h/4 until 3*h/4 step 5) for (x in w/4 until 3*w/4 step 5) {
            if (mask?.contains(x,y) == true) continue
            val c = frame.rgb[y*w+x]
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            n++
            if (maxOf(r,g,b)<54) dark++
            if (r>205 && g>170 && b>105 && r>=g && g>=b-10) paper++
            if (c == frame.rgb[y*w+x+4] && c == frame.rgb[(y+4)*w+x]) flat++
        }
        return n < 48 || dark*10>n*7 || paper*10>n*7 || flat*100>n*96
    }
}

internal data class CropEvidence(val state: WheatVisualState,val score: Int)
internal object WheatReader {
    /** The footprint was checked for visibility before sampling. No inference from elapsed time. */
    fun classify(frame: HarvestFrame, cell: FarmCell, corners: List<OverlayPoint>,
                 center: OverlayPoint, width: Int, height: Int, model: ObjectClassifier): CropEvidence? {
        if (width<20 || height<12 || center.x-width/2<0 || center.y-height/2<0 ||
            center.x+width/2>=frame.w || center.y+height/2>=frame.h) return null
        if (PlantVision.selected(frame,center,width,height)) return null
        val predicted = if (model.labels.size<2) null else model.predict(
            ObjectFeatures.describe(frame,listOf(GridPolygon(cell,corners))))
        return evidence(frame,center,width,height,predicted,dense=false)
    }

    // Also used by automatic proposals, after the caller has checked the box.
    fun evidence(frame: HarvestFrame, center: OverlayPoint, width: Int, height: Int,
                 predicted: Place? = null, dense: Boolean=true): CropEvidence? {
        var gold = 0
        var green = 0
        var soil = 0
        var n = 0
        var hi = 0
        var lo = 255
        var textured = 0
        // Grass beside a fence also contains green and brown pixels. A growing patch
        // must show shoots interspersed with soil across its width.
        val bands = IntArray(12)
        // Auto boxes are cheap enough to sample densely. A narrow row of shoots can
        // fall between every pair of fixed sample columns after a small zoom.
        val rx = if (dense) (width/3).coerceIn(8,80) else 8
        val ry = if (dense) (height*5/18).coerceIn(5,45) else 5
        for (v in -ry..ry) {
            var previous = -1
            for (u in -rx..rx) {
                if (abs(u)*8*ry+abs(v)*5*rx>8*rx*ry) continue
                val x = center.x+u*width/(3*rx)
                val y = center.y+v*height*5/(18*ry)
                val rgb = frame.rgb[y*frame.w+x]
                val r = rgb shr 16 and 255
                val g = rgb shr 8 and 255
                val b = rgb and 255
                n++
                if (HarvestVision.wheat(rgb)) gold++
                val band = (u+rx)*4/(2*rx+1)
                bands[band]++
                if (g>r+14 && g>b+30 && g>65) {
                    green++
                    bands[4+band]++
                }
                if (r in 97..237 && g in 33..144 && r-g in 42..142 && g-b in 14..91) {
                    soil++
                    bands[8+band]++
                }
                hi = maxOf(hi,g)
                lo = minOf(lo,g)
                if (previous>=0 && abs(previous-g)>=14) textured++
                previous = g
            }
        }
        if (predicted != null && !predicted.plot) return null
        val result = when {
            gold*100 >= n*63 && hi-lo>=22 && textured*127>=7*n ->
                CropEvidence(WheatVisualState.READY,gold*100/n)
            PlantVision.isSoil(frame,center,width,height) ->
                CropEvidence(WheatVisualState.EMPTY,soil*100/n)
            green*100>=n*18 && gold*100<n*16 && textured*127>=10*n &&
                (soil*100>=n*12 || predicted==Place.GROWING) &&
                (!dense || (0..3).all { minOf(bands[4+it],bands[8+it])*20>=bands[it] }) ->
                CropEvidence(WheatVisualState.GROWING,green*100/n)
            else -> return null
        }
        val expected = when (result.state) {
            WheatVisualState.READY -> Place.RIPE
            WheatVisualState.GROWING -> Place.GROWING
            else -> Place.SOIL
        }
        return result.takeIf { predicted==null || ObjectClassifier.compatible(expected,predicted) }
    }
}

/** One instance per map and vision worker. The UI only receives immutable snapshots. */
internal class WorldSurvey(initial: SurveySnapshot) {
    private var memory = initial
    private var lastPlan: FarmPlan? = null
    private var classifier = ObjectClassifier(emptyList())
    private var previous = emptyMap<FarmCell,WheatVisualState>()
    private var lastTime = 0L
    fun pause() { previous = emptyMap(); lastTime = 0 }

    fun observe(plan: FarmPlan, reading: FarmReading, frame: HarvestFrame, mask: FrameMask?,
                now: Long, keys: List<SceneKey>): SurveyFrame? {
        val pose = reading.pose
        if (!reading.ready || pose == null) { pause(); return null }
        if (lastPlan !== plan) {
            classifier = ObjectClassifier.train(plan)
            lastPlan = plan
            pause()
        }
        if (now-lastTime !in 1..5_000) pause()
        lastTime = now
        val w = frame.w
        val h = frame.h
        val seen = linkedSetOf<FarmCell>()
        val obscured = mutableSetOf<FarmCell>()
        val current = mutableMapOf<FarmCell,CropRecord>()
        val candidates = mutableMapOf<FarmCell,WheatVisualState>()
        val history = SurveyCodec.restrict(plan,memory)
        val crops = history.crops.toMutableMap()
        val game = plan.game.pixels(w,h)
        val footprint = plan.game.outline.corners.map { plan.cellAt(it,pose) }
        val left = footprint.minOf { it.col }-1
        val right = footprint.maxOf { it.col }+1
        val top = footprint.minOf { it.row }-1
        val bottom = footprint.maxOf { it.row }+1
        if ((right-left+1L)*(bottom-top+1L) !in 1..12000L) { pause(); return null }
        fun pixel(p: CalibrationPoint) = OverlayPoint((p.x*w.toDouble()/1e6).roundToInt(),
            (p.y*h.toDouble()/1e6).roundToInt())
        val bounds=plan.game
        val center = plan.cellAt(CalibrationPoint((bounds.left+bounds.right)/2,(bounds.top+bounds.bottom)/2),pose)
        for (r in top..bottom) for (c in left..right) {
            val cell = FarmCell(c,r)
            val corners = pose.project(plan.field.cell(c,r)).corners.map(::pixel)
            val x0 = corners.minOf { it.x }
            val x1 = corners.maxOf { it.x }
            val y0 = corners.minOf { it.y }
            val y1 = corners.maxOf { it.y }
            if (x1<game.x || x0>=game.x+game.width || y1<game.y || y0>=game.y+game.height) continue
            if (x0<game.x+game.width/12 || y0<game.y+game.height/10 ||
                x1>=game.x+game.width-game.width/12 || y1>=game.y+game.height-game.height/8 ||
                (mask!=null && x1>=mask.left && x0<=mask.right && y1>=mask.top && y0<=mask.bottom)) {
                if (cell in plan.wheatCells) obscured += cell
                continue
            }
            seen += cell
            if (cell !in plan.wheatCells) continue
            val result = WheatReader.classify(frame,cell,corners,pixel(pose.project(plan.field.at(c.toDouble(),r.toDouble()))),
                x1-x0,y1-y0,classifier) ?: continue
            candidates[cell] = result.state
            if (previous[cell]!=result.state) continue
            val old = crops[cell]
            val eta = when {
                result.state != WheatVisualState.GROWING -> null
                old?.state == WheatVisualState.GROWING -> old.expectedAt
                old?.state == WheatVisualState.EMPTY && now-old.observed in 0..15_000 -> now+120_000L
                else -> null
            }
            val record = CropRecord(result.state,now,result.score,eta)
            if (cell in crops || crops.size<SurveyCodec.LIMIT) crops[cell] = record
            current[cell] = record
        }
        previous = candidates
        val explored = LinkedHashSet(memory.explored)
        for (cell in seen) if (explored.size<MAX_EXPLORED) explored.add(cell)
        val visits = history.visits.toMutableMap()
        for ((_,item) in plan.places) {
            if (item.anchor?.key in reading.corrections)
                visits[item.uid] = ObjectVisit(now,reading.confidence,true)
        }
        val outside = plan.wheatCells - seen - obscured
        val direction = listOf("←","→","↑","↓").associateWith { arrow ->
            var unexplored = 0
            for (cell in seen) {
                val p = pose.project(plan.field.at(cell.col.toDouble(),cell.row.toDouble()))
                val next = when (arrow) {
                    "←" -> p.copy(x=p.x+480000)
                    "→" -> p.copy(x=p.x-480000)
                    "↑" -> p.copy(y=p.y+380000)
                    else -> p.copy(y=p.y-380000)
                }
                if (plan.cellAt(next,pose) !in explored) unexplored++
            }
            unexplored
        }.maxByOrNull { it.value }?.takeIf { it.value>0 }?.key.orEmpty()
        val rails=memory.rails ?: RailSample.capture(plan,reading,frame,mask)
        memory = SurveySnapshot(explored,crops,visits,keys,rails)
        return SurveyFrame(memory,current,outside,obscured,seen.intersect(plan.wheatCells),if (center in seen) direction else "",now)
    }

    companion object { const val MAX_EXPLORED = 16384 }
}
