package com.wutflow.app.block.control

import com.wutflow.app.block.model.WbModelFormat
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

/** Actual accepted screen observations and a *unique inferred* action.
 * The action and clear masks are hypotheses, not independent observations of
 * the user's touch. Neither a match nor a model-produced move is promoted to
 * a verified rule automatically. No score, full screenshot or private text.
 */
internal data class WbTransition(
    val session:String,val before:WbLiveFrame,val after:WbLiveFrame,
    val slot:Int,val mask:String,val x:Int,val y:Int,val result:WbControlResult,
    val refillObserved:Boolean,val provenance:String="inferred_unique_rule_match",val includeEvidence:Boolean=false
){
    fun evidenceParts():Map<String,ByteArray>{
        if(!includeEvidence)return emptyMap()
        val a=before.evidenceImage?.png()?:return emptyMap();val afterImage=if(after.feedback!=null)after.evidenceImage?.withFeedback(after.feedback)else after.evidenceImage
        val b=afterImage?.png()?:return emptyMap()
        return mapOf("before" to a,"after" to b)
    }
    fun record(parts:Map<String,ByteArray> = emptyMap()):JSONObject {
        fun tray(f:WbLiveFrame)=JSONArray().also{a->f.masks()!!.forEach{a.put(it?:JSONObject.NULL)}}
        return JSONObject().put("schema",1).put("game_id","wb").put("source","real")
            .put("review_status","needs_validation").put("provenance",provenance)
            .put("session_id",session).put("profile_id",before.profileId)
            .put("game_package",before.target.geometry.packageId)
            .put("geometry_sha256",before.target.geometrySha256)
            .put("before",WbControlRule.hex(before.board!!)).put("after",WbControlRule.hex(after.board!!))
            .put("before_tray",tray(before)).put("after_tray",tray(after))
            .put("before_capture_sha256",before.captureSha256).put("after_capture_sha256",after.captureSha256)
            .put("before_stamp_ms",before.capturedAtMs).put("after_stamp_ms",after.capturedAtMs)
            .put("slot",slot).put("mask",mask).put("x",x).put("y",y)
            .put("candidate_cleared_rows_mask",result.rows).put("candidate_cleared_cols_mask",result.columns)
            .put("row_count",Integer.bitCount(result.rows)).put("col_count",Integer.bitCount(result.columns))
            .put("refill_observed",refillObserved)
            .put("candidate_after_placement",WbControlRule.hex(result.beforeClear)).also{record->
                parts.forEach{(part,bytes)->record.put("${part}_evidence_sha256",WbModelFormat.sha256(bytes))}
                researchAnnotation(before,after,parts.isNotEmpty(),slot,x,y)?.let{record.put("research",it)}
            }
    }
}
/** Optional immutable score-research annotation. Scores remain image-only.
 * A recommendation is generated for the current read state, not proof of ghost visibility or touch. */
private fun researchAnnotation(before:WbLiveFrame,after:WbLiveFrame,hasImages:Boolean,
    actualSlot:Int?=null,actualX:Int?=null,actualY:Int?=null):JSONObject?{
    val advice=before.advice
    if(advice==null&&!before.scoreContext&&!after.scoreContext)return null
    val r=JSONObject().put("score_layout",if(hasImages&&before.scoreContext&&after.scoreContext)"score_board_tray" else "none")
        .put("feedback_in_after",hasImages&&after.feedback!=null)
        .put("before_score_pixels_stable",hasImages&&before.scoreContext&&before.scoreStable)
        .put("after_score_pixels_stable",hasImages&&after.scoreContext&&after.scoreStable)
    if(advice!=null){
        val mask=before.masks()?.getOrNull(advice.slot)
        val legal=mask?.let{WbControlShape.parse(it)}?.let{shape->before.board?.let{WbControlRule.apply(it,shape,advice.x,advice.y)}}
        if(legal!=null&&legal.board==advice.expectedBoard){
            val matched=if(actualSlot==null)JSONObject.NULL else advice.slot==actualSlot&&advice.x==actualX&&advice.y==actualY
            r.put("recommendation",JSONObject().put("slot",advice.slot).put("x",advice.x).put("y",advice.y)
                .put("expected_board",WbControlRule.hex(advice.expectedBoard)).put("matched_observed",matched))
        }
    }
    return r
}
internal fun interface WbTransitionSink { fun append(transition:WbTransition):Boolean }

