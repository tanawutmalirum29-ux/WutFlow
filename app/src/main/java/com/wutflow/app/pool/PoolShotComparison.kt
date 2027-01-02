package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Worker-side read-only contract for Phase 02/04. Does not change the active profile,
 * training data, or the live predictor, and does not invoke Android input. */
internal object PoolShotComparison {
    private const val MAX_RECORD_BYTES=220_000
    private data class Observed(val samples:List<Sample>,val stops:Map<Int,V>,val pots:Set<Int>,
                                val contacts:List<List<Int>>,val impactPoint:V?,val reason:List<String>,
                                val stopMs:Int?,val measuredPower:Double?,val commandedPower:Double?)
    private fun JSONArray.rows()=(0 until length()).map { getJSONArray(it) }
    private fun xy(a:JSONArray,i:Int)=V(2*a.getDouble(i),a.getDouble(i+1)).also {
        require(it.x in -.1..2.1 && it.y in -.1..1.1)
    }
    private fun angleGap(a:Double,b:Double)=abs(((a-b)%360+540)%360-180)
    private fun eventKey(e:Event)=if(e.kind==Impact.BALL)
        listOf(e.kind.ordinal,minOf(e.id,e.other),maxOf(e.id,e.other))
        else listOf(e.kind.ordinal,e.id,e.other)
    private fun readObserved(r:JSONObject,i:PoolShotReplayInput,privatePrior:Boolean=false):Observed {
        val reasons=linkedSetOf<String>()
        if (r.optString("failed_cases")!="none") reasons+="TRACKING_UNCERTAIN"
        if (r.optString("stop_basis")!="LEFT_CONTROL") reasons+="NO_LEFT_CONTROL_STOP"
        if(privatePrior)reasons+="MODEL_PRIOR_UNMEASURED"
        else if ((r.optJSONObject("forecast")?.optInt("lead_ms") ?: 0) !in 1..350) reasons+="NO_FRESH_FORECAST"
        if (i.labelledIds.size!=i.balls.size) reasons+="UNMATCHED_BALL_IDENTITIES"
        if (i.spinSource=="assumed_center") reasons+="SPIN_UNVERIFIED"
        val ids=i.labelledIds
        val samples=mutableListOf<Sample>()
        val raw=r.optJSONArray("trajectories") ?: JSONArray()
        require(raw.length()<=2000)
        for (row in raw.rows()) {
            val time=row.getInt(0); val id=row.getInt(1)
            val p=xy(row,2); val v=V(row.getDouble(4),row.getDouble(5))
            if (time !in 0..26_000 || id !in ids || !v.length().isFinite() || v.length()>10.0) {
                reasons+="INVALID_SAMPLE";continue
            }
            samples+=Sample(time,id,p,v)
        }
        val byBall=samples.groupBy { it.id }
        if(ids.any { id-> val s=byBall[id].orEmpty()
                s.size<3 || s.first().ms!=0 ||
                    s.zipWithNext().any { (a,b)->b.ms-a.ms !in 1..PoolPhysics.ROLL_GAP_MS } ||
                    (s.first().p-i.balls.first { it.id==id }.p).length()>.012 })
            reasons+="MISSING_FRAMES"
        val stop=r.optJSONObject("actual_results")
        val stops=linkedMapOf<Int,V>()
        val pots=r.optJSONArray("potted")?.let { a->(0 until a.length()).map { a.getInt(it) }.toSet() }.orEmpty()
        if (pots.any { it !in ids }) reasons+="UNMATCHED_POT"
        if (stop==null) reasons+="NO_OBSERVED_STOP"
        else {
            val resolution=r.optJSONArray("resolution")
            val box=stop.optJSONArray("table")
            val initialBox=r.optJSONObject("observations")?.optJSONArray("table")
            if (resolution==null || box==null || initialBox==null || (0..3).any {
                    abs(box.getDouble(it)-initialBox.getDouble(it))*resolution.getInt(it%2)>3.0
                }) reasons+="TABLE_CHANGED"
            for (row in stop.getJSONArray("balls").rows()) {
                val id=row.getInt(0)
                if(id !in ids || row.getDouble(4)<.74 || id in stops) reasons+="UNMATCHED_STOP"
                else stops[id]=xy(row,1)
            }
            if ((stops.keys+pots)!=ids || stops.keys.any { it in pots }) reasons+="UNMATCHED_STOP"
        }
        val endMs=samples.maxOfOrNull { it.ms }
        if (endMs==null || stops.any { (id,p)->
                val last=byBall[id]?.lastOrNull()
                last==null || endMs-last.ms>PoolPhysics.ROLL_GAP_MS || (last.p-p).length()>.012
            }) reasons+="MISSING_STOP_SAMPLES"
        val contacts=r.optJSONArray("observed_contacts")?.rows().orEmpty().sortedBy { it.getInt(0) }.mapNotNull { e->
            val k=e.getInt(1); val a=e.getInt(2); val b=e.getInt(3)
            if(a !in ids || k !in 0..1 || (k==0 && b !in ids) || (k==1 && b !in 0..3)) {
                reasons+="INVALID_CONTACT";null
            } else if(k==0) listOf(k,minOf(a,b),maxOf(a,b)) else listOf(k,a,b)
        }
        val power=r.optJSONObject("power_action")
        val command=power?.optDouble("target_pct")?.takeIf { it in 0.0..100.0 }?.div(100)
        val measured=power?.takeIf { it.optString("status")=="MEASURED" }
            ?.optDouble("measured_pct")?.takeIf { it in 0.0..100.0 }?.div(100)
        return Observed(samples,stops,pots,contacts,r.optJSONObject("impact")?.optJSONArray("point")?.let{xy(it,0)},
            reasons.toList(),endMs,measured ?: i.observedPower,command)
    }

