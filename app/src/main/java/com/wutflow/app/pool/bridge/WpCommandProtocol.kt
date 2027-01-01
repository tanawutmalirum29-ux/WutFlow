package com.wutflow.app.pool.bridge

import org.json.JSONObject

internal object WpWire {
    const val VERSION = 1
    const val GAME = "pool"
    const val MAX_BYTES = 32_768
    const val MAX_TTL_MS = 30_000L
    val read = setOf("getStatus", "getSchema", "getProfile", "getComparison", "getBoard", "getPracticeAction", "getRecordingStatus")
    val edit = setOf("setParameters", "preview", "freezeSnapshot", "replayShot", "resetExperiment", "saveExperiment", "movePracticeBall", "aimPracticeCue", "setPracticePower", "startPracticeRecording", "stopPracticeRecording", "sendPracticeRecording")
    val commands = read + edit + "stop"
    fun id(value: String) = value.matches(Regex("[A-Za-z0-9._:-]{1,128}"))
}

internal data class WpCommand(
    val session: String, val device: String, val request: String,
    val action: String, val revision: Long, val expires: Long, val args: JSONObject
) {
    companion object {
        fun parse(raw: String): WpCommand {
            require(raw.toByteArray(Charsets.UTF_8).size <= WpWire.MAX_BYTES)
            StrictJson.check(raw)
            val j = JSONObject(raw)
            require(j.keys().asSequence().toSet() == setOf("version","gameId","sessionId","deviceId","requestId","command","expectedRevision","expiryMs","args"))
            if (integer(j, "version") != WpWire.VERSION.toLong()) throw WpFailure("UNSUPPORTED_VERSION")
            if (j.get("gameId") != WpWire.GAME) throw WpFailure("WRONG_GAME")
            fun id(k: String): String = (j.get(k) as? String)?.also { require(WpWire.id(it)) } ?: error("invalid id")
            val action = id("command")
            if (action !in WpWire.commands) throw WpFailure("UNSUPPORTED")
            val revision = integer(j, "expectedRevision")
            require(revision >= -1 && (revision >= 0 || action in WpWire.read || action=="stop"))
            return WpCommand(id("sessionId"), id("deviceId"), id("requestId"), action, revision,
                integer(j,"expiryMs"), j.getJSONObject("args"))
        }
        private fun integer(j:JSONObject,k:String):Long {
            val v=j.get(k)
            require(v is Int || v is Long)
            return (v as Number).toLong()
        }
    }
}

internal class WpFailure(val code:String): RuntimeException(code)
internal enum class WpScope { READ, EXPERIMENT }
internal data class WpReply(val code:String="OK", val revision:Long?=null, val data:JSONObject?=null) {
    fun json(request:String?=null)=JSONObject().put("version",WpWire.VERSION).put("gameId",WpWire.GAME)
        .put("requestId",request?:JSONObject.NULL).put("ok",code=="OK").put("status",code)
        .put("appliedRevision",revision?:JSONObject.NULL)
        .put("snapshotId",data?.opt("snapshotId")?:JSONObject.NULL).put("frameId",data?.opt("frameId")?:JSONObject.NULL)
        .put("result",data?:JSONObject.NULL)
}

/** Only the host-owned shared controller may compute or mutate WP state. */
internal interface WpLabController {
    fun revision():Long
    fun capabilities():Set<String>
    // Must be serialized with local edits, and check revision again at commit.
    fun execute(command:WpCommand):WpReply
    fun stopRemote(session:String) {}
}

