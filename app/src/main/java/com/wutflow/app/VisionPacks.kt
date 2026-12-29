package com.wutflow.app

import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private val PACK_ID = Regex("[a-z][a-z0-9_]{0,31}\\.[a-z0-9_-]{1,48}")
private fun String.shortText() = apply { require(length in 1..70 && none(Char::isISOControl)) }

// Signed packs and older personal samples keep their original names on disk.
private fun displayName(id:String,th:String,en:String,thai:Boolean) = when {
    id == BakeryEvidence.ID -> if(thai) Place.BAKERY.th else Place.BAKERY.en
    id.startsWith("review.inventory_") -> if(thai) th.removeSuffix("ในยุ้งฉาง") else en.removePrefix("Inventory ").replaceFirstChar { it.uppercase() }
    !thai -> en
    id == "machine.sugar_mill" -> "เครื่องคั้นอ้อย"
    id == "machine.dairy" -> "โรงผลิตนม"
    id == "building.silo" -> "ยุ้งฉาง"
    else -> th
}

internal data class Identity(val id: String,val th: String,val en: String,val category: String,
                             val kind: Place,val states: List<String> = emptyList(),val state: String = "") {
    init {
        require(id.matches(PACK_ID) && states.size <= 24 && (state.isEmpty() || state in states))
        th.shortText(); en.shortText(); category.shortText()
        states.forEach { it.shortText() }
    }
    fun name(thai: Boolean) = displayName(id,th,en,thai)
    fun json(): JSONObject = JSONObject().put("id",id).put("name_th",th).put("name_en",en)
        .put("category",category).put("kind",kind.name).put("states",JSONArray(states)).put("state",state)
    companion object {
        fun parse(json: JSONObject): Identity {
            val states = json.getJSONArray("states")
            return Identity(json.getString("id"),json.getString("name_th"),json.getString("name_en"),
                json.getString("category"),Place.valueOf(json.getString("kind")),
                List(states.length()) { states.getString(it) },json.optString("state",""))
        }
        fun local(kind: Place) = Identity("local."+kind.name.lowercase(),kind.th,kind.en,"local",kind)
    }
}

internal data class AssetFile(val path: String,val role: String,val bytes: Int,val hash: String,val state: String)
internal data class GamePack(val id: String,val th: String,val en: String,val category: String,val version: Int,
                             val files: List<AssetFile>,val source: String) {
    val bytes = files.sumOf { it.bytes }
    fun name(thai: Boolean) = displayName(id,th,en,thai)
    companion object {
        fun parse(json: JSONObject): GamePack {
            val id = json.getString("id")
            val category = json.getString("category")
            require(id.matches(PACK_ID) && category in listOf("crop","animal","building","machine","ai","ui"))
            val version = json.getInt("version")
            val list = json.getJSONArray("files")
            require(version > 0 && list.length() in 1..48)
            val files = List(list.length()) { i ->
                val a = list.getJSONObject(i)
                val path = a.getString("path")
                val role = a.getString("role")
                val bytes = a.getInt("bytes")
                val hash = a.getString("sha256")
                require(path.matches(Regex("([a-zA-Z0-9_-]+/){1,5}[a-zA-Z0-9_-]+[.](json|png|webp|wfm|tflite)")) &&
                    path.length < 180 && hash.matches(Regex("[a-f0-9]{64}")))
                require(role in listOf("definition","identify","state","locate","model","classifier"))
                val limit = when (role) {
                    "model","definition" -> 68*1024
                    "classifier" -> 10*1024*1024
                    else -> 2*1024*1024
                }
                require(bytes in 1..limit)
                AssetFile(path,role,bytes,hash,a.optString("state","").take(64))
            }
            require(files.count { it.role == "definition" } == 1 && files.sumOf { it.bytes } == json.getInt("bytes"))
            return GamePack(id,json.getString("name_th").shortText(),json.getString("name_en").shortText(),category,version,files,json.toString())
        }
    }
}

/** The camera never calls refresh or install. Separate content-addressed files allow an interrupted
 * download to resume without changing the previously installed set or the private farm. */
