package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

class SoloFeedbackTest {
    private val base=PoolCourse.baseline
    private val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
        V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
    private val table=Bounds(122,136,902,526)
    private val meter=Bounds(39,195,43,474)
    private val idle=GaugeSample(meter,meter.t,true,null)
    private fun frame(x:Double)=Detection(table,holes,listOf(Reading(0,V(x,.5),.0295,.98)),
        Indicators(.0,.0,V(1.97,.5),spin=V.ZERO,meter=meter,pull=.0),positionsOnly=true)
    private fun trace(x:Double,pct:Int,model:Model=base)=SoloPractice.predict(
        Ball(0,V(x,.5),.0295),holes,Shot(.0,pct*.01),model,base.k.speed,PoolExpertModel())

    @Test fun releaseCurveIsMonotoneAndPredictsBothFreeRollAndReturnWithoutHistory() {
        val speeds=(10..100).map { SoloPractice.release(it*.01,base,base.k.speed) }
        assertTrue(speeds.zipWithNext().all { (a,b) -> b>a })
        val trial=base.copy(practice=PracticeTune(residual=.015))
        for (pct in listOf(10,25,40,50,75,100)) {
            assertEquals(1.015,SoloPractice.release(pct*.01,trial,base.k.speed)/speeds[pct-10],1e-8)
        }
        val free=trace(.54,10)
        assertTrue(free.stopped && free.events.isEmpty())
        assertEquals(.77,free.end.single().p.x,.015)
        val bank=trace(1.23,50)
        assertTrue(bank.stopped && bank.potted.isEmpty())
        assertEquals(1,bank.events.single().other)
        assertEquals(.47,bank.end.single().p.x,.11)
        assertTrue(trace(1.23,50,trial).end.single().p.x<bank.end.single().p.x)
    }

    @Test fun residualFollowsTheLastLegAndIgnoresSidewaysMisses() {
        val forecast=trace(1.23,50)
        val end=forecast.end.single().p
        val locked=JSONObject().put("baseline_stop",end.xy()).put("prediction",forecast.json())
            .put("solo_reference",base.k.speed)
        val data=JSONObject().put("measured_pct",51.0).put("power_delta_pp",1.0).put("angle_delta_deg",.0)
        fun residual(delta:V)=StudySignals.residual(data.put("actual_stop",(end+delta).xy()),locked,.0)
        assertEquals(.08,residual(V(-.08,.0))!!.getDouble(1),1e-5)
        assertEquals(-.08,residual(V(.08,.0))!!.getDouble(1),1e-5)
        assertNull(residual(V(.0,.2)))
        assertEquals(-.08,StudySignals.residual(data.put("actual_stop",(end+V(-.08,.0)).xy()),
            JSONObject().put("baseline_stop",end.xy()),.0)!!.getDouble(1),1e-5)
    }

    @Test fun verifiedShortLossAtRestCanOnlyInformFitAndCannotInventMotion() {
        val start=frame(.5)
        val end=frame(.73)
        val layout=SoloPractice.choose(60,true,0,0,null)
        val forecast=trace(.5,10)
        val before=JSONObject().put("layout",layout.json()).put("kind","SHOT").put("goal_deg",0)
            .put("target_pct",10).put("partition","FIT").put("shooter","original")
            .put("observations",PoolData.detection(start,1024,576)).put("solo_reference",base.k.speed)
            .put("release_prior_h_s",.2756).put("prediction",forecast.json()).put("baseline_stop",V(.72,.5).xy())
            .put("cue_stop",V(.72,.5).xy())
        val empty=end.copy(balls=emptyList())
        fun score(hole:Detection?=empty,last:Detection=end,part:String="FIT",settled:Boolean=true,
                  controls:Boolean=true,span:Int=2):EvidenceResult {
            val t=StudyTrack(100,start,listOf(2),null)
            var at=100L
            fun sample(d:Detection?,key:Int=2) {
                at+=125
                t.sample(at,d,List(d?.balls?.size ?: 0) { key+it },true)
            }
            listOf(.53,.62,.69,.724,.73).forEach { sample(frame(it)) }
            repeat(span) { sample(hole) }
            sample(last,3)
            sample(last,3)
            val shot=JSONObject().put("source","observation").put("stop_basis","LEFT_CONTROL")
                .put("observations",PoolData.detection(start,1024,576))
                .put("actual_results",PoolData.detection(last,1024,576)).put("potted",JSONArray())
                .put("stroke",JSONObject().put("speed",.31).put("drag",.1))
                .put("power_action",JSONObject().put("target_pct",10).put("measured_pct",10.5)
                    .put("samples",if (controls) 3 else 1).put("status","MEASURED"))
            return t.judge(before.put("partition",part),shot,true,settled)
        }
        val entry=score()
        val d=entry.data
        assertTrue(entry.usable && d.getBoolean("solo_endpoint"))
        assertFalse(d.getBoolean("solo_valid"))
        assertEquals("GAP",d.getJSONObject("topics").getString("cue_motion"))
        assertTrue(d.isNull("scratch") && d.isNull("foul") && d.isNull("success"))
        assertEquals(setOf("RESIDUAL"),d.getJSONObject("signals").keys().asSequence().toSet())
        assertFalse(d.has("speed_h_s"))
        val loop=PracticeLoop(PracticeVersion("original",null,base))
        loop.advance(before,d,studyId(),true)
        assertEquals(1,loop.fresh)
        assertFalse(score(part="SHADOW").usable)
        assertFalse(score(part="PAIR").usable)
        assertFalse(score(settled=false).usable)
        assertFalse(score(controls=false).usable)
        assertFalse(score(hole=null).usable)
        assertFalse(score(last=frame(1.0)).usable)
        assertFalse(score(span=5).usable)
        assertFalse(score(hole=end.copy(balls=end.balls+Reading(null,V(.35,.25),.03,.9))).usable)
        assertFalse(score(hole=end.copy(ui=end.ui.copy(placing=true))).usable)
        assertFalse(score(hole=end.copy(balls=listOf(end.balls.single().copy(number=null,tint=4)))).usable)
    }

