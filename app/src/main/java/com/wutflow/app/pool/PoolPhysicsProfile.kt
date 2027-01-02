package com.wutflow.app.pool

import org.json.JSONObject

internal enum class PhysicsOrigin { ORIGINAL, ACTIVE_OFFICIAL, ACTIVE_LOCAL, EXPERIMENT }

/** Versioned WP-only view. No change to Model.json(), the signed release
 * format or the active learner. Keep every inherited Double bit intact. */
internal class PoolPhysicsProfile private constructor(
    val appCode:Int,
    val model:Model,
    val origin:PhysicsOrigin,
    val revision:Long=0,
    val baseDigest:String?=null
) {
    val schema=1
    val dynamics="wp-play-v1"
    val units=PoolParameter.units
    fun value(id:String)=PoolParameter.lookup(id).value(model)

    // Canonical order independent of JSONObject iteration, locale and decimal rendering.
    // Include practice extensions that Model.json() intentionally omits.
    val digest=digestFor(PoolParameter.entries)
    internal val legacyDigest get()=digestFor(PoolParameter.entries.take(31))
    private fun digestFor(parameters:List<PoolParameter>)=PoolRelease.digest(buildString {
        val units=parameters.joinToString(",") { "${it.id}=${it.unit}" }
        append("pool|$schema|$appCode|$dynamics|$units|${model.version}|$origin|$revision|$baseDigest")
        for (p in parameters) append("|${p.id}=${p.value(model).toBits()}")
        model.formulaVersion?.let{append("|formula=$it")}
        model.practice?.let { append("|${it.friction.toBits()}|${it.follow.toBits()}|${it.bend.toBits()}|${it.residual.toBits()}") }
    }.encodeToByteArray())

    fun experiment(changes:Map<String,Double>,next:Long):PoolPhysicsProfile {
        require(origin!=PhysicsOrigin.ORIGINAL && changes.isNotEmpty() && next>revision)
        var edited=model
        for ((id,v) in changes) edited=PoolParameter.lookup(id).edit(edited,v)
        return PoolPhysicsProfile(appCode,edited,PhysicsOrigin.EXPERIMENT,next,baseDigest ?: digest)
    }

    /** Persist only edits relative to this exact active model. An inherited
     * high-precision measurement must never be rounded on restart. */
    fun saveAgainst(active:PoolPhysicsProfile):JSONObject {
        require(origin==PhysicsOrigin.EXPERIMENT && baseDigest==active.digest)
        val edits=JSONObject()
        for (p in PoolParameter.writable) if (p.value(model).toBits()!=p.value(active.model).toBits())
            edits.put(p.id,p.value(model))
        return JSONObject().put("game","pool").put("schema",schema).put("appCode",appCode)
            .put("model",model.version).put("dynamics",dynamics).put("units",units)
            .put("origin",origin.name).put("revision",revision).put("base",baseDigest)
            .put("edits",edits).put("digest",digest)
    }

    fun restore(data:JSONObject):PoolPhysicsProfile {
        require(origin==PhysicsOrigin.ACTIVE_LOCAL || origin==PhysicsOrigin.ACTIVE_OFFICIAL)
        require(data.length()==11 && data.get("game")=="pool" && data.get("schema")==schema &&
            data.get("appCode")==appCode && data.get("model")==model.version &&
            data.get("dynamics")==dynamics && data.get("units")==units && data.get("base")==digest &&
            data.get("origin")==PhysicsOrigin.EXPERIMENT.name) { "Incompatible WP experiment" }
        val number=data.get("revision")
        require(number is Int || number is Long)
        val revision=(number as Number).toLong()
        require(revision>0)
        val edits=data.getJSONObject("edits")
        var edited=model
        for (id in edits.keys()) {
            val p=PoolParameter.lookup(id)
            val v=edits.get(id)
            require(v is Number)
            val x=v.toDouble()
            require(x.isFinite() && x==x.rounded() && x.toBits()!=p.value(model).toBits())
            edited=p.edit(edited,x)
        }
        val result=PoolPhysicsProfile(appCode,edited,PhysicsOrigin.EXPERIMENT,revision,digest)
        require(data.get("digest")==result.digest) { "Damaged WP experiment" }
        return result
    }

    /** Migrate a saved pre-179 Lab experiment only if its exact old base
     * and digest still verify. This remains an inactive trial. */
    fun restorePrevious(data:JSONObject):PoolPhysicsProfile {
        val oldCode=data.getInt("appCode")
        require(oldCode in 1..appCode)
        val old=PoolPhysicsProfile(oldCode,model,origin)
        if(oldCode==appCode && data.optString("units")==units)return restore(data)
        val legacyUnits=PoolParameter.entries.take(31).joinToString(",") { "${it.id}=${it.unit}" }
        require(data.length()==11 && data.getString("game")=="pool" && data.getInt("schema")==1 &&
            data.getString("model")==model.version && data.getString("dynamics")==dynamics &&
            data.getString("units")==legacyUnits && data.getString("origin")==PhysicsOrigin.EXPERIMENT.name &&
            data.getString("base")==old.legacyDigest)
        val revision=data.getLong("revision");require(revision>0)
        val changes=PoolFormulaChannel.values(data.getJSONObject("edits"))
        require(changes.keys.all{id->PoolParameter.lookup(id) in PoolParameter.entries.take(31)})
        val edited=PoolFormulaChannel.merge(model,changes)
        val prior=PoolPhysicsProfile(oldCode,edited,PhysicsOrigin.EXPERIMENT,revision,old.legacyDigest)
        require(data.getString("digest")==prior.legacyDigest)
        return PoolPhysicsProfile(appCode,edited,PhysicsOrigin.EXPERIMENT,revision,digest)
    }

    companion object {
        fun original(appCode:Int,original:Model)=PoolPhysicsProfile(appCode,original,PhysicsOrigin.ORIGINAL)
        fun active(appCode:Int,original:Model,current:Model)=PoolPhysicsProfile(appCode,current,
            if (current==original) PhysicsOrigin.ACTIVE_OFFICIAL else PhysicsOrigin.ACTIVE_LOCAL)
    }
}

