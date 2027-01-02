package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** All distances here are table heights, not UV or screen pixels. */
internal data class GridPoint(val ms:Int,val p:V) {
    fun json()=JSONArray(listOf(ms,p.x.rounded(),p.y.rounded()))
}

internal data class GridBank(val sample:GridPoint,val rail:Int,val incoming:Double,val outgoing:Double,
                             val resolved:Boolean=true) {
    private fun toNormal(angle:Double):Double {
        val unit=V.direction(angle)
        return Math.toDegrees(acos(abs(if(rail<2)unit.x else unit.y).coerceAtMost(1.0)))
    }
    fun json()=JSONObject().put("at",sample.json()).put("rail",rail)
        .put("resolved",resolved).apply {
            if(resolved)put("incidence_deg",toNormal(incoming).rounded()).put("reflection_deg",toNormal(outgoing).rounded())
                .put("in_deg",incoming.rounded()).put("out_deg",outgoing.rounded())
        }
}

internal fun gridAngle(a:Double,b:Double)=abs(((a-b)%360+540)%360-180)

internal data class GridRun(val path:List<GridPoint>,val radius:Double,val holes:List<V>,
                            val shot:Shot,val model:Model) {
    init {
        require(path.size>=5 && path.first().ms==0 && path.last().ms>=300)
        require(path.zipWithNext().all{(a,b)-> b.ms-a.ms in 1..PoolPhysics.ROLL_GAP_MS &&
            (b.p-a.p).length()<=.015+.006*(b.ms-a.ms)})
        require(path.all{it.p.x in .0..2.0 && it.p.y in .0..1.0})
        require(radius in .014..0.04 && PoolMouths.read(holes)?.recessed==true)
        require(shot.power in .10..1.0 && shot.angle.isFinite() && shot.spin.length()<=1.0)
    }
    val origin get()=path.first().p
    val stop get()=path.last().p
    private val initial=path.first{it.ms>=135}
    val speed=(initial.p-origin).length()*1000/initial.ms
    val heading=(initial.p-origin).degrees()
    // Use optical extrema. A nearby rail by itself is not a bank. Never insert a
    // predicted contact into the observation sequence, even for a missed frame.
    val banks by lazy {
        val found=mutableListOf<GridBank>()
        for (rail in 0..3) {
            fun distance(p:V)=when(rail){0->p.x;1->2-p.x;2->p.y;else->1-p.y}
            for (i in 1 until path.lastIndex) {
                val m=path[i]
                val near=distance(m.p)
                if (near>radius+.06 || near>distance(path[i-1].p) || near>distance(path[i+1].p)) continue
                val prev=path.lastOrNull{it.ms<=m.ms-125} ?: continue
                val next=path.firstOrNull{it.ms>=m.ms+125} ?: continue
                if (distance(prev.p)-near<.008 || distance(next.p)-near<.008 ||
                    path.any{it.ms in prev.ms..next.ms && distance(it.p)<near} ||
                    found.any{it.rail==rail && abs(it.sample.ms-m.ms)<250}) continue
                found+=GridBank(m,rail,(m.p-prev.p).degrees(),(next.p-m.p).degrees())
            }
        }
        // Adjacent contacts can share a single frame. Keep their observed
        // extrema, but do not label a chord through two impacts as an angle.
        found.sortedBy{it.sample.ms}.map{hit->
            hit.copy(resolved=found.none{it!==hit && abs(it.sample.ms-hit.sample.ms)<125})
        }
    }
    // Thin high-frequency quantisation noise without cutting across resolved banks.
    val travel by lazy {
        var last=path.first()
        var sum=0.0
        for (s in path.drop(1)) if(s.ms-last.ms>=100 || s==path.last() || banks.any{it.sample==s}) {
            sum+=(s.p-last.p).length()
            last=s
        }
        sum
    }
    fun observed()=JSONObject().put("path_h",JSONArray(path.map{it.json()})).put("speed_h_s",speed.rounded())
        .put("interval_ms",initial.ms).put("travel_h",travel.rounded()).put("banks",JSONArray(banks.map{it.json()}))
        .put("heading_deg",heading.rounded()).put("radius",radius).put("input",shot.json())
        .put("holes_uv",JSONArray(holes.map{it.xy()})).put("model",model.json())
}

internal data class GridFit(val launch:List<Double> = List(4){1.0},val drag:Double=1.0,val revision:Int=0) {
    fun json()=JSONObject().put("schema",1).put("revision",revision)
        .put("launch",JSONArray(launch)).put("drag",drag)
    fun simulate(run:GridRun)=simulate(listOf(Ball(0,run.origin,run.radius)),run.shot,run.model,run.holes)
    fun simulate(balls:List<Ball>,s:Shot,model:Model,holes:List<V>,recordPath:Boolean=true):Trace {
        require(PoolMouths.read(holes)?.recessed==true)
        val speed=if (s.spin==V.ZERO) PoolReleaseCurve.nominal(s.power,model.dynamics)*launch[band(s.power)] else null
        return PoolPhysics.play(balls,s,model,holes=holes,recordPath=recordPath,
            practice=PracticeTune(friction=drag),releaseSpeed=speed)
    }
    companion object {
        val levels=listOf(10..34,35..59,60..79,80..100)
        fun band(power:Double)=levels.indexOfLast{power*100+1e-7>=it.first}
    }
}

