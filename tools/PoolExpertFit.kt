package com.wutflow.app.pool

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Offline development/verification on already hash-verified real replay
 * outputs. The caller supplies the actual recording session identifier;
 * all files of the same session must use the same ID. No synthetic input. */
fun main(args:Array<String>) {
    require(args.size>=3 && args.size%2==1) { "output.json session-id replay.json [session-id replay.json ...]" }
    val state=JSONObject()
    val seen=mutableSetOf<String>()
    val examples=JSONArray()
    var shots=0
    for(i in 1 until args.size step 2) {
        val session=args[i]
        val input=JSONObject(File(args[i+1]).readText())
        val records=input.getJSONArray("shots")
        for(j in 0 until records.length()) {
            val shot=records.getJSONObject(j)
            if(shot.optString("source")!="observation" || !seen.add(shot.getString("id")))continue
            shots++
            val e=PoolExpertEvidence.extract(shot)
            if(e.isEmpty())continue
            PoolExpertTrainer(state).accept(session,e,parseModel(shot.getJSONObject("model_versions")).k.cushion)
            // Store only anonymous physical feature/target measurements.
            // Session partition remains intact without account or clip IDs.
            examples.put(JSONObject().put("session",session).put("examples",JSONArray(e.map { it.json() })))
        }
    }
    val learner=PoolExpertTrainer(state)
    File(args[0]).writeText(JSONObject().put("schema",1).put("source","verified-real-screen-replay")
        .put("shots_reviewed",shots).put("numeric_examples",examples)
        .put("example_count",learner.exampleCount()).put("active_outputs",learner.model().activeOutputs)
        .put("state",state).toString(2))
    println("shots=$shots evidence=${learner.exampleCount()} active_outputs=${learner.model().activeOutputs}")
}
