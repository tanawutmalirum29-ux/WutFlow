package com.wutflow.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/** IDs and list positions are persisted independently. Two successive wheat entries
 * are two steps. No game screenshots, touch coordinates or running flag are saved. */
internal object PlotCodec {
    private fun Rotation.json() = JSONObject()
        .put("crops", JSONArray(crops.map { it.name })).put("repeat", repeat)

    private fun rotation(j: JSONObject): Rotation {
        val items = j.getJSONArray("crops")
        return Rotation(List(items.length()) { Crop.valueOf(items.getString(it)) }, j.getBoolean("repeat"))
    }

    fun encode(p: PlotPlan) = JSONObject().apply {
        put("slot", p.slot)
        put("geometry", p.geometry)
        put("rotation", p.rotation.json())
        put("enabled", p.enabled)
        put("priority", p.priority)
        put("index", p.index)
        put("pending", p.pending?.json())
        put("phase", p.phase.name)
        put("current", p.current?.let { JSONObject().put("id", it.id).put("th", it.th).put("en", it.en) })
        put("planted", p.plantedAt)
        put("due", p.due)
        put("checked", p.checkedAt)
        put("similarity", p.similarity)
        put("wake", p.wake)
        put("failures", p.failures)
        put("completed", p.completed)
        put("sowMs", p.sowMs)
        put("reapMs", p.reapMs)
    }.toString()

    fun decode(data: String): PlotPlan = with(JSONObject(data)) {
        PlotPlan(getString("slot"), getString("geometry"), rotation(getJSONObject("rotation")),
            getBoolean("enabled"), getInt("priority"), getInt("index"),
            optJSONObject("pending")?.let(::rotation), PlotPhase.valueOf(getString("phase")),
            if (isNull("current")) null else getJSONObject("current").let {
                FieldCrop(it.getString("id"), it.getString("th"), it.getString("en"))
            },
            getLong("planted"), getLong("due"), getLong("checked"),
            if (isNull("similarity")) null else getDouble("similarity"),
            getLong("wake"), getInt("failures"), getLong("completed"), getLong("sowMs"), getLong("reapMs"))
    }
}

/** Keep the original farm.db and the separate AI training schema untouched. */
internal class PlantingStore(context: Context, name: String = "planting.db") :
    SQLiteOpenHelper(context.applicationContext, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE plans(slot TEXT PRIMARY KEY, payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY, slot TEXT NOT NULL, at_ms INTEGER NOT NULL, event TEXT NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun load() = readableDatabase.rawQuery("SELECT slot,payload FROM plans", null).use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                val slot = rows.getString(0)
                val p = runCatching { PlotCodec.decode(rows.getString(1)) }.getOrNull()
                // Corrupt or unrecognised rows do not arm another plan.
                if (p?.slot == slot) put(slot, p)
            }
        }
    }

    fun recent() = readableDatabase.rawQuery("SELECT event FROM events ORDER BY id DESC LIMIT 6", null).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

    fun save(plan: PlotPlan, event: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR REPLACE INTO plans VALUES(?,?)", arrayOf(plan.slot, PlotCodec.encode(plan)))
            db.execSQL("INSERT INTO events(slot,at_ms,event) VALUES(?,?,?)",
                arrayOf<Any>(plan.slot, System.currentTimeMillis(), event))
            db.execSQL("DELETE FROM events WHERE id <= (SELECT MAX(id)-200 FROM events)")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

/** All snapshots belong to the main looper. One FIFO writer spans service restarts.
 * Continuations (especially a pre-drag checkpoint) only run after SQLite commit. */
internal class PlantingBook(context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val storeContext = context.applicationContext
    private val store = PlantingStore(storeContext)
    private val saved = mutableMapOf<String, PlotPlan>()
    private val events = ArrayDeque<String>()
    val recent get() = events.toList()
    var ready = false
        private set
    var failed = false
        private set
    var onEdit: (() -> Unit)? = null
    var onError: (() -> Unit)? = null

    fun load(done: () -> Unit) {
        disk.execute {
            val result = runCatching { store.load() to store.recent() }
            main.post {
                result.onSuccess { (plans, logs) ->
                    saved.putAll(plans)
                    events.addAll(logs)
                    ready = true
                }.onFailure { failed = true }
                done()
            }
        }
    }

    fun plan(p: LayoutPoint): PlotPlan {
        val stored = saved[p.slot] ?: return PlotPlan.from(p)
        return if (stored.geometry == PlotPlan.key(p)) stored
            else stored.copy(phase = PlotPhase.MAP, enabled = false)
    }

    fun log(message: String) {
        events.addFirst(message)
        if (events.size > 6) events.removeLast()
    }

    fun save(plan: PlotPlan, message: String, edit: Boolean = false, committed: (() -> Unit)? = null) {
        if (!ready || failed) return
        saved[plan.slot] = plan
        disk.execute {
            val success = runCatching { store.save(plan, message) }.isSuccess
            main.post {
                if (!success) {
                    failed = true
                    if (onError == null) android.widget.Toast.makeText(storeContext,
                        "บันทึกแผนไม่ได้ • Could not save plan", android.widget.Toast.LENGTH_LONG).show()
                    else onError?.invoke()
                } else if (!failed) {
                    log(message)
                    committed?.invoke()
                }
            }
        }
        if (edit) onEdit?.invoke()
    }

    fun close() {
        onEdit = null
        onError = null
        disk.execute { store.close() }
    }

    companion object { private val disk = Executors.newSingleThreadExecutor() }
}
