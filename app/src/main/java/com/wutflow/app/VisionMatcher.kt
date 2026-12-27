package com.wutflow.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Fractions of the complete captured frame, never screen-touch coordinates. */
data class NormalizedRoi(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    fun valid(): Boolean = left.isFinite() && top.isFinite() && right.isFinite() &&
        bottom.isFinite() && left >= 0 && top >= 0 && right <= 1 && bottom <= 1 &&
        right > left && bottom > top
    companion object { val FULL = NormalizedRoi(0.0, 0.0, 1.0, 1.0) }
}

data class TemplateMatch(val score: Double, val found: Boolean, val bounds: NormalizedRoi)

/** A bounded local RGB template matcher. No neural model, network, or touch injection.
 *  Searches a coarse lattice at 0.8..1.5x, then refines the best candidate at each scale.
 */
object VisionMatcher {
    const val MAX_EDGE = 360
    private const val SAMPLE = 8
    private val scales = doubleArrayOf(0.8, 1.0, 1.25, 1.5)
    data class Pixels(val width: Int, val height: Int, val rgb: IntArray) {
        init {
            require(width in 1..MAX_EDGE && height in 1..MAX_EDGE && rgb.size == width * height)
        }
    }
    private data class Candidate(val x: Int, val y: Int, val w: Int, val h: Int, val score: Double)
    private fun sampledPixels(template: Pixels): IntArray = IntArray(SAMPLE * SAMPLE) { i ->
        val px = ((i % SAMPLE + .5) * template.width / SAMPLE).toInt().coerceIn(0, template.width-1)
        val py = ((i / SAMPLE + .5) * template.height / SAMPLE).toInt().coerceIn(0, template.height-1)
        template.rgb[py*template.width+px]
    }
    // An almost uniform patch has no reliable shape. The legacy RGB average
    // would report a completely different solid background as a found object.
    private fun contrast(samples: IntArray): Int {
        var r0=255; var r1=0; var g0=255; var g1=0; var b0=255; var b1=0
        for(p in samples) {
            val r=p shr 16 and 255; val g=p shr 8 and 255; val b=p and 255
            r0=min(r0,r);r1=max(r1,r);g0=min(g0,g);g1=max(g1,g);b0=min(b0,b);b1=max(b1,b)
        }
        return maxOf(r1-r0,g1-g0,b1-b0)
    }
    fun isInformative(template: Pixels): Boolean = contrast(sampledPixels(template)) >= 20
    fun match(frame: Pixels, template: Pixels, nominalWidth: Int, nominalHeight: Int,
              roi: NormalizedRoi, threshold: Double): TemplateMatch? {
        if (!roi.valid() || !threshold.isFinite() || threshold !in 0.0..1.0 ||
            nominalWidth < 4 || nominalHeight < 4) return null
        val x0 = (roi.left * frame.width).roundToInt()
        val y0 = (roi.top * frame.height).roundToInt()
        val x1 = (roi.right * frame.width).roundToInt()
        val y1 = (roi.bottom * frame.height).roundToInt()
        val reference = sampledPixels(template)
        val detail = contrast(reference)
        if(detail < 20) return null
        val candidate = IntArray(reference.size)
        fun score(x: Int, y: Int, w: Int, h: Int): Double {
            var loss = 0
            for (i in reference.indices) {
                val px = x + ((i % SAMPLE + .5) * w / SAMPLE).toInt().coerceIn(0, w-1)
                val py = y + ((i / SAMPLE + .5) * h / SAMPLE).toInt().coerceIn(0, h-1)
                val a = reference[i]
                val b = frame.rgb[py*frame.width+px]
                candidate[i] = b
                loss += abs((a shr 16 and 255)-(b shr 16 and 255)) +
                    abs((a shr 8 and 255)-(b shr 8 and 255)) + abs((a and 255)-(b and 255))
            }
            val color = 1.0 - loss.toDouble() / (reference.size*765)
            // Penalize loss of visible structure; a flat similarly-colored
            // background must not score a confident match for a textured patch.
            val structure = (contrast(candidate).toDouble()/detail).coerceAtMost(1.0)
            return min(color,structure)
        }
        var best: Candidate? = null
        fun inspect(x: Int, y: Int, w: Int, h: Int) {
            val s = score(x,y,w,h)
            if (best == null || s > best!!.score) best = Candidate(x,y,w,h,s)
        }
        var result: Candidate? = null
        for (scale in scales) {
            best = null
            val w = (nominalWidth*scale).roundToInt().coerceAtLeast(4)
            val h = (nominalHeight*scale).roundToInt().coerceAtLeast(4)
            if (w > x1-x0 || h > y1-y0) continue
            val step = max(2, min(w,h)/12)
            var y = y0
            while (true) {
                if (Thread.currentThread().isInterrupted) return null
                var x = x0
                while (true) {
                    inspect(x,y,w,h)
                    if (x == x1-w) break
                    x = min(x+step,x1-w)
                }
                if (y == y1-h) break
                y = min(y+step,y1-h)
            }
            val coarse = best ?: continue
            for (y in max(y0, coarse.y-step)..min(y1-h, coarse.y+step)) {
                if (Thread.currentThread().isInterrupted) return null
                for (x in max(x0, coarse.x-step)..min(x1-w, coarse.x+step)) inspect(x,y,w,h)
            }
            val refined = best ?: continue
            if (result == null || refined.score > result.score) result = refined
            if (result.score == 1.0) break
        }
        result ?: return null
        return TemplateMatch(result.score, result.score >= threshold, NormalizedRoi(
            result.x.toDouble()/frame.width, result.y.toDouble()/frame.height,
            (result.x+result.w).toDouble()/frame.width, (result.y+result.h).toDouble()/frame.height
        ))
    }
}