    @Test fun freshControlsMustSettleAndNeverFillMissingMotionSamples() {
        fun run(gap:Boolean):JSONObject {
            val t=PoolTracker("test",base,positionsOnly=true,leftControlRestOnly=true,soloTraining=true)
            var stamp=1000L
            fun feed(d:Detection,g:GaugeSample?=null):JSONObject? {
                stamp+=110
                return t.observe(d,stamp,stamp,1024,576,g)
            }
            repeat(5) { assertNull(feed(frame(.5),idle)) }
            t.automaticStrokeExpected=true
            val draw=frame(.5).copy(ui=frame(.5).ui.copy(meter=meter.copy(t=meter.t+30),pull=.11))
            repeat(3) { assertNull(feed(draw)) }
            for (x in listOf(.55,.60,.65,.69,.71,.73)) assertNull(feed(frame(x).copy(ui=Indicators())))
            assertTrue(t.moving)
            if (gap) repeat(3) { assertNull(feed(frame(.73).copy(balls=emptyList(),ui=Indicators()))) }
            assertNull(feed(frame(.73),idle))
            assertNull(feed(frame(.75),idle))
            val shot=requireNotNull(feed(frame(.75),idle))
            assertTrue(t.settledResult && !t.moving)
            assertEquals("LEFT_CONTROL",shot.getString("stop_basis"))
            return shot
        }
        assertTrue(run(false).getJSONObject("stroke").getBoolean("cue_continuous"))
        val sparse=run(true)
        assertEquals("uncertain",sparse.getString("failed_cases"))
        assertFalse(sparse.getJSONObject("stroke").has("cue_continuous"))
    }

    @Test fun ringRequiresWarmFaceShadowAndCloth() {
        val b=Bounds(0,0,800,400)
        fun valid(face:Int,shadow:Int=0x262935,outer:Int=0x338eb0):Boolean {
            val rgb=IntArray(b.w*b.h) { i ->
                val dx=i%b.w-400
                val dy=i/b.w-200
                val r=hypot(dx.toDouble(),dy.toDouble())
                when {
                    dx>0 && dy in -1..1 -> 0xffffff
                    r<=11 -> face
                    r<14 -> shadow
                    r in 16.0..19.0 -> 0xffffff
                    else -> outer
                }
            }
            return PoolVision.soloFace(Pixels(b.w,b.h,rgb),b,400,200)
        }
        assertTrue(valid(0xf9eccb))
        for (c in listOf(0xffffff,0x338eb0,0x9c1133,0x121212)) assertFalse(valid(c))
        assertFalse(valid(0xf9eccb,0xffffff))
        assertFalse(valid(0xf9eccb,outer=0x151515))
    }

    @Test fun soloBudgetsForSlowFramesAndReviewDoesNotCrowdThePowerSweep() {
        fun plan(solo:Boolean):PowerPlan {
            val gate=PowerGate(45,60,solo)
            return listOf(1000L,1130L,1286L,1421L).map { time ->
                gate.check(frame(.5),idle,time,time,1024,576,1280,720,PowerHistory())
            }.last()!!
        }
        assertEquals(600L,plan(true).holdMs)
        assertEquals(450L,plan(false).holdMs)
        val reviews=SoloPractice.Reviews()
        val history=StudyPlan.build(emptyList())
        reviews.record(55,null)
        assertEquals(55,SoloPractice.choose(60,false,4,0,history,reviews).soloPower)
        for (cap in 20..100) {
            val series=(0..30).map { SoloPractice.choose(cap,it==0,it,0,history,reviews).soloPower!! }
            assertEquals(10,series.first())
            assertTrue(series.all { it in 10..cap })
            assertTrue(series.zipWithNext().all { (a,b) -> a!=b })
            assertTrue(series.containsAll((10..cap step 5).toList()+cap))
        }
    }
}
