package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolAutoPlayTest {
    private val rest=Bounds(39,195,43,474)
    private val gauge=GaugeSample(rest,195,true,null)
    private val screen=LabScreen(1024,576,1024,576)
    private val pixels=Pixels(1024,576,IntArray(1024*576))
    private val frame=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,
        listOf(Reading(0,V(1.0,.84),.03,.97),Reading(1,V(1.0,.25),.03,.95)),
        Indicators(270.0,270.0,V(1.0,.31),spin=V.ZERO,meter=rest,pull=0.0))
    private val routes=PoolShotPlanner.routes(frame.known,frame.pockets,LabGroup.OPEN)
    private val route=routes.first { !it.bank && it.pocket==1 }
    private val settings=LabSettings(limit=2)
    private val practice=PowerPractice(50,settings.cap)
    private val memory=PoolExperiment()
    private val saved=mutableListOf<LabTrial>()
    private val results=mutableListOf<LabResult>()
    private val lab=PoolAutoPlay(settings,object:PoolAutoDataset {
        override fun memory()=this@PoolAutoPlayTest.memory
        override fun begin(trial:LabTrial,pixels:Pixels) { saved+=trial }
        override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment) { results+=result }
    },practice)
    private var time=1000L
    private fun step(d:Detection?=frame):LabAction? {
        time+=80
        practice.frame(d,gauge,true,false,time,time,1024,576,1024,576,PowerHistory(),null,null) { error("stale") }
        return lab.frame(pixels,screen,time,d,true,true,false,PoolCourse.baseline,PullHistory(),PoolExpertModel())
    }
    private fun shoot():LabAction.Shoot {
        repeat(60) {
            val action=step()
            if (action!=null) return action as LabAction.Shoot
        }
        error(lab.label)
    }
    private fun result(t:LabTrial):JSONObject {
        val after=frame.copy(balls=listOf(frame.balls.first().copy(center=V(1.0,.35))))
        return JSONObject().put("source","observation").put("failed_cases","none")
            .put("observations",PoolData.detection(frame,1024,576))
            .put("power_action",JSONObject().put("target_pct",t.choice.percent)
                .put("status","MEASURED").put("measured_pct",t.choice.percent))
            .put("potted",JSONArray().put(1)).put("actual_results",PoolData.detection(after,1024,576))
    }

    @Test fun groupsBlockersAndEarlyEight() {
        assertEquals(270.0,route.angle,1e-6)
        assertTrue(PoolShotPlanner.routes(frame.known,frame.pockets,LabGroup.STRIPE).isEmpty())
        val blocked=frame.known+Ball(8,V(1.0,.58))
        assertTrue(PoolShotPlanner.routes(blocked,frame.pockets,LabGroup.OPEN).none { it.pocket==1 && !it.bank })
        assertEquals(listOf(1),PoolShotPlanner.targets(blocked,LabGroup.OPEN).map { it.id })
        assertTrue(PoolShotPlanner.routes(frame.known,frame.pockets.drop(1),LabGroup.OPEN).isEmpty())
    }

    @Test fun calibrationRequiresRepeatedMonotoneEvidenceAndNoExtrapolation() {
        val curve=memory.curve
        fun accept(p:Double,v:Double)=curve.accept(p,p*.01*GaugeSample.ACTIVE_FRACTION,v)
        repeat(2) { accept(25.0,.5) }
        assertNull(curve.at(25.0))
        accept(25.0,.5)
        repeat(3) { accept(60.0,1.5) }
        assertEquals(42.5,curve.at(1.0,true)!!.percent,.001)
        assertEquals(1.0,curve.at(42.5)!!.speed,.001)
        assertNull(curve.at(70.0))
        repeat(3) { accept(80.0,1.2) }
        assertNull(curve.at(1.0,true))
    }

    @Test fun hybridUsesOneTrialInFiveAndRejectedControlsCannotTrain() {
        repeat(10) {
            assertEquals(it%5==4,memory.explore(settings))
            memory.record(settings,"a",LabResult("CONTROL",endpoint=.3))
        }
        assertEquals(1.0,memory.uncertainty("a"),.0)
        assertNull(memory.mean("endpoint"))
        memory.record(settings,"a",LabResult("OK",endpoint=.015))
        assertTrue(memory.uncertainty("a")<memory.uncertainty("b"))
        assertTrue(memory.explore(settings.copy(mode=LabMode.LAB)))
        assertFalse(memory.explore(settings.copy(mode=LabMode.PLAY)))
    }

    @Test fun aimNeedsRepeatedOpticalLockAndWrapsAtZero() {
        assertEquals(.1,PoolAutoAim.error(.05,359.95),1e-6)
        val aim=PoolAutoAim()
        val wrong=frame.copy(ui=frame.ui.copy(aimAngle=255.0))
        assertEquals(AimStep.Wait,aim.read(wrong,route))
        assertTrue(aim.read(wrong,route) is AimStep.Turn)
        repeat(3) { assertEquals(AimStep.Wait,aim.read(frame,route)) }
        assertEquals(AimStep.Locked,aim.read(frame,route))
        assertFalse(PoolAutoAim.resolved(.08,390))
        assertNull(PoolAutoStroke.selector(pixels,V.ZERO))
    }

    @Test fun staleOrStoppedOrLostFramesCannotDispatch() {
        val a=shoot()
        assertFalse(lab.claim(a,time+201))
        lab.stop("stop")
        assertFalse(lab.claim(a,time))
        lab.interrupt()
        lab.interrupt()
        assertEquals("INTERRUPTED",results.single().reason)
        assertEquals(0,memory.trials)
    }

    @Test fun unreadableDuringRotationDisarmsPermanently() {
        val wrong=frame.copy(ui=frame.ui.copy(aimAngle=255.0))
        val action=generateSequence { step(wrong) ?: Unit }.take(50).filterIsInstance<LabAction.Rotate>().first()
        assertTrue(lab.claim(action,time))
        step(null)
        lab.delivered(true,time)
        assertFalse(lab.running)
        assertNull(step())
        assertTrue(saved.isEmpty())
    }

    @Test fun frozenTrialSeparatesErrorsAndExportsSummaryWithoutPhotos() {
        val a=shoot()
        val t=saved.single()
        assertTrue(a.plan.endY-a.plan.y<=a.plan.spanPx*.75)
        assertTrue(lab.claim(a,time))
        assertFalse(lab.claim(a,time))
        lab.delivered(true,time)
        val bad=result(t)
        bad.getJSONObject("observations").put("aim_deg",271.0)
        assertEquals("CONTROL",t.evaluate(bad).reason)
        assertEquals("VISION",t.evaluate(result(t).put("failed_cases","uncertain")).reason)
        val shot=result(t)
        assertTrue(lab.complete(shot))
        assertFalse(lab.complete(shot))
        val clip=PoolClipTrace()
        clip.shot(shot,1000)
        val exported=clip.finish(JSONObject()).getJSONArray("shot_records").getJSONObject(0).getJSONObject("lab")
        assertEquals(t.id,exported.getString("id"))
        assertEquals("OK",exported.getJSONObject("evaluation").getString("status"))
        assertFalse(exported.has("samples"))
        assertFalse(exported.has("photo"))
        assertTrue(lab.running)
        val b=shoot()
        assertTrue(lab.claim(b,time))
        lab.delivered(true,time)
        assertTrue(lab.complete(result(saved.last())))
        assertEquals(2,memory.trials)
        assertFalse(lab.running)
    }
}
