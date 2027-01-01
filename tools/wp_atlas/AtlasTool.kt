package com.wutflow.app.pool

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.random.Random
import org.json.JSONObject

internal class AtlasOptions(args:Array<String>) {
    val command=args[0]
    val modelName=args[2]
    val folder=File(args[1],modelName).apply { mkdirs() }
    val threads=args[3].toInt()
    val limit=args[4].toInt()
    val revision=args[5].toInt()
    val rounds=args[6].toInt()
    val profile=args[7]
    val model=if (modelName=="grid")
        parseModel(JSONObject(File("app/src/main/assets/wp-grid-v1.json").readText()).getJSONObject("model"))
        else PoolCourse.baseline
    val file=File(folder,ShotAtlas.asset(model.version))
    val archive=File(folder,"solutions.jsonl.gz")
    val deep get()=profile=="deep"
    fun subset(scenes:List<Scene>,maximum:Int=limit):List<Scene> =
        if (maximum<=0 || maximum>=scenes.size) scenes else scenes.shuffled(Random(214215)).take(maximum)
}

internal fun <A,B> ordered(input:List<A>,threads:Int,work:(A)->B,consume:(B)->Unit) {
    val pool=Executors.newFixedThreadPool(threads)
    try {
        for (batch in input.chunked(threads*16)) {
            val futures=batch.map { a-> pool.submit(Callable { work(a) }) }
            futures.forEach { consume(it.get()) }
        }
    } finally { pool.shutdownNow() }
}

fun main(args:Array<String>) {
    val options=AtlasOptions(args)
    println("WP ${options.model.json()} physics=${ShotAtlas.DYNAMICS} mode=${options.command}")
    when (options.command) {
        "train" -> trainAtlas(options)
        "smoke" -> {
            val all=Scenes.split(0,options.deep)
            check(all.count { it.family=="grid" }==6144)
            println(all.groupingBy { it.family }.eachCount())
            println("geometry=${all.map { it.geometry() }.distinct().size} headings=${all.mapNotNull { it.heading }.distinct().size}")
            val scenes=options.subset(all,options.limit.takeIf { it>0 } ?: 100)
            var calls=0
            var solved=0
            val start=System.nanoTime()
            ordered(scenes,options.threads,{AtlasTrainer(it,options).train()}) {
                if (it.answers.isNotEmpty()) solved++
                calls+=it.calls
            }
            println("${scenes.size} scenes, $solved answered, $calls simulations in ${(System.nanoTime()-start)*1e-9} s")
        }
        else -> error("Unsupported command")
    }
}