    /** Legacy reports, non-matching IDs and synthetic source records are never
     * promoted to measured data. Output is a versioned JSON value, no media or filesystem paths. */
    fun compare(record:JSONObject,snapshot:JSONObject?,a:PoolPhysicsProfile?=null,b:PoolPhysicsProfile?=null,allowEndpointOnly:Boolean=false):JSONObject {
        val out=JSONObject().put("schema",1).put("game_id","pool").put("shot_id",record.optString("id"))
            .put("source",record.optString("source"))
        if(record.optString("source")!="observation") return out.put("status","UNSUPPORTED_SOURCE")
        if(snapshot==null) return out.put("status","MISSING_PRE_SHOT_SNAPSHOT")
        if(record.toString().encodeToByteArray().size>MAX_RECORD_BYTES) return out.put("status","RECORD_TOO_LARGE")
        return try {
            val (metadata,input)=PoolShotReplayInput.read(snapshot)
            val observedFrame=record.optJSONObject("observations")
            val before=observedFrame?.optJSONArray("balls")
            // Join by positions and radii as well as identity, not a convenient timestamp.
            val matched=metadata.getString("shot_id")==record.getString("id") && before!=null && before.length()==input.readings.count { !it.remembered } &&
                input.readings.filterNot { it.remembered }.all { reading ->
                    before.rows().count { row ->
                        row.getInt(0)==(reading.number ?: -1) &&
                            (xy(row,1)-reading.center).length()<.00004 &&
                            abs(row.getDouble(3)-reading.radius)<.00002
                    }==1
                } && observedFrame.optDouble("pull").let { abs(it-input.rawPull)<.00002 }
            if (!matched) return out.put("status","UNMATCHED_SNAPSHOT")
            fun compatible(p:PoolPhysicsProfile?)=p==null ||
                (p.appCode==metadata.getInt("app_code") || allowEndpointOnly&&p.appCode>=metadata.getInt("app_code")) && p.dynamics==metadata.getString("dynamics") &&
                p.model.version==input.model.version && p.model.practice==input.model.practice &&
                (allowEndpointOnly || p.origin!=PhysicsOrigin.EXPERIMENT || p.baseDigest==metadata.optString("profile_digest") ||
                    p.baseDigest==PoolPhysicsProfile.active(p.appCode,input.model,input.model).digest ||
                    p.baseDigest==PoolPhysicsProfile.active(p.appCode,input.model.copy(version="replay-origin"),input.model).digest)
            if(!compatible(a)||!compatible(b)) return out.put("status","INCOMPATIBLE_PROFILE")
            val baseline=input.predict()
            val av=if(a==null) baseline else input.predict(a.model)
            val bv=if(b==null) baseline else input.predict(b.model)
            val privatePrior=allowEndpointOnly && input.historicalLaunch==null && metadata.optLong("lead_ms") in 1..350 && metadata.optString("launch_source")=="model_prior"
            val obs=readObserved(record,input,privatePrior)
            val gaps=snapshot.optJSONArray("observation_gaps") ?: JSONArray()
            require(gaps.length()<=64)
            val gapTimes=gaps.rows().map { it.getLong(0) }
            val reasons=obs.reason+if(gapTimes.isNotEmpty()) listOf("RECORDED_CAPTURE_GAPS") else emptyList()
            val eligible=reasons.isEmpty()
            // Local formula experiments may score confirmed actual endpoints independently
            // from a discontinuous trajectory. The normal bridge contract is unchanged.
            val firstMotion=obs.samples.filter{it.id==0}.zipWithNext().firstOrNull{(a,b)->
                b.ms in 1..350 && b.ms-a.ms in 1..PoolPhysics.ROLL_GAP_MS && (b.p-a.p).length()>.012
            }
            // No spin measurement means no claim that spin was zero. For a sole
            // cue ball whose initial observed motion agrees with the recorded aim,
            // allow a provisional endpoint comparison of the assumed-center model.
            val centerCompatible=input.balls.size==1 && input.shot.spin==V.ZERO && input.spinSource=="assumed_center" &&
                firstMotion?.let{(a,b)->angleGap((b.p-a.p).degrees(),input.shot.angle)<=8.0}==true
            val allowed=setOf("MISSING_FRAMES","MISSING_STOP_SAMPLES","RECORDED_CAPTURE_GAPS","MODEL_PRIOR_UNMEASURED")+
                if(centerCompatible)setOf("SPIN_UNVERIFIED") else emptySet()
            val endpointOnly=allowEndpointOnly && !eligible && obs.measuredPower!=null &&
                obs.stops.isNotEmpty() && reasons.all{it in allowed}
            out.put("status",when { !eligible&&!endpointOnly -> "PREDICTION_ONLY"; !av.stopped || !bv.stopped -> "PREDICTION_INCOMPLETE";
                endpointOnly -> "MEASURED_ENDPOINT_COMPARISON";else -> "MEASURED_COMPARISON" })
                .put("reasons",JSONArray(reasons))
                .put("input_sha256",snapshot.getString("sha256")).put("frame_id",metadata.getString("frame_id"))
                .put("snapshot",metadata)
                .put("table_height_px",input.table.h).put("table_width_px",input.table.w)
                .put("profile_revision_before",metadata.opt("profile_revision"))
                .put("profile_digest_before",metadata.opt("profile_digest"))
                .put("contact_group",if(obs.contacts.any{it[0]==0}) "collision" else "no_collision_observed")
                .put("rail_group",if(obs.contacts.any{it[0]==1}) "bank" else "no_bank_observed").put("power_group",(input.shot.power*4).toInt().coerceIn(0,3))
                .put("angle_group",floor(((input.shot.angle%360+360)%360)/45).toInt())
                .put("commanded_power",obs.commandedPower).put("measured_power",obs.measuredPower)
                .put("observed",JSONObject().put("path",JSONArray(obs.samples.map { it.json() }))
                    .put("gaps",gaps)
                    .put("segments",JSONArray(obs.samples.groupBy { it.id }.flatMap { (id,rows)->
                        val segments=mutableListOf<MutableList<Sample>>()
                        rows.forEach { sample->
                            if(segments.lastOrNull()?.lastOrNull()?.let { sample.ms-it.ms in 1..PoolPhysics.ROLL_GAP_MS && gapTimes.none { gap->gap in it.ms.toLong()..sample.ms.toLong() } }!=true)
                                segments.add(mutableListOf())
                            segments.last().add(sample)
                        }
                        segments.map { segment->JSONObject().put("ball",id).put("samples",JSONArray(segment.map { it.json() })) }
                    }))
                    .put("stops",JSONArray(obs.stops.map { (id,p)->JSONArray(listOf(id,p.x/2,p.y)) }))
                    .put("potted",JSONArray(obs.pots.sorted())).put("contact_candidates",JSONArray(obs.contacts.map { JSONArray(it) }))
                    .put("stop_confirmation_ms",obs.stopMs))
                .put("original_recorded",record.optJSONObject("forecast")).put("original",baseline.json()).put("a",variant(av,a,input,obs,eligible,endpointOnly))
                .put("b",variant(bv,b,input,obs,eligible,endpointOnly))
        } catch (_:org.json.JSONException) { out.put("status","MALFORMED_EVIDENCE") }
          catch (_:IllegalArgumentException) { out.put("status","MALFORMED_EVIDENCE") }
    }

