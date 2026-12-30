package com.wutflow.app.pool

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.wutflow.app.BuildConfig
import com.wutflow.app.sha256
import org.json.JSONObject

/** Only a completed simulation advances the seed. Process death during a
 * calculation leaves the previous checkpoint ready to replay. */
internal class PoolStore(context: Context,dbName:String="pool.db") :
    SQLiteOpenHelper(context.applicationContext,dbName,null,1) {
    private val folder=context.applicationContext.filesDir
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE state (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE records (
            seq INTEGER PRIMARY KEY, id TEXT UNIQUE NOT NULL, summary TEXT NOT NULL,
            payload TEXT NOT NULL, sharing TEXT NOT NULL DEFAULT 'local', batch TEXT)""")
        db.execSQL("CREATE INDEX waiting ON records(sharing,seq)")
        db.execSQL("CREATE TABLE outbox (digest TEXT PRIMARY KEY, bytes BLOB NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase,oldVersion: Int,newVersion: Int) =
        error("Unsupported WP storage version")

    private fun <T> transaction(work: (SQLiteDatabase)->T): T {
        val db=writableDatabase
        db.beginTransaction()
        try { return work(db).also { db.setTransactionSuccessful() } }
        finally { db.endTransaction() }
    }
    private fun read(key: String): JSONObject? =
        readableDatabase.rawQuery("SELECT value FROM state WHERE name=?",arrayOf(key)).use {
            if (it.moveToFirst()) JSONObject(it.getString(0)) else null
        }
    private fun write(key: String,value: JSONObject) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO state VALUES(?,?)",arrayOf(key,value.toString()))
    }

    fun model()=read("current")?.let(::parseModel) ?: PoolCourse.baseline
    fun officialVersion()=read("official")?.getString("version") ?: PoolCourse.baseline.version
    fun progress()=Progress(read("progress") ?: JSONObject())
    fun comparison()=read("comparison")
    fun history()=readableDatabase.rawQuery(
        "SELECT summary FROM records ORDER BY seq DESC LIMIT 12",null).use {
        buildList { while (it.moveToNext()) add(it.getString(0)) }
    }
    fun count(status: String)=readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM records WHERE sharing=?",arrayOf(status)).use { it.moveToFirst(); it.getInt(0) }

    private fun add(item: JSONObject,summary: String,share:Boolean=false) {
        val payload=item.toString()
        check(payload.toByteArray().size<=198_000)
        writableDatabase.execSQL("INSERT INTO records(id,summary,payload,sharing) VALUES(?,?,?,?)",
            arrayOf(item.getString("id"),summary,payload,if (share) "queued" else "local"))
    }

    fun screenResult()=read("screen-result")?.getString("text")
    fun pulls()=PullHistory(read("pull-history") ?: JSONObject())
    fun saveObserved(record: JSONObject,share:Boolean=false) = transaction {
        val stroke=record.optJSONObject("stroke")
        if (stroke!=null && stroke.optBoolean("cue_continuous") && stroke.has("speed")) {
            val history=pulls()
            history.accept(stroke)
            write("pull-history",history.data)
        }
        if (record.has("forecast")) write("screen-result",JSONObject().put("text",PoolForecast.describe(record)))
        val detail=stroke?.let { "ดึง ${(100*it.getDouble("pull")).toInt()}% • วิ่ง ${it.opt("travel") ?: "–"} • " }.orEmpty()
        val label=if (record.has("forecast")) "มีคำทาย" else "ภาพจริง"
        add(record,detail+label+" • ${record.getJSONArray("trajectories").length()} จุด • "+
            if (record.getString("failed_cases")=="none") "หยุดแล้ว" else "ข้อมูลไม่ครบ",share)
    }

    fun saveScreen(record:JSONObject) {
        val frames=record.getJSONArray("frames")
        val diagnostics=record.optJSONArray("diagnostics")
        val missing=(0 until frames.length()).count { frames.getJSONArray(it).isNull(1) }
        val partial=if (diagnostics==null) 0 else (0 until diagnostics.length()).count {
            !frames.getJSONArray(it).isNull(1) && diagnostics.getJSONArray(it).getString(0)!="OK"
        }
        val summary="เต็มจอ WP • ${frames.length()} เฟรม • อ่านบางส่วน $partial • อ่านไม่ได้ $missing"
        transaction {
            add(record,summary,true)
            write("last-screen",JSONObject().put("summary",summary))
        }
    }

    fun experiment(learn: Boolean,share:Boolean=false): Pair<Experiment,JSONObject> {
        // Check before generating a new run. Retain every committed experiment.
        check(folder.usableSpace>32L*1024*1024)
        val model=model()
        val p=progress()
        val bin=p.bin()
        val time=System.currentTimeMillis()
        val e=PoolCourse.measure(p.scenario(bin),model)
        val record=PoolData.record(BuildConfig.VERSION_NAME,model,p.stage,bin,e,time)
        p.markReview(record)
        val stage=p.stage
        p.accept(record)
        val summary="#${p.total} • ขั้น $stage • Δ ${e.errors.final.rounded()} • "+
            if (record.getBoolean("passed")) "ผ่าน" else "ทบทวน"
        val estimate=if (learn && record.getBoolean("usable"))
            PoolLearning.estimate(e.runs.first(),model.k) else null
        val next=estimate?.let {
            val components=model.version.split('.')
            val revision=components.last().toInt()+1
            if (revision>99_999) null else Model("${components[0]}.${components[1]}.$revision",it)
        }
        val scores=next?.let { PoolLearning.approve(model,it) }
        val report=p.report()
        transaction {
            check(progress().total+1==p.total && model()==model)
            if (next!=null && scores!=null) activate(model,next,scores)
            comparison()?.let { report.put("comparison",it) }
            record.put("training_reports",report)
            add(record,summary,share)
            write("progress",p.state)
        }
        return e to report
    }

    private fun activate(before: Model,after: Model,scores: Pair<Score,Score>) {
        write("previous",before.json())
        write("previous-official",read("official") ?: JSONObject().put("version",PoolCourse.baseline.version))
        write("current",after.json())
        write("comparison",JSONObject().put("old",before.version).put("new",after.version)
            .put("old_error",scores.first.final.rounded()).put("new_error",scores.second.final.rounded()))
    }

    fun install(new: Model): Boolean {
        val old=model()
        val scores=PoolLearning.approve(old,new) ?: return false
        return transaction {
            if (model()!=old) false else { activate(old,new,scores); true }
        }
    }

    /** Downloaded data passes the same held-out model gate as an import.
     * Persist the channel marker in the same SQLite transaction as the model. */
    fun installOfficial(verified:PoolRelease.Verified):Boolean {
        val old=model()
        val official=officialVersion()
        val new=verified.model
        if(!PoolRelease.newer(new.version,official))return false
        val historyKey="wp-signed-${new.version}"
        if(read(historyKey)?.getString("sha256")?.let{it!=verified.sha256}==true)return false
        // A local learned model may have the same numeric revision. Score
        // coefficients independently, not by its locally generated version.
        val scores=PoolLearning.approve(old,new,allowVersionCollision=true) ?: return false
        return transaction {
            if(model()!=old || officialVersion()!=official ||
                read(historyKey)?.getString("sha256")?.let{it!=verified.sha256}==true) false else {
                activate(old,new,scores)
                val marker=JSONObject().put("version",new.version).put("sha256",verified.sha256)
                write("official",marker)
                write(historyKey,marker)
                true
            }
        }
    }

    fun rollback()=transaction { db ->
        val previous=read("previous") ?: return@transaction false
        parseModel(previous)
        write("current",previous)
        read("previous-official")?.let{write("official",it)}
        db.execSQL("DELETE FROM state WHERE name IN ('previous','comparison','previous-official')")
        true
    }

    // One explicit confirmation applies only to records visible at that time.
    fun lastId()=readableDatabase.rawQuery("SELECT MAX(seq) FROM records",null).use {
        it.moveToFirst(); it.getLong(0)
    }
    fun confirm(upTo: Long) {
        writableDatabase.execSQL("UPDATE records SET sharing='queued' WHERE sharing='local' AND seq<=?",arrayOf(upTo))
    }

    /** Freeze exact bytes before opening the socket. Later records cannot
     * change the idempotency key after a timeout or a process restart. */
    fun nextBatch(): ByteArray? = transaction { db ->
        db.rawQuery("SELECT bytes FROM outbox LIMIT 1",null).use {
            if (it.moveToFirst()) return@transaction it.getBlob(0)
        }
        val items=mutableListOf<JSONObject>()
        var bytes=0
        db.rawQuery("SELECT payload FROM records WHERE sharing='queued' ORDER BY seq LIMIT 12",null).use {
            while (it.moveToNext()) {
                val text=it.getString(0)
                bytes+=text.toByteArray().size
                if (bytes>199_000) break
                val item=JSONObject(text)
                val screen=item.getString("source")=="screen"
                if (screen && items.isNotEmpty()) break
                items+=item
                if (screen) break
            }
        }
        if (items.isEmpty()) return@transaction null
        val payload=PoolData.replayTrace(items)
        val digest=payload.sha256()
        db.execSQL("INSERT INTO outbox VALUES(?,?)",arrayOf(digest,payload))
        for (item in items) db.execSQL("UPDATE records SET batch=? WHERE id=?",arrayOf(digest,item.getString("id")))
        payload
    }

    fun transfer(message:String,percent:Int) {
        write("transfer",JSONObject().put("message",message).put("percent",percent))
    }

    fun delivery():String {
        val state=read("transfer")
        val receipt=read("last-delivery")
        val pending=count("received")
        val waiting=count("queued")
        val current=if (state!=null && (waiting>0 || pending>0 || state.optInt("percent")<0))
            "\n${state.getString("message")}"+if (state.optInt("percent")>=0) " ${state.getInt("percent")}%" else "" else ""
        val times=receipt?.let {
            val elapsed=it.optLong("wait_ms",(System.currentTimeMillis()-it.getLong("at")).coerceAtLeast(0))
            "\nชุดล่าสุด • สร้าง MP4 ${it.getLong("encode_ms")} ms • ส่ง ${it.getLong("send_ms")} ms • รอใบรับ ${elapsed/1000} วิ"
        }.orEmpty()
        val capture=read("last-screen")?.let { "\nคลิปล่าสุด • "+it.getString("summary") }.orEmpty()
        return "ในเครื่อง ${count("local")} • รอส่ง $waiting\nส่งถึง Cloudflare แล้ว ${pending+count("stored")}\nรอตรวจ $pending • ปิดคิว ${count("stored")}"+current+times+capture
    }

    fun receipts()=readableDatabase.rawQuery("SELECT value FROM state WHERE name LIKE 'receipt-%' ORDER BY rowid",null).use {
        buildList { while(it.moveToNext()) add(JSONObject(it.getString(0))) }
    }

    fun received(hash: String,receipt:JSONObject)=transaction { db ->
        require(receipt.getString("key")==hash)
        write("receipt-$hash",receipt)
        write("last-delivery",receipt)
        db.execSQL("UPDATE records SET sharing='received' WHERE batch=?",arrayOf(hash))
        db.execSQL("DELETE FROM outbox WHERE digest=?",arrayOf(hash))
    }

    fun stored(receipt:JSONObject)=transaction { db ->
        val key=receipt.getString("key")
        db.execSQL("UPDATE records SET sharing='stored' WHERE batch=? AND sharing='received'",arrayOf(key))
        db.execSQL("DELETE FROM state WHERE name=?",arrayOf("receipt-$key"))
        if (read("last-delivery")?.getString("key")==key) {
            write("last-delivery",receipt.put("wait_ms",(System.currentTimeMillis()-receipt.getLong("at")).coerceAtLeast(0)))
        }
    }
}
