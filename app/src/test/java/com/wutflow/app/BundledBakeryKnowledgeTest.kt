package com.wutflow.app

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class BundledBakeryKnowledgeTest {
    private val key = ModelKey.parse(JSONObject(File("../wutflow-vision/releases/1.1.0/manifest.json").readText()).getJSONObject("model"))
    private val asset = File("src/main/assets",BundledBakeryKnowledge.ASSET)
    @Test fun packageContainsReviewedKnowledgeAndWorksOffline() {
        val samples = BundledBakeryKnowledge.read(key) { asset.inputStream() }
        assertEquals(30,samples.size)
        assertEquals(setOf("machine.bakery","product.bread","product.cornbread","product.cookie",
            "product.raspberry_muffin","product.blackberry_muffin","product.pizza","product.potato_bread",
            "product.seafood_pizza","product.blueberry_muffin"),samples.map { it.label.id }.toSet())
        val index = VectorIndex(key,samples,Thresholds(.90,.75,.02))
        // Exact examples must appear as the top label; near-identical competing types may abstain.
        for (sample in samples) {
            assertEquals(sample.label.id,index.search(key,sample.vector).choices.first().label.id)
        }
    }
    @Test fun incompatibleModelAndTamperedAssetCannotBeUsed() {
        assertTrue(BundledBakeryKnowledge.read(key.copy(version="2.0.0")) { error("Must not open the pack") }.isEmpty())
        val broken=asset.readBytes().also { it[0]=(it[0].toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            BundledBakeryKnowledge.read(key) { broken.inputStream() }
        }
    }
}
