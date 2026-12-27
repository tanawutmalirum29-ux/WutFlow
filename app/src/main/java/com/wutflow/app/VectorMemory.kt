package com.wutflow.app

import android.content.Context
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

internal data class MemorySample(val label: Identity,val vector: FloatArray) {
    val upright get() = !label.kind.plot && label.kind != Place.ROAD && label.kind != Place.WATER
}

/** Vectors can propose an identity, never a cell, camera offset or action. */
internal object VectorMemory {
    fun unit(raw: FloatArray): FloatArray {
        require(raw.size == MobileVision.DIM)
        val norm = sqrt(raw.sumOf { it.toDouble()*it })
        require(norm.isFinite() && norm > 1e-7)
        return FloatArray(raw.size) { (raw[it]/norm).toFloat() }
    }

    fun encode(v: FloatArray): ByteArray {
        require(v.size == MobileVision.DIM)
        val buffer = ByteBuffer.allocate(v.size*4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asFloatBuffer().put(v)
        return buffer.array()
    }

    fun decode(data: ByteArray): FloatArray {
        require(data.size == 4*MobileVision.DIM)
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        return unit(FloatArray(MobileVision.DIM) { buffer.float })
    }

    fun cosine(a: FloatArray,b: FloatArray): Double =
        a.indices.sumOf { a[it].toDouble()*b[it] }.coerceIn(-1.0,1.0)

    fun nearest(memory: List<MemorySample>,feature: (Boolean)->FloatArray): List<Suggestion> {
        val base by lazy { feature(false) }
        val upright by lazy { feature(true) }
        val ranked = memory.map { it.label to cosine(it.vector,if (it.upright) upright else base) }
            .filter { it.second >= .65 }
            .sortedByDescending { it.second }
            .distinctBy { it.first.id }
            .take(3)
        val top = ranked.firstOrNull()?.second ?: return emptyList()
        val strong = top >= .90 && top-(ranked.getOrNull(1)?.second ?: 0.0) >= .07
        return ranked.map { (label,score) ->
            // The state of the example (e.g. ready vs growing) must be re-checked separately.
            Suggestion(label.copy(state=""),(100*score).roundToInt(),strong,embedding=true)
        }
    }

    private const val FILE = "knowledge.wfai"
    private const val LIMIT = 6*1024*1024
    fun imported(context: Context) = File(context.filesDir,FILE)
    fun shipped(context: Context): List<MemorySample> {
        if (FILE !in context.assets.list("vision").orEmpty()) return emptyList()
        return context.assets.open("vision/$FILE").use { read(it) }
    }

    /** No coordinates, capture paths, device IDs, images or camera poses leave the private DB. */
    fun pack(samples: List<MemorySample>): ByteArray {
        require(samples.size in 1..768)
        val entries = JSONArray()
        for (item in samples) entries.put(JSONObject().put("label",item.label.json())
            .put("vector",Base64.getEncoder().encodeToString(encode(item.vector))))
        return JSONObject().put("format",1).put("version",MobileVision.VERSION)
            .put("fingerprint",MobileVision.fingerprint).put("dimension",MobileVision.DIM)
            .put("items",entries).toString().toByteArray().also { require(it.size<=LIMIT) }
    }

    fun read(input: InputStream): List<MemorySample> {
        val bytes = java.io.ByteArrayOutputStream()
        val block = ByteArray(16384)
        while (true) {
            val n = input.read(block)
            if (n < 0) break
            require(n > 0 && bytes.size()+n<=LIMIT)
            bytes.write(block,0,n)
        }
        val data = JSONObject(bytes.toString("UTF-8"))
        require(data.getInt("format")==1 && data.getString("fingerprint")==MobileVision.fingerprint
            && data.getInt("dimension")==MobileVision.DIM)
        val items = data.getJSONArray("items")
        require(items.length() in 1..768)
        return List(items.length()) {
            val row = items.getJSONObject(it)
            val encoded = row.getString("vector")
            require(encoded.length == 5464)
            MemorySample(Identity.parse(row.getJSONObject("label")),decode(Base64.getDecoder().decode(encoded)))
        }
    }

    @Synchronized fun install(context: Context,source: InputStream) {
        val samples = read(source)
        val current = imported(context)
        val prior = if (current.exists()) current.inputStream().use(::read) else emptyList()
        val combined = (prior+samples).distinctBy { it.label.id to Base64.getEncoder().encodeToString(encode(it.vector)) }
        val pending = File.createTempFile("knowledge-",".tmp",context.filesDir)
        try {
            pending.writeBytes(pack(combined))
            check(pending.renameTo(current))
        } finally { pending.delete() }
    }
}