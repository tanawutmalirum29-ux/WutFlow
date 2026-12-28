package com.wutflow.app

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

internal data class Suggestion(val identity: Identity,val similarity: Int,val shapeMatches: Boolean = true)

/** Optional, fully quantized RGB classifier. It receives a crop, never world coordinates.
 * The label order and the weights are loaded from one versioned local pack. */
internal class LiteClassifier(files: File) : AutoCloseable {
    private val packs = VisionPacks(files)
    private val config by lazy {
        packs.local().firstOrNull { p -> p.files.any { it.role == "classifier" } }?.let { model ->
            val labels = packs.definition(model).getJSONArray("labels")
            require(labels.length() in 2..256)
            packs.file(model.files.single { it.role == "classifier" }) to
                List(labels.length()) { Identity.parse(labels.getJSONObject(it)) }
        }
    }
    val labels get() = config?.second.orEmpty()
    private var engine: Interpreter? = null
    private var inputs: ByteBuffer? = null
    private var outputs: ByteBuffer? = null
    private var lastCall = -1000L

    @Synchronized fun predict(frame: HarvestFrame,box: CropRegion,now: Long): Suggestion? {
        val (file,names) = config ?: return null
        if (now-lastCall < 500L) return null
        lastCall = now
        val interpreter = engine ?: Interpreter(file,Interpreter.Options().apply { setNumThreads(1) })
            .also { engine = it }
        val input = interpreter.getInputTensor(0)
        val output = interpreter.getOutputTensor(0)
        val dims = input.shape()
        require(dims.size == 4 && dims[0] == 1 && dims[1] == dims[2] && dims[3] == 3 && dims[1] in 32..320)
        require(output.shape().contentEquals(intArrayOf(1,names.size)))
        require(input.dataType() == DataType.INT8 && output.dataType() == DataType.INT8)
        val side = dims[1]
        val buffer = inputs ?: ByteBuffer.allocateDirect(side*side*3).order(ByteOrder.nativeOrder()).also { inputs = it }
        val scores = outputs ?: ByteBuffer.allocateDirect(names.size).order(ByteOrder.nativeOrder()).also { outputs = it }
        buffer.clear()
        scores.clear()
        for (j in 0 until side) for (i in 0 until side) {
            val x = box.x+(2*i+1)*box.width/(2*side)
            val y = box.y+(2*j+1)*box.height/(2*side)
            val pixel = frame.rgb[y*frame.w+x]
            for (shift in 16 downTo 0 step 8) buffer.put(((pixel shr shift and 255)-128).toByte())
        }
        buffer.rewind()
        interpreter.run(buffer,scores)
        val quant = output.quantizationParams()
        fun probability(index: Int) = (scores.get(index).toInt()-quant.zeroPoint)*quant.scale
        val order = names.indices.sortedByDescending { probability(it) }
        val best = probability(order[0])
        if (best !in .80f..1.01f || best-probability(order[1]) < .12f) return null
        return Suggestion(names[order[0]],(100*best).toInt().coerceAtMost(100))
    }

    @Synchronized override fun close() {
        engine?.close()
        engine = null
    }
}