/** One input set per solve, including multi-step optimizers. Measured data
 * is not a coefficient or a part of an exportable experiment. */
internal class PoolPhysicsSnapshot(
    val profile:PoolPhysicsProfile, val expert:PoolExpertModel, private val pullData:String
) {
    val model get()=profile.model
    fun pulls()=PullHistory(JSONObject(pullData))
    fun preview(d:Detection,percent:Int,previousPocket:V?=null,pixels:Pixels?=null)=
        PoolPreview(model).update(d,percent,previousPocket,pulls(),pixels)
    fun roll()=PoolRoll(model,expert)
    fun optimizer(d:Detection,settings:LabSettings,memory:PoolExperiment)=
        PoolShotOptimizer(d,settings,model,pulls(),expert,memory)
}

/** Private to one lab session. Startup never enables a saved experiment.
 * Read snapshot() once before dispatching work, never inside the integrator. */
internal class PoolLiveLab(
    appCode:Int, originalModel:Model, current:Model,
    private val expert:PoolExpertModel, pulls:PullHistory, savedData:JSONObject?
) {
    val original=PoolPhysicsProfile.original(appCode,originalModel)
    val active=PoolPhysicsProfile.active(appCode,originalModel,current)
    private val pullData=pulls.data.toString()
    val saved=savedData?.let {
        try { active.restore(it) }
        catch (_:org.json.JSONException) { null }
        catch (_:IllegalArgumentException) { null }
    }
    val rejectedSave=savedData!=null && saved==null
    private var lastRevision=saved?.revision ?: 0L
    private var commandToken=lastRevision
    @Volatile private var selected=active

    fun snapshot()=PoolPhysicsSnapshot(selected,expert,pullData)
    @Synchronized fun commandRevision()=commandToken

    @Synchronized fun edit(changes:Map<String,Double>):PoolPhysicsProfile {
        val next=selected.experiment(changes,Math.addExact(lastRevision,1L))
        commandToken=Math.addExact(commandToken,1L)
        lastRevision=next.revision
        selected=next
        return next
    }

    @Synchronized fun resume() { val next=requireNotNull(saved); commandToken=Math.addExact(commandToken,1L); selected=next }
    @Synchronized fun reset() { commandToken=Math.addExact(commandToken,1L); selected=active }
}
