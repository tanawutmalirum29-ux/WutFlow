package com.wutflow.app.block

import org.json.JSONArray
import org.json.JSONObject

internal enum class WbShapeStatus { PENDING, CONFIRMED, REJECTED, SKIPPED }
internal data class WbShapeRecord(val shape:WbShapeMask,val status:WbShapeStatus,
    val firstSeenMs:Long,val lastSeenMs:Long,val observedBatches:Long,val reviewedAtMs:Long?=null,
    val promptedAtMs:Long?=null,val candidateObservations:Long=0L) {
    val valid get()=firstSeenMs>0L && lastSeenMs>=firstSeenMs && observedBatches>=0L && candidateObservations>=0L && (observedBatches>0L||candidateObservations>0L) &&
        (promptedAtMs==null||promptedAtMs>=firstSeenMs) &&
        (if(status==WbShapeStatus.PENDING)reviewedAtMs==null
         else reviewedAtMs!=null&&promptedAtMs!=null&&reviewedAtMs>=promptedAtMs)
}

/** App-local shape catalog. The only evidence of a distinct whole-tray
 * observation is a different confirmed multiset of oriented masks. Identical
 * frames, repeated arrangements and process restarts are not new observations;
 * a later A→B→A counts three distinct observed transitions, not proof of three
 * independent random deals. No score, game transition, simulator or training. */
