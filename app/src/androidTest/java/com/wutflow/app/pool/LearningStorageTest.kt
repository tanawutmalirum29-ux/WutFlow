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
}