internal data class WpGrant(val session:String,val device:String,val scope:WpScope,val until:Long,val generation:Long)
internal class WpCommandBridge(
    private val wall:()->Long,
    private val monotonic:()->Long,
    private val controller:()->WpLabController?,
    private val schema:()->JSONObject,
    private val onRevoked:(String)->Unit={}
) {
    private var generation=0L
    private var grant:WpGrant?=null
    private val consumed=HashSet<String>()
    @Synchronized fun grant(session:String,device:String,scope:WpScope):WpGrant {
        require(WpWire.id(session)&&WpWire.id(device))
        revoke()
        return WpGrant(session,device,scope,monotonic()+30*60_000L,++generation).also{grant=it}
    }
    @Synchronized fun current():WpGrant? {
        if(grant?.let{monotonic()>=it.until}==true) revoke()
        return grant
    }
    /** Cancel pending work on an interrupted transport, keep consent and anti-replay history for reconnect. */
    @Synchronized fun disconnected(expectedGeneration:Long) {
        val g=current()?:return
        if(g.generation==expectedGeneration)runCatching{controller()?.stopRemote(g.session)}
    }
    @Synchronized fun revoke() {
        val old=grant
        grant=null; consumed.clear()
        if(old!=null){ runCatching { controller()?.stopRemote(old.session) }; onRevoked(old.session) }
    }
    /** leaseChecked is the signed host's live peer-grant check, not a JSON claim.
     * Generation binds authorization to this exact owner consent. */
    @Synchronized fun execute(command:WpCommand,leaseChecked:Boolean,expectedGeneration:Long):WpReply {
        val g=current()?:return WpReply("NOT_AUTHORIZED")
        if(!leaseChecked || g.generation!=expectedGeneration || command.session!=g.session || command.device!=g.device)
            return WpReply("NOT_AUTHORIZED")
        val now=wall()
        if(command.expires<=now || command.expires-now>WpWire.MAX_TTL_MS) return WpReply("EXPIRED")
        if(command.action in WpWire.edit && g.scope!=WpScope.EXPERIMENT) return WpReply("READ_ONLY")
        if(consumed.contains(command.request)) return WpReply("DUPLICATE_REQUEST")
        if(consumed.size>=16_384) return WpReply("BUSY")
        consumed.add(command.request)
        if(command.action in setOf("getStatus","getSchema","stop")&&command.args.length()!=0)return WpReply("INVALID_PARAMETERS")
        if(command.action=="stop"){ revoke(); return WpReply(data=JSONObject().put("remoteStopped",true)) }
        val c=controller()
        if(command.action=="getStatus") return WpReply(revision=c?.revision(),data=JSONObject()
            .put("ready",c!=null).put("scope",g.scope.name).put("sessionId",g.session).put("deviceId",g.device)
            .put("capabilities",org.json.JSONArray((setOf("getStatus","getSchema","stop")+(c?.capabilities()?:emptySet())).filter{g.scope==WpScope.EXPERIMENT||it !in WpWire.edit}.sorted())))
        if(command.action=="getSchema") return WpReply(revision=c?.revision(),data=schema())
        if(c==null) return WpReply("NOT_READY")
        if(command.action !in c.capabilities()) return WpReply("NOT_READY",c.revision())
        return try { c.execute(command) }
        catch(e:WpFailure){WpReply(e.code,c.revision())}
        catch(e:IllegalArgumentException){WpReply("INVALID_PARAMETERS",c.revision())}
        catch(e:org.json.JSONException){WpReply("INVALID_PARAMETERS",c.revision())}
        catch(e:Exception){WpReply("CONTROLLER_ERROR",c.revision())}
    }
}

/** org.json permits legacy syntax. Validate strict JSON first, including
 * duplicate keys, trailing bytes, bounded depth and standard numbers. */
private class StrictJson(private val s:String) {
    private var i=0
    private fun ws(){while(i<s.length && s[i] in " \t\r\n")i++}
    private fun take(c:Char):Boolean{ws();if(i<s.length&&s[i]==c){i++;return true};return false}
    private fun str():String {
        ws();val start=i;require(i<s.length&&s[i++]=='"')
        while(i<s.length){val c=s[i++];require(c.code>=32);if(c=='"') return JSONObject("{\"v\":${s.substring(start,i)}}").getString("v")
            if(c=='\\'){require(i<s.length);val e=s[i++];require(e in "\"\\/bfnrtu");if(e=='u'){repeat(4){require(i<s.length&&s[i++].digitToIntOrNull(16)!=null)}}}}
        error("unterminated string")
    }
    private fun value(d:Int){require(d<=16);ws();require(i<s.length)
        when(s[i]){
            '{'->{i++;val keys=HashSet<String>();if(!take('}')){do{require(keys.add(str()));require(take(':'));value(d+1)}while(take(','));require(take('}'))}}
            '['->{i++;if(!take(']')){do{value(d+1)}while(take(','));require(take(']'))}}
            '"'->{str()}
            't','f','n'->{val word=when(s[i]){'t'->"true";'f'->"false";else->"null"};require(s.startsWith(word,i));i+=word.length}
            else->{val m=number.find(s,i);require(m!=null&&m.range.first==i);i=m.range.last+1}
        }
    }
    companion object {
        private val number=Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
        fun check(s:String){val p=StrictJson(s);p.value(0);p.ws();require(p.i==s.length)}
    }
}
