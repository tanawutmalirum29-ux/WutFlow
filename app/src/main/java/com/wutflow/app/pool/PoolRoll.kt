package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

internal data class RollGuide(val ball:Int,val radius:Double,val path:List<V>,val track:Int?=null,val tint:Int?=null)

/** First clean prediction per ball, compared only with independently observed
 * stationary positions. Keep interrupted/uncertain predictions in the report
 * but never use them as measured stops or training labels. */
internal class PoolRoll(private val cushion:Double=PoolParameter.CUSHION.baseline,private val expert:PoolExpertModel=PoolExpertModel(),
                        private val rollDrag:Double=PoolPhysics.ROLL_DRAG) {
    constructor(model:Model,expert:PoolExpertModel):this(model.k.cushion,expert,model.dynamics[PoolParameter.ROLL_DRAG])
    private class Track(var label:Int) {
        // Disagreement removes the optional label permanently. It must
        // never splice two paths together or stop a visible disk.
        fun unlabel() {
            label=-1
            prediction?.put("ball",-1)
            guide=guide?.copy(ball=-1)
        }
        val positions=ArrayDeque<PoolPhysics.Position>()
        var prediction:JSONObject?=null
        var guide:RollGuide?=null
        var frozenEnd:V?=null
        var refitAt=0

        /** Only move the overlay. Retire a bank after observed motion
         * reverses its normal component near the predicted cushion. */
        fun advance(p:V,margin:Double) {
            val g=guide ?: return
            val prev=g.path.first()
            val next=g.path[1]
            val step=p-prev
            val following=g.path.getOrNull(2)
            val turn=following?.let { ((next-prev).unit()-(it-next).unit()).unit() }
            val banked=turn!=null && (prev-next).length()<=step.length()+margin*2 &&
                (step dot turn)<-margin*.2
            val rest=g.path.drop(if (banked) 2 else 1)
            guide=g.copy(path=listOf(p)+rest)
        }
    }
    private val tracks=mutableMapOf<Int,Track>()
    private val issued=linkedMapOf<Int,JSONObject>()
    val guides get()=tracks.values.mapNotNull { it.guide }
    val waiting get()=guides.isNotEmpty()
    fun result()=JSONArray(issued.values.toList())
    private fun interrupt(track:Track,why:String) {
        if(track.guide!=null) track.prediction?.put("status",why)
        track.guide=null
    }
    fun gap() {
        tracks.values.forEach { interrupt(it,"GAP") }
        tracks.clear()
    }
    fun finish() { tracks.values.forEach { interrupt(it,"UNCONFIRMED") } }

    fun observe(ms:Int,frame:Detection,keys:List<Int>) {
        if (frame.pockets.size!=6 || keys.size!=frame.balls.size || keys.distinct().size!=keys.size) return gap()
        val height=frame.table.h
        val margin=maxOf(.008,3.0/height)
        val recessed=PoolMouths.read(frame.pockets)?.recessed==true
        // Freeze the previous frame before any key advances. Two disks can
        // cross a contact in a single sample and already be apart at both ends.
        val prior=keys.map { tracks[it]?.positions?.lastOrNull() }
        fun sweptContact(i:Int):Boolean {
            val a=prior[i] ?: return false
            if (ms-a.ms !in 10..PoolPhysics.ROLL_GAP_MS) return false
            val ball=frame.balls[i]
            for (j in frame.balls.indices) {
                if (i==j) continue
                val b=prior[j] ?: continue
                if (a.ms!=b.ms) continue
                val other=frame.balls[j]
                val offset=a.p-b.p
                val step=ball.center-other.center-offset
                val square=step dot step
                if (square<1e-10) continue
                val t=-(offset dot step)/square
                if (t>0 && t<1 && (offset+step*t).length()<ball.radius+other.radius+margin) return true
            }
            return false
        }
        val seen=mutableSetOf<Int>()
        for ((index,b) in frame.balls.withIndex()) {
            if (b.radius<.02) continue
            val key=keys[index]
            val label=b.number?.takeIf { n->b.confidence>=.74 && frame.balls.count { it.number==n }==1 } ?: -1
            val p=b.center
            fun inside(q:V)=minOf(q.x,2-q.x,q.y,1-q.y)>b.radius+margin
            val others=frame.balls.filterIndexed { i,_ -> i!=index }.map { Ball(it.number ?: -1,it.center,it.radius) }
            val old=tracks[key]
            if (old!=null && (ms-old.positions.last().ms !in 10..PoolPhysics.ROLL_GAP_MS ||
                    (old.label==0)!=(label==0))) {
                interrupt(old,"GAP")
                tracks.remove(key)
            }
            // A later contact or pocket traversal invalidates the free-roll
            // continuation, while a rail approach alone must not invalidate a bank.
            // A head-on impact can reverse a track between samples
            // without the two centre segments crossing. Require motion
            // on both sides of the turn, well clear of any possible bank.
            val reversed=if (old?.guide!=null && old.positions.size>=2) {
                val prev=old.positions.last()
                val after=p-prev.p
                val reach=(ms-prev.ms)*PoolPhysics.SLOW_CUE_LIMIT/1000.0+margin
                // A repeated frame at impact has no useful direction.
                // Look back only as far as the last distinct centre.
                val origin=old.positions.lastOrNull {
                    prev.ms-it.ms<=2*PoolPhysics.ROLL_GAP_MS && (prev.p-it.p).length()>margin*1.5
                }
                origin!=null && ((prev.p-origin.p).unit() dot after)< -margin*1.5 &&
                    minOf(prev.p.x,2-prev.p.x,prev.p.y,1-prev.p.y)>b.radius+reach
            } else false
            if (reversed || (old?.guide!=null && sweptContact(index)) ||
                others.any { (it.p-p).length()<b.radius+it.radius+margin } ||
                frame.pockets.any { (it-p).length()<b.radius*2.6+margin }) {
                tracks.remove(key)?.let { interrupt(it,"CONTACT_OR_POCKET") }
                continue
            }
            val track=tracks.getOrPut(key) { Track(label) }
            if (track.label!=label) track.unlabel()
            seen+=key
            val samples=track.positions
            samples.addLast(PoolPhysics.Position(ms,p))
            while (ms-samples.first().ms>1100) samples.removeFirst()
            val predicted=track.prediction
            if (track.guide!=null) {
                val recent=samples.takeLastWhile { ms-it.ms<=450 }
                if (recent.size>=4 && ms-recent.first().ms>=300 &&
                    recent.all { (it.p-p).length()<=maxOf(.004,2.1/height) }) {
                    if (predicted!=null) predicted.put("stop_ms",ms).put("actual",p.xy())
                        .put("error",(requireNotNull(track.frozenEnd)-p).length().rounded()).put("status","MEASURED")
                    track.guide=null
                    continue
                }
                track.advance(p,margin)
                if (ms-track.refitAt<120) continue
                track.refitAt=ms
            } else {
                val first=issued[key]
                if (first!=null && first.optString("status")!="CONTACT_OR_POCKET") continue
                if (first==null && issued.size>=16) continue
            }
            if (samples.size<8 || !samples.all { inside(it.p) }) continue
            // The expert separates cue and object physics only. A number
            // is optional metadata for legacy records, never a track key.
            val id=track.label
            val span=(samples.last().ms-samples.first().ms)/1000.0
            if(span<=0)continue
            val roughSpeed=(samples.last().p-samples.first().p).length()/span
            val drag=if (expert.has(ExpertKind.DRAG,id))
                expert.predict(ExpertKind.DRAG,id,roughSpeed,0.0,cushion) else rollDrag
            val roll=PoolPhysics.freeRoll(samples,b.radius,height,drag) ?: continue
            // The first rail's incidence controls the compact regressor.
            val axis=roll.velocity.unit()
            val dx=if(axis.x>1e-8)(2-b.radius-p.x)/axis.x else if(axis.x< -1e-8)(b.radius-p.x)/axis.x else Double.POSITIVE_INFINITY
            val dy=if(axis.y>1e-8)(1-b.radius-p.y)/axis.y else if(axis.y< -1e-8)(b.radius-p.y)/axis.y else Double.POSITIVE_INFINITY
            val incidence=if(dx<dy) kotlin.math.abs(axis.x) else kotlin.math.abs(axis.y)
            // Match the settled rebound used in the pre-shot solver on
            // this cloth. A learned output replaces only its own axis.
            val objectRoll=recessed && id!=0
            val learnedNormal=expert.has(ExpertKind.NORMAL,id)
            val learnedTangent=expert.has(ExpertKind.TANGENT,id)
            val normal=if (objectRoll && !learnedNormal) PoolPhysics.RAIL_NORMAL
                else expert.predict(ExpertKind.NORMAL,id,roll.speed,incidence,cushion)
            val tangent=if (objectRoll && !learnedTangent) PoolPhysics.RAIL_TANGENT
                else expert.predict(ExpertKind.TANGENT,id,roll.speed,incidence,cushion)
            val path=PoolPhysics.rollPath(p,b.radius,roll,normal,frame.pockets,others,margin,tangent,
                recessedCue=recessed && id==0) ?: continue
            if(path.points.size<2) continue
            // A fresh fit can move the live endpoint without improving
            // the recorded score retrospectively.
            // A fresh run after impact can restore the overlay. Never
            // replace the original forecast or score a different run.
            if (key in issued) {
                track.refitAt=ms
                track.guide=RollGuide(track.label,b.radius,path.points,key,b.tint)
                continue
            }
            if (id>=0 && issued.values.any { it.getInt("ball")==id }) track.unlabel()
            val row=JSONObject().put("ball",track.label).put("track",key).put("ms",ms).put("from",p.xy()).put("end",path.points.last().xy())
                .put("samples",samples.size).put("span_ms",ms-samples.first().ms)
                .put("speed",roll.speed.rounded()).put("drag",roll.drag.rounded())
                .put("distance",path.distance.rounded()).put("path",JSONArray(path.points.map { it.xy() }))
                .put("rails",JSONArray(path.rails)).put("cushion",normal).put("tangent",path.tangents.firstOrNull() ?: tangent)
                .put("rail_tangents",JSONArray(path.tangents))
                .put("rail_profile",when {
                    learnedNormal || learnedTangent -> "learned-real"
                    objectRoll -> "object-screen-fit"
                    id==0 -> "cue-screen-fit"
                    else -> "signed-model-estimate"
                }).put("status","PENDING")
            issued[key]=row
            track.prediction=row
            track.refitAt=ms
            track.frozenEnd=path.points.last()
            track.guide=RollGuide(track.label,b.radius,path.points,key,b.tint)
        }
        for(id in tracks.keys.toList()) if(id !in seen) tracks.remove(id)?.let { interrupt(it,"GAP") }
    }
}
