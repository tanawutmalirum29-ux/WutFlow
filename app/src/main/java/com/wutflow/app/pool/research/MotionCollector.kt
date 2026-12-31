package com.wutflow.app.pool.research

import com.wutflow.app.pool.Bounds
import com.wutflow.app.pool.Detection
import com.wutflow.app.pool.Reading
import com.wutflow.app.pool.V
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal fun V.point()=JSONArray(listOf(x,y))
internal fun JSONArray.vector()=V(getDouble(0),getDouble(1))
private fun V.direction()=degrees().takeIf { length()>1e-8 }
private fun Detection.snapshot()=JSONArray(balls.map {
    json("number" to it.number,"p" to it.center.point(),"r" to it.radius,"confidence" to it.confidence)
})

/** Tracks and derivatives exist only over contiguous optical evidence. No simulated state. */
internal class MotionCollector(private val out:ResearchLog) {
    val parameters=Parameters()
    var hits=0L
        private set
    var banks=0L
        private set
    var samples=0L
        private set
    var shots=0
        private set

    private data class Disk(val id:Long,val b:Reading,val t:Long,val v:V?=null,val dt:Double=0.0,
                            val distance:Double=0.0,val moving:Boolean=false,val quiet:Long?=null,
                            val anchor:V=b.center)
    private data class Arm(val t:Long,val d:Detection)
    private class Stroke(val index:Int,val before:Arm,val start:Long,val speed:Double,val angle:Double,
                         val power:Double?,val spin:V?,val launchAt:Long) {
        var hits=0
        var rails=0
        var cut:Double?=null
        var quiet:Long?=null
        var lost=false
        var travel=0.0
    }
    private var arm:Arm?=null
    private var stroke:Stroke?=null
    private var serial=0L
    private var last:List<Disk> = emptyList()
    private var bounds:Bounds?=null
    private var previousTime:Long?=null
    private var stationarySince:Long?=null
    private val disappearing=mutableMapOf<Int,Pair<Disk,V>>()
    private var priorContacts=emptySet<Pair<Long,Long>>()

    fun gap(t:Long,why:String) {
        if (last.isNotEmpty()) out.line(Stream.RAW,json("t_us" to t,"kind" to "break","reason" to why))
        stroke?.let { end(t,null,why) }
        arm=null
        stationarySince=null
        last=emptyList()
        bounds=null
        previousTime=null
        disappearing.clear()
        priorContacts=emptySet()
    }
    private fun end(t:Long,d:Detection?,reason:String) {
        val s=stroke ?: return
        val before=s.before.d
        val full=d!=null && !s.lost && before.confidence>=.74
        val power=s.power
        val endCue=d?.balls?.singleOrNull { it.number==0 }?.center
        val origin=before.balls.single { it.number==0 }.center
        val offset=endCue?.minus(origin)
        val axis=V.direction(s.angle)
        if (power!=null && power>0 && full) {
            val bin=(power*20).roundToInt()*5
            if (bin in 5..100) parameters.power.getOrPut(bin) { Moments() }.add(s.speed,before.confidence,s.start)
        }
        out.line(Stream.SHOTS,json("kind" to "shot","source" to "INFERRED","shot" to s.index,
            "t_us" to s.start,"before_us" to s.before.t,"launch_sample_us" to s.launchAt,"end_us" to t,
            "stop_us" to s.quiet.takeIf { d!=null },"status" to reason,"continuous" to full,
            "before" to before.snapshot(),"after" to d?.snapshot(),"pockets" to JSONArray(before.pockets.map { it.point() }),
            "cue_deg" to before.ui.cueAngle,"aim_deg" to before.ui.aimAngle,"motion_deg" to s.angle,
            "gauge" to power,"pull" to before.ui.pull,"spin_ui" to s.spin?.point(),
            "first_interval_speed" to s.speed,
            "cue_forward_H" to offset?.dot(axis),"cue_lateral_H" to offset?.dot(axis.normal()),"cue_distance" to s.travel,"hits" to s.hits,
            "cut_deg" to s.cut,"cushions" to s.rails))
        stroke=null
    }

    private fun match(b:Reading,all:List<Reading>,dt:Double):Disk? {
        // A repeated number alone is insufficient after a long jump. Anonymous
        // outlines must be unambiguous in both directions inside the gate.
        val maxStep=.012+dt*8
        fun compatible(a:Reading,c:Reading)=
            (a.number==null || c.number==null || a.number==c.number) &&
                (a.center-c.center).length()<=maxStep
        val exact=last.singleOrNull { b.number!=null && b.number==it.b.number && compatible(b,it.b) }
        if (exact!=null) return exact
        val gate=min(maxStep,b.radius*1.7)
        fun close(a:Reading,c:Reading)=compatible(a,c) && (a.center-c.center).length()<gate
        val candidate=last.singleOrNull { close(it.b,b) } ?: return null
        return candidate.takeIf { all.count { close(it,candidate.b) }==1 }
    }

    fun observe(t:Long,d:Detection) {
        val old=bounds
        if (old!=null && maxOf(abs(old.l-d.table.l),abs(old.t-d.table.t),abs(old.r-d.table.r),abs(old.b-d.table.b))>2)
            gap(t,"TABLE_CHANGED")
        val dt=(t-(previousTime ?: t))/1e6
        if (previousTime!=null && (dt<=0 || dt>.12)) gap(t,"TIME_GAP")
        bounds=d.table
        previousTime=t
        val noise=1.5/d.table.h
        val prior=last.associateBy { it.id }
        val matched=mutableSetOf<Long>()
        val disks=d.balls.map { b ->
            val a=match(b,d.balls,dt)?.takeIf { matched.add(it.id) }
            val id=a?.id ?: ++serial
            samples++
            out.line(Stream.POS,listOf(t,id,b.number ?: "",b.center.x,b.center.y,b.radius,b.confidence).joinToString(","))
            if (b.confidence>=.74) parameters.radius.add(b.radius,b.confidence,t)
            if (a==null) return@map Disk(id,b,t)
            val delta=b.center-a.b.center
            val v=delta*(1/dt)
            val speed=v.length()
            val acceleration=a.v?.let { (v-it)*(2/(dt+a.dt)) }
            val tangential=a.v?.let { (speed-it.length())*2/(dt+a.dt) }
            val moves=delta.length()>noise || (b.center-a.anchor).length()>noise
            val distance=a.distance+delta.length()
            val quality=min(a.b.confidence,b.confidence)
            if (delta.length()>noise && quality>=.74) parameters.speed.add(speed,quality,t)
            out.line(Stream.VEL,listOf(t,id,a.t,v.x,v.y,speed,v.direction(),acceleration?.x,acceleration?.y,
                tangential,distance).joinToString(",") { it?.toString().orEmpty() })
            val quiet=if (moves) null else a.quiet ?: a.t
            val stopped=a.moving && quiet!=null && t-quiet>=350_000
            if (stopped) out.line(Stream.RAW,json("t_us" to t,"kind" to "stop","source" to "INFERRED",
                "track" to id,"stop_us" to quiet,"distance" to distance,"noise_H" to noise))
            Disk(id,b,t,v,dt,distance,moves || a.moving && !stopped,quiet,if (moves) b.center else a.anchor)
        }
        if (d.pockets.size==6) d.pockets.forEachIndexed { i,p -> parameters.pocket(i,p.x,p.y,t) }
        checkPockets(t,d,matched)
        val cue=disks.singleOrNull { it.b.number==0 }
        val start=arm
        val velocity=cue?.v
        if (stroke==null && start!=null && t-start.t<=350_000 && cue!=null && velocity!=null &&
            !d.ui.placing && velocity.length()*dt>noise && velocity.length()>.08 &&
            prior[cue.id]?.b?.number==0 && start.d.balls.any { it.number==0 && (it.center-prior.getValue(cue.id).b.center).length()<noise*2 }) {
            val ui=start.d.ui
            stroke=Stroke(++shots,start,prior.getValue(cue.id).t,velocity.length(),velocity.degrees(),ui.power,ui.spin,t)
            arm=null
        }
        stroke?.let { s ->
            if (matched.size!=last.size || matched.size!=disks.size || cue==null) s.lost=true
            if (velocity!=null) s.travel+=velocity.length()*dt
            if (d.balls.any { it.confidence<.74 }) s.lost=true
        }
        contacts(disks,prior,d,noise)
        val quiet=disks.isNotEmpty() && disks.all { it.quiet!=null }
        stationarySince=if (quiet && !d.ui.placing) stationarySince ?: t else null
        if (stroke!=null) {
            val s=requireNotNull(stroke)
            s.quiet=if (quiet) s.quiet ?: t else null
            if (d.ui.placing) end(t,null,"PLACEMENT")
            else if (t-(s.quiet ?: t)>=400_000) end(t,d,"OPTICAL_STOP")
            else if (t-s.start>60_000_000) end(t,null,"TIMEOUT")
        } else if (d.ui.placing || !quiet) arm=null
        else if (cue!=null && t-(stationarySince ?: t)>=100_000 &&
            (d.ui.cueAngle!=null || d.ui.aimAngle!=null) &&
            (d.ui.power!=null || d.ui.pull!=null || arm==null || t-requireNotNull(arm).t>350_000)) arm=Arm(t,d)
        last=disks
    }

    private fun checkPockets(t:Long,d:Detection,matched:Set<Long>) {
        for (a in last) {
            val number=a.b.number ?: continue
            val v=a.v ?: continue
            if (a.id in matched || !a.moving || a.b.confidence<.74) continue
            val hole=d.pockets.minByOrNull { (it-a.b.center).length() } ?: continue
            val delta=hole-a.b.center
            if (delta.length()<3.5*a.b.radius && (delta dot v)>0) disappearing[number]=a to hole
        }
        val iter=disappearing.iterator()
        while (iter.hasNext()) {
            val (n,pair)=iter.next()
            val (disk,hole)=pair
            if (d.balls.any { it.number==n || (it.center-hole).length()<3*disk.b.radius }) iter.remove()
            else if (t-disk.t>=400_000) {
                out.line(Stream.RAW,json("kind" to "pocket_candidate","source" to "INFERRED","t_us" to t,
                    "last_seen_us" to disk.t,"number" to n,"track" to disk.id,"hole" to hole.point(),
                    "limitation" to "disappearance near mouth, occlusion possible"))
                iter.remove()
            }
        }
    }

    private fun contacts(now:List<Disk>,previous:Map<Long,Disk>,d:Detection,noise:Double) {
        val active=mutableSetOf<Pair<Long,Long>>()
        val nearby=now.associate { a ->
            val p=previous[a.id]?.b ?: a.b
            a.id to now.filter { b ->
                val q=previous[b.id]?.b ?: b.b
                a.id!=b.id && (p.center-q.center).length()<=p.radius+q.radius+2*noise
            }
        }
        for (a in now) {
            val old=previous[a.id] ?: continue
            val incoming=old.v ?: continue
            val outgoing=a.v ?: continue
            val p=old.b.center
            val radius=old.b.radius
            val threshold=max(.035,noise/max(a.dt,old.dt))
            val neighbors=nearby.getValue(a.id)
            fun common(kind:String,point:V)=json("kind" to kind,"source" to "INFERRED",
                "t_us" to old.t,"after_us" to a.t,"track" to a.id,"number" to a.b.number,
                "shot" to stroke?.index,"contact" to point.point(),"in" to incoming.point(),"out" to outgoing.point(),
                "before_deg" to incoming.direction(),"after_deg" to outgoing.direction())
            for (b in neighbors) {
                if (b.id<=a.id) continue
                val other=previous[b.id] ?: continue
                val v=other.v ?: continue
                val w=b.v ?: continue
                val axis=(other.b.center-p).unit()
                val approach=(incoming-v) dot axis
                val separation=(w-outgoing) dot axis
                if (approach<=threshold || separation<=threshold) continue
                val key=a.id to b.id
                active+=key
                if (key in priorContacts) continue
                val quality=minOf(a.b.confidence,b.b.confidence,old.b.confidence,other.b.confidence)
                val cleanTiming=abs(a.dt-old.dt)<=old.dt*.25
                val isolated=neighbors.size==1 && nearby.getValue(b.id).size==1 &&
                    listOf(p,other.b.center).all { minOf(it.x,it.y,2-it.x,1-it.y)>radius+2*noise }
                val ratio=separation/approach
                val cut=Math.toDegrees(acos((approach/(incoming-v).length()).coerceIn(0.0,1.0)))
                val before=(incoming dot incoming)+(v dot v)
                val loss=1-((outgoing dot outgoing)+(w dot w))/before
                val eligible=isolated && cleanTiming && quality>=.74 && approach>2*threshold
                if (eligible) parameters.ball.add(ratio,quality,old.t)
                hits++
                stroke?.let { it.hits++; if (it.cut==null) it.cut=cut }
                out.line(Stream.HIT,common("ball",p+axis*radius).put("other_track",b.id)
                    .put("other_in",v.point()).put("other_out",w.point()).put("cut_deg",cut)
                    .put("equal_mass_translational_loss_fraction",loss).put("normal_ratio",ratio)
                    .put("eligible",eligible).put("confidence",quality))
            }
            val edges=listOf(p.x,p.y,2-p.x,1-p.y)
            val edge=edges.indices.minBy { edges[it] }
            if (edges[edge]>radius+2*noise) continue
            val axis=normals[edge]
            val approach=-(incoming dot axis)
            val separation=outgoing dot axis
            if (approach<=threshold || separation<=threshold) continue
            val key=a.id to -(edge+1L)
            active+=key
            if (key in priorContacts) continue
            val quality=min(a.b.confidence,old.b.confidence)
            val ratio=separation/approach
            val eligible=neighbors.isEmpty() && abs(a.dt-old.dt)<=old.dt*.25 && quality>=.74 && approach>2*threshold &&
                d.pockets.size==6 && d.pockets.all { (it-p).length()>radius*4 }
            if (eligible) parameters.cushion.add(ratio,quality,old.t)
            banks++
            stroke?.let { it.rails++ }
            out.line(Stream.BANK,common("cushion",p-axis*edges[edge]).put("edge",edge)
                .put("incidence_deg",Math.toDegrees(atan2(abs(incoming dot axis.normal()),approach)))
                .put("reflection_deg",Math.toDegrees(atan2(abs(outgoing dot axis.normal()),separation)))
                .put("translational_loss_fraction",1-(outgoing dot outgoing)/(incoming dot incoming))
                .put("normal_ratio",ratio).put("eligible",eligible).put("confidence",quality))
        }
        priorContacts=active
    }
    private val normals=listOf(V(1.0,0.0),V(0.0,1.0),V(-1.0,0.0),V(0.0,-1.0))
}
