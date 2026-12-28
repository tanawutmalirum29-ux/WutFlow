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
    @Test fun earlierFarmTrainingIsAlsoBundled() {
        val farm = BundledBakeryKnowledge.readFarm(key) {
            File("src/main/assets",BundledBakeryKnowledge.FARM_ASSET).inputStream()
        }
        val combined = BundledBakeryKnowledge.read(key) { asset.inputStream() } + farm
        assertEquals(43,combined.size)
        assertEquals(22,combined.map { it.label.id }.distinct().size)
        assertEquals(setOf("crop.wheat","crop.tomato"),farm.filter { it.label.state=="ripe" }.map { it.label.id }.toSet())
        val index=VectorIndex(key,combined,Thresholds(.90,.75,.02))
        for(sample in combined) assertEquals(sample.label.id,index.search(key,sample.vector).choices.first().label.id)
    }
    @Test fun additionalReviewedOcclusionPackIsVerifiedAndContainsOnlyKnownTypes() {
        val pack=File("src/main/assets",BundledBakeryKnowledge.OCCLUSION_ASSET)
        val samples=BundledBakeryKnowledge.readOcclusion(key){pack.inputStream()}
        val old=BundledBakeryKnowledge.read(key){asset.inputStream()} +
            BundledBakeryKnowledge.readFarm(key){File("src/main/assets",BundledBakeryKnowledge.FARM_ASSET).inputStream()}
        assertEquals(143,(old+samples).size)
        assertEquals(old.map { it.label.id }.toSet(),samples.map { it.label.id }.toSet())
        assertTrue(samples.none { it.label.state=="preview" })
        val broken=pack.readBytes().also { it[0]=(it[0].toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            BundledBakeryKnowledge.readOcclusion(key){broken.inputStream()}
        }
    }
    @Test fun incompatibleModelAndTamperedAssetCannotBeUsed() {
        assertTrue(BundledBakeryKnowledge.read(key.copy(version="2.0.0")) { error("Must not open the pack") }.isEmpty())
        val broken=asset.readBytes().also { it[0]=(it[0].toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            BundledBakeryKnowledge.read(key) { broken.inputStream() }
        }
    }

    @Test fun additionalCropBedAndSiloTrainingIsAvailableOffline() {
        val pack=File("src/main/assets",BundledBakeryKnowledge.FIELD_ASSET)
        val field=BundledBakeryKnowledge.readField(key){pack.inputStream()}
        assertEquals(80,field.size)
        assertEquals(setOf("crop.field_empty","crop.wheat","crop.tomato","building.silo"),field.map{it.label.id}.toSet())
        assertTrue(field.any{it.label.id=="crop.field_empty" && it.label.state=="empty"})
        val checksumModified=pack.readBytes().also{it[0]=(it[0].toInt() xor 1).toByte()}
        assertThrows(IllegalArgumentException::class.java){BundledBakeryKnowledge.readField(key){checksumModified.inputStream()}}
    }
}
