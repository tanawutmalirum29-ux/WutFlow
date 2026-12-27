package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class VectorMemoryTest {
    private fun vec(index: Int) = FloatArray(1024).apply { this[index] = 1f }
    private val example = MemorySample(Identity.local(Place.COW_PEN),vec(3))

    @Test fun oneExampleCanTravelWithoutScreenCoordinates() {
        val pack = VectorMemory.pack(listOf(example))
        val text = String(pack)
        assertFalse(text.contains("worldGrid"))
        assertFalse(text.contains("anchor_id"))
        val fresh = VectorMemory.read(pack.inputStream())
        val options = VectorMemory.nearest(fresh) { vec(3) }
        assertEquals(Place.COW_PEN, SmartSelection.decide(options,null,emptyList()).selected?.kind)
        assertTrue(VectorMemory.nearest(fresh) { vec(27) }.isEmpty())
    }

    @Test fun similarLabelsAreSuggestionsOnly() {
        val duplicate = example.copy(label=Identity.local(Place.CHICKEN_PEN))
        val candidates = VectorMemory.nearest(listOf(example,duplicate)) { vec(3) }
        assertEquals(2,candidates.size)
        assertNull(SmartSelection.decide(candidates,null,emptyList()).selected)
    }

    @Test fun differentFeatureSpaceCannotBeMixed() {
        val broken = String(VectorMemory.pack(listOf(example))).replace(BuildConfig.EMBEDDER_SHA,"another")
        assertTrue(runCatching { VectorMemory.read(broken.byteInputStream()) }.isFailure)
        assertTrue(runCatching { VectorMemory.unit(FloatArray(1024)) }.isFailure)
    }
}