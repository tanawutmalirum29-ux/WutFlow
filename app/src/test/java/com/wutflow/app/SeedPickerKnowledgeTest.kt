package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class SeedPickerKnowledgeTest {
    @Test fun onlyExactPickerClassesAreSupported(){
        val seed=Identity("review.seed_wheat","เมล็ดข้าวสาลี","Wheat seed","picker",Place.MENU)
        assertTrue(SeedPickerKnowledge.isLabel(seed))
        assertFalse(SeedPickerKnowledge.isLabel(seed.copy(id="crop.wheat")))
        assertFalse(SeedPickerKnowledge.isLabel(seed.copy(id="review.seed_unknown")))
        assertFalse(SeedPickerKnowledge.isLabel(seed.copy(kind=Place.PLOT)))
        assertFalse(SeedPickerKnowledge.isLabel(seed.copy(category="crop")))
        val inventory=seed.copy(id="review.inventory_wheat",category="inventory")
        assertTrue(InventoryKnowledge.isLabel(inventory))
        assertFalse(SeedPickerKnowledge.isLabel(inventory))
        assertFalse(InventoryKnowledge.isLabel(seed))
        assertFalse(InventoryKnowledge.isLabel(inventory.copy(id="review.inventory_unknown")))
        // A picker label cannot be returned by the farm scanner's evidence policy.
        val n=VectorIndex.rank(listOf(Candidate(seed,.99)),Thresholds(.85,.74,.07))
        assertNull(ScanEvidencePolicy.verify(ScanBox(10,10,80,80),n,Thresholds(.85,.74,.07)))
    }
}