/**
 * Observe only adjacent, complete readable candidate slot states. One removed piece and
 * unchanged remaining slots (or last piece -> observed new full tray), and
 * exactly one legal placement that matches the actual subsequent board.
 * Frames crossing an unauthorized window/capture gap or ambiguous missing
 * piece are not labelled. Duplicate/equivalent frames do not append.
 */
internal class WbObserveTransitions(private val session:String,
    private val isValidMask:(String)->Boolean,private val sink:WbTransitionSink,
    private val discrepancySink:((JSONObject,Map<String,ByteArray>)->Boolean)?=null){
    private var before:WbLiveFrame?=null
    private var hadGap=false
    private val samples=mutableMapOf<String,Int>()
    private var transitions=0
    private var tightTransitions=0
    private data class PendingScore(val transition:WbTransition,val category:String,val tight:Boolean,val initialAfterMs:Long)
    private var pendingScore:PendingScore?=null
    private fun commit(t:WbTransition,category:String,tight:Boolean):WbTransition?{
        if(!sink.append(t))return null
        transitions++;if(tight)tightTransitions++
        if(t.includeEvidence&&t.before.evidenceImage!=null&&t.after.evidenceImage!=null){
            samples[category]=(samples[category]?:0)+1;if(t.refillObserved)samples["refill"]=(samples["refill"]?:0)+1
        }
        return t
    }
    private fun flushScore():WbTransition?{
        val p=pendingScore?:return null;pendingScore=null
        return commit(p.transition,p.category,p.tight)
    }
    fun invalidate(){flushScore();before=null;hadGap=false}
    /** For short animations retain previous stable frame. A loss of capture,
     * window or unreliable vision discards continuity, not just time.
     */
    fun gap(){flushScore();hadGap=true}
    fun observe(frame:WbLiveFrame,nowMs:Long):WbTransition?{
        if(!frame.usable(nowMs)){gap();return null}
        val masks=frame.masks()
        if(masks==null || masks.filterNotNull().any{!isValidMask(it)}){gap();return null}
        var flushed:WbTransition?=null
        pendingScore?.let{p->
            val after=p.transition.after
            val same=frame.target==after.target&&frame.profileId==after.profileId&&frame.board==after.board&&frame.masks()==after.masks()
            if(same&&frame.capturedAtMs>after.capturedAtMs&&frame.capturedAtMs-p.initialAfterMs<=2500L){
                val newest=frame.copy(feedback=after.feedback?:frame.feedback)
                pendingScore=p.copy(transition=p.transition.copy(after=newest))
                if(newest.scoreStable||frame.capturedAtMs-p.initialAfterMs>=2200L)flushed=flushScore()
            }else flushed=flushScore()
        }
        val old=before
        if(old!=null&&hadGap&&old.target==frame.target&&old.profileId==frame.profileId&&old.advice!=null&&frame.capturedAtMs-old.capturedAtMs in 1L..12_000L&&(old.board!=frame.board||old.masks()!=masks)){
            val advised=old.advice
            val mask=old.masks()?.getOrNull(advised.slot)
            if(mask!=null)discrepancy(old,frame,advised.slot,mask,false,"unresolved_advice_change")
        }
        if(old==null || hadGap || old.target!=frame.target || old.profileId!=frame.profileId ||
            old.rotationToUpright!=frame.rotationToUpright || frame.capturedAtMs<=old.capturedAtMs ||
            frame.capturedAtMs-old.capturedAtMs>12_000){
            before=frame;hadGap=false;return null
        }
        if(old.masks()==masks && old.board==frame.board){before=frame.copy(advice=frame.advice?:old.advice);return flushed}
        before=frame
        val prior=old.masks()!!
        val available=prior.count{it!=null}
        val removed=prior.indices.filter{prior[it]!=null && masks[it]==null}
        val refill=available==1 && masks.all{it!=null}
        val slot=when{
            refill->prior.indexOfFirst{it!=null}
            removed.size==1 && prior.indices.all{it==removed[0] || prior[it]==masks[it]}->removed[0]
            else->{
                val advised=old.advice;val mask=advised?.let{prior.getOrNull(it.slot)}
                if(advised!=null&&mask!=null)discrepancy(old,frame,advised.slot,mask,false,"unresolved_advice_change")
                return null
            }
        }
        val mask=prior[slot]?:return null
        val shape=WbControlShape.parse(mask)?:return null
        var found:Triple<Int,Int,WbControlResult>?=null
        for(y in 0..8-shape.height)for(x in 0..8-shape.width){
            val result=WbControlRule.apply(old.board!!,shape,x,y)?:continue
            if(result.board!=frame.board)continue
            if(found!=null){discrepancy(old,frame,slot,mask,refill,"ambiguous_placement");return null}
            found=Triple(x,y,result)
        }
        val (x,y,result)=found?:run{discrepancy(old,frame,slot,mask,refill,"no_rule_match");return null}
        val category=when{result.rows!=0 && result.columns!=0->"cross";result.rows!=0->"row";result.columns!=0->"column";else->"normal"}
        val tight=java.lang.Long.bitCount(old.board!!)>=28 || java.lang.Long.bitCount(frame.board!!)>=28
        val empty=frame.board==0L
        val select=old.advice!=null || (samples[category]?:0)<5 || refill && (samples["refill"]?:0)<5 ||
            empty || (tight && tightTransitions%6==0) || transitions%24==0
        val transition=WbTransition(session,old,frame,slot,mask,x,y,result,refill,includeEvidence=select)
        // Allow the visible score to settle on the same already verified
        // terminal board. On the next move, timeout or gap, save the last raw
        // image rather than claiming a final score or losing the event.
        if(select&&old.scoreContext&&frame.scoreContext&&!frame.scoreStable){
            pendingScore=PendingScore(transition,category,tight,frame.capturedAtMs)
            return flushed
        }
        return commit(transition,category,tight)?:flushed
    }
    private fun discrepancy(before:WbLiveFrame,after:WbLiveFrame,slot:Int,mask:String,refill:Boolean,reason:String){
        val append=discrepancySink?:return
        fun tray(f:WbLiveFrame)=JSONArray().also{a->f.masks()!!.forEach{a.put(it?:JSONObject.NULL)}}
        val r=JSONObject().put("schema",1).put("game_id","wb").put("source","real")
            .put("review_status","needs_validation").put("provenance","observed_transition_discrepancy")
            .put("session_id",session).put("profile_id",before.profileId).put("game_package",before.target.geometry.packageId)
            .put("geometry_sha256",before.target.geometrySha256).put("before",WbControlRule.hex(before.board!!))
            .put("after",WbControlRule.hex(after.board!!)).put("before_tray",tray(before)).put("after_tray",tray(after))
            .put("before_capture_sha256",before.captureSha256).put("after_capture_sha256",after.captureSha256)
            .put("before_stamp_ms",before.capturedAtMs).put("after_stamp_ms",after.capturedAtMs)
            .put("slot",slot).put("mask",mask).put("refill_observed",refill).put("reason",reason)
        val selected=before.advice!=null||(samples[reason]?:0)<3
        val a=if(selected)before.evidenceImage?.png()else null
        val afterImage=if(after.feedback!=null)after.evidenceImage?.withFeedback(after.feedback)else after.evidenceImage
        val b=if(selected)afterImage?.png()else null
        val images=if(a!=null && b!=null)mapOf("before" to a,"after" to b) else emptyMap()
        images.forEach{(k,v)->r.put("${k}_evidence_sha256",WbModelFormat.sha256(v))}
        researchAnnotation(before,after,images.isNotEmpty())?.let{r.put("research",it)}
        if(append(r,images) && images.isNotEmpty())samples[reason]=(samples[reason]?:0)+1
    }
}

