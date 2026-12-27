package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Fixed-size input for both offline training and on-device prediction. Read only the marked cells.
 * Map each diamond into the same 12×12 square, pooling up to 16 distributed cells per object. */
internal object ObjectFeatures {
    const val SIZE = 96
    fun describe(frame: HarvestFrame, polygons: List<GridPolygon>): ByteArray {
        require(polygons.isNotEmpty())
        val n = minOf(16,polygons.size)
        val values = IntArray(SIZE)
        for (i in 0 until n) {
            val (a,b,c,d) = polygons[i*polygons.size/n].corners
            for (v in 0..11) for (u in 0..11) {
                val s = (u+.5)/12
                val t = (v+.5)/12
                fun mix(q: Int,r: Int,l: Int,k: Int) =
                    ((q*(1-s)+r*s)*(1-t)+(k*(1-s)+l*s)*t).roundToInt()
                val x = mix(a.x,b.x,c.x,d.x)
                val y = mix(a.y,b.y,c.y,d.y)
                val p = y*frame.w+x
                val color = frame.rgb[p]
                val red = color shr 16 and 255
                val green = color shr 8 and 255
                val blue = color and 255
                val j = (v/3*4+u/3)*4
                values[j] += red
                values[j+1] += green
                values[j+2] += blue
                fun light(index: Int): Int {
                    val q = frame.rgb[index]
                    return ((q shr 16 and 255)+2*(q shr 8 and 255)+(q and 255))/4
                }
                if (x in 1 until frame.w-1 && y in 1 until frame.h-1) {
                    values[j+3] += minOf(255,abs(light(p-1)-light(p+1))+abs(light(p-frame.w)-light(p+frame.w)))
                }
                values[64+(red/64)*8+(green/64)*2+blue/128]++
            }
        }
        return ByteArray(SIZE) { i ->
            if (i < 64) (values[i]/(9*n)).toByte()
            else (255*sqrt(values[i]/(144.0*n))).roundToInt().toByte()
        }
    }
}

internal data class Prototype(val label: Place,val vector: ByteArray) {
    init { require(vector.size == ObjectFeatures.SIZE) }
}

/** Supervised nearest-prototype classifier. One mean per location, plus optional offline clusters.
 * Distance and the margin to a different class are both required. Never invent an unseen class. */
internal class ObjectClassifier(val examples: List<Prototype>) {
    val labels = examples.mapTo(mutableSetOf()) { it.label }
    fun predict(vector: ByteArray): Place? {
        require(vector.size == ObjectFeatures.SIZE)
        if (labels.size < 2) return null
        val distance = IntArray(Place.entries.size) { Int.MAX_VALUE }
        for (sample in examples) {
            var sum = 0
            for (i in vector.indices) {
                val diff = (vector[i].toInt() and 255)-(sample.vector[i].toInt() and 255)
                sum += diff*diff
            }
            val k = sample.label.ordinal
            if (distance[k] > sum) distance[k] = sum
        }
        val best = labels.minBy { distance[it.ordinal] }
        val error = distance[best.ordinal]
        if (error > vector.size*42*42) return null
        // Generic plots are compatible with any of their specific growth stages.
        val second = labels.filter { it != best && !compatible(best,it) }.minOfOrNull { distance[it.ordinal] }
        return best.takeIf { second == null || error*10+vector.size*25 < second*7 }
    }

    companion object {
        fun compatible(a: Place,b: Place) = a == b || (a.plot && b.plot && (a == Place.PLOT || b == Place.PLOT))
        fun train(farm: FarmPlan, extra: List<Prototype> = emptyList()): ObjectClassifier {
            val local = farm.places.values.mapNotNull { obj ->
                val data = obj.anchor?.examples?.takeIf { it.size in 3..5 } ?: return@mapNotNull null
                Prototype(obj.kind,ByteArray(ObjectFeatures.SIZE) { i ->
                    (data.sumOf { it[i].toInt() and 255 } / data.size).toByte()
                })
            }
            return ObjectClassifier(local+extra)
        }
    }
}
