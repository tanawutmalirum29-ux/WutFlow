package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Contract fixtures only; these are not evidence of game accuracy. */
class PoolShotComparisonTest {
    private val model=Model("1.2.3",Coefficients())
    private val box=Bounds(20,30,820,430)
    private val initial=listOf(Reading(0,V(.4,.4),.025,.99))
    private val d=Detection(box,PoolPhysics.pockets,initial,Indicators(aimAngle=0.0,pull=.18,
        spin=V.ZERO,verifiedPower=.19),positionsOnly=true)
    private val launch=MeasuredLaunch(.6,6)
    private val profile=PoolPhysicsProfile.active(172,model,model)
    private val input get()=requireNotNull(PoolForecast.make(d,model,launch)).replayInput
    private fun snapshot(id:String="s")=input.freeze(172,"1.4.8",1000,id,profile)
    private fun record(id:String="s"):JSONObject {
        val positions=listOf(V(.4,.4),V(.44,.4),V(.47,.4),V(.47,.4))
        val rows=positions.mapIndexed { index,p->Sample(index*100,0,p,V.ZERO).json() }
        val stop=d.copy(balls=listOf(initial.single().copy(center=positions.last())))
        return JSONObject().put("id",id).put("source","observation")
            .put("forecast",JSONObject().put("lead_ms",100))
            .put("resolution",JSONArray(listOf(900,500)))
            .put("observations",PoolData.detection(d,900,500))
            .put("actual_results",PoolData.detection(stop,900,500)).put("stop_basis","LEFT_CONTROL")
            .put("failed_cases","none").put("potted",JSONArray()).put("trajectories",JSONArray(rows))
    }

    @Test fun modelPriorFirstShotIsOnlyProvisionalAndNeverFabricatesSpeed() {
        val forecast=requireNotNull(PoolForecast.make(d,model,null))
        assertFalse(forecast.measuredLaunch)
        val frozen=forecast.replayInput.freeze(179,"1.4.15",1000,"s",leadMs=100)
        val report=record().apply{remove("forecast")}
        val decoded=PoolShotReplayInput.read(frozen).second
        assertNull(decoded.historicalLaunch)
        val base=PoolPhysicsProfile.active(179,model,model)
        val actual=PoolShotComparison.compare(report,frozen,base,base,allowEndpointOnly=true)
        assertEquals("MEASURED_ENDPOINT_COMPARISON",actual.getString("status"))
        assertTrue(actual.getJSONArray("reasons").toString().contains("MODEL_PRIOR_UNMEASURED"))
        assertEquals("PREDICTION_ONLY",PoolShotComparison.compare(report,frozen,base,base).getString("status"))
        assertEquals("PREDICTION_ONLY",PoolShotComparison.compare(report,forecast.replayInput.freeze(179,"1.4.15",1000,"s"),base,base,true).getString("status"))
    }

    @Test fun sameReplayAndExactOriginalForecast() {
        val frozen=snapshot()
        val decoded=PoolShotReplayInput.read(JSONObject(frozen.toString())).second
        val t=input.predict()
        assertEquals(t,decoded.predict())
        val original=PoolPhysics.play(input.balls,input.shot,model,holes=input.holes,
            launch=input.effectiveLaunch(model),white=input.contact)
        assertEquals(original,decoded.predict())
        val report=PoolShotComparison.compare(record(),frozen,profile,profile)
        assertEquals("MEASURED_COMPARISON",report.getString("status"))
        assertEquals(report.getJSONObject("a").getJSONObject("trace").toString(),
            report.getJSONObject("b").getJSONObject("trace").toString())
        val e=report.getJSONObject("a").getJSONObject("metrics").getJSONArray("stops").getJSONObject(0)
        assertEquals(e.getDouble("error_h")*400,e.getDouble("error_px"),1e-8)
        val actual=e.getJSONArray("actual_px");val predicted=e.getJSONArray("predicted_px")
        assertEquals(.47*400,actual.getDouble(0),1e-7)
        assertEquals(.4*400,actual.getDouble(1),1e-7)
        assertEquals(predicted.getDouble(0)-actual.getDouble(0),e.getDouble("dx_px"),1e-7)
        assertEquals(predicted.getDouble(1)-actual.getDouble(1),e.getDouble("dy_px"),1e-7)
        assertTrue(PoolFormulaAdvisor.replayText(report).contains("Δx"))
    }

    @Test fun variantsShareFrozenInputNeverLearnFromOutcome() {
        val frozen=snapshot()
        val altered=profile.experiment(mapOf("drag" to .62),1)
        val r=record()
        val first=PoolShotComparison.compare(r,frozen,profile,altered)
        assertEquals("MEASURED_COMPARISON",first.getString("status"))
        assertNotEquals(first.getJSONObject("a").getJSONObject("trace").toString(),
            first.getJSONObject("b").getJSONObject("trace").toString())
        // Arbitrarily change the measured end and reported current-shot speed.
        r.put("stroke",JSONObject().put("speed",9.8))
        r.getJSONObject("actual_results").getJSONArray("balls").getJSONArray(0).put(1,.9)
        val second=PoolShotComparison.compare(r,frozen,profile,altered)
        for(side in listOf("a","b")) assertEquals(first.getJSONObject(side).getJSONObject("trace").toString(),
            second.getJSONObject(side).getJSONObject("trace").toString())
        assertEquals("PREDICTION_ONLY",second.getString("status"))
    }

