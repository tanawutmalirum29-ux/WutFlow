package com.wutflow.app.pool

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import org.json.JSONObject

/** Independent signed data-only profile. Unknown IDs are rejected rather
 * than silently ignored; a new solver operation still needs a new engine. */
internal object PoolFormulaChannel {
    const val MIN_APP=179
    const val ENGINE="wp-formula-v1"
    const val MAX_BYTES=8192
    data class Pack(val version:String,val values:Map<String,Double>,val digest:String) {
        fun apply(base:Model):Model=merge(base,values).copy(formulaVersion=version)
        fun json()=JSONObject().put("version",version).put("digest",digest)
            .put("values",JSONObject(values))
    }
    private fun keys(o:JSONObject,set:Set<String>)=require(o.keys().asSequence().toSet()==set)
    fun values(o:JSONObject,complete:Boolean=false):Map<String,Double> {
        if(complete)keys(o,PoolParameter.writable.map{it.id}.toSet())
        require(o.length()<=PoolParameter.writable.size)
        return o.keys().asSequence().associateWith { id ->
            val n=o.get(id)
            require(n is Number)
            val v=n.toDouble()
            val p=PoolParameter.lookup(id)
            require(p.normalize(v).toBits()==v.toBits())
            v
        }
    }
    fun merge(base:Model,values:Map<String,Double>):Model {
        var m=base
        for((id,v) in values)m=PoolParameter.lookup(id).edit(m,v)
        return m
    }
    fun discover(raw:ByteArray,appCode:Int):String {
        require(raw.size in 1..2048)
        val o=JSONObject(raw.decodeToString())
        keys(o,setOf("game_id","schema","engine","version","min_app_version_code"))
        require(o.get("game_id")=="pool" && o.get("schema")==1 && o.get("engine")==ENGINE)
        val code=o.get("min_app_version_code");require(code is Int && code in MIN_APP..appCode)
        return o.getString("version").also{require(PoolRelease.validVersion(it))}
    }
    fun verify(version:String,manifest:ByteArray,sig:ByteArray,key:ByteArray,payload:ByteArray,appCode:Int):Pack {
        require(PoolRelease.validVersion(version) && manifest.size in 1..2048 && sig.size in 1..256 && payload.size in 1..MAX_BYTES)
        val verifier=Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)))
        verifier.update(manifest);require(verifier.verify(sig))
        val m=JSONObject(manifest.decodeToString())
        keys(m,setOf("game_id","schema","engine","version","min_app_version_code","payload"))
        val index=JSONObject(m.toString()).apply{remove("payload")}
        require(discover(index.toString().encodeToByteArray(),appCode)==version)
        val entry=m.getJSONObject("payload");keys(entry,setOf("bytes","sha256"))
        val digest=PoolRelease.digest(payload)
        require(entry.get("bytes")==payload.size && entry.getString("sha256")==digest)
        val p=JSONObject(payload.decodeToString())
        keys(p,setOf("game_id","schema","engine","version","values"))
        require(p.get("game_id")=="pool" && p.get("schema")==1 && p.get("engine")==ENGINE && p.getString("version")==version)
        return Pack(version,values(p.getJSONObject("values"),complete=true),digest)
    }
    fun restore(o:JSONObject):Pack {
        keys(o,setOf("version","digest","values"))
        val v=o.getString("version");val hash=o.getString("digest")
        require(PoolRelease.validVersion(v) && hash.matches(Regex("[a-f0-9]{64}")))
        return Pack(v,values(o.getJSONObject("values"),complete=true),hash)
    }
    /** Editing only one key never freezes all the inherited signed values. */
    fun deviceEdits(old:Map<String,Double>,base:Model,edited:Model):Map<String,Double> =
        old + PoolParameter.writable.filter { it.value(base).toBits()!=it.value(edited).toBits() }
            .associate { it.id to it.value(edited) }
}
