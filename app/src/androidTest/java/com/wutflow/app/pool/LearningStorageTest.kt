package com.wutflow.app.pool

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LearningStorageTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun pausedDrillKeepsItsPlanButNeverResumesAGestureOrEditsAnExam() {
        val name="study-${studyId()}.db"
        try {
            PoolStore(context,name).use { store ->
                val repo=LearningStore(context,store)
                val options=StudyOptions(drill=StudyDrill.CUT)
                assertTrue(runCatching { repo.start(options.copy(role=StudyRole.TEST)) }.isFailure)
                val original=repo.start(options).first
                original.close("PAUSED","test")
                assertEquals(StudyDrill.CUT,repo.stats(0).pendingDrill)
                val next=repo.start(StudyOptions(),original.run.id).first
                assertEquals(StudyDrill.CUT,next.run.drill)
                assertNull(next.layout)
                assertEquals("0",repo.db.scalar("SELECT count(*) FROM sl_action"))
                next.close("STOPPED","test")
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun migrateV2KeepImagesOverOneHundredAndNeverResumeGestures() {
        val name="study-${studyId()}.db"
        try {
            context.openOrCreateDatabase(name,0,null).use { db ->
                db.execSQL("CREATE TABLE state(name TEXT PRIMARY KEY,value TEXT NOT NULL)")
                db.execSQL("CREATE TABLE lab_trials(id TEXT UNIQUE,photo BLOB NOT NULL,hypothesis TEXT)")
                db.execSQL("INSERT INTO lab_trials VALUES('old',x'ABCD','legacy')")
                db.version=2
            }
            var group=""
            var runId=""
            PoolStore(context,name).use { store ->
                val repo=LearningStore(context,store)
                assertEquals(3,repo.db.version)
                assertEquals("ABCD",repo.db.scalar("SELECT hex(photo) FROM lab_trials"))
                val session=repo.start(StudyOptions()).first
                group=session.run.group
                runId=session.run.id
                val db=repo.db
                repeat(105) { i ->
                    db.execSQL("""INSERT INTO sl_action(id,run,board,kind,hypothesis,sent,phase,bytes,usable,reason)
                        VALUES(?,?,?,'SHOT','{}',1,'REVIEWED',2,1,'OK')""",arrayOf("$i",runId,session.run.board))
                    for (t in listOf("aim","power")) db.execSQL("INSERT INTO sl_topic VALUES(?,?,'OK')",arrayOf("$i",t))
                }
                db.execSQL("""INSERT INTO sl_action(id,run,board,kind,hypothesis,sent,phase,bytes)
                    VALUES('lost',?,?,'SHOT','{}',1,'SENT',2)""",arrayOf(runId,session.run.board))
                // Process loss before any measurement or explicit close.
            }
            PoolStore(context,name).use { store ->
                val repo=LearningStore(context,store)
                repo.recover()
                val s=repo.stats()
                assertEquals(106,s.attempts)
                assertEquals(105,s.usable)
                assertEquals(105,s.topics["power"])
                assertEquals(105,s.topics["aim"])
                assertEquals(runId,s.pending)
                assertEquals("INTERRUPTED",repo.db.scalar("SELECT phase FROM sl_action WHERE id='lost'"))
                assertNull(repo.entry("lost").after)
                val resumed=repo.start(StudyOptions(role=StudyRole.TEST),s.pending).first
                assertEquals(group,resumed.run.group)
                assertEquals(StudyRole.TRAIN,resumed.run.role)
                assertEquals(106,resumed.trials)
                assertEquals("0",repo.db.scalar("SELECT count(*) FROM sl_event"))
                resumed.close("STOPPED","จบ")
                assertNull(repo.stats().pending)
                assertEquals("legacy",repo.db.scalar("SELECT hypothesis FROM lab_trials"))
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun damagedPlanAndFullQuotaCannotResume() {
        val name="study-${studyId()}.db"
        try {
            PoolStore(context,name).use { store ->
                val repo=LearningStore(context,store)
                val session=repo.start(StudyOptions(quotaMb=256)).first
                session.close("PAUSED","pause")
                val id=session.run.id
                repo.db.execSQL("UPDATE sl_run SET digest='invalid'")
                assertTrue(runCatching { repo.start(StudyOptions(),id) }.isFailure)
                assertEquals(id,repo.stats().pending)
                assertFalse(repo.available(0))
                assertTrue(runCatching { repo.start(StudyOptions(quotaMb=0)) }.isFailure)
                assertEquals("0",repo.db.scalar("SELECT count(*) FROM sl_run WHERE state='RUNNING'"))
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun batchIsIdempotentAndRollbackLeavesOfficialAndExpertUntouched() {
        val name="study-${studyId()}.db"
        try {
            PoolStore(context,name).use { store ->
                val repo=LearningStore(context,store)
                val original=store.original()
                val expert=store.physicsExpertSummary()
                fun collect(role:StudyRole,candidate:String?=null) {
                    repeat(3) {
                        val session=repo.start(StudyOptions(role=role,candidateId=candidate)).first
                        val run=session.run
                        repeat(4) {
                            val id=studyId()
                            val row=JSONObject().put("id",id).put("fingerprint",id.studyHash()).put("group",run.group)
                                .put("role",role.name).put("measured_pct",50).put("target_pct",50).put("lesson","ชนตรง")
                                .put("speed_h_s",1.2).put("error_h",.08).put("candidate_error_h",.04)
                            repo.db.execSQL("""INSERT INTO sl_action(id,run,board,kind,hypothesis,sent,phase,bytes,usable,reason,fingerprint,summary)
                                VALUES(?,?,?,'SHOT','{}',1,'REVIEWED',2,1,'OK',?,?)""",arrayOf(id,run.id,run.board,id.studyHash(),row.toString()))
                        }
                        session.close("STOPPED","test")
                    }
                }
                collect(StudyRole.TRAIN)
                val candidate=requireNotNull(repo.shelf.train(original))
                assertNull(repo.shelf.train(original))
                assertTrue(runCatching { repo.shelf.select(candidate.id) }.isFailure)
                collect(StudyRole.VALIDATION,candidate.id)
                assertEquals("PASS",repo.shelf.judge(candidate.id,StudyRole.VALIDATION).getString("status"))
                collect(StudyRole.TEST,candidate.id)
                assertEquals("PASS",repo.shelf.judge(candidate.id,StudyRole.TEST).getString("status"))
                assertTrue(runCatching { repo.shelf.judge(candidate.id,StudyRole.TEST) }.isFailure)
                assertEquals(12,repo.shelf.trainCases(original).size)
                repo.shelf.select(candidate.id)
                assertEquals(candidate.id,repo.shelf.pointer("selected"))
                repo.shelf.rollback()
                assertNull(repo.shelf.pointer("selected"))
                assertTrue(runCatching { repo.shelf.remove(candidate.id) }.isFailure)
                assertEquals(original,store.original())
                assertEquals(expert,store.physicsExpertSummary())
                assertEquals(0,store.count("queued"))
                val export=StudyPackage.write(context.cacheDir,repo.shelf.cards().single())
                try {
                    val restored=StudyPackage.read(export)
                    assertEquals(candidate.id,restored.id)
                    val second="study-${studyId()}.db"
                    try {
                        PoolStore(context,second).use { other ->
                            val shelf=StudyShelf(other.writableDatabase)
                            shelf.restore(restored)
                            shelf.restore(restored)
                            assertEquals("12",other.writableDatabase.scalar("SELECT count(*) FROM sl_import"))
                            assertEquals(1,shelf.cards().size)
                            assertNull(shelf.pointer("selected"))
                            assertFalse(shelf.passed(restored.id))
                        }
                    } finally { context.deleteDatabase(second) }
                } finally { export.delete() }
                repo.shelf.select(candidate.id)
                repo.db.execSQL("UPDATE sl_model SET snapshot='{}'")
                assertNull(repo.shelf.get(candidate.id))
                assertNotNull(repo.recover())
                assertNull(repo.shelf.pointer("selected"))
                assertEquals(original,repo.start(StudyOptions()).first.run.controller)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun committedMeasurementsResumeOnceWithFreshSessionAndCorruptTailFallback() {
        val name="study-${studyId()}.db"
        val screen=LabScreen(1024,576,1024,576)
        val meter=Bounds(39,195,43,474)
        val start=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,
            listOf(Reading(0,V(.55,.55),.03,.99)),
            Indicators(270.0,270.0,V(.55,.03),spin=V.ZERO,meter=meter,pull=.0),positionsOnly=true)
        val goal=StudyLayout.choose(StudyDrill.BANK,0,false,null)
        var tick=1000L
        fun fire(s:LearningSession,n:Int):EvidenceResult {
            val pct=60
            val plan=PowerPlan(pct,1024,576,1024,576,41,195,330,600,180,80,80,false,270.0,start,
                GaugeSample(meter,195,true,null),tick)
            val choice=LabChoice(goal.railRoute(start),pct,V.ZERO,.0,"key",true)
            val forecast=Trace(emptyList(),emptyList(),listOf(Ball(0,V(.55,.30))),emptySet(),2000,true)
            s.layout=goal
            s.sample(tick,start,listOf(1),false,false)
            s.prepare(LabAction.Shoot(screen,tick,plan),choice,null,forecast,forecast,forecast)
            s.dispatched(true,tick)
            s.callback(true,tick+5)
            var frame=start
            for (y in listOf(.40,.20,.03,.16,.25,.27+n*.001)) {
                tick+=80
                frame=start.copy(balls=listOf(start.balls.single().copy(center=V(.55,y))))
                s.sample(tick,frame,listOf(1),true,false)
            }
            tick+=80
            s.sample(tick,frame,listOf(1),false,true)
            val shot=JSONObject().put("source","observation").put("observations",PoolData.detection(start,1024,576))
                .put("power_action",JSONObject().put("target_pct",pct).put("measured_pct",60).put("samples",3).put("status","MEASURED"))
                .put("actual_results",PoolData.detection(frame,1024,576))
                .put("stroke",JSONObject().put("cue_continuous",true).put("speed",1.5).put("samples",5))
            tick+=100
            return requireNotNull(s.complete(shot)).also { assertNull(s.complete(shot)) }
        }
        try {
            lateinit var run:String
            lateinit var trial:String
            PoolStore(context,name).use { store ->
                val repo=LearningStore(context,store)
                val session=repo.start(StudyOptions(drill=StudyDrill.BANK,minutes=0)).first
                run=session.run.id
                val profile=requireNotNull(session.swipeProfile(screen,390))
                repeat(3) { assertTrue(profile.record(31000,42.0,21.0,0,parts=3,gap=21.0,elapsed=700)) }
                repeat(12) { assertTrue(fire(session,it).usable) }
                trial=requireNotNull(session.loop?.candidate).id
                assertEquals(12,session.trials)
                assertEquals(12,repo.shelf.trainCases(store.original()).size)
                assertEquals(0,store.count("queued"))
                assertNull(session.recordingReport())
                // No close callback before simulated process loss.
            }
            PoolStore(context,name).use { store ->
                val repo=LearningStore(context,store)
                repo.recover()
                val session=repo.start(StudyOptions(),run).first
                assertEquals(12,session.loop?.shots)
                val frozen=requireNotNull(session.swipeProfile(screen,390))
                assertEquals(.5,requireNotNull(frozen.gain()),.00001)
                assertFalse(frozen.record(31000,20.0,14.0,0,elapsed=200))
                assertEquals(trial,session.loop?.candidate?.id)
                val settings=JSONObject().put("learning_role","TRAIN").put("lab",JSONObject().put("untimed",true))
                val movie=PoolSessionTrace(store,settings,session.controller,session)
                movie.started(tick,10000,1024,576)
                assertTrue(fire(session,13).usable)
                assertEquals("DUPLICATE",fire(session,13).data.optString("reason"))
                assertEquals(12,repo.shelf.trainCases(store.original()).size)
                assertTrue(fire(session,14).usable) // another SHADOW
                assertTrue(fire(session,15).usable) // new FIT in the same resumed group
                val lesson=requireNotNull(session.curriculum).getJSONObject(StudyPlan.key(session.lesson,60))
                assertEquals(1,lesson.getInt("groups"))
                assertEquals(13,repo.shelf.trainCases(store.original()).size)
                session.close("STOPPED","time limit")
                val trace=requireNotNull(movie.finish(LabStop.LIMIT))
                val clip=JSONObject(trace).getJSONArray("events").getJSONObject(0).getJSONObject("data")
                val report=clip.getJSONObject("training")
                assertEquals(4,report.getInt("shots"))
                assertEquals(16,PracticeClip.verify(clip.getString("session_id"),report).shots)
                assertEquals(trace.studyHash(),com.wutflow.app.VideoInbox.trainingKey(trace))
                repo.db.execSQL("UPDATE sl_practice SET snapshot='broken' WHERE seq=(SELECT max(seq) FROM sl_practice)")
                val fresh=repo.start(StudyOptions()).first
                assertEquals(trial,fresh.loop?.candidate?.id)
                assertEquals(16,fresh.loop?.shots)
                assertEquals(.5,requireNotNull(fresh.swipeProfile(screen,390)?.gain()),.00001)
                assertEquals(0,fresh.trials)
                assertNotEquals(run,fresh.run.id)
                fresh.close("STOPPED","test")
            }
        } finally { context.deleteDatabase(name) }
    }
    @Test fun fixedTrainingAndManualSoloKeepDistinctRunSettingsOnResume() {
        val name="study-${studyId()}.db"
        try {
            PoolStore(context,name).use { store ->
                val repo=LearningStore(context,store)
                val options=StudyOptions(drill=StudyDrill.SOLO,lockedPower=10,manualSolo=true)
                assertTrue(runCatching { repo.start(options.copy(lockedPower=9)) }.isFailure)
                assertTrue(runCatching { repo.start(options.copy(drill=StudyDrill.GAME)) }.isFailure)
                assertTrue(runCatching { repo.start(options.copy(lockedPower=null)) }.isFailure)
                val s=repo.start(options).first
                s.close("PAUSED","test")
                assertTrue(repo.stats().pendingManual)
                assertEquals(10,repo.stats().pendingPower)
                val (back,settings)=repo.start(StudyOptions(),s.run.id)
                assertTrue(back.run.manualSolo && settings.fixed && settings.allowsPower(10))
                assertFalse(settings.allowsPower(11))
                assertEquals(10,back.nextLayout(false,0).soloPower)
                assertNull(back.layout)
                back.close("STOPPED","test")
                for (mode in listOf(StudyDrill.GAME,StudyDrill.SOLO,StudyDrill.DIRECT)) {
                    val (auto,control)=repo.start(StudyOptions(drill=mode,lockedPower=43))
                    assertTrue(control.fixed && control.allowsPower(43))
                    assertFalse(control.allowsPower(42) || control.allowsPower(44) || auto.run.manualSolo)
                    if (mode==StudyDrill.SOLO) assertEquals(43,auto.nextLayout(false,0).soloPower)
                    auto.close("STOPPED","test")
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun soloExportStreamsOnlySentTrainingShotsWithTheCommittedModelAndObservedMotion() {
        val name="study-${studyId()}.db"
        try {
            PoolStore(context,name).use { store ->
                val repo=LearningStore(context,store)
                val s=repo.start(StudyOptions(drill=StudyDrill.SOLO,manualSolo=true,lockedPower=10)).first
                val goal=s.nextLayout(false,0)
                assertEquals(10,goal.soloPower)
                val meter=Bounds(39,195,43,474)
                val d=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,
                    listOf(Reading(0,goal.cue,.03,.99)),Indicators(270.0,270.0,goal.target,
                        spin=V.ZERO,meter=meter,pull=.0),positionsOnly=true)
                var t=android.os.SystemClock.elapsedRealtime()
                val settings=JSONObject().put("target_pct",10).put("locked_pct",10).put("manual_solo",true)
                    .put("learning_role","TRAIN").put("live_route",true)
                    .put("lab",JSONObject().put("mode","PLAY").put("group","OPEN").put("cap",100).put("fixed",true)
                        .put("depth",2).put("explore",20).put("limit",10).put("spin",false).put("untimed",true))
                val clip=PoolSessionTrace(store,settings,s.controller,s)
                val start=t
                val controls=PoolPlayTrace(start)
                clip.started(start,System.currentTimeMillis(),1024,576)
                val pixels=Pixels(1024,576,IntArray(1024*576))
                clip.append(pixels,start,d,FrameAudit().apply { observed(d) },null)
                val plan=PowerPlan(10,1024,576,1024,576,41,195,222,600,180,80,80,false,270.0,d,
                    GaugeSample(meter,195,true,null),t)
                val forecast=Trace(emptyList(),emptyList(),listOf(Ball(0,V(.54,.40))),emptySet(),2000,true)
                s.layout=goal
                s.sample(t,d,listOf(1),false,false)
                val shot=LabAction.Shoot(LabScreen(1024,576,1024,576),t,plan)
                controls.control(shot,1)
                controls.delivered(t+5,true)
                s.prepare(shot,
                    LabChoice(goal.railRoute(d),10,V.ZERO,.0,"key",true),null,forecast,null,forecast)
                s.dispatched(true,t)
                s.callback(true,t+5)
                var frame=d
                for (i in 1..6) {
                    t+=80
                    frame=d.copy(balls=listOf(d.balls.single().copy(center=goal.cue+V(.0,-.02*i))))
                    s.sample(t,frame,listOf(1),true,false)
                }
                s.sample(t+80,frame,listOf(1),false,true)
                val record=JSONObject().put("id",studyId()).put("source","observation").put("observations",PoolData.detection(d,1024,576))
                    .put("power_action",JSONObject().put("target_pct",10).put("measured_pct",10.3)
                        .put("samples",3).put("status","MEASURED"))
                    .put("actual_results",PoolData.detection(frame,1024,576))
                    .put("stroke",JSONObject().put("cue_continuous",true).put("speed",.26).put("samples",6))
                assertTrue(requireNotNull(s.complete(record)).data.getBoolean("solo_valid"))
                clip.append(pixels,t+80,frame,FrameAudit().apply { observed(frame) },null)
                clip.shot(record)
                val trace=requireNotNull(clip.finish(LabStop.USER,controls))
                val payload=JSONObject(trace).getJSONArray("events").getJSONObject(0).getJSONObject("data")
                assertEquals(1,payload.getJSONObject("training").getInt("usable"))
                assertEquals("PATH",payload.getJSONArray("shot_records").getJSONObject(0)
                    .getJSONObject("solo_result").getString("basis"))
                System.getenv("WP_MANUAL_TRACE")?.let { java.io.File(it).writeText(trace) }
                s.close("STOPPED","test")
                val out=java.io.ByteArrayOutputStream()
                assertEquals(1,SoloExport.write(repo.db,out))
                val row=JSONObject(out.toString("UTF-8"))
                assertEquals(10,row.getJSONObject("before").getInt("target_pct"))
                assertTrue(row.getJSONObject("before").getBoolean("manual_solo"))
                assertEquals(10,row.getJSONObject("before").getInt("locked_pct"))
                assertEquals("PATH",record.getJSONObject("solo_result").getString("basis"))
                assertEquals(10.3,row.getJSONObject("after").getDouble("measured_pct"),.001)
                assertEquals(7,row.getJSONObject("after").getJSONArray("samples").length())
                assertEquals(s.controller,PracticeVersion.read(row.getJSONObject("after")
                    .getJSONObject("progress").getJSONObject("winner")).model)
                assertFalse(row.getJSONObject("before").has("controls"))
                repo.db.execSQL("UPDATE sl_run SET role='TEST'")
                assertEquals(0,SoloExport.write(repo.db,java.io.ByteArrayOutputStream()))
            }
        } finally { context.deleteDatabase(name) }
    }
}
