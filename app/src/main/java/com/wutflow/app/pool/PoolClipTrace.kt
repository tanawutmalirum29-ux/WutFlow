package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

/** Keep full time coverage, independent of recording duration.
 * Detailed shot records are retained locally; share the action/result
 * summary and original record ID in the single screen report. */
internal class PoolClipTrace {
    private data class Sample(val index:Long,val frame:JSONArray,val diagnostic:JSONArray,val decision:Any,val bytes:Int)
    private val samples=ArrayList<Sample>()
    private val actions=ArrayList<JSONObject>()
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
        while(sampleBytes>120_000 && samples.size>2) {
            stride*=2
            val newest=samples.last()
            samples.removeAll { it.index%stride!=0L && it!==newest }
            sampleBytes=samples.sumOf { it.bytes }
        }
    }
    fun shot(record:JSONObject,ms:Long) {
        shotCount++
        val summary=JSONObject().put("t_ms",ms)
        for(key in listOf("id","time_ms","failed_cases","usable","lab","lab_recovery","positional_outcome","cue_route","potted","stroke","power_action","impact",
            "observed_contacts","forecast","actual_results","roll_predictions","physics_session","physics_examples","physics_expert_outputs")) {
            record.opt(key)?.let { summary.put(key,it) }
        }
        // Forecast paths and ball trajectories may be large; core shot
        // outcomes remain tied to the original locally saved record.
        if(summary.toString().toByteArray().size>8_000) {
            summary.remove("forecast")
            summary.remove("actual_results")
            summary.remove("observed_contacts")
        }
        val size=summary.toString().toByteArray().size+2
        if(actionBytes+size<=59_000) { actions.add(summary); actionBytes+=size }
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
            .put("shot_records",JSONArray(actions)).put("shot_count",shotCount)
            .put("omitted_shot_details",shotCount-actions.size)
            .put("focus_reviews",JSONArray(reviews)).put("review_count",reviewCount)
            .put("report_sampling","video unchanged; frame diagnostics sampled; full shot records retained locally")
    }
}
