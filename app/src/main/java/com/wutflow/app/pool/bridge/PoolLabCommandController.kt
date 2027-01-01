package com.wutflow.app.pool.bridge

import com.wutflow.app.pool.*
import org.json.JSONArray
import org.json.JSONObject

/** Phase 02 owns the one live lab and installs this adapter with its own
 * PoolLiveLab and persistence callback. Do not create a second lab in IPC.
 * Phase 02/03 may supply the same controller's real snapshot/replay handler. */
internal class PoolLabCommandController(
    private val lab:PoolLiveLab,
    private val save:(PoolPhysicsProfile)->Unit,
    private val extension:WpLabExtension?=null,
    private val edit:(Map<String,Double>)->PoolPhysicsProfile=lab::edit,
    private val reset:()->Unit=lab::reset,
    private val changed:()->Unit={}
):WpLabController {
    override fun revision()=lab.commandRevision()
    override fun capabilities()=setOf("getProfile","setParameters","resetExperiment","saveExperiment")+
        (extension?.capabilities()?:emptySet()).intersect(setOf("preview","freezeSnapshot","replayShot","getComparison","getBoard","movePracticeBall","aimPracticeCue","setPracticePower","getPracticeAction","getRecordingStatus","startPracticeRecording","stopPracticeRecording","sendPracticeRecording"))
    override fun execute(command:WpCommand):WpReply = synchronized(lab) {
        val revision=revision()
        if(command.revision!=-1L && command.revision!=revision) return@synchronized WpReply("STALE_REVISION",revision)
        if(command.action in WpWire.edit && command.revision!=revision) return@synchronized WpReply("STALE_REVISION",revision)
        val data=when(command.action){
            "getProfile" -> { require(command.args.length()==0); profileJson(lab.snapshot().profile) }
            "setParameters" -> {
                require(command.args.keys().asSequence().toSet()==setOf("parameters"))
                val values=command.args.getJSONObject("parameters")
                require(values.length() in 1..PoolParameter.writable.size)
                // Validate every key/value before changing the immutable selected profile.
                val edits=values.keys().asSequence().associateWith { id ->
                    val value=values.get(id); require(value is Number)
                    PoolParameter.lookup(id).normalize(value.toDouble())
                }
                profileJson(edit(edits)).also { changed() }
            }
            "resetExperiment" -> { require(command.args.length()==0); reset();profileJson(lab.snapshot().profile).also { changed() } }
            "saveExperiment" -> {
                require(command.args.length()==0)
                val p=lab.snapshot().profile
                if(p.origin!=PhysicsOrigin.EXPERIMENT)return@synchronized WpReply("NOT_READY",revision)
                save(p);changed() // SQLite saveAgainst checks the currently active base; exceptions are not ACKed.
                profileJson(p)
            }
            else -> return@synchronized extension?.takeIf{command.action in it.capabilities()}
                ?.execute(command,lab.snapshot(),revision)?:WpReply("NOT_READY",revision)
        }
        WpReply(revision=revision(),data=data)
    }
    override fun stopRemote(session:String){extension?.stopRemote(session)}
    companion object {
        fun schema():JSONObject=JSONObject().put("schema",1).put("dynamics","wp-play-v1")
            .put("parameters",JSONArray(PoolParameter.entries.map { p -> JSONObject().put("id",p.id)
                .put("group",p.group.name).put("type",p.type.name).put("unit",p.unit)
                .put("baseline",p.baseline).put("editable",p.editable)
                .put("min",p.range?.start?:JSONObject.NULL).put("max",p.range?.endInclusive?:JSONObject.NULL) }))
        fun profileJson(p:PoolPhysicsProfile)=JSONObject().put("schema",p.schema).put("appCode",p.appCode)
            .put("model",p.model.version).put("dynamics",p.dynamics).put("origin",p.origin.name)
            .put("profileRevision",p.revision).put("digest",p.digest).put("baseDigest",p.baseDigest?:JSONObject.NULL)
            .put("parameters",JSONObject().apply { for(item in PoolParameter.entries) put(item.id,p.value(item.id)) })
    }
}

/** Integration seam, not replay implementation. Return actual result with
 * snapshot/frame IDs, or NOT_READY/UNSUPPORTED. Never fire or inject input.
 * Local UI and bridge should share the same instance and revision boundary.
 * Extension must complete bounded work; long work runs in Phase 02/03's
 * worker, with expiry/cancellation checked at its own commit boundary. */
internal interface WpLabExtension {
    fun capabilities():Set<String>
    fun execute(command:WpCommand,snapshot:PoolPhysicsSnapshot,revision:Long):WpReply
    fun stopRemote(session:String)
}
