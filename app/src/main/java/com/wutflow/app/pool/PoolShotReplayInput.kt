package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

/** Frozen input to the existing stationary WP forecast. Coordinates use H on BOTH axes.
 * The only speed input is the earlier pull-history selection, not this shot's measured motion. */
internal class PoolShotReplayInput(
    val table:Bounds, val readings:List<Reading>, val balls:List<Ball>, val holes:List<V>,
    val shot:Shot, val rawPull:Double, val observedPower:Double?, val historicalLaunch:MeasuredLaunch?,
    val contact:FirstWhiteContact?, val spinSource:String, val recoveredPocket:Boolean,
    val model:Model,val soloFormula:Boolean=false
) {
    init {
        require(table.w>0 && table.h>0 && readings.size==balls.size && balls.size in 1..16)
        require(balls.map { it.id }.distinct().size==balls.size && balls.any { it.id==0 })
        require(PoolMouths.read(holes)!=null && rawPull in .035..1.0)
        require(shot.angle.isFinite() && shot.power in 0.0..1.0 && shot.spin.length()<=1.00001)
        require(observedPower==null || observedPower in 0.0..1.0)
        require(spinSource in setOf("observed","selected","assumed_center"))
        require(balls.zip(readings).all { (b,r) ->
            b.id in 0..15 && b.p==r.center && b.radius==r.radius && r.confidence in 0.0..1.0 &&
                b.p.x in 0.0..2.0 && b.p.y in 0.0..1.0 && b.radius in .014.. .04
        })
        require(contact==null || contact.target!=0 && balls.any { it.id==contact.target })
    }
    val labelledIds get()=balls.zip(readings).filter { (b,r) ->
        r.number==b.id && r.confidence>=.74 && !r.remembered
    }.map { it.first.id }.toSet()

    /** Same conditional launch/roll policy as PoolForecast.make before Phase 03. */
    fun effectiveLaunch(variant:Model):MeasuredLaunch? {
        val measured=historicalLaunch ?: return null
        val drag=measured.drag
        val rollDrag=variant.dynamics[PoolParameter.ROLL_DRAG]
        val lateRoll=shot.power in .09.. .26 && measured.speed<=.8 &&
            drag!=null && drag/rollDrag in .75..1.30
        val earlySlide=shot.power>=.30 && measured.speed>=1.0 &&
            drag!=null && drag>=3*rollDrag
        return if (PoolMouths.read(holes)?.recessed==true && shot.spin==V.ZERO && (lateRoll || earlySlide))
            measured.copy(drag=null) else measured
    }

    fun predict(variant:Model=model):Trace {
        require(variant.version==model.version && variant.practice==model.practice) { "Incompatible replay model" }
        if(soloFormula)return requireNotNull(PoolSoloFormula.playOrNull(balls,shot,variant,holes)) { "Unsupported solo formula replay" }
        val prior=if(historicalLaunch==null && PoolMouths.read(holes)?.recessed==true &&
            variant.practice==null && shot.spin==V.ZERO && shot.power in .10..1.0)
            PoolReleaseCurve.nominal(shot.power,variant.dynamics) else null
        return PoolPhysics.play(balls,shot,variant,holes=holes,launch=effectiveLaunch(variant),white=contact,releaseSpeed=prior)
    }

    fun freeze(appCode:Int,appVersion:String,frameMs:Long,shotId:String,profile:PoolPhysicsProfile?=null,leadMs:Long?=null):JSONObject {
        require(appCode>0 && appVersion.isNotBlank() && frameMs>=0 && shotId.length in 1..128)
        require(profile==null || profile.appCode==appCode && profile.model==model)
        require(leadMs==null || leadMs in 1..350)
        val body=JSONObject().put("schema",1).put("predictor","wp-stationary-forecast-v1")
            .put("dynamics",if(soloFormula)PoolSoloFormula.ID else "wp-play-v1").put("app_code",appCode).put("app_version",appVersion)
            .put("frame_ms",frameMs).put("frame_id","elapsed:$frameMs").put("shot_id",shotId).put("lead_ms",leadMs)
            .put("profile_digest",profile?.digest).put("profile_revision",profile?.revision)
            .put("profile_origin",profile?.origin?.name ?: "unversioned_live_model")
            .put("units","H").put("table_px",JSONArray(listOf(table.l,table.t,table.r,table.b)))
            .put("balls",JSONArray(balls.zip(readings).map { (b,r) ->
                JSONArray(listOf(b.id,r.number ?: -1,b.p.x,b.p.y,b.radius,r.confidence,r.remembered))
            })).put("holes",JSONArray(holes.map { exact(it) }))
            .put("shot",JSONArray(listOf(shot.angle,shot.power,shot.spin.x,shot.spin.y)))
            .put("raw_pull",rawPull).put("observed_power",observedPower).put("spin_source",spinSource)
            .put("launch",historicalLaunch?.let{JSONObject().put("speed_h_s",it.speed)
                .put("samples",it.samples).put("drag_h_s2",it.drag)})
            .put("launch_source",if(historicalLaunch==null)"model_prior" else "prior_pull_history").put("expert_used",false)
            .put("recovered_pocket",recoveredPocket)
            .put("contact",contact?.let { JSONObject().put("target",it.target).put("ghost",exact(it.ghost))
                .put("cue_exit",it.cueExit?.let(::exact)).put("object_exit",it.objectExit?.let(::exact)) })
            .put("model",modelJson(model))
            .put("model_input_digest",PoolPhysicsProfile.active(appCode,model,model).digest)
        // Digest of exact stored payload (not an authenticity signature); keep the
        // payload string so a different JSON object's key ordering cannot alter it.
        val payload=body.toString()
        return JSONObject().put("payload",payload).put("sha256",PoolRelease.digest(payload.encodeToByteArray()))
    }

    companion object {
        private fun exact(v:V)=JSONArray(listOf(v.x,v.y))
        private fun vec(a:JSONArray)=V(a.getDouble(0),a.getDouble(1)).also {
            require(it.x.isFinite() && it.y.isFinite())
        }
        fun modelJson(model:Model)=JSONObject().put("version",model.version)
            .put("values",JSONObject().also { o->PoolParameter.entries.forEach { o.put(it.id,it.value(model)) } })
            .put("practice",model.practice?.json()).put("formula_version",model.formulaVersion)
        private fun readModel(o:JSONObject):Model {
            val v=o.getJSONObject("values")
            val params=if(v.length()==31)PoolParameter.entries.take(31) else PoolParameter.entries
            require(v.keys().asSequence().toSet()==params.map{it.id}.toSet())
            val coefficients=Coefficients(v.getDouble("speed"),v.getDouble("drag"),v.getDouble("cushion"),
                v.getDouble("restitution"),v.getDouble("spin"))
            val practice=o.optJSONArray("practice")?.let {
                PracticeTune(it.getDouble(0),it.getDouble(1),it.getDouble(2),it.getDouble(3))
            }
            var model=Model(o.getString("version"),coefficients,practice,formulaVersion=o.optString("formula_version").takeIf{it.isNotEmpty()})
            for (p in params) {
                val value=v.getDouble(p.id)
                require(value.isFinite())
                if (!p.coefficient && p.editable) {
                    if (value!=p.baseline) model=p.edit(model,value)
                } else require(value==p.value(model)) { "Unsupported physics revision: ${p.id}" }
                require(value==p.value(model))
            }
            return model
        }
        fun read(envelope:JSONObject):Pair<JSONObject,PoolShotReplayInput> {
            val payload=envelope.getString("payload")
            require(payload.length<=32768 && envelope.getString("sha256")==PoolRelease.digest(payload.encodeToByteArray()))
            val o=JSONObject(payload)
            require(o.getInt("schema")==1 && o.getString("predictor")=="wp-stationary-forecast-v1" &&
                o.getString("dynamics") in setOf("wp-play-v1",PoolSoloFormula.ID) && o.getString("units")=="H" &&
                !o.getBoolean("expert_used") && o.getString("launch_source") in setOf("prior_pull_history","model_prior"))
            require(o.getInt("app_code")>0 && o.getLong("frame_ms")>=0)
            val t=o.getJSONArray("table_px")
            val rows=o.getJSONArray("balls")
            require(rows.length() in 1..16)
            val balls=(0 until rows.length()).map { i->rows.getJSONArray(i).let {
                Ball(it.getInt(0),V(it.getDouble(2),it.getDouble(3)),it.getDouble(4))
            } }
            val readings=balls.mapIndexed { i,b->rows.getJSONArray(i).let {
                Reading(it.getInt(1).takeIf { id->id in 0..15 },b.p,b.radius,it.getDouble(5),remembered=it.getBoolean(6))
            } }
            val h=o.getJSONArray("holes")
            require(h.length()==6)
            val holes=(0 until h.length()).map { vec(h.getJSONArray(it)) }
            val s=o.getJSONArray("shot")
            val l=o.optJSONObject("launch")
            require((l!=null)==(o.getString("launch_source")=="prior_pull_history"))
            val c=o.optJSONObject("contact")?.let {
                FirstWhiteContact(it.getInt("target"),vec(it.getJSONArray("ghost")),
                    it.optJSONArray("cue_exit")?.let(::vec),it.optJSONArray("object_exit")?.let(::vec))
            }
            val input=PoolShotReplayInput(Bounds(t.getInt(0),t.getInt(1),t.getInt(2),t.getInt(3)),
                readings,balls,holes,Shot(s.getDouble(0),s.getDouble(1),V(s.getDouble(2),s.getDouble(3))),
                o.getDouble("raw_pull"),o.optDouble("observed_power").takeIf { it.isFinite() },
                l?.let{MeasuredLaunch(it.getDouble("speed_h_s"),it.getInt("samples"),it.optDouble("drag_h_s2").takeIf { v->v.isFinite() })},
                c,o.getString("spin_source"),o.getBoolean("recovered_pocket"),readModel(o.getJSONObject("model")),o.getString("dynamics")==PoolSoloFormula.ID)
            val profile=PoolPhysicsProfile.active(o.getInt("app_code"),input.model,input.model)
            val old=o.getJSONObject("model").getJSONObject("values").length()==31
            require(o.getString("model_input_digest")== (if(old)profile.legacyDigest else profile.digest))
            return o to input
        }
    }
}
