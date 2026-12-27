package com.wutflow.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import java.io.File

internal data class Drift(val time: Long, val dx: Double, val dy: Double, val zoom: Double)

/** The registry points only at complete, immutable sets of private crops. */
internal class FarmStore(context: Context, name: String = "farm.db") :
    SQLiteOpenHelper(context.applicationContext,name,null,3) {
    private val app = context.applicationContext
    private val root = File(context.filesDir,"$name-anchors")

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE farm (id INTEGER PRIMARY KEY, geometry TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE objects (
            x INTEGER NOT NULL, y INTEGER NOT NULL, kind TEXT NOT NULL,
            width INTEGER NOT NULL, height INTEGER NOT NULL, shape TEXT NOT NULL,
            features BLOB, anchor_id TEXT, identity TEXT, PRIMARY KEY(x,y))""")
        db.execSQL("""CREATE TABLE drift (
            id INTEGER PRIMARY KEY, anchor_id TEXT NOT NULL, time INTEGER NOT NULL,
            dx REAL NOT NULL, dy REAL NOT NULL, zoom REAL NOT NULL)""")
        db.execSQL("CREATE INDEX by_anchor ON drift(anchor_id,id)")
        createVectors(db)
    }

    private fun createVectors(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE embeddings (
            anchor_id TEXT PRIMARY KEY, fingerprint TEXT NOT NULL, features BLOB NOT NULL)""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE objects ADD COLUMN identity TEXT")
        if (oldVersion < 3) createVectors(db)
    }

    fun load(): FarmPlan? = synchronized(gate) {
        val db = readableDatabase
        val geometry = db.rawQuery("SELECT geometry FROM farm WHERE id=1",null).use {
            if (it.moveToFirst()) it.getString(0) else return null
        }
        var plan = requireNotNull(FarmPlan.decode(geometry))
        db.rawQuery("SELECT x,y,kind,width,height,features,shape,identity FROM objects",null).use { rows ->
            require(rows.count <= FarmPlan.MAX_PLACES)
            while (rows.moveToNext()) {
                val origin = FarmCell(rows.getInt(0),rows.getInt(1))
                val obj = FarmObject(Place.valueOf(rows.getString(2)),rows.getInt(3),rows.getInt(4),
                    if (rows.isNull(5)) null else VisualAnchor.decode(rows.getBlob(5)),
                    decodeShape(JSONArray(rows.getString(6))),
                    if (rows.isNull(7)) null else Identity.parse(org.json.JSONObject(rows.getString(7))))
                plan = requireNotNull(plan.put(origin,obj))
            }
        }
        plan
    }

    fun directory(key: String): File {
        require(key.matches(Regex("[a-f0-9-]{36}")))
        return File(root,key)
    }

    /** The label is joined at lookup time, so renaming an object does not stale its features. */
    fun memory(plan: FarmPlan): List<MemorySample> {
        val active = plan.places.values.mapNotNull { item -> item.anchor?.key?.let { it to item.label } }.toMap()
        val samples = mutableListOf<MemorySample>()
        readableDatabase.rawQuery("SELECT anchor_id,features FROM embeddings WHERE fingerprint=?",
            arrayOf(MobileVision.fingerprint)).use { r ->
            while (r.moveToNext()) {
                val id = active[r.getString(0)] ?: continue
                val vector = runCatching { VectorMemory.decode(r.getBlob(1)) }.getOrNull() ?: continue
                samples.add(MemorySample(id,vector))
            }
        }
        return samples
    }

    /** One representative vector per confirmed instance. Keep each original crop for later reindexing. */
    fun index(plan: FarmPlan,onlyKey: String?=null,force: Boolean=false) {
        if (!MobileVision.enabled(app)) return
        val indexed = mutableSetOf<String>()
        if (!force) readableDatabase.rawQuery("SELECT anchor_id FROM embeddings WHERE fingerprint=?",
            arrayOf(MobileVision.fingerprint)).use { r -> while (r.moveToNext()) indexed.add(r.getString(0)) }
        val keys = plan.places.values.mapNotNull { it.anchor?.key }.filter { it !in indexed && (onlyKey==null || onlyKey==it) }
        if (keys.isEmpty()) return
        MobileVision.open(app).use { engine ->
            for (key in keys) {
                if (Thread.currentThread().isInterrupted || !MobileVision.enabled(app)) break
                val sum = FloatArray(MobileVision.DIM)
                var count = 0
                for (slot in 1..5) {
                    val subject = File(directory(key),"$slot/object.png")
                    if (!subject.isFile) continue
                    val v = runCatching { engine.read(subject) }.getOrNull() ?: continue
                    for (i in v.indices) sum[i] += v[i]
                    count++
                }
                if (count == 0) continue
                val blob = VectorMemory.encode(VectorMemory.unit(sum))
                // The point may have been removed or replaced while the worker was running.
                writableDatabase.execSQL("""INSERT OR REPLACE INTO embeddings(anchor_id,fingerprint,features)
                    SELECT ?,?,? WHERE EXISTS (SELECT 1 FROM objects WHERE anchor_id=?)""",
                    arrayOf<Any>(key,MobileVision.fingerprint,blob,key))
            }
        }
    }

    fun save(plan: FarmPlan, learned: LearnedObject? = null) {
        writeFarm(plan,learned)
        // Saving the user's map must survive disabled or unavailable inference.
        if (learned != null) runCatching { index(plan,learned.anchor.key) }
    }

    private fun writeFarm(plan: FarmPlan, learned: LearnedObject?) = synchronized(gate) {
        require(plan.usable && plan.places.size <= FarmPlan.MAX_PLACES)
        val db = writableDatabase
        val retired = mutableSetOf<String>()
        val fresh = learned?.let { directory(it.anchor.key) }
        var committed = false
        var created = false
        try {
            if (fresh != null) {
                require(plan.places[learned.cell]?.anchor?.key == learned.anchor.key && learned.pictures.size in 3..5)
                check(fresh.mkdirs())
                created = true
                for ((i,picture) in learned.pictures.withIndex()) {
                    val slot = File(fresh,(i+1).toString())
                    check(slot.mkdir())
                    for (file in listOf("original.png","grid_overlay.png","edges.png","context.png","object.png","anchor.json")) {
                        File(slot,file).writeBytes(picture.files.getValue(file))
                    }
                }
            }
            db.beginTransaction()
            try {
                db.rawQuery("SELECT anchor_id FROM objects WHERE anchor_id IS NOT NULL",null).use {
                    while (it.moveToNext()) retired.add(it.getString(0))
                }
                db.execSQL("INSERT OR REPLACE INTO farm(id,geometry) VALUES(1,?)",
                    arrayOf(plan.copy(places = emptyMap()).encode()))
                db.delete("objects",null,null)
                for ((cell,obj) in plan.places) {
                    db.insertOrThrow("objects",null,ContentValues().apply {
                        put("x",cell.col)
                        put("y",cell.row)
                        put("kind",obj.kind.name)
                        obj.identity?.let { put("identity",it.json().toString()) }
                        put("width",obj.columns)
                        put("height",obj.rows)
                        put("shape",obj.shapeJson().toString())
                        obj.anchor?.let {
                            put("features",it.encode())
                            put("anchor_id",it.key)
                            retired.remove(it.key)
                        }
                    })
                }
                for (key in retired) {
                    db.delete("drift","anchor_id=?",arrayOf(key))
                    db.delete("embeddings","anchor_id=?",arrayOf(key))
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            committed = true
        } finally {
            if (!committed && created) fresh?.deleteRecursively()
        }
        for (key in retired) directory(key).deleteRecursively()
    }

    fun saveComparison(plan: FarmPlan, sample: LearnedObject) = synchronized(gate) {
        val key = requireNotNull(plan.places[sample.cell]?.anchor).key
        require(sample.anchor.usable && load()?.places?.get(sample.cell)?.anchor?.key == key)
        val dir = directory(key)
        val pending = File(dir,"comparison.tmp")
        try {
            pending.writeBytes(sample.pictures.last().files.getValue("original.png"))
            check(pending.renameTo(File(dir,"latest.png")))
        } finally { pending.delete() }
    }

    fun log(corrections: Map<String,Drift>) = synchronized(gate) {
        val db = writableDatabase
        for ((key,d) in corrections) {
            db.execSQL("""INSERT INTO drift(anchor_id,time,dx,dy,zoom) SELECT ?,?,?,?,?
                WHERE EXISTS (SELECT 1 FROM objects WHERE anchor_id=?)""",
                arrayOf<Any>(key,d.time,d.dx,d.dy,d.zoom,key))
            db.execSQL("""DELETE FROM drift WHERE anchor_id=? AND id NOT IN
                (SELECT id FROM drift WHERE anchor_id=? ORDER BY id DESC LIMIT 30)""",arrayOf(key,key))
        }
    }

    fun history(key: String): List<Drift> = readableDatabase.rawQuery(
        "SELECT time,dx,dy,zoom FROM drift WHERE anchor_id=? ORDER BY id DESC LIMIT 30",arrayOf(key)
    ).use {
        val entries = mutableListOf<Drift>()
        while (it.moveToNext()) entries += Drift(it.getLong(0),it.getDouble(1),it.getDouble(2),it.getDouble(3))
        entries
    }

    companion object { private val gate = Any() }
}
