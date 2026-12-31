package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StudyExperimentsTest {
    private fun evidence(rail:Boolean=false):JSONObject {
        val frames=JSONArray()
        val white=if (rail) listOf(.13,.08,.03,.07,.11) else listOf(.40,.45,.50,.505,.51)
        val target=listOf(.56,.56,.56,.605,.65)
        repeat(5) { i ->
            val disks=JSONArray().put(JSONArray(listOf(7,0,white[i]/2,.5)))
            if (!rail) disks.put(JSONArray(listOf(8,-1,target[i]/2,.5)))
            frames.put(JSONArray().put(i*50).put(disks))
        }
        val event=JSONArray(listOf(100,if (rail) Impact.CUSHION.ordinal else Impact.BALL.ordinal,0,if (rail) 0 else 1))
        return JSONObject().put("cue_key",7).put("target_key",8).put("contact_keys",JSONArray(listOf(8)))
            .put("speed_h_s",1.0).put("measured_pct",50).put("power_delta_pp",.5).put("angle_delta_deg",.1)
            .put("samples",frames).put("events",JSONArray().put(event)).put("actual_stop",V(1.04,.2).xy())
    }
    private fun measure(data:JSONObject,spin:V=V.ZERO)=StudySignals.measure(data,
        JSONObject().put("baseline_stop",V(1.0,.2).xy()),spin,JSONObject().put("drag",.57),.0)

    @Test fun separatesReboundEnergySpinAndResidualLabels() {
        val collision=measure(evidence())
        assertEquals(.81,collision.getJSONArray("TRANSFER").getDouble(1),.0001)
        assertEquals(.57,collision.getJSONArray("DRAG").getDouble(1),.0001)
        assertEquals(.04,collision.getJSONArray("RESIDUAL").getDouble(1),.0001)
        assertEquals(.80,measure(evidence(true)).getJSONArray("REBOUND").getDouble(1),.0001)
        val spin=measure(evidence(),V(.0,.4))
        assertEquals(.10,spin.getJSONArray("FOLLOW").getDouble(1),.0001)
        assertFalse(spin.has("LAUNCH"))
        assertFalse(spin.has("DRAG"))
        assertFalse(spin.has("TRANSFER"))
        assertTrue(measure(evidence(true),V(-.4,.0)).has("SIDE"))
    }

    @Test fun wrongIdentityOrOverlappingContactCannotTeachEnergy() {
        assertFalse(measure(evidence().put("target_lost",true)).has("TRANSFER"))
        val data=evidence()
        data.getJSONArray("events").put(JSONArray(listOf(120,Impact.BALL.ordinal,1,2)))
        assertFalse(measure(data).has("TRANSFER"))
        assertFalse(measure(evidence().put("power_delta_pp",-8)).has("RESIDUAL"))
    }

    @Test fun learnsThreeFitsWithNoAccessToIndependentTestOrHoldoutLabels() {
        val rows=List(24) { i ->
            val x=(i%6+1)/7.0
            val labels=JSONObject()
            for (effect in StudyEffect.entries)
                labels.put(effect.name,JSONArray(listOf(x,effect.low+.12*x+.25*x*x)))
            JSONObject().put("role","TRAIN").put("group","g${i/6}").put("signals",labels)
                .put("fingerprint",i.toString().studyHash())
        }
        val fit=StudyExperiments.compare(rows)
        assertFalse(fit.getBoolean("control"))
        for (e in StudyEffect.entries) {
            val result=fit.getJSONObject(e.name)
            assertEquals(6,result.getInt("holdout_n"))
            val models=result.getJSONArray("fits").objects()
            assertEquals(listOf("LINEAR","QUADRATIC","TINY"),models.map { it.getString("family") })
            assertTrue(models.all { it.getInt("n")==18 && it.getDouble("mae")<.12 })
            assertEquals(13,models.last().getJSONArray("weights").length())
        }
        fun weights(result:JSONObject)=result.getJSONObject("DRAG").getJSONArray("fits").objects()
            .map { it.getJSONArray("weights").toString() }
        val previous=weights(fit)
        rows.last().getJSONObject("signals").getJSONArray("DRAG").put(1,1.2)
        assertEquals(previous,weights(StudyExperiments.compare(rows)))
        assertTrue(runCatching { StudyExperiments.compare(rows+rows.first()) }.isFailure)
        rows.last().put("role","TEST")
        assertTrue(runCatching { StudyExperiments.compare(rows) }.isFailure)
        rows.last().put("role","TRAIN")
        rows.first().getJSONObject("signals").getJSONArray("DRAG").put(1,1.1)
        val changed=weights(StudyExperiments.compare(rows))
        assertTrue(changed.indices.all { previous[it]!=changed[it] })
    }
}
