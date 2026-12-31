package com.wutflow.app.pool

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.SystemClock
import com.wutflow.app.BuildConfig
import com.wutflow.app.Game
import org.json.JSONArray
import org.json.JSONObject

internal fun <T> SQLiteDatabase.studyTransaction(block:()->T):T {
    beginTransaction()
    try { return block().also { setTransactionSuccessful() } }
    finally { endTransaction() }
}
internal fun SQLiteDatabase.scalar(sql:String,vararg args:String)=rawQuery(sql,args).use {
    if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
}
internal fun SQLiteDatabase.jsonRows(sql:String,vararg args:String)=rawQuery(sql,args).use { c ->
    buildList { while (c.moveToNext()) if (!c.isNull(0)) add(JSONObject(c.getString(0))) }
}
internal data class StudyOptions(val minutes:Int=15,val cap:Int=60,val spin:Boolean=false,
    val role:StudyRole=StudyRole.TRAIN,val quotaMb:Int=512,val candidateId:String?=null,val drill:StudyDrill=StudyDrill.GAME,val compareInGame:Boolean=false,
    val lockedPower:Int?=null,val manualSolo:Boolean=false)
internal data class StudyEntry(val id:String,val before:JSONObject,val after:JSONObject?,val events:List<String>)
internal data class StudyStats(val attempts:Int,val usable:Int,val topics:Map<String,Int>,val reasons:Map<String,Int>,
    val runs:Int,val active:Long,val paused:Long,val pending:String?,val recent:List<Pair<String,String>>,
    val bytes:Long,val checked:Int,val delta:Double?,val lastReason:String,val curve:List<Double>,
    val telemetry:JSONObject?,val queue:Int,val experiments:JSONObject?,val pendingDrill:StudyDrill,val practice:PracticeLoop?,
    val pendingManual:Boolean=false,val pendingPower:Int?=null)

