package com.wutflow.app.gardens

import org.junit.Assert.*
import org.junit.Test

class WgKnowledgeTest {
    @Test fun confirmedOutcomesChangeOnlyTheRelevantTargetWeight() {
        val knowledge = WgKnowledge()
        repeat(2) { knowledge.record("apple", setOf("box"), true) }
        assertEquals(0, knowledge.score("apple", setOf("box")))
        repeat(8) { knowledge.record("apple", setOf("box"), true) }
        assertTrue(knowledge.score("apple", setOf("box")) > 0)
        assertEquals(0, knowledge.score("apple", setOf("leaf")))
        repeat(10) { knowledge.record("pear", setOf("box"), false) }
        assertTrue(knowledge.score("pear", setOf("box")) < 0)
    }
    @Test fun persistsBoundedAndRejectsUntrustedOrBrokenSnapshots() {
        val original = WgKnowledge()
        repeat(300) { original.record("apple", setOf("box"), it % 2 == 0) }
        val restored = WgKnowledge()
        assertTrue(restored.restore(original.serialize()))
        assertEquals(original.score("apple", setOf("box")), restored.score("apple", setOf("box")))
        val stable = restored.serialize()
        assertFalse(restored.restore("WGK1\nunknown:thing\t9\t2\n"))
        assertEquals(stable, restored.serialize())
        repeat(400) { original.record("thing$it", setOf("box"), true) }
        assertTrue(original.serialize().lineSequence().count() <= 258)
    }
}
