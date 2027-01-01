package com.wutflow.app.pool

import java.io.File
import java.util.zip.GZIPOutputStream
import kotlin.math.ceil
import org.json.JSONObject

internal fun List<Long>.percentile(q:Double):Double {
    if (isEmpty()) return .0
    val sorted=sorted()
    if (q==.5 && size%2==0) return (sorted[size/2-1]+sorted[size/2])*.5
    return sorted[(ceil(q*size).toInt()-1).coerceIn(indices)].toDouble()
}

internal fun List<Long>.ms()=JSONObject().put("median",(percentile(.5)*1e-6).rounded())
    .put("p95",(percentile(.95)*1e-6).rounded())

private fun heap():Long {
    System.gc()
    val vm=Runtime.getRuntime()
    return vm.totalMemory()-vm.freeMemory()
}

/** Includes file open, full read, digest, validation and index construction.
 * JVM heap delta is noisy. Also report the exact long-lived array sizes. */
internal fun inspectAtlas(o:AtlasOptions):Pair<ShotAtlas,JSONObject> {
    val file=o.selectedFile
    val times=mutableListOf<Long>()
    fun load():ShotAtlas {
        val start=System.nanoTime()
        val atlas=ShotAtlas.read(file.readBytes(),o.model)
        times+=System.nanoTime()-start
        return atlas
    }
    repeat(3) { load() }
    val first=times.first()
    times.clear()
    repeat(25) { load() }
    val initial=heap()
    val atlas=load()
    val delta=heap()-initial
    val info=JSONObject().put("sha256",file.readBytes().digest()).put("revision",atlas.revision)
        .put("rows",atlas.size).put("file_bytes",file.length()).put("array_bytes",atlas.retainedBytes)
        .put("jvm_heap_delta_bytes",delta).put("first_load_ms",(first*1e-6).rounded())
        .put("warm_load_ms",times.take(25).ms()).put("warm_load_count",25)
    return atlas to info
}

/** Match on all centres, even across changes of pocket, force or spin.
 * Reserve every possible child cell, including ones not subdivided.
 * The validation set is used only for development and the proposer trial. */
internal class Partitions(private val o:AtlasOptions) {
    private fun key(s:Scene)=s.geometry().substringAfter('/')
    private fun manual(s:Scene)=!s.transfer && s.fixed==null
    private val train=Scenes.split(0,o.deep)
    private val grid=train.filter { it.family=="grid" }
    private val reserved=(train+grid.flatMap(Scenes::refine)+grid.flatMap(Challenges::around)
        +Challenges.crowds(0,o.deep))
        .mapTo(hashSetOf(),::key)
    fun training():List<Scene> {
        val report=File(o.folder,"training.json")
        if (report.isFile) {
            val spec=JSONObject(report.readText())
            require(spec.getString("profile")==o.profile)
            val extension=File(o.folder,"extension/training.json")
            val crowds=if (!extension.isFile) emptyList() else
                o.subset(Challenges.crowds(0,o.deep),JSONObject(extension.readText()).getInt("limit"))
            return (o.subset(train,spec.getInt("limit"))+crowds).filter(::manual)
        }
        return train.filter(::manual)
    }
    private fun fresh(n:Int,seen:Set<String>)=(Scenes.split(n,o.deep)+Challenges.crowds(n,o.deep))
        .filter { manual(it) && key(it) !in seen }
    fun validation()=fresh(1,reserved)
    fun holdout():List<Scene> {
        var blocked=reserved+validation().map(::key)
        for (n in 2 until o.holdoutSplit) blocked=blocked+fresh(n,blocked).map(::key)
        return fresh(o.holdoutSplit,blocked).also { set->check(set.none { key(it) in blocked }) }
    }
}

private data class RunResult(val found:Boolean,val exact:Boolean,val nanos:Long,val count:Int,
                             val hit:Boolean,val angle:Double?,val force:Int?,val kind:String?,
                             val travel:Double,val rails:Int,val approachRails:Int,
                             val kept:Int,val tests:Int,val direct:Boolean) {
    fun tsv()=listOf(found,exact,nanos,count,hit,angle?.rounded(),force,kind,travel.rounded(),rails,
        approachRails,kept,tests,direct).joinToString("\t") { it?.toString() ?: "" }
}

private class Measurements {
    val runs=mutableListOf<RunResult>()
    fun json():JSONObject {
        val made=runs.filter { it.exact }
        val counts=runs.map { it.count.toLong() }
        fun Double.mean()=if (isFinite()) rounded() else JSONObject.NULL
        return JSONObject().put("calls",runs.size).put("found",made.size)
            .put("direct_or_cut",made.count { it.direct }).put("source_hits",runs.count { it.hit })
            .put("failed_fixed_step",runs.count { it.found && !it.exact })
            .put("latency_ms",runs.map { it.nanos }.ms())
            .put("simulations",JSONObject().put("total",counts.sum()).put("mean",counts.average().mean())
                .put("median",counts.percentile(.5)).put("p95",counts.percentile(.95)))
            .put("mean_rails",made.map { it.rails }.average().mean())
            .put("mean_rails_before_pot",made.map { it.approachRails }.average().mean())
            .put("mean_travel_h",made.map { it.travel }.average().mean())
            .put("mean_power_pct",made.mapNotNull { it.force }.average().mean())
            .put("perfect_neighbourhood",made.count { it.tests>0 && it.kept==it.tests })
            .put("perturbed_made",made.sumOf { it.kept }).put("perturbed_total",made.sumOf { it.tests })
            .put("mean_stability",made.filter { it.tests>0 }.map { it.kept.toDouble()/it.tests }.average().mean())
    }
}

