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
    SQLiteOpenHelper(context.applicationContext,name,null,5), java.io.Closeable {
    private val app = context.applicationContext
    private val primary = name == "farm.db"
    private val root = File(context.filesDir,"$name-anchors")

    override fun onCreate(db: SQLiteDatabase) {
        VisionStore.create(db)
        createSurvey(db)
        db.execSQL("CREATE TABLE farm (id INTEGER PRIMARY KEY, geometry TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE objects (
            x INTEGER NOT NULL, y INTEGER NOT NULL, kind TEXT NOT NULL,
            width INTEGER NOT NULL, height INTEGER NOT NULL, shape TEXT NOT NULL,
            features BLOB, anchor_id TEXT, identity TEXT, uid TEXT NOT NULL UNIQUE, rotation INTEGER NOT NULL, PRIMARY KEY(x,y))""")
        db.execSQL("""CREATE TABLE drift (
            id INTEGER PRIMARY KEY, anchor_id TEXT NOT NULL, time INTEGER NOT NULL,
            dx REAL NOT NULL, dy REAL NOT NULL, zoom REAL NOT NULL)""")
        db.execSQL("CREATE INDEX by_anchor ON drift(anchor_id,id)")
    }

    private fun createSurvey(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE survey (map_id TEXT PRIMARY KEY, payload BLOB NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // The parallel grid trial also used v3 for a different 1024-D embedding table.
        // Keep its data intact. Index only original crops under the current model key.
        if (oldVersion < 4 && !db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='ai_samples'",null
            ).use { it.moveToFirst() }) VisionStore.create(db)
        if (oldVersion < 2) db.execSQL("ALTER TABLE objects ADD COLUMN identity TEXT")
        if (oldVersion < 5) {
            db.execSQL("ALTER TABLE objects ADD COLUMN uid TEXT")
            db.execSQL("ALTER TABLE objects ADD COLUMN rotation INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE objects SET uid=COALESCE(anchor_id, lower(hex(randomblob(16))))")
            db.execSQL("CREATE UNIQUE INDEX by_object_id ON objects(uid)")
            createSurvey(db)
        }
    }

    fun load(): FarmPlan? = synchronized(gate) {
        val db = readableDatabase
        val geometry = db.rawQuery("SELECT geometry FROM farm WHERE id=1",null).use {
            if (it.moveToFirst()) it.getString(0) else return null
        }
        var plan = requireNotNull(FarmPlan.decode(geometry))
        db.rawQuery("SELECT x,y,kind,width,height,features,shape,identity,uid,rotation FROM objects",null).use { rows ->
            require(rows.count <= FarmPlan.MAX_PLACES)
            while (rows.moveToNext()) {
                val origin = FarmCell(rows.getInt(0),rows.getInt(1))
                val obj = FarmObject(Place.valueOf(rows.getString(2)),rows.getInt(3),rows.getInt(4),
                    if (rows.isNull(5)) null else VisualAnchor.decode(rows.getBlob(5)),
                    decodeShape(JSONArray(rows.getString(6))),
                    if (rows.isNull(7)) null else Identity.parse(org.json.JSONObject(rows.getString(7))),
                    uid=rows.getString(8),rotation=rows.getInt(9))
                plan = requireNotNull(plan.put(origin,obj))
            }
        }
        val survey = db.rawQuery("SELECT payload FROM survey WHERE map_id=?",arrayOf(plan.mapId)).use {
            if (it.moveToFirst()) runCatching { SurveyCodec.decode(it.getBlob(0)) }.getOrNull() else null
        }
        if (survey==null) plan else plan.copy(survey=SurveyCodec.restrict(plan,survey))
    }

    private fun writeSurvey(db: SQLiteDatabase,id: String,snapshot: SurveySnapshot) {
        db.execSQL("INSERT OR REPLACE INTO survey(map_id,payload) VALUES(?,?)",
            arrayOf<Any>(id,SurveyCodec.encode(snapshot)))
    }

    fun saveSurvey(plan: FarmPlan,snapshot: SurveySnapshot): Boolean = synchronized(gate) {
        val db = writableDatabase
        val geometry = db.rawQuery("SELECT geometry FROM farm WHERE id=1",null).use {
            if (it.moveToFirst()) it.getString(0) else return false
        }
        if (FarmPlan.decode(geometry)?.mapId != plan.mapId) return false
        writeSurvey(db,plan.mapId,SurveyCodec.restrict(plan,snapshot))
        true
    }

    // A draft never changes the active registry until the independent recovery check passes.
    fun publish(plan: FarmPlan,source: FarmStore) = synchronized(gate) {
        require(root!=source.root && !source.primary && plan.restorable)
        val staged = requireNotNull(source.load())
        require(staged.mapId==plan.mapId && staged.field==plan.field && staged.aspect==plan.aspect)
        require(staged.alignment?.copy(fenceEdges=null,fieldEdges=null) ==
            plan.alignment?.copy(fenceEdges=null,fieldEdges=null))
        require(staged.references.map { it.second.anchor?.key } == plan.references.map { it.second.anchor?.key })
        require(staged.places.mapValues { it.value.anchor?.key } == plan.places.mapValues { it.value.anchor?.key })
        val live = load()?.places.orEmpty().values.mapNotNull { it.anchor?.key }.toSet()
        val copied = mutableListOf<File>()
        try {
            for (item in plan.places.values) {
                val key = item.anchor?.key ?: continue
                require(key !in live)
                val dest = directory(key)
                val src = source.directory(key)
                require(src.isDirectory)
                if (dest.exists()) check(dest.deleteRecursively()) // interrupted publication of this draft
                copied.add(dest)
                check(src.copyRecursively(dest))
            }
            save(plan)
        } catch (e: Exception) {
            copied.forEach { it.deleteRecursively() }
            throw e
        }
        // An interrupted cleanup is harmless. The UI ignores a draft with the live map id.
        runCatching {
            val db = source.writableDatabase
            db.beginTransaction()
            try {
                for (table in listOf("farm","objects","survey","drift")) db.delete(table,null,null)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            source.root.deleteRecursively()
        }
        Unit
    }

    fun directory(key: String): File {
        require(key.matches(Regex("[a-f0-9-]{36}")))
        return File(root,key)
    }

    fun save(plan: FarmPlan, learned: LearnedObject? = null) = synchronized(gate) {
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
                if (fresh != null) {
                    val point = learned.cell
                    val previous = db.rawQuery("SELECT anchor_id FROM objects WHERE uid=?",
                        arrayOf(plan.places.getValue(point).uid)).use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                    if (previous != null && plan.places.values.none { it.anchor?.key == previous })
                        VisionStore.retain(db,previous,fresh,plan.places.getValue(point).label)
                }
                db.delete("survey",null,null)
                writeSurvey(db,plan.mapId,SurveyCodec.restrict(plan,plan.survey))
                db.delete("objects",null,null)
                for ((cell,obj) in plan.places) {
                    db.insertOrThrow("objects",null,ContentValues().apply {
                        put("x",cell.col)
                        put("y",cell.row)
                        put("kind",obj.kind.name)
                        put("uid",obj.uid)
                        put("rotation",obj.rotation)
                        obj.identity?.let { put("identity",it.json().toString()) }
                        put("width",obj.columns)
                        put("height",obj.rows)
                        put("shape",obj.shapeJson().toString())
                        obj.anchor?.let {
                            put("features",it.encode())
                            put("anchor_id",it.key)
                            retired.remove(it.key)
                            VisionStore.relabel(db,it.key,obj.label)
                        }
                    })
                }
                for (key in retired) VisionStore.retire(db,key)
                for (key in retired) db.delete("drift","anchor_id=?",arrayOf(key))
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            committed = true
        } finally {
            if (!committed && created) fresh?.deleteRecursively()
        }
        for (key in retired) directory(key).deleteRecursively()
        if (primary) runCatching { VisionBrain.refresh(app) }
        Unit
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

    companion object {
        internal val gate = Any()
        const val DRAFT = "farm-draft.db"
    }
}
