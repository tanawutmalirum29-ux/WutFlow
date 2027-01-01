package com.wutflow.app.pool

import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** Reconstruct full precision from the deterministic generator. A previous
 * archive whose generator changed can still be rechecked from its recorded
 * coordinates, but cannot be repackaged as current training evidence. */
internal class SceneIndex(deep:Boolean) {
    private val all=Scenes.split(0,deep)
    private val grid=all.filter { it.family=="grid" }
    private val index=(all+grid.flatMap(Scenes::refine)+grid.flatMap(Challenges::around)+
        Challenges.crowds(0,deep)).associateBy { it.name }

    fun recover(row:JSONObject,legacy:Boolean):Scene {
        val name=row.getString("id")
        val scene=index[name]
        val spin=row.getJSONArray("spin").let { V(it.getDouble(0),it.getDouble(1)) }
        val fixed=row.optInt("fixed_pct").takeIf { it>0 }
        if (scene!=null && scene.geometry()==row.getString("geometry") && scene.spin==spin &&
            scene.fixed==fixed && scene.family==row.getString("family")) return scene
        require(legacy) { "Unknown scene or coordinates $name" }
        val values=row.getJSONArray("balls_uv")
        val balls=List(values.length()) { i->
            val item=values.getJSONArray(i)
            Ball(item.getInt(0),V(2*item.getDouble(1),item.getDouble(2)),item.getDouble(3))
        }
        return Scene(name,row.getString("family"),balls,row.getInt("pocket"),spin,fixed)
    }
}

private fun JSONObject.index(k:String)=optInt(k,-1).takeIf { it>=0 }

private data class Check(val s:Scene,val calls:Int,val attempts:Int,val kept:List<Evaluation>) {
    fun shortlist():List<Evaluation> {
        // Avoid five nearly identical powers displacing the only clear
        // alternative. Keep a direct option whenever there is one.
        val distinct=kept.distinctBy { Triple(it.route.kick,it.route.bankRail,it.route.glance) }
        return (listOfNotNull(kept.firstOrNull { !it.route.indirect })+distinct+kept)
            .distinctBy { it.shot }.take(3).sortedWith(Evaluation.order)
    }
}

private fun recheck(o:AtlasOptions,index:SceneIndex,line:String,legacy:Boolean):Check {
    val row=JSONObject(line)
    require(row.getString("source")=="simulation")
    if (!legacy) require(row.getString("dynamics")==ShotAtlas.DYNAMICS && row.getString("model")==o.model.version)
    val s=index.recover(row,legacy)
    val answers=row.getJSONArray("answers")
    if (answers.length()==0) return Check(s,0,0,emptyList())
    val trial=AtlasTrial(s,o.model)
    val seeds=trial.seeds()
    val kept=mutableListOf<Evaluation>()
    for (i in 0 until answers.length()) {
        val answer=answers.getJSONObject(i)
        val origin=answer.getDouble("base_deg")
        val seed=seeds.filter { (r,kind)->
            kind==answer.getInt("seed") && r.ball==answer.getInt("first") && r.finisher==answer.getInt("finish") &&
                r.second==answer.index("second") && r.kick==answer.index("kick") &&
                r.bankRail==answer.index("bank") && r.relayRail==answer.index("relay")
        }.minByOrNull { abs(PoolAutoAim.error(it.route.angle,origin)) } ?: continue
        val r=seed.route
        val power=answer.getInt("power_pct")
        if (power !in 10..100 || s.fixed!=null && power!=s.fixed) continue
        val old=Attempt(seed,answer.getDouble("angle_deg"),power)
        val replay=if (s.transfer) old else {
            val h=AtlasHint.from(s.balls,Scenes.holes,r,old.shot(s.spin),seed.kind,0,0,.0) ?: continue
            // Quantisation of the transverse offset matters on very short
            // legs and thin banks. Replay the actual device representation.
            val compact=h.copy(side=(h.side*100000).roundToInt()*.00001,
                radii=V((h.radii.x*10000).roundToInt()*.0001,(h.radii.y*10000).roundToInt()*.0001))
            val angle=compact.project(r,s.cue.radius+s.target.radius) ?: continue
            old.copy(angle=angle)
        }
        val check=trial.audit(replay) ?: continue
        if (check.trace.potted.size==1) kept+=check
    }
    return Check(s,trial.calls,answers.length(),kept.sortedWith(Evaluation.order))
}

