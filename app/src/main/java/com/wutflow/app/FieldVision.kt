package com.wutflow.app

import kotlin.math.abs

/** A transient segmentation of visible vegetation. Samples describe the image, never game tiles.
 * Keep the full outline for the current review only. The atlas persists a box and descriptor. */
internal class FieldShape(val step: Int, val columns: Int, val cells: IntArray) {
    fun covers(x: Int,y: Int): Boolean {
        if (x<0 || y<0 || x/step>=columns) return false
        return cells.binarySearch(y/step*columns+x/step)>=0
    }
}

/** Recover large adjacent areas before proposing individual foreground objects. In particular,
 * tomato foliage must never turn the red fruit into soil or the yellow highlights into wheat. */
internal object FieldVision {
    private const val WHEAT = 1
    private const val SOIL = 2
    private const val TOMATO = 3
    private data class Patch(val kind: Int,val points: IntArray,val box: ObjectBox)

    // Look across and along the diagonal furrows. A brown road or plank lacks the repeated
    // cross-furrow contrast. Red tomatoes require green foliage in the same neighbourhood.
    private fun material(f: HarvestFrame,x: Int,y: Int,d: Int): Int {
        var red = 0
        var leaves = 0
        var yellow = 0
        var earth = 0
        var along = 0
        var across = 0
        var sum = 0
        var squared = 0
        val a = d*(f.w+2)
        val b = d*(2*f.w-1)
        for (v in -3..3) for (u in -3..3) {
            val i = (y+v*2*d)*f.w+x+u*2*d
            val c = f.rgb[i]
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val blue = c and 255
            if (r>=190 && g>=149 && r-g in -3..79 && g-blue>=95 && blue<=94) {
                yellow++
                sum += g
                squared += g*g
            }
            if (r>=188 && g in 23..132 && r-g>109 && blue<80 && g-blue<88) red++
            if (g>71 && g>r+3 && g>blue+39 && r<142 && blue<88) leaves++
            if (r in 105..232 && g in 36..138 && r-g in 49..128 && g-blue in 21..88 && blue<79) {
                earth++
                along += abs(r-(f.rgb[i+a] shr 16 and 255))
                across += abs(r-(f.rgb[i+b] shr 16 and 255))
            }
        }
        return when {
            yellow>=34 && squared*yellow-sum*sum>yellow*yellow*23 -> WHEAT
            earth>=39 && across>=earth*10 && across*5>along*8 -> SOIL
            red>=6 && leaves>=2 && yellow<20 -> TOMATO
            else -> 0
        }
    }

    fun detect(f: HarvestFrame,mask: FrameMask?): List<Detection> {
        if (f.w<=f.h || f.h<120) return emptyList()
        val d = if (f.w>=880) 2 else 1
        val step = 4*d
        val w = f.w/step
        val h = f.h/step
        val kinds = ByteArray(w*h)
        val margin = d*9
        for (row in 2 until h-2) for (col in 2 until w-2) {
            val x = col*step+step/2
            val y = row*step+step/2
            if (mask!=null && x in mask.left-margin..mask.right+margin &&
                y in mask.top-margin..mask.bottom+margin) continue
            kinds[row*w+col] = material(f,x,y,d).toByte()
        }
        // Fill only local gaps within the same material. Different crops never share a sample.
        val joined = kinds.copyOf()
        for (row in 2 until h-2) for (col in 2 until w-2) {
            val i = row*w+col
            var same = 0
            var fruit = 0
            for (j in -1..1) for (k in -1..1) {
                val t = kinds[i+j*w+k]
                if (t==kinds[i]) same++
                if (t.toInt()==TOMATO) fruit++
            }
            if (kinds[i].toInt()==0 && fruit>=5) joined[i]=TOMATO.toByte()
            else if (same<3) joined[i]=0
        }
        val patches = mutableListOf<Patch>()
        val queue = IntArray(w*h)
        val steps = intArrayOf(1,-1,w,-w)
        for (start in joined.indices) {
            val kind = joined[start]
            if (kind.toInt()==0) continue
            var left = w
            var right = 0
            var top = h
            var bottom = 0
            var head = 0
            var tail = 1
            joined[start] = 0
            queue[0] = start
            while (head<tail) {
                val k = queue[head++]
                val x = k%w
                val y = k/w
                left = minOf(left,x)
                right = maxOf(right,x+1)
                top = minOf(top,y)
                bottom = maxOf(bottom,y+1)
                for (offset in steps) if (joined[k+offset]==kind) {
                    joined[k+offset] = 0
                    queue[tail++] = k+offset
                }
            }
            if (tail<16 || right-left<6 || bottom-top<4) continue
            val box = ObjectBox((left+right)*.5*step/f.w,(top+bottom)*.5*step/f.h,
                (right-left)*step.toDouble()/f.w,(bottom-top)*step.toDouble()/f.h)
            patches.add(Patch(kind.toInt(),queue.copyOf(tail),box))
        }
        val large = maxOf(90,w*h/67)
        val hasSoil = patches.any { it.kind==SOIL && it.points.size>=large }
        return patches.filter {
            val minArea = when {
                it.kind==SOIL && hasSoil -> maxOf(16,w*h/900)
                it.kind==TOMATO -> maxOf(78,w*h/110)
                else -> large
            }
            it.points.size>=minArea
        }.sortedByDescending { it.points.size }.take(12).map { p ->
            p.points.sort()
            val label = when (p.kind) {
                WHEAT -> Identity.local(Place.RIPE)
                SOIL -> Identity.local(Place.SOIL)
                else -> Identity("crop.tomato","มะเขือเทศ","Tomato","crop",Place.TOMATO)
            }
            val state = when (p.kind) {
                WHEAT -> WheatVisualState.READY
                SOIL -> WheatVisualState.EMPTY
                else -> WheatVisualState.UNKNOWN
            }
            Detection(p.box,label,state,0,Appearance.from(f,p.box.crop(f)),shape=FieldShape(step,w,p.points))
        }
    }
}
