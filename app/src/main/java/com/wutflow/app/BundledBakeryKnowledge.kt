package com.wutflow.app

import android.content.Context
import java.io.InputStream

/** Immutable APK-signed, object-only teaching data. No photos, farm positions,
 * account data or personal database writes. An incompatible future model
 * must never compare these embeddings with a different feature space. */
internal object BundledBakeryKnowledge {
    const val ASSET = "knowledge/bakery-v3.wfai"
    const val FARM_ASSET = "knowledge/farm-reviewed.wfai"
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

    fun readFarm(key: ModelKey, input: () -> InputStream): List<VectorSample> {
        if (key != model) return emptyList()
        val bytes = input().use { it.limited(100_000) }
        require(bytes.sha256() == "6eee316c2e11bd12c07b73b29d8f0ef1a329a2d2af636a0ef0609ba4ba2ae6c1")
        val samples = Knowledge.read(bytes.inputStream(),key)
        require(samples.size == 13 && samples.map { it.label.id }.distinct().size == 13)
        require(samples.all { it.label.state != "preview" && it.label.category in setOf("animal","machine","building","crop") })
        return samples
    }

    const val OCCLUSION_ASSET = "knowledge/reviewed-occlusion.wfai"
    fun readOcclusion(key: ModelKey, input: () -> InputStream): List<VectorSample> {
        if(key != model) return emptyList()
        val bytes = input().use { it.limited(400_000) }
        require(bytes.sha256() == "316c57dfeffef666b7ca022791bd815d61f502712607fba1f06a50b91e475ddf")
        val samples=Knowledge.read(bytes.inputStream(),key)
        require(samples.size==100 && samples.map { it.label.id }.distinct().size==22)
        require(samples.all { it.label.category in setOf("animal","machine","building","crop","product") && it.label.state!="preview" })
        return samples
    }

    const val FIELD_ASSET="knowledge/field-silo-reviewed.wfai"
    fun readField(key:ModelKey,input:()->InputStream):List<VectorSample> {
        if(key!=model)return emptyList()
        val bytes=input().use{it.limited(400_000)}
        require(bytes.sha256()=="0f448917af89e474a1f4a7561270e474a6e7ddab1fbd7f5d804569e1b8197cfb")
        val samples=Knowledge.read(bytes.inputStream(),key)
        require(samples.size==80 && samples.map{it.label.id}.toSet()==setOf("crop.field_empty","crop.wheat","crop.tomato","building.silo"))
        require(samples.all { it.label.category in setOf("crop","building") && it.label.state!="preview" })
        return samples
    }

    fun load(context: Context,key: ModelKey) =
        read(key) { context.assets.open(ASSET) } + readFarm(key) { context.assets.open(FARM_ASSET) } +
        readOcclusion(key) { context.assets.open(OCCLUSION_ASSET) } +
        readField(key) { context.assets.open(FIELD_ASSET) }
}
