package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolPreviewTest {
    private val model=Model("1.0.2",Coefficients(2.24,.64,.82,.95,.12))
    private val table=Bounds(0,0,800,400)
    private val cue=Reading(0,V(.23,.46),.0295,.95)
    private val other=Reading(null,V(.73,.46),.0295,.35)
    private fun frame(angle:Double=0.0,pull:Double?=null)=Detection(table,PoolPhysics.pockets,
        listOf(cue,other),Indicators(aimAngle=angle,pull=pull))

    @Test fun firstExposureDrawsSelectedPowerButCannotArmOrScoreAShot() {
        val t=PoolTracker("0.15.14",model)
        val d=frame()
        assertNull(t.observe(d,100,100,800,400))
        assertNull(t.confirmed)
        assertNull(t.focus())
        val focus=requireNotNull(t.preview(50))
        val plan=requireNotNull(focus.board)
        assertEquals("PREVIEW",focus.basis)
        assertFalse(plan.calibrated)
        assertFalse(plan.fromHistory)
        assertEquals(50,plan.previewPct)
        assertEquals(1,plan.target)
        assertEquals(setOf(0,1),plan.lines.map { it.index }.toSet())
        val drawing=RouteHistory().update(d,800,400,100,focus,t.trackKeys,false)
        assertSame(plan,drawing?.board)
        val decision=t.decision(100,null,t.focus(),plan)
        assertEquals("CONFIRM",decision.getString("state"))
        assertEquals(50,decision.getJSONObject("preview").getInt("target_pct"))
        assertFalse(decision.has("plan"))
        assertFalse(decision.has("focus"))
        assertFalse(decision.has("shot_id"))
        assertNull(t.latest?.ui?.pull)
        assertNull(t.confirmed)
        assertNull(t.finish(false))
    }

    @Test fun forbiddenFirstContactStillPreviewsAllCollisionsButNeverArmsShot() {
        val d=frame().copy(
            balls=listOf(cue,other,other.copy(center=V(.73+2*.0295,.46))),
            ui=Indicators(prohibited=V(.73-2*.0295,.46)))
        val t=PoolTracker("test",model)
        repeat(4) { t.observe(d,100L*it,100L*it,800,400) }
        val f=requireNotNull(t.preview(75))
        assertEquals("PREVIEW",f.basis)
        assertEquals(1,f.target)
        val board=requireNotNull(f.board)
        assertTrue(board.lines.any { it.index==2 })
        assertTrue(board.contacts.size>=2)
        assertNull(t.focus())
        assertFalse(t.decision(10,null).has("plan"))
        assertTrue(t.latest?.ui?.prohibited!=null)
    }

    @Test fun weakStrokeStopsBeforeTargetAndOnePercentStillHasAMarker() {
        val preview=PoolPreview(model)
        fun point(pct:Int):Double {
            val f=requireNotNull(preview.update(frame(),pct,null,null,null))
            assertEquals("STOP",f.end)
            assertNull(f.target)
            val plan=requireNotNull(f.board)
            assertTrue(plan.lines.single().cue)
            assertTrue(plan.contacts.isEmpty())
            return plan.lines.single().points.last().x
        }
        assertTrue(point(1)>cue.center.x)
        assertTrue(point(9)<point(10))
        assertTrue(point(10)<point(20))
        assertNull(preview.update(frame(),0,null,null,null))
        assertNull(preview.update(frame(),101,null,null,null))
    }

    @Test fun previewFollowsGeometryNotLabelsPointerOrPartialPull() {
        val preview=PoolPreview(model)
        fun show(d:Detection)=preview.update(d,50,null,null,null)
        val d=frame()
        val first=requireNotNull(show(d))
        assertSame(first,show(frame(pull=.24)))
        assertSame(first,show(d.copy(balls=listOf(cue,other.copy(number=6,confidence=.95)),
            ui=d.ui.copy(pull=.9,verifiedPower=.88))))
        assertNotEquals(first.board,show(frame(3.0))?.board)
        assertNotEquals(first.board,show(d.copy(balls=listOf(cue,other.copy(center=V(.8,.46)))))?.board)
        assertNotEquals(first.board,show(d.copy(ui=d.ui.copy(spin=V(0.0,.6))))?.board)
        assertNull(show(d.copy(balls=listOf(other))))
        assertNull(show(d.copy(balls=listOf(cue,cue))))
        assertNull(show(d.copy(ui=Indicators())))
        assertNull(show(d.copy(ui=d.ui.copy(placing=true))))
        assertNull(show(d.copy(pockets=d.pockets.dropLast(1)))?.board)
        assertNull(show(d.copy(surround=PoolSurround(tray=9)))?.board)
    }

    @Test fun forecastUsesActiveTipTravelAndTheSameCalibrationAsTheLivePreview() {
        val history=PullHistory()
        val pull=.20*GaugeSample.ACTIVE_FRACTION
        repeat(3) { history.accept(JSONObject().put("pull",pull).put("speed",.48752).put("travel",.99)) }
        val d=frame(pull=pull).copy(balls=listOf(cue),pockets=listOf(
            V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),V(-.02,1.02),V(1.0,1.038),V(2.02,1.02)))
        val preview=requireNotNull(PoolPreview(model).update(d,20,null,history,null)?.board)
        val forecast=requireNotNull(PoolForecast.make(d,model,requireNotNull(history.launch(pull))))
        val line=preview.lines.single().points
        assertEquals(.99,line.last().x-cue.center.x,.025)
        assertEquals(line.last().x,requireNotNull(forecast.focus.board).lines.single().points.last().x,1e-8)
        assertEquals(pull,forecast.frame.ui.pull)
    }

    @Test fun recessedPreviewUsesReleaseOutsideMeasuredRangeWithoutCreatingHistory() {
        val h=PullHistory()
        val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
        val start=cue.copy(center=V(.76765,.49871))
        val d=frame(.03391).copy(pockets=holes,balls=listOf(start))
        val preview=PoolPreview(model)
        fun plan(pct:Int)=requireNotNull(preview.update(d,pct,null,h,null)?.board)
        val cold=plan(15)
        assertFalse(cold.calibrated || cold.fromHistory)
        assertEquals(1.2991,cold.lines.single().points.last().x,.015)
        val long=plan(100)
        assertFalse(long.fromHistory)
        assertEquals(0,h.data.length())
        val pull=.5*GaugeSample.ACTIVE_FRACTION
        repeat(3) { h.accept(JSONObject().put("pull",pull).put("speed",1.42).put("travel",1.0)) }
        val before=h.data.toString()
        assertTrue(plan(50).fromHistory)
        assertEquals(cold,plan(15))
        assertEquals(long,plan(100))
        assertEquals(before,h.data.toString())
        val pulled=d.copy(ui=d.ui.copy(pull=pull,verifiedPower=.15))
        assertEquals(cold.lines,requireNotNull(BoardPlan.estimate(pulled,model)).lines)
        assertNull(h.launch(.15*GaugeSample.ACTIVE_FRACTION))
    }

    @Test fun centreReleaseCanReachAnObjectButCannotOverrideSpinOrFlushPhysics() {
        val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
        val d=frame().copy(pockets=holes,balls=listOf(cue,other.copy(center=V(1.06,.46))))
        val preview=PoolPreview(model)
        fun show(input:Detection)=requireNotNull(preview.update(input,20,null,null,null)?.board)
        assertEquals(1,show(d).target)
        assertFalse(show(d).fromHistory)
        assertNull(show(d.copy(pockets=PoolPhysics.pockets)).target)
        val spin=V(.15,.0)
        val withSpin=show(d.copy(ui=d.ui.copy(spin=spin)))
        val plain=PoolPhysics.play(d.balls.mapIndexed { i,b -> Ball(i,b.center,b.radius) },
            Shot(.0,.20,spin),model.k,holes=holes)
        assertEquals(plain.end.first().p,withSpin.lines.first { it.cue }.points.last())
    }

    @Test fun measuredHistoryInterpolatesSmoothlyWithoutTrainingOnItself() {
        val h=PullHistory()
        fun add(pull:Double,speed:Double)=h.accept(JSONObject().put("speed",speed).put("travel",1.0).put("pull",pull))
        repeat(2) { add(.45878,1.44667) }
        assertNull(h.previewSpeed(50,model.k.speed))
        add(.45878,1.44667)
        val before=h.data.toString()
        val speeds=(1..100).map { requireNotNull(h.previewSpeed(it,model.k.speed)) }
        assertTrue(speeds.zipWithNext().all { (a,b) -> a<b })
        assertEquals(1.44667,speeds[49],.00001)
        val t=PoolTracker("0.15.14",model) { h }
        repeat(3) { t.observe(frame(pull=.45878),100L*it,100L*it,800,400) }
        val recorded=t.decision(100,null).getJSONObject("plan")
        val low=requireNotNull(t.preview(10)?.board)
        assertTrue(low.fromHistory)
        assertNull(low.target)
        assertEquals(1,t.preview(75)?.board?.target)
        assertEquals(recorded.toString(),t.decision(100,null).getJSONObject("plan").toString())
        assertEquals(before,h.data.toString())
        repeat(3) { add(.7,1.2) }
        assertNull(h.previewSpeed(50,model.k.speed))
    }

    @Test fun reorderedDisksKeepTheirGeometryAndTinyNoiseDoesNotAccumulate() {
        val preview=PoolPreview(model)
        fun plan(d:Detection)=requireNotNull(preview.update(d,50,null,null,null)?.board)
        val expected=plan(frame())
        val reordered=plan(frame().copy(balls=listOf(other,cue)))
        assertEquals(0,reordered.target)
        assertEquals(1,reordered.lines.single { it.cue }.index)
        assertEquals(expected.lines.map { it.points },reordered.lines.map { it.points })
        assertSame(expected,plan(frame(.025)))
        assertNotSame(expected,plan(frame(.05)))
        assertNotSame(expected,plan(frame(1.0)))
        val blocked=frame().copy(balls=listOf(cue,other,other.copy(center=V(.38,.46))))
        assertEquals(2,plan(blocked).target)
    }

    @Test fun recordingBacksOffUnderPressureAndRecoversWhenIdle() {
        val c=PoolCadence()
        assertEquals(2,c.capacity)
        assertEquals(80L,c.recordDelay(false,1))
        repeat(5) { c.complete(20,true) }
        assertEquals(50L,c.recordDelay(false,1))
        assertTrue(c.recordDelay(false,c.capacity)>c.recordDelay(false,1))
        assertEquals(150L,c.recordDelay(true,1))
        repeat(3) { c.complete(150,true) }
        assertTrue(c.recordDelay(false,1)>100L)
        assertTrue(c.localDelay()>=12L)
        repeat(15) { c.complete(18,true) }
        assertEquals(50L,c.recordDelay(false,1))
    }

    @Test fun movingMissingAndFinishedFramesDoNotReuseAim() {
        val t=PoolTracker("0.15.14",model)
        repeat(4) { t.observe(frame(),100L*it,100L*it,800,400) }
        assertNotNull(t.preview(50))
        assertNull(t.preview(50,JSONObject()))
        val moving=frame().copy(balls=listOf(cue.copy(center=V(.34,.46)),other),ui=Indicators())
        t.observe(moving,400,400,800,400)
        assertTrue(t.moving)
        assertNull(t.preview(50))
        t.observe(null,500,500,800,400)
        assertNull(t.preview(50))
    }
}
