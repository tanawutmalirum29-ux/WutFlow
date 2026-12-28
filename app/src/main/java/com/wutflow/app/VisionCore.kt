package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class VisionTask { SURVEY, WHEAT, TEACH }

internal fun ObjectBox.crop(frame: HarvestFrame): CropRegion {
    val left = ((cx-width/2)*frame.w).roundToInt().coerceIn(0,frame.w-1)
    val top = ((cy-height/2)*frame.h).roundToInt().coerceIn(0,frame.h-1)
    val right = ((cx+width/2)*frame.w).roundToInt().coerceIn(left+1,frame.w)
    val bottom = ((cy+height/2)*frame.h).roundToInt().coerceIn(top+1,frame.h)
    return CropRegion(left,top,right-left,bottom-top)
}

internal fun ObjectBox.iou(other: ObjectBox): Double {
    val dx = minOf(width,other.width,(width+other.width)/2-abs(cx-other.cx))
    val dy = minOf(height,other.height,(height+other.height)/2-abs(cy-other.cy))
    if (dx<=0 || dy<=0) return 0.0
    return dx*dy/(width*height+other.width*other.height-dx*dy)
}

private fun ObjectBox.containsCenter(other: ObjectBox) =
    abs(cx-other.cx)<width/2 && abs(cy-other.cy)<height/2

internal fun ObjectBox.visible(frame: HarvestFrame, mask: FrameMask?, topMargin: Double=.065): Boolean {
    if (cx-width/2<.045 || cy-height/2<topMargin || cx+width/2>.955 || cy+height/2>.935) return false
    val r = crop(frame)
    return mask == null || r.x>mask.right || r.y>mask.bottom ||
        r.x+r.width<mask.left || r.y+r.height<mask.top
}

internal fun HarvestFrame.cut(box: ObjectBox): HarvestFrame {
    val r = box.crop(this)
    val pixels = IntArray(r.width*r.height)
    for (y in 0 until r.height) {
        val start = (r.y+y)*w+r.x
        rgb.copyInto(pixels,y*r.width,start,start+r.width)
    }
    return HarvestFrame(r.width,r.height,pixels)
}

/** Low-resolution colour descriptor for association only. Never enters the training set. */
internal class Appearance(val bytes: ByteArray) {
    fun distance(other: Appearance): Double {
        var total = 0
        for (i in bytes.indices) total += abs((bytes[i].toInt() and 255)-(other.bytes[i].toInt() and 255))
        return total.toDouble()/SIZE
    }

    companion object {
        const val SIZE = 4*4*3
        fun from(f: HarvestFrame,r: CropRegion): Appearance {
            val data = ByteArray(SIZE)
            for (j in 0..3) for (i in 0..3) {
                var red = 0
                var green = 0
                var blue = 0
                for (v in 0..3) for (u in 0..3) {
                    val x = r.x + ((i*4+u)*2+1)*r.width/32
                    val y = r.y + ((j*4+v)*2+1)*r.height/32
                    val c = f.rgb[y*f.w+x]
                    red += c shr 16 and 255
                    green += c shr 8 and 255
                    blue += c and 255
                }
                val k = (j*4+i)*3
                data[k] = (red/16).toByte()
                data[k+1] = (green/16).toByte()
                data[k+2] = (blue/16).toByte()
            }
            return Appearance(data)
        }
    }
}

internal data class Detection(val box: ObjectBox, val label: Identity?, val state: WheatVisualState,
                              val score: Int, val look: Appearance, val id: Int? = null,
                              val suggestions: List<Identity> = emptyList(), val shape: FieldShape? = null) {
    val plot get() = label?.kind?.plot == true
}

internal data class VisionScan(val objects: List<Detection>, val sickle: Boolean, val seed: Boolean) {
    fun recommendation() = when {
        objects.any { it.state==WheatVisualState.READY } -> WheatRecommendation.CHECK_STORAGE_AND_HARVEST_REPLANT
        objects.any { it.state==WheatVisualState.EMPTY } -> WheatRecommendation.CHECK_SEED_AND_PLANT
        objects.any { it.state==WheatVisualState.GROWING } -> WheatRecommendation.WAIT
        else -> WheatRecommendation.OBSERVE_AGAIN
    }
}

/** Propose connected regions from pixels, independent of the camera and any stored map.
 * A continuous patch without a visible separation is one region, never a guessed tile count. */
internal object VisionCore {
    private const val GOLD = 1
    private const val EARTH = 2
    private const val OTHER = 3
    private data class Region(val box: ObjectBox, val type: Int, val area: Int)

    private fun type(c: Int): Int {
        if (HarvestVision.wheat(c)) return GOLD
        val r = c shr 16 and 255
        val g = c shr 8 and 255
        val b = c and 255
        if (r in 97..237 && g in 33..144 && r-g in 42..142 && g-b in 14..91) return EARTH
        if (g>r+8 && g>b+15) return 0
        return OTHER
    }

