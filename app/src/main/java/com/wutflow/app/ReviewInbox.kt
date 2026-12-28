package com.wutflow.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Private owner-controlled inbox. Uploads only deliberately confirmed cropped examples.
 * No background screen capture, public repository, hardcoded token, or unsigned AI activation. */
internal class ReviewInbox(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("review-inbox-v1",Context.MODE_PRIVATE)
    class Config(val repo:String,val token:String) {
        init { require(validRepo(repo) && token.length in 20..255 && token.none { it.isWhitespace() || it.isISOControl() }) }
    }
    companion object {
        private const val ALIAS="wutflow-review-inbox-v1"
        private const val MAX=3_000_000
        private val gate=Any()
        fun validRepo(repo:String)=repo.matches(Regex("[A-Za-z0-9-]{1,39}/[A-Za-z0-9_.-]{1,100}")) &&
            repo.substringAfter('/') !in listOf(".","..") && !repo.equals("tanawutmalirum29-ux/WutFlow",true)
        fun payload(row:Personal,key:ModelKey,version:String):ByteArray {
            require(row.reviewedPhoto && version.matches(VERSION))
            val image=requireNotNull(row.image).inputStream().use { it.limited(2_000_000) }
            val sample=row.sample
            return JSONObject().put("schema",1).put("confirmed",true).put("ai_version",version)
                .put("model",key.json()).put("label",sample.label.json()).put("quality",sample.quality)
                .put("embedding_le_f32",Base64.encodeToString(sample.vector.bytes(),Base64.NO_WRAP))
                .put("crop_png",Base64.encodeToString(image,Base64.NO_WRAP)).put("crop_sha256",image.sha256())
                .toString().toByteArray(Charsets.UTF_8).also { require(it.size <= MAX) }
        }
    }
    private fun key():SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (ks.getKey(ALIAS,null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
            .apply { init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()) }.generateKey()
    }
    fun config():Config? = runCatching {
        val repo=prefs.getString("repo",null) ?: return null
        val box=Base64.decode(prefs.getString("token",null),Base64.NO_WRAP)
        val iv=Base64.decode(prefs.getString("iv",null),Base64.NO_WRAP)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,iv)) }
        Config(repo,String(cipher.doFinal(box),Charsets.UTF_8))
    }.getOrNull()
    fun connect(c:Config) = synchronized(gate) {
        verifyPrivate(c)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,key()) }
        val box=cipher.doFinal(c.token.toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("repo",c.repo).putString("token",Base64.encodeToString(box,Base64.NO_WRAP))
            .putString("iv",Base64.encodeToString(cipher.iv,Base64.NO_WRAP)).commit())
    }
    fun disconnect() = synchronized(gate) { prefs.edit().remove("repo").remove("token").remove("iv").commit() }
    private fun receipt(c:Config,row:Personal)= "sent/"+c.repo.lowercase()+"/"+row.instance
    fun count(rows:List<Personal>):Pair<Int,Int> {
        val c=config(); val approved=rows.filter { it.reviewedPhoto }
        return approved.size to (if(c==null) 0 else approved.count { prefs.contains(receipt(c,it)) })
    }
    private data class Response(val code:Int,val body:ByteArray)
    private fun request(c:Config,path:String,method:String="GET",data:ByteArray?=null,raw:Boolean=false):Response {
        val conn=(URL("https://api.github.com/repos/${c.repo}$path").openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects=false;connectTimeout=12_000;readTimeout=15_000;requestMethod=method
            setRequestProperty("Authorization","Bearer ${c.token}");setRequestProperty("Accept",if(raw) "application/vnd.github.raw+json" else "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version","2022-11-28");setRequestProperty("User-Agent","WutFlow-review-inbox")
        }
        try {
            if(data!=null) { conn.doOutput=true;conn.setFixedLengthStreamingMode(data.size);conn.setRequestProperty("Content-Type","application/json");conn.outputStream.use { it.write(data) } }
            val code=conn.responseCode
            val body=(if(code in 200..299) conn.inputStream else conn.errorStream)?.use { it.limited(MAX*2) } ?: byteArrayOf()
            return Response(code,body)
        } finally { conn.disconnect() }
    }
    private fun verifyPrivate(c:Config) {
        val r=request(c,"")
        check(r.code==200) { "เชื่อมคลังไม่ได้ (HTTP ${r.code})" }
        val meta=JSONObject(r.body.decodeToString())
        require(meta.getBoolean("private") && meta.optString("visibility")=="private" && meta.getString("full_name").equals(c.repo,true)) {
            "ต้องเป็น repository ส่วนตัว (Private) เท่านั้น"
        }
        require(meta.optJSONObject("permissions")?.optBoolean("push")==true) { "ต้องอนุญาต Contents: Read and write" }
    }
    fun sync(rows:List<Personal>,key:ModelKey,version:String):Int = synchronized(gate) {
        val c=config() ?: return 0
        val pending=rows.filter { it.reviewedPhoto && !prefs.contains(receipt(c,it)) }
        if(pending.isEmpty()) return 0
        verifyPrivate(c)
        var sent=0
        for(row in pending.take(20)) {
            val body=payload(row,key,version)
            val path="/contents/review-inbox/${body.sha256()}.json"
            val upload=JSONObject().put("message","Add confirmed WutFlow learning example")
                .put("content",Base64.encodeToString(body,Base64.NO_WRAP)).toString().toByteArray()
            val response=request(c,path,"PUT",upload)
            if (response.code!=201) {
                // Interrupted prior uploads are idempotent: verify same content before marking sent.
                val existing=request(c,path,raw=true)
                check(existing.code==200 && existing.body.contentEquals(body)) {
                    "ส่งคลังไม่สำเร็จ (HTTP ${response.code})"
                }
            }
            check(prefs.edit().putBoolean(receipt(c,row),true).commit());sent++
        }
        sent
    }
}
