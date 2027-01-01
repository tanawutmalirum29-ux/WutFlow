package com.wutflow.app.pool

import java.io.File
import kotlin.math.*
import org.json.JSONObject

/** Offline ablation only. Fit a small ridge regression for force and
 * lateral offset per inverse route type. It never predicts a pot, tunes
 * the physics, or runs on Android. */
private class Proposer {
    private val n=15
    private val matrix=Array(n) { i-> DoubleArray(n+2).also { it[i]=.2 } }
    private fun features(c:V,b:V,h:Int,spin:V,heading:Double,kick:Int?,bank:Int?):DoubleArray {
        val target=Scenes.holes[h]-b
        val q=b-c
        val axis=V.direction(heading)
        return doubleArrayOf(1.0,q.x,q.y,target.x,target.y,q.length(),target.length(),axis.x,axis.y,
            axis dot target.unit(),axis.normal() dot target.unit(),spin.x,spin.y,
            ((kick ?: -1)+1)/4.0,((bank ?: -1)+1)/4.0)
    }
    fun learn(row:AtlasHint) {
        val x=features(row.cue,row.target,row.pocket,row.spin,row.heading,row.kick,row.bank)
        for (i in x.indices) {
            for (j in x.indices) matrix[i][j]+=x[i]*x[j]
            matrix[i][n]+=x[i]*row.percent
            matrix[i][n+1]+=x[i]*row.side
        }
    }
    fun fit() {
        // The ridge term makes the normal matrix positive definite.
        for (i in 0 until n) {
            val pivot=matrix[i][i]
            for (j in i until n+2) matrix[i][j]/=pivot
            for (k in 0 until n) if (k!=i) {
                val m=matrix[k][i]
                for (j in i until n+2) matrix[k][j]-=matrix[i][j]*m
            }
        }
    }
    fun offer(scene:Scene,seed:Seed):Attempt {
        val r=seed.route
        val x=features(scene.cue.p,scene.target.p,scene.pocket,scene.spin,r.angle,r.kick,r.bankRail)
        val p=x.indices.sumOf { x[it]*matrix[it][n] }.roundToInt().coerceIn(10,100)
        val side=x.indices.sumOf { x[it]*matrix[it][n+1] }.coerceIn(-.02,.02)
        return Attempt(seed,(r.angle+Math.toDegrees(atan2(side,r.approach))+360)%360,p)
    }
}

internal fun compareProposers(o:AtlasOptions) {
    val atlas=ShotAtlas.read(o.selectedFile.readBytes(),o.model)
    val lib=AtlasLibrary(o.model,atlas)
    val model=List(4) { Proposer() }
    atlas.entries().forEach { model[it.kind].learn(it) }
    model.forEach { it.fit() }
    val validation=o.subset(Partitions(o).validation())
    data class Score(val calls:Int,val made:Boolean,val elapsed:Long)
    fun test(s:Scene,regression:Boolean):Score {
        val start=System.nanoTime()
        val trial=AtlasTrial(s,o.model)
        val seeds=trial.seeds()
        val offered=if (regression) seeds.asSequence().map { model[it.kind].offer(s,it) }
        else lib.nearest(s.balls,s.target,s.pocket,s.spin).asSequence().mapNotNull { h->
            val a=seeds.asSequence().filter {
                it.kind==h.kind && it.route.kick==h.kick && it.route.bankRail==h.bank
            }.minByOrNull { abs(PoolAutoAim.error(it.route.angle,h.heading)) } ?: return@mapNotNull null
            val angle=h.project(a.route,s.cue.radius+s.target.radius) ?: return@mapNotNull null
            Attempt(a,angle,h.percent)
        }
        val made=offered.distinct().take(4).any { trial.play(it,true)?.potted?.size==1 }
        return Score(trial.calls,made,System.nanoTime()-start)
    }
    val k=mutableListOf<Score>()
    val r=mutableListOf<Score>()
    val sample=validation.withIndex().toList()
    fun run(set:List<IndexedValue<Scene>>,measure:Boolean) {
        ordered(set,o.threads,{ (i,s)->
            if (i%2==0) test(s,false) to test(s,true)
            else { val b=test(s,true); test(s,false) to b }
        }) { (a,b)-> if (measure) { k+=a; r+=b } }
    }
    run(sample.take(160),false)
    run(sample,true)
    fun stats(rows:List<Score>)=JSONObject().put("made",rows.count { it.made })
        .put("mean_simulations",rows.map { it.calls }.average().rounded())
        .put("time_ms",rows.map { it.elapsed }.ms())
    val result=o.metadata().put("split","validation").put("scenes",validation.size).put("threads",o.threads)
        .put("budget",4).put("ridge",stats(r)).put("lookup",stats(k)).put("sha256",o.selectedFile.readBytes().digest())
    File(o.root,"proposers.json").writeText(result.toString(2)+"\n")
    println(result)
}