internal class WbShapeLedger private constructor(val packageId:String,val lastBatchKey:String?,
    val batchObservations:Long,val records:Map<String,WbShapeRecord>) {
    val pendingCount get()=records.values.count{it.status==WbShapeStatus.PENDING}
    val confirmedCount get()=records.values.count{it.status==WbShapeStatus.CONFIRMED}
    fun observe(tray:WbFullTray,atMs:Long):WbShapeLedger {
        require(atMs>0 && batchObservations<Long.MAX_VALUE)
        if(tray.key==lastBatchKey)return this
        val distinct=tray.pieces.map{it.shape}.distinctBy{it.id}
        require(records.size+distinct.count{it.id !in records}<=MAX_SHAPES){"registry_full"}
        val next=records.toMutableMap()
        for(shape in distinct){
            val old=next[shape.id]
            next[shape.id]=if(old==null) WbShapeRecord(shape,WbShapeStatus.PENDING,atMs,atMs,1L)
                else old.copy(lastSeenMs=maxOf(old.lastSeenMs,atMs),observedBatches=old.observedBatches+1L)
        }
        return WbShapeLedger(packageId,tray.key,batchObservations+1L,next.toMap())
    }
    /** Independent two-frame piece discoveries do not create fictitious
     * whole-tray observations. A new shape has one candidate observation.
     * Repeated images of a known mask do not inflate counters. */
    fun observeCandidates(pieces:List<WbPieceCandidate>,atMs:Long):WbShapeLedger {
        require(atMs>0)
        val distinct=pieces.map{it.shape}.distinctBy{it.id}.filter{it.id !in records}
        if(distinct.isEmpty())return this
        require(records.size+distinct.size<=MAX_SHAPES){"registry_full"}
        val next=records.toMutableMap()
        for(shape in distinct)next[shape.id]=WbShapeRecord(shape,WbShapeStatus.PENDING,atMs,atMs,0L,candidateObservations=1L)
        return WbShapeLedger(packageId,lastBatchKey,batchObservations,next.toMap())
    }

    /** Persist the fact that a review was presented before opening a card.
     * Dismissing the card or restarting the app never triggers another automatic
     * prompt for this same signature; the user can revisit pending items via details. */
    fun markPrompted(id:String,atMs:Long):WbShapeLedger {
        val record=records[id]?:error("unknown_shape")
        require(record.status==WbShapeStatus.PENDING && atMs>0)
        if(record.promptedAtMs!=null)return this
        return WbShapeLedger(packageId,lastBatchKey,batchObservations,records+
            (id to record.copy(promptedAtMs=maxOf(atMs,record.firstSeenMs))))
    }
    fun review(id:String,choice:WbShapeStatus,atMs:Long):WbShapeLedger {
        require(choice!=WbShapeStatus.PENDING)
        val record=records[id]?:error("unknown_shape")
        require(record.status==WbShapeStatus.PENDING && record.promptedAtMs!=null && atMs>0){"not_pending_review"}
        val next=record.copy(status=choice,reviewedAtMs=maxOf(atMs,record.firstSeenMs,record.promptedAtMs))
        return WbShapeLedger(packageId,lastBatchKey,batchObservations,records+(id to next))
    }
    fun json():JSONObject {
        val shapes=JSONArray()
        records.values.forEach{r->
            shapes.put(JSONObject().put("shape_id",r.shape.id).put("mask",r.shape.serial)
                .put("width",r.shape.width).put("height",r.shape.height).put("cell_count",r.shape.cells)
                .put("status",r.status.name).put("first_seen_ms",r.firstSeenMs).put("last_seen_ms",r.lastSeenMs)
                .put("distinct_full_tray_observations",r.observedBatches).put("candidate_observations",r.candidateObservations)
                .put("reviewed_at_ms",r.reviewedAtMs?:JSONObject.NULL)
                .put("presented_at_ms",r.promptedAtMs?:JSONObject.NULL)
                .put("review_provenance",when(r.status){
                    WbShapeStatus.CONFIRMED->"user_tap_on_game_overlay"
                    WbShapeStatus.REJECTED->"user_rejected"
                    WbShapeStatus.SKIPPED->"user_skipped"
                    else->JSONObject.NULL
                }).put("evidence_file",r.shape.id+".png"))
        }
        return JSONObject().put("schema",1).put("game_id","wb").put("profile",packageId)
            .put("last_batch_key",lastBatchKey?:JSONObject.NULL).put("distinct_full_tray_observations",batchObservations)
            .put("shapes",shapes)
    }
    companion object {
        const val MAX_SHAPES=512
        fun empty(packageId:String):WbShapeLedger {
            require(WbGeometry.packageAllowed(packageId))
            return WbShapeLedger(packageId,null,0L,emptyMap())
        }
        fun parse(json:JSONObject,packageId:String):WbShapeLedger {
            require(WbGeometry.packageAllowed(packageId)&&json.getInt("schema")==1&&
                json.getString("game_id")=="wb"&&json.getString("profile")==packageId)
            val last=if(json.isNull("last_batch_key"))null else json.getString("last_batch_key")
            val total=json.getLong("distinct_full_tray_observations")
            require(total>=0L && (if(total==0L)last==null else last?.matches(Regex("[0-9a-f]{64}"))==true))
            val array=json.getJSONArray("shapes");require(array.length()<=MAX_SHAPES)
            val map=linkedMapOf<String,WbShapeRecord>()
            for(i in 0 until array.length()){
                val item=array.getJSONObject(i);val raw=item.getString("mask")
                val shape=requireNotNull(WbShapeMask.parse(raw.split("/")))
                require(shape.serial==raw && shape.id==item.getString("shape_id") &&
                    item.getInt("width")==shape.width && item.getInt("height")==shape.height &&
                    item.getInt("cell_count")==shape.cells && item.getString("evidence_file")=="${shape.id}.png")
                val status=WbShapeStatus.valueOf(item.getString("status"))
                val provenance=when(status){
                    WbShapeStatus.CONFIRMED->"user_tap_on_game_overlay"
                    WbShapeStatus.REJECTED->"user_rejected"
                    WbShapeStatus.SKIPPED->"user_skipped"
                    else->null
                }
                require(if(provenance==null)item.isNull("review_provenance")else item.getString("review_provenance")==provenance)
                val r=WbShapeRecord(shape,status,item.getLong("first_seen_ms"),
                    item.getLong("last_seen_ms"),item.getLong("distinct_full_tray_observations"),
                    if(item.isNull("reviewed_at_ms"))null else item.getLong("reviewed_at_ms"),
                    if(item.isNull("presented_at_ms"))null else item.getLong("presented_at_ms"),item.optLong("candidate_observations",0L))
                require(r.valid&&r.observedBatches<=total&&map.put(shape.id,r)==null)
            }
            require(if(total==0L)map.values.all{it.observedBatches==0L} else map.values.any{it.observedBatches>0L})
            return WbShapeLedger(packageId,last,total,map.toMap())
        }
    }
}
