package com.wutflow.app.pool

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

internal data class StudyCard(val model:StudyModel,val pinned:Boolean,val validation:JSONObject?,val test:JSONObject?,
    val selected:Boolean,val best:Boolean,val latest:Boolean,val protected:Boolean)
internal class StudyShelf(private val db:SQLiteDatabase) {
    fun get(id:String):StudyModel?=db.rawQuery("SELECT snapshot,digest FROM sl_model WHERE id=? AND hidden=0",arrayOf(id)).use {
        if (!it.moveToFirst()) return null
        val raw=it.getString(0)
        if (raw.studyHash()!=it.getString(1)) return null
        runCatching { StudyModel.read(JSONObject(raw)) }.getOrNull()?.takeIf { model -> model.id==id }
    }
    fun pointer(name:String)=db.scalar("SELECT id FROM sl_pointer WHERE name=?",name)
    private fun point(name:String,id:String?) {
        if (id==null) db.execSQL("DELETE FROM sl_pointer WHERE name=?",arrayOf(name))
        else db.execSQL("INSERT OR REPLACE INTO sl_pointer VALUES(?,?)",arrayOf(name,id))
    }
    fun report(id:String,role:StudyRole):JSONObject? {
        val column=if (role==StudyRole.TEST) "test" else "validation"
        return db.scalar("SELECT $column FROM sl_model WHERE id=?",id)?.let { JSONObject(it) }
    }
    fun passed(id:String)=report(id,StudyRole.VALIDATION)?.optString("status")=="PASS" &&
        report(id,StudyRole.TEST)?.optString("status")!="REGRESSION"
    fun recoverSelection():String? {
        val selected=pointer("selected")
        val latest=db.scalar("SELECT id FROM sl_model WHERE hidden=0 ORDER BY seq DESC LIMIT 1")
        if (selected!=null && (get(selected)==null || !passed(selected))) {
            val previous=pointer("previous")?.takeIf { get(it)!=null && passed(it) }
            point("selected",previous)
            point("previous",null)
            return "รุ่นที่เลือกเสียหรือถดถอย • คืนรุ่นที่ตรวจผ่านแล้ว ตรวจต้นทางก่อนเริ่ม"
        }
        if (latest!=null && get(latest)==null) return "ตรวจสำเนาล่าสุดไม่ผ่าน • ข้ามรุ่นนี้และใช้ต้นทางที่ตรวจได้"
        return null
    }
    private fun idle()=check(db.scalar("SELECT id FROM sl_run WHERE state='RUNNING'")==null)
    fun cards():List<StudyCard> {
        val ids=db.rawQuery("SELECT id,pinned FROM sl_model WHERE hidden=0 ORDER BY seq DESC",null).use {
            buildList { while (it.moveToNext()) add(it.getString(0) to (it.getInt(1)!=0)) }
        }
        val latestId=ids.firstOrNull { get(it.first)!=null }?.first
        return ids.mapNotNull { (id,pinned) ->
            val model=get(id) ?: return@mapNotNull null
            val selected=pointer("selected")==id
            val best=pointer("best")==id
            val latest=latestId==id
            val protected=selected || best || latest || pinned || pointer("previous")==id ||
                db.scalar("SELECT id FROM sl_run WHERE candidate=? AND state='PAUSED'",id)!=null ||
                db.scalar("SELECT id FROM sl_queue WHERE status IN ('PENDING','QUEUED') AND file LIKE ?","%$id%")!=null
            StudyCard(model,pinned,report(id,StudyRole.VALIDATION),report(id,StudyRole.TEST),selected,best,latest,protected)
        }
    }
    fun select(id:String?)=db.studyTransaction {
        idle()
        if (id!=null) require(get(id)!=null && passed(id))
        point("previous",pointer("selected"))
        point("selected",id)
    }
    fun rollback()=select(pointer("previous"))
    fun pin(id:String,pin:Boolean) {
        db.execSQL("UPDATE sl_model SET pinned=? WHERE id=?",arrayOf<Any?>(if (pin) 1 else 0,id))
    }
    fun remove(id:String)=db.studyTransaction {
        idle()
        require(!cards().single { it.model.id==id }.protected)
        db.execSQL("UPDATE sl_model SET hidden=1,snapshot='',digest='' WHERE id=?",arrayOf(id))
    }
    fun trainCases(original:Model)=db.jsonRows("""SELECT a.summary FROM sl_action a JOIN sl_run r ON a.run=r.id
        WHERE r.role='TRAIN' AND r.source=? AND a.kind='SHOT' AND a.usable=1 AND a.fingerprint IS NOT NULL AND a.summary IS NOT NULL
        ORDER BY a.rowid DESC LIMIT 2048""",original.json().toString().studyHash()).reversed()

