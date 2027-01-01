package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolPhysicsProfileTest {
    private val baseline=PoolCourse.baseline
    private val frame=Detection(Bounds(0,0,800,400),PoolPhysics.pockets,
        listOf(Reading(0,V(.23,.46),.0295,.95),Reading(null,V(.73,.46),.0295,.35)),
        Indicators(aimAngle=0.0,spin=V.ZERO))
    private fun lab(model:Model=baseline,saved:JSONObject?=null,app:Int=172)=
        PoolLiveLab(app,baseline,model,PoolExpertModel(),PullHistory(),saved)

    @Test fun schemaAndRangesAreTheSolverContract() {
        val session=lab()
        val entries=PoolParameter.entries
        assertEquals(entries.size,entries.map { it.id }.distinct().size)
        assertEquals(listOf("speed","drag","cushion","restitution","spin"),PoolParameter.coefficients.map { it.id })
        assertEquals(listOf(2.10,.59,.78,.91,.095),baseline.k.values())
        assertEquals(PhysicsOrigin.ORIGINAL,session.original.origin)
        assertEquals(PhysicsOrigin.ACTIVE_OFFICIAL,session.active.origin)
        for (p in entries) {
            assertEquals(p.baseline,session.active.value(p.id),0.0)
            val range=p.range
            if (range==null) {
                assertThrows(IllegalArgumentException::class.java) { session.edit(mapOf(p.id to p.baseline)) }
                continue
            }
            for (x in listOf(range.start,range.endInclusive))
                assertEquals(x,session.edit(mapOf(p.id to x)).value(p.id),0.0)
            val before=session.snapshot().profile
            for (x in listOf(range.start-1e-8,range.endInclusive+1e-8,Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY))
                assertThrows(IllegalArgumentException::class.java) { session.edit(mapOf(p.id to x)) }
            assertSame(before,session.snapshot().profile)
        }
        assertEquals(240.0,session.active.value("roll_gap_ms"),0.0)
        assertEquals(PoolNumber.INT,PoolParameter.ROLL_GAP_MS.type)
    }

    @Test fun eachEditChangesItsOwnPhysicalObservableAndResetRestoresEverySample() {
        val session=lab()
        val cue=Ball(0,V(.48,.44))
        val alone=listOf(cue)
        val rail=Shot(90.0,1.0)
        fun checkEdit(id:String,x:Double,shot:Shot,balls:List<Ball>,observable:(Trace)->Double) {
            val before=PoolPhysics.play(balls,shot,baseline.k)
            val edit=session.edit(mapOf(id to x))
            assertEquals(listOf(id),PoolParameter.entries.filter { edit.value(it.id)!=it.baseline }.map { it.id })
            val frozen=session.snapshot()
            session.reset()
            val changed=PoolPhysics.play(balls,shot,frozen.model)
            assertNotEquals(observable(before),observable(changed),1e-8)
            assertEquals(before,PoolPhysics.play(balls,shot,session.snapshot().model))
        }
        checkEdit("speed",2.24,rail,alone) { it.path.first().v.length() }
        checkEdit("drag",.62,Shot(0.0,.2),alone) { it.end.single().p.x }
        checkEdit("cushion",.85,rail,alone) { it.events.first().outgoing.y }
        checkEdit("restitution",.98,Shot(.0,.7),alone+Ball(8,V(.85,.44))) { it.events.first().outgoing.x }
        checkEdit("spin",.18,rail.copy(spin=V(.7,.2)),alone) { it.path.first { s -> s.ms>=50 }.v.x }
    }

    @Test fun extendedGroupsDriveActualRecessedPhysicsAndRoundTripIndependentlyOfTheChannel() {
        // Same oblique bank as PoolBankTest.fastObliqueBankSlidesBeforeRollingAndClearsTheNearbyDisk.
        val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
        val balls=listOf(Ball(0,V(.285,.761),.0295),Ball(1,V(1.756,.266),.029))
        val shot=Shot(318.18,.46)
        val local=baseline.copy(k=Coefficients(cushion=.82))
        val session=lab(local)
        fun solve(input:PhysicsInput)=PoolPhysics.play(balls,shot,input,holes=holes,launch=MeasuredLaunch(1.31,3))
        val before=solve(local.k)
        val edits=mapOf("release_offset" to .03,"centre_slide_drag" to 1.90,"roll_drag" to .112,
            "impact_normal" to .70,"impact_tangent" to .65)
        assertEquals(edits.keys,PoolParameter.writable.filterNot { it.coefficient }.map { it.id }.toSet())
        for ((id,v) in edits) {
            val edit=session.edit(mapOf(id to v))
            val changed=solve(edit.model)
            assertEquals(local.k,edit.model.k)
            assertNotEquals(id,before,changed)
            when (id) {
                "release_offset" -> assertNotEquals(before.path.first().v,changed.path.first().v)
                "centre_slide_drag" -> assertNotEquals(before.path.first { it.ms>=50 }.v,changed.path.first { it.ms>=50 }.v)
                "roll_drag" -> assertNotEquals(before.end,changed.end)
                "impact_normal" -> assertNotEquals(before.events.first().outgoing.y,changed.events.first().outgoing.y,1e-8)
                "impact_tangent" -> assertNotEquals(before.events.first().outgoing.x,changed.events.first().outgoing.x,1e-8)
            }
            session.reset()
            assertEquals(before,solve(session.snapshot().model))
        }
        val mixed=session.edit(edits+("speed" to 2.2))
        val restarted=lab(local,JSONObject(mixed.saveAgainst(session.active).toString()))
        restarted.resume()
        val input=restarted.snapshot()
        assertEquals(mixed.digest,input.profile.digest)
        assertEquals(mixed.model,input.model)
        assertEquals(solve(mixed.model),solve(input.model))
        assertEquals(input.model,input.optimizer(frame,LabSettings(),PoolExperiment()).model)
        assertThrows(IllegalArgumentException::class.java) { input.model.json() }
        assertEquals(5,local.json().getJSONArray("coefficients").length())
    }

    @Test fun rollingPredictionUsesTheFrozenDragUnlessTheExpertHasAnOutput() {
        fun predict(input:PoolPhysicsSnapshot):Double {
            val roll=input.roll()
            repeat(9) { i ->
                val t=i*.08
                val x=.7+.30*t-.086*t*t*.5
                roll.observe(i*80,frame.copy(balls=listOf(Reading(6,V(x,.5),.025,.95))),listOf(9))
            }
            return roll.result().getJSONObject(0).getDouble("drag")
        }
        val session=lab()
        val frozen=session.snapshot()
        session.edit(mapOf("roll_drag" to .10))
        assertEquals(.086,predict(frozen),0.0)
        assertEquals(.10,predict(session.snapshot()),0.0)
        val weights=doubleArrayOf(.09,.0,.0)
        val expert=PoolExpertModel(mapOf("DRAG:object" to ExpertWeights(weights,12,6,.2,.1)))
        val trained=PoolLiveLab(172,baseline,baseline,expert,PullHistory(),null)
        trained.edit(mapOf("roll_drag" to .10))
        weights[0]=.12
        assertEquals(.09,predict(trained.snapshot()),0.0)
    }

    @Test fun sameVersionLocalModelRemainsExactAcrossSaveRestartAndExit() {
        val model=parseModel(baseline.copy(k=Coefficients(speed=2.123456789)).json())
        val session=lab(model)
        assertEquals(PhysicsOrigin.ACTIVE_LOCAL,session.active.origin)
        val fixture=PoolCourse.generate(9,1,42)
        val original=PoolCourse.measure(fixture,model,false)
        val preview=PoolPreview(model).update(frame,50,null,null,null)!!.board
        val experiment=session.edit(mapOf("drag" to .617899))
        assertEquals(.61790,experiment.value("drag"),0.0)
        assertNotEquals(preview,session.snapshot().preview(frame,50)!!.board)
        val saved=experiment.saveAgainst(session.active)
        assertEquals(setOf("drag"),saved.getJSONObject("edits").keys().asSequence().toSet())
        val reopened=lab(model,JSONObject(saved.toString()))
        assertSame(reopened.active,reopened.snapshot().profile)
        assertFalse(reopened.rejectedSave)
        reopened.resume()
        assertEquals(experiment.digest,reopened.snapshot().profile.digest)
        assertEquals(model.k.speed,reopened.snapshot().model.k.speed,0.0)
        assertEquals(2L,reopened.edit(mapOf("speed" to 2.21)).revision)
        reopened.reset()
        assertEquals(original,PoolCourse.measure(fixture,reopened.snapshot().model,false))
        assertEquals(preview,reopened.snapshot().preview(frame,50)!!.board)
        assertEquals(baseline,reopened.original.model)
    }

    @Test fun invalidBatchAndDamagedOrIncompatibleExperimentsNeverReplaceActive() {
        val session=lab()
        val exp=session.edit(mapOf("speed" to 2.35))
        val active=session.active
        fun saved()=exp.saveAgainst(active)
        assertThrows(IllegalArgumentException::class.java) { session.edit(mapOf("drag" to .7,"unknown" to .3)) }
        assertSame(exp,session.snapshot().profile)
        assertThrows(IllegalArgumentException::class.java) { active.saveAgainst(active) }
        val bad=listOf(
            JSONObject(),saved().put("other",0),saved().put("schema",2),saved().put("revision",1.1),
            saved().put("revision",2),saved().put("origin","ORIGINAL"),saved().put("units","px"),
            saved().put("model","2.0.0"),saved().put("game","wf"),saved().put("dynamics","v0"),
            saved().put("digest",""),saved().put("base",""),
            saved().apply { getJSONObject("edits").put("slide_drag",2.1) },
            saved().apply { getJSONObject("edits").put("unknown",.1) },
            saved().apply { getJSONObject("edits").put("speed","2.35") },
            saved().apply { getJSONObject("edits").put("speed",2.350001) },
            saved().apply { getJSONObject("edits").put("speed",2.36) }
        )
        for (restart in bad.map { lab(saved=it) }+listOf(
            lab(saved=saved(),app=173),lab(baseline.copy(k=Coefficients(drag=.60)),saved()),
            lab(baseline.copy(practice=PracticeTune()),saved()))) {
            assertTrue(restart.rejectedSave)
            assertThrows(IllegalArgumentException::class.java) { restart.resume() }
            assertSame(restart.active,restart.snapshot().profile)
        }
    }

    @Test fun measuredInputsStaySeparateFromAnAtomicExperiment() {
        val pulls=PullHistory()
        repeat(3) { pulls.accept(JSONObject().put("pull",.5).put("speed",1.23).put("travel",.9)) }
        val expert=PoolExpertModel(mapOf("NORMAL:object" to ExpertWeights(doubleArrayOf(.52,.0,.0),12,6,.2,.1)))
        val session=PoolLiveLab(172,baseline,baseline,expert,pulls,null)
        val frozen=session.snapshot()
        pulls.data.remove("5")
        frozen.pulls().data.remove("5")
        val edited=session.edit(mapOf("cushion" to .82,"speed" to 2.35))
        assertEquals(baseline,frozen.model)
        assertEquals(Coefficients(speed=2.35,cushion=.82),session.snapshot().model.k)
        assertEquals(1.23,session.snapshot().pulls().launch(.5)!!.speed,0.0)
        assertEquals(.52,session.snapshot().expert.predict(ExpertKind.NORMAL,1,.2,.5,edited.model.k.cushion),1e-8)
        assertEquals(lab().edit(mapOf("speed" to 2.35,"cushion" to .82)).digest,edited.digest)
    }
}
