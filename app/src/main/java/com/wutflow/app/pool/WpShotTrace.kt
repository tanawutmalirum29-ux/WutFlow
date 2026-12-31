package com.wutflow.app.pool

import com.wutflow.app.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

/** Physics and sampled frame data stay separate from encoder timing.
 * Preserve the original measured/forecast record, not an inferred success. */
internal class WpShotTrace(private val recorder:WpShotRecorder,private val settings:JSONObject) {
    private data class Frame(val tick:Long,val data:JSONObject)
    private val before=ArrayDeque<Frame>()
    private val frames=ArrayList<Frame>()
    private var start:Long?=null
    private var moved=false
    private var outcome:JSONObject?=null
    fun observe(tick:Long,d:Detection?,w:Int,h:Int,decision:JSONObject?,audit:FrameAudit,moving:Boolean,gaugeRest:Boolean,record:JSONObject?) {
        frame(tick,d,w,h,decision,audit,gaugeRest)
        if(start==null && (moving || (d?.ui?.pull ?: 0.0)>.025))begin(tick)
        if(start!=null){
            moved=moved || moving
            // Preserve failed/interrupted outcomes if the tracker returned one.
            if(record!=null)outcome=record
            if(!moving && gaugeRest && outcome!=null)finish(tick,outcome,"SHOT")
            else if(moved && !moving && gaugeRest)finish(tick,null,"UNCONFIRMED_SHOT")
            else if(!moved && gaugeRest && (d?.ui?.pull ?: 0.0)<.01 && tick-requireNotNull(start)>2000)finish(tick,null,"CANCELLED_DRAW")
        }else if(record!=null){begin(tick);outcome=record;if(gaugeRest)finish(tick,record,"SHOT")}
    }
    fun frame(tick:Long,d:Detection?,w:Int,h:Int,decision:JSONObject?,audit:FrameAudit,gaugeRest:Boolean=false) {
        val row=JSONObject().put("elapsed_ms",tick).put("vision",d?.let{PoolData.detection(it,w,h)} ?: JSONObject.NULL)
            .put("decision",decision ?: JSONObject.NULL).put("issue",audit.issue.name).put("gauge_rest",gaugeRest)
        before.addLast(Frame(tick,row))
        while(before.first().tick<tick-2000)before.removeFirst()
        if(start!=null)frames.add(Frame(tick,row))
    }
    fun begin(tick:Long){
        if(start!=null)return
        start=tick;moved=false;outcome=null;frames.clear();frames.addAll(before);recorder.begin(tick)
    }
    fun aim(start:Long,end:Long,record:JSONObject){
        // The drill's begin callback opens the clip before any rotation.
        begin(start);finish(end,record,"AIM_ROUND")
    }
    fun finish(tick:Long,record:JSONObject?,kind:String){
        val at=start ?: return
        val data=JSONObject().put("app_version",BuildConfig.VERSION_NAME).put("kind",kind)
            .put("capture_settings",settings).put("start_elapsed_ms",at).put("end_elapsed_ms",tick)
            .put("frames",JSONArray(frames.map{it.data})).put("observation",record ?: JSONObject.NULL)
            .put("confirmed",kind=="SHOT" && record?.optString("failed_cases")=="none" && record?.has("actual_results")==true)
        recorder.end(tick,data);start=null;frames.clear();moved=false;outcome=null
    }
}
