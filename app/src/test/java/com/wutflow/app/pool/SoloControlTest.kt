package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SoloControlTest {
    private val base=PoolCourse.baseline
    private val screen=LabScreen(1024,576,1280,720)
    private val pixels=Pixels(screen.w,screen.h,IntArray(screen.w*screen.h))
    private val meter=Bounds(39,195,43,474)
    private val gauge=GaugeSample(meter,meter.t,true,null)
    private val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
        V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
    private val expert=PoolExpertModel()
    private fun frame(x:Double=.54,angle:Double=.0)=Detection(Bounds(122,136,902,526),holes,
        listOf(Reading(0,V(x,.5),.0295,.98)),Indicators(angle,angle,V(1.97,.5),spin=V.ZERO,
            meter=meter,pull=.0),positionsOnly=true)
    private class Journal(model:Model):StudyJournal {
        override val loop=PracticeLoop(PracticeVersion("original",null,model))
        val commands=mutableListOf<JSONObject>()
        override fun prepare(id:String,board:String,at:Long,hypothesis:JSONObject) { commands+=hypothesis }
        override fun event(id:String,at:Long,state:String) {}
        override fun finish(id:String,at:Long,result:EvidenceResult)=result
        override fun checkpoint(board:String,elapsed:Long,state:String,reason:String) {}
    }
    private val dataset=object:PoolAutoDataset {
        override fun memory():PoolExperiment=error("ordinary history")
        override fun begin(trial:LabTrial,pixels:Pixels)=error("ordinary play")
        override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment)=error("ordinary play")
    }

    private inner class Scene(val manual:Boolean,val power:Int) {
        var at=1000L
        val log=Journal(base)
        val learning=LearningSession(StudyRun(studyId(),studyId(),StudyRole.TRAIN,base,null,0,
            drill=StudyDrill.SOLO,cap=100,lockedPower=power,manualSolo=manual),log) { at }
        val practice=PowerPractice(power,100,solo=true,exact=true)
        val settings=LabSettings(cap=100,learning=true,untimed=true,fixed=true,lockedPower=power)
        val engine=PoolAutoPlay(settings,dataset,practice,learning)
        fun step(d:Detection=frame(),dt:Long=100L):LabAction? {
            at+=dt
            engine.sample(at,d,listOf(5))
            practice.frame(d,gauge,true,false,at,at,screen.w,screen.h,screen.sw,screen.sh,
                PowerHistory(),null,null) { error("unexpected power") }
            return engine.frame(pixels,screen,at,d,true,true,false,base,PullHistory(),expert)
        }
    }

    @Test fun onlyOneFreshPressCanLockARealManualPrediction() {
        with(Scene(true,37)) {
            assertFalse(engine.pressW(at))
            repeat(20) { assertNull(step()) }
            assertTrue(log.commands.isEmpty())
            assertTrue(engine.manualReady(at))
            assertFalse(engine.pressW(at+201))
            assertTrue(engine.pressW(at))
            assertFalse(engine.pressW(at))
            // A different cue position or heading consumes the tap.
            assertNull(step(frame(.64,12.0)))
            repeat(10) { assertNull(step(frame(.64,12.0))) }
            assertTrue(log.commands.isEmpty())
            assertTrue(engine.pressW(at))
            assertNull(step(frame(.64,12.0),400))
            repeat(8) { assertNull(step()) }
            assertTrue(log.commands.isEmpty())
            assertTrue(engine.pressW(at))
            val shoot=step() as LabAction.Shoot
            assertEquals(37,shoot.plan.target)
            val locked=log.commands.single()
            assertEquals("SHOT",locked.getString("kind"))
            assertEquals(37,locked.getInt("locked_pct"))
            assertTrue(locked.getBoolean("manual_solo"))
            assertTrue(locked.has("cue_stop") && locked.has("prediction") && locked.has("release_prior_h_s"))
            assertTrue(engine.claim(shoot,at))
            assertFalse(engine.claim(shoot,at))
            assertFalse(engine.pressW(at))
            learning.dispatched(true,at)
            engine.delivered(true,at+50)
            var d=frame()
            repeat(6) {
                at+=100
                d=frame(.6+it*.1)
                engine.sample(at,d,listOf(5),true,false)
            }
            engine.sample(at+100,d,listOf(5),false,true)
            val record=JSONObject().put("source","observation").put("observations",PoolData.detection(frame(),1024,576))
                .put("actual_results",PoolData.detection(d,1024,576))
                .put("power_action",JSONObject().put("target_pct",37).put("measured_pct",37.2)
                    .put("samples",3).put("status","MEASURED"))
                .put("stroke",JSONObject().put("cue_continuous",true).put("speed",.74))
            assertFalse(engine.complete(record))
            assertEquals("PATH",record.getJSONObject("solo_result").getString("basis"))
            assertEquals(1,learning.usable)
            repeat(20) { assertNull(step(frame(1.1))) }
            assertTrue(engine.manualReady(at))
            assertEquals(1,log.commands.size)
            assertEquals(37,learning.nextLayout(false,0).soloPower)
            assertTrue(engine.pressW(at))
            engine.stop("stop",LabStop.USER)
            assertNull(step(frame(1.1)))
            assertEquals(1,log.commands.size)
        }
    }

    @Test fun automationHonorsExactPowerFromFirstShotAndDoesNotChangeOnReview() {
        for (p in listOf(10,17,37,60,100)) with(Scene(false,p)) {
            repeat(4) {
                assertFalse(engine.manualReady(at))
                assertFalse(engine.pressW(at))
                assertEquals(p,learning.nextLayout(false,it).soloPower)
            }
            val shot=(1..15).firstNotNullOfOrNull { step() } as LabAction.Shoot
            val actual=(shot.plan.endY-shot.plan.y)*100/shot.plan.spanPx
            assertTrue(actual in 10.0..100.0)
            assertEquals(p.toDouble(),actual,.32)
            assertEquals(p,shot.plan.target)
            assertTrue(settings.allowsPower(p))
            assertFalse(settings.allowsPower(if(p==10) 11 else 10))
            assertFalse(log.commands.single().getBoolean("manual_solo"))
        }
    }

    @Test fun lockedPracticeOptimizerOnlyProposesTheRequestedLevel() {
        val goal=StudyLayout.choose(StudyDrill.DIRECT,0,false,null)
        val d=frame().copy(balls=listOf(Reading(0,goal.cue,.0295,.98),
            Reading(null,goal.target,.0295,.45,tint=2)))
        val settings=LabSettings(cap=100,fixed=true,lockedPower=59,untimed=true,learning=true)
        val solver=PoolShotOptimizer(d,settings,base,PullHistory(),expert,PoolExperiment(),layout=goal)
        repeat(20) { if (!solver.done) solver.step() }
        assertEquals(59,requireNotNull(solver.winner).percent)
    }

    @Test fun stopFitUsesOnlySignedDistanceAndRechecksShadowOnFreshShots() {
        val state=PracticeLoop(PracticeVersion("original",null,base))
        val group=studyId()
        val before=JSONObject().put("partition","FIT").put("shooter","original").put("release_prior_h_s",.84)
            .put("layout",SoloPractice.choose(60,false,5,0,null).json())
        val data=JSONObject().put("reason","OK").put("error_h",.05).put("solo_valid",true)
            .put("topics",JSONObject().put("cue_motion","OK"))
            .put("signals",JSONObject().put("LAUNCH",JSONArray(listOf(.3,.35)))
                .put("RESIDUAL",JSONArray(listOf(.3,.05))))
        repeat(12) {
            assertNull(state.candidate)
            state.advance(before,data.put("fingerprint",studyId().studyHash()),group,true)
        }
        val trial=state.candidate!!
        assertEquals(base.k.speed,trial.model.k.speed,.00001)
        assertTrue(trial.model.practice!!.residual>0)
        assertEquals(PracticePart.SHADOW,state.part(true))
        assertEquals(0,state.generation)
        val shadow=before.put("partition","SHADOW").put("trial",trial.id)
        val stopOnly=data.put("solo_endpoint",true).put("solo_valid",false).put("candidate_error_h",.0)
            .put("topics",JSONObject().put("cue_motion","GAP"))
        state.advance(shadow,stopOnly,group,true)
        assertEquals(0,state.shadow.optInt("pairs"))
        assertEquals(0,state.fresh)
        assertNull(state.approved())
    }
}
