package com.wutflow.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import org.json.JSONObject

internal class VisionRelease(val version: String, val database: String, val key: ModelKey,
                            val global: Knowledge, val thresholds: Thresholds, val bytes: Int,
                            val engine: Embedder) : AutoCloseable {
    override fun close() = engine.close()
}

/** Only the signed manifest can choose the content hashes. GitHub supplies no URLs or code paths. */
internal class VisionReleases(private val context: Context,
    private val fetch: (String,Int,(InputStream,Boolean)->Unit)->Unit = VisionPacks.Companion::fetch) {
    private val prefs = context.getSharedPreferences("vision-release",Context.MODE_PRIVATE)
    private val cache = File(context.filesDir,"vision-releases").apply { mkdirs() }
    private val branch = if (BuildConfig.DEBUG && BuildConfig.APPLICATION_ID != "com.wutflow.app") "codex/smart-vision-040" else "main"
    private val base = "https://raw.githubusercontent.com/tanawutmalirum29-ux/WutFlow/$branch/wutflow-vision/"
    private val limits = mapOf("model.tflite" to 10_000_000,"LICENSE" to 100_000,
        "preprocessing.json" to 4096,"thresholds.json" to 4096,"objects.json" to 1_000_000,
        "labels.json" to 4_000_000,"embeddings.bin" to 2048*4*DIM)
    private fun asset(name: String) = context.assets.open("vision/$name").use { it.readBytes() }
    private val bundled by lazy { JSONObject(asset("manifest.json").decodeToString()) }
    val original get() = bundled.getString("ai_version")
    val current get(): String {
        val stored = prefs.getString("current",null) ?: return original
        // A newer APK may ship a newer baseline. Do not silently pin an older download.
        return if (prefs.getString("baseline",null) != original && newer(original,stored)) original else stored
    }
    val previous get() = prefs.getString("previous",null) ?: original

    private fun remote(path: String, limit: Int): ByteArray {
        var data: ByteArray? = null
        fetch(base+path,0) { stream,_ -> data = stream.limited(limit) }
        return requireNotNull(data)
    }
    fun latest() = JSONObject(remote("latest.json",1024).decodeToString()).getString("version")
        .also { require(it.matches(VERSION)) }

    private fun download(path: String, hash: String, size: Int): ByteArray {
        val target = File(cache,hash)
        if (target.isFile && target.length() == size.toLong()) {
            val bytes = target.readBytes()
            if (bytes.sha256() == hash) return bytes
        }
        val temp = File(cache,"$hash.part")
        if (temp.length() >= size) temp.delete()
        if (size == 0) return byteArrayOf()
        fetch(base+path,temp.length().toInt()) { stream,append ->
            FileOutputStream(temp,append).use { output ->
                var received = temp.length()
                val buffer = ByteArray(32768)
                while (true) {
                    check(!Thread.currentThread().isInterrupted)
                    val n = stream.read(buffer)
                    if (n < 0) break
                    received += n
                    require(received <= size)
                    output.write(buffer,0,n)
                }
            }
        }
        require(temp.length() == size.toLong())
        val data = temp.readBytes()
        if (data.sha256() != hash) { temp.delete(); error("SHA-256") }
        check(temp.renameTo(target))
        return data
    }

    fun open(version: String, online: Boolean = false): VisionRelease {
        require(version.matches(VERSION))
        val prefix = "releases/$version/"
        fun header(name: String, limit: Int): ByteArray = when {
            version == original -> asset(name)
            online -> remote(prefix+name,limit)
            else -> File(cache,"$version-$name").readBytes()
        }
        val raw = header("manifest.json",16384)
        val signature = header("manifest.sig",256)
        val pinned = context.assets.open("release-public.der").use { it.readBytes() }
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pinned)))
        verifier.update(raw)
        require(verifier.verify(signature))
        val manifest = JSONObject(raw.decodeToString())
        require(manifest.getString("ai_version") == version)
        val database = manifest.getString("database_version").also { require(it.matches(VERSION)) }
        val key = ModelKey.parse(manifest.getJSONObject("model"))
        val files = limits.mapValues { (name,limit) ->
            val entry = manifest.getJSONObject("files").getJSONObject(name)
            val hash = entry.getString("sha256")
            val size = entry.getInt("bytes")
            require(hash.matches(Regex("[a-f0-9]{64}")) && size in 0..limit)
            when {
                hash == bundled.getJSONObject("files").getJSONObject(name).getString("sha256") -> asset(name)
                online -> download(prefix+name,hash,size)
                size == 0 -> byteArrayOf()
                else -> File(cache,hash).readBytes()
            }
        }
        Knowledge.checkFiles(manifest,files)
        val knowledge = Knowledge.decode(manifest,files)
        val model = files.getValue("model.tflite")
        require(key.checksum == model.sha256())
        val pre = JSONObject(files.getValue("preprocessing.json").decodeToString())
        require(pre.getString("version") == PREPROCESS && pre.getString("resize") == "nearest-half-pixel" &&
            pre.getString("color") == "RGB" && pre.getString("normalize") == "L2" &&
            pre.getString("in_graph") == "x/127.5-1" && pre.getString("pooling") == "global_average")
        val t = JSONObject(files.getValue("thresholds.json").decodeToString())
        val thresholds = Thresholds(t.getDouble("high"),t.getDouble("medium"),t.getDouble("margin"))
        if (online && version != original) {
            // Version numbers are immutable, including across rollback and retry.
            for ((name,data) in mapOf("manifest.json" to raw,"manifest.sig" to signature)) {
                val target = File(cache,"$version-$name")
                if (target.isFile) require(target.readBytes().contentEquals(data))
                else {
                    val tmp = File(cache,"$version-$name.tmp")
                    tmp.writeBytes(data)
                    check(tmp.renameTo(target))
                }
            }
        }
        val buffer = ByteBuffer.allocateDirect(model.size).order(ByteOrder.nativeOrder())
        buffer.put(model).rewind()
        return VisionRelease(version,database,key,knowledge,thresholds,model.size,Embedder(buffer))
    }

    fun activate(version: String, remove: Boolean = false) {
        require(!remove || version == original)
        val old = current
        check(prefs.edit().putString("baseline",original).putString("current",version)
            .putString("previous",if (remove) original else old).commit())
        if (remove) cache.listFiles()?.forEach { it.delete() }
    }

    companion object {
        fun newer(candidate: String, current: String): Boolean {
            require(candidate.matches(VERSION) && current.matches(VERSION))
            val before = current.split('.')
            for ((i,part) in candidate.split('.').withIndex()) {
                val diff = part.toInt()-before[i].toInt()
                if (diff != 0) return diff > 0
            }
            return false
        }
    }
}
