package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

/** Keep full time coverage, independent of recording duration.
 * Detailed shot records are retained locally; share the action/result
 * summary and original record ID in the single screen report. */
internal class PoolClipTrace(training:Boolean=false) {
    // Reserve the inline checkpoint before collecting diagnostic samples.
    private val frameLimit=if (training) 46_000 else 120_000
    private val actionLimit=if (training) 22_000 else 59_000
    private data class Sample(val index:Long,val frame:JSONArray,val diagnostic:JSONArray,val decision:Any,val bytes:Int)
    private val samples=ArrayList<Sample>()
    private class Action(val summary:JSONObject) {
        var bytes=size()
        private fun size()=summary.toString().toByteArray().size+2

        // The detailed observation also belongs to local storage. Replace
        // its nested forecast in this report only, never edit it in place.
        fun trim(key:String):Int {
            if (key=="motion") {
                val f=summary.optJSONObject("forecast") ?: return 0
                if (!f.has(key)) return 0
                val copy=JSONObject()
                for (name in f.keys()) if (name!=key) copy.put(name,f.get(name))
                summary.put("forecast",copy)
            } else if (summary.remove(key)==null) return 0
            if (key=="roll_predictions") {
                // Each physics example needs its MEASURED roll in the
                // same shot. Keep the local record intact when trimming.
                summary.remove("physics_examples")
                summary.remove("physics_session")
                summary.remove("physics_expert_outputs")
            }
            val previous=bytes
            bytes=size()
            return previous-bytes
        }
    }
    private val actions=ArrayList<Action>()
    private val reviews=ArrayList<JSONObject>()
    private var stride=1L
    private var sampleBytes=0
    private var count=0L
    private var unreadable=0L
    private var shotCount=0
    private var reviewCount=0
    private var actionBytes=0
    private val issues=linkedMapOf<String,Long>()
    fun frame(index:Long,ms:Long,reading:Any,diagnostic:JSONArray,decision:JSONObject?) {
        count++
        if(reading===JSONObject.NULL) unreadable++
        val issue=diagnostic.getString(0)
        issues[issue]=(issues[issue] ?: 0)+1
        val frame=JSONArray().put(ms).put(reading)
        val d=decision ?: JSONObject.NULL
        val sample=Sample(index,frame,diagnostic,d,frame.toString().toByteArray().size+
            diagnostic.toString().toByteArray().size+d.toString().toByteArray().size+40)
        if (samples.lastOrNull()?.let { it.index%stride!=0L }==true) {
            sampleBytes-=samples.removeAt(samples.lastIndex).bytes
        }
        samples.add(sample)
        sampleBytes+=sample.bytes
        while(sampleBytes>frameLimit && samples.size>2) {
            stride*=2
            val newest=samples.last()
            samples.removeAll { it.index%stride!=0L && it!==newest }
            sampleBytes=samples.sumOf { it.bytes }
        }
    }
    fun shot(record:JSONObject,ms:Long) {
        shotCount++
        val summary=JSONObject().put("t_ms",ms)
        for(key in listOf("id","time_ms","failed_cases","usable","lab","lab_recovery","solo_result","stop_basis","positional_outcome","cue_route","potted","stroke","power_action","impact",
            "observed_contacts","motion_scan","survey_start_cell","grid_result","grid_path","forecast","actual_results","roll_predictions","physics_session","physics_examples","physics_expert_outputs")) {
            record.opt(key)?.let { summary.put(key,it) }
        }
        // Keep both endpoints as long as possible. Reclaim bulky optional
        // diagnostics before omitting a later shot on a long recording.
        val action=Action(summary)
        actions.add(action)
        actionBytes+=action.bytes
        for (key in listOf("roll_predictions","observed_contacts","motion","grid_path","power_action")) {
            if (action.bytes>8_000) actionBytes-=action.trim(key)
            if (actionBytes>actionLimit) for (row in actions) {
                actionBytes-=row.trim(key)
                if (actionBytes<=actionLimit) break
            }
        }
        if (actionBytes>actionLimit) {
            actionBytes-=actions.removeAt(actions.lastIndex).bytes
        }
    }
    fun review(mark:JSONObject) {
        reviewCount++
        if (reviews.size<100) reviews.add(mark)
    }
    fun finish(item:JSONObject,stop:LabStop?=null):JSONObject {
        return item.put("lab_stop",stop?.name).put("frames",JSONArray(samples.map { it.frame }))
            .put("diagnostics",JSONArray(samples.map { it.diagnostic }))
            .put("decisions",JSONArray(samples.map { it.decision }))
            .put("frame_indices",JSONArray(samples.map { it.index }))
            .put("captured_frames",count).put("sample_stride",stride)
            .put("frame_issues",JSONObject(issues)).put("unreadable_frames",unreadable)
            .put("shot_records",JSONArray(actions.map { it.summary })).put("shot_count",shotCount)
            .put("omitted_shot_details",shotCount-actions.size)
            .put("focus_reviews",JSONArray(reviews)).put("review_count",reviewCount)
            .put("report_sampling","video unchanged; frame diagnostics sampled; full shot records retained locally")
    }
}
