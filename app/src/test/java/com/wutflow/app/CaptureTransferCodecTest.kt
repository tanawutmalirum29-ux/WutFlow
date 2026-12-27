package com.wutflow.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

class CaptureTransferCodecTest {
    private val sample="01234567-89ab-cdef-0123-456789abcdef.png"
    private val reference="1700000000000-12345678-89ab-cdef-0123-456789abcdef.png"
    private fun samplePath()="templates/$sample"
    private fun refPath()="references/$reference"
    private fun png(w:Int,h:Int,extraRaw:Int=0):ByteArray {
        val result=ByteArrayOutputStream()
        val out=DataOutputStream(result)
        out.write(byteArrayOf(137.toByte(),80,78,71,13,10,26,10))
        fun chunk(type:String,data:ByteArray) {
            val name=type.toByteArray(Charsets.US_ASCII)
            out.writeInt(data.size);out.write(name);out.write(data)
            out.writeInt(CRC32().apply { update(name);update(data) }.value.toInt())
        }
        val header=ByteArrayOutputStream()
        DataOutputStream(header).apply {
            writeInt(w);writeInt(h);write(byteArrayOf(8,2,0,0,0))
        }
        chunk("IHDR",header.toByteArray())
        val compressed=ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { zip ->
            repeat(h) { y ->
                zip.write(0)
                repeat(w) { x -> zip.write(byteArrayOf((x*5).toByte(),(y*11).toByte(),50)) }
            }
            if(extraRaw>0) zip.write(ByteArray(extraRaw))
        }
        chunk("IDAT",compressed.toByteArray())
        chunk("IEND",ByteArray(0))
        return result.toByteArray()
    }
    private fun sampleTemplate(profile:String="Hay Day")=CaptureTemplate("sample-id","ข้าว",profile,.95,
        NormalizedRoi.FULL,listOf(CaptureVariant(sample,100,100,NormalizedRoi(0.0,0.0,.2,.2))))
    private fun transfer()=CaptureTransferCodec.encode(listOf(sampleTemplate()),
        linkedMapOf(samplePath() to png(20,20),refPath() to png(24,20)))
    private fun modifiedImage(t:CaptureTransfer,path:String,image:ByteArray):CaptureTransfer {
        val root=JSONObject(t.metadata)
        root.getJSONObject("assets").getJSONObject(path).apply {
            put("size",image.size)
            put("sha256",MessageDigest.getInstance("SHA-256").digest(image).joinToString("") { "%02x".format(it.toInt() and 255) })
        }
        return CaptureTransfer(root.toString(),t.entries+(path to image))
    }
    @Test fun roundTripMetadataAndExplicitReferences() {
        val t=transfer()
        val restored=CaptureTransferCodec.decode(t.metadata,t.entries)!!
        val info=CaptureTransferCodec.describe(restored)
        assertEquals(setOf("sample-id"),info.templateIds)
        assertEquals(setOf(reference),info.referenceIds)
        assertEquals(24 to 20,info.referenceDimensions[reference])
        val p=CaptureTransferCodec.parse(restored)
        assertEquals(sampleTemplate(),p.templates.single())
    }
    @Test fun settingsOnlyAllowed() {
        val t=CaptureTransferCodec.encode(emptyList(),emptyMap())
        assertNotNull(CaptureTransferCodec.decode(t.metadata,t.entries))
        assertTrue(CaptureTransferCodec.describe(t).templateIds.isEmpty())
    }
    @Test fun rejectsUnknownMissingTraversalAndDebugImages() {
        val t=transfer()
        assertNull(CaptureTransferCodec.decode(t.metadata,t.entries-samplePath()))
        assertNull(CaptureTransferCodec.decode(t.metadata,t.entries+("templates/../foreign.png" to png(10,10))))
        val debug=reference.removeSuffix(".png")+"-debug.png"
        assertNull(CaptureTransferCodec.entryLimit("references/$debug"))
        assertNull(CaptureTransferCodec.entryLimit("references/../$reference"))
        assertNull(CaptureTransferCodec.decode(t.metadata,t.entries+("references/$debug" to png(24,20))))
    }
    @Test fun rejectsCorruptPngEvenWithMatchingAssetHash() {
        val t=transfer();val b=t.entries.getValue(samplePath()).copyOf()
        b[40]=(b[40].toInt() xor 1).toByte()
        val forged=modifiedImage(t,samplePath(),b)
        assertNull(CaptureTransferCodec.decode(forged.metadata,forged.entries))
    }
    @Test fun rejectsInflationBeyondDeclaredImageAndOversizedDimensions() {
        val t=transfer()
        val bomb=modifiedImage(t,samplePath(),png(20,20,12000))
        assertNull(CaptureTransferCodec.decode(bomb.metadata,bomb.entries))
        val oversized=modifiedImage(t,samplePath(),png(361,1))
        assertNull(CaptureTransferCodec.decode(oversized.metadata,oversized.entries))
    }
    @Test fun rejectsWrongHashAndGeometry() {
        val t=transfer()
        val wrong=JSONObject(t.metadata)
        wrong.getJSONObject("assets").getJSONObject(samplePath()).put("sha256","0".repeat(64))
        assertNull(CaptureTransferCodec.decode(wrong.toString(),t.entries))
        val crop=JSONObject(t.metadata)
        crop.getJSONArray("templates").getJSONObject(0).getJSONArray("variants").getJSONObject(0)
            .getJSONObject("crop").put("r",.5)
        assertNull(CaptureTransferCodec.decode(crop.toString(),t.entries))
    }
    @Test fun rejectsOversizedAndDeepMetadata() {
        assertNull(CaptureTransferCodec.decode(" ".repeat(CaptureTransferCodec.MAX_METADATA_BYTES+1),emptyMap()))
        assertNull(CaptureTransferCodec.decode("[".repeat(30)+"]".repeat(30),emptyMap()))
    }
    @Test fun referenceBoundsAndSourceFilenameAreStrict() {
        assertNotNull(CaptureTransferCodec.entryLimit(refPath()))
        assertNull(CaptureTransferCodec.entryLimit("references/camera.png"))
        assertNull(CaptureTransferCodec.entryLimit("templates/../$sample"))
        val t=transfer();val manifest=JSONObject(t.metadata)
        manifest.getJSONObject("assets").getJSONObject(refPath()).put("width",25)
        assertNull(CaptureTransferCodec.decode(manifest.toString(),t.entries))
    }
}