    @Test fun missingFramesAndInterruptedNeverScore() {
        val r=record()
        r.getJSONArray("trajectories").getJSONArray(3).put(0,900)
        val report=PoolShotComparison.compare(r,snapshot())
        assertEquals("PREDICTION_ONLY",report.getString("status"))
        assertTrue(report.getJSONArray("reasons").toString().contains("MISSING_FRAMES"))
        assertFalse(report.getJSONObject("a").has("metrics"))
        assertEquals(2,report.getJSONObject("observed").getJSONArray("segments").length())
        r.put("stop_basis","TIMEOUT")
        assertTrue(PoolShotComparison.compare(r,snapshot()).getJSONArray("reasons").toString().contains("NO_LEFT_CONTROL_STOP"))
    }

    @Test fun localFormulaRecomputesCompatibleGeometryAfterAppUpgrade() {
        val newer=PoolPhysicsProfile.active(178,model,model)
        val candidate=newer.experiment(mapOf("drag" to .62),1)
        assertEquals("INCOMPATIBLE_PROFILE",PoolShotComparison.compare(record(),snapshot(),newer,candidate).getString("status"))
        assertEquals("MEASURED_COMPARISON",PoolShotComparison.compare(record(),snapshot(),newer,candidate,allowEndpointOnly=true).getString("status"))
    }
    @Test fun localFormulaEndpointOnlyDoesNotRelaxNormalReplay() {
        val r=record()
        r.getJSONArray("trajectories").getJSONArray(3).put(0,900)
        val result=PoolShotComparison.compare(r,snapshot(),profile,profile,allowEndpointOnly=true)
        assertEquals("MEASURED_ENDPOINT_COMPARISON",result.getString("status"))
        assertEquals("ENDPOINT_ONLY",result.getJSONObject("a").getString("metrics_status"))
        assertFalse(result.getJSONObject("a").getJSONObject("metrics").has("interval"))
        r.put("stop_basis","TIMEOUT")
        assertEquals("PREDICTION_ONLY",PoolShotComparison.compare(r,snapshot(),profile,profile,allowEndpointOnly=true).getString("status"))
    }

    @Test fun legacyOrUnmatchedOrCorruptOrSynthetic() {
        assertEquals("MISSING_PRE_SHOT_SNAPSHOT",PoolShotComparison.compare(record(),null).getString("status"))
        assertEquals("UNMATCHED_SNAPSHOT",PoolShotComparison.compare(record("other"),snapshot()).getString("status"))
        assertEquals("MALFORMED_EVIDENCE",PoolShotComparison.compare(record(),snapshot().put("sha256","bad")).getString("status"))
        assertEquals("UNSUPPORTED_SOURCE",PoolShotComparison.compare(record().put("source","simulator"),snapshot()).getString("status"))
        val wrong=PoolPhysicsProfile.active(173,model,model)
        assertEquals("INCOMPATIBLE_PROFILE",PoolShotComparison.compare(record(),snapshot(),wrong).getString("status"))
    }

    @Test fun badSamplesAndZeroUnverifiedPower() {
        val r=record()
        r.getJSONArray("trajectories").getJSONArray(1).put(4,11.0)
        assertEquals("PREDICTION_ONLY",PoolShotComparison.compare(r,snapshot()).getString("status"))
        val invalid=record()
        invalid.getJSONArray("trajectories").getJSONArray(1).put(0,0)
        assertEquals("PREDICTION_ONLY",PoolShotComparison.compare(invalid,snapshot()).getString("status"))
        val noStop=record().apply { remove("actual_results") }
        assertEquals("PREDICTION_ONLY",PoolShotComparison.compare(noStop,snapshot()).getString("status"))
    }

    @Test fun pairedAggregationAndSplitProtection() {
        val a=PoolShotComparison.Case("session","holdout",PoolShotComparison.compare(record(),snapshot()))
        val b=PoolShotComparison.Case("other","holdout",PoolShotComparison.compare(record("other"),null))
        val stats=PoolShotComparison.summarize(listOf(a,b)).getJSONObject("groups")
        assertEquals(2,stats.length())
        assertTrue(stats.toString().contains("\"paired\":1"))
        assertTrue(stats.toString().contains("\"unscored\":1"))
        assertThrows(IllegalArgumentException::class.java) { PoolShotComparison.summarize(listOf(a,a)) }
        assertThrows(IllegalArgumentException::class.java) {
            PoolShotComparison.summarize(listOf(a,b.copy(session="session",partition="train")))
        }
    }
    @Test fun privacyAndMissingMeasuredInput() {
        var shared:JSONObject?=null
        val trace=WpShotTrace(object:WpShotSink {
            override fun begin(at:Long) = Unit
            override fun end(at:Long,report:JSONObject) { shared=report }
        },JSONObject())
        val local=record().put("wp_replay_private",snapshot())
        trace.begin(100)
        trace.finish(200,local,"SHOT")
        assertTrue(local.has("wp_replay_private"))
        assertFalse(requireNotNull(shared).getJSONObject("observation").has("wp_replay_private"))
        assertNull(PoolForecast.make(d.copy(ui=d.ui.copy(pull=0.0)),model,launch))
        val invalid=record()
        invalid.getJSONArray("trajectories").getJSONArray(1).put(4,"NaN")
        assertEquals("PREDICTION_ONLY",PoolShotComparison.compare(invalid,snapshot()).getString("status"))
        val withGap=snapshot().put("observation_gaps",JSONArray().put(JSONArray(listOf(150,"MISSING_CAPTURE"))))
        val comparison=PoolShotComparison.compare(record(),withGap)
        assertEquals("PREDICTION_ONLY",comparison.getString("status"))
        assertEquals(2,comparison.getJSONObject("observed").getJSONArray("segments").length())
    }

}
