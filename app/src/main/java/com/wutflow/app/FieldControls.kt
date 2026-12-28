package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Temporary UI. Never part of a farm, a recommendation or a training sample. */
internal data class FieldControls(val sickle: Boolean = false, val page: Int? = null) {
    fun text(thai: Boolean): String {
        if (sickle) return if (thai) "พบเคียวที่แปลงข้าวสุก" else "Sickle over ripe wheat"
        val title = if (thai) "เมนูเมล็ดพันธุ์" else "Seed picker"
        val current = page ?: return title + if (thai) " · ยังไม่ทราบหน้า" else " · Unknown page"
        val target = when (current) {
            1 -> if (thai) " · พบข้าวสาลี" else " · Wheat visible"
            3 -> if (thai) " · พบมะเขือเทศ" else " · Tomato visible"
            else -> ""
        }
        return "$title $current/5$target"
    }
}

internal object FieldMenu {
    private data class Button(val x: Int,val y: Int,val width: Int)

    /** The two circular paging buttons are in the same row, with mirrored white chevrons. */
    private fun buttons(f: HarvestFrame,mask: FrameMask?): List<Button> {
        val w = f.w/2
        val h = f.h/2
        val pixels = ByteArray(w*h)
        for (y in 1 until h-1) for (x in 1 until w-1) {
            val c = f.rgb[(y*f.w+x)*2]
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            if (r>201 && g in 105..219 && r-g in 32..139 && b<110 && g-b>48 &&
                mask?.contains(x*2,y*2)!=true) pixels[y*w+x] = 1
        }
        val out = mutableListOf<Button>()
        val q = IntArray(w*h)
        val offsets = intArrayOf(1,-1,w,-w,w+1,w-1,1-w,-1-w)
        for (i in pixels.indices) {
            if (pixels[i].toInt()==0) continue
            var left = w
            var right = 0
            var top = h
            var bottom = 0
            var first = 0
            var end = 1
            q[0] = i
            pixels[i] = 0
            while (first<end) {
                val k = q[first++]
                left = minOf(left,k%w)
                right = maxOf(right,k%w)
                top = minOf(top,k/w)
                bottom = maxOf(bottom,k/w)
                for (s in offsets) if (pixels[k+s].toInt()!=0) {
                    pixels[k+s] = 0
                    q[end++] = k+s
                }
            }
            val dx = right-left+1
            val dy = bottom-top+1
            if (dx !in maxOf(7,w/45)..w/11 || dy*10 !in dx*8..dx*12 ||
                end*100 !in dx*dy*32..dx*dy*77) continue
            var white = 0
            for (y in top..bottom) for (x in left..right) {
                val c = f.rgb[2*(y*f.w+x)]
                if ((c shr 16 and 255)>214 && (c shr 8 and 255)>206 && (c and 255)>174) white++
            }
            if (white*100>=dx*dy*12) out += Button(left+right,top+bottom,dx*2)
            if (out.size>32) return emptyList()
        }
        return out
    }

    // The five narrow white page numerals. Verify against the item beside the rightmost
    // quantity badge. Never deduce the page from how often a button was pressed.
    private val digits = listOf(
        intArrayOf(12,28,28,12,12,12,12,12,12,12,12,12,12,12),
        intArrayOf(24,60,126,6,6,6,14,12,28,56,56,112,124,124),
        intArrayOf(56,126,126,14,6,14,28,28,30,6,6,6,14,126),
        intArrayOf(0,24,24,56,62,62,126,126,254,255,127,14,6,6),
        intArrayOf(124,126,124,112,112,112,124,126,14,6,6,6,14,124))