/** Immutable app-private files for durable offline retry. Bounded; quota
 * failure is visible to the caller (never delete unsent evidence). Only
 * acknowledged files may be removed by an explicit matching-ID ack later.
 */
internal class WbTransitionStore(private val directory:File,private val maxRecords:Int=5000,private val onEvidenceBudget:()->Unit={}):WbTransitionSink {
    internal data class Pending(val evidenceSha256:String,val payload:ByteArray,val images:Map<String,ByteArray>)
    init{require(maxRecords in 1..50_000)}
    @Synchronized override fun append(transition:WbTransition):Boolean=runCatching{
        require(transition.before.origin==WbFrameOrigin.REAL_SCREEN && transition.after.origin==WbFrameOrigin.REAL_SCREEN)
        val images=transition.evidenceParts()
        return appendRecord(transition.record(images),images)
    }.getOrDefault(false)
    @Synchronized fun appendRecord(record:JSONObject,images:Map<String,ByteArray> = emptyMap(),requireEvidence:Boolean=false):Boolean=runCatching{
        require(!requireEvidence||images.isNotEmpty())
        val validParts=setOf("before","after","capture","ui")
        require(images.keys.all{it in validParts} && images.all{(k,v)->v.size in 1..65_536 && record.optString("${k}_evidence_sha256")==WbModelFormat.sha256(v)})
        require(validParts.all{k->record.has("${k}_evidence_sha256")==images.containsKey(k)})
        val bytes=record.toString().toByteArray(Charsets.UTF_8);require(bytes.size in 1..4096)
        val id=WbModelFormat.sha256(bytes)
        require(directory.isDirectory || directory.mkdirs())
        val name=File(directory,"$id.json")
        if(name.exists())return name.isFile && name.length()==bytes.size.toLong() && name.readBytes().contentEquals(bytes) &&
            images.all{(part,p)->val f=imageFile(directory,id,part);f.isFile && f.length()==p.size.toLong() && f.readBytes().contentEquals(p)}
        // Only exact acknowledged local copies may roll out of the bounded
        // cache. Pending events and Cloud evidence are never deleted here.
        trimAcknowledged(maxRecords-1,512-images.size)
        val existing=directory.listFiles()?.count{it.name.matches(Regex("[a-f0-9]{64}[.]json"))}?:0
        val archive=File(directory,"acknowledged").listFiles()?.count{it.name.matches(Regex("[a-f0-9]{64}[.]json"))}?:0
        if(existing+archive>=maxRecords){onEvidenceBudget();return false}
        val archiveDir=File(directory,"acknowledged")
        val countImages=listOf(directory,archiveDir).sumOf{d->d.listFiles()?.count{it.name.matches(Regex("[a-f0-9]{64}[.](before|after|capture|ui)[.]png"))}?:0}
        if(images.isNotEmpty() && countImages+images.size>512){
            // Keep candidate metadata if image budget is exhausted, with no
            // false evidence references. Owner may export/expand local budget.
            onEvidenceBudget()
            if(requireEvidence||record.optString("provenance")=="observed_tray_snapshot")return false
            val noImages=JSONObject(record.toString())
            images.keys.forEach{noImages.remove("${it}_evidence_sha256")}
            noImages.optJSONObject("research")?.put("score_layout","none")?.put("feedback_in_after",false)?.put("before_score_pixels_stable",false)?.put("after_score_pixels_stable",false)
            return appendRecord(noImages)
        }
        val created=mutableListOf<File>()
        try{
            for((part,png) in images){val file=imageFile(directory,id,part);writeAtomic(file,png);created+=file}
            writeAtomic(name,bytes)
        }catch(e:Exception){created.forEach{it.delete()};throw e}
        true
    }.getOrDefault(false)
    private fun trimAcknowledged(recordLimit:Int,imageLimit:Int){
        val archive=File(directory,"acknowledged")
        val metadata=Regex("[a-f0-9]{64}[.]json")
        val photo=Regex("[a-f0-9]{64}[.](before|after|capture|ui)[.]png")
        val local=directory.listFiles().orEmpty();val sent=archive.listFiles().orEmpty()
        var events=local.count{metadata.matches(it.name)}+sent.count{metadata.matches(it.name)}
        var images=local.count{photo.matches(it.name)}+sent.count{photo.matches(it.name)}
        if(events<=recordLimit&&images<=imageLimit)return
        for(f in sent.filter{it.isFile&&metadata.matches(it.name)}.sortedBy{it.lastModified()}){
            if(events<=recordLimit&&images<=imageLimit)break
            val id=f.name.removeSuffix(".json")
            val payload=runCatching{f.readBytes()}.getOrNull()?:continue
            if(WbModelFormat.sha256(payload)!=id)continue
            val record=runCatching{JSONObject(payload.toString(Charsets.UTF_8))}.getOrNull()?:continue
            val parts=listOf("before","after","capture","ui").filter{record.has("${it}_evidence_sha256")}
            val files=parts.map{imageFile(archive,id,it)}
            if(files.zip(parts).any{(image,part)->!image.isFile||runCatching{WbModelFormat.sha256(image.readBytes())}.getOrNull()!=record.optString("${part}_evidence_sha256")})continue
            // Acknowledged metadata is immutable and proves the local receipt
            // escrow already checked the parent and every evidence-part ack.
            if(f.delete()){events--;files.forEach{if(it.delete())images--}}
        }
    }
    private fun imageFile(dir:File,id:String,part:String)=File(dir,"$id.$part.png")
    private fun writeAtomic(file:File,bytes:ByteArray){
        val tmp=File.createTempFile("wb-event-",".tmp",directory)
        try{FileOutputStream(tmp).use{it.write(bytes);it.fd.sync()};Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE)}
        finally{tmp.delete()}
    }
    @Synchronized fun pending(limit:Int=64,offset:Int=0):List<Pending>{
        require(limit in 1..256 && offset>=0)
        return directory.listFiles()?.filter{it.isFile && it.length() in 1..4096 &&
            it.name.matches(Regex("[a-f0-9]{64}[.]json"))}?.sortedBy{it.lastModified()}?.drop(offset)?.take(limit)?.mapNotNull{f->
            val bytes=runCatching{f.readBytes()}.getOrNull()?:return@mapNotNull null
            val hash=WbModelFormat.sha256(bytes)
            val record=runCatching{JSONObject(bytes.toString(Charsets.UTF_8))}.getOrNull()?:return@mapNotNull null
            val images=linkedMapOf<String,ByteArray>()
            for(part in listOf("before","after","capture","ui")){
                val ref=record.optString("${part}_evidence_sha256");if(ref.isEmpty())continue
                val local=imageFile(directory,hash,part)
                val image=if(local.exists())local else imageFile(File(directory,"acknowledged"),hash,part)
                if(!image.isFile || image.length() !in 1..65_536)return@mapNotNull null
                val png=image.readBytes();if(WbModelFormat.sha256(png)!=ref)return@mapNotNull null
                images[part]=png
            }
            Pending(hash,bytes,images).takeIf{f.name=="$hash.json"}
        }.orEmpty()
    }
    /** A sync adapter calls only after authenticated successful exact-ID ack.
     * Do not silently delete local evidence: caller may retain local archive.
     */
    @Synchronized fun acknowledge(id:String,confirmedOwnerAck:String):Boolean{
        if(id!=confirmedOwnerAck || !WbModelFormat.hashPattern.matches(id))return false
        val f=File(directory,"$id.json")
        val valid=f.isFile && f.length() in 1..8192 && WbModelFormat.sha256(f.readBytes())==id
        if(!valid)return false
        val sent=File(directory,"acknowledged")
        if(!sent.isDirectory && !sent.mkdirs())return false
        return runCatching{
            // Keep a single immutable event together in archive. Idempotent
            // recovery if a prior move was interrupted.
            for(part in listOf("before","after","capture","ui")){
                val image=imageFile(directory,id,part)
                if(image.exists())Files.move(image.toPath(),imageFile(sent,id,part).toPath(),StandardCopyOption.ATOMIC_MOVE)
            }
            Files.move(f.toPath(),File(sent,f.name).toPath(),StandardCopyOption.ATOMIC_MOVE);true
        }.getOrDefault(false)
    }
}

