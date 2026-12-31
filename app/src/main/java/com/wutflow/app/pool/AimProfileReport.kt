package com.wutflow.app.pool

import org.json.JSONObject

/** Export only previously retained numeric evidence, never reconstruct
 * missing attempt rows or promote it into a new model. */
internal object AimProfileReport {
    fun snapshot(memory:JSONObject,id:String,appVersion:String,modelVersion:String):JSONObject? {
        val report=JSONObject().put("schema",1).put("game_id","pool").put("kind","aim_profile")
            .put("session_id",id).put("app_version",appVersion).put("model_version",modelVersion)
        var meaningful=false
        for(key in listOf("coverage_v1","coverage_v2","swipes_v1")){
            val value=memory.optJSONObject(key) ?: JSONObject()
            report.put(key,JSONObject(value.toString()))
            meaningful=meaningful||value.length()>0
        }
        val last=memory.optJSONObject("last")
        val row=JSONObject()
        if(last!=null) {
            for(key in listOf("round","before_deg","goal_deg","actual_deg","error_deg","elapsed_ms","drags","parts","status"))
                if(last.has(key))row.put(key,last.get(key))
        }
        report.put("last",row)
        return report.takeIf{meaningful || row.length()>0}
    }
}
