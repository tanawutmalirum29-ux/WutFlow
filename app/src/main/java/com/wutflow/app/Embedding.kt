package com.wutflow.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sqrt
import org.json.JSONObject
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

internal const val DIM = 576
internal const val PREPROCESS = "rgb-nearest-v1"
internal val VERSION = Regex("(0|[1-9][0-9]{0,5})([.](0|[1-9][0-9]{0,5})){2}")

internal fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }

internal data class ModelKey(val id: String, val version: String, val checksum: String,
                            val preprocessing: String, val dimension: Int) {
    init {
        require(id == "mobilenetv3-small" && version.matches(VERSION) && dimension == DIM)
        require(checksum.matches(Regex("[a-f0-9]{64}")) && preprocessing == PREPROCESS)
    }
    fun json() = JSONObject().put("model_id",id).put("model_version",version)
        .put("model_checksum",checksum).put("preprocessing_version",preprocessing)
        .put("embedding_dimension",dimension)
    companion object {
        fun parse(j: JSONObject) = ModelKey(j.getString("model_id"),j.getString("model_version"),
            j.getString("model_checksum"),j.getString("preprocessing_version"),j.getInt("embedding_dimension"))
    }
}

internal data class Thresholds(val high: Double, val medium: Double, val margin: Double) {
    init { require(0 < medium && medium < high && high <= 1 && margin > 0 && margin <= 1) }
}

internal data class VectorSample(val label: Identity, val vector: FloatArray, val quality: Double) {
    init { require(quality in .1..1.0 && vector.size == DIM && abs(vector.dot(vector)-1.0) < .001) }
}

internal fun FloatArray.dot(other: FloatArray): Double {
    require(size == other.size)
    var sum = 0.0
    for (i in indices) sum += this[i].toDouble()*other[i]
    return sum
}

internal fun FloatArray.bytes(): ByteArray {
    val buffer = ByteBuffer.allocate(size*4).order(ByteOrder.LITTLE_ENDIAN)
    buffer.asFloatBuffer().put(this)
    return buffer.array()
}

internal fun ByteArray.vector(): FloatArray {
    require(size == DIM*4)
    return FloatArray(DIM).also { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
}

internal data class Candidate(val label: Identity, val cosine: Double)
internal data class Neighbors(val choices: List<Candidate>, val best: Identity?)

internal class VectorIndex(val key: ModelKey, val samples: List<VectorSample>, val thresholds: Thresholds,
                           reuseScores: Boolean = false) {
    val labels = samples.map { it.label }.distinctBy { it.id }
    private val groups = samples.indices.groupBy { samples[it].label.id }.values.map { it.toIntArray() }

    // Per immutable index, never shared between screen, picker, user edits or releases.
    // Only numeric evidence survives a lookup. Rerun thresholds and context checks on
    // every frame. Copy the query so a reused interpreter buffer cannot change a key.
    private data class Hit(val sample: Int, val cosine: Double)
    private data class Scores(val query: FloatArray, val hits: List<Hit>)
    private val recent = if (reuseScores) object : LinkedHashMap<Int, Scores>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Scores>) = size > 96
    } else null

    fun search(model: ModelKey, query: FloatArray, ground: Boolean? = null): Neighbors {
        require(model == key && query.size == DIM && abs(query.dot(query)-1) < .001)
        val hits = if (recent == null || ground != null) compare(query, ground) else {
            val hash = query.contentHashCode()
            val prior = synchronized(recent) { recent[hash] }
            if (prior != null && prior.query.contentEquals(query)) prior.hits else {
                // Do the expensive part outside the lock so independent workers run in parallel.
                val snapshot = query.copyOf()
                val fresh = Scores(snapshot, compare(snapshot, null))
                synchronized(recent) { recent[hash] = fresh }
                fresh.hits
            }
        }
        return decide(hits.map { Candidate(samples[it.sample].label, it.cosine) }, thresholds)
    }

    private fun compare(query: FloatArray, ground: Boolean?): List<Hit> {
        // A stable top three across distinct IDs. A tie keeps the first sample and
        // the original label order, exactly as in rank().
        val top = ArrayList<Hit>(4)
        for (group in groups) {
            var best = -1
            var score=-2.0
            for (i in group) {
                val sample = samples[i]
                if(ground!=null && sample.label.ground!=ground)continue
                val cosine=sample.vector.dot(query).coerceIn(-1.0,1.0)
                if(cosine>score){score=cosine;best=i}
            }
            if (best < 0) continue
            var pos = top.size
            while (pos > 0 && score.compareTo(top[pos - 1].cosine) > 0) pos--
            if (pos < 3) {
                top.add(pos, Hit(best, score))
                if (top.size > 3) top.removeAt(3)
            }
        }
        return top
    }

    companion object {
        fun rank(matches: Collection<Candidate>, t: Thresholds): Neighbors {
            val order = matches.sortedByDescending { it.cosine }.distinctBy { it.label.id }.take(3)
            return decide(order, t)
        }
        private fun decide(order: List<Candidate>, t: Thresholds): Neighbors {
            val winner = order.firstOrNull()?.takeIf {
                it.cosine >= t.high && it.cosine-(order.getOrNull(1)?.cosine ?: -1.0) >= t.margin
            }
            return Neighbors(if ((order.firstOrNull()?.cosine ?: -1.0) < t.medium) emptyList() else order,winner?.label)
        }
    }
}