    private fun regions(f: HarvestFrame,mask: FrameMask?,general: Boolean): List<Region> {
        // Half-scale foreground masks. Four connected neighbours preserve diagonally separated plots.
        val w = f.w/2
        val h = f.h/2
        val kinds = ByteArray(w*h)
        for (y in 1 until h-1) for (x in 1 until w-1) {
            if (mask?.contains(2*x,2*y)==true) continue
            val i = y*2*f.w+x*2
            val a = type(f.rgb[i])
            val b = type(f.rgb[i+1])
            val c = type(f.rgb[i+f.w])
            val d = type(f.rgb[i+f.w+1])
            val k = when {
                a!=0 && (a==b || a==c || a==d) -> a
                b!=0 && (b==c || b==d) -> b
                c==d -> c
                else -> 0
            }
            if (general || k!=OTHER) kinds[y*w+x] = k.toByte()
        }
        // Bridge a narrow band of shoots across furrows. Do not grow into a different material.
        for (y in 2 until h-2) for (x in 2 until w-2) {
            val i = y*w+x
            if (kinds[i].toInt()!=0 || mask?.contains(2*x,2*y)==true) continue
            if ((kinds[i-1].toInt()==EARTH && kinds[i+1].toInt()==EARTH) ||
                (kinds[i-w].toInt()==EARTH && kinds[i+w].toInt()==EARTH)) kinds[i] = EARTH.toByte()
        }
        val queue = IntArray(w*h)
        val offsets = intArrayOf(1,-1,w,-w)
        val found = mutableListOf<Region>()
        for (start in kinds.indices) {
            val k = kinds[start]
            if (k.toInt()==0) continue
            var left = w
            var top = h
            var right = 0
            var bottom = 0
            var head = 0
            var tail = 1
            queue[0] = start
            kinds[start] = 0
            while (head<tail) {
                val i = queue[head++]
                val x = i%w
                val y = i/w
                left = minOf(left,x)
                top = minOf(top,y)
                right = maxOf(right,x+1)
                bottom = maxOf(bottom,y+1)
                for (step in offsets) if (kinds[i+step]==k) {
                    kinds[i+step] = 0
                    queue[tail++] = i+step
                }
            }
            val dw = right-left
            val dh = bottom-top
            if (dw<10 || dh<6 || dw>w*.65 || dh>h*.65 || tail<maxOf(50,w*h/900) ||
                tail*4<dw*dh || dw.toDouble()/dh !in .4..4.0) continue
            val box = ObjectBox((left+right).toDouble()/f.w,(top+bottom).toDouble()/f.h,
                2.0*dw/f.w,2.0*dh/f.h)
            if (box.visible(f,mask)) found += Region(box,k.toInt(),tail)
        }
        return found.sortedByDescending { it.area }.take(48)
    }

    fun detect(f: HarvestFrame,mask: FrameMask?,task: VisionTask,checkMenu: Boolean=true): VisionScan {
        val hits = mutableListOf<Detection>()
        if (f.h<120 || f.w<=f.h) return VisionScan(hits,false,false)
        if (checkMenu) FieldMenu.find(f,mask)?.let {
            return VisionScan(emptyList(),it.sickle,it.page==1)
        }
        val general = task!=VisionTask.WHEAT
        var seed = false
        val machines = if (general) MachineVision.detect(f,mask) else emptyList()
        hits += machines
        fun machinePart(b: ObjectBox) = machines.any { it.box.containsCenter(b) }
        if (general) BoardVision.find(f,mask)?.takeIf { it.visible(f,mask) && !machinePart(it) }?.let {
            hits += Detection(it,Identity.local(Place.BOARD),WheatVisualState.UNKNOWN,0,Appearance.from(f,it.crop(f)))
        }
        val fields = FieldVision.detect(f,mask).filterNot { machinePart(it.box) }
        hits += fields
        val wideField = fields.any { it.state!=WheatVisualState.UNKNOWN }
        val proposals = regions(f,mask,general)
        for ((box,type,_) in proposals) {
            // Keep machine components inside the parent box, even when the product changes.
            if (machinePart(box) || hits.any { it.box.iou(box)>.4 }) continue
            val r = box.crop(f)
            val p = OverlayPoint(r.x+r.width/2,r.y+r.height/2)
            if (fields.any { it.shape?.covers(p.x,p.y)==true }) continue
            val plot = type!=OTHER && r.width.toDouble()/r.height in .85..3.8
            val evidence = if (plot) WheatReader.evidence(f,p,r.width,r.height) else null
            val state = evidence?.state ?: WheatVisualState.UNKNOWN
            if (wideField && state==WheatVisualState.READY && type==GOLD && r.width*r.height<f.w*f.h/45) continue
            if (task==VisionTask.WHEAT && state==WheatVisualState.UNKNOWN) continue
            if (state==WheatVisualState.EMPTY && PlantVision.selected(f,p,r.width,r.height)) {
                if (!seed) seed = PlantVision.seedIcon(f,p)!=null
                continue
            }
            val label = when (state) {
                WheatVisualState.READY -> Identity.local(Place.RIPE)
                WheatVisualState.EMPTY -> Identity.local(Place.SOIL)
                WheatVisualState.GROWING -> Identity.local(Place.GROWING)
                WheatVisualState.UNKNOWN -> null
            }
            if (label==null && f.cut(box).sharpness()<.1) continue
            hits += Detection(box,label,state,evidence?.score ?: 0,Appearance.from(f,r))
        }
        return VisionScan(hits,false,seed)
    }
}
