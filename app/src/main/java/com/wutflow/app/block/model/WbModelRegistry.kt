package com.wutflow.app.block.model

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey

/**
 * Data-only, model-specific trust boundary. A production model is separate from
 * a candidate evaluation artifact. No key, URL, executable, or code is accepted
 * from an update. The caller supplies the APK-pinned owner release key and actual
 * runtime/profile/registry/rule fingerprints; absent trust means no OTA install.
 */
internal object WbModelFormat {
    const val SCHEMA = 1
    const val RUNTIME = 1
    const val KIND = "wb_weights"
    const val TYPE = "linear_board_features_v1"
    const val MAX_MANIFEST = 16_384
    const val MAX_SIGNATURE = 1_024
    const val MAX_WEIGHTS = 8_192
    const val MAX_ENVELOPE = MAX_MANIFEST + MAX_SIGNATURE + MAX_WEIGHTS + 64
    val features = listOf("empty_cells", "mobility_permille", "largest_empty_rectangle",
        "open_3x3_windows", "isolated_empty_cells", "empty_components", "line_readiness")
    val baselineWeights = features.zip(listOf(12,2,9,3,-20,-35,1)).toMap()
    val hashPattern = Regex("[a-f0-9]{64}")
    val identifier = Regex("[A-Za-z0-9_.-]{1,200}")
    fun sha256(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    fun objectOf(bytes:ByteArray):JSONObject=JSONObject(bytes.toString(Charsets.UTF_8))
    fun fields(o:JSONObject):Set<String> = o.keys().asSequence().toSet()
    fun string(o:JSONObject,key:String):String=(o.get(key) as? String) ?: error("Invalid string field: $key")
    fun integer(o:JSONObject,key:String):Int {
        val n=o.get(key)
        require(n is Int || n is Long){"Invalid integer field: $key"}
        val l=(n as Number).toLong()
        require(l in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()){"Integer field out of range: $key"}
        return l.toInt()
    }
    fun digest(o:JSONObject,key:String):String=string(o,key).also{require(hashPattern.matches(it))}
    fun id(o:JSONObject,key:String):String=string(o,key).also{require(identifier.matches(it))}
    fun signAlgorithm(key:PublicKey):String = when(key){
        is ECPublicKey -> {
            require(key.params.curve.field.fieldSize==256){"Only the pinned P-256 release key is allowed"}
            "SHA256withECDSA"
        }
        is RSAPublicKey -> {
            require(key.modulus.bitLength() in 2048..8192){"Invalid pinned RSA size"}
            "SHA256withRSA"
        }
        else -> error("Unsupported trusted release key")
    }
}
internal data class WbModelCompatibility(
    val profileId:String,val ruleSha256:String,val registrySha256:String,
    val runtime:Int=WbModelFormat.RUNTIME,val datasetSha256:String?=null
) {
    init{
        require(WbModelFormat.identifier.matches(profileId))
        require(WbModelFormat.hashPattern.matches(ruleSha256) && WbModelFormat.hashPattern.matches(registrySha256))
        require(runtime>0 && (datasetSha256==null || WbModelFormat.hashPattern.matches(datasetSha256)))
    }
}
internal data class WbModelManifest(
    val modelId:String,val version:Int,val compatibility:WbModelCompatibility,
    val runtimeMin:Int,val runtimeMax:Int,val datasetSha256:String,
    val benchmarkSha256:String,val weightsSha256:String,val weightsBytes:Int,val approvalId:String
)
internal data class WbModelPackage(val manifest:ByteArray,val signature:ByteArray,val weights:ByteArray) {
    init {
        require(manifest.size in 1..WbModelFormat.MAX_MANIFEST)
        require(signature.size in 1..WbModelFormat.MAX_SIGNATURE)
        require(weights.size in 1..WbModelFormat.MAX_WEIGHTS)
    }
    fun detachedCopy()=WbModelPackage(manifest.copyOf(),signature.copyOf(),weights.copyOf())
}
internal data class WbVerifiedModel(val manifest:WbModelManifest,val weights:Map<String,Int>)
internal class WbModelVerifier(private val trustedReleaseKey:PublicKey?) {
    /** Verify the exact signed UTF-8 bytes before considering any property. */
    fun verify(input:WbModelPackage,compatibility:WbModelCompatibility):WbVerifiedModel {
        val p=input.detachedCopy()
        val key=trustedReleaseKey ?: error("No trusted WB release key configured")
        val verifier=Signature.getInstance(WbModelFormat.signAlgorithm(key))
        verifier.initVerify(key);verifier.update(p.manifest)
        require(verifier.verify(p.signature)){"Invalid WB model signature"}
        with(WbModelFormat){
            val m=objectOf(p.manifest)
            val expected=setOf("schema","kind","model_type","model_id","model_version","runtime_min",
                "runtime_max","profile_id","rule_sha256","registry_sha256","dataset_sha256",
                "benchmark_sha256","weights_sha256","weights_bytes","status","approval_id")
            require(fields(m)==expected){"Unexpected WB manifest fields"}
            require(integer(m,"schema")==SCHEMA && string(m,"kind")==KIND && string(m,"model_type")==TYPE)
            // Candidate can never activate simply by winning a simulation.
            require(string(m,"status")=="production"){"Not an approved production model"}
            val version=integer(m,"model_version")
            val min=integer(m,"runtime_min");val max=integer(m,"runtime_max")
            require(version>0 && min>0 && max>=min && compatibility.runtime in min..max)
            require(id(m,"profile_id")==compatibility.profileId)
            require(digest(m,"rule_sha256")==compatibility.ruleSha256 && digest(m,"registry_sha256")==compatibility.registrySha256)
            require(compatibility.datasetSha256==null || digest(m,"dataset_sha256")==compatibility.datasetSha256)
            val size=integer(m,"weights_bytes")
            val hash=digest(m,"weights_sha256")
            require(size==p.weights.size && sha256(p.weights)==hash){"Weights integrity failure"}
            val w=objectOf(p.weights)
            require(fields(w)==setOf("schema","model_type","weights"))
            require(integer(w,"schema")==SCHEMA && string(w,"model_type")==TYPE)
            val weights=w.getJSONObject("weights")
            require(fields(weights)==features.toSet()){"Incompatible WB evaluator features"}
            val values=features.associateWith{integer(weights,it).also{v->require(v in -10_000..10_000)}}
            return WbVerifiedModel(WbModelManifest(id(m,"model_id"),version,compatibility,min,max,
                digest(m,"dataset_sha256"),digest(m,"benchmark_sha256"),hash,size,id(m,"approval_id")),values)
        }
    }
}

/**
 * One bounded atomic envelope contains active/previous bundles and highWater.
 * The version floor remains even after a rollback; an older network bundle
 * cannot be reactivated. Every read verifies the signed bundle anew against
 * current compatibility. Failed install/read never makes an untrusted model
 * usable; callers may continue with the built-in heuristic instead.
 *
 * Pass an app-private filesDir subdirectory, never a shared/external directory.
 * Synchronize through one registry instance per profile.
 */
internal class WbModelRegistry(private val path:File,private val verifier:WbModelVerifier) {
    private data class State(val highWater:Int,val active:WbModelPackage?,val previous:WbModelPackage?)
    sealed class InstallResult {
        data class Installed(val model:WbVerifiedModel):InstallResult()
        data class Rejected(val reason:String):InstallResult()
    }
    @Synchronized fun active(compat:WbModelCompatibility):WbVerifiedModel? =
        runCatching{read().active?.let{verifier.verify(it,compat)}}.getOrNull()
    @Synchronized fun install(candidate:WbModelPackage,compat:WbModelCompatibility):InstallResult=try{
        val packageCopy=candidate.detachedCopy()
        val verified=verifier.verify(packageCopy,compat)
        val state=read()
        require(verified.manifest.version>state.highWater){"Model version is not newer than the highest installed version"}
        val previous=state.active?.takeIf{runCatching{verifier.verify(it,compat)}.isSuccess}
            ?: state.previous?.takeIf{runCatching{verifier.verify(it,compat)}.isSuccess}
        commit(State(verified.manifest.version,packageCopy,previous))
        InstallResult.Installed(verified)
    }catch(e:Exception){InstallResult.Rejected(e.message?:"WB model update refused")}
    /** Rollback only to the verified local previous package, never to a server-selected older artifact. */
    @Synchronized fun rollback(compat:WbModelCompatibility):WbVerifiedModel?=runCatching{
        val state=read();val previous=state.previous?:return null
        val verified=verifier.verify(previous,compat)
        commit(State(state.highWater,previous,null));verified
    }.getOrNull()

