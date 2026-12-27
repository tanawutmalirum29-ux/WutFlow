package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ProfileTransferTest {
    private val group=CalibrationGroup("g-1","Plot",CalibrationGeometry.defaultQuad(),rows=1,columns=1,
        firstPlot=CalibrationPoint(500_000,500_000),cropChoice=CalibrationPoint(20_000,50_000),
        pathKind=CalibrationPathKind.MANUAL,path=listOf(
            CalibrationSample(CalibrationPoint(20_000,50_000),0),CalibrationSample(CalibrationPoint(500_000,500_000),700)))
    private val viewport=CalibrationViewport("v-1","Wide","1234-ref.png",1604,720,"zoom out",listOf(group))
    private val wheat=List(6){i->if(i==0)WheatTemplateSet("ready-old","growing-old","empty-old")else WheatTemplateSet()}
    private val binding=PortableBinding("ready-old","Ripe","Hay Day",.91,NormalizedRoi(.1,.2,.4,.4))
    private val profile=PortableProfile("Test transfer",CalibrationBook(listOf(viewport)),wheat,listOf(binding))

    @Test fun strictRoundTripPreservesViewportAndManualPath(){
        val encoded=PortableProfileJson.encode(profile)
        assertEquals(profile,PortableProfileJson.decode(encoded))
        val v=PortableProfileJson.decode(encoded)!!.calibration.viewports.single()
        assertEquals(1604,v.width);assertEquals(720,v.height);assertEquals("zoom out",v.zoomNote)
        assertEquals(group.path,v.groups.single().path)
        assertEquals("LANDSCAPE",PortableProfileImport.orientation(v.width,v.height))
    }
    @Test fun unsupportedVersionMalformedAndUnexpectedFieldsRejected(){
        val json=PortableProfileJson.encode(profile)
        assertNull(PortableProfileJson.decode(json+"garbage"))
        assertNull(PortableProfileJson.decode(json.replace("\"version\":1","\"version\":2")))
        assertNull(PortableProfileJson.decode(json.dropLast(1)+",\"secret\":\"abcd\"}"))
        assertNull(PortableProfileJson.decode("[".repeat(100)+"]".repeat(100)))
    }
    @Test fun metadataBoundsRejectUnexpectedAssignmentsAndBindings(){
        assertFalse(PortableProfileJson.valid(profile.copy(wheat=List(7){WheatTemplateSet()})))
        assertFalse(PortableProfileJson.valid(profile.copy(bindings=listOf(binding.copy(id="unreferenced")))))
        assertFalse(PortableProfileJson.valid(profile.copy(bindings=listOf(binding,binding))))
        assertFalse(PortableProfileJson.valid(profile.copy(wheat=null)))
        assertFalse(PortableProfileJson.valid(profile.copy(name="")))
    }
    @Test fun remapUsesOnlyExplicitAssetIdsAndPreservesGeometry(){
        var next=0
        val r=PortableProfileImport.remap(profile,CaptureTransferIds(mapOf("ready-old" to "new-template"),
            mapOf("1234-ref.png" to "new-reference.png"))){ "new-"+(++next) }
        val v=r.copied.viewports.single()
        assertNotEquals(viewport.id,v.id);assertNotEquals(group.id,v.groups[0].id)
        assertEquals("new-reference.png",v.referenceId)
        assertEquals(group.quad,v.groups[0].quad);assertEquals(group.path,v.groups[0].path)
        assertEquals("new-template",r.mappedWheat!![0].ready)
        assertNull(r.mappedWheat!![0].empty);assertEquals(setOf("growing-old","empty-old"),r.unresolvedTemplates)
        assertTrue(r.unresolvedReferences.isEmpty())
    }
    @Test fun metadataOnlyDoesNotInferMatchingLocalAssets(){
        val r=PortableProfileImport.remap(profile,CaptureTransferIds(emptyMap(),emptyMap()))
        assertNull(r.copied.viewports[0].referenceId)
        assertEquals(setOf("1234-ref.png"),r.unresolvedReferences)
        assertEquals(3,r.unresolvedTemplates.size)
        assertEquals(WheatTemplateSet(),r.mappedWheat!![0])
        assertEquals(viewport.width,r.copied.viewports[0].width)
    }
    @Test fun sameAspectButDifferentSizeStillRequiresRecalibration(){
        assertFalse(PortableProfileImport.dimensionsMatch(viewport,802,360))
        assertFalse(PortableProfileImport.dimensionsMatch(viewport,720,1604))
        assertTrue(PortableProfileImport.dimensionsMatch(viewport,1604,720))
        assertEquals("PORTRAIT",PortableProfileImport.orientation(720,1604))
    }
    @Test fun savedAssignmentCodecRoundTripAndRejectsMalformed(){
        val json=PortableProfileJson.assignmentsJson(wheat)
        assertEquals(wheat,PortableProfileJson.assignmentsDecode(json))
        assertNull(PortableProfileJson.assignmentsDecode("[]"))
        assertNull(PortableProfileJson.assignmentsDecode(json+"extra"))
    }
    private fun zip(vararg entries:Pair<String,ByteArray>):ByteArray{
        val buffer=ByteArrayOutputStream();ZipOutputStream(buffer).use{z->
            entries.forEach{(name,content)->z.putNextEntry(ZipEntry(name));z.write(content);z.closeEntry()}
        };return buffer.toByteArray()
    }
    @Test fun zipWhitelistRejectsTraversalAndUnexpectedFiles(){
        assertTrue(ProfileTransferZip.allowed("templates/00000000-0000-0000-0000-000000000001.png"))
        assertTrue(ProfileTransferZip.allowed("references/1234-00000000-0000-0000-0000-000000000002.png"))
        assertFalse(ProfileTransferZip.allowed("../profile.json"))
        assertFalse(ProfileTransferZip.allowed("templates/../../secret.png"))
        assertFalse(ProfileTransferZip.allowed("notes.txt"))
        assertThrows(IllegalArgumentException::class.java){
            ProfileTransferZip.readFiles(ByteArrayInputStream(zip("profile.json" to byteArrayOf(1),"assets.json" to byteArrayOf(1),"../evil.png" to byteArrayOf(2))))
        }
    }
    @Test fun zipRejectsExpansionOverEntryLimit(){
        val bytes=zip("profile.json" to byteArrayOf(1),"assets.json" to byteArrayOf(1),"templates/00000000-0000-0000-0000-000000000001.png" to ByteArray(1024*1024+1))
        assertThrows(IllegalArgumentException::class.java){ProfileTransferZip.readFiles(ByteArrayInputStream(bytes))}
    }
    @Test fun metadataOnlyArchiveRoundTripThroughRealAssetCodec(){
        val assets=CaptureTransferCodec.encode(emptyList(),emptyMap())
        val buffer=ByteArrayOutputStream()
        ProfileTransferZip.write(buffer,ProfileTransferZip.Archive(profile,assets))
        val decoded=ProfileTransferZip.read(ByteArrayInputStream(buffer.toByteArray()))
        assertEquals(profile,decoded.profile)
        assertTrue(CaptureTransferCodec.describe(decoded.assets).templateIds.isEmpty())
        assertTrue(CaptureTransferCodec.describe(decoded.assets).referenceIds.isEmpty())
    }
    @Test fun zipRequiresBothManifestsAndPreservesBytesInMemory(){
        assertThrows(IllegalArgumentException::class.java){
            ProfileTransferZip.readFiles(ByteArrayInputStream(zip("profile.json" to byteArrayOf(1))))
        }
        val raw=byteArrayOf(1,2,3)
        val files=ProfileTransferZip.readFiles(ByteArrayInputStream(zip("profile.json" to byteArrayOf(1),"assets.json" to byteArrayOf(2),"references/1234-00000000-0000-0000-0000-000000000002.png" to raw)))
        assertArrayEquals(raw,files["references/1234-00000000-0000-0000-0000-000000000002.png"])
    }
}