    private fun variant(t:Trace,p:PoolPhysicsProfile?,input:PoolShotReplayInput,obs:Observed,eligible:Boolean,endpointOnly:Boolean=false):JSONObject {
        val result=JSONObject().put("trace",t.json()).put("profile_digest",p?.digest)
            .put("revision",p?.revision).put("model",PoolShotReplayInput.modelJson(p?.model ?: input.model))
        if ((!eligible&&!endpointOnly) || !t.stopped) return result.put("metrics_status",if(!eligible&&!endpointOnly) "NO_COMPARABLE_OBSERVATION" else "PREDICTION_NOT_STOPPED")
        val stops=t.end.filter { it.id !in t.potted && it.id in obs.stops }.map { b->
            val e=b.p-obs.stops.getValue(b.id)
            val px=hypot(e.x*input.table.w/2,e.y*input.table.h)
            JSONObject().put("ball",b.id).put("error_h",e.length()).put("error_px",px)
                .put("actual_px",JSONArray(listOf(obs.stops.getValue(b.id).x*input.table.w/2,obs.stops.getValue(b.id).y*input.table.h)))
                .put("predicted_px",JSONArray(listOf(b.p.x*input.table.w/2,b.p.y*input.table.h)))
                .put("dx_px",e.x*input.table.w/2).put("dy_px",e.y*input.table.h)
        }
        if(endpointOnly)return result.put("metrics_status","ENDPOINT_ONLY")
            .put("metrics",JSONObject().put("stops",JSONArray(stops))
                .put("pot_mismatch",JSONArray(((t.potted-obs.pots)+(obs.pots-t.potted)).sorted())))
        val first=t.events.firstOrNull { it.kind==Impact.BALL && (it.id==0 || it.other==0) }
        val predicted=t.events.filter { it.kind!=Impact.POCKET }.map(::eventKey)
        var cursor=0
        val matched=obs.contacts.count { key->
            val at=(cursor until predicted.size).firstOrNull { predicted[it]==key }
            if(at==null) false else { cursor=at+1;true }
        }
        // Match measured displacement windows, not post-shot velocity as a launch input.
        val cue=obs.samples.filter { it.id==0 }
        val window=cue.zipWithNext().firstOrNull { (x,y)->x.ms>0 && y.ms-x.ms in 10..240 &&
            y.ms<=350 && (y.p-x.p).length()>.01 && (first==null || y.ms<first.ms) }
        val trace=t.path.filter { it.id==0 }
        fun at(ms:Int):V? {
            val pair=trace.zipWithNext().firstOrNull { (x,y)->ms in x.ms..y.ms && y.ms>x.ms } ?: return null
            return pair.first.p+(pair.second.p-pair.first.p)*((ms-pair.first.ms).toDouble()/(pair.second.ms-pair.first.ms))
        }
        val speed=window?.let { (x,y)->
            val before=at(x.ms);val after=at(y.ms)
            if(before==null || after==null || t.events.any { it.id==0 && it.ms<=y.ms || it.kind==Impact.BALL && it.other==0 && it.ms<=y.ms }) null
            else {
                val measured=(y.p-x.p);val prediction=after-before
                JSONObject().put("speed_error_h_s",abs(measured.length()-prediction.length())*1000/(y.ms-x.ms))
                    .put("angle_error_deg",angleGap(measured.degrees(),prediction.degrees()))
                    .put("basis","first_clear_interval_approx_release_clock")
            }
        }
        val pocketCandidates=obs.pots.mapNotNull { id->
            val last=obs.samples.lastOrNull { it.id==id } ?: return@mapNotNull null
            val radius=input.balls.first { it.id==id }.radius
            val pocket=input.holes.indices.filter { (input.holes[it]-last.p).length()<=2.6*radius }.singleOrNull()
                ?: return@mapNotNull null
            val predictedPocket=t.events.firstOrNull { it.kind==Impact.POCKET && it.id==id }?.other
            JSONObject().put("ball",id).put("observed_near_slot",pocket).put("predicted_slot",predictedPocket)
                .put("match",predictedPocket==pocket).put("basis","last_visible_near_unique_mouth")
        }
        return result.put("metrics_status","COMPARABLE")
            .put("metrics",JSONObject().put("stops",JSONArray(stops))
                .put("pot_mismatch",JSONArray(((t.potted-obs.pots)+(obs.pots-t.potted)).sorted()))
                .put("pocket_candidates",JSONArray(pocketCandidates))
                .put("predicted_collision_rail_count",predicted.size)
                .put("observed_candidate_count",obs.contacts.size).put("ordered_candidate_matches",matched)
                .put("first_contact_error_h",if(first!=null && obs.impactPoint!=null &&
                    obs.contacts.firstOrNull { it[0]==0 }==eventKey(first)) (first.contact-obs.impactPoint).length() else null)
                .put("interval",speed)
                .put("stop_confirmation_delta_ms",obs.stopMs?.let { t.duration-it })
                .put("time_basis","last_observed_sample_at_confirmed_left_control; includes observation delay"))
    }

