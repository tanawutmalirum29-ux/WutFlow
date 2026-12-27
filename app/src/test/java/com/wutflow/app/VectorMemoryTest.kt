package com.wutflow.app

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VectorMemoryTest {
    private val model = ModelKey("mobilenetv3-small","1.0.0","a".repeat(64),PREPROCESS,DIM)
    private val limits = Thresholds(.85,.66,.07)
    private val a = Identity.local(Place.COW_PEN)
    private val b = Identity.local(Place.PEN)
    private val c = Identity.local(Place.BARN)
    private val d = Identity.local(Place.TREE)
    private val unit = FloatArray(DIM).apply { this[0] = 1f }
    private val sample = VectorSample(a,unit,.7)
    private fun rank(vararg pairs: Pair<Identity,Double>) =
        VectorIndex.rank(pairs.map { Candidate(it.first,it.second) },limits)

    @Test fun oneShotAndModelIsolation() {
        val index = VectorIndex(model,listOf(sample),limits)
        assertEquals(a,index.search(model,unit).best)
        assertTrue(index.search(model,FloatArray(DIM).apply { this[1] = 1f }).choices.isEmpty())
        for (wrong in listOf(model.copy(version="1.1.0"),model.copy(checksum="b".repeat(64))))
            assertThrows(IllegalArgumentException::class.java) { index.search(wrong,unit) }
        assertThrows(IllegalArgumentException::class.java) { model.copy(preprocessing="rgb-v2") }
        assertThrows(IllegalArgumentException::class.java) { model.copy(dimension=1000) }
        assertThrows(IllegalArgumentException::class.java) { sample.copy(vector=FloatArray(DIM)) }
        assertThrows(IllegalArgumentException::class.java) { sample.copy(vector=FloatArray(DIM){ Float.NaN }) }
    }

    @Test fun distinctClassesCompeteNotIndividualPhotos() {
        assertEquals(a,rank(a to .96,a to .95,b to .79).best)
        assertNull(rank(a to .96,b to .94).best)
        val medium = rank(d to .60,c to .70,b to .71,a to .75)
        assertNull(medium.best)
        assertEquals(listOf(a,b,c),medium.choices.map { it.label })
        assertTrue(rank(a to .59).choices.isEmpty())
    }

    @Test fun obviousBlurAndSharpEdges() {
        assertEquals(0.0,HarvestFrame(64,64,IntArray(4096)).sharpness(),0.0)
        assertEquals(1.0,HarvestFrame(64,64,IntArray(4096) { if (it%2==0) 0 else 0xffffff }).sharpness(),.001)
    }

    private fun archive() = ByteArrayOutputStream().also { Knowledge.write(it,model,listOf(sample)) }.toByteArray()

    @Test fun minimalExportAndChecksum() {
        val bytes = archive()
        assertArrayEquals(unit,Knowledge.read(bytes.inputStream(),model).single().vector,0f)
        val files = mutableMapOf<String,ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val name = zip.nextEntry?.name ?: break
                files[name] = zip.readBytes()
            }
        }
        assertEquals(setOf("manifest.json","objects.json","labels.json","embeddings.bin"),files.keys)
        for ((name,file) in files) if (name.endsWith("json")) {
            for (field in listOf("grid","path","instance","anchor","username","zoom","history","created"))
                assertFalse(file.decodeToString().contains(field))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Knowledge.read(bytes.inputStream(),model.copy(version="2.0.0"))
        }
        files.getValue("embeddings.bin")[0] = 1
        val corrupted = ByteArrayOutputStream()
        ZipOutputStream(corrupted).use { zip ->
            for ((name,data) in files) { zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() }
        }
        assertThrows(IllegalArgumentException::class.java) { Knowledge.read(corrupted.toByteArray().inputStream(),model) }
        assertThrows(IllegalArgumentException::class.java) { Knowledge.write(ByteArrayOutputStream(),model,listOf(sample,sample)) }
    }

    @Test fun releasesAndSignedInventory() {
        assertTrue(VisionReleases.newer("1.10.0","1.9.8"))
        assertFalse(VisionReleases.newer("1.2.1","1.3.1"))
        assertThrows(IllegalArgumentException::class.java) { VisionReleases.newer("../x","1.3.1") }
        val dir = File("../wutflow-vision/releases/1.0.0")
        val manifest = JSONObject(File(dir,"manifest.json").readText())
        val files = manifest.getJSONObject("files").keys().asSequence().associateWith { File(dir,it).readBytes() }
        Knowledge.checkFiles(manifest,files)
        assertEquals(16,Knowledge.decode(manifest,files).labels.size)
        assertTrue(Knowledge.decode(manifest,files).samples.isEmpty())
        assertEquals(files.getValue("model.tflite").sha256(),ModelKey.parse(manifest.getJSONObject("model")).checksum)
    }
}
