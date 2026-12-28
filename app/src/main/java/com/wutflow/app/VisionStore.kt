package com.wutflow.app

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import java.io.File
import java.io.InputStream
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class Personal(val row: Long, val instance: String, val image: File?, val sample: VectorSample)

internal fun readObject(input: InputStream): HarvestFrame {
    val bytes = input.limited(8_000_000)
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,info)
    require(info.outWidth in 1..8192 && info.outHeight in 1..8192)
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply {
        while (maxOf(info.outWidth,info.outHeight) > inSampleSize.coerceAtLeast(1)*1024)
            inSampleSize = inSampleSize.coerceAtLeast(1)*2
    }))
    try {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w*h)
        bitmap.getPixels(pixels,0,w,0,0,w,h)
        return HarvestFrame(w,h,pixels)
    } finally { bitmap.recycle() }
}

/** Only FarmStore-confirmed anchors enter the scan. A deleted example stays deleted on reindex. */
internal class VisionStore(private val farm: FarmStore) {
    private val db get() = farm.writableDatabase
    companion object {
        fun create(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE ai_samples(
                id INTEGER PRIMARY KEY AUTOINCREMENT, object_id TEXT NOT NULL, instance_id TEXT NOT NULL,
                anchor_id TEXT, name_th TEXT NOT NULL, name_en TEXT NOT NULL, category TEXT NOT NULL,
                state TEXT NOT NULL, label TEXT NOT NULL, image_path TEXT UNIQUE,
                grid_coordinates TEXT, grid_size TEXT, zoom_level REAL, quality_score REAL NOT NULL,
                created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE ai_vectors(
                sample_id INTEGER NOT NULL, model_id TEXT NOT NULL, model_version TEXT NOT NULL,
                model_checksum TEXT NOT NULL, preprocessing_version TEXT NOT NULL,
                embedding_dimension INTEGER NOT NULL, embedding_vector BLOB NOT NULL,
                PRIMARY KEY(sample_id,model_id,model_version,model_checksum,preprocessing_version,embedding_dimension))""")
            db.execSQL("CREATE INDEX ai_by_anchor ON ai_samples(anchor_id)")
            db.execSQL("CREATE TABLE ai_scanned(anchor_id TEXT PRIMARY KEY)")
            db.execSQL("""CREATE TRIGGER remove_vectors AFTER DELETE ON ai_samples
                BEGIN DELETE FROM ai_vectors WHERE sample_id=OLD.id; END""")
        }

        private fun identityValues(label: Identity) = ContentValues().apply {
            put("object_id",label.id); put("name_th",label.th); put("name_en",label.en)
            put("category",label.category); put("state",label.state); put("label",label.json().toString())
            put("updated_at",System.currentTimeMillis())
        }

        /** Preserve up to five distinct confirmed examples across re-teaching and confirmed moves. */
        fun retain(db: SQLiteDatabase, old: String, fresh: File, label: Identity) {
            db.rawQuery("SELECT id,image_path FROM ai_samples WHERE anchor_id=? AND object_id=?",
                arrayOf(old,label.id)).use { c ->
                while (c.moveToNext()) {
                    val source = File(c.getString(1))
                    if (!source.isFile) continue
                    val target = File(fresh,"confirmed-${c.getLong(0)}.png")
                    source.copyTo(target)
                    db.execSQL("UPDATE ai_samples SET anchor_id=?,image_path=? WHERE id=?",
                        arrayOf(fresh.name,target.path,c.getLong(0)))
                }
            }
        }

        fun relabel(db: SQLiteDatabase, anchor: String, label: Identity) {
            db.update("ai_samples",identityValues(label),"anchor_id=? AND (object_id<>? OR name_th<>? OR name_en<>?)",
                arrayOf(anchor,label.id,label.th,label.en))
        }

        fun retire(db: SQLiteDatabase, anchor: String) {
            db.delete("ai_samples","anchor_id=?",arrayOf(anchor))
            db.delete("ai_scanned","anchor_id=?",arrayOf(anchor))
        }
    }

    private val match = "model_id=? AND model_version=? AND model_checksum=? AND preprocessing_version=? AND embedding_dimension=?"
    private fun params(k: ModelKey) = arrayOf(k.id,k.version,k.checksum,k.preprocessing,k.dimension.toString())

    private fun vector(id: Long, k: ModelKey, value: FloatArray) {
        db.execSQL("INSERT OR REPLACE INTO ai_vectors VALUES(?,?,?,?,?,?,?)",
            arrayOf(id,k.id,k.version,k.checksum,k.preprocessing,k.dimension,value.bytes()))
    }

    private fun insert(sample: VectorSample, key: ModelKey, instance: String, extra: ContentValues = ContentValues()) {
        val fields = identityValues(sample.label).apply {
            put("instance_id",instance); put("quality_score",sample.quality)
            put("created_at",System.currentTimeMillis())
            putAll(extra)
        }
        vector(db.insertOrThrow("ai_samples",null,fields),key,sample.vector)
    }

    fun list(key: ModelKey): List<Personal> {
        val rows = mutableListOf<Personal>()
        db.rawQuery("""SELECT id,instance_id,image_path,label,quality_score,embedding_vector
            FROM ai_samples JOIN ai_vectors ON sample_id=id WHERE $match ORDER BY id DESC""",params(key)).use { c ->
            while (c.moveToNext()) {
                val name = Identity.parse(JSONObject(c.getString(3)))
                rows += Personal(c.getLong(0),c.getString(1),if (c.isNull(2)) null else File(c.getString(2)),
                    VectorSample(name,c.getBlob(5).vector(),c.getDouble(4)))
            }
        }
        return rows
    }

    fun delete(row: Long) {
        val args = arrayOf(row.toString())
        val photo = db.rawQuery("SELECT image_path FROM ai_samples WHERE id=?",args).use {
            if (it.moveToFirst() && !it.isNull(0)) File(it.getString(0)) else null
        }
        db.delete("ai_samples","id=?",args)
        // Keep camera anchors intact. This file is only present after a re-teach.
        if (photo?.name == "confirmed-$row.png" || photo?.parentFile?.name == "vision-photos") photo?.delete()
    }

    fun rename(old: Identity, th: String, en: String) {
        val next = old.copy(th=th,en=en)
        val plan = farm.load()
        if (plan != null) {
            val places = plan.places.mapValues { (_,item) ->
                if (item.label.id != old.id) item else item.copy(identity=item.label.copy(th=th,en=en))
            }
            if (places != plan.places) farm.save(plan.copy(places=places))
        }
        db.rawQuery("SELECT id,label FROM ai_samples WHERE object_id=?",arrayOf(next.id)).use { c ->
            while (c.moveToNext()) {
                val name = Identity.parse(JSONObject(c.getString(1))).copy(th=th,en=en)
                db.update("ai_samples",identityValues(name),"id=?",arrayOf(c.getString(0)))
            }
        }
    }

    /** A manually cropped preview has no camera calibration and no farm coordinates. */
    fun teachPhoto(root: File, frame: HarvestFrame, label: Identity, release: VisionRelease) {
        require(label.state == "preview")
        saveConfirmed(root,frame,label,release)
    }

    /** The caller must show this exact crop and receive an explicit type confirmation. */
    fun teachLive(root: File, frame: HarvestFrame, label: Identity, release: VisionRelease) {
        require(label.state.isEmpty() && label.kind!=Place.MENU)
        saveConfirmed(root,frame,label,release)
    }

    private fun saveConfirmed(root: File, frame: HarvestFrame, label: Identity, release: VisionRelease) {
        val quality = frame.sharpness()
        require(quality >= .1)
        val example = VectorSample(label,release.engine.extract(frame),quality)
        val existing = list(release.key)
        require(existing.size < 4096 && existing.none { it.sample.vector.dot(example.vector) >= .999 })
        val id = UUID.randomUUID().toString()
        val dir = File(root,"vision-photos").apply { mkdirs() }
        val image = File(dir,"$id.png")
        val bitmap = android.graphics.Bitmap.createBitmap(frame.rgb,frame.w,frame.h,android.graphics.Bitmap.Config.ARGB_8888)
        try {
            image.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) }
            db.beginTransaction()
            try {
                insert(example,release.key,id,ContentValues().apply { put("image_path",image.path) })
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        } catch (e: Exception) { image.delete(); throw e }
        finally { bitmap.recycle() }
    }

    fun import(samples: List<VectorSample>, key: ModelKey): Int {
        val all = list(key).map { it.sample }.toMutableList()
        val before = all.size
        db.beginTransaction()
        try {
            for (sample in samples) {
                val same = all.firstOrNull { it.vector.dot(sample.vector) >= .999 }
                if (same != null) { require(same.label == sample.label); continue }
                require(all.size < 4096 && all.none { it.label.id == sample.label.id &&
                    it.label.copy(state="",states=sample.label.states) != sample.label.copy(state="") })
                insert(sample,key,UUID.randomUUID().toString())
                all += sample
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return all.size-before
    }

    /** Image decoding and inference are outside write transactions. Old vectors survive rollback. */
    fun index(release: VisionRelease, rebuild: Boolean) {
        val key = release.key
        val missing = mutableListOf<Pair<Long,File>>()
        val filter = if (rebuild) "" else " AND NOT EXISTS(SELECT 1 FROM ai_vectors WHERE sample_id=id AND $match)"
        db.rawQuery("SELECT id,image_path FROM ai_samples WHERE image_path IS NOT NULL$filter",
            if (rebuild) null else params(key)).use { c ->
            while (c.moveToNext()) missing += c.getLong(0) to File(c.getString(1))
        }
        for ((row,file) in missing) {
            if (!file.isFile) continue
            val frame = file.inputStream().use(::readObject)
            val values = release.engine.extract(frame)
            synchronized(FarmStore.gate) {
                if (db.rawQuery("SELECT 1 FROM ai_samples WHERE id=?",arrayOf(row.toString())).use { it.moveToFirst() })
                    vector(row,key,values)
            }
        }
        val done = mutableSetOf<String>()
        db.rawQuery("SELECT anchor_id FROM ai_scanned",null).use { while (it.moveToNext()) done += it.getString(0) }
        val pending = farm.load()?.places.orEmpty().filterValues { it.anchor != null && it.anchor.key !in done }
        if (pending.isEmpty()) return
        val existing = list(key).groupBy { it.image?.parentFile?.let { dir ->
            if (dir.name.toIntOrNull() != null) dir.parentFile?.name else dir.name
        } }
        for ((at,item) in pending) {
            val anchor = requireNotNull(item.anchor)
            val prior = existing[anchor.key].orEmpty()
            val instance = prior.firstOrNull()?.instance ?: item.uid
            val accepted = mutableListOf<Pair<File,VectorSample>>()
            val seen = mutableSetOf<String>()
            for (i in 1..5) {
                if (prior.size+accepted.size >= 5) break
                val dir = File(farm.directory(anchor.key),i.toString())
                val file = File(dir,"object.png").takeIf(File::isFile) ?: File(dir,"original.png")
                if (!file.isFile) continue
                val data = file.readBytes()
                if (!seen.add(data.sha256())) continue
                val frame = runCatching { data.inputStream().use(::readObject) }.getOrNull() ?: continue
                val quality = frame.sharpness()
                if (quality < .1) continue
                val values = release.engine.extract(frame)
                if (prior.any { it.sample.vector.dot(values) >= .999 } ||
                    accepted.any { it.second.vector.dot(values) >= .999 }) continue
                accepted += file to VectorSample(item.label,values,quality)
            }
            synchronized(FarmStore.gate) {
                db.beginTransaction()
                try {
                    val current = db.rawQuery("SELECT 1 FROM objects WHERE anchor_id=?",arrayOf(anchor.key))
                        .use { it.moveToFirst() }
                    if (current && db.insertWithOnConflict("ai_scanned",null,ContentValues().apply {
                            put("anchor_id",anchor.key)
                        },SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
                        for ((file,sample) in accepted) insert(sample,key,instance,ContentValues().apply {
                            put("anchor_id",anchor.key); put("image_path",file.path)
                            put("grid_coordinates",JSONArray(item.cells(at).map { JSONArray(listOf(it.col,it.row)) }).toString())
                            put("grid_size","${item.columns}x${item.rows}"); put("zoom_level",anchor.pose.scale)
                        })
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
        }
    }
}