internal class GridReplay(val run:GridRun,val fit:GridFit) {
    val trace=fit.simulate(run)
    private val banks=trace.events.filter{it.kind==Impact.CUSHION}
    // Only interpolate the simulation. The observations retain their timestamps.
    private fun at(ms:Int):V {
        val a=trace.path
        val i=a.binarySearchBy(ms){it.ms}
        if(i>=0)return a[i].p
        val j=-i-1
        if(j==0)return a.first().p
        if(j==a.size)return a.last().p
        val p=a[j-1];val q=a[j]
        return p.p+(q.p-p.p)*((ms-p.ms).toDouble()/(q.ms-p.ms))
    }
    val positions=run.path.map{at(it.ms)}
    val errors=run.path.mapIndexed{i,p->(positions[i]-p.p).length()}
    val mean=(1 until errors.size).sumOf{i->
        (errors[i]+errors[i-1])*.5*(run.path[i].ms-run.path[i-1].ms)
    }/run.path.last().ms
    val stop=(trace.path.last().p-run.stop).length()
    val missed=trace.potted.isNotEmpty() || !trace.stopped
    val angles=run.banks.mapIndexed{i,bank->
        if(!bank.resolved)return@mapIndexed null
        val hit=banks.getOrNull(i)?.takeIf{it.other==bank.rail} ?: return@mapIndexed null
        val outgoing=at(hit.ms+125)-at(hit.ms)
        if(outgoing.length()>.004) gridAngle(outgoing.degrees(),bank.outgoing) else null
    }
    val postBank=run.banks.map{hit->
        val i=run.path.indexOfFirst{it.ms>=hit.sample.ms+250}
        errors.getOrNull(i)
    }
    val extra=max(0,banks.size-run.banks.size)
    val loss=mean+stop*.5+(if(missed)1.0 else .0)+
        .05*(extra+angles.indices.count{run.banks[it].resolved && angles[it]==null})
    fun metrics()=JSONObject().put("mae_h",mean.rounded()).put("stop_h",if(missed)JSONObject.NULL else stop.rounded())
        .put("bank_deg",JSONArray(angles.map{it?.rounded() ?: JSONObject.NULL}))
        .put("post_bank_h",JSONArray(postBank.map{it?.rounded() ?: JSONObject.NULL}))
        .put("extra_banks",extra).put("miss",missed)
    // Compact time-aligned excerpt for the existing MP4 sidecar. The private
    // journal retains the entire measured and integrated series.
    fun excerpt():JSONArray {
        val last=run.path.lastIndex
        val intervals=min(12,last)
        return JSONArray((0..intervals).map{k->
            val i=k*last/intervals
            val p=run.path[i]
            JSONArray(listOf(p.ms,p.p.x.rounded(),p.p.y.rounded(),positions[i].x.rounded(),
                positions[i].y.rounded(),errors[i].rounded()))
        })
    }
    fun json()=metrics().put("fit",fit.json()).put("trace",trace.json())
        .put("errors_h",JSONArray(errors.map{it.rounded()}))
}

/** Linearised least squares over a shared rolling drag and four release bands.
 * Evaluate the two Jacobian columns at the same frozen reference. One shot
 * contributes one time-normalised equation, regardless of frame rate.
 * Keep the sufficient statistics offline from the live signed physics. */
internal class GridEquations(private val sums:JSONObject=JSONObject()) {
    private fun value(key:String)=sums.optDouble(key,.0)
    private fun add(key:String,v:Double) { sums.put(key,value(key)+v) }
    fun observe(base:GridReplay) {
        require(base.fit==GridFit() && base.run.shot.spin==V.ZERO)
        val r=base.run
        val b=GridFit.band(r.shot.power)
        val step=.005
        val speed=GridReplay(r,GridFit(launch=List(4){if(it==b)1+step else 1.0}))
        val drag=GridReplay(r,GridFit(drag=1+step))
        // Discontinuous branches (pot vs rail, different rail order) do not
        // supply a local derivative. Count them for coverage/error regardless.
        fun topology(t:Trace)=t.events.map{it.kind to it.other}
        if (listOf(base,speed,drag).any{it.missed || topology(it.trace)!=topology(base.trace)}) return
        var weight=.0
        for (i in 1..r.path.lastIndex) {
            val e=r.path[i].p-base.positions[i]
            val u=(speed.positions[i]-base.positions[i])*(1/step)
            val v=(drag.positions[i]-base.positions[i])*(1/step)
            if(max(u.length(),v.length())>20)continue
            val dt=(r.path[i].ms-r.path[i-1].ms).toDouble()/r.path.last().ms
            val w=dt*min(1.0,.06/max(.0001,e.length()))
            add("uu$b",w*(u dot u));add("uv$b",w*(u dot v));add("vv",w*(v dot v))
            add("ue$b",w*(u dot e));add("ve",w*(v dot e))
            weight+=w
        }
        if(weight>0)add("n",1.0)
    }
    fun solve():GridFit {
        // Unit ridge prior on the unmodified model. Eliminate the four
        // independent launch terms (Schur complement), then back substitute.
        val bands=GridFit.levels.indices
        fun norm(i:Int)=1+value("uu$i")
        val rhs=value("ve")-bands.sumOf{value("uv$it")*value("ue$it")/norm(it)}
        val denom=1+value("vv")-bands.sumOf{value("uv$it").pow(2)/norm(it)}
        val delta=(rhs/denom).coerceIn(-.20,.20)
        return GridFit(bands.map{i->1+((value("ue$i")-value("uv$i")*delta)/norm(i)).coerceIn(-.1,.1)},
            1+delta,value("n").toInt())
    }
}
