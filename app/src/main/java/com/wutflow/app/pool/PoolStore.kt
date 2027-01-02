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
    SQLiteOpenHelper(context.applicationContext,dbName,null,3) {
    private val folder=context.applicationContext.filesDir
    private val assets=context.applicationContext.assets
    override fun onCreate(db: SQLiteDatabase) {
        LearningStore.create(db)
        db.execSQL("CREATE TABLE state (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE records (
            seq INTEGER PRIMARY KEY, id TEXT UNIQUE NOT NULL, summary TEXT NOT NULL,
            payload TEXT NOT NULL, sharing TEXT NOT NULL DEFAULT 'local', batch TEXT, source TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX waiting ON records(sharing,seq)")
        db.execSQL("CREATE TABLE outbox (digest TEXT PRIMARY KEY, bytes BLOB NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase,oldVersion: Int,newVersion: Int) {
        require(oldVersion in 1..2 && newVersion==3)
        if (oldVersion==1) migrateRecords(db)
        LearningStore.create(db)
    }
    private fun migrateRecords(db:SQLiteDatabase) {
        // Do not depend on SQLite JSON1 (older Android). Keep every payload,
        // batch digest, pending upload and receipt byte-for-byte.
        db.execSQL("ALTER TABLE records ADD COLUMN source TEXT NOT NULL DEFAULT 'unknown'")
        db.rawQuery("SELECT seq,payload FROM records ORDER BY seq",null).use { rows ->
            while (rows.moveToNext()) {
                val source=runCatching { JSONObject(rows.getString(1)).getString("source") }.getOrNull() ?: continue
                db.execSQL("UPDATE records SET source=? WHERE seq=?",arrayOf<Any>(source,rows.getLong(0)))
            }
        }
    }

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

    // Separate local laboratory journal. Never queue these paths in the
    // signed learner, normal record outbox or another game's data.
    private fun gridKey(model:Model)=if(model.dynamics==PoolDynamics.DEFAULT && model.formulaVersion==null)
        "grid-v1/${model.version}/${model.k.values().joinToString(",")}"
        else "grid-v2/${PoolRelease.digest(model.json().toString().encodeToByteArray())}"
    fun gridBook(model:Model=model()):GridBook {
        read(gridKey(model))?.let{return GridBook(it)}
        val seed=assets.open("wp-grid-v1.json").bufferedReader().use{JSONObject(it.readText())}
        return if(parseModel(seed.getJSONObject("model"))==model) GridBook(seed) else GridBook()
    }
    fun saveGrid(state:JSONObject,item:JSONObject)=transaction { db ->
        val model=parseModel(item.getJSONObject("observed").getJSONObject("model"))
        db.execSQL("CREATE TABLE IF NOT EXISTS grid_shots (id TEXT PRIMARY KEY, payload TEXT NOT NULL)")
        db.execSQL("INSERT INTO grid_shots VALUES(?,?)",arrayOf(item.getString("id"),item.toString()))
        write(gridKey(model),state)
    }

    private fun rawModel()=read("current")?.let(::parseModel) ?: PoolCourse.baseline
    private fun formulaPack()=read("wp-formula-pack")?.let(PoolFormulaChannel::restore)
    fun formulaVersion()=formulaPack()?.version ?: "0.0.0"
    private fun deviceValues()=read("wp-formula-device")?.let{PoolFormulaChannel.values(it)} ?: emptyMap()
    fun deviceFormulaCount()=deviceValues().size
    fun deviceFormulaValues()=deviceValues().toMap()
    private fun formulaBase()=rawModel().let{formulaPack()?.apply(it) ?: it}
    fun model()=PoolFormulaChannel.merge(formulaBase(),deviceValues())
    fun installFormula(pack:PoolFormulaChannel.Pack)=transaction {
        val old=formulaPack()
        if(!PoolRelease.newer(pack.version,old?.version ?: "0.0.0"))return@transaction false
        // Preserve a verifiable saved experiment before the base changes.
        preserveTrial()
        if(old==null) {
            val learned=PoolFormulaChannel.deviceEdits(emptyMap(),rawOriginal(),rawModel())
            val local=learned+deviceValues()
            if(local.isNotEmpty())write("wp-formula-device",JSONObject(local))
        }
        write("wp-formula-pack",pack.json())
        true
    }
    private fun preserveTrial() {
        val raw=runCatching{read("wp-live-experiment")}.getOrNull() ?: return
        val active=PoolPhysicsProfile.active(BuildConfig.VERSION_CODE,original(),model())
        val trial=runCatching{active.restorePrevious(raw)}.getOrNull() ?: return
        val delta=PoolFormulaChannel.deviceEdits(emptyMap(),active.model,trial.model)
        write("wp-formula-trial",JSONObject(delta))
    }
    fun applyDeviceFormula(profile:PoolPhysicsProfile)=transaction {
        val current=PoolPhysicsProfile.active(BuildConfig.VERSION_CODE,original(),model())
        require(profile.origin==PhysicsOrigin.EXPERIMENT && profile.baseDigest==current.digest)
        val next=PoolFormulaChannel.deviceEdits(deviceValues(),current.model,profile.model)
        write("wp-formula-device",JSONObject(next))
    }
    fun clearDeviceFormula()=transaction {
        write("wp-formula-device",JSONObject())
    }
    fun followGlobalFormula(id:String)=transaction {
        require(PoolParameter.lookup(id).editable)
        write("wp-formula-device",JSONObject(deviceValues()-id))
    }
    fun officialVersion()=read("official")?.getString("version") ?: PoolCourse.baseline.version
    // Only a verified install or the embedded baseline can supply Original.
    // A locally trained "current" can reuse an official version number.
    private fun rawOriginal():Model {
        val version=officialVersion()
        val snapshot=read("wp-original-$version") ?: return PoolCourse.baseline
        val data=snapshot.getString("payload")
        return if (data.toByteArray().sha256()==snapshot.optString("digest"))
            parseModel(JSONObject(data)).takeIf { it.version==version } ?: PoolCourse.baseline
        else PoolCourse.baseline
    }
    fun original():Model=rawOriginal().let{formulaPack()?.apply(it) ?: it}
    // Read the installed pair and both measured inputs at one SQLite boundary.
    // Old databases have no experiment row. No migration writes to "current".
    fun livePhysics()=transaction {
        val raw=try { read("wp-live-experiment") } catch (_:org.json.JSONException) { JSONObject() }
        val active=PoolPhysicsProfile.active(BuildConfig.VERSION_CODE,original(),model())
        val previous=raw?.let{runCatching{active.restorePrevious(it)}.getOrNull()}
        // Only rebase a saved trial across a changed, well-formed base.
        // A corrupt primary or a bad digest for the same base is rejected,
        // not silently masked by the independent recovery copy.
        val canRebase=raw!=null && raw.optString("game")=="pool" &&
            raw.optString("origin")==PhysicsOrigin.EXPERIMENT.name &&
            raw.optString("base").matches(Regex("[a-f0-9]{64}")) &&
            raw.optString("digest").matches(Regex("[a-f0-9]{64}")) &&
            raw.optString("base")!=active.digest && raw.optJSONObject("edits")!=null
        val fallback=if(canRebase)runCatching{read("wp-formula-trial")?.let{PoolFormulaChannel.values(it)}}.getOrNull() else null
        val saved=previous?.saveAgainst(active) ?: fallback?.takeIf{it.isNotEmpty()}?.let{
            active.experiment(it,1L).saveAgainst(active)
        } ?: raw
        PoolLiveLab(BuildConfig.VERSION_CODE,original(),model(),physicsExpert(),pulls(),saved)
    }

    fun saveLiveExperiment(profile:PoolPhysicsProfile)=transaction {
        // Reject even a same-version replacement while a lab session was open.
        val active=PoolPhysicsProfile.active(BuildConfig.VERSION_CODE,original(),model())
        write("wp-live-experiment",profile.saveAgainst(active))
        write("wp-formula-trial",JSONObject(PoolFormulaChannel.deviceEdits(emptyMap(),active.model,profile.model)))
    }

    fun practiceWinner()=PracticeArchive(writableDatabase,original()).latest()?.approved()
    fun progress()=Progress(read("progress") ?: JSONObject())
    fun comparison()=read("comparison")
    fun history()=readableDatabase.rawQuery(
        "SELECT summary FROM records ORDER BY seq DESC LIMIT 12",null).use {
        buildList { while (it.moveToNext()) add(it.getString(0)) }
    }
    fun count(status: String)=readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM records WHERE sharing=?",arrayOf(status)).use { it.moveToFirst(); it.getInt(0) }

    private fun add(item: JSONObject,summary: String,share:Boolean=false,linked:Boolean=false) {
        val payload=item.toString()
        check(payload.toByteArray().size<=198_000)
        writableDatabase.execSQL("INSERT INTO records(id,summary,payload,sharing,source) VALUES(?,?,?,?,?)",
            arrayOf(item.getString("id"),summary,payload,if (linked) "linked" else if (share) "queued" else "local",item.getString("source")))
    }

    fun screenResult()=read("screen-result")?.getString("text")
    fun pulls()=PullHistory(read("pull-history") ?: JSONObject())
    fun powerHistory()=PowerHistory(read("power-v1") ?: JSONObject())
    fun lastPower()=read("last-power")?.getString("text")
    private fun physicsExpertState():JSONObject=read("physics-expert-v1") ?: runCatching {
        assets.open("wp-physics-expert-seed-v1.json").bufferedReader().use {
            val seed=JSONObject(it.readText())
            require(seed.getInt("schema")==1 && seed.getInt("active_outputs")==0)
            seed.getJSONObject("state")
        }
    }.getOrDefault(JSONObject())
    fun physicsExpertSummary():String {
        val learner=PoolExpertTrainer(physicsExpertState())
        return "WP Expert • หลักฐานจริง ${learner.exampleCount()} ค่า • เปิดใช้ผลเรียนรู้ ${learner.model().activeOutputs}/6"
    }
    fun physicsExpert()=PoolExpertTrainer(physicsExpertState()).model()
    fun saveObserved(record: JSONObject,share:Boolean=false,linked:Boolean=false,expertSession:String?=null,updateLearning:Boolean=true) = transaction {
        val replaySnapshot=record.remove("wp_replay_private") as? JSONObject
        if(replaySnapshot!=null && record.optString("source")=="observation") {
            writableDatabase.execSQL("CREATE TABLE IF NOT EXISTS wp_replay_private (id TEXT PRIMARY KEY, session TEXT, snapshot TEXT NOT NULL)")
            writableDatabase.execSQL("INSERT INTO wp_replay_private VALUES(?,?,?)",
                arrayOf(record.getString("id"),expertSession,replaySnapshot.toString()))
        }
        if(updateLearning && expertSession!=null && record.optString("source")=="observation") {
            val examples=PoolExpertEvidence.extract(record)
            if(examples.isNotEmpty()) {
                record.put("physics_session",expertSession).put("physics_examples",org.json.JSONArray(examples.map { it.json() }))
                val trainer=PoolExpertTrainer(physicsExpertState())
                write("physics-expert-v1",trainer.accept(expertSession,examples,model().k.cushion))
                record.put("physics_expert_outputs",trainer.model().activeOutputs)
            }
        }
        val stroke=record.optJSONObject("stroke")
        val power=record.optJSONObject("power_action")
        val measured=power?.optString("status")=="MEASURED"
        if (power!=null) {
            val history=powerHistory()
            if (updateLearning) history.accept(record)
            write("power-v1",history.data)
            val hit=record.optJSONObject("impact")
            val detail=buildString {
                append("เป้า ${power.getInt("target_pct")}% • วัด ")
                append(if (measured) "%.1f%% • Δ %+.1f จุด".format(power.getDouble("measured_pct"),power.getDouble("error_pct")) else "ไม่ได้")
                append("\nเล็ง %.1f° • ลาก %d px • %d ms".format(power.getDouble("aim_deg"),power.getInt("drag_px"),power.getInt("drag_ms")))
                if (power.has("tip_px")) append(" • ปลายไม้ขยับ %.1f px".format(power.getDouble("tip_px")))
                append("\nลูกขาววิ่ง ${stroke?.opt("travel") ?: "–"} • ความเร็วลูกเป้าหลังชน ${hit?.opt("post_speed") ?: "–"}")
                append("\nจุดชน ${hit?.opt("point") ?: "–"} • คลาดเคลื่อน ${power.opt("touch_error") ?: "–"}")
            }
            write("last-power",JSONObject().put("text",detail))
        }
        if (updateLearning && stroke!=null && stroke.optBoolean("cue_continuous") && stroke.has("speed") &&
            (power==null || measured && record.optString("failed_cases")=="none")) {
            val history=pulls()
            history.accept(stroke)
            write("pull-history",history.data)
        }
        if (record.has("forecast") || record.has("roll_predictions")) {
            val rolls=record.optJSONArray("roll_predictions")
            val measured=if(rolls==null) emptyList() else (0 until rolls.length()).map { rolls.getJSONObject(it) }
                .filter { it.optString("status")=="MEASURED" }
            val text=buildString {
                if(record.has("forecast")) append(PoolForecast.describe(record))
                if(rolls!=null) {
                    if(isNotEmpty()) append("\n")
                    append("จุดหยุดหลังกลิ้ง • ยืนยัน ${measured.size}/${rolls.length()} ลูก")
                    measured.forEach { r ->
                        val point=r.getJSONArray("from")
                        val label=if (r.getInt("ball")==0) "ลูกขาว" else "ลูกจาก %.1f%%, %.1f%%".format(
                            point.getDouble(0)*100,point.getDouble(1)*100)
                        append("\n$label • ขอบ ${r.getJSONArray("rails").length()} • คลาด ${"%.2f".format(r.getDouble("error")*100)}% ของความสูงโต๊ะ")
                    }
                }
            }
            write("screen-result",JSONObject().put("text",text))
        }
        val detail=stroke?.let { "ดึง ${(100*it.getDouble("pull")).toInt()}% • วิ่ง ${it.opt("travel") ?: "–"} • " }.orEmpty()
        val label=if (record.has("forecast")) "มีคำทาย" else "ภาพจริง"
        val bar=power?.let { "เป้า ${it.getInt("target_pct")}% • วัด ${it.opt("measured_pct") ?: "–"}% • " }.orEmpty()
        add(record,bar+detail+label+" • ${record.getJSONArray("trajectories").length()} จุด • "+
            if (record.getString("failed_cases")=="none") "หยุดแล้ว" else "ข้อมูลไม่ครบ",share,linked)
    }

    /** Local-only reads for Lab/bridge. No new public or upload endpoint. */
    fun replayIndex(limit:Int=50,beforeSeq:Long=Long.MAX_VALUE):org.json.JSONArray {
        require(limit in 1..200 && beforeSeq>0)
        val db=readableDatabase
        val exists=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='wp_replay_private'",null)
            .use { it.moveToFirst() }
        val sql=if(exists)
            "SELECT r.seq,r.id,s.session,s.id FROM records r LEFT JOIN wp_replay_private s ON r.id=s.id WHERE r.source='observation' AND r.seq<? ORDER BY r.seq DESC LIMIT ?"
        else "SELECT seq,id,NULL,NULL FROM records WHERE source='observation' AND seq<? ORDER BY seq DESC LIMIT ?"
        return db.rawQuery(sql,arrayOf(beforeSeq.toString(),limit.toString())).use { rows->
            org.json.JSONArray().also { a->
                while(rows.moveToNext()) a.put(JSONObject().put("seq",rows.getLong(0)).put("shot_id",rows.getString(1))
                    .put("session_id",rows.getString(2)).put("has_snapshot",!rows.isNull(3)))
            }
        }
    }

    fun replayShot(id:String,a:PoolPhysicsProfile?=null,b:PoolPhysicsProfile?=null,allowEndpointOnly:Boolean=false):JSONObject? {
        require(id.length in 1..128)
        val db=readableDatabase
        val record=db.rawQuery("SELECT payload FROM records WHERE id=? AND source='observation'",arrayOf(id)).use {
            if(it.moveToFirst()) JSONObject(it.getString(0)) else null
        } ?: return null
        val exists=db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='wp_replay_private'",null)
            .use { it.moveToFirst() }
        val snapshot=if(!exists) null else db.rawQuery("SELECT snapshot FROM wp_replay_private WHERE id=?",arrayOf(id)).use {
            if(it.moveToFirst()) JSONObject(it.getString(0)) else null
        }
        return PoolShotComparison.compare(record,snapshot,a,b,allowEndpointOnly)
    }

    fun saveScreen(record:JSONObject) {
        val frames=record.getJSONArray("frames")
        val diagnostics=record.optJSONArray("diagnostics")
        val overlays=(0 until frames.length()).count { diagnostics?.getJSONArray(it)?.getString(0)=="OVERLAY" }
        val missing=(0 until frames.length()).count { frames.getJSONArray(it).isNull(1) }
        val partial=if (diagnostics==null) 0 else (0 until diagnostics.length()).count {
            !frames.getJSONArray(it).isNull(1) && diagnostics.getJSONArray(it).getString(0)!="OK"
        }
        val summary="เต็มจอ WP • ${record.optLong("captured_frames",frames.length().toLong())} เฟรม (รายงาน ${frames.length()}) • ครบ ${frames.length()-partial-missing} • อ่านบางส่วน $partial • อ่านไม่ได้ ${missing-overlays} • หน้าผลเกม $overlays"
        transaction {
            add(record,summary,false)
            write("last-screen",JSONObject().put("summary",summary))
        }
    }

    fun experiment(learn: Boolean,share:Boolean=false): Pair<Experiment,JSONObject> {
        // Check before generating a new run. Retain every committed experiment.
        check(folder.usableSpace>32L*1024*1024)
        val model=rawModel()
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
            check(progress().total+1==p.total && rawModel()==model)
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
        val old=rawModel()
        val scores=PoolLearning.approve(old,new) ?: return false
        return transaction {
            if (rawModel()!=old) false else { activate(old,new,scores); true }
        }
    }

    /** Downloaded data passes the same held-out model gate as an import.
     * Persist the channel marker in the same SQLite transaction as the model. */
    fun installOfficial(verified:PoolRelease.Verified):Boolean {
        val old=rawModel()
        val official=officialVersion()
        val new=verified.model
        if(!PoolRelease.newer(new.version,official))return false
        val historyKey="wp-signed-${new.version}"
        if(read(historyKey)?.getString("sha256")?.let{it!=verified.sha256}==true)return false
        // A local learned model may have the same numeric revision. Score
        // coefficients independently, not by its locally generated version.
        val scores=PoolLearning.approve(old,new,allowVersionCollision=true) ?: return false
        return transaction {
            if(rawModel()!=old || officialVersion()!=official ||
                read(historyKey)?.getString("sha256")?.let{it!=verified.sha256}==true) false else {
                activate(old,new,scores)
                val marker=JSONObject().put("version",new.version).put("sha256",verified.sha256)
                val payload=new.json().toString()
                write("wp-original-${new.version}",JSONObject().put("payload",payload)
                    .put("digest",payload.toByteArray().sha256()))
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
        writableDatabase.execSQL("UPDATE records SET sharing='queued' WHERE sharing='local' AND source='simulator' AND seq<=?",arrayOf(upTo))
    }

    fun confirmScreen(id:String) {
        writableDatabase.execSQL("UPDATE records SET sharing='queued' WHERE source='screen' AND id=? AND sharing='local'",arrayOf(id))
    }
    fun screenStatus(id:String):String?=readableDatabase.rawQuery(
        "SELECT sharing FROM records WHERE id=? AND source='screen'",arrayOf(id)).use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    fun pauseScreen(id:String)=transaction { db ->
        db.execSQL("DELETE FROM outbox WHERE digest IN (SELECT batch FROM records WHERE id=? AND source='screen' AND sharing='queued')",arrayOf(id))
        db.execSQL("UPDATE records SET sharing='local',batch=NULL WHERE id=? AND source='screen' AND sharing='queued'",arrayOf(id))
    }
    fun lastScreenOffer(context:Context):PoolClipOffer?=readableDatabase.rawQuery(
        "SELECT payload FROM records WHERE source='screen' AND sharing='local' ORDER BY seq DESC",null).use {
        while(it.moveToNext()) {
            val item=JSONObject(it.getString(0))
            val file=PoolScreenClip.path(context,item)
            if(file.exists()) {
                val duration=runCatching { PoolReplay.duration(file) }.getOrNull() ?: continue
                return@use PoolClipOffer(item.getString("id"),file.length(),duration)
            }
        }
        null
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

    fun delivery():String = transaction { db ->
        val state=read("transfer")
        val receipt=read("last-delivery")
        val now=System.currentTimeMillis()
        val pending=count("received")
        val closed=count("stored")
        val verified=mutableSetOf<String>()
        val batches=mutableSetOf<String>()
        val sources=mutableMapOf<String,Int>()
        var queued=0
        var cleaning=0
        var unlinked=0
        val byKey=receipts().associateBy { it.getString("key") }
        db.rawQuery("SELECT batch,source,COUNT(*) FROM records WHERE sharing='received' GROUP BY batch,source",null).use {
            while (it.moveToNext()) {
                val n=it.getInt(2)
                val key=it.getString(0)
                if (key!=null) batches.add(key)
                val ticket=byKey[key]
                if (ticket==null || ticket.optBoolean("missing_session")) {
                    unlinked+=n
                    continue
                }
                if (now-ticket.optLong("checked_at") !in 0L..900_000L || ticket.optBoolean("failed")) continue
                when (ticket.optString("remote")) {
                    "queued" -> {
                        verified.add(key)
                        queued+=n
                        val source=it.getString(1)
                        sources[source]=(sources[source] ?: 0)+n
                    }
                    "cleanup" -> cleaning+=n
                    else -> continue
                }
            }
        }
        val waiting=count("queued")
        // Old progress snapshots can outlive a killed job. Only show a
        // persisted failure or the last acknowledged size after restart.
        val current=if (state!=null && state.optInt("percent")<0 && waiting>0 && PoolTransfer.current?.active!=true)
            "\n"+state.getString("message") else ""
        val times=receipt?.takeIf { it.has("at") && it.has("encode_ms") && it.has("send_ms") }?.let {
            val elapsed=it.optLong("wait_ms",(System.currentTimeMillis()-it.getLong("at")).coerceAtLeast(0))
            "\nชุดล่าสุด"+(if (it.has("bytes")) " • "+PoolTransfer.amount(it.getLong("bytes"),it.getLong("bytes")) else "")+" • สร้าง MP4 ${it.getLong("encode_ms")} ms • ส่ง ${it.getLong("send_ms")} ms • ${if (it.has("wait_ms")) "ปิดคิวใน" else "หลังส่ง"} ${elapsed/1000} วิ"
        }.orEmpty()
        val capture=read("last-screen")?.let { "\nคลิปล่าสุด • "+it.getString("summary") }.orEmpty()
        val screen=sources["screen"] ?: 0
        val observed=sources["observation"] ?: 0
        val sim=sources["simulator"] ?: 0
        val other=queued-screen-observed-sim
        "ในเครื่อง ${count("local")} • รอส่ง $waiting\nส่งถึง Cloudflare สะสม ${pending+closed} รายการ • ปิดคิว $closed"+
            "\nใบรับค้าง ${byKey.size}/${batches.size} ชุด • $pending รายการ"+
            "\nยืนยันใน 15 นาทีล่าสุดจากเครื่องนี้\nรอตรวจ ${verified.size} ชุด • $queued รายการ"+
            "\nคลิปจอ $screen • สังเกต $observed • จำลอง $sim"+(if (other>0) " • อื่น ๆ $other" else "")+
            "\nกำลังปิด $cleaning • รอซิงก์ ${pending-queued-cleaning-unlinked}"+
            (if (unlinked>0) "\nไม่มีใบรับหรือรหัสเดิม $unlinked รายการ • ไม่ส่งซ้ำ" else "")+current+times+capture
    }

    fun receipts()=readableDatabase.rawQuery("""SELECT name,value FROM state WHERE name IN
        (SELECT 'receipt-' || batch FROM records WHERE sharing='received') ORDER BY rowid""",null).use {
        buildList {
            while(it.moveToNext()) {
                val row=runCatching { JSONObject(it.getString(1)) }.getOrNull() ?: continue
                if ("receipt-"+row.optString("key")==it.getString(0)) add(row)
            }
        }
    }

    // Move every attempted receipt to the back, even on network failure.
    // Cancellation or a broken legacy session must not starve the tail.
    fun checked(receipt:JSONObject,remote:String?,missingSession:Boolean=false)=transaction {
        val key=receipt.getString("key")
        val current=read("receipt-$key") ?: return@transaction
        current.put("failed",remote==null).put("missing_session",missingSession)
        if (remote!=null) current.put("checked_at",System.currentTimeMillis()).put("remote",remote)
        write("receipt-$key",current)
    }

    fun received(hash: String,receipt:JSONObject)=transaction { db ->
        require(receipt.getString("key")==hash)
        db.rawQuery("SELECT 1 FROM outbox WHERE digest=?",arrayOf(hash)).use {
            if (!it.moveToFirst()) return@transaction false
        }
        write("receipt-$hash",receipt)
        write("last-delivery",receipt)
        db.execSQL("DELETE FROM state WHERE name='transfer'")
        db.execSQL("UPDATE records SET sharing='received' WHERE batch=? AND sharing='queued'",arrayOf(hash))
        db.execSQL("DELETE FROM outbox WHERE digest=?",arrayOf(hash))
        true
    }

    fun stored(receipt:JSONObject)=transaction { db ->
        val key=receipt.getString("key")
        if (read("receipt-$key")==null) return@transaction
        db.execSQL("UPDATE records SET sharing='stored' WHERE batch=? AND sharing='received'",arrayOf(key))
        db.execSQL("DELETE FROM state WHERE name=?",arrayOf("receipt-$key"))
        if (receipt.has("at") && read("last-delivery")?.optString("key")==key) {
            write("last-delivery",receipt.put("wait_ms",(System.currentTimeMillis()-receipt.getLong("at")).coerceAtLeast(0)))
        }
    }
}
