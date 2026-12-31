package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SoloPracticeTest {
    private val base=PoolCourse.baseline
    private val meter=Bounds(39,195,43,474)
    private val gauge=GaugeSample(meter,meter.t,true,null)
    private val plan=StudyPlan.build(emptyList())
    private fun frame(layout:StudyLayout):Detection {
        val angle=((layout.target-layout.cue).degrees()+360)%360
        return Detection(Bounds(122,136,902,526),PoolPhysics.pockets,
            listOf(Reading(0,layout.cue,.0295,.98)),Indicators(angle,angle,layout.target,
                spin=V.ZERO,meter=meter,pull=.0),positionsOnly=true)
    }
    private fun choice(layout:StudyLayout,cap:Int):LabChoice? {
        val d=frame(layout)
        val solver=PoolShotOptimizer(d,LabSettings(cap=cap,learning=true,untimed=true),base,
            PullHistory(),PoolExpertModel(),PoolExperiment(JSONObject().put("curriculum",plan)),layout=layout)
        repeat(12) { if (!solver.done) solver.step() }
        assertTrue(solver.done)
        return solver.winner
    }

    @Test fun startsAtTenEvenAfterEarlierTrainingAndCoversLevelsWithSafeFallback() {
        for (cap in listOf(20,60,100)) {
            val powers=mutableSetOf<Int>()
            for (i in 0..30) {
                val layout=SoloPractice.choose(cap,i==0,i,0,plan)
                val c=choice(layout,cap) ?: requireNotNull(choice(SoloPractice.choose(cap,i==0,i,2,plan),cap))
                powers+=c.percent
                assertEquals(layout.soloPower,c.percent)
                assertTrue(c.percent in 10..cap)
                assertEquals(0,c.route.ball)
                assertEquals(2,c.route.kick)
                assertEquals(V.ZERO,c.spin)
                if (i==0) assertEquals(10,c.percent)
            }
            assertEquals((10..cap step 5).toSet(),powers)
            assertEquals(10,SoloPractice.choose(cap,true,49,1,plan).soloPower)
        }
        // Weak FIT bands get a review slot. A skip only changes geometry.
        for (i in 0..3) plan.put("ชิ่ง/$i",JSONObject().put("groups",2).put("error",if (i==2) .3 else .01))
        assertTrue(SoloPractice.choose(60,false,4,0,plan).soloPower!! in 40..59)
        val goal=SoloPractice.choose(60,true,0,0,plan)
        val extra=frame(goal).copy(balls=frame(goal).balls+Reading(null,V(1.5,.2),.03,.4))
        assertFalse(goal.matches(extra))
        assertEquals(goal,StudyLayout.read(goal.json()))
    }

    @Test fun tenPercentNeverRoundsBelowThePhysicalMinimum() {
        val d=frame(SoloPractice.choose(60,true,0,0,plan))
        for (scale in listOf(1.0,1.25,1.5)) {
            val gate=PowerGate(10,60)
            val p=(1L..4).map {
                gate.check(d,gauge,it*80,it*80,1024,576,(1024*scale).toInt(),(576*scale).toInt(),PowerHistory())
            }.last()!!
            assertTrue((p.endY-p.y)/p.spanPx>=.10)
            assertTrue((p.endY-p.y)/p.spanPx<.105)
        }
        assertFalse(LabSettings(untimed=true,learning=true).allowsPower(9))
    }

    @Test fun softRollCanScoreWithoutInventingAReboundAndBadControlsDoNotTeach() {
        val layout=SoloPractice.choose(60,true,0,0,plan)
        val start=frame(layout)
        val before=JSONObject().put("kind","SHOT").put("layout",layout.json()).put("goal_deg",270)
            .put("target_pct",10).put("cue_stop",V(.54,.45).xy()).put("observations",PoolData.detection(start,1024,576))
        val track=StudyTrack(10,start,listOf(5),null)
        var d=start
        for (i in 1..6) {
            d=start.copy(balls=listOf(start.balls.single().copy(center=layout.cue+V(.0,-.03*i))))
            track.sample(10+i*100L,d,listOf(5),true)
        }
        fun score(pct:Double)=track.judge(before,JSONObject().put("source","observation")
            .put("observations",PoolData.detection(start,1024,576))
            .put("actual_results",PoolData.detection(d,1024,576))
            .put("power_action",JSONObject().put("status","MEASURED").put("samples",3)
                .put("target_pct",10).put("measured_pct",pct))
            .put("stroke",JSONObject().put("cue_continuous",true).put("speed",.27)),true,true).data
        val data=score(10.1)
        assertTrue(data.getBoolean("solo_valid") && data.getBoolean("success"))
        assertEquals("NO_EVENT",data.getJSONObject("topics").getString("rail"))
        assertTrue(data.getJSONObject("signals").has("LAUNCH"))
        assertFalse(data.getJSONObject("signals").has("REBOUND"))
        assertFalse(score(9.8).has("signals"))
        assertEquals("SOLO_POWER",score(9.8).getString("reason"))
        assertFalse(EvidenceResult("INSUFFICIENT",score(9.8)).usable)
        assertFalse(score(21.0).getBoolean("solo_valid"))
        val row=SoloExport.row("x","REVIEWED",before,data)
        assertEquals(10.1,row.getJSONObject("after").getDouble("measured_pct"),.0001)
        assertEquals(6,row.getJSONObject("after").getJSONArray("samples").length())
    }

    @Test fun tiesExpireAndLivePairsReusePowerAndPromoteWithoutResettingTheWinner() {
        val state=PracticeLoop(PracticeVersion("original",null,base))
        val run=StudyRun(studyId(),studyId(),StudyRole.TRAIN,base,null,0,drill=StudyDrill.SOLO)
        val clip=PracticeClip(studyId(),run,0,state)
        var pending:StudyLayout?=null
        fun advance(win:Boolean) {
            val goal=pending ?: SoloPractice.choose(60,state.shots==0,state.lessons,0,plan)
            val d=frame(goal)
            val shooter=state.shooter(true)
            val before=JSONObject().put("shot_id",studyId()).put("capture_ms",state.shots*1000)
                .put("partition",state.part(true).name).put("layout",goal.json())
                .put("shooter",shooter.id).put("trial",state.candidate?.id).put("target_pct",goal.level)
                .put("placement",PracticeLoop.placement(d,60)).put("goal_deg",d.ui.aimAngle)
                .put("spin_target",V.ZERO.vector()).put("unsafe",false).put("cue_stop",V(.5,.45).xy())
            val data=JSONObject().put("reason","OK").put("solo_valid",true)
                .put("topics",JSONObject().put("cue_motion","OK")).put("fingerprint",studyId().studyHash())
                .put("error_h",if (pending==null) .1 else .02).put("candidate_error_h",if(win) .02 else .1)
                .put("scratch",false).put("foul",false).put("success",true)
                .put("signals",JSONObject().put("LAUNCH",JSONArray(listOf(.5,1.35))))
            state.advance(before,data,run.group,true)
            pending=state.first?.let { StudyLayout.read(it.getJSONObject("layout")) }
            clip.shot(before,EvidenceResult("REVIEWED",data),state)
        }
        repeat(12) { advance(false) }
        val stale=requireNotNull(state.candidate)
        while (state.shots<155 && state.rejected==0) advance(false)
        assertEquals(1,state.rejected)
        assertNotEquals(stale.id,state.candidate?.id)
        assertEquals("original",state.winner.id)
        while (state.shots<215 && pending==null) advance(true)
        assertNotNull(pending)
        assertNull(state.approved())
        val report=clip.finish(state,10000,plan)
        val copy=PracticeClip.verify(report.getString("session_id"),report)
        assertEquals(pending,StudyLayout.read(copy.first!!.getJSONObject("layout")))
        assertEquals("SOLO",state.first!!.getJSONObject("layout").getString("drill"))
        System.getenv("WP_SOLO_REPORT")?.let { java.io.File(it).writeText(report.toString()) }
        val promoted=requireNotNull(state.candidate)
        while (state.shots<270 && state.generation==0) advance(true)
        assertEquals(promoted,state.shooter(true))
        assertEquals(promoted,state.approved())
        assertEquals(promoted.id,state.candidate?.parent)
        assertEquals(promoted,PracticeLoop.read(JSONObject(state.json().toString())).approved())
    }

    @Test fun selectionRequiresIvoryShadowAndClothOutsideTheRing() {
        val b=Bounds(0,0,800,400)
        fun votes(face:Int,edge:Int=0x252733,outer:Int=0x318eb0):Int {
            val rgb=IntArray(b.w*b.h) { i ->
                val r=kotlin.math.hypot(i%b.w-400.0,i/b.w-200.0)
                when {
                    r<=11 -> face
                    r<14 -> edge
                    r in 16.0..19.0 -> 0xffffff
                    else -> outer
                }
            }
            return PoolVision.selectionRim(Pixels(b.w,b.h,rgb),b,400,200)
        }
        assertTrue(votes(0xf9eccb)>=12)
        assertEquals(0,votes(0x318eb0))
        assertEquals(0,votes(0xffffff))
        assertEquals(0,votes(0xd93b36))
        assertEquals(0,votes(0xf9eccb,0xffffff))
        assertEquals(0,votes(0xf9eccb,outer=0x151515))
    }

    @Test fun highSpeedCentreBanksReachTheObservedReturnRailFromEitherSide() {
        val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
            V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
        val k=Coefficients(2.24,.64,.82,.95,.12)
        fun verify(start:V,angle:Double,power:Double,speed:Double,expected:V,rails:List<Int>) {
            for (mirror in listOf(false,true)) {
                fun point(p:V)=if (mirror) V(2-p.x,p.y) else p
                val cue=listOf(Ball(0,point(start),.0295))
                val shot=Shot(if (mirror) 180-angle else angle,power)
                val trace=PoolPhysics.play(cue,shot,k,holes=holes,previewSpeed=speed)
                assertTrue(trace.stopped && trace.potted.isEmpty())
                assertEquals(rails.map { if (mirror && it<2) it xor 1 else it },trace.events.map { it.other })
                assertTrue(trace.events.all { it.outgoing.length()<=it.incoming.length()+1e-8 })
                assertTrue((trace.end.single().p-point(expected)).length()<.09)
                assertEquals(trace,PoolPhysics.play(cue,shot,k,holes=holes,launch=MeasuredLaunch(speed,7)))
            }
        }
        verify(V(.99872,.49871),189.89779,.73764,2.83061,V(1.34532,.3419),listOf(0,2,1))
        verify(V(1.5353,.40874),189.93628,1.0,4.71384,V(1.91528,.40874),listOf(0,2,1,0,3,1))
        verify(V(1.61746,.31362),186.65621,1.0,4.82575,V(1.905,.79177),listOf(0,2,1,0,3,1))
    }

    @Test fun realPlannerCanDispatchTheFirstFreeRollAndMoveOnToFifteen() {
        var at=1000L
        lateinit var locked:JSONObject
        val journal=object:StudyJournal {
            override val loop=PracticeLoop(PracticeVersion("original",null,base))
            override fun prepare(id:String,board:String,at:Long,hypothesis:JSONObject) { locked=hypothesis }
            override fun event(id:String,at:Long,state:String) {}
            override fun finish(id:String,at:Long,result:EvidenceResult):EvidenceResult {
                assertTrue(result.data.getBoolean("solo_valid"))
                loop.advance(locked,result.data,studyId(),true)
                return result
            }
            override fun checkpoint(board:String,elapsed:Long,state:String,reason:String) {}
        }
        val session=LearningSession(StudyRun(studyId(),studyId(),StudyRole.TRAIN,base,null,0,
            drill=StudyDrill.SOLO),journal) { at }.apply { curriculum=plan }
        val power=PowerPractice(60,60)
        val engine=PoolAutoPlay(LabSettings(cap=60,learning=true,untimed=true),object:PoolAutoDataset {
            override fun memory():PoolExperiment=error("unexpected history")
            override fun begin(trial:LabTrial,pixels:Pixels)=error("ordinary play")
            override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment)=error("ordinary play")
        },power,session)
        // Reproduce the uploaded clip: white at the table centre, playing
        // horizontally. It is not at the curriculum's nominal target.
        val layout=session.nextLayout(false,0).copy(cue=V(1.0,.5),target=V(1.8,.5))
        val d=frame(layout)
        val pixels=Pixels(1024,576,IntArray(1024*576))
        val screen=LabScreen(1024,576,1024,576)
        // Cold first analysis took 253 ms in the short clip. Drop it,
        // remain running, then use the next fresh power-gate capture.
        engine.sample(at-253,d,listOf(1))
        assertNull(engine.frame(pixels,screen,at-253,d,true,true,false,base,
            PullHistory(),PoolExpertModel()))
        assertTrue(engine.running)
        repeat(80) {
            at+=100
            engine.sample(at,d,listOf(1))
            power.frame(d,gauge,true,false,at,at,1024,576,1024,576,PowerHistory(),null,null) { error("power") }
            val action=engine.frame(pixels,LabScreen(1024,576,1024,576),at,d,true,true,false,base,
                PullHistory(),PoolExpertModel())
            assertTrue(engine.label,engine.running)
            if (action==null) return@repeat
            assertTrue(action is LabAction.Shoot && engine.claim(action,at))
            assertEquals(10,locked.getInt("target_pct"))
            assertEquals(0.0,locked.getDouble("goal_deg"),.01)
            assertEquals(1.0,locked.getJSONObject("layout").getJSONArray("cue").getDouble(0),.001)
            assertEquals(0,locked.getJSONObject("prediction").getJSONArray("events").length())
            session.dispatched(true,at)
            engine.delivered(true,at+5)
            var end=d
            repeat(6) { i ->
                at+=100
                end=d.copy(balls=listOf(d.balls.single().copy(center=layout.cue+V(.03*(i+1),.0))))
                engine.sample(at,end,listOf(1),true,false)
            }
            at+=100
            engine.sample(at,end,listOf(1),false,true)
            val result=JSONObject().put("source","observation").put("observations",PoolData.detection(d,1024,576))
                .put("actual_results",PoolData.detection(end,1024,576))
                .put("power_action",JSONObject().put("status","MEASURED").put("samples",3)
                    .put("target_pct",10).put("measured_pct",10.2))
                .put("stroke",JSONObject().put("cue_continuous",true).put("speed",.27))
            assertFalse(engine.complete(result))
            assertTrue(engine.running)
            assertEquals(15,session.nextLayout(false,0).soloPower)
            return
        }
        fail(engine.label)
    }

    @Test fun onlyIsolatedCueMayMeasureOneResolvedRailAtSevenFramesPerSecond() {
        val data=JSONObject().put("cue_key",5).put("measured_pct",25).put("contact_keys",JSONArray())
        val frames=JSONArray()
        for ((i,y) in listOf(.18,.105,.03,.075,.11).withIndex()) {
            val reading=JSONArray(listOf(5,0,.27,y))
            frames.put(JSONArray().put(i*145).put(JSONArray().put(reading)))
        }
        val events=JSONArray().put(JSONArray(listOf(290,Impact.CUSHION.ordinal,0,2)))
        data.put("samples",frames).put("events",events)
        fun signals()=StudySignals.measure(data,JSONObject(),V.ZERO,JSONObject(),270.0)
        assertFalse(signals().has("REBOUND"))
        data.put("solo_valid",true)
        assertEquals(.035/.075,signals().getJSONArray("REBOUND").getDouble(1),.00001)
        events.put(JSONArray(listOf(435,Impact.CUSHION.ordinal,0,0)))
        assertFalse(signals().has("REBOUND"))
    }
}