    private fun read():State{
        if(!path.exists())return State(0,null,null)
        require(path.isFile && path.length() in 12L..((WbModelFormat.MAX_ENVELOPE*2+64).toLong())){"Corrupt WB registry; do not reset version floor"}
        val bytes=path.readBytes()
        DataInputStream(ByteArrayInputStream(bytes)).use{input->
            require(input.readInt()==MAGIC)
            val high=input.readInt()
            require(high>0)
            val active=readPackage(input);val previous=readPackage(input)
            require(input.available()==0 && active!=null)
            return State(high,active,previous)
        }
    }
    private fun readPackage(input:DataInputStream):WbModelPackage?{
        if(!input.readBoolean())return null
        fun part(max:Int):ByteArray{
            val n=input.readInt();require(n in 1..max && n<=input.available())
            return ByteArray(n).also{input.readFully(it)}
        }
        return WbModelPackage(part(WbModelFormat.MAX_MANIFEST),part(WbModelFormat.MAX_SIGNATURE),part(WbModelFormat.MAX_WEIGHTS))
    }
    private fun writePackage(output:DataOutputStream,p:WbModelPackage?){
        output.writeBoolean(p!=null);if(p==null)return
        listOf(p.manifest,p.signature,p.weights).forEach{output.writeInt(it.size);output.write(it)}
    }
    private fun commit(state:State){
        val bytes=ByteArrayOutputStream().also{buffer->
            DataOutputStream(buffer).use{output->
                output.writeInt(MAGIC);output.writeInt(state.highWater)
                writePackage(output,state.active);writePackage(output,state.previous)
            }
        }.toByteArray()
        val dir=path.absoluteFile.parentFile?:error("Missing WB registry parent")
        require(dir.isDirectory || dir.mkdirs())
        val tmp=File.createTempFile("wb-model-",".tmp",dir)
        try{
            FileOutputStream(tmp).use{stream->stream.write(bytes);stream.fd.sync()}
            // If atomic move is unsupported, reject the update rather than risk
            // a partially overwritten current/rollback bundle.
            Files.move(tmp.toPath(),path.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }finally{tmp.delete()}
    }
    private companion object{const val MAGIC=0x57424D31}
}
