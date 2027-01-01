package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import org.json.JSONArray
import org.json.JSONObject

/** No arbitrary text, raw pixels, device/owner identifiers or external app
 * metadata. Elapsed timestamps and board/mask/gesture coordinates are only
 * from the WB authorized game. Records are diagnostic candidates only. */
internal fun wbAutoEvent(type:String,reason:String,at:Long,mode:String,state:String?=null,
    frame:WbLiveFrame?=null,action:WbControlAction?=null,attempt:Long?=null,
    request:WbDragRequest?=null,accepted:Boolean?=null,claimed:Boolean?=null,hudMatches:Boolean?=null):JSONObject =
    JSONObject().put("type",type).put("reason",reason).put("at_ms",at.coerceAtLeast(0)).put("mode",mode).apply{
        state?.let{put("state",it)}
        (attempt?:request?.attemptId)?.let{put("attempt",it)}
        frame?.let{f->
            if(f.capturedAtMs>0)put("frame_stamp_ms",f.capturedAtMs)
            f.board?.let{put("board",WbControlRule.hex(it))}
            f.masks()?.let{put("masks",JSONArray(it.map{m->m?:JSONObject.NULL}))}
            put("score_context",f.scoreContext)
            put("scene_present",f.researchSceneSha256!=null)
        }
        action?.let{put("slot",it.slot).put("x",it.x).put("y",it.y).put("expected_board",WbControlRule.hex(it.expectedBoard))}
        request?.let{put("source_x",it.source.x).put("source_y",it.source.y)
            .put("destination_x",it.destination.x).put("destination_y",it.destination.y)}
        accepted?.let{put("accepted",it)};claimed?.let{put("claimed",it)};hudMatches?.let{put("hud_matches",it)}
    }

/** Bounded durable chunks on the normal owner-authorized WB observation
 * queue. Initial and terminal events flush even if no gesture/MP4 occurs.
 * No per-frame upload: repeated wait reasons are sampled, and long sessions
 * cap ordinary diagnostics while reserving terminal failure chunks. */
internal class WbAutoDiagnostics(private val session:String,private val profile:String,
    private val save:(JSONObject)->Unit,private val trace:(JSONObject)->Unit={}){
    private var geometry:String?=null
    private var sequence=0
    private var lastFlush=0L
    private var ordinaryChunks=0
    private var terminalChunks=0
    private val pending=ArrayList<JSONObject>(6)
    private val sampled=mutableMapOf<String,Long>()
    @Synchronized fun begin(g:WbGeometry){
        flush()
        geometry=WbLiveTarget(g,0L).geometrySha256
        sampled.clear()
    }
    @Synchronized fun record(event:JSONObject){
        if(geometry==null)return
        val type=event.getString("type")
        val reason=event.getString("reason")
        val now=event.getLong("at_ms")
        val terminal=type in setOf("auto_requested","auto_stop","start_rejected","safe_pause","gesture_timeout","capture_failure")
        val sample=type in setOf("precondition_rejected","planning","start_wait","capture_wait","verify_pending")
        if(sample){
            val key="$type:$reason"
            val old=sampled[key]
            if(old!=null&&now-old in 0..2000L)return
            sampled[key]=now
        }
        trace(event)
        if(ordinaryChunks>=96&&!terminal)return
        // Reserve the last terminal chunk for explicit session close.
        if(terminal&&type!="auto_stop"&&terminalChunks>=31)return
        if(type=="auto_stop"&&terminalChunks>=32)return
        pending+=event
        if(terminal||pending.size>=6||now-lastFlush>=5000L)flush(terminal)
    }
    @Synchronized fun flush(terminal:Boolean=false){
        val g=geometry?:return
        if(pending.isEmpty())return
        fun row(events:List<JSONObject>,seq:Int):JSONObject=
            JSONObject().put("schema",1).put("game_id","wb").put("source","real")
                .put("review_status","needs_validation").put("provenance","wb_auto_diagnostic")
                .put("session_id",session).put("profile_id",profile).put("game_package",profile)
                .put("geometry_sha256",g).put("sequence",seq)
                .put("stamp_ms",events.last().getLong("at_ms").coerceAtLeast(1L)).put("events",JSONArray(events))
        val events=pending.toList()
        pending.clear()
        lastFlush=events.last().getLong("at_ms").coerceAtLeast(1L)
        var index=0
        while(index<events.size){
            var count=minOf(6,events.size-index)
            var candidate=row(events.subList(index,index+count),sequence)
            while(candidate.toString().toByteArray(Charsets.UTF_8).size>4096&&count>1){
                count--
                candidate=row(events.subList(index,index+count),sequence)
            }
            // Typed single events are bounded to far below 4KiB. Never
            // silently drop an initial/terminal event because a chunk grew.
            check(candidate.toString().toByteArray(Charsets.UTF_8).size<=4096)
            save(candidate);sequence++;index+=count
            if(terminal)terminalChunks++ else ordinaryChunks++
        }
    }
}