    fun latestExperiment(original:Model):JSONObject?=db.rawQuery(
        "SELECT results,digest FROM sl_experiment WHERE source=? ORDER BY seq DESC LIMIT 1",
        arrayOf(original.json().toString().studyHash())).use {
        if (!it.moveToFirst()) return null
        val raw=it.getString(0)
        if (raw.studyHash()==it.getString(1)) JSONObject(raw) else null
    }

    // Run the optional fits only after control has ended. The immutable
    // input slice also lets a different device replay all three families.
    private fun benchmark(original:Model,cases:List<JSONObject>):JSONObject? {
        val rows=cases.filter { it.optJSONObject("signals")?.length()?.let { n -> n>0 }==true }.takeLast(512)
        if (rows.isEmpty()) return null
        val source=original.json().toString().studyHash()
        val batch=rows.joinToString("/") { it.getString("fingerprint") }.studyHash()
        val existing=latestExperiment(original)
        if (existing?.optString("batch")==batch) return existing
        val inputs=JSONArray(rows.map { row ->
            val entry=JSONObject()
            for (key in listOf("id","role","group","fingerprint","signals")) entry.put(key,row.get(key))
            entry
        })
        val result=StudyExperiments.compare(rows).put("batch",batch).put("inputs",inputs)
        val raw=result.toString()
        db.execSQL("INSERT OR REPLACE INTO sl_experiment(source,batch,results,digest) VALUES(?,?,?,?)",
            arrayOf(source,batch,raw,raw.studyHash()))
        return result
    }

    private fun save(model:StudyModel) {
        val raw=model.json().toString()
        db.execSQL("INSERT INTO sl_model(id,created,snapshot,digest) VALUES(?,?,?,?)",
            arrayOf<Any?>(model.id,System.currentTimeMillis(),raw,raw.studyHash()))
    }
    fun restore(model:StudyModel) = db.studyTransaction {
        idle()
        require(model.model.k.copy(speed=model.original.k.speed)==model.original.k)
        val existing=get(model.id)
        val history=model.history
        val imported=history.getJSONArray("train").objects()+
            history.optJSONObject("experiments")?.optJSONArray("inputs")?.objects().orEmpty()
        for (row in imported.distinctBy { it.getString("fingerprint") }) {
            require(row.getString("role")=="TRAIN")
            val fingerprint=row.getString("fingerprint")
            require(db.scalar("""SELECT a.id FROM sl_action a JOIN sl_run r ON a.run=r.id
                WHERE a.fingerprint=? AND r.role!='TRAIN'""",fingerprint)==null)
            db.execSQL("INSERT OR IGNORE INTO sl_import VALUES(?)",arrayOf(fingerprint))
        }
        if (existing==null) save(model) else require(existing.json().toString()==model.json().toString())
        // No previous approvals, pointers or gesture calibration travel.
    }

