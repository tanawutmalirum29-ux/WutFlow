package com.wutflow.app

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal fun InputStream.limited(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val b = ByteArray(16384)
    while (true) {
        val n = read(b)
        if (n < 0) return out.toByteArray()
        require(out.size()+n <= limit)
        out.write(b,0,n)
    }
}

internal data class Knowledge(val labels: List<Identity>, val samples: List<VectorSample>) {
    companion object {
        val names = setOf("labels.json","objects.json","embeddings.bin")

        fun checkFiles(manifest: JSONObject, files: Map<String,ByteArray>) {
            require(manifest.getInt("schema") == 1)
            val list = manifest.getJSONObject("files")
            require(list.length() == files.size)
            for ((name,data) in files) {
                val entry = list.getJSONObject(name)
                require(entry.getInt("bytes") == data.size && entry.getString("sha256") == data.sha256())
            }
        }

        fun decode(m: JSONObject, files: Map<String,ByteArray>): Knowledge {
            val labels = JSONArray(files.getValue("labels.json").decodeToString())
            require(labels.length() <= 2048)
            val types = List(labels.length()) { Identity.parse(labels.getJSONObject(it)) }.associateBy { it.id }
            require(types.size == labels.length())
            val items = JSONArray(files.getValue("objects.json").decodeToString())
            val count = m.getInt("count")
            require(count in 0..2048 && count == items.length())
            val bytes = ByteBuffer.wrap(files.getValue("embeddings.bin")).order(ByteOrder.LITTLE_ENDIAN)
            require(bytes.remaining() == count*DIM*4)
            val floats = bytes.asFloatBuffer()
            val vectors = List(count) { i ->
                val item = items.getJSONObject(i)
                require(item.get("confirmed") == true && item.length() == 4)
                val type = types.getValue(item.getString("id")).copy(state=item.getString("state"))
                VectorSample(type,FloatArray(DIM).also { floats.get(it) },item.getDouble("quality"))
            }
            return Knowledge(types.values.toList(),vectors)
        }

        fun read(input: InputStream, key: ModelKey): List<VectorSample> {
            val files = mutableMapOf<String,ByteArray>()
            ZipInputStream(input.buffered()).use { zip ->
                var budget = 10_000_000
                while (true) {
                    val name = zip.nextEntry?.name ?: break
                    require(name in names+"manifest.json" && !files.containsKey(name))
                    val data = zip.limited(budget)
                    files[name] = data
                    budget -= data.size
                }
            }
            val manifest = JSONObject(requireNotNull(files.remove("manifest.json")).decodeToString())
            require(ModelKey.parse(manifest.getJSONObject("model")) == key && files.keys == names)
            checkFiles(manifest,files)
            return decode(manifest,files).samples
        }

        /** Positive list only. No sample IDs, image paths, timestamps, anchor JSON or positions. */
        fun write(output: OutputStream, key: ModelKey, selected: List<VectorSample>, proposal: String? = null) {
            require(proposal == null || proposal.matches(VERSION))
            require(selected.size in 1..2048)
            val labels = linkedMapOf<String,Identity>()
            val items = JSONArray()
            val vectors = ByteArrayOutputStream()
            for ((i,sample) in selected.withIndex()) {
                val type = sample.label.copy(state="")
                val prior = labels[type.id] ?: type
                require(prior.copy(states=type.states) == type)
                labels[type.id] = type.copy(states=(prior.states+type.states).distinct())
                require((0 until i).none { sample.vector.dot(selected[it].vector) >= .999 })
                items.put(JSONObject().put("id",type.id).put("state",sample.label.state)
                    .put("confirmed",true).put("quality",sample.quality))
                vectors.write(sample.vector.bytes())
            }
            val info = JSONObject()
            val files = mapOf(
                "labels.json" to JSONArray(labels.values.map { it.json().apply { remove("state") } }).toString().toByteArray(),
                "objects.json" to items.toString().toByteArray(), "embeddings.bin" to vectors.toByteArray())
            ZipOutputStream(output.buffered()).use { zip ->
                for ((name,bytes) in files) {
                    info.put(name,JSONObject().put("bytes",bytes.size).put("sha256",bytes.sha256()))
                    zip.putNextEntry(ZipEntry(name).apply { time = 0 })
                    zip.write(bytes)
                    zip.closeEntry()
                }
                zip.putNextEntry(ZipEntry("manifest.json").apply { time = 0 })
                zip.write(JSONObject().put("schema",1).put("model",key.json()).put("count",selected.size).put("proposed_ai_version",proposal)
                    .put("files",info).toString().toByteArray())
                zip.closeEntry()
            }
        }
    }
}
