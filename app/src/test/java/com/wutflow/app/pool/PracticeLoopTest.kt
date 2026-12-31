package com.wutflow.app.pool

import com.wutflow.app.VideoInbox
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

/** Scripted measurement fixture, not game evidence. Use real table verification,
 * optimizer, power plan, pre-dispatch freeze, tracker lifecycle and nextShot. */
class PracticeLoopTest {
    private val base=PoolCourse.baseline
    private val state=PracticeLoop(PracticeVersion("original",null,base))
    private val group=studyId()
    private val run=StudyRun(studyId(),group,StudyRole.TRAIN,base,null,0,drill=StudyDrill.BANK)
    private val bounds=Bounds(122,136,902,526)
    private val rest=Bounds(39,195,43,474)
    private val gauge=GaugeSample(rest,195,true,null)
    private val screen=LabScreen(1024,576,1024,576)
    private val pixels=Pixels(screen.w,screen.h,IntArray(screen.w*screen.h))
    private val sessionId=studyId()
    private var at=1000L
    private lateinit var lock:JSONObject
    private val journal=object:StudyJournal {
        override val loop=state
        override fun prepare(id:String,board:String,at:Long,hypothesis:JSONObject) {
            lock=JSONObject(hypothesis.toString())
            if (lock.getString("kind")=="ROTATE") return
            assertEquals("SHOT",lock.getString("kind"))
            if (state.candidate!=null) assertTrue(lock.has("candidate_prediction"))
        }
        override fun event(id:String,at:Long,state:String) {}
        override fun finish(id:String,at:Long,result:EvidenceResult):EvidenceResult {
            val candidateShot=lock.getString("shooter")==state.candidate?.id
            val error=if (candidateShot) (if (state.generation<2) .02 else .17) else .09
            val power=lock.getInt("target_pct")*.01
            val data=measured(error).put("settled",true).put("candidate_error_h",.02)
                .put("signals",JSONObject().put("LAUNCH",JSONArray(listOf(power,power*2.65))))
            state.advance(lock,data,group,true)
            return EvidenceResult("REVIEWED",data)
        }
        override fun checkpoint(board:String,elapsed:Long,state:String,reason:String) {}
    }
    private fun measured(error:Double)=JSONObject().put("reason","OK").put("error_h",error)
        .put("topics",JSONObject().put("cue_motion","OK")).put("fingerprint",studyId().studyHash())
        .put("success",true).put("scratch",false).put("foul",false)
    private val session=LearningSession(run,journal) { at }.apply { curriculum=StudyPlan.build(emptyList()) }
    private val power=PowerPractice(60,60)
    private val engine=PoolAutoPlay(LabSettings(cap=60,learning=true,untimed=true),object:PoolAutoDataset {
        override fun memory():PoolExperiment=error("ordinary memory")
        override fun begin(trial:LabTrial,pixels:Pixels)=error("ordinary images")
        override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment)=error("ordinary learning")
    },power,session)
    private fun shoot() {
        val goal=session.nextLayout(false,0)
        val angle=((goal.target-goal.cue).degrees()+360)%360
        val frame=Detection(bounds,PoolPhysics.pockets,listOf(Reading(0,goal.cue,.03,.99)),
            Indicators(angle,angle,goal.target,spin=V.ZERO,meter=rest,pull=.0),positionsOnly=true)
        val shooter=state.shooter(true)
        // Exercise both writable FIT and read-only comparison turns. Supply
        // measured angles on a synthetic device with half sensitivity.
        val turn=engine.trace!=null && (state.shots<4 || state.shots>=198)
        val offset=if (state.shots>=200) 42.0 else 16.62
        var observed=if (turn) (angle+360-offset)%360 else angle
        val aligned=frame
        fun current()=aligned.copy(ui=aligned.ui.copy(aimAngle=observed,cueAngle=observed))
        repeat(100) {
            at+=100
            val frame=current()
            engine.sample(at,frame,listOf(1))
            power.frame(frame,gauge,true,false,at,at,1024,576,1024,576,PowerHistory(),null,null) { error("power") }
            val action=engine.frame(pixels,screen,at,frame,true,true,false,base,PullHistory(),PoolExpertModel())
            assertTrue("shot ${state.shots}: ${engine.label}",engine.running)
            if (action==null) return@repeat
            if (action is LabAction.Rotate) {
                assertTrue(turn && engine.claim(action,at))
                session.dispatched(true,at)
                engine.trace?.pressed(at)
                var part=requireNotNull(action.path.sweep)
                while (true) {
                    observed=(observed+360+part.turn*.5)%360
                    at+=130
                    engine.sample(at,current(),listOf(1))
                    engine.frame(pixels,screen,at,current(),true,true,false,base,PullHistory(),PoolExpertModel())
                    val next=part.follow(current()) ?: break
                    engine.continued(next,screen,at-10,at)
                    part=next
                }
                engine.delivered(true,at+5)
                return@repeat
            }
            assertTrue("shot ${state.shots}: $action",action is LabAction.Shoot)
            assertTrue(engine.claim(action,at))
            assertEquals(shooter.id,lock.getString("shooter"))
            val v=lock.getJSONObject("prediction").getJSONArray("path").getJSONArray(0)
            val speed=hypot(v.getDouble(4),v.getDouble(5))
            assertEquals(shooter.model.k.speed*lock.getInt("target_pct")/100,speed,.00002)
            session.dispatched(true,at)
            engine.delivered(true,at+10)
            at+=100
            engine.sample(at,frame,listOf(1),true,false)
            at+=100
            engine.sample(at,frame,listOf(1),false,true)
            val record=JSONObject().put("power_action",JSONObject())
            val n=state.shots
            assertFalse(engine.complete(record))
            assertFalse(engine.complete(record))
            assertEquals(n+1,state.shots)
            return
        }
        fail("no shot ${state.shots} ${engine.label}")
    }

    @Test fun sameEngineUsesAThenBThenCAndRejectsD() {
        assertNull(session.recordingReport())
        session.recordingStarted(sessionId,at)
        engine.trace=PoolPlayTrace(at)
        val ids=mutableListOf("original")
        repeat(2) { i ->
            while (state.generation==i && state.shots<200) shoot()
            assertEquals(i+1,state.generation)
            assertEquals(ids.last(),state.winner.parent)
            ids+=state.winner.id
            assertEquals(state.winner.id,state.candidate?.parent)
            assertEquals(2.18+i*.08,session.controller.k.speed,.000001)
            shoot()
            assertEquals(ids.last(),lock.getString("shooter"))
            assertEquals(2.18+i*.08,parseModel(lock.getJSONObject("model")).k.speed,.000001)
        }
        while (state.rejected==0 && state.shots<260) shoot()
        assertEquals("LIVE_LOSS",state.decision?.getString("reason"))
        assertEquals(ids.last(),state.winner.id)
        assertEquals(ids[1],state.previous?.id)
        shoot()
        assertEquals(ids.last(),lock.getString("shooter"))
        assertEquals(2.26,session.controller.k.speed,.000001)
        assertEquals(2.1,base.k.speed,.0)
        session.close("STOPPED","test")
        val report=requireNotNull(session.recordingReport())
        val resumed=PracticeClip.verify(sessionId,report)
        assertEquals(state.winner,resumed.winner)
        assertEquals(state.shots,resumed.shots)
        assertTrue(report.getInt("omitted_examples")>0)
        val settings=JSONObject().put("learning_role","TRAIN").put("lab",JSONObject().put("mode","PLAY")
            .put("cap",60).put("explore",20).put("limit",10).put("group","OPEN").put("spin",false).put("depth",2).put("untimed",true))
        val screenData=PoolData.base("1.0.16",base,"screen",1024,576,10000).put("session_id",sessionId)
            .put("part",0).put("session_ms",0).put("first_frame",0).put("video_clock","surface_elapsed")
            .put("usable",false).put("failed_cases","uncertain").put("encode_ms",0)
            .put("capture_settings",settings).put("training",report)
        val log=requireNotNull(engine.trace).finish()
        assertTrue(log.getInt("omitted")>0)
        val aim=log.getJSONObject("aim")
        assertEquals(8,aim.getInt("locks"))
        assertTrue(aim.getInt("parts")>aim.getInt("drags"))
        assertTrue(aim.getInt("learned") in 4..aim.getInt("drags"))
        assertEquals(.5,requireNotNull(PoolSwipeMemory(resumed.touch,screen,bounds.h).gain()),.0001)
        assertTrue(log.getJSONArray("events").objects().any { it.has("path_px") && it.optInt("arc_part")>0 })
        val event=PoolClipTrace(true).finish(screenData).put("lab_control",log)
        val trace=PoolData.replayTrace(listOf(event)).decodeToString()
        assertTrue(trace.toByteArray().size<=220*1024)
        assertEquals(trace.studyHash(),VideoInbox.trainingKey(trace))
        assertTrue(runCatching { PracticeClip.verify(studyId(),report) }.isFailure)
        assertTrue(runCatching { PracticeClip.verify(sessionId,report.put("checkpoint","{}")) }.isFailure)
        // Opt-in interoperability fixture, no MP4 and no network.
        System.getenv("WP_SYNTHETIC_TRACE")?.let { java.io.File(it).writeText(trace) }
    }

    @Test fun gatesRequireCoverageMagnitudeConfidenceAndSafety() {
        val stats=JSONObject()
        repeat(15) { assertEquals("MORE",PracticeGate.add(stats,.12,.01)) }
        assertEquals("MORE",PracticeGate.add(stats.put("attempts",30),.12,.01))
        val tie=JSONObject()
        repeat(120) { assertEquals("MORE",PracticeGate.add(tie,.05,.045)) }
        val mixed=JSONObject()
        repeat(16) { assertEquals("MORE",PracticeGate.add(mixed,.06,if (it%2==0) .01 else .08)) }
        repeat(12) { shoot() }
        val candidate=requireNotNull(state.candidate)
        val before=JSONObject().put("partition","SHADOW").put("trial",candidate.id)
            .put("shooter","original").put("candidate_scratch",true)
        state.advance(before,measured(.1),group,true)
        assertEquals(1,state.rejected)
        assertEquals("original",state.winner.id)
        assertNull(state.candidate)
    }

    @Test fun disjointSignalsTrainEveryWeightButNoEvaluationCanEnter() {
        val rows=List(16) { i ->
            val x=(i%4+1)/5.0
            val signals=JSONObject()
            val y=listOf(x*2.6,.7,x*x*.75,.85,(2*x-1)*.6,(2*x-1)*.16,.04)
            for (e in StudyEffect.entries) signals.put(e.name,JSONArray(listOf(x,y[e.ordinal])))
            JSONObject().put("partition","FIT").put("group",group).put("role","TRAIN")
                .put("fingerprint",studyId().studyHash()).put("signals",signals)
        }
        val (v,report)=requireNotNull(PracticeFit.build(state.winner,rows))
        assertTrue(v.model.k.values().zip(base.k.values()).all { it.first!=it.second })
        val extra=requireNotNull(v.model.practice)
        assertTrue(extra.follow<1 && extra.friction==1.0 && extra.residual>0)
        for (effect in StudyEffect.entries) {
            val result=report.getJSONObject(effect.name)
            assertEquals(1,result.getInt("groups"))
            assertEquals(3,result.getJSONArray("fits").length())
        }
        val rolling=rows.map { row ->
            JSONObject(row.toString()).put("signals",JSONObject().put("DRAG",JSONArray(listOf(.2,.10))))
        }
        val roll=requireNotNull(PracticeFit.build(state.winner,rolling)).first
        assertTrue(requireNotNull(roll.model.practice).friction>1.0)
        assertEquals(base.k.drag,roll.model.k.drag,.0)
        assertNull(PracticeFit.build(state.winner,rows.take(11)))
        for (role in listOf("VALIDATION","TEST")) {
            rows.first().put("role",role)
            assertTrue(runCatching { PracticeFit.build(state.winner,rows) }.isFailure)
        }
        rows.first().put("role","TRAIN").put("partition","PAIR")
        assertTrue(runCatching { PracticeFit.build(state.winner,rows) }.isFailure)
        assertTrue(runCatching { StudyExperiments.compare(rows,practice=true) }.isFailure)
        assertNull(parseModel(v.model.json()).practice)
    }

    @Test fun halfPairRestoresWithoutAuthorizingDifferentLayoutOrGame() {
        while (state.first==null && state.shots<60) shoot()
        val copy=PracticeLoop.read(JSONObject(state.json().toString()))
        assertNotNull(copy.first)
        assertEquals(PracticePart.FIT,copy.part(false))
        assertEquals(copy.winner,copy.shooter(false))
        val a=copy.first!!.getJSONObject("placement")
        val b=JSONObject(a.toString())
        b.getJSONArray("balls").getJSONArray(0).put(0,.32)
        assertFalse(PracticeLoop.comparable(a,b))
        val exam=LearningSession(run.copy(role=StudyRole.TEST,drill=StudyDrill.GAME),journal) { at }
        assertNull(exam.loop)
        assertNull(exam.swipeProfile(screen,390))
        assertNull(LearningSession(run.copy(role=StudyRole.VALIDATION),journal) { at }.swipeProfile(screen,390))
        assertFalse(requireNotNull(session.swipeProfile(screen,390)).record(31000,20.0,10.0,0,elapsed=250))
        assertFalse(exam.arranging)
        assertEquals(base,exam.controller)
        copy.advance(JSONObject().put("partition","PAIR").put("shooter",copy.candidate!!.id)
            .put("trial",copy.candidate!!.id),measured(.02).put("scratch",true),group,true)
        assertEquals("UNSAFE_SHOT",copy.decision?.getString("reason"))
        assertEquals("original",copy.winner.id)
    }
}
