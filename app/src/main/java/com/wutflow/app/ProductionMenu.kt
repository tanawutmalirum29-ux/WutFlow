package com.wutflow.app

internal data class ProductionSlots(val top: Int,val rail: Int,val side: Int) {
    fun aligned(y: Int,size: Int) = top-y in size*23/100..size*48/100 && size in side*2..side*6
    fun beside(x: Int,size: Int) = rail-x in size*4/10..size*16/10
}

/** A row of square queue slots is a screen overlay, never a landmark. Detect paired horizontal
 * highlights with three matching vertical rails. Neither the UI language nor item count matters. */
internal object ProductionMenu {
    fun find(f: HarvestFrame, mask: FrameMask?): ProductionSlots? {
        val w = f.w
        val h = f.h
        if (h<120 || w<=h) return null
        val d = maxOf(2,w/400)
        fun sum(c: Int) = (c shr 16 and 255)+(c shr 8 and 255)+(c and 255)
        fun ridge(x: Int,y: Int,stride: Int): Boolean {
            val i = y*w+x
            val c = f.rgb[i]
            if ((c shr 16 and 255)<159 || (c shr 8 and 255)<155 || (c and 255)<94 ||
                mask?.contains(x,y)==true) return false
            val cut = sum(c)-63
            return sum(f.rgb[i-stride])<cut && sum(f.rgb[i+stride])<cut
        }
        val rows = mutableListOf<Int>()
        for (y in h/5 until h*9/10) {
            var edges = 0
            for (x in d until w-d step 2) if (ridge(x,y,d*w)) edges++
            if (edges*2>w/8) rows.add(y)
            if (rows.size>20) return null
        }
        if (rows.size<2) return null
        val rails = BooleanArray(w)
        var pairs = 0
        for (top in rows) for (bottom in rows) {
            val side = bottom-top
            if (side !in maxOf(14,w/22)..w/8) continue
            if (++pairs>12) return null
            for (x in d until w-d) {
                var count = 0
                for (y in top+2 until bottom-1) if (ridge(x,y,d)) count++
                rails[x] = count*10>=side*3
            }
            val lo = side*9/10
            val hi = side*12/10
            for (x in d until w-2*lo) if (rails[x]) {
                if ((x+lo..minOf(w-1,x+hi)).none { rails[it] }) continue
                if ((x+2*lo..minOf(w-1,x+2*hi)).any { rails[it] }) return ProductionSlots(top,x,side)
            }
        }
        return null
    }
}
