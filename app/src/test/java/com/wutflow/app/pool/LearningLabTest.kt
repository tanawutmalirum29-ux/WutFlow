package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class LearningLabTest {
    private val rest=Bounds(39,195,43,474)
    private val gauge=GaugeSample(rest,195,true,null)
    private val screen=LabScreen(1024,576,1024,576)
    private val cue=Reading(0,V(1.0,.84),.03,.97)
    private val red=Reading(null,V(1.0,.25),.03,.35,tint=3)
    private val frame=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,
        listOf(cue,red,red.copy(center=V(.23,.62))),
        Indicators(270.0,270.0,V(1.0,.31),spin=V.ZERO,meter=rest,pull=0.0),positionsOnly=true)
    private val keys=listOf(7,9,10)
    private val original=PoolCourse.baseline
    private fun after()=frame.copy(balls=listOf(cue.copy(center=V(1.0,.32)),
        red.copy(center=V(1.0,.12)),frame.balls.last()))
    private fun record(power:Double=52.0)=JSONObject().put("source","observation")
        .put("observations",PoolData.detection(frame,1024,576))
        .put("power_action",JSONObject().put("target_pct",60).put("status","MEASURED")
            .put("samples",3).put("measured_pct",power))
        .put("actual_results",PoolData.detection(after(),1024,576))
        .put("stroke",JSONObject().put("samples",5).put("cue_continuous",true).put("speed",1.2))
    private fun initial()=JSONObject().put("target_pct",60).put("goal_deg",270).put("kind","SHOT")
        .put("cue_stop",V(1.0,.30).xy()).put("observations",PoolData.detection(frame,1024,576))
    private fun path(swap:Boolean=false,gap:Boolean=false):StudyTrack {
        val observed=StudyTrack(0,frame,keys,1)
        for (i in 1..5) {
            val f=if (i<5) frame.copy(balls=listOf(cue.copy(center=V(1.0,.84-.1*i)),red,frame.balls.last())) else after()
            observed.sample(80L*i,if (gap && i==2) null else f,if (swap && i==4) listOf(7,11,10) else keys,true)
        }
        return observed
    }
    @Test fun signedMeterErrorDoesNotEraseIndependentContinuousCueWhenColoursSwap() {
        val result=path(swap=true).judge(initial(),record(),true,true)
        assertEquals(-8.0,result.data.getDouble("power_delta_pp"),.00001)
        assertEquals(52.0,result.data.getDouble("measured_pct"),.00001)
        assertEquals(.02,result.data.getDouble("error_h"),.00001)
        assertEquals(7.8,result.data.getDouble("error_px"),.00001)
        assertTrue(result.eligible.containsAll(listOf(StudyTopic.POWER,StudyTopic.AIM,StudyTopic.CUE_MOTION)))
        assertFalse(StudyTopic.OBJECT_MOTION in result.eligible)
        assertFalse(StudyTopic.POCKET in result.eligible)
        assertEquals("IDENTITY",result.data.getJSONObject("topics").getString("object_motion"))
        assertTrue(StudyTopic.OBJECT_MOTION in path().judge(initial(),record(),true,true).eligible)
    }
    @Test fun gapAndSimulatorAndUnsettledNeverBecomePhysicsTruth() {
        val partial=path(gap=true).judge(initial(),record(),true,true)
        assertTrue(StudyTopic.POWER in partial.eligible)
        assertFalse(StudyTopic.CUE_MOTION in partial.eligible)
        assertFalse(partial.data.has("speed_h_s"))
        assertFalse(path().judge(initial(),record().put("source","simulator"),true,true).usable)
        assertFalse(path().judge(initial(),record(),true,false).usable)
        assertFalse(path().judge(initial(),record(),false,true).usable)
        assertFalse(path().judge(initial().put("kind","BREAK"),record(),true,true).usable)
        assertFalse(StudyTrack(0,frame,keys,1).judge(initial(),record(),true,true).usable)
        val noSpin=record().apply { getJSONObject("observations").remove("spin") }
        assertFalse(StudyTopic.CUE_MOTION in path().judge(initial(),noSpin,true,true).eligible)
    }

    private class Log:StudyJournal {
        val events=mutableListOf<String>()
        var locked:JSONObject?=null
        var fail=false
        var afterWrite:()->Unit={}
        override fun prepare(id:String,board:String,at:Long,hypothesis:JSONObject) {
            if (fail) error("full")
            events+="PREPARED"
            locked=JSONObject(hypothesis.toString())
            afterWrite()
        }
        override fun event(id:String,at:Long,state:String) { events+=state }
        override fun finish(id:String,at:Long,result:EvidenceResult):EvidenceResult { events+=result.phase;return result }
        override fun checkpoint(board:String,elapsed:Long,state:String,reason:String) { events+=state }
    }
    private val log=Log()
    private var now=1000L
    private val session=LearningSession(StudyRun(studyId(),studyId(),StudyRole.TRAIN,original,null,60000),log) { now }
    private val settings=LabSettings(cap=60,untimed=true,learning=true)
    private val practice=PowerPractice(60,60)
    private val engine=PoolAutoPlay(settings,object:PoolAutoDataset {
        override fun memory():PoolExperiment=error("legacy memory")
        override fun begin(trial:LabTrial,pixels:Pixels)=error("legacy images")
        override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment)=error("legacy trainer")
    },practice,session)
    private fun proposal(d:Detection=frame):LabAction? {
        val pixels=Pixels(1024,576,IntArray(1024*576))
        repeat(90) {
            now+=80
            engine.sample(now,d,keys)
            practice.frame(d,gauge,true,false,now,now,1024,576,1024,576,PowerHistory(),null,null) { error("unexpected") }
            val a=engine.frame(pixels,screen,now,d,true,true,false,original,PullHistory(),PoolExpertModel())
            if (a!=null || !engine.running) return a
        }
        return null
    }
    @Test fun realControllerPathLocksBeforeClaimAndKeepsInterruptedCommandSeparate() {
        val shot=proposal()
        assertTrue(engine.label,shot is LabAction.Shoot)
        val frozen=requireNotNull(log.locked)
        assertTrue(frozen.has("cue_stop"))
        assertTrue(frozen.getJSONObject("prediction").getJSONArray("path").length()>0)
        assertTrue(engine.claim(requireNotNull(shot),now))
        session.dispatched(true,now)
        engine.delivered(true,now+20)
        engine.stop("pause")
        session.close("PAUSED","pause")
        assertEquals(listOf("PREPARED","SENT","DELIVERED","INTERRUPTED","PAUSED"),log.events)
        assertFalse(engine.claim(shot,now))
        assertEquals(0,session.usable)
    }
    @Test fun hiddenSpinMarkerDoesNotBlockCentrePlayOrBecomeMeasuredPhysics() {
        val hidden=frame.copy(ui=frame.ui.copy(spin=null))
        val shot=proposal(hidden) as LabAction.Shoot
        assertEquals("DEFAULT_CENTER",log.locked?.getString("spin_basis"))
        assertNull(shot.plan.frame.ui.spin)
        val motion=StudyTrack(0,hidden,keys,1)
        repeat(5) { i -> motion.sample(80L*(i+1),after(),keys,true) }
        val result=motion.judge(initial(),record(),true,true)
        assertTrue(StudyTopic.POWER in result.eligible)
        assertFalse(StudyTopic.CUE_MOTION in result.eligible)
        assertFalse(result.data.has("speed_h_s"))
        assertEquals("SPIN",result.data.getJSONObject("topics").getString("cue_motion"))
    }
    @Test fun transactionFailureAndExpiryFailClosed() {
        log.fail=true
        assertNull(proposal())
        assertFalse(engine.running)
        assertNull(log.locked)
    }
    @Test fun slowCommitRevokesStrokeBeforeItLeavesWorker() {
        log.afterWrite={now+=201}
        assertNull(proposal())
        assertFalse(engine.running)
        session.close("PAUSED","stale")
        assertTrue("CANCELLED" in log.events)
    }
    @Test fun pauseBetweenPrepareAndClaimCannotRestartAnOldGesture() {
        val action=requireNotNull(proposal())
        engine.stop("pause",LabStop.USER)
        assertFalse(engine.claim(action,now))
        assertFalse(session.live(now))
        val active=session.elapsed()
        now+=40000
        assertEquals(active,session.elapsed())
    }
    @Test fun timedSessionExpiresEvenDuringAim() {
        val action=requireNotNull(proposal())
        now+=61000
        assertTrue(session.expired())
        assertFalse(engine.claim(action,now))
    }

    private fun cases(role:StudyRole=StudyRole.TRAIN,gain:Double=.02):List<JSONObject> {
        val groups=List(3) { studyId() }
        return List(12) { i -> JSONObject().put("id",studyId()).put("fingerprint","$role/$i".studyHash())
            .put("role",role.name).put("lesson","ชนตรง").put("group",groups[i/4])
            .put("measured_pct",50).put("target_pct",60).put("speed_h_s",1.2)
            .put("error_h",.08).put("candidate_error_h",.08-gain) }
    }
    @Test fun trainerUsesMeasuredPowerAndIndependentGroupsAndNoOtherRole() {
        val rows=cases()
        assertEquals(2.18,requireNotNull(LearningBatch.fit(rows,original)),.000001)
        assertNull(LearningBatch.fit(rows.dropLast(1),original))
        assertNull(LearningBatch.fit(rows+rows,original))
        assertNull(LearningBatch.fit(rows.onEach { it.put("group","one-day") },original))
        assertTrue(runCatching { LearningBatch.fit(cases(StudyRole.VALIDATION),original) }.isFailure)
        assertEquals(StudyPlan.build(emptyList()).toString(),StudyPlan.build(cases(StudyRole.TEST)).toString())
    }
    @Test fun judgeSeparatesImprovementRegressionAbstentionAndTinySample() {
        val role=StudyRole.VALIDATION
        fun status(rows:List<JSONObject>)=LearningBatch.judge(rows,role).getString("status")
        assertEquals("PASS",status(cases(role)))
        assertEquals("REGRESSION",status(cases(role,-.02)))
        assertEquals("INSUFFICIENT",status(cases(role).take(8)))
        assertEquals("COVERAGE",status(cases(role).apply { last().remove("candidate_error_h") }))
        assertEquals("REGRESSION",status(cases(role).apply { last().put("candidate_scratch",true) }))
        assertEquals("REGRESSION",status(cases(role).onEach { it.put("baseline_error_h",.01) }))
        assertEquals("COVERAGE",status(cases(role).onEach { it.put("reference",studyId()) }))
        assertEquals("REGRESSION",status(cases(role).onEach {
            it.put("object_error_h",.02).put("candidate_object_error_h",.05)
        }))
    }
    @Test fun nonlinearExperimentUsesOnlyTrainAndReportsCostAndSampleEfficiency() {
        val groups=List(4) { studyId() }
        val records=List(24) { i ->
            val x=listOf(.2,.4,.6,.8)[i%4]
            JSONObject().put("group",groups[i/6]).put("fingerprint",i.toString().studyHash())
                .put("role","TRAIN").put("measured_pct",x*100).put("speed_h_s",StudyCurve.speed(x,2.18,.48))
        }
        val result=StudyCurve.compare(records,original)
        assertEquals("DEVELOPMENT",result.getString("status"))
        assertEquals(6,result.getInt("held_out"))
        assertEquals(18,result.getInt("curve_n"))
        assertFalse(result.has("linear_n"))
        val step=result.getJSONArray("steps").getJSONObject(0)
        assertTrue(step.getDouble("curve")<step.getDouble("linear"))
        assertTrue(step.getLong("extra_fit_us")>=0)
        assertEquals(0.0,StudyCurve.speed(.0,2.1,.6),.0)
        assertEquals(2.1,StudyCurve.speed(1.0,2.1,-.6),.0)
        assertNull(StudyCurve.bend(cases(),2.1))
        assertTrue(runCatching { StudyCurve.compare(cases(StudyRole.TEST),original) }.isFailure)
        assertEquals("MORE_GROUPS",StudyCurve.compare(records.take(18),original).getString("status"))
    }
    @Test fun oneCompleteCentreTrialIsCountedOnceAndCannotMutateOrdinaryMemory() {
        val shot=proposal() as LabAction.Shoot
        assertTrue(engine.claim(shot,now))
        session.dispatched(true,now)
        engine.delivered(true,now+10)
        repeat(4) { i ->
            now+=80
            val f=frame.copy(balls=listOf(cue.copy(center=V(1.0,.7-i*.1)),red,frame.balls.last()))
            engine.sample(now,f,keys,true,false)
        }
        now+=80
        engine.sample(now,after(),keys,false,true)
        val record=record().apply { getJSONObject("power_action").put("target_pct",shot.plan.target) }
        assertFalse(engine.complete(record))
        assertEquals(1,session.trials)
        assertEquals(1,session.usable)
        assertEquals(listOf("PREPARED","SENT","DELIVERED","MOVING","SETTLED","REVIEWED"),
            log.events.filterNot { it=="RUNNING" })
        assertFalse(engine.complete(record))
        assertEquals(1,session.trials)
    }
    @Test fun offlineZipRoundTripAndCorruption() {
        val train=cases()
        val hash=train.map { it.getString("fingerprint") }.sorted().joinToString("/").studyHash()
        val h=JSONObject().put("train",JSONArray(train)).put("groups",3).put("active_ms",6000).put("created",12345)
            .put("shots",12).put("config",LearningBatch.config()).put("batch",hash).put("source",original.json())
        val extra=(cases()+cases().take(4)).mapIndexed { i,row ->
            row.put("signals",JSONObject().put("DRAG",JSONArray(listOf((i%4+1)*.2,.55))))
                .put("fingerprint","extra-$i".studyHash())
        }
        val probes=StudyExperiments.compare(extra).put("inputs",JSONArray(extra))
            .put("batch",extra.joinToString("/") { it.getString("fingerprint") }.studyHash())
        assertEquals(3,probes.getJSONObject("DRAG").getJSONArray("fits").length())
        h.put("experiments",probes)
        val m=StudyModel(studyId(),"WP Trained 001",original.copy(k=Coefficients(speed=2.18)),"original-test",original,h)
        val folder=File("build/reports/wp-lab")
        val card=StudyCard(m,false,LearningBatch.judge(cases(StudyRole.VALIDATION),StudyRole.VALIDATION),
            null,false,false,true,true)
        val zip=StudyPackage.write(folder,card)
        assertEquals(m.id,StudyPackage.read(zip).id)
        val altered=File(folder,"tampered.zip")
        ZipFile(zip).use { input ->
            ZipOutputStream(altered.outputStream()).use { out ->
                for (e in input.entries()) {
                    out.putNextEntry(ZipEntry(e.name))
                    input.getInputStream(e).use { it.copyTo(out) }
                    if (e.name=="model_weights.json") out.write(32)
                    out.closeEntry()
                }
            }
        }
        assertTrue(runCatching { StudyPackage.read(altered) }.isFailure)
    }
}
