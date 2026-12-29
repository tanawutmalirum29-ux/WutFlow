package com.wutflow.app.pool

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import org.json.JSONObject

/** Independent signed data-only channel. A WF manifest can never be interpreted as WP. */
internal object PoolRelease {
    const val MIN_APP=52
    private val versionPattern=Regex("(0|[1-9][0-9]{0,4})([.](0|[1-9][0-9]{0,4})){2}")
    private val digestPattern=Regex("[a-f0-9]{64}")
    fun validVersion(value:String)=value.matches(versionPattern)
    fun newer(candidate:String,installed:String):Boolean {
        require(validVersion(candidate) && validVersion(installed))
        val a=candidate.split('.').map(String::toInt)
        val b=installed.split('.').map(String::toInt)
        return (0..2).firstOrNull{a[it]!=b[it]}?.let{a[it]>b[it]} ?: false
    }
    fun digest(raw:ByteArray)=MessageDigest.getInstance("SHA-256").digest(raw)
        .joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun keys(data:JSONObject,vararg names:String) {
        require(data.keys().asSequence().toSet()==names.toSet())
    }
    private fun int(data:JSONObject,name:String):Int {
        val value=data.get(name)
        require(value is Int)
        return value
    }
    fun discover(raw:ByteArray,appCode:Int):String {
        require(raw.size in 1..1024)
        val json=JSONObject(raw.decodeToString())
        keys(json,"game_id","schema","version","min_app_version_code")
        require(json.getString("game_id")=="pool" && int(json,"schema")==1 &&
            int(json,"min_app_version_code") in MIN_APP..appCode)
        return json.getString("version").also{require(validVersion(it))}
    }

    data class Verified(val model:Model,val sha256:String)
    fun verify(version:String,raw:ByteArray,sig:ByteArray,key:ByteArray,model:ByteArray,appCode:Int):Verified {
        require(validVersion(version) && raw.size in 1..4096 && sig.size in 1..256 && model.size in 1..4096)
        val verifier=Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)))
        verifier.update(raw)
        require(verifier.verify(sig))
        val m=JSONObject(raw.decodeToString())
        keys(m,"game_id","schema","kind","version","min_app_version_code","model")
        require(m.getString("game_id")=="pool" && int(m,"schema")==1 &&
            m.getString("kind")=="pool-physics-model" && m.getString("version")==version &&
            int(m,"min_app_version_code") in MIN_APP..appCode)
        val entry=m.getJSONObject("model")
        keys(entry,"bytes","sha256")
        val hash=entry.getString("sha256")
        require(hash.matches(digestPattern) && hash==digest(model) && model.size==int(entry,"bytes"))
        val document=JSONObject(model.decodeToString())
        keys(document,"game_id","schema","version","coefficients")
        require(int(document,"schema")==1)
        val coefficients=document.getJSONArray("coefficients")
        require(coefficients.length()==5 && (0 until 5).all{coefficients.get(it) is Number})
        val parsed=parseModel(document)
        require(parsed.version==version)
        return Verified(parsed,hash)
    }
}
