package com.wutflow.app

import android.content.Context
import java.io.InputStream

/** Immutable APK-signed, object-only teaching data. No photos, farm positions,
 * account data or personal database writes. An incompatible future model
 * must never compare these embeddings with a different feature space. */
internal object BundledBakeryKnowledge {
    const val ASSET = "knowledge/bakery-v3.wfai"
    private val model = ModelKey("mobilenetv3-small","1.0.0",
        "f136606991d6b69cba4b2977bbe690296576d77ca268ae515553a150b3dec8b6",PREPROCESS,DIM)
    private const val HASH = "d0af6e5feda3ba89999f1329555a440b7aa73e16b33a257506c40d8908984b30"

    fun read(key: ModelKey, input: () -> InputStream): List<VectorSample> {
        if (key != model) return emptyList()
        val bytes = input().use { it.limited(100_000) }
        require(bytes.sha256() == HASH)
        val samples = Knowledge.read(bytes.inputStream(),key)
        require(samples.size == 30 && samples.map { it.label.id }.distinct().size == 10)
        require(samples.all { it.label.state.isEmpty() && it.label.category in setOf("machine","product") })
        return samples
    }

    fun load(context: Context,key: ModelKey) = read(key) { context.assets.open(ASSET) }
}
