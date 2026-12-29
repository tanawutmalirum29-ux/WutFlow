package com.wutflow.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/** Only user choices survive a cold start. A pending edit is the latest
 * user choice. The live index, deadlines and observations are never serialized. */
internal object PlotCodec {
    fun encode(p: PlotPlan): String {
        val value = p.pending ?: p.rotation
        return JSONObject().put("slot", p.slot).put("geometry", p.geometry)
            .put("enabled", p.enabled).put("priority", p.priority)
            .put("rotation", JSONObject().put("repeat", value.repeat)
                .put("crops", JSONArray(value.crops.map { it.name }))).toString()
    }

    fun decode(data: String): PlotPlan = with(JSONObject(data)) {
        val value = optJSONObject("pending") ?: getJSONObject("rotation")
        val items = value.getJSONArray("crops")
        val order = Rotation(List(items.length()) { Crop.valueOf(items.getString(it)) }, value.getBoolean("repeat"))
        PlotPlan(getString("slot"), getString("geometry"), order, getBoolean("enabled"), getInt("priority"))
    }
}

internal class PlantingStore(context: Context, name: String = "planting.db") :
    SQLiteOpenHelper(context.applicationContext, name, null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE plans(slot TEXT PRIMARY KEY, payload TEXT NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Discard 0.10.0 operational history and rewrite only known settings.
            val plans = read(db)
            db.execSQL("DROP TABLE IF EXISTS events")
            db.delete("plans", null, null)
            plans.values.forEach { write(db, it) }
        }
    }

    fun load() = read(readableDatabase)
    private fun read(db: SQLiteDatabase) = db.rawQuery("SELECT slot,payload FROM plans", null).use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                val slot = rows.getString(0)
                val p = runCatching { PlotCodec.decode(rows.getString(1)) }.getOrNull()
                // Corrupt or unrecognised rows do not arm another plan.
                if (p?.slot == slot) put(slot, p)
            }
        }
    }

    private fun write(db: SQLiteDatabase, plan: PlotPlan) {
        db.execSQL("INSERT OR REPLACE INTO plans VALUES(?,?)", arrayOf(plan.slot, PlotCodec.encode(plan)))
    }
    fun save(plan: PlotPlan) = write(writableDatabase, plan)
}

/** Session snapshots and decisions live only on the main looper.
 * A single FIFO writer commits explicit settings edits across service restarts. */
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
            val result = runCatching { store.load() }
            main.post {
                result.onSuccess { plans ->
                    saved.putAll(plans)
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

    fun save(plan: PlotPlan, message: String, edit: Boolean = false, failedEdit: (() -> Unit)? = null, committed: (() -> Unit)? = null) {
        if (!ready || failed) { failedEdit?.invoke(); return }
        if (!edit) {
            saved[plan.slot] = plan
            log(message)
            committed?.invoke()
            return
        }
        onEdit?.invoke()
        disk.execute {
            val success = runCatching { store.save(plan) }.isSuccess
            main.post {
                if (!success) {
                    failed = true
                    failedEdit?.invoke()
                    if (onError == null) android.widget.Toast.makeText(storeContext,
                        "บันทึกแผนไม่ได้ • Could not save plan", android.widget.Toast.LENGTH_LONG).show()
                    else onError?.invoke()
                } else if (!failed) {
                    saved[plan.slot] = plan
                    log(message)
                    committed?.invoke()
                } else failedEdit?.invoke()
            }
        }
    }

    fun close() {
        onEdit = null
        onError = null
        disk.execute { store.close() }
    }

    companion object { private val disk = Executors.newSingleThreadExecutor() }
}
