package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Local refinement of an independently identified owner shop. Its striped
 * roof locates the stand. Only an exposed recess inside the wooden tray is
 * actionable. The animated yellow sign often obscures the center of the box. */
internal object ShopTray {
    private fun wood(c: Int, rim: Boolean): Boolean {
        val r = c shr 16 and 255
        val g = c shr 8 and 255
        val b = c and 255
        if (r-g !in 35..91 || g-b !in 25..82) return false
        return if (rim) r >= 187 && g >= 119 && b >= 55
            else r in 112..184 && g in 63..117 && b in 18..78
    }

    fun locate(f: HarvestFrame, box: ScanBox, mask: ScanBox?): OverlayPoint? {
        if (!box.fits(f.w,f.h) || mask?.overlaps(box)==true || box.w < 55 ||
            box.w.toDouble()/box.h !in .74..1.18) return null
        var pink = 0
        var yellow = 0
        // Native stand above the tray. Do not infer a tray from a brown
        // patch on the road, from a badge, or from map geometry alone.
        for (y in box.y until box.y+box.h*45/100 step 2)
            for (x in box.x+box.w/6 until box.right-box.w/10 step 2) {
                val c = f.rgb[y*f.w+x]
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                if (r>=175 && g in 65..205 && b>=g+12 && r-g>=35 && r-b>=25 && b>=90) pink++
                if (r>=170 && g>=145 && g*100>=r*82 && g-b>=50 && b in 45..170) yellow++
            }
        if (minOf(pink,yellow)*100 < box.w*box.h) return null

        val radius = maxOf(2,box.h/45)
        val cx = box.x + box.w/2
        val cy = box.y + (box.h*.555).roundToInt()
        val stride = maxOf(1,box.w/100)
        val reach = box.w/15
        var best: OverlayPoint? = null
        var cost = Int.MAX_VALUE
        // Find both dark wood and a lighter lip above and below the
        // same recess. Require a clear footprint, including tap rounding.
        for (side in intArrayOf(1,-1)) {
            val origin = cx + side*(box.w*.16).roundToInt()
            for (dy in -reach..reach step stride) for (dx in -reach..reach step stride) {
                val x = origin+dx
                val y = cy+dy
                val distance = dx*dx+dy*dy
                if (distance >= cost || !wood(f.rgb[y*f.w+x],false)) continue
                val margin = maxOf(radius+2, f.h/60)
                if (x-margin < f.w*.13 || x+margin > f.w*.87 ||
                    y-margin < f.h*.15 || y+margin > f.h*.79) continue
                if (abs(x-cx) < box.w/10) continue
                var clear = true
                for (j in y-radius..y+radius) for (i in x-radius..x+radius) {
                    if (!wood(f.rgb[j*f.w+i],false)) clear = false
                }
                if (!clear) continue
                fun lip(sign:Int):Boolean {
                    for (offset in radius+1..box.h/9) {
                        val i = (y+sign*offset)*f.w+x
                        if (wood(f.rgb[i],true) &&
                            (wood(f.rgb[i-1],true) || wood(f.rgb[i+1],true))) return true
                    }
                    return false
                }
                if (!lip(-1) || !lip(1)) continue
                best = OverlayPoint(x,y)
                cost = distance
            }
        }
        return best
    }
}
