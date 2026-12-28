package com.wutflow.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class CaptureTemplate(
    val id: String, val name: String, val profile: String,
    val threshold: Double, val roi: NormalizedRoi,
    val variants: List<CaptureVariant>
)
data class CaptureVariant(val filename: String, val sourceWidth: Int, val sourceHeight: Int, val crop: NormalizedRoi)

/** App-private local PNG files and atomically replaced metadata.
 * Decode only selected images and bound matcher buffers to MAX_EDGE.
 * Call file/decode operations on a worker thread for large photos.
 */
class CaptureStore(private val context: Context) {
    private val root = File(context.filesDir,"capture-studio").apply { mkdirs() }
    private val captures = File(root,"captures").apply { mkdirs() }
    private val samples = File(root,"samples").apply { mkdirs() }
    private val data = File(root,"templates.json")
    companion object {
        private val gate = Any()
        private const val MAX_CAPTURES = 80
        private const val MAX_TEMPLATES = 32
        private const val MAX_VARIANTS = 5
        private const val MAX_EDGE = 2560
        fun status(context: Context): String =
            context.getSharedPreferences("wutflow-capture",Context.MODE_PRIVATE)
                .getString("status","ยังไม่มีภาพ") ?: "ยังไม่มีภาพ"
        fun setStatus(context: Context, text: String) {
            context.getSharedPreferences("wutflow-capture",Context.MODE_PRIVATE)
                .edit().putString("status",text).apply()
        }
        private fun roi(o: JSONObject): NormalizedRoi = NormalizedRoi(
            o.getDouble("l"),o.getDouble("t"),o.getDouble("r"),o.getDouble("b"))
        private fun json(r: NormalizedRoi): JSONObject = JSONObject()
            .put("l",r.left).put("t",r.top).put("r",r.right).put("b",r.bottom)
    }
    // Analysis callers see only Normal captures. Debug screenshots are
    // deliberately opt-in for the local Capture Studio gallery.
    fun captureFiles(includeDebug: Boolean = false): List<File> = synchronized(gate) {
        captures.listFiles()?.filter {
            it.isFile && it.extension == "png" && (includeDebug || CaptureMode.analysisEligible(it.name))
        }?.sortedByDescending { it.lastModified() } ?: emptyList()
    }
    fun lastCapture(): File? = captureFiles().firstOrNull()
    fun deleteCapture(file: File): Boolean = synchronized(gate) { ownedCapture(file) && file.delete() }
    private fun ownedCapture(file: File): Boolean = runCatching {
        file.isFile && file.canonicalFile.parentFile == captures.canonicalFile && file.extension == "png"
    }.getOrDefault(false)
    /** Compression does not make the file visible in the gallery. Only the
     * current capture owner publishes on its main-thread completion check. */
    fun prepareCapture(bitmap: Bitmap, mode: CaptureMode = CaptureMode.NORMAL): File {
        require(mode == CaptureMode.NORMAL || mode == CaptureMode.DEBUG) { "Live frames cannot be saved" }
        require(bitmap.width in 1..MAX_EDGE && bitmap.height in 1..MAX_EDGE)
        check(captureFiles(includeDebug=true).size < MAX_CAPTURES) { "คลังภาพเต็ม กรุณาลบภาพเก่าก่อน (สูงสุด $MAX_CAPTURES)" }
        // Clean only abandoned unpublished temporaries, never gallery PNGs.
        captures.listFiles()?.filter { it.isFile && it.name.endsWith(".png.pending") &&
            System.currentTimeMillis()-it.lastModified() > 600000L }?.forEach { it.delete() }
        val staged = File(captures,"${System.currentTimeMillis()}-${UUID.randomUUID()}${mode.suffix}.png.pending")
        try {
            staged.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
            return staged
        } catch (t: Throwable) { staged.delete(); throw t }
    }
    private fun ownedPending(file: File): Boolean = runCatching {
        file.isFile && file.canonicalFile.parentFile == captures.canonicalFile && file.name.endsWith(".png.pending")
    }.getOrDefault(false)
    fun discardPreparedCapture(file: File): Boolean = ownedPending(file) && file.delete()
    fun publishCapture(prepared: File): File = synchronized(gate) {
        require(ownedPending(prepared))
        check(captureFiles(includeDebug=true).size < MAX_CAPTURES) { "คลังภาพเต็ม กรุณาลบภาพเก่าก่อน (สูงสุด $MAX_CAPTURES)" }
        val target = File(captures,prepared.name.removeSuffix(".pending"))
        check(!target.exists() && prepared.renameTo(target)) { "บันทึก PNG ไม่สำเร็จ" }
        target
    }
    fun decodeCapture(file: File, maxDecodedEdge: Int = MAX_EDGE): Bitmap? {
        if (!ownedCapture(file)) return null
        return boundedDecode(file,MAX_EDGE,maxDecodedEdge)
    }
    private fun boundedDecode(file: File, sourceCap: Int, targetEdge: Int): Bitmap? {
        require(targetEdge in 1..sourceCap)
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath,opts)
        if (opts.outWidth !in 1..sourceCap || opts.outHeight !in 1..sourceCap) return null
        opts.inJustDecodeBounds = false
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888
        opts.inSampleSize = 1
        val maxSource = max(opts.outWidth,opts.outHeight)
        // Keep enough source pixels to obtain the requested final edge with
        // one bounded resampling pass, rather than decode a full screenshot.
        while (maxSource / (opts.inSampleSize*2) >= targetEdge) opts.inSampleSize *= 2
        return BitmapFactory.decodeFile(file.absolutePath,opts)
    }
    private fun writeBitmap(bitmap: Bitmap, dir: File, filename: String): File {
        val target = File(dir,filename)
        val tmp = File(dir,"$filename.tmp")
        try {
            tmp.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
            check(tmp.renameTo(target)) { "บันทึก PNG ไม่สำเร็จ" }
            return target
        } finally { tmp.delete() }
    }
    fun templates(): List<CaptureTemplate> = synchronized(gate) {
        if (!data.isFile) return@synchronized emptyList()
        val a = JSONArray(data.readText())
        List(a.length()) { i ->
            val o = a.getJSONObject(i); val vs = o.getJSONArray("variants")
            CaptureTemplate(o.getString("id"),o.getString("name"),o.getString("profile"),
                o.getDouble("threshold"),roi(o.getJSONObject("roi")),
                List(vs.length()) { j ->
                    val v = vs.getJSONObject(j)
                    CaptureVariant(v.getString("file"),v.getInt("width"),v.getInt("height"),roi(v.getJSONObject("crop")))
                })
        }
    }
    private fun saveMetadata(list: List<CaptureTemplate>) {
        val array = JSONArray()
        list.forEach { t ->
            val variants = JSONArray()
            t.variants.forEach { v -> variants.put(JSONObject().put("file",v.filename)
                .put("width",v.sourceWidth).put("height",v.sourceHeight).put("crop",json(v.crop))) }
            array.put(JSONObject().put("id",t.id).put("name",t.name).put("profile",t.profile)
                .put("threshold",t.threshold).put("roi",json(t.roi)).put("variants",variants))
        }
        val tmp = File(root,"templates.tmp")
        try { tmp.writeText(array.toString()); check(tmp.renameTo(data)) { "บันทึกข้อมูลวัตถุไม่สำเร็จ" } }
        finally { tmp.delete() }
    }
    fun saveTemplate(file: File, name: String, profile: String, crop: NormalizedRoi,
                     searchRoi: NormalizedRoi, threshold: Double): CaptureTemplate = synchronized(gate) {
        require(CaptureMode.analysisEligible(file.name)) { "ภาพ Debug ใช้ตรวจ UI เท่านั้น กรุณาแคปภาพปกติสำหรับเทมเพลต" }
        require(name.isNotBlank() && profile.isNotBlank() && name.length <= 60 && profile.length <= 60)
        require(crop.valid() && searchRoi.valid() && threshold.isFinite() && threshold in .5..1.0)
        val all = templates().toMutableList()
        val existing = all.indexOfFirst { it.name == name && it.profile == profile }
        check(existing >= 0 || all.size < MAX_TEMPLATES) { "คลังวัตถุเต็ม" }
        val prior = all.getOrNull(existing)
        check(prior == null || prior.variants.size < MAX_VARIANTS) { "ตัวอย่างของวัตถุครบ $MAX_VARIANTS ภาพแล้ว" }
        val original = decodeCapture(file) ?: error("ไม่พบภาพ")
        val filename = "${UUID.randomUUID()}.png"
        try {
            val x = floor(crop.left*original.width).toInt().coerceIn(0,original.width-1)
            val y = floor(crop.top*original.height).toInt().coerceIn(0,original.height-1)
            val right = ceil(crop.right*original.width).toInt().coerceIn(x+1,original.width)
            val bottom = ceil(crop.bottom*original.height).toInt().coerceIn(y+1,original.height)
            require(right-x >= 12 && bottom-y >= 12) { "กรอบเล็กเกินไป (12 พิกเซลขั้นต่ำ)" }
            val cut = Bitmap.createBitmap(original,x,y,right-x,bottom-y)
            try {
                val scale = min(1.0, 360.0/max(cut.width,cut.height))
                val small = Bitmap.createScaledBitmap(cut,(cut.width*scale).roundToInt().coerceAtLeast(1),
                    (cut.height*scale).roundToInt().coerceAtLeast(1),true)
                try {
                    check(VisionMatcher.isInformative(pixels(small))) {
                        "กรอบวัตถุไม่มีรายละเอียดพอ กรุณาเลือกบริเวณที่มีลวดลายหรือขอบที่ชัดเจน"
                    }
                    writeBitmap(small,samples,filename)
                } finally { if(small !== cut) small.recycle() }
            } finally { if(cut !== original) cut.recycle() }
            val variant = CaptureVariant(filename,original.width,original.height, NormalizedRoi(
                x.toDouble()/original.width,y.toDouble()/original.height,
                right.toDouble()/original.width,bottom.toDouble()/original.height))
            val updated = CaptureTemplate(prior?.id ?: UUID.randomUUID().toString(),name,profile,threshold,searchRoi,
                (prior?.variants ?: emptyList()) + variant)
            if(existing>=0) all[existing]=updated else all.add(updated)
            try { saveMetadata(all) } catch(e: Exception) { File(samples,filename).delete(); throw e }
            updated
        } finally { original.recycle() }
    }

    /** Export only IDs explicitly selected by the profile transfer UI.
     * References are exact local Normal capture file names, never paths. */
    fun exportTransfer(templateIds: Set<String>, referenceIds: Set<String>): CaptureTransfer = synchronized(gate) {
        require(templateIds.size<=CaptureTransferCodec.MAX_TEMPLATES &&
            referenceIds.size<=CaptureTransferCodec.MAX_REFERENCES)
        val selected=templates().filter { it.id in templateIds }
        require(selected.map { it.id }.toSet()==templateIds) { "ไม่พบเทมเพลตที่เลือก" }
        require(selected.map { it.profile }.toSet().size<=1) { "เลือกเทมเพลตจากโปรไฟล์เดียวกัน" }
        val entries=linkedMapOf<String,ByteArray>()
        var total=0L
        fun add(path:String,file:File) {
            val limit=CaptureTransferCodec.entryLimit(path) ?: error("ชื่อไฟล์ภาพไม่ถูกต้อง")
            val size=file.length()
            require(size in 1..limit.toLong() && total+size<=CaptureTransferCodec.MAX_TOTAL_BYTES) {
                "แพ็กภาพใหญ่เกินขนาด กรุณาลดจำนวนภาพอ้างอิง"
            }
            // Read exactly the checked number of bytes and reject changes.
            val data=ByteArray(size.toInt())
            file.inputStream().use { input ->
                var at=0
                while(at<data.size) {
                    val n=input.read(data,at,data.size-at)
                    require(n>0) { "ไฟล์ภาพเปลี่ยนระหว่างส่งออก" }
                    at+=n
                }
                require(input.read()==-1) { "ไฟล์ภาพเปลี่ยนระหว่างส่งออก" }
            }
            require(entries.put(path,data)==null)
            total+=data.size
        }
        for(t in selected)for(v in t.variants) {
            require(CaptureTransferCodec.isSampleName(v.filename))
            add("templates/${v.filename}",safeSample(v.filename) ?: error("ไม่พบภาพตัวอย่าง"))
        }
        for(id in referenceIds) {
            require(CaptureTransferCodec.isReferenceName(id)) { "ภาพอ้างอิงต้องเป็นภาพปกติ ไม่ใช่ Debug" }
            val file=File(captures,id);require(ownedCapture(file)) { "ไม่พบภาพอ้างอิงที่เลือก" }
            add("references/$id",file)
        }
        CaptureTransferCodec.encode(selected,entries)
    }

    /** Validate first, then append a new copy of assets; never overwrite a
     * local object or image. Existing source profile labels receive a unique
     * Imported suffix. The callback applies the remapped profile settings;
     * on an error all newly introduced files and metadata are rolled back.
     * The caller must likewise roll back its own settings if it throws. */
    fun importTransfer(transfer: CaptureTransfer, apply: (CaptureTransferIds)->Unit): CaptureTransferIds = synchronized(gate) {
        val payload=CaptureTransferCodec.parse(transfer)
        val old=templates()
        require(old.size+payload.templates.size<=MAX_TEMPLATES) { "คลังวัตถุเต็ม ไม่ได้นำเข้า" }
        require(captureFiles(includeDebug=true).size+payload.referenceIds.size<=MAX_CAPTURES) { "คลังภาพเต็ม ไม่ได้นำเข้า" }
        val profileNames=old.map { it.profile }.toSet()
        val source=payload.templates.firstOrNull()?.profile
        var destination=source
        if(source!=null && source in profileNames) {
            var index=1
            do {
                val suffix=" (Imported $index)"
                destination=source.take(60-suffix.length).trimEnd()+suffix
                index++
            } while(destination in profileNames)
        }
        val taken=old.map { it.id }.toMutableSet()
        val templateMap=linkedMapOf<String,String>()
        val referenceMap=linkedMapOf<String,String>()
        val files=mutableListOf<File>()
        val imported=mutableListOf<CaptureTemplate>()
        val backup=File(root,"templates-import-${UUID.randomUUID()}.backup")
        val hadData=data.isFile
        var metadataPublished=false
        var retainBackup=false
        fun decoded(path:String,cap:Int):Bitmap {
            val bytes=transfer.entries.getValue(path)
            val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            require(options.outWidth in 1..cap && options.outHeight in 1..cap)
            options.inJustDecodeBounds=false;options.inPreferredConfig=Bitmap.Config.ARGB_8888
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options) ?: error("อ่าน PNG ไม่สำเร็จ")
            if(bitmap.width !in 1..cap || bitmap.height !in 1..cap) { bitmap.recycle();error("ขนาด PNG ไม่ถูกต้อง") }
            return bitmap
        }
        try {
            // Preserve the original metadata as a rename-able backup so
            // rollback doesn't need a new allocation/write on full storage.
            if(payload.templates.isNotEmpty() && hadData) data.copyTo(backup)
            for(t in payload.templates) {
                var id=t.id
                while(id in taken) id=UUID.randomUUID().toString()
                taken.add(id);templateMap[t.id]=id
                val variants=t.variants.map { v ->
                    var filename:String
                    do { filename="${UUID.randomUUID()}.png" } while(File(samples,filename).exists())
                    val bitmap=decoded("templates/${v.filename}",VisionMatcher.MAX_EDGE)
                    try {
                        check(VisionMatcher.isInformative(pixels(bitmap))) { "ตัวอย่างวัตถุไม่ชัดเจน" }
                        // Re-encode decoded pixels; no imported PNG metadata
                        // or ancillary private fields are retained.
                        files.add(writeBitmap(bitmap,samples,filename))
                    } finally { bitmap.recycle() }
                    v.copy(filename=filename)
                }
                imported.add(t.copy(id=id,profile=requireNotNull(destination),variants=variants))
            }
            for(id in payload.referenceIds) {
                var filename:String
                do { filename="${System.currentTimeMillis()}-${UUID.randomUUID()}.png" } while(File(captures,filename).exists())
                val bitmap=decoded("references/$id",MAX_EDGE)
                try {
                    val expected=payload.referenceDimensions.getValue(id)
                    require(bitmap.width==expected.first && bitmap.height==expected.second)
                    files.add(writeBitmap(bitmap,captures,filename))
                } finally { bitmap.recycle() }
                referenceMap[id]=filename
            }
            if(imported.isNotEmpty()) {
                saveMetadata(old+imported)
                metadataPublished=true
            }
            val result=CaptureTransferIds(templateMap.toMap(),referenceMap.toMap())
            apply(result)
            return@synchronized result
        } catch(failure:Throwable) {
            // Do not remove images still referenced by metadata if a rare
            // filesystem-level rollback failure prevents restoring the index.
            var restored=true
            if(metadataPublished) {
                restored=if(hadData) backup.renameTo(data) else data.delete()
                if(!restored) {
                    retainBackup=true
                    failure.addSuppressed(IllegalStateException("Template metadata rollback failed"))
                }
            }
            if(restored) files.forEach { it.delete() }
            throw failure
        } finally {
            // Keep a recovery backup only if the filesystem rejected rollback.
            if(!retainBackup) backup.delete()
        }
    }

    fun deleteTemplate(id: String): Boolean = synchronized(gate) {
        val all = templates()
        val t = all.firstOrNull { it.id == id } ?: return@synchronized false
        saveMetadata(all.filterNot { it.id == id })
        t.variants.forEach { safeSample(it.filename)?.delete() }
        true
    }
    internal fun hasSample(template: CaptureTemplate) = template.variants.any { safeSample(it.filename) != null }

    private fun safeSample(name: String): File? = File(samples,name).takeIf {
        it.isFile && it.extension == "png" && it.canonicalFile.parentFile == samples.canonicalFile
    }
    private fun pixels(bitmap: Bitmap): VisionMatcher.Pixels {
        val ratio = min(1.0, VisionMatcher.MAX_EDGE.toDouble()/max(bitmap.width,bitmap.height))
        val scaled = Bitmap.createScaledBitmap(bitmap,(bitmap.width*ratio).roundToInt().coerceAtLeast(1),
            (bitmap.height*ratio).roundToInt().coerceAtLeast(1),true)
        try {
            val arr = IntArray(scaled.width*scaled.height)
            scaled.getPixels(arr,0,scaled.width,0,0,scaled.width,scaled.height)
            return VisionMatcher.Pixels(scaled.width,scaled.height,arr)
        } finally { if(scaled !== bitmap) scaled.recycle() }
    }
    fun match(templateId: String, capture: File): TemplateMatch? {
        val t = templates().firstOrNull { it.id == templateId } ?: return null
        return matchFrame(t, analysisFrame(capture) ?: return null)
    }

    // One bounded RGB snapshot per analysis, even for six plots × three states.
    internal fun analysisFrame(capture: File): VisionMatcher.Pixels? {
        if (!CaptureMode.analysisEligible(capture.name)) return null
        val bitmap = decodeCapture(capture, VisionMatcher.MAX_EDGE) ?: return null
        return try { pixels(bitmap) } finally { bitmap.recycle() }
    }

    internal fun matchFrame(t: CaptureTemplate, frame: VisionMatcher.Pixels): TemplateMatch? {
        var best: TemplateMatch? = null
        t.variants.forEach { v ->
            if (Thread.currentThread().isInterrupted) return null
            val file = safeSample(v.filename) ?: return@forEach
            val b = boundedDecode(file,VisionMatcher.MAX_EDGE,VisionMatcher.MAX_EDGE) ?: return@forEach
            val template = try { pixels(b) } finally { b.recycle() }
            val scale = min(frame.width.toDouble()/v.sourceWidth, frame.height.toDouble()/v.sourceHeight)
            val nominalW = ((v.crop.right-v.crop.left)*v.sourceWidth*scale).roundToInt()
            val nominalH = ((v.crop.bottom-v.crop.top)*v.sourceHeight*scale).roundToInt()
            val found = VisionMatcher.match(frame,template,nominalW,nominalH,t.roi,t.threshold)
            if(found != null && (best == null || found.score > best!!.score)) best = found
        }
        return best
    }
}
