package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic contract test responses; never used as measured app data. */
class PoolFormulaAdvisorTest {
    private val model=Model("1.0.2",Coefficients())
    private val base=PoolPhysicsProfile.active(177,model,model)
    private fun rows()=(0..3).map {
        JSONObject().put("session_id",if(it<2)"test_a" else "test_b")
            .put("shot_id",it.toString()).put("has_snapshot",true)
    }
    private fun comparison(a:Double,b:Double,wrongPot:Boolean=false):JSONObject {
        fun side(e:Double,pots:List<Int>)=JSONObject().put("metrics",JSONObject()
            .put("stops",JSONArray().put(JSONObject().put("ball",0).put("error_h",e)))
            .put("pot_mismatch",JSONArray(pots)))
        return JSONObject().put("status","MEASURED_ENDPOINT_COMPARISON")
            .put("a",side(a,emptyList())).put("b",side(b,if(wrongPot) listOf(0) else emptyList()))
    }
    @Test fun onlyValidatedDirectionMayBeSuggestedAndBaseUntouched() {
        val v=base.value("speed")
        val (result,reason)=PoolFormulaAdvisor.suggest(PoolParameter.SPEED,base,rows()) { _,_,candidate ->
            comparison(.2,if(candidate.value("speed")>v).1 else if(candidate.value("speed")==v).2 else .3)
        }
        assertEquals(v+.05,result!!.value,1e-8)
        assertEquals(v,base.value("speed"),0.0)
        assertTrue(reason.contains("2 ช็อต"))
        assertTrue(reason.contains("เหตุผล:"))
        assertTrue(reason.contains("ไม่ได้พิสูจน์สาเหตุเฉพาะ"))
    }
    @Test fun oneRealSessionCanYieldAnExplicitlyProvisionalSuggestion() {
        val v=base.value("speed")
        val (result,note)=PoolFormulaAdvisor.suggest(PoolParameter.SPEED,base,rows().take(1)) { _,_,candidate ->
            comparison(.2,if(candidate.value("speed")>v).1 else .2)
        }
        assertNotNull(result)
        assertTrue(note.contains("ทดลองจาก 1 ช็อตจริง ยังไม่รับรอง"))
    }
    @Test fun incompleteOrWrongPotNeverProposed() {
        assertNull(PoolFormulaAdvisor.suggest(PoolParameter.SPEED,base,rows()) { _,_,_ ->
            comparison(.2,.1,true)
        }.first)
        assertNull(PoolFormulaAdvisor.suggest(PoolParameter.SPEED,base,rows()) { _,_,_ ->
            JSONObject().put("status","PREDICTION_ONLY")
        }.first)
        assertNull(PoolFormulaAdvisor.suggest(PoolParameter.SPEED,base,rows().take(2)) { _,_,_->null }.first)
    }
    @Test fun editableNamesAndStepBounds() {
        for(p in PoolParameter.writable) {
            val r=p.range!!
            assertEquals(r.start,p.stepped(r.start,-1)!!,1e-5)
            assertEquals(r.endInclusive,p.stepped(r.endInclusive,1)!!,1e-5)
            assertNotEquals(p.id,p.thaiName())
        }
    }
}