    /** Session partition is explicit; duplicate shot IDs and cross-split sessions are rejected.
     * Paired per-shot mean endpoint error prevents one crowded table dominating the summary. */
    data class Case(val session:String,val partition:String,val comparison:JSONObject)
    fun summarize(cases:List<Case>):JSONObject {
        require(cases.all { it.session.isNotBlank() && it.partition in setOf("train","validation","holdout") })
        require(cases.groupBy { it.session }.values.all { rows->rows.map { it.partition }.distinct().size==1 })
        require(cases.map { it.comparison.getString("shot_id") }.distinct().size==cases.size)
        fun stats(values:List<Double>,unit:String="h"):JSONObject {
            val v=values.sorted()
            return JSONObject().put("n",v.size).apply {
                if(v.isNotEmpty()) put("mae_$unit",v.average()).put("median_$unit",(v[(v.size-1)/2]+v[v.size/2])/2)
                    .put("p95_$unit",v[(ceil(v.size*.95).toInt()-1).coerceAtLeast(0)])
            }
        }
        val groups=cases.groupBy {
            "${it.partition}/power${it.comparison.optInt("power_group",-1)}/angle${it.comparison.optInt("angle_group",-1)}/${it.comparison.optString("contact_group","unknown")}/${it.comparison.optString("rail_group","unknown")}"
        }
        return JSONObject().put("schema",1).put("groups",JSONObject().also { o->
            for((key,group) in groups) {
                fun paired(unit:String,ballClass:String):List<Pair<Double,Double>> = group.mapNotNull { c->
                    fun stops(side:String)=c.comparison.optJSONObject(side)?.optJSONObject("metrics")?.optJSONArray("stops")
                        ?.rowsObjects()?.filter { ballClass=="all" || (it.getInt("ball")==0)==(ballClass=="cue") }
                        ?.associate { it.getInt("ball") to it.getDouble("error_$unit") }.orEmpty()
                    val a=stops("a");val b=stops("b");val ids=a.keys.intersect(b.keys)
                    if(ids.isEmpty()) null else ids.map { a.getValue(it) }.average() to ids.map { b.getValue(it) }.average()
                }
                val all=paired("h","all")
                val result=JSONObject().put("total",group.size).put("paired",all.size)
                    .put("unscored",group.size-all.size).put("a",stats(all.map { it.first }))
                    .put("b",stats(all.map { it.second }))
                for(kind in listOf("all","cue","object")) for(unit in listOf("h","px")) {
                    val rows=paired(unit,kind)
                    result.put("${kind}_$unit",JSONObject().put("a",stats(rows.map { it.first },unit))
                        .put("b",stats(rows.map { it.second },unit)))
                }
                o.put(key,result)
            }
        })
    }
    private fun JSONArray.rowsObjects()=(0 until length()).map { getJSONObject(it) }
}