internal val Identity.ground get() = kind.plot || kind == Place.ROAD || kind == Place.WATER

/** Raw object pixels only. The converted graph contains the ImageNet rescaling layer. */
internal class Embedder(private val model: ByteBuffer,
    threads:Int=(Runtime.getRuntime().availableProcessors()/2).coerceIn(1,4)) : AutoCloseable {
    private val engine = Interpreter(model.duplicate().order(ByteOrder.nativeOrder()),Interpreter.Options().setNumThreads(threads))
    // Read-only model bytes are shared, but each worker owns its tensor buffers.
    fun fork(threads:Int=1)=Embedder(model,threads)
    private val input = ByteBuffer.allocateDirect(224*224*3*4).order(ByteOrder.nativeOrder())
    private val output = arrayOf(FloatArray(DIM))
    var elapsedMs = 0.0
        private set
    init {
        try {
            require(engine.inputTensorCount == 1 && engine.outputTensorCount == 1)
            val rgb = engine.getInputTensor(0)
            val feature = engine.getOutputTensor(0)
            require(rgb.shape().contentEquals(intArrayOf(1,224,224,3)))
            require(feature.shape().contentEquals(intArrayOf(1,DIM)))
            for (tensor in listOf(rgb,feature)) {
                require(tensor.dataType() == DataType.FLOAT32 && tensor.quantizationParams().scale == 0f)
            }
        } catch (e: Exception) { engine.close(); throw e }
    }

    @Synchronized fun extract(frame: HarvestFrame, box: CropRegion = CropRegion(0,0,frame.w,frame.h)): FloatArray {
        val start = System.nanoTime()
        input.clear()
        for (j in 0 until 224) {
            val row = (box.y+(2*j+1)*box.height/448)*frame.w + box.x
            for (i in 0 until 224) {
                val p = frame.rgb[row+(2*i+1)*box.width/448]
                input.putFloat((p shr 16 and 255).toFloat())
                input.putFloat((p shr 8 and 255).toFloat())
                input.putFloat((p and 255).toFloat())
            }
        }
        input.rewind()
        engine.run(input,output)
        val values = output[0]
        val norm = sqrt(values.dot(values))
        require(norm.isFinite() && norm > 1e-6)
        elapsedMs = (System.nanoTime()-start)/1e6
        return FloatArray(DIM) { (values[it]/norm).toFloat() }
    }
    @Synchronized override fun close() = engine.close()
}

/** Mean squared discrete Laplacian of the original crop, before resizing. */
internal fun HarvestFrame.sharpness(): Double {
    if (minOf(w,h) < 6) return 0.0
    fun gray(i: Int): Int {
        val p = rgb[i]
        return ((p shr 16 and 255)+2*(p shr 8 and 255)+(p and 255))/4
    }
    var energy = 0.0
    for (y in 1 until h-1) for (x in 1 until w-1) {
        val i = y*w+x
        val diff = 4*gray(i)-gray(i-1)-gray(i+1)-gray(i-w)-gray(i+w)
        energy += diff*diff
    }
    return (energy/((w-2)*(h-2)*160.0)).coerceAtMost(1.0)
}