    private fun readPage(f: HarvestFrame,x: Int,y: Int,span: Int): Int? {
        var gold = 0
        var red = 0
        var violet = 0
        var green = 0
        var pale = 0
        fun pixel(dx: Int,dy: Int) = f.rgb[(y+(dy*span/100.0).roundToInt())*f.w+
            x+(dx*span/100.0).roundToInt()]
        for (v in -112..-88 step 2) for (u in 88..112 step 2) {
            val c = pixel(u,v)
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            if (r>218 && g>157 && b<58) gold++
            if (b>r+12 && b>120) violet++
            if (r>210 && r-g>107) red++
            if (g>r+5 && g>94) green++
            if (r>185 && g>172 && b>151) pale++
        }
        val icon = when {
            gold>=56 && green<14 -> 1
            violet>=78 -> 2
            red>=55 && green<17 -> 3
            green>=26 && gold<36 && pale<35 -> 4
            pale>=62 && green>=5 -> 5
            else -> return null
        }
        val errors = IntArray(5) { 112 }
        val rows = IntArray(14)
        for (dy in 21..28) for (dx in -13..-7) {
            for (j in rows.indices) {
                var bits = 0
                for (i in 0..7) {
                    val c = pixel(dx+i-4,dy+j-7)
                    val white = (c shr 16 and 255)>174 && (c shr 8 and 255)>174 && (c and 255)>174
                    bits = bits*2+if (white) 1 else 0
                }
                rows[j] = bits
            }
            for (d in digits.indices) {
                var n = 0
                for (j in rows.indices) n += (rows[j] xor digits[d][j]).countOneBits()
                errors[d] = minOf(errors[d],n)
            }
        }
        return icon.takeIf { errors[icon-1]<=26 && errors[icon-1]<=errors.min()+2 }
    }

    // The blade detector alone can match an arrow next to a seed. A selected crop also
    // has a white lower edge with golden pixels immediately above it.
    private fun harvest(f: HarvestFrame,mask: FrameMask?): Boolean {
        var gold = 0
        for (y in 2 until f.h step 6) for (x in 2 until f.w step 6) {
            if (HarvestVision.wheat(f.rgb[y*f.w+x])) gold++
        }
        if (gold*36<f.w*f.h/80) return false
        val p = HarvestVision.sickle(f,0,0,f.w,f.h) ?: return false
        if (mask?.contains(p.x,p.y)==true) return false
        for (size in maxOf(16,f.w/23)..f.w/8 step 2) {
            if (p.x+size*2>=f.w || p.y+size*2>=f.h) continue
            for (offset in -size/4..size/4 step 2) {
                var hits = 0
                for (i in 0..11) {
                    val x = p.x+size*(6+i)/10
                    val y = p.y+size*(19+i)/20+offset
                    if (mask?.contains(x,y)==true) continue
                    val above = f.rgb[(y-size/5)*f.w+x]
                    if (!HarvestVision.wheat(above)) continue
                    for (dy in -1..1) {
                        val c = f.rgb[(y+dy)*f.w+x]
                        if ((c shr 16 and 255)>227 && (c shr 8 and 255)>216 && (c and 255)>185) {
                            hits++
                            break
                        }
                    }
                }
                if (hits>=6) return true
            }
        }
        return false
    }

    fun find(f: HarvestFrame,mask: FrameMask?): FieldControls? {
        if (f.w<=f.h || f.h<120) return null
        val buttons = buttons(f,mask)
        for (a in buttons) for (b in buttons) {
            val span = b.x-a.x
            if (span*10 !in a.width*28..a.width*42 || span*10 !in b.width*28..b.width*42 ||
                abs(a.y-b.y)>a.width/6) continue
            val x = (a.x+b.x)/2
            val y = (a.y+b.y)/2
            if (x+span*12/10>=f.w || y-span*13/10<0 || y+span*4/10>=f.h) continue
            var black = 0
            var white = 0
            for (i in x-span*15/100..x+span*15/100) for (j in y+span*15/100..y+span*35/100) {
                val c = f.rgb[j*f.w+i]
                if ((c shr 16 and 255)<100 && (c shr 8 and 255)<100 && (c and 255)<100) black++
                if ((c shr 16 and 255)>185 && (c shr 8 and 255)>185 && (c and 255)>185) white++
            }
            if (minOf(black,white)*160<span*span) continue
            val covered = mask!=null && mask.left<=x+span*12/10 && mask.right>=x-span/5 &&
                mask.top<=y+span*4/10 && mask.bottom>=y-span*13/10
            return FieldControls(page=if (covered) null else readPage(f,x,y,span))
        }
        return if (harvest(f,mask)) FieldControls(sickle=true) else null
    }
}