/** Pack and verification independently repeat all nominations and all
 * perturbations. Neither the archive pot flag nor its ranking is trusted.
 * A replay of stale physics only produces a diagnostic candidate file. */
internal fun compileAtlas(o:AtlasOptions) {
    val legacy=o.command=="replay"
    val verify=o.command=="verify"
    require(o.prior==null || legacy)
    val sources=if (legacy) listOf(o.prior ?: o.archive)
        else listOfNotNull(o.archive,File(o.root,"extension/solutions.jsonl.gz").takeIf { it.isFile })
    require(sources.all { it.isFile }) { "Train the requested model first or specify a simulation archive" }
    val started=System.nanoTime()
    val index=SceneIndex(o.deep)
    val layers=List(3){ mutableListOf<AtlasHint>() }
    val versions=JSONArray()
    val sampleTypes=mutableSetOf<String>()
    val examples=JSONArray()
    val routes=sortedMapOf<String,Int>()
    var scenes=0
    var solved=0
    var attempts=0
    var kept=0
    var multiple=0
    var calls=0L
    for (source in sources) GZIPInputStream(source.inputStream().buffered(),65536).bufferedReader().use { reader->
        val header=JSONObject(reader.readLine())
        require(header.getString("source")=="simulation" && header.getInt("schema")==ShotAtlas.SCHEMA)
        if (!legacy) require(header.getString("dynamics")==ShotAtlas.DYNAMICS &&
            parseModel(header.getJSONObject("model"))==o.model && header.getString("profile")==o.profile)
        versions.put(header)
        val lines=reader.lineSequence().let { if (o.limit>0) it.take(o.limit) else it }
        orderedStream(lines,o.threads,{ recheck(o,index,it,legacy) }) { check->
            calls+=check.calls
            attempts+=check.attempts
            kept+=check.kept.size
            if (check.kept.isNotEmpty()) solved++
            val shortlist=check.shortlist()
            val rows=shortlist.mapNotNull { it.hint(check.s) }
            if (rows.size>1) multiple++
            rows.forEachIndexed { i,h-> layers[i]+=h }
            for (e in shortlist) {
                routes[e.route.kind]=(routes[e.route.kind] ?: 0)+1
                if (sampleTypes.add(e.route.kind))
                    examples.put(Lesson(check.s,1,check.calls,listOf(e)).json(o))
            }
            if (++scenes%1024==0) println("$scenes scenes $kept / $attempts revalidated $calls simulations")
        }
    }
    val rows=layers.flatten().take(ShotAtlas.MAX_ROWS)
    val result=ShotAtlas.encode(o.model,o.revision,rows)
    val decoded=ShotAtlas.read(result,o.model)
    check(decoded.size==rows.size)
    if (verify) require(result.contentEquals(o.selectedFile.readBytes())) { "Rebuilt catalogue differs from active data" }
    val folder=File(o.root,if (legacy) "rechecked" else "packed").apply { mkdirs() }
    if (!verify) {
        File(folder,o.file.name).writeBytes(result)
        File(folder,"examples.json").writeText(examples.toString(2)+"\n")
    }
    val info=o.metadata().put("input",versions).put("checked_scenes",scenes).put("solved",solved)
        .put("multiple",multiple).put("calls",calls).put("archive_answers",attempts)
        .put("revalidated",kept).put("excluded",attempts-kept).put("shortlist_by_route",JSONObject(routes))
        .put("rows",rows.size).put("data_bytes",result.size).put("sha256",result.digest())
        .put("threads",o.threads).put("seconds",((System.nanoTime()-started)*1e-9).rounded())
    File(folder,o.command+".json").writeText(info.toString(2)+"\n")
    println(info)
}
