package com.wutflow.app

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Data only. No graph operators, model code, filenames, paths or gestures are imported. */
internal object FarmModels {
    private const val HEADER = 0x57464d31 // WFM1
    const val MODEL = "classifier.wfm"

    fun decode(source: InputStream): List<Prototype> {
        val input = DataInputStream(source)
        require(input.readInt() == HEADER)
        val count = input.readUnsignedShort()
        require(count in 2..512)
        val data = List(count) {
            val n = input.readUnsignedByte()
            require(n in 1..32)
            val name = String(ByteArray(n).also { input.readFully(it) },Charsets.US_ASCII)
            Prototype(Place.valueOf(name),ByteArray(ObjectFeatures.SIZE).also { input.readFully(it) })
        }
        require(input.read() == -1 && data.distinctBy { it.label }.size >= 2)
        return data
    }

    @Synchronized fun load(folder: File): List<Prototype> {
        val file = File(folder,MODEL)
        return if (file.isFile) file.inputStream().buffered().use(::decode) else emptyList()
    }

    @Synchronized fun install(folder: File,source: InputStream) {
        val pending = File.createTempFile("classifier-",".tmp",folder)
        try {
            pending.outputStream().use { out ->
                val buffer = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = source.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= 68*1024 && n > 0)
                    out.write(buffer,0,n)
                }
            }
            pending.inputStream().buffered().use(::decode)
            check(pending.renameTo(File(folder,MODEL)))
        } finally { pending.delete() }
    }

    @Synchronized fun remove(folder: File) {
        val file = File(folder,MODEL)
        check(!file.exists() || file.delete())
    }

    /** Separate opt-in archive for curating reference packs. Contains farm coordinates. */
    fun exportReferences(store: FarmStore,output: OutputStream) {
        val plan = requireNotNull(store.load())
        var count = 0
        ZipOutputStream(output.buffered()).use { zip ->
            for ((_,item) in plan.places) {
                val anchor = item.anchor ?: continue
                val root = store.directory(anchor.key)
                val id = ++count
                for (slot in 1..5) {
                    val folder = File(root,slot.toString())
                    if (!folder.isDirectory) continue
                    for (name in listOf("original.png","grid_overlay.png","object.png","edges.png","context.png","anchor.json")) {
                        val source = File(folder,name)
                        if (!source.isFile && name == "object.png") continue
                        zip.putNextEntry(ZipEntry("object-$id/$slot/$name"))
                        if (name == "anchor.json") {
                            val json = org.json.JSONObject(source.readText()).put("object",item.label.json())
                            zip.write(json.toString(2).toByteArray())
                        } else source.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            check(count > 0)
        }
    }

    /** User-initiated export. Keep context, coordinates, camera history and overlay out of training. */
    fun export(store: FarmStore, output: OutputStream) {
        val plan = requireNotNull(store.load())
        var count = 0
        ZipOutputStream(output.buffered()).use { zip ->
            val rows = StringBuilder("label,image,features_u8_hex\n")
            for (item in plan.places.values) {
                val anchor = item.anchor ?: continue
                for ((i,features) in anchor.examples.withIndex()) {
                    val file = File(store.directory(anchor.key),"${i+1}/original.png")
                    check(file.isFile)
                    val name = "images/${item.kind.name}/${++count}.png"
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    rows.append(item.kind.name).append(',').append(name).append(',')
                    for (byte in features) {
                        val hex = "0123456789abcdef"
                        rows.append(hex[(byte.toInt() shr 4) and 15]).append(hex[byte.toInt() and 15])
                    }
                    rows.append('\n')
                }
            }
            check(count > 0)
            zip.putNextEntry(ZipEntry("examples.csv"))
            zip.write(rows.toString().toByteArray())
            zip.closeEntry()
        }
    }
}