internal class VisionPacks(filesDir: File,private val branch: String = "main",
                           private val download: (String,Int,(InputStream,Boolean)->Unit)->Unit = ::fetch) {
    private val root = File(filesDir,"vision-v1").apply { mkdirs() }
    private val catalog = File(root,"manifest.json")
    private val installed = File(root,"installed").apply { mkdirs() }
    private val blobs = File(root,"files").apply { mkdirs() }
    private val base = "https://raw.githubusercontent.com/tanawutmalirum29-ux/WutFlow/$branch/vision-library/hayday/"
    fun file(asset: AssetFile) = File(blobs,asset.hash)
    private fun commit(file: File,text: String) {
        val tmp = File.createTempFile("pack-",".tmp",root)
        try { tmp.writeText(text); check(tmp.renameTo(file)) } finally { tmp.delete() }
    }
    private fun parse(text: String): List<GamePack> {
        val json = JSONObject(text)
        require(json.getInt("schema") == 1)
        val list = json.getJSONArray("items")
        require(list.length() in 1..512)
        val result = List(list.length()) { GamePack.parse(list.getJSONObject(it)) }
        require(result.distinctBy { it.id }.size == result.size)
        return result
    }
    fun refresh() {
        val buffer = ByteArrayOutputStream()
        download(base+"manifest.json",0) { stream,_ ->
            val b = ByteArray(8192)
            while (true) {
                val n = stream.read(b)
                if (n < 0) break
                require(buffer.size()+n <= 1024*1024)
                buffer.write(b,0,n)
            }
        }
        val data = buffer.toString("UTF-8")
        parse(data)
        commit(catalog,data)
    }
    fun available() = if (catalog.isFile) parse(catalog.readText()) else emptyList()
    fun local(): List<GamePack> = installed.listFiles().orEmpty().mapNotNull {
        runCatching { GamePack.parse(JSONObject(it.readText())) }.getOrNull()
    }.sortedBy { it.id }
    fun definition(pack: GamePack) = JSONObject(file(pack.files.single { it.role == "definition" }).readText())
    fun identity(pack: GamePack): Identity {
        val meta = definition(pack)
        return Identity.parse(meta).also {
            require(it.id == pack.id && it.category == pack.category && meta.getInt("version") == pack.version)
        }
    }
    fun models() = local().flatMap { pack ->
        pack.files.filter { it.role == "model" }.flatMap { file(it).inputStream().buffered().use(FarmModels::decode) }
    }.also { require(it.size <= 1024) }
    private fun valid(file: File,asset: AssetFile): Boolean {
        if (!file.isFile || file.length() != asset.bytes.toLong()) return false
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val b = ByteArray(32768)
            while (true) {
                val n = input.read(b)
                if (n < 0) break
                md.update(b,0,n)
            }
        }
        return md.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') } == asset.hash
    }
    fun install(pack: GamePack,progress: (Int)->Unit = {}) = synchronized(lock) {
        val prior = local().find { it.id == pack.id }
        require(prior == null || prior.version <= pack.version)
        var received = 0
        for (asset in pack.files) {
            val target = file(asset)
            if (!valid(target,asset)) {
                val part = File(blobs,asset.hash+".part")
                if (part.length() >= asset.bytes) part.delete()
                download(base+asset.path,part.length().toInt()) { stream,append ->
                    FileOutputStream(part,append).use { out ->
                        var total = part.length().toInt()
                        val b = ByteArray(32768)
                        while (true) {
                            check(!Thread.currentThread().isInterrupted)
                            val n = stream.read(b)
                            if (n < 0) break
                            total += n
                            require(total <= asset.bytes)
                            out.write(b,0,n)
                            progress(received+total)
                        }
                    }
                }
                check(part.length() == asset.bytes.toLong())
                if (!valid(part,asset)) { part.delete(); error("Checksum mismatch") }
                check(part.renameTo(target))
            }
            if (asset.role == "model") target.inputStream().buffered().use(FarmModels::decode)
            received += asset.bytes
        }
        identity(pack)
        if (pack.files.any { it.role == "classifier" }) {
            require(pack.category == "ai" && pack.files.count { it.role == "classifier" } == 1)
            require(local().none { p -> p.id != pack.id && p.files.any { it.role == "classifier" } })
            val labels = definition(pack).getJSONArray("labels")
            require(labels.length() in 2..256)
            repeat(labels.length()) { Identity.parse(labels.getJSONObject(it)) }
        }
        commit(File(installed,pack.id),pack.source)
        prior?.let { retire(it) }
    }
    fun remove(pack: GamePack) = synchronized(lock) {
        File(installed,pack.id).delete()
        retire(pack)
    }
    private fun retire(pack: GamePack) {
        val keep = local().flatMap { it.files }.mapTo(mutableSetOf()) { it.hash }
        for (asset in pack.files) if (asset.hash !in keep) {
            file(asset).delete()
            File(blobs,asset.hash+".part").delete()
        }
    }
    companion object {
        private val lock = Any()
        internal fun fetch(url: String,offset: Int,consume: (InputStream,Boolean)->Unit) {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12000
                connection.readTimeout = 18000
                connection.setRequestProperty("Accept-Encoding","identity")
                if (offset > 0) connection.setRequestProperty("Range","bytes=$offset-")
                val status = connection.responseCode
                require(status == 200 || (status == 206 &&
                    connection.getHeaderField("Content-Range")?.startsWith("bytes $offset-") == true))
                connection.inputStream.use { consume(it,status == 206) }
            } finally { connection.disconnect() }
        }
    }
}