internal class LearningStore(private val context:Context,val store:PoolStore) {
    val db get()=store.writableDatabase
    val shelf get()=StudyShelf(db)
    companion object {
        fun create(db:SQLiteDatabase) {
            db.execSQL("""CREATE TABLE sl_run(id TEXT PRIMARY KEY, grp TEXT UNIQUE, role TEXT NOT NULL,
                candidate TEXT, source TEXT NOT NULL, board TEXT NOT NULL, created INTEGER, updated INTEGER,
                active INTEGER DEFAULT 0, paused INTEGER DEFAULT 0, state TEXT NOT NULL, reason TEXT DEFAULT '',
                spec TEXT NOT NULL, digest TEXT NOT NULL, telemetry TEXT)""")
            db.execSQL("""CREATE TABLE sl_action(id TEXT PRIMARY KEY, run TEXT NOT NULL, board TEXT NOT NULL,
                kind TEXT NOT NULL, at_ms INTEGER, hypothesis TEXT NOT NULL, sent INTEGER DEFAULT 0,
                phase TEXT NOT NULL, result TEXT, fingerprint TEXT UNIQUE, summary TEXT, usable INTEGER DEFAULT 0,
                reason TEXT, bytes INTEGER NOT NULL)""")
            db.execSQL("CREATE TABLE sl_import(fingerprint TEXT PRIMARY KEY)")
            db.execSQL("CREATE INDEX sl_history ON sl_action(run,kind,phase)")
            db.execSQL("CREATE TABLE sl_event(action TEXT NOT NULL, at_ms INTEGER NOT NULL, state TEXT NOT NULL)")
            db.execSQL("CREATE INDEX sl_timeline ON sl_event(action)")
            db.execSQL("CREATE TABLE sl_topic(action TEXT, topic TEXT, reason TEXT NOT NULL, PRIMARY KEY(action,topic))")
            db.execSQL("""CREATE TABLE sl_model(seq INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT UNIQUE NOT NULL,
                created INTEGER, snapshot TEXT NOT NULL, digest TEXT NOT NULL, pinned INTEGER DEFAULT 0,
                validation TEXT, test TEXT, hidden INTEGER DEFAULT 0)""")
            db.execSQL("""CREATE TABLE sl_experiment(seq INTEGER PRIMARY KEY, source TEXT, batch TEXT,
                results TEXT, digest TEXT, UNIQUE(source,batch))""")
            db.execSQL("CREATE TABLE sl_pointer(name TEXT PRIMARY KEY,id TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE sl_queue(id TEXT NOT NULL, owner TEXT NOT NULL, purpose TEXT NOT NULL,
                file TEXT NOT NULL, digest TEXT NOT NULL, status TEXT NOT NULL, receipt TEXT, error TEXT, updated INTEGER, PRIMARY KEY(owner,purpose,id))""")
        }
    }

    // Called once when opening the panel, never from a live observer.
    fun recover()=db.studyTransaction {
        db.execSQL("""UPDATE sl_action SET phase='INTERRUPTED',reason='INTERRUPTED'
            WHERE result IS NULL AND phase IN ('PREPARED','SENT','MOVING','SETTLED')
            AND run IN (SELECT id FROM sl_run WHERE state='RUNNING')""")
        db.execSQL("UPDATE sl_run SET state='PAUSED',reason='แอปหยุดระหว่างฝึก • ตรวจสนามใหม่' WHERE state='RUNNING'")
        shelf.recoverSelection()
    }
    fun usedBytes()=db.scalar("SELECT coalesce(sum(bytes),0) FROM sl_action")!!.toLong()+
        if (db.scalar("SELECT name FROM sqlite_master WHERE name='sl_practice'")==null) 0L
        else db.scalar("SELECT coalesce(sum(bytes),0) FROM sl_practice")!!.toLong()
    fun available(quotaMb:Int)=studyFreeBytes(context)>128L*1024*1024 && usedBytes()<quotaMb*1024L*1024
    @Suppress("DEPRECATION")
    private fun gameVersion()=runCatching {
        context.packageManager.getPackageInfo(Game.POOL.packageName,0).versionName
    }.getOrNull() ?: "UNKNOWN"

    fun start(options:StudyOptions,resume:String?=null):Pair<LearningSession,LabSettings> = db.studyTransaction {
        check(db.scalar("SELECT id FROM sl_run WHERE state='RUNNING'")==null)
        val now=System.currentTimeMillis()
        val id=resume ?: studyId()
        val plan:JSONObject
        var paused=0L
        var active=0L
        var board=studyId()
        if (resume==null) {
            require(options.role==StudyRole.TRAIN || options.drill==StudyDrill.GAME)
            require(options.drill!=StudyDrill.SPIN || options.spin)
            require(options.lockedPower==null || options.role==StudyRole.TRAIN && options.lockedPower in 10..100)
            require(!options.manualSolo || options.drill==StudyDrill.SOLO && options.lockedPower!=null)
            if (options.drill==StudyDrill.SOLO) require(!options.spin && options.cap in 20..100)
            val group=studyId()
            val original=store.original()
            val candidate=options.candidateId?.takeUnless { options.role==StudyRole.TRAIN }?.let { requireNotNull(shelf.get(it)) }
            val selected=shelf.pointer("selected")?.let { shelf.get(it) }
            if (options.role!=StudyRole.TRAIN) {
                require(candidate!=null && candidate.original==original)
                require(shelf.report(candidate.id,options.role)==null)
                if (options.role==StudyRole.TEST) require(shelf.passed(candidate.id))
            }
            // Keep the same approved comparator across evaluation groups,
            // including after a different personal model becomes selected.
            val reference=if (options.role==StudyRole.TRAIN) selected else
                shelf.pointer("best")?.takeUnless { it==candidate?.id }?.let { shelf.get(it) }
            val controller=reference?.takeIf { it.original==original && shelf.passed(it.id) }?.model ?: original
            val previous=if (options.role==StudyRole.TRAIN) null else
                db.scalar("SELECT spec FROM sl_run WHERE role=? AND candidate=? ORDER BY created LIMIT 1",
                    options.role.name,requireNotNull(candidate).id)?.let { JSONObject(it) }
            val frozen=previous?.let { parseModel(it.getJSONObject("controller")) } ?: controller
            val split="$group/${options.role.name}"
            plan=JSONObject().put("schema",1).put("app",BuildConfig.VERSION_NAME).put("game",gameVersion())
                .put("processor","wp-lab-v1").put("expert","seed-v1/disabled").put("table","UNKNOWN")
                .put("cue","UNKNOWN").put("fps","UNKNOWN").put("android",Build.VERSION.SDK_INT)
                .put("group",group).put("role",options.role.name).put("split_sha256",split.studyHash())
                .put("controller",frozen.json()).put("original",original.json())
                .put("candidate",candidate?.id).put("candidate_hash",candidate?.json()?.toString()?.studyHash())
                // The selected target and the allowed meter range are distinct.
                // For example, a 10% command can measure 10.56%.
                .put("duration",options.minutes*60000L).put("cap",if (options.lockedPower==null) options.cap else 100)
                .put("locked_pct",options.lockedPower).put("manual_solo",options.manualSolo).put("spin",options.spin)
                .put("drill",options.drill.name).put("practice_criteria",PracticeGate.config())
                .put("quota_mb",options.quotaMb).put("criteria",LearningBatch.config())
            val raw=plan.toString()
            db.execSQL("""INSERT INTO sl_run(id,grp,role,candidate,source,board,created,updated,state,spec,digest)
                VALUES(?,?,?,?,?,?,?,?,'RUNNING',?,?)""",arrayOf<Any?>(id,group,options.role.name,candidate?.id,
                original.json().toString().studyHash(),board,now,now,raw,raw.studyHash()))
        } else {
            plan=db.rawQuery("SELECT spec,digest,updated,active,paused,board FROM sl_run WHERE id=? AND state='PAUSED'",arrayOf(id)).use {
                require(it.moveToFirst())
                val raw=it.getString(0)
                require(raw.studyHash()==it.getString(1))
                paused=it.getLong(4)+(now-it.getLong(2)).coerceAtLeast(0)
                active=it.getLong(3)
                board=it.getString(5)
                JSONObject(raw)
            }
            db.execSQL("UPDATE sl_run SET state='RUNNING',updated=?,paused=? WHERE id=?",arrayOf<Any?>(now,paused,id))
        }
        val candidate=plan.optString("candidate","").takeIf { it.isNotEmpty() && plan.getString("role")!="TRAIN" }?.let { key ->
            requireNotNull(shelf.get(key)).also { require(it.json().toString().studyHash()==plan.getString("candidate_hash")) }
        }
        val role=StudyRole.valueOf(plan.getString("role"))
        if (role!=StudyRole.TRAIN) require(shelf.report(requireNotNull(candidate).id,role)==null)
        val quota=plan.getInt("quota_mb")
        require(available(quota))
        val original=parseModel(plan.getJSONObject("original"))
        val drill=StudyDrill.valueOf(plan.optString("drill","GAME"))
        val editor=role==StudyRole.TRAIN && (drill!=StudyDrill.GAME || options.compareInGame)
        val archive=if (role==StudyRole.TRAIN) shelf.practice(original) else null
        val loop=archive?.let {
            require(original==store.original())
            val approved=listOfNotNull(shelf.pointer("selected"),shelf.pointer("best")).firstNotNullOfOrNull { key ->
                shelf.get(key)?.takeIf { m -> m.original==original && shelf.passed(key) }
            }
            val seed=PracticeVersion(approved?.id ?: "original",null,approved?.model ?: original)
            val restored=it.latest() ?: PracticeLoop(seed)
            // Never compare a half pair across runs or changed edit consent.
            if (resume==null || !editor || db.scalar("""SELECT phase FROM sl_action WHERE run=? AND kind='SHOT'
                    ORDER BY rowid DESC LIMIT 1""",id)!="REVIEWED" ||
                db.scalar("SELECT run FROM sl_practice WHERE source=? ORDER BY seq DESC LIMIT 1",
                    original.json().toString().studyHash())!=id) restored.detachPair()
            it.save(id,restored,if (resume==null) "START" else "RESUME")
            restored
        }
        val run=StudyRun(id,plan.getString("group"),role,original,candidate,plan.getLong("duration"),active,paused,
            count(id,"sent=1 AND kind IN ('SHOT','BREAK')"),count(id,"usable=1"),board,quota,
            loop?.winner?.model ?: parseModel(plan.getJSONObject("controller")),
            db.scalar("SELECT phase FROM sl_action WHERE run=? AND kind='RACK' ORDER BY rowid DESC LIMIT 1",id)
                ?.let { it!="RACKED" } ?: false,drill,editor,plan.getInt("cap"),
            plan.optInt("locked_pct").takeIf { plan.has("locked_pct") },plan.optBoolean("manual_solo"))
        require(role==StudyRole.TRAIN || run.drill==StudyDrill.GAME)
        val memory=if (role==StudyRole.TRAIN) StudyPlan.build(shelf.trainCases(original),run.group) else null
        val session=LearningSession(run,Journal(run,archive,loop),SystemClock::elapsedRealtime)
        session.curriculum=memory
        session to LabSettings(cap=run.cap,untimed=true,learning=true,spin=plan.getBoolean("spin"),
            fixed=run.lockedPower!=null,lockedPower=run.lockedPower)
    }

    fun finishPaused(id:String) {
        db.execSQL("UPDATE sl_run SET state='STOPPED',reason='จบรอบที่พัก' WHERE id=? AND state='PAUSED'",arrayOf(id))
    }

    private fun count(id:String,condition:String)=db.scalar("SELECT count(*) FROM sl_action WHERE run=? AND $condition",id)!!.toInt()
    private inner class Journal(val run:StudyRun,val archive:PracticeArchive?,initial:PracticeLoop?):StudyJournal {
        override var loop=initial
            private set
        private var savedTouch=initial?.touch?.toString()
        private val cpuStart=android.os.Process.getElapsedCpuTime()
        override fun telemetry(values:JSONObject) {
            if (Build.VERSION.SDK_INT>=29) values.put("thermal",context.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus)
            val heap=Runtime.getRuntime()
            values.put("heap_mb",(heap.totalMemory()-heap.freeMemory())/1048576)
                .put("cpu_ms",android.os.Process.getElapsedCpuTime()-cpuStart)
            db.execSQL("UPDATE sl_run SET telemetry=? WHERE id=?",arrayOf(values.toString(),run.id))
        }
        override fun prepare(id:String,board:String,at:Long,hypothesis:JSONObject) {
            val raw=hypothesis.put("utc_ms",System.currentTimeMillis()).toString()
            db.execSQL("""INSERT INTO sl_action(id,run,board,kind,at_ms,hypothesis,phase,bytes)
                VALUES(?,?,?,?,?,?,'PREPARED',?)""",arrayOf(id,run.id,board,hypothesis.getString("kind"),at,raw,raw.toByteArray().size))
        }
        override fun event(id:String,at:Long,state:String)=db.studyTransaction {
            db.execSQL("INSERT INTO sl_event VALUES(?,?,?)",arrayOf<Any?>(id,at,state))
            if (state=="SENT") db.execSQL("UPDATE sl_action SET sent=1 WHERE id=?",arrayOf(id))
            if (state!="DELIVERED" || db.scalar("SELECT kind FROM sl_action WHERE id=?",id) in setOf("ROTATE","SPIN"))
                db.execSQL("UPDATE sl_action SET phase=? WHERE id=? AND result IS NULL",arrayOf(state,id))
        }

        override fun finish(id:String,at:Long,result:EvidenceResult):EvidenceResult {
            var committed:PracticeLoop?=null
            val outcome=db.studyTransaction { persist(id,at,result) { committed=it } }
            committed?.let { loop=it; savedTouch=it.touch.toString() }
            return outcome
        }

        private fun persist(id:String,at:Long,result:EvidenceResult,publish:(PracticeLoop)->Unit):EvidenceResult {
            val before=JSONObject(requireNotNull(db.scalar("SELECT hypothesis FROM sl_action WHERE id=? AND result IS NULL",id)))
            val fingerprint=result.data.optString("fingerprint","").takeIf { it.isNotBlank() }
            val duplicate=fingerprint!=null && (db.scalar("SELECT id FROM sl_action WHERE fingerprint=?",fingerprint)!=null ||
                db.scalar("SELECT fingerprint FROM sl_import WHERE fingerprint=?",fingerprint)!=null)
            val final=if (!duplicate) result else EvidenceResult("INSUFFICIENT",result.data.put("reason","DUPLICATE")
                .put("topics",JSONObject().apply { StudyTopic.entries.forEach { put(it.key(),"DUPLICATE") } }))
            val o=final.data
            if (duplicate && o.has("solo_valid")) o.put("solo_valid",false).remove("solo_endpoint")
            val summary=JSONObject().put("id",id).put("group",run.group).put("role",run.role.name)
                .put("partition",before.opt("partition")).put("shooter",before.opt("shooter"))
                .put("lesson",before.optString("lesson")).put("target_pct",before.optInt("target_pct"))
                .put("unsafe",before.optBoolean("unsafe")).put("reference",(before.optJSONObject("model") ?: run.controller.json()).toString().studyHash())
                .put("candidate_scratch",before.optBoolean("candidate_scratch")).put("reason",o.optString("reason"))
                .put("candidate",before.opt("candidate_id")).put("height_px",before.optInt("height_px"))
            for (key in listOf("fingerprint","measured_pct","speed_h_s","error_h","candidate_error_h","baseline_error_h",
                "power_delta_pp","angle_delta_deg","error_px","object_error_h","object_error_px","candidate_error_px",
                "candidate_object_error_h","candidate_object_error_px","baseline_error_px",
                "solo_valid","solo_endpoint","curve_error_h","curve_replay_us","curve_basis","topics","signals","success","scratch","foul")) {
                if (o.has(key)) summary.put(key,o.get(key))
            }
            if (archive!=null && before.has("partition") && final.phase !in setOf("INTERRUPTED","CANCELLED")) {
                val next=PracticeLoop.read(JSONObject(requireNotNull(loop).json().toString()))
                // A user-selected practice position can supply a new FIT
                // observation while an unmatched live comparison waits.
                val extra=run.manualSolo && next.paired && before.getString("partition")=="FIT"
                next.advance(before,o,run.group,run.editor && !extra)
                archive.save(run.id,next,next.event,id)
                if (run.drill==StudyDrill.SOLO) o.put("progress",JSONObject()
                    .put("winner",next.winner.json()).put("generation",next.generation)
                    .put("event",next.event).put("fit_fresh",next.fresh).put("shadow",next.shadow).put("live",next.live)
                    .put("decision",next.decision?.takeIf { it.optInt("shot")==next.shots }))
                publish(next)
            }
            val raw=o.toString()
            val encoded=summary.toString()
            db.execSQL("""UPDATE sl_action SET phase=?,result=?,usable=?,reason=?,fingerprint=?,summary=?,bytes=bytes+?
                WHERE id=? AND result IS NULL""",arrayOf<Any?>(final.phase,raw,if (final.usable) 1 else 0,o.optString("reason"),
                fingerprint.takeUnless { duplicate },encoded,raw.toByteArray().size+encoded.toByteArray().size,id))
            o.optJSONObject("topics")?.let { topics ->
                StudyTopic.entries.forEach { t ->
                    db.execSQL("INSERT INTO sl_topic VALUES(?,?,?)",arrayOf(id,t.key(),topics.getString(t.key())))
                }
            }
            db.execSQL("INSERT INTO sl_event VALUES(?,?,?)",arrayOf<Any?>(id,at,final.phase))
            return final
        }

        override fun checkpoint(board:String,elapsed:Long,state:String,reason:String)=db.studyTransaction {
            if (state=="RUNNING") check(available(run.quotaMb))
            db.execSQL("UPDATE sl_run SET board=?,active=?,state=?,reason=?,updated=? WHERE id=?",
                arrayOf<Any?>(board,elapsed,state,reason,System.currentTimeMillis(),run.id))
            if (archive!=null) {
                val current=requireNotNull(loop)
                val calibration=current.touch.toString()
                if (state!="RUNNING") archive.save(run.id,current,state)
                else if (savedTouch!=calibration) archive.save(run.id,current,"SWIPE")
                savedTouch=calibration
            }
            if (state!="RUNNING") db.execSQL("""UPDATE sl_action SET phase='INTERRUPTED',reason='INTERRUPTED'
                WHERE run=? AND result IS NULL AND phase IN ('PREPARED','SENT','MOVING','SETTLED')""",arrayOf(run.id))
        }
    }

    fun stats(offset:Int=0):StudyStats {
        fun counts(sql:String)=db.rawQuery(sql,null).use { rows ->
            buildMap { while (rows.moveToNext()) put(rows.getString(0),rows.getInt(1)) }
        }
        fun n(sql:String)=db.scalar(sql)?.toLong() ?: 0
        val recent=db.rawQuery("""SELECT a.id,a.kind,a.phase,a.reason FROM sl_action a JOIN sl_run r ON r.id=a.run
            WHERE a.kind IN ('SHOT','BREAK','RACK','SETUP') AND r.role!='TEST'
            ORDER BY a.rowid DESC LIMIT 10 OFFSET ?""",arrayOf(offset.toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0) to
                (rows.getString(1)+" • "+rows.getString(2)+" • "+studyHint(rows.getString(3) ?: "INTERRUPTED"))) }
        }
        val delta=db.scalar("SELECT test FROM sl_model WHERE test IS NOT NULL ORDER BY seq DESC LIMIT 1")
            ?.let { JSONObject(it) }?.takeIf { it.optString("status") in setOf("PASS","REGRESSION") }
            ?.optDouble("gain_h")?.takeIf { it.isFinite() }
        val curve=db.jsonRows("""SELECT summary FROM sl_action a JOIN sl_run r ON r.id=a.run
            WHERE r.role='TRAIN' AND a.usable=1 ORDER BY a.rowid DESC LIMIT 80""")
            .mapNotNull { it.optDouble("error_h").takeIf { d->d.isFinite() } }.reversed()
        val practice=shelf.practice(store.original()).latest()
        val paused=db.scalar("SELECT spec FROM sl_run WHERE state='PAUSED' ORDER BY updated DESC LIMIT 1")?.let { JSONObject(it) }
        return StudyStats(n("SELECT count(*) FROM sl_action WHERE sent=1 AND kind IN ('SHOT','BREAK')").toInt(),
            n("SELECT count(*) FROM sl_action WHERE usable=1").toInt(),
            counts("SELECT topic,count(*) FROM sl_topic WHERE reason='OK' GROUP BY topic"),
            counts("""SELECT reason,count(*) FROM sl_action WHERE sent=1 AND kind='SHOT' AND usable=0 AND reason IS NOT NULL
                GROUP BY reason ORDER BY count(*) DESC"""),n("SELECT count(*) FROM sl_run").toInt(),
            n("SELECT sum(active) FROM sl_run"),n("SELECT sum(paused) FROM sl_run"),
            db.scalar("SELECT id FROM sl_run WHERE state='PAUSED' ORDER BY updated DESC LIMIT 1"),
            recent,usedBytes(),n("SELECT count(*) FROM sl_model WHERE validation IS NOT NULL").toInt(),delta,
            db.scalar("SELECT reason FROM sl_run ORDER BY updated DESC LIMIT 1").orEmpty(),curve,
            db.scalar("SELECT telemetry FROM sl_run ORDER BY updated DESC LIMIT 1")?.let { JSONObject(it) },
            n("SELECT count(*) FROM sl_queue WHERE status IN ('PENDING','QUEUED')").toInt(),
            practice?.comparison ?: shelf.latestExperiment(store.original()),
            paused?.let { StudyDrill.valueOf(it.optString("drill","GAME")) } ?: StudyDrill.GAME,practice,
            paused?.optBoolean("manual_solo")==true,paused?.optInt("locked_pct")?.takeIf { paused.has("locked_pct") })
    }
    fun entry(id:String):StudyEntry {
        check(db.scalar("SELECT r.role FROM sl_action a JOIN sl_run r ON r.id=a.run WHERE a.id=?",id)!="TEST")
        val events=db.rawQuery("SELECT state,at_ms FROM sl_event WHERE action=? ORDER BY rowid",arrayOf(id)).use {
            buildList { while (it.moveToNext()) add("${it.getString(0)} @${it.getLong(1)}") }
        }
        val before=JSONObject(requireNotNull(db.scalar("SELECT hypothesis FROM sl_action WHERE id=?",id)))
        val after=db.scalar("SELECT result FROM sl_action WHERE id=?",id)?.let { JSONObject(it) }
        return StudyEntry(id,before,after,events)
    }
}
