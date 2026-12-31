package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Exists only between recorder start and close. Never reads an older run's
 * actions or copies a DB dump, prefs, filenames, account or upload credentials. */
internal class PracticeClip(private val sessionId:String,private val run:StudyRun,
                            private val start:Long,initial:PracticeLoop) {
    private val history=ArrayDeque<JSONObject>()
    private val examples=ArrayDeque<JSONObject>()
    private val versions=linkedMapOf<String,JSONObject>()
    private var transitions=0
    private var shots=0
    private var usable=0
    init {
        require(run.role==StudyRole.TRAIN)
        transition(initial,"START")
    }
    private fun transition(state:PracticeLoop,event:String) {
        transitions++
        if (history.size>=16) history.removeFirst()
        history.addLast(JSONObject().put("at",shots).put("event",event).put("winner",state.winner.id)
            .put("trial",state.candidate?.id).put("parent",state.candidate?.parent)
            .put("weights",state.candidate?.model?.k?.values()?.let { JSONArray(it) })
            .put("tune",state.candidate?.model?.practice?.json())
            .put("shadow_n",state.shadow.optInt("pairs")).put("live_n",state.live.optInt("pairs"))
            .put("decision",state.decision?.takeIf { it.optInt("shot")==state.shots }?.let {
                JSONObject().put("reason",it.getString("reason")).put("trial",it.getJSONObject("trial").getString("id"))
                    .put("shadow",it.getJSONObject("shadow")).put("live",it.getJSONObject("live"))
            }))
    }
    fun shot(before:JSONObject,result:EvidenceResult,state:PracticeLoop) {
        if (!before.has("partition") || before.getLong("capture_ms")<start) return
        shots++
        if (result.usable) usable++
        val after=result.data
        val id=before.getString("shooter")
        val stats=versions.getOrPut(id) { JSONObject().put("id",id) }
        if (versions.size>16) versions.remove(versions.keys.first())
        stats.put("shots",stats.optInt("shots")+1)
        for (key in listOf("success","scratch","foul")) if (!after.isNull(key)) {
            stats.put(key+"_n",stats.optInt(key+"_n")+1)
            stats.put(key,stats.optInt(key)+if (after.getBoolean(key)) 1 else 0)
        }
        if (after.has("error_h")) stats.put("measured",stats.optInt("measured")+1)
            .put("total_h",stats.optDouble("total_h",.0)+after.getDouble("error_h"))
        val important=state.event!="SHOT" || after.optBoolean("scratch") || after.optBoolean("foul")
        if (state.event!="SHOT") transition(state,state.event)
        if (run.drill==StudyDrill.SOLO || important || examples.size<3 || shots%8==0) {
            val row=JSONObject().put("t_ms",before.getLong("capture_ms")-start)
            for (key in listOf("shot_id","shooter","trial","partition","paired_with","placement","target_pct",
                "goal_deg","spin_target","cue_stop","candidate_stop","baseline_stop","candidate_id","candidate_scratch","unsafe"))
                if (before.has(key)) row.put(key,before.get(key))
            for (key in listOf("measured_pct","actual_stop","error_h","candidate_error_h","actual_object_stop",
                "success","foul","scratch","observed_pocket","power_delta_pp","angle_delta_deg"))
                if (after.has(key)) row.put(key,after.get(key))
            after.optJSONObject("release")?.optJSONArray("spin")?.let { row.put("spin",it) }
            if (examples.size>=10) examples.removeFirst()
            examples.addLast(row)
        }
    }

    fun finish(state:PracticeLoop,elapsed:Long,plan:JSONObject?):JSONObject {
        // The deployed v1 relay only knows BANK for a centre-tip cue on
        // its own. Keep v1 readable, even if the clip ends between A and B.
        // Local checkpoints keep the actual drill; never mutate a live pair.
        val wire=state.json()
        if (run.drill==StudyDrill.SOLO && state.first!=null) {
            val first=JSONObject(requireNotNull(state.first).toString())
            first.getJSONObject("layout").put("drill",StudyDrill.BANK.name)
            wire.put("first",first)
        }
        val checkpoint=wire.put("session_id",sessionId).put("run",run.id).put("group",run.group)
            .put("original",run.original.json()).put("elapsed_ms",elapsed).put("duration_ms",run.duration)
            .put("drill",if (run.drill==StudyDrill.SOLO) StudyDrill.BANK.name else run.drill.name).put("cap",run.cap).put("curriculum",plan).toString()
        val bytes=checkpoint.toByteArray().size
        require(bytes<=72*1024)
        val out=JSONObject().put("schema",1).put("game_id","pool").put("session_id",sessionId)
            .put("role","TRAIN").put("shots",shots).put("usable",usable)
            .put("generation",state.generation).put("winner",state.winner.id)
            .put("checkpoint",checkpoint).put("checkpoint_bytes",bytes).put("checkpoint_sha256",checkpoint.studyHash())
            .put("transitions",transitions).put("controllers",JSONArray(versions.values.toList()))
        while (true) {
            out.put("history",JSONArray(history.toList())).put("examples",JSONArray(examples.toList()))
                .put("omitted_history",transitions-history.size).put("omitted_examples",shots-examples.size)
            if (out.toString().toByteArray().size<=94*1024) return out
            // Never trim the checkpoint or an example in the middle.
            if (history.size>1) history.removeFirst() else if (examples.size>1) examples.removeFirst()
            else error("Training checkpoint too large")
        }
    }
    companion object {
        fun verify(session:String,training:JSONObject):PracticeLoop {
            require(UUID.fromString(session).toString()==session && training.getInt("schema")==1 &&
                training.getString("session_id")==session && training.getString("game_id")=="pool" &&
                training.getString("role")=="TRAIN")
            require(training.toString().toByteArray().size<=94*1024 && training.getInt("checkpoint_bytes") in 1..72*1024)
            val raw=training.getString("checkpoint")
            require(raw.toByteArray().size==training.getInt("checkpoint_bytes") &&
                raw.studyHash()==training.getString("checkpoint_sha256"))
            val checkpoint=JSONObject(raw)
            require(checkpoint.getString("session_id")==session && checkpoint.has("curriculum"))
            parseModel(checkpoint.getJSONObject("original"))
            for (k in listOf("run","group")) UUID.fromString(checkpoint.getString(k))
            val layout=checkpoint.optJSONObject("first")?.optJSONObject("layout")
            if (layout!=null && layout.optString("drill")=="BANK" && layout.optBoolean("cue_only") &&
                layout.optInt("level") in SoloPractice.MIN_POWER..100) {
                require(checkpoint.getString("drill")=="BANK" && layout.getInt("level")<=checkpoint.getInt("cap"))
                layout.put("drill",StudyDrill.SOLO.name)
            }
            val state=PracticeLoop.read(checkpoint)
            require(state.winner.id==training.getString("winner") && state.generation==training.getInt("generation"))
            val shots=training.getInt("shots")
            require(shots in 0..state.shots && training.getInt("usable") in 0..shots)
            require(training.getJSONArray("controllers").length() in (if (shots>0) 1 else 0)..16)
            require(training.getJSONArray("examples").length()+training.getInt("omitted_examples")==shots)
            require(training.getJSONArray("history").length()+training.getInt("omitted_history")==training.getInt("transitions"))
            return state
        }
    }
}