private class Matched {
    val plain=Measurements()
    val atlas=Measurements()
    private var gained=0
    private var lost=0
    private var avoidableRail=0
    fun add(pair:Pair<RunResult,RunResult>) {
        val (a,b)=pair
        plain.runs+=a
        atlas.runs+=b
        if (a.exact && !b.exact) lost++
        if (!a.exact && b.exact) gained++
        if (a.exact && a.direct && b.exact && !b.direct) avoidableRail++
    }
    fun json()=JSONObject().put("control",plain.json()).put("atlas",atlas.json())
        .put("gained",gained).put("lost",lost).put("direct_to_indirect",avoidableRail)
}

/** Time only the real nominated solver. No motor, file I/O, oracle replay
 * or cache writes in this interval. Alternate order to counter JIT bias. */
private fun paired(s:Scene,o:AtlasOptions,lib:AtlasLibrary,reverse:Boolean,audit:Boolean):Pair<RunResult,RunResult> {
    val d=s.detection()
    val history=PullHistory()
    val expert=PoolExpertModel()
    fun run(source:AtlasLibrary?):RunResult {
        val job=DirectShot(d,1,s.pocket,50,autoPower=true)
        val start=System.nanoTime()
        job.solve(o.model,history,expert,source)
        val nanos=System.nanoTime()-start
        val solution=job.solution
        val checked=if (!audit || solution==null) null else {
            val r=solution.route
            check(r.pocket==s.pocket && r.ball==1 && r.finisher==1)
            val kind=when { r.glance -> AtlasHint.CAROM; r.indirect -> AtlasHint.RAIL; else -> AtlasHint.DIRECT }
            AtlasTrial(s,o.model).audit(Attempt(Seed(r,kind),solution.angle,solution.percent))
        }
        return RunResult(solution!=null,checked!=null,nanos,job.simulations,job.usedAtlas,solution?.angle,
            solution?.percent,solution?.route?.kind,checked?.travel ?: .0,checked?.rails ?: 0,
            checked?.approachRails ?: 0,checked?.kept ?: 0,checked?.tested ?: 0,solution?.route?.indirect==false)
    }
    return if (!reverse) run(null) to run(lib) else {
        val second=run(lib)
        run(null) to second
    }
}

internal fun benchmark(o:AtlasOptions,validation:Boolean) {
    val (atlas,info)=inspectAtlas(o)
    val lib=AtlasLibrary(o.model,atlas)
    val splits=Partitions(o)
    val root=o.metadata().put("holdout_split",o.holdoutSplit).put("storage",info).put("threads",o.threads).put("rounds",o.rounds)
        .put("jvm",System.getProperty("java.runtime.version")).put("os",System.getProperty("os.arch"))
    val output=if (validation) "validation" else "benchmark"
    val warm=o.subset(splits.validation(),if (o.profile=="quick") 24 else 192)
    println("warming up on ${warm.size} validation scenes")
    ordered(warm.withIndex().toList(),o.threads,{ (i,s)->paired(s,o,lib,i%2==0,false) }) {}
    val sets=if (validation) listOf("validation" to splits.validation()) else
        listOf("train" to splits.training(),"holdout" to splits.holdout())
    val labels="found exact nanos simulations hit angle_deg pct route travel_h rails rails_before_pot kept tested direct".split(' ')
    GZIPOutputStream(File(o.folder,"$output.tsv.gz").outputStream()).bufferedWriter().use { out->
        out.appendLine((listOf("split","round","id","family","geometry")+listOf("control","atlas").flatMap { prefix->
            labels.map { prefix+"_"+it }
        }).joinToString("\t"))
        for ((name,all) in sets) {
            val scenes=o.subset(all)
            val matched=Matched()
            val family=sortedMapOf<String,Matched>()
            val fingerprint=scenes.joinToString("\n") { it.name+" "+it.geometry() }.encodeToByteArray().digest()
            repeat(o.rounds) { n->
                val stream=scenes
                ordered(stream.withIndex().toList(),o.threads,{ (i,s)->
                    s to paired(s,o,lib,(i+n)%2==0,true)
                }) { (scene,pair)->
                    matched.add(pair)
                    family.getOrPut(scene.family) { Matched() }.add(pair)
                    out.appendLine(listOf(name,n,scene.name,scene.family,scene.geometry(),pair.first.tsv(),
                        pair.second.tsv()).joinToString("\t"))
                    val size=matched.plain.runs.size
                    if (size%256==0) println("$name $size / ${scenes.size*o.rounds}")
                }
            }
            val result=matched.json().put("scenes",scenes.size).put("population",all.size)
                .put("scene_sha256",fingerprint)
            println("$name $result")
            root.put(name,result.put("families",JSONObject(family.mapValues { it.value.json() })))
            File(o.folder,"$output.json").writeText(root.toString(2)+"\n")
        }
    }
}
