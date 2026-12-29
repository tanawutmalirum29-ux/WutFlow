package com.wutflow.app

import org.json.JSONObject
import kotlin.math.hypot

/** A read-only view of the exact JSON exported from the scan session.
 * No template-only object becomes an observation. Unregistered views are
 * shown individually rather than placed at invented farm coordinates. */
internal data class ReviewHit(
    val type:String,val state:String,val confidence:Double,val slot:String?,val slotName:String?,
    val x:Double,val y:Double,val w:Double,val h:Double,
    val farmX:Double?,val farmY:Double?,val farmW:Double?,val farmH:Double?
) {
    val aligned get()=farmX!=null && farmY!=null && farmW!=null && farmH!=null
    fun title(names:Map<String,String>,thai:Boolean=true):String {
        if(type==BakeryEvidence.ID)return if(thai)Place.BAKERY.th else Place.BAKERY.en
        val name=when {
            type=="crop.field_empty" || type.startsWith("crop.") && state=="soil" -> if(thai)"ว่าง" else "empty"
            type.startsWith("crop.") && state !in setOf("ripe","recognized") -> if(thai)"ปลูกแล้ว" else "planted"
            else -> names[type] ?: type
        }
        val base=if(slotName!=null && type.startsWith("crop.")) "$slotName • $name" else slotName ?: name
        return if(type.startsWith("crop.") && state=="ripe") base+(if(thai)" • โตเต็มที่" else " • ripe") else base
    }
}
internal data class ReviewFrame(val width:Int,val height:Int,val registration:String,val hits:List<ReviewHit>)
internal data class ScanReview(val session:Int,val frames:List<ReviewFrame>) {
    val count get()=frames.sumOf{it.hits.size}
    val registered get()=frames.count{it.registration=="multi_anchor" || it.registration=="tracked"}
    // Use the last actual rectangle at each registered location. A later crop
    // species can replace an earlier species at the same numbered bed.
    val aligned:List<ReviewHit> get() {
        val out=mutableListOf<ReviewHit>()
        for(frame in frames)for(hit in frame.hits.filter{it.aligned}) {
            val i=out.indexOfFirst { old ->
                if(hit.slot!=null && old.slot!=null)hit.slot==old.slot
                else hit.type==old.type && hypot(hit.farmX!!-old.farmX!!,hit.farmY!!-old.farmY!!)<.35
            }
            if(i<0)out+=hit else out[i]=hit
        }
        return out
    }
    companion object {
        fun from(payload:String):ScanReview {
            val root=JSONObject(payload);val frames=root.getJSONArray("frames")
            return fromFrames(root.getInt("scan_session"),List(frames.length()){frames.getJSONObject(it)})
        }
        fun fromFrames(session:Int,frames:List<JSONObject>):ScanReview {
            return ScanReview(session,frames.map{f->
                val reg=f.getString("layout_registration")
                val a=f.getJSONArray("observations")
                ReviewFrame(f.getInt("width"),f.getInt("height"),reg,List(a.length()){j->
                    val o=a.getJSONObject(j);val b=o.getJSONObject("box")
                    val c=o.optJSONObject("layout_center")?.takeIf{reg=="multi_anchor" || reg=="tracked"}
                    val s=o.optJSONObject("layout_size")?.takeIf{c!=null}
                    ReviewHit(o.getString("type_id"),o.optString("state"),o.getDouble("confidence"),
                        o.optString("slot_id").takeIf{it.isNotEmpty()},o.optString("slot_name").takeIf{it.isNotEmpty()},
                        b.getDouble("x"),b.getDouble("y"),b.getDouble("w"),b.getDouble("h"),
                        c?.getDouble("x"),c?.getDouble("y"),s?.getDouble("w"),s?.getDouble("h"))
                })
            })
        }
    }
}
