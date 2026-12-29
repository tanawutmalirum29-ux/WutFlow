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
                            val engine: Embedder, val reviewed:List<VectorSample>?=null,
                            val proposals:ProposalWeights?=null,val layout:FarmLayoutTemplate?=null,
                            private val scanWorkers:Int=1, private val scanCacheBytes:Int=8*1024*1024) : AutoCloseable {
    private val scanEngine=lazy { ScreenInferencePool(engine,scanWorkers,scanCacheBytes) }
    val screenPool get()=scanEngine.value
    override fun close() {
        if(scanEngine.isInitialized())screenPool.close()
        engine.close()
    }
}

/** Only the signed manifest can choose the content hashes. GitHub supplies no URLs or code paths. */
internal class VisionReleases(private val context: Context,
    private val fixtureKey: ByteArray? = null, private val fixtureCache: File? = null,
    private val fetch: (String,Int,(InputStream,Boolean)->Unit)->Unit = VisionPacks.Companion::fetch) {
    init { require(fixtureKey==null || (BuildConfig.DEBUG && fixtureCache!=null)) }
    private val prefs = context.getSharedPreferences(if(fixtureCache!=null) "vision-release-fixture" else "vision-release",Context.MODE_PRIVATE)
    private val cache = (fixtureCache ?: File(context.filesDir,"vision-releases")).apply { mkdirs() }
    private val branch = if (BuildConfig.DEBUG && BuildConfig.APPLICATION_ID != "com.wutflow.app") "codex/smart-vision-040" else "main"
    private val base = "https://raw.githubusercontent.com/tanawutmalirum29-ux/WutFlow/$branch/wutflow-vision/"
    private val limits = mapOf("model.tflite" to 10_000_000,"LICENSE" to 100_000,
        "preprocessing.json" to 4096,"thresholds.json" to 4096,"objects.json" to 1_000_000,
        "labels.json" to 4_000_000,"embeddings.bin" to 2048*4*DIM)
    private val optionalLimits=mapOf("reviewed.wfai" to 10_000_000,"proposals.json" to 8192,"layout.json" to 32768)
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
    fun latest():String {
        val info=JSONObject(remote("latest-v5.json",1024).decodeToString())
        require(info.getInt("schema")==5 && info.getInt("min_app_version_code") in 34..BuildConfig.VERSION_CODE)
        return info.getString("version").also { require(it.matches(VERSION) && signerAsset(it)=="release-public-v3.der") }
    }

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
        val pinned = fixtureKey ?: context.assets.open(signerAsset(version)).use { it.readBytes() }
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pinned)))
        verifier.update(raw)
        require(verifier.verify(signature))
        val manifest = JSONObject(raw.decodeToString())
        require(manifest.getString("ai_version") == version)
        val database = manifest.getString("database_version").also { require(it.matches(VERSION)) }
        val key = ModelKey.parse(manifest.getJSONObject("model"))
        val inventory=manifest.getJSONObject("files")
        // Allow only data files understood by this APK. Future formats must require a new APK.
        require(inventory.keys().asSequence().toSet().let { it.containsAll(limits.keys) &&
            it.all { name -> name in limits || name in optionalLimits } })
        if(optionalLimits.keys.any { inventory.has(it) }) {
            require(listOf("reviewed.wfai","proposals.json").all { inventory.has(it) } &&
                manifest.getInt("min_app_version_code") in 15..BuildConfig.VERSION_CODE)
            if(inventory.has("layout.json")) require(manifest.getInt("min_app_version_code")>=16)
        } else if (manifest.has("min_app_version_code")) require(manifest.getInt("min_app_version_code")<=BuildConfig.VERSION_CODE)
        val files = (limits + optionalLimits.filterKeys { inventory.has(it) }).mapValues { (name,limit) ->
            val entry = manifest.getJSONObject("files").getJSONObject(name)
            val hash = entry.getString("sha256")
            val size = entry.getInt("bytes")
            require(hash.matches(Regex("[a-f0-9]{64}")) && size in 0..limit)
            when {
                hash == bundled.getJSONObject("files").optJSONObject(name)?.optString("sha256") -> asset(name)
                online -> download(prefix+name,hash,size)
                size == 0 -> byteArrayOf()
                else -> File(cache,hash).readBytes()
            }
        }
        Knowledge.checkFiles(manifest,files)
        val knowledge = Knowledge.decode(manifest,files)
        val reviewed=files["reviewed.wfai"]?.let { data -> Knowledge.read(data.inputStream(),key).also {
            require(it.isNotEmpty() && it.all { sample -> sample.label.state!="preview" &&
                (sample.label.category in setOf("animal","machine","building","crop","product") ||
                    manifest.getInt("min_app_version_code")>=34 && (SeedPickerKnowledge.isLabel(sample.label) || InventoryKnowledge.isLabel(sample.label))) })
        } }
        val proposals=files["proposals.json"]?.let { ProposalWeights.decode(it) }
        val layout=files["layout.json"]?.let { FarmLayoutTemplate.decode(it) }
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
        val engine=Embedder(buffer)
        try {
            // Reject corrupted/incompatible model before swapping the live interpreter.
            engine.extract(HarvestFrame(32,32,IntArray(32*32) { i -> (i*64513) and 0xffffff }))
            val am=context.getSystemService(android.app.ActivityManager::class.java)
            val info=android.app.ActivityManager.MemoryInfo()
            am?.getMemoryInfo(info)
            val heap=Runtime.getRuntime().maxMemory()
            val workers=ScanCapacity.workers(Runtime.getRuntime().availableProcessors(),heap,info.availMem,am?.isLowRamDevice==true)
            val cache=ScanCapacity.cacheBytes(heap,info.availMem)
            return VisionRelease(version,database,key,knowledge,thresholds,model.size,engine,reviewed,proposals,layout,workers,cache)
        } catch(e:Exception) { engine.close();throw e }
    }

    fun activate(version: String, remove: Boolean = false) {
        require(!remove || version == original)
        val old = current
        check(prefs.edit().putString("baseline",original).putString("current",version)
            .putString("previous",if (remove) original else old).commit())
        if (remove) cache.listFiles()?.forEach { it.delete() }
    }

    companion object {
        // Scope the old trust key to immutable legacy snapshots. New releases beginning at 1.6.3 use v3; older releases retain their original key.
        fun signerAsset(version: String): String {
            require(version.matches(VERSION))
            return when {
                version=="1.6.3" || newer(version,"1.6.3") -> "release-public-v3.der"
                version=="1.2.0" || newer(version,"1.2.0") -> "release-public-v2.der"
                else -> "release-public.der"
            }
        }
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
