package com.wutflow.app

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import kotlin.math.roundToInt

/** Small, per-recording trace. No pixels, account/device IDs, arbitrary app
 * text or unselected gallery files. Relative times align with the MP4. */
internal class RecordingTrace(private val enabled:Boolean,private val clock:()->Long=SystemClock::elapsedRealtime) {
    companion object { const val MAX_BYTES=220*1024 }
    private val began=if(enabled)clock() else 0L
    private var recordingOffset:Long?=null
    private var initial=JSONObject()
    private val events=ArrayDeque<String>()
    private var bytes=0
    private var dropped=0
    private val previous=mutableMapOf<String,Pair<Long,String>>()
    @Synchronized fun settings(value:JSONObject) {
        if(!enabled)return
        if(initial.length()==0)initial=if(value.toString().toByteArray(Charsets.UTF_8).size<=32*1024)value else JSONObject().put("truncated",true)
        else event("settings_changed",null,value)
    }
    @Synchronized fun recordingStarted() {
        if(!enabled)return
        recordingOffset=(clock()-began).coerceAtLeast(0)
        event("recording_started",null)
    }
    @Synchronized fun event(type:String,plot:Int?,details:JSONObject=JSONObject(),sample:Boolean=false) {
        if(!enabled)return
        val time=(clock()-began).coerceAtLeast(0)
        val value=details.toString()
        if(sample){
            val key=type+":"+plot
            val old=previous[key]
            if(old!=null&&old.second==value&&time-old.first<2000)return
            if(old!=null&&time-old.first<500)return
            previous[key]=time to value
        }
        val obj=JSONObject().put("t_ms",time).put("type",type).put("plot",plot ?: JSONObject.NULL).put("data",details).toString()
        val size=obj.toByteArray(Charsets.UTF_8).size+1
        if(size>12*1024){dropped++;return}
        events.addLast(obj);bytes+=size
        while(bytes>180*1024 || events.size>2500){bytes-=events.removeFirst().toByteArray(Charsets.UTF_8).size+1;dropped++}
    }
    @Synchronized fun snapshot():String {
        val out=JSONObject().put("schema",1).put("recording_offset_ms",recordingOffset ?: JSONObject.NULL)
            .put("settings",initial).put("dropped_events",dropped)
            .put("events",JSONArray(events.map{JSONObject(it)})).toString()
        require(out.toByteArray(Charsets.UTF_8).size<=MAX_BYTES)
        return out
    }
}

internal fun HarvestRequest.traceSettings():JSONObject {
    val plans=JSONArray()
    planting?.let { book ->
        VisionBrain.farmTemplate().points.filter{it.field}.sortedBy{it.number}.forEach { point ->
            val plan=book.plan(point)
            val rotation=plan.pending ?: plan.rotation
            plans.put(JSONObject().put("slot",point.slot).put("plot",point.number ?: JSONObject.NULL)
                .put("enabled",plan.enabled).put("priority",plan.priority)
                .put("rotation",JSONArray(rotation.crops.take(64).map{it.key})).put("rotation_total",rotation.crops.size).put("repeat",rotation.repeat))
        }
    }
    return JSONObject().put("game_id",Game.HAYDAY.id).put("app_version",BuildConfig.VERSION_NAME).put("ai_version",VisionBrain.activeVersion() ?: JSONObject.NULL)
        .put("mode",mode.name).put("auto_harvest",autoHarvest).put("auto_plant",autoPlant)
        .put("target_slot",targetSlot ?: JSONObject.NULL).put("plots",plans).put("auto_sell",autoSell).put("sell_reserve",ShopVision.RESERVE).put("sell_price","regular")
}
internal fun ReadingTrace(read:WheatSearch.Reading):JSONObject {
    val data=JSONObject().put("navigation",read.status.name).put("anchors",read.anchors)
        .put("landmarks",JSONArray(read.landmarks.take(12).map {
            JSONObject().put("id",it.label.id).put("slot",it.layoutPoint?.slot ?: JSONObject.NULL)
                .put("score",(it.score*1000).roundToInt()/1000.0)
        }))
    read.selected?.let { data.put("tiles",JSONArray(it.tiles.map{tile->tile.name})) }
    read.motion?.let { data.put("motion",JSONArray(listOf(it.dx,it.dy))) }
    read.recoveryReason?.let{data.put("recovery_reason",it)}
    read.estimatedScale?.let{data.put("estimated_scale",it)}
    return data
}
internal fun pathTrace(path:List<OverlayPoint>,width:Int,height:Int)=JSONObject()
    .put("width",width).put("height",height)
    .put("path",JSONArray(path.take(32).map{JSONArray(listOf(it.x,it.y))}))
