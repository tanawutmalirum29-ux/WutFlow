package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

/** Numeric algorithm tests, not game training examples. */
class PoolExpertTest {
    private fun session(holdout:Boolean,start:Int=0):String =
        (start..start+100).map { "numeric-test-$it" }.first { ((it.hashCode() and 3)==0)==holdout }
    private fun example(value:Double)=ExpertExample(ExpertKind.NORMAL,0,.3,.85,value)
    @Test fun singleSessionCannotChangeProductionCoefficient() {
        val t=PoolExpertTrainer()
        repeat(30){t.accept(session(false),listOf(example(.6)),.78)}
        assertEquals(30,t.exampleCount())
        assertEquals(0,t.model().activeOutputs)
        assertEquals(.49,t.model().predict(ExpertKind.NORMAL,0,.3,.85,.78),.0001)
    }
    @Test fun independentHoldoutPromotesOnlyImprovingOutputAndPersists() {
        val t=PoolExpertTrainer()
        repeat(5){t.accept(session(false,0),listOf(example(.64)),.78)}
        repeat(5){t.accept(session(false,200),listOf(example(.64)),.78)}
        var saved=JSONObject()
        repeat(5){saved=t.accept(session(true),listOf(example(.64)),.78)}
        val restored=PoolExpertTrainer(JSONObject(saved.toString()))
        assertEquals(1,restored.model().activeOutputs)
        assertTrue(restored.model().predict(ExpertKind.NORMAL,0,.3,.85,.78)>.56)
        assertEquals(.78,restored.model().predict(ExpertKind.NORMAL,6,.3,.85,.78),.0001)
        assertEquals(.086,restored.model().predict(ExpertKind.DRAG,0,.3,0.0,.78),.0001)
    }
    @Test fun badHoldoutDoesNotPromoteAndNoSimulatorEvidence() {
        val t=PoolExpertTrainer()
        repeat(5){t.accept(session(false,0),listOf(example(.8)),.78)}
        repeat(5){t.accept(session(false,200),listOf(example(.8)),.78)}
        repeat(6){t.accept(session(true),listOf(example(.49)),.78)}
        assertEquals(0,t.model().activeOutputs)
        assertTrue(PoolExpertEvidence.extract(JSONObject().put("source","simulator")).isEmpty())
    }
}
