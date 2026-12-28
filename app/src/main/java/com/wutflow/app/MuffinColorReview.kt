package com.wutflow.app

/**
 * Optional read-only second opinion for three explicitly taught bakery products.
 * Never recognizes a type absent from memory, never produces a game gesture,
 * and does not change the global embedding confidence thresholds.
 */
internal object MuffinColorReview {
    private val ids = listOf("product.raspberry_muffin", "product.blackberry_muffin", "product.blueberry_muffin")
    data class Result(val neighbors: Neighbors, val colorReviewed: Boolean = false)

    fun review(frame: HarvestFrame, original: Neighbors, available: Set<String>, thresholds: Thresholds): Result {
        // Only an isolated crop of one object (manual tester or badge-localized product) may call this.
        if (!available.containsAll(ids) || original.choices.size < 2 ||
            original.choices.take(2).any { it.label.id !in ids || it.label.category != "product" } ||
            original.choices.first().cosine < thresholds.high) return Result(original)

        // An absent cue is not a contradictory cue. Preserve the original
        // high-confidence decision; an ambiguous original remains uncertain.
        val color = fruitColor(frame) ?: return Result(original, colorReviewed = true)
        val candidate = original.choices.firstOrNull { it.label.id == ids[color] &&
            it.label.category == "product" && it.cosine >= thresholds.high }
        // If the two independent cues disagree or the crop is unclear, don't
        // silently force a name. A color-supported shortlist match can resolve
        // an ambiguous embedding result, not an already conflicting confident one.
        val best = candidate?.label?.takeIf { original.best == null || original.best.id == it.id }
        return Result(original.copy(best = best), colorReviewed = true)
    }

    /** Relative coverage by red fruit, dark purple fruit, and blue fruit in the
     * upper portion of a tightly cropped muffin. The thresholds are intentionally
     * conservative and are not a general-purpose color classifier. */
    internal fun fruitColor(frame: HarvestFrame): Int? {
        if (frame.w < 24 || frame.h < 24) return null
        val x0 = (frame.w * .15).toInt()
        val x1 = (frame.w * .85).toInt()
        val y1 = (frame.h * .55).toInt()
        if (x1 <= x0 || y1 <= 0) return null
        val counts = IntArray(3)
        val total = 100 * 100
        for (j in 0 until 100) {
            val y = (2*j+1)*y1/200
            for (i in 0 until 100) {
                val x = x0+(2*i+1)*(x1-x0)/200
                val rgb = frame.rgb[y*frame.w+x]
                val r = (rgb shr 16 and 255)/255.0
                val g = (rgb shr 8 and 255)/255.0
                val b = (rgb and 255)/255.0
                val value = maxOf(r,g,b)
                val delta = value-minOf(r,g,b)
                if (value <= .12 || value >= .98 || delta == 0.0) continue
                val saturation = delta/value
                if (saturation <= .35) continue
                val rawHue = when (value) {
                    r -> (g-b)/delta
                    g -> (b-r)/delta+2
                    else -> (r-g)/delta+4
                }/6
                val hue = if (rawHue < 0) rawHue+1 else rawHue
                if ((hue < .035 || hue > .965) && saturation > .68 && value > .50) counts[0]++
                if (hue > .70 && hue < .98 && value < .62) counts[1]++
                if (hue > .48 && hue < .73) counts[2]++
            }
        }
        val ranked = counts.indices.sortedByDescending { counts[it] }
        val winner = ranked[0]
        return winner.takeIf { counts[it] >= total*.04 && counts[it]-counts[ranked[1]] >= total*.03 }
    }
}
