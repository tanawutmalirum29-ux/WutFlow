package com.wutflow.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** RAM-only, bounded observations from the explicit read-only scan session.
 * Export contains no screenshots, device identifiers, farm account, timestamps
 * or arbitrary names. AI guesses are NOT human-reviewed training examples. */
internal object ScanLayoutJournal {
    private const val MAX_FRAMES=36
    private const val MAX_OBJECTS=24
    private val frames=ArrayDeque<JSONObject>()
    private var lastKey=""
    private var generation=0
    private var activeToken:Int?=null
    private var lastRecordNanos=0L
    private fun reset() {
        frames.clear();lastKey="";lastRecordNanos=0L;generation++;activeToken=null
        ScanExportStore.clearLastSaved()
    }
    @Synchronized fun begin():Int {reset();activeToken=generation;return generation}
    @Synchronized fun clear() {reset()}
    @Synchronized fun seal(token:Int?) {if(token!=null && token==activeToken)activeToken=null}
    @Synchronized fun sessionId()=generation
    @Synchronized fun isScanning()=activeToken!=null
    @Synchronized fun publishIfCurrent(token:Int,action:()->Unit):Boolean {
        if(token!=generation)return false
        action();return true
    }
    internal data class Snapshot(val session:Int,val payload:String)
    @Synchronized fun snapshot():Snapshot? =
        if(activeToken!=null || frames.isEmpty())null else Snapshot(generation,export())
    @Synchronized fun review():ScanReview = ScanReview.fromFrames(generation,frames.toList())
    @Synchronized fun count()=frames.size
    @Synchronized fun lastRegistration()=frames.lastOrNull()?.optString("layout_registration") ?: "unresolved"
    @Synchronized fun objectCount()=frames.sumOf{it.getJSONArray("observations").length()}
    private fun rounded(x:Double)=kotlin.math.round(x*10000)/10000
    @Synchronized fun record(matches:List<ScanMatch>,w:Int,h:Int,version:String?,key:ModelKey?,template:FarmLayoutTemplate,session:Int?=null,registration:LayoutFit?=null) {
        if(session!=null && session!=activeToken)return
        if(w<=0 || h<=0 || key==null || version==null)return
        val visible=matches.filter { it.box.fits(w,h) && it.score.isFinite() && it.score>=.85 &&
            it.label.category in setOf("machine","building","animal","crop","product") && it.label.state!="preview" }
            .sortedByDescending { it.score }.take(MAX_OBJECTS)
        if(visible.isEmpty())return
        // Ignore small jitter and repeat scans of exactly the same view.
        val signature=version+";"+visible.sortedWith(compareBy<ScanMatch>{it.label.id}.thenBy{it.box.x}.thenBy{it.box.y})
            .joinToString(";"){"${it.label.id}:${it.box.x*30/w},${it.box.y*30/h},${it.box.w*30/w},${it.box.h*30/h}:"+it.layoutPoint?.slot.orEmpty()}
        val now=System.nanoTime()
        if(signature==lastKey || (session!=null && lastRecordNanos!=0L && now-lastRecordNanos<350_000_000L))return
        lastKey=signature;lastRecordNanos=now
        val fit=registration ?: StandardFarmLayout.fit(template,visible,w,h)
        val observations=StandardFarmLayout.assign(template,visible,w,h,fit).map { hit ->
            val b=hit.box;val o=JSONObject()
                .put("type_id",hit.label.id).put("category",hit.label.category).put("state",hit.label.state)
                .put("confidence",rounded(hit.score)).put("human_reviewed",false).put("source","visual")
                .put("box",JSONObject().put("x",rounded(b.x.toDouble()/w)).put("y",rounded(b.y.toDouble()/h))
                    .put("w",rounded(b.w.toDouble()/w)).put("h",rounded(b.h.toDouble()/h)))
            hit.layoutPoint?.let { p -> o.put("slot_id",p.slot).put("slot_name",p.name) }
            if(fit!=null && fit.stable)o.put("layout_size",JSONObject()
                .put("w",rounded(b.w/fit.scale)).put("h",rounded(b.h/fit.scale)))
            if(fit!=null && fit.stable)o.put("layout_center",JSONObject()
                .put("x",rounded((b.x+b.w*.5-fit.ox)/fit.scale)).put("y",rounded((b.y+b.h*.5-fit.oy)/fit.scale)))
            hit.vector?.takeIf { it.size==DIM && it.all { v -> v.isFinite() } }?.let {
                o.put("embedding_f32le_base64",Base64.getEncoder().encodeToString(it.bytes()))
            }
            o
        }
        if(observations.isEmpty())return
        val frame=JSONObject().put("ai_version",version).put("model",key.json()).put("layout_version",template.version)
            .put("width",w).put("height",h).put("observations",JSONArray(observations))
            .put("anchors",fit?.anchors?:0).put("layout_registration",if(fit==null)"unresolved" else if(fit.stable && fit.anchors<2)"tracked" else if(fit.stable && fit.anchors>=2)"multi_anchor" else if(fit.anchors==1)"single_anchor_estimate" else "unresolved")
        frames.addLast(frame)
        while(frames.size>MAX_FRAMES)frames.removeFirst()
    }
    @Synchronized fun export():String = JSONObject().put("kind","wutflow-layout-observations")
        .put("schema",1).put("scan_session",generation).put("review_required",true).put("frames",JSONArray(frames.toList())).toString(2)
}
