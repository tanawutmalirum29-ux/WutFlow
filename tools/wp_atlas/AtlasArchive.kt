package com.wutflow.app.pool

import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal fun ByteArray.digest()=MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { "%02x".format(it.toInt() and 255) }

private fun Evaluation.json()=JSONObject()
    .put("route",route.kind).put("seed",shot.seed.kind).put("base_deg",route.angle)
    .put("approach_h",route.approach).put("angle_deg",shot.angle).put("power_pct",shot.power)
    .put("first",route.ball).put("second",route.second).put("finish",route.finisher)
    .put("kick",route.kick).put("bank",route.bankRail).put("relay",route.relayRail)
    .put("rails",rails).put("rails_before_pot",approachRails).put("travel_h",travel.rounded())
    .put("cue_stop_uv",trace.end.single { it.id==0 }.p.xy()).put("made",true)
    .put("kept",kept).put("tested",tested).put("trace",trace.json())

internal fun Lesson.json(options:AtlasOptions)=JSONObject()
    .put("id",scene.name).put("geometry",scene.geometry()).put("family",scene.family)
    .put("source","simulation").put("model",options.model.version).put("dynamics",ShotAtlas.DYNAMICS)
    .put("balls_uv",JSONArray(scene.balls.map { it.json() })).put("pocket",scene.pocket)
    .put("spin",scene.spin.vector()).put("fixed_pct",scene.fixed).put("heading_deg",scene.heading)
    .put("routes_tried",candidates).put("simulations",calls)
    .put("status",when { answers.isNotEmpty()->"solved"; candidates==0->"no_seed"; else->"not_found" })
    .put("answers",JSONArray(answers.map { it.json() }))

internal fun AtlasOptions.metadata()=JSONObject().put("schema",ShotAtlas.SCHEMA)
    .put("source","simulation").put("model",model.json()).put("revision",revision)
    .put("dynamics",ShotAtlas.DYNAMICS).put("profile",profile).put("limit",limit)
    .put("pockets_uv",JSONArray(Scenes.holes.map { it.xy() })).put("radius_h",Scenes.R)
    .put("angle_noise_deg",PoolNomination.ANGLE_NOISE).put("force_noise_pp",PoolNomination.POWER_NOISE)

internal fun trainAtlas(o:AtlasOptions,dataset:List<Scene>?=null) {
    val started=System.nanoTime()
    fun seconds()=((System.nanoTime()-started)*1e-9).rounded()
    val source=dataset ?: o.subset(Scenes.split(0,o.deep))
    val refine=mutableListOf<Scene>()
    val rows=mutableListOf<AtlasHint>()
    val byKind=sortedMapOf<String,Int>()
    val totals=sortedMapOf<String,Int>()
    val found=sortedMapOf<String,Int>()
    val covered=sortedSetOf<Int>()
    val geometry=hashSetOf<String>()
    var calls=0L
    var solved=0
    var multiple=0
    var count=0
    var answers=0
    var empty=0
    var robust=0
    val metadata=o.metadata()
    val out=File(o.folder,"working.jsonl.gz")
    println("training ${source.size} initial scenes with ${o.threads} threads")
    GZIPOutputStream(out.outputStream().buffered(131072),65536).bufferedWriter().use { sink->
        sink.appendLine(metadata.toString())
        fun append(set:List<Scene>) {
            ordered(set,o.threads,{ AtlasTrainer(it,o).train() }) { result->
                val scene=result.scene
                geometry+=scene.geometry()
                val family=scene.family
                if (family=="grid" && result.needsRefine && o.profile!="quick") refine+=scene
                calls+=result.calls
                totals[family]=(totals[family] ?: 0)+1
                if (result.candidates==0) empty++
                if (result.answers.isNotEmpty()) {
                    check(family!="sealed")
                    solved++
                    if (result.answers.first().stability==100) robust++
                    if (result.answers.size>1) multiple++
                    found[family]=(found[family] ?: 0)+1
                    for (answer in result.answers) {
                        answers++
                        val kind=answer.route.kind
                        byKind[kind]=(byKind[kind] ?: 0)+1
                        answer.hint(scene)?.let { rows+=it; covered+=scene.group }
                    }
                }
                sink.appendLine(result.json(o).toString())
                if (++count%512==0) println("${seconds()}s $count scenes $solved solved $calls sims ${rows.size} rows")
            }
        }
        append(source)
        val harder=refine.flatMap { Scenes.refine(it) }.distinctBy { it.geometry() }.filter { it.geometry() !in geometry }
        println("subdividing ${refine.size} weak pairs into ${harder.size} scenes")
        append(harder)
    }
    check(out.renameTo(o.archive))
    val data=ShotAtlas.encode(o.model,o.revision,rows)
    val atlas=ShotAtlas.read(data,o.model)
    check(atlas.size==rows.size)
    o.file.writeBytes(data)
    val report=metadata.put("scenes",count).put("unique_geometry",geometry.size).put("solved",solved)
        .put("multiple",multiple).put("perfect_neighbourhood",robust).put("no_seed",empty)
        .put("calls",calls).put("answers",answers).put("by_route",JSONObject(byKind))
        .put("totals",JSONObject(totals)).put("found",JSONObject(found)).put("weak_grid",refine.size)
        .put("rows",rows.size).put("buckets",covered.size).put("data_bytes",data.size)
        .put("retained_array_bytes",atlas.retainedBytes).put("sha256",data.digest())
        .put("archive_bytes",o.archive.length()).put("seconds",seconds()).put("threads",o.threads)
    File(o.folder,"training.json").writeText(report.toString(2)+"\n")
    println(report)
}
