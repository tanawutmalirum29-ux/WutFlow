package com.wutflow.app

/** A proposal (or the fixed bakery slot) is not enough to identify the
 * production building. Look for its pale dome, blue-gray door and brick
 * course in their relative positions. Never promote a different oven. */
internal object BakeryEvidence {
    const val ID = "machine.bakery"

    fun visible(f: HarvestFrame, box: ScanBox): Boolean {
        if (!box.fits(f.w,f.h)) return false
        var dome = 0
        var door = 0
        var brick = 0
        var domeY = 0
        var doorY = 0
        var brickY = 0
        for (j in 0 until 32) for (i in 3..28) {
            val x = box.x + (2*i+1)*box.w/64
            val y = box.y + (2*j+1)*box.h/64
            val c = f.rgb[y*f.w+x]
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            when {
                j <= 17 && i <= 22 && r >= 183 && g >= 152 && b >= 99 &&
                    r-g in -4..51 && g-b in 8..75 -> { dome++; domeY += j }
                j in 4..26 && i >= 8 && b-r >= 15 && b >= g+3 &&
                    r < 155 && g >= r-7 && b < 220 -> { door++; doorY += j }
                j >= 9 && r >= 125 && r-g in 32..114 && g-b in 17..90 &&
                    g in 66..177 -> { brick++; brickY += j }
            }
        }
        val partial = box.hint == ScanHint.LAYOUT && box.strongLayout && box.expectedId == ID
        if (dome < 12 || door < 6 || brick < (if (partial) 6 else 18)) return false
        return domeY.toDouble()/dome + 1 < doorY.toDouble()/door && brickY.toDouble()/brick > domeY.toDouble()/dome + 3
    }

    /** Manual review keeps the scores and the option to correct the label. */
    fun review(f: HarvestFrame, result: Neighbors): Neighbors {
        if (result.best?.id != ID || visible(f,ScanBox(0,0,f.w,f.h))) return result
        return result.copy(best=null)
    }
}
