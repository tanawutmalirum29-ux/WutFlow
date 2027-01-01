package com.wutflow.app.pool

import com.wutflow.app.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

/** Physics and sampled frame data stay separate from encoder timing.
 * Preserve the original measured/forecast record, not an inferred success. */
internal class WpShotTrace(private val recorder:WpShotSink,private val settings:JSONObject) {
    private data class Frame(val tick:Long,val data:JSONObject)
    private val before=ArrayDeque<Frame>()
    private val frames=ArrayList<Frame>()
    private var start:Long?=null
    private var moved=false
    private var outcome:JSONObject?=null
    fun boardSurvey(grid:BoardSurvey) {
        val old=settings.optJSONObject("board_survey")
        if(grid.replaces(old))settings.put("board_survey",grid.json())
    }
    fun observe(tick:Long,d:Detection?,w:Int,h:Int,decision:JSONObject?,audit:FrameAudit,moving:Boolean,gaugeRest:Boolean,record:JSONObject?) {
        val pulling=(d?.ui?.pull ?: 0.0)>.025
        frame(tick,d,w,h,decision,audit,gaugeRest)
        boundary(tick,pulling,moving,gaugeRest,record)
    }
    internal fun boundary(tick:Long,pulling:Boolean,moving:Boolean,gaugeRest:Boolean,record:JSONObject?) {
        if(start!=null && outcome!=null && pulling && !moving)finish(tick,outcome,"UNCONFIRMED_SHOT")
        if(start==null && (moving || pulling))begin(tick)
        if(start!=null){
            moved=moved || moving
            // Preserve failed/interrupted outcomes if the tracker returned one.
            if(record!=null)outcome=record
            if(!moving && gaugeRest && outcome!=null)finish(tick,outcome,"SHOT")
            else if(moved && !moving && gaugeRest)finish(tick,null,"UNCONFIRMED_SHOT")
            else if(!moved && gaugeRest && !pulling && tick-requireNotNull(start)>2000)finish(tick,null,"CANCELLED_DRAW")
        }else if(record!=null){begin(tick);outcome=record;if(gaugeRest)finish(tick,record,"SHOT")}
    }
    fun frame(tick:Long,d:Detection?,w:Int,h:Int,decision:JSONObject?,audit:FrameAudit,gaugeRest:Boolean=false) {
        val view=d?.let {
            PoolData.detection(it,w,h)
                .put("visual_tints",JSONArray(it.balls.filterNot{b->b.remembered}.map{b->
                    JSONArray().put(b.number ?: JSONObject.NULL).put(b.tint ?: JSONObject.NULL).put(b.center.xy())
                }))
                .put("game_white_guide",it.ui.guide?.let{g->JSONObject().put("target_index",g.target)
                    .put("centre",g.centre.xy()).put("cue_exit",g.cueExit?.vector()).put("object_exit",g.objectExit?.vector())})
        }
        val row=JSONObject().put("elapsed_ms",tick).put("vision",view ?: JSONObject.NULL)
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
        val evidence=(record ?: outcome)?.let { source ->
            // A private replay snapshot may be attached to a not-yet-stored
            // record (grid/study). Never add it to the optional clip upload.
            if(!source.has("wp_replay_private")) source
            else JSONObject().also { copy->
                for(key in source.keys()) if(key!="wp_replay_private") copy.put(key,source.get(key))
            }
        }
        val gridVerified=!settings.optBoolean("grid_lab") || evidence?.let {
            it.has("grid_result") && it.optString("stop_basis")=="LEFT_CONTROL" &&
                it.optJSONObject("power_action")?.optString("status")=="MEASURED"
        }==true
        val data=JSONObject().put("app_version",BuildConfig.VERSION_NAME).put("kind",kind)
            .put("capture_settings",settings).put("start_elapsed_ms",at).put("end_elapsed_ms",tick)
            .put("frames",JSONArray(frames.map{it.data})).put("observation",evidence ?: JSONObject.NULL)
            .put("confirmed",kind=="SHOT" && gridVerified && evidence?.optString("failed_cases")=="none" && evidence?.has("actual_results")==true)
        recorder.end(tick,data);start=null;frames.clear();moved=false;outcome=null
    }
}