    // The exact TRAIN set is rebuilt from committed rows, so a crash cannot
    // double-apply an update. A repeated batch is a checkpoint, not a model.
    fun train(original:Model,parentId:String?=null,activeRun:String?=null):StudyModel?=db.studyTransaction {
        if (activeRun==null) idle()
        else require(db.scalar("SELECT role FROM sl_run WHERE id=? AND state='RUNNING'",activeRun)=="TRAIN")
        val train=trainCases(original)
        val experiments=if (activeRun==null) benchmark(original,train) else null
        val source=parentId?.let { requireNotNull(get(it)).also { m -> require(m.original==original) }.model } ?: original
        val parent=parentId ?: "original-"+original.json().toString().studyHash()
        val prior=mutableSetOf<String>()
        val visited=mutableSetOf<String>()
        var ancestor=parentId
        while (ancestor!=null) {
            check(visited.add(ancestor))
            val parentModel=get(ancestor) ?: break
            parentModel.history.getJSONArray("train").objects().mapTo(prior) { it.getString("fingerprint") }
            ancestor=parentModel.parent
        }
        val rows=train.filter {
            it.has("speed_h_s") && it.optDouble("measured_pct")>=10 && it.getString("fingerprint") !in prior
        }.takeLast(512)
        val batch=rows.map { it.getString("fingerprint") }.sorted().joinToString("/").studyHash()
        if (activeRun==null && pointer("batch-$parent")==batch) return@studyTransaction null
        val speed=LearningBatch.fit(rows,source) ?: return@studyTransaction null
        if (activeRun!=null) {
            // Retain a draft without running the heavier development
            // comparison or changing the model mid-session.
            point("draft-$activeRun",JSONObject().put("batch",batch).put("parent",parent)
                .put("speed",speed).put("shots",rows.size).toString())
            return@studyTransaction null
        }
        val n=db.scalar("SELECT coalesce(max(seq),0)+1 FROM sl_model")!!.toInt()
        val trained=source.copy(k=source.k.copy(speed=speed))
        val history=JSONObject().put("created",System.currentTimeMillis()).put("batch",batch)
            .put("source",source.json()).put("groups",rows.map { it.getString("group") }.distinct().size)
            .put("curve_comparison",StudyCurve.compare(rows,source)).put("experiments",experiments)
            .put("experimental_bend",StudyCurve.bend(rows,speed))
            .put("train",JSONArray(rows)).put("config",LearningBatch.config()).put("shots",rows.size)
            .put("active_ms",db.scalar("SELECT sum(active) FROM sl_run WHERE role='TRAIN' AND source=?",
                original.json().toString().studyHash())?.toLong() ?: 0L)
        val model=StudyModel(studyId(),"WP Trained "+n.toString().padStart(3,'0'),trained,parent,original,history)
        save(model)
        point("batch-$parent",batch)
        model
    }

    fun judge(id:String,role:StudyRole):JSONObject=db.studyTransaction {
        idle()
        val model=requireNotNull(get(id))
        require(role!=StudyRole.TRAIN && report(id,role)==null)
        if (role==StudyRole.TEST) require(passed(id))
        val rows=db.jsonRows("""SELECT summary FROM sl_action a JOIN sl_run r ON r.id=a.run
            WHERE r.role=? AND r.candidate=? AND a.kind='SHOT' AND a.sent=1 AND a.fingerprint IS NOT NULL ORDER BY a.rowid LIMIT 1024""",role.name,id)
        val attempted=db.scalar("""SELECT count(*) FROM sl_action a JOIN sl_run r ON r.id=a.run
            WHERE r.role=? AND r.candidate=? AND a.kind='SHOT' AND a.sent=1""",role.name,id)!!.toInt()
        val result=LearningBatch.judge(rows,role).put("attempts",attempted)
        // Interruptions, duplicates and abstentions stay in the denominator.
        if (rows.size!=attempted) result.put("status","COVERAGE")
        if (rows.size<LearningBatch.MIN_SHOTS || rows.map { it.getString("group") }.distinct().size<LearningBatch.MIN_GROUPS)
            return@studyTransaction result.put("status","INSUFFICIENT").put("sealed",false)
        val safety=db.scalar("""SELECT id FROM sl_run WHERE role=? AND candidate=? AND state!='STOPPED'""",role.name,id)
        if (safety!=null) return@studyTransaction result.put("status","INCOMPLETE").put("sealed",false)
        val locked=model.history.getJSONObject("config")
        require(locked.toString()==LearningBatch.config().toString())
        val column=role.name.lowercase()
        result.put("sealed",true)
        db.execSQL("UPDATE sl_model SET $column=? WHERE id=?",arrayOf(result.toString(),id))
        if (role==StudyRole.VALIDATION && result.optString("status")=="PASS") {
            // Only replace a best reference in a direct paired comparison.
            val best=pointer("best")
            val compared=best?.let { get(it) }?.model?.json()?.toString()?.studyHash()
            if (compared==null || rows.all { it.optString("reference")==compared }) point("best",id)
        }
        result
    }
}