/** A complete observed tray, using the existing observed_full_tray wire
 * contract. Full-board photo mode is an explicit per-session choice and
 * requires the actual cropped PNG; metadata alone never counts as a photo.
 * Two stable accepted frames are required by WbResearchFrameGate upstream.
 * A changed full tuple without an observed partial state can be captured as
 * a candidate, but must not assert continuity or a witnessed refill.
 */
internal class WbObservedBatches(private val session:String,private val validMask:(String)->Boolean,
    private val append:(JSONObject,Map<String,ByteArray>)->Boolean,
    private val captureEveryBatch:Boolean=false,private val onPhotoSaved:()->Unit={},private val onPhotoFailed:()->Unit={}) {
    private data class Full(val profile:String,val board:Long,val masks:List<String?>)
    private var lastFull:Full?=null
    private var target:WbLiveTarget?=null
    private var hadPriorBatch=false
    private var sawPartial=false
    private var sequence=0
    private var newest=0L
    private var gap=false
    // Window/permission interruption discards partial continuity. Remember the
    // last exact full state so a returning unchanged screen cannot duplicate.
    fun invalidate(){target=null;sawPartial=false;gap=true}
    // A missed read during this same authorized screen may follow an already
    // witnessed partial tray. Retain it but do not claim uninterrupted play.
    fun gap(){if(captureEveryBatch)gap=true else invalidate()}
    fun observe(frame:WbLiveFrame,nowMs:Long):Boolean{
        if(!frame.usable(nowMs))return false
        val masks=frame.masks()?:return false
        if(masks.filterNotNull().any{!validMask(it)})return false
        if(target!=frame.target){
            // A window change is a new continuity segment, not a refill.
            gap=hadPriorBatch;target=frame.target;sawPartial=false
        }
        if(frame.capturedAtMs<=newest)return false
        newest=frame.capturedAtMs
        if(masks.any{it==null}){if(hadPriorBatch)sawPartial=true;return false}
        val board=frame.board!!
        val full=Full(frame.profileId,board,masks)
        if(captureEveryBatch){
            // A full line is an unsettled board under this game's known
            // line-clear hypothesis: do not save a clearing animation.
            if(WbControlRule.alreadyFullLine(board))return false
            if(hadPriorBatch&&!sawPartial){
                val previous=lastFull
                if(previous==full)return false
                // Even if a short partial interval was missed, a distinctly
                // changed board AND full mask tuple is a new usable candidate.
                // Isolated shape/board disagreement without a gap is not.
                if(!gap&&(previous==null||previous.board==board||previous.masks==masks))return false
            }
        }else if(hadPriorBatch && !sawPartial && !gap)return false
        val batch=JSONObject().put("schema",1).put("game_id","wb").put("source","real")
            .put("review_status","needs_validation").put("provenance","observed_full_tray")
            .put("session_id",session).put("profile_id",frame.profileId).put("game_package",frame.target.geometry.packageId)
            .put("geometry_sha256",frame.target.geometrySha256).put("sequence",sequence)
            .put("continuity",!gap && (sequence==0 || sawPartial))
            .put("board",WbControlRule.hex(board)).put("masks",JSONArray(masks))
            .put("capture_sha256",frame.captureSha256).put("stamp_ms",frame.capturedAtMs)
        val occupied=java.lang.Long.bitCount(board)
        val selected=captureEveryBatch || sequence<5 || occupied==0 || (occupied>=28 && sequence%4==0) || sequence%12==0
        val images=if(selected)frame.evidenceImage?.png()?.let{mapOf("capture" to it)}.orEmpty() else emptyMap()
        if(captureEveryBatch&&images.isEmpty()){onPhotoFailed();return false}
        images.forEach{(k,v)->batch.put("${k}_evidence_sha256",WbModelFormat.sha256(v))}
        if(!append(batch,images)){if(captureEveryBatch)onPhotoFailed();return false}
        sequence++;sawPartial=false;gap=false;hadPriorBatch=true;lastFull=full
        if(captureEveryBatch)onPhotoSaved()
        return true
    }
}

