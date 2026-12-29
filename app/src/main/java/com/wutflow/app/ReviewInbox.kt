package com.wutflow.app

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** No account, login or GitHub credentials on the device. Only opted-in, confirmed crops
 * enter the fixed write-only relay; the owner reviews them privately before signed releases. */
internal class ReviewInbox(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("review-relay-v1",Context.MODE_PRIVATE)
    // Remove obsolete stored GitHub credentials from 0.7.1; keep local review samples.
    init { app.getSharedPreferences("review-inbox-v1",Context.MODE_PRIVATE).edit()
        .remove("repo").remove("token").remove("iv").apply() }
    companion object {
        internal const val RELAY="https://wutflow-learning-inbox.tanawutmalirum29.workers.dev/v1/submit"
        private const val MAX=1_500_000
        private val gate=Any()
        fun payload(row:Personal,key:ModelKey,version:String):ByteArray {
            require(row.reviewedPhoto && version.matches(VERSION))
            val image=requireNotNull(row.image).inputStream().use { it.limited(1_118_000) }
            val sample=row.sample
            return JSONObject().put("schema",1).put("confirmed",true).put("ai_version",version)
                .put("model",key.json()).put("label",sample.label.json()).put("quality",sample.quality)
                .put("embedding_le_f32",Base64.encodeToString(sample.vector.bytes(),Base64.NO_WRAP))
                .put("crop_png",Base64.encodeToString(image,Base64.NO_WRAP)).put("crop_sha256",image.sha256())
                .toString().toByteArray(Charsets.UTF_8).also { require(it.size<=MAX) }
        }
        fun accepted(hash:String,code:Int,body:String):Boolean=runCatching {
            if(code !in listOf(200,201))return false
            val reply=JSONObject(body)
            reply.getBoolean("accepted") && reply.getString("sha256")==hash && reply.getString("status") in listOf("queued","stored")
        }.getOrDefault(false)
        internal fun send(body:ByteArray,pool:Boolean=false):Boolean {
            val hash=body.sha256()
            val conn=(URL(if(pool) RELAY.removeSuffix("/submit")+"/pool/submit" else RELAY).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects=false;connectTimeout=12_000;readTimeout=15_000;requestMethod="POST"
                setRequestProperty("User-Agent","WutFlow-review-relay");setRequestProperty("Accept","application/json")
                setRequestProperty("Content-Type","application/json");setRequestProperty("Idempotency-Key",hash)
                doOutput=true;setFixedLengthStreamingMode(body.size)
            }
            try {
                conn.outputStream.use{it.write(body)}
                val code=conn.responseCode
                val reply=(if(code in 200..299)conn.inputStream else conn.errorStream)?.use{it.limited(4096)}?.decodeToString().orEmpty()
                check(accepted(hash,code,reply)) { if(code==429)"คลังเต็มโควตาวันนี้ • เก็บในเครื่องไว้" else "คลังยังไม่รับข้อมูล (HTTP $code)" }
                return true
            } finally {conn.disconnect()}
        }
    }
    fun enabled():Boolean=prefs.getBoolean("consent",false)
    fun setEnabled(value:Boolean) = synchronized(gate) { check(prefs.edit().putBoolean("consent",value).commit()) }
    private fun receipt(row:Personal)="queued/"+row.instance
    fun count(rows:List<Personal>):Pair<Int,Int> {
        val approved=rows.filter{it.reviewedPhoto}
        return approved.size to approved.count{prefs.contains(receipt(it))}
    }
    fun sync(rows:List<Personal>,key:ModelKey,version:String):Int = synchronized(gate) {
        if(!enabled())return 0
        val pending=rows.filter{it.reviewedPhoto && !prefs.contains(receipt(it))}
        var sent=0
        for(row in pending.take(20)) {
            if(!enabled())break
            val body=payload(row,key,version)
            if(send(body)){check(prefs.edit().putBoolean(receipt(row),true).commit());sent++}
        }
        sent
    }
}
