package com.wutflow.app.pool.bridge

import com.wutflow.app.pool.*
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Connect the already-owned local lab to its private replay journal.
 * A Binder reply never waits for image delivery or performs a gesture.
 * Replay is one bounded read-only worker job; polling returns its real result. */
internal class WpCombinedLabExtension(
    private val edits:PoolLiveEdits,
    private val preview:(Long)->JSONObject?,
    private val freeze:(Boolean)->JSONObject?,
    private val stopPreview:()->Unit,
    private val index:()->org.json.JSONArray,
    private val replay:(String,PoolPhysicsProfile)->JSONObject?,
    private val board:()->JSONObject?={null},
    private val practice:((WpCommand,Long)->WpReply)?=null,
    private val stopPractice:(String)->Unit={}
):WpLabExtension {
    private val worker=Executors.newSingleThreadExecutor()
    private data class Work(val session:String,val shot:String,val revision:Long,val expires:Long,val token:Long)
    private data class Completed(val work:Work,val value:JSONObject)
    private var generation=0L
    private var pending:Work?=null
    private var future:Future<*>?=null
    private var completed:Completed?=null
    private var closed=false
    override fun capabilities()=setOf("preview","freezeSnapshot","replayShot","getComparison","getBoard")+
        if(practice!=null)setOf("movePracticeBall","aimPracticeCue","setPracticePower","getPracticeAction")else emptySet()
    override fun execute(command:WpCommand,snapshot:PoolPhysicsSnapshot,revision:Long):WpReply=synchronized(this) {
        if(closed)return@synchronized WpReply("NOT_READY",revision)
        when(command.action) {
            "movePracticeBall","aimPracticeCue","setPracticePower","getPracticeAction" -> practice?.invoke(command,revision)?:WpReply("NOT_READY",revision)
            "getBoard" -> {
                require(command.args.length()==0)
                board()?.let{bounded(it,revision)}?:WpReply("NOT_READY",revision)
            }
            "preview" -> {
                require(command.args.length()==0)
                val data=preview(revision)
                if(data==null)WpReply("NOT_READY",revision) else bounded(data,revision)
            }
            "freezeSnapshot" -> {
                require(command.args.keys().asSequence().all { it=="frozen" })
                val value=if(command.args.has("frozen"))command.args.get("frozen") as? Boolean
                    ?:throw IllegalArgumentException("frozen") else true
                freeze(value)?.let { WpReply(revision=revision,data=it) } ?: WpReply("NOT_READY",revision)
            }
            "replayShot" -> {
                val shot=shotId(command)
                val existing=completed?.takeIf { it.work.session==command.session&&it.work.shot==shot&&it.work.revision==revision }
                if(existing!=null)return@synchronized bounded(existing.value,revision)
                if(pending!=null)return@synchronized WpReply("BUSY",revision)
                val work=Work(command.session,shot,revision,command.expires,++generation)
                pending=work
                future=worker.submit {
                    val value=runCatching { replay(shot,snapshot.profile) }.getOrNull()
                    // Do not acquire the lab monitor while holding this lock:
                    // command execute already holds it in the opposite order.
                    val current=edits.revision()
                    synchronized(this) {
                        if(pending==work) {
                            pending=null;future=null
                            if(!closed&&generation==work.token&&current==work.revision&&System.currentTimeMillis()<work.expires) {
                                completed=Completed(work,value?:JSONObject().put("status","MISSING_OR_UNREADABLE_SHOT").put("shot_id",shot))
                            }
                        }
                    }
                }
                WpReply("NOT_READY",revision,JSONObject().put("queued",true).put("shotId",shot))
            }
            "getComparison" -> {
                if(command.args.length()==0) WpReply(revision=revision,data=JSONObject().put("shots",index()))
                else {
                    val shot=shotId(command)
                    val result=completed?.takeIf { it.work.session==command.session&&it.work.shot==shot&&it.work.revision==revision }
                    if(result==null)WpReply("NOT_READY",revision) else bounded(result.value,revision)
                }
            }
            else -> WpReply("UNSUPPORTED",revision)
        }
    }
    private fun shotId(c:WpCommand):String {
        require(c.args.keys().asSequence().toSet()==setOf("shotId"))
        return (c.args.get("shotId") as? String)?.also { require(WpWire.id(it)) } ?:throw IllegalArgumentException("shotId")
    }
    private fun bounded(value:JSONObject,revision:Long):WpReply {
        // Replay metadata uses the stored schema's snake-case IDs.
        // Expose the exact same IDs in the wire ACK, never fabricate them.
        val payload=JSONObject(value.toString()).apply {
            if(!has("frameId")&&has("frame_id"))put("frameId",get("frame_id"))
            if(!has("snapshotId")&&has("input_sha256"))put("snapshotId",get("input_sha256"))
        }
        if(payload.toString().toByteArray().size<=192*1024)return WpReply(revision=revision,data=payload)
        // Binder transaction budget. Keep precise metrics but explicitly omit
        // large traces instead of clipping a trajectory and labeling it complete.
        val copy=payload
        copy.remove("original");copy.remove("original_recorded")
        for(k in listOf("a","b"))copy.optJSONObject(k)?.remove("trace")
        copy.optJSONObject("observed")?.apply { remove("path");remove("segments") }
        copy.put("traceOmitted",true)
        return if(copy.toString().toByteArray().size<=192*1024)WpReply(revision=revision,data=copy)
        else WpReply("NOT_READY",revision,JSONObject().put("reason","REPLY_TOO_LARGE"))
    }
    @Synchronized override fun stopRemote(session:String) {
        if(pending?.session==session){generation++;pending=null;future?.cancel(true);future=null}
        if(completed?.work?.session==session)completed=null
        stopPractice(session)
        stopPreview()
    }
    @Synchronized fun close(){closed=true;generation++;pending=null;completed=null;future?.cancel(true);worker.shutdownNow();stopPreview()}
}