/** A positive UI detector must bind a matched verified game-over template
 * to the same current frame. Neither an empty solver plan nor max score
 * implies that the game actually showed game-over. The local approved
 * template allowlist defaults empty until genuine device evidence exists.
 */
internal data class WbGameOverTemplateMatch(val templateSha256:String,val regionSha256:String,val captureSha256:String,val uiEvidencePng:ByteArray?=null)
internal class WbGameOverEvidence(private val session:String,private val approvedTemplateDigests:Set<String> = emptySet(),
    private val confirmedMask:(String)->Boolean,private val append:(JSONObject,Map<String,ByteArray>)->Boolean){
    private var lastCapture:String?=null
    fun observe(frame:WbLiveFrame,match:WbGameOverTemplateMatch?,nowMs:Long):Boolean{
        if(frame.surface!=WbSurface.GAME_OVER || !frame.validCapture(nowMs) || match==null ||
            match.captureSha256!=frame.captureSha256 || match.templateSha256 !in approvedTemplateDigests ||
            !WbModelFormat.hashPattern.matches(match.templateSha256) || !WbModelFormat.hashPattern.matches(match.regionSha256) ||
            lastCapture==frame.captureSha256)return false
        // Board + remaining tray must be reliably readable in this very
        // screenshot. Never substitute a pre-popup cached board or tray.
        val remaining=frame.masks()?.filterNotNull()?.takeIf{it.isNotEmpty() && it.all(confirmedMask)}?:return false
        val board=frame.board!!
        val legal=remaining.any{mask->
            val shape=WbControlShape.parse(mask)?:return false
            (0..8-shape.height).any{y->(0..8-shape.width).any{x->WbControlRule.apply(board,shape,x,y)!=null}}
        }
        val record=JSONObject().put("schema",1).put("game_id","wb").put("source","real")
            .put("review_status","needs_validation").put("provenance","observed_game_over")
            .put("session_id",session).put("profile_id",frame.profileId).put("game_package",frame.target.geometry.packageId)
            .put("geometry_sha256",frame.target.geometrySha256).put("board",WbControlRule.hex(board))
            .put("remaining_masks",JSONArray(remaining)).put("capture_sha256",frame.captureSha256)
            .put("stamp_ms",frame.capturedAtMs).put("ui_proof_type","verified_template")
            .put("ui_template_sha256",match.templateSha256).put("ui_region_sha256",match.regionSha256)
            .put("candidate_has_legal_move",legal)
        val boardTray=frame.evidenceImage?.png()
        val ui=match.uiEvidencePng?.takeIf{it.size in 1..65_536}
        val images=if(boardTray!=null && ui!=null)mapOf("capture" to boardTray,"ui" to ui) else emptyMap()
        images.forEach{(k,v)->record.put("${k}_evidence_sha256",WbModelFormat.sha256(v))}
        if(!append(record,images))return false
        lastCapture=frame.captureSha256;return true
    }
}
