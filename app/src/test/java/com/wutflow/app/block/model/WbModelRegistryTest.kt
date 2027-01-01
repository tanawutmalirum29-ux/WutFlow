package com.wutflow.app.block.model

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Test-only generated signing key, no production approval or model exists. */
class WbModelRegistryTest {
    private val keys:KeyPair=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
    private val hash="a".repeat(64)
    private val compat=WbModelCompatibility("test.block",hash,"b".repeat(64))
    private fun sign(bytes:ByteArray)=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(bytes);sign()}
    private fun pkg(v:Int,status:String="production",weight:Int=12,profile:String=compat.profileId):WbModelPackage{
        val w=JSONObject().put("schema",1).put("model_type",WbModelFormat.TYPE)
            .put("weights",JSONObject(WbModelFormat.baselineWeights+("empty_cells" to weight))).toString().toByteArray()
        val m=JSONObject().put("schema",1).put("kind",WbModelFormat.KIND).put("model_type",WbModelFormat.TYPE)
            .put("model_id","test-artifact").put("model_version",v).put("runtime_min",1).put("runtime_max",1)
            .put("profile_id",profile).put("rule_sha256",compat.ruleSha256).put("registry_sha256",compat.registrySha256)
            .put("dataset_sha256",hash).put("benchmark_sha256",hash).put("weights_sha256",WbModelFormat.sha256(w))
            .put("weights_bytes",w.size).put("status",status).put("approval_id","fixture-only").toString().toByteArray()
        return WbModelPackage(m,sign(m),w)
    }
    @Test fun signatureIntegrityCompatibilityAndCandidateRefused(){
        val verify=WbModelVerifier(keys.public);val p=pkg(1)
        assertEquals(12,verify.verify(p,compat).weights["empty_cells"])
        assertTrue(runCatching{verify.verify(pkg(2,"candidate"),compat)}.isFailure)
        assertTrue(runCatching{verify.verify(pkg(2,weight=10001),compat)}.isFailure)
        assertTrue(runCatching{verify.verify(pkg(2,profile="wrong.profile"),compat)}.isFailure)
        assertTrue(runCatching{verify.verify(p,compat.copy(registrySha256=hash))}.isFailure)
        val tampered=p.weights.copyOf().apply{this[lastIndex]=(this.last().toInt() xor 1).toByte()}
        assertTrue(runCatching{verify.verify(WbModelPackage(p.manifest,p.signature,tampered),compat)}.isFailure)
        assertTrue(runCatching{WbModelVerifier(null).verify(p,compat)}.isFailure)
    }
    @Test fun atomicRollbackVersionFloorAndCorruption(){
        val dir=java.nio.file.Files.createTempDirectory("wb-model-fixture").toFile()
        try{
            val file=File(dir,"state")
            val registry=WbModelRegistry(file,WbModelVerifier(keys.public))
            assertNull(registry.active(compat))
            assertTrue(registry.install(pkg(1),compat) is WbModelRegistry.InstallResult.Installed)
            assertTrue(registry.install(pkg(2,weight=15),compat) is WbModelRegistry.InstallResult.Installed)
            val reopened=WbModelRegistry(file,WbModelVerifier(keys.public))
            assertEquals(2,reopened.active(compat)?.manifest?.version)
            assertEquals(1,reopened.rollback(compat)?.manifest?.version)
            assertTrue(reopened.install(pkg(2),compat) is WbModelRegistry.InstallResult.Rejected)
            assertTrue(reopened.install(pkg(3,"candidate"),compat) is WbModelRegistry.InstallResult.Rejected)
            assertEquals(1,reopened.active(compat)?.manifest?.version)
            assertTrue(reopened.install(pkg(3),compat) is WbModelRegistry.InstallResult.Installed)
            file.writeBytes(byteArrayOf(0,1,2))
            assertNull(reopened.active(compat))
            assertTrue(reopened.install(pkg(4),compat) is WbModelRegistry.InstallResult.Rejected)
        }finally{dir.deleteRecursively()}
    }
    @Test fun gateZipExactMembersNoTraversalOrDuplicate(){
        fun zip(names:List<String>):ByteArray=ByteArrayOutputStream().also{b->ZipOutputStream(b).use{z->
            for(name in names){z.putNextEntry(ZipEntry(name));z.write(byteArrayOf(1,2));z.closeEntry()}
        }}.toByteArray()
        assertNotNull(WbFieldGatePackage.readZip(zip(listOf("manifest.json","manifest.sig","scene.json")).inputStream()))
        assertNull(WbFieldGatePackage.readZip(zip(listOf("manifest.json","manifest.sig","../scene.json")).inputStream()))
        assertNull(WbFieldGatePackage.readZip(zip(listOf("manifest.json","manifest.sig")).inputStream()))
    }
}
