package com.wutflow.app.pool.research

import com.wutflow.app.pool.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MotionCollectorTest {
    @get:Rule val tmp=TemporaryFolder()
    private val holes=listOf(V(0.0,0.0),V(1.0,0.0),V(2.0,0.0),V(0.0,1.0),V(1.0,1.0),V(2.0,1.0))
    private fun view(vararg x:Double,y:Double=.5)=Detection(Bounds(0,0,800,400),holes,
        x.mapIndexed { n,p -> Reading(n,V(p,y),.025,.92) },Indicators(cueAngle=0.0,power=.25,spin=V.ZERO))
    private fun collect(work:(MotionCollector)->Unit):MotionCollector {
        return ResearchLog(tmp.root).use { log -> MotionCollector(log).also(work) }
    }
    private fun rows(s:Stream)=ResearchLog.rows(tmp.root,s).map { JSONObject(it) }.toList()

    @Test fun clockRejectsDuplicatesAndCountsOnlyActualFrames() {
        for (rate in listOf(30,60,90,120)) {
            val c=FrameClock(rate)
            assertNull(c.accept(0))
            assertEquals(0L,c.accept(17)!!.us)
            assertNull(c.accept(17))
            assertNull(c.accept(16))
            assertNull(c.accept(17+c.interval/2))
            assertEquals(0L,c.accept(17+c.interval)!!.missed)
            assertEquals(2L,c.accept(17+4*c.interval)!!.missed)
            assertEquals(3L,c.frames)
            assertEquals(1L,c.breaks)
            assertEquals(rate/2.0,c.rate!!,.01)
        }
    }
    @Test fun requestedRateDoesNotInventSamplesOnASlowerDisplay() {
        val c=FrameClock(120)
        repeat(10) { c.accept(1000L+it*16666667L) }
        val steady=requireNotNull(c.accept(1000L+10*16666667L))
        assertEquals(1L,steady.missed)
        assertFalse(steady.discontinuity)
        assertEquals(11L,c.frames)
        assertEquals(60.0,c.rate!!,.001)
        assertTrue(c.accept(1000L+14*16666667L)!!.discontinuity)
    }

    @Test fun normalImpactHasRatioAndRelativeTranslationalLoss() {
        val c=collect {
            it.observe(0,view(.43,.50))
            it.observe(20_000,view(.45,.50))
            it.observe(40_000,view(.452,.518))
        }
        val event=rows(Stream.HIT).single()
        assertEquals(20_000L,event.getLong("t_us"))
        assertEquals(.8,event.getDouble("normal_ratio"),1e-6)
        assertEquals(.18,event.getDouble("equal_mass_translational_loss_fraction"),1e-6)
        assertEquals(.475,event.getJSONArray("contact").getDouble(0),1e-6)
        assertEquals(1L,c.parameters.ball.n)
        assertEquals(1L,c.hits)
    }
    @Test fun ambiguousSimultaneousImpactsCannotIdentifyRestitution() {
        val c=collect {
            it.observe(0,view(.43,.50,.55))
            it.observe(20_000,view(.45,.50,.55))
            it.observe(40_000,view(.452,.518,.58))
        }
        assertEquals(0L,c.parameters.ball.n)
        assertFalse(rows(Stream.HIT).single().getBoolean("eligible"))
    }
    @Test fun cushionRequiresReversalNearRail() {
        val c=collect {
            it.observe(0,view(.045))
            it.observe(20_000,view(.025))
            it.observe(40_000,view(.040))
            it.observe(60_000,view(.070))
            it.observe(80_000,view(.050))
        }
        assertEquals(1L,c.banks)
        assertEquals(.75,c.parameters.cushion.mean,1e-6)
        assertEquals(0.0,rows(Stream.BANK).single().getDouble("reflection_deg"),1e-6)
    }
    @Test fun noBridgedVelocityOnMissingFramesOrLayoutChange() {
        collect {
            it.observe(0,view(.045))
            it.observe(20_000,view(.025))
            it.gap(30_000,"TEST")
            it.observe(40_000,view(.040))
            it.observe(60_000,view(.050).copy(table=Bounds(5,0,805,400)))
            it.observe(400_000,view(.075))
        }
        assertTrue(rows(Stream.BANK).isEmpty())
        assertEquals(1,ResearchLog.rows(tmp.root,Stream.VEL).count())
    }
    @Test fun disappearanceIsOnlyACandidateAfterDelay() {
        collect {
            it.observe(0,view(.08,.60,y=.03))
            it.observe(20_000,view(.045,.60,y=.03))
            val remaining=view(.60,y=.03).let { d -> d.copy(balls=listOf(d.balls.first().copy(number=1))) }
            for (i in 2..23) it.observe(i*20_000L,remaining)
        }
        val event=rows(Stream.RAW).single { it.getString("kind")=="pocket_candidate" }
        assertEquals("INFERRED",event.getString("source"))
        assertEquals(420000L,event.getLong("t_us"))
    }
    @Test fun preAndPostShotAreIndependentOfOfflineModel() {
        val c=collect {
            for (i in 0..8) it.observe(i*20000L,view(.4))
            for (i in 9..15) it.observe(i*20000L,view(.4+(i-8)*.01))
            for (i in 16..40) it.observe(i*20000L,view(.47))
        }
        val shot=rows(Stream.SHOTS).single()
        assertEquals("OPTICAL_STOP",shot.getString("status"))
        assertEquals(.5,shot.getDouble("first_interval_speed"),1e-6)
        assertEquals(.07,shot.getDouble("cue_distance"),1e-6)
        assertEquals(1L,c.parameters.power.getValue(25).n)
        val before=c.parameters.report().toString()
        val model=Model("1.0.0",Coefficients())
        val train=OfflineValidation.run(tmp.root,model,"TRAIN")
        assertEquals(1,train.getInt("compared"))
        assertTrue(train.getJSONObject("training_sensitivity_delta_H").length()>0)
        val validation=OfflineValidation.run(tmp.root,model,"VALIDATION")
        assertEquals(1,validation.getInt("compared"))
        assertEquals(0,validation.getJSONObject("training_sensitivity_delta_H").length())
        assertEquals(0,validation.getJSONArray("additional_training").length())
        assertEquals(before,c.parameters.report().toString())
        assertEquals(shot.toString(),rows(Stream.SHOTS).single().toString())
    }
    @Test fun noObservationOrOfflineComparisonFromPlacement() {
        val c=collect {
            for (i in 0..10) it.observe(i*20_000L,view(.4))
            it.observe(220_000L,view(.43).copy(ui=Indicators(placing=true)))
            for (i in 12..40) it.observe(i*20_000L,view(.43))
        }
        assertEquals(0,c.shots)
        assertTrue(rows(Stream.SHOTS).isEmpty())
    }

    @Test fun unknownsNeverBorrowValuesOrConfidence() {
        val p=Parameters()
        val report=p.report()
        assertEquals(18,report.length())
        for (k in report.keys()) {
            val v=report.getJSONObject(k)
            assertEquals("UNKNOWN",v.getString("source"))
            assertTrue(v.isNull("value"))
            assertTrue(v.isNull("error_margin"))
            assertEquals(0.0,v.getDouble("confidence"),0.0)
        }
        p.radius.add(.02,.75,0)
        assertNull(p.radius.sd)
        p.radius.add(.03,.95,10)
        assertEquals(.025,p.radius.mean,1e-9)
        assertEquals(.007071,p.radius.sd!!,1e-6)
    }
}
