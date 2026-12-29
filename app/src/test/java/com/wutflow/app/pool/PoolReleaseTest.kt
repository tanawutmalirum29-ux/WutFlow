package com.wutflow.app.pool

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolReleaseTest {
    // Test-only keypair generated in memory. The production public pin is unchanged.
    private val keys=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
    private val candidate=Model("1.0.1",Coefficients(2.2,.59,.78,.91,.095)).json().toString().toByteArray()
    private fun manifest(data:ByteArray=candidate,game:String="pool",code:Int=52,version:String="1.0.1") =
        JSONObject().put("game_id",game).put("schema",1).put("kind","pool-physics-model")
            .put("version",version).put("min_app_version_code",code)
            .put("model",JSONObject().put("sha256",PoolRelease.digest(data)).put("bytes",data.size))
            .toString().toByteArray()
    private fun sign(data:ByteArray)=Signature.getInstance("SHA256withECDSA").apply{
        initSign(keys.private);update(data)
    }.sign()
    private fun verify(data:ByteArray=manifest(),signature:ByteArray=sign(data),model:ByteArray=candidate,app:Int=52,
                       version:String="1.0.1",key:ByteArray=keys.public.encoded) =
        PoolRelease.verify(version,data,signature,key,model,app)
    private fun rejected(block:()->Unit){assertTrue(runCatching(block).isFailure)}
    @Test fun authenticPackageCanLoadButDoesNotSkipQualityGate(){
        val valid=verify()
        assertEquals("1.0.1",valid.model.version)
        assertEquals(PoolRelease.digest(candidate),valid.sha256)
        assertNull(PoolLearning.approve(PoolCourse.baseline,Model("1.0.1",PoolCourse.baseline.k)))
    }
    @Test fun rejectSignatureDigestScopeCodeAndVersionMismatch(){
        val data=manifest()
        rejected{verify(signature=sign(data).also{it[4]=(it[4].toInt() xor 1).toByte()})}
        rejected{verify(model=candidate+byteArrayOf(32))}
        rejected{verify(data=manifest(game="hayday"))}
        rejected{verify(app=51)}
        rejected{verify(version="1.0.0")}
        rejected{verify(data=manifest(version="1.0.2"),version="1.0.2")}
        rejected{verify(data=manifest(code=53))}
        val unknown=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        rejected{verify(key=unknown.public.encoded)}
    }
    @Test fun compatibleChannelAndNumericOrdering(){
        val index=JSONObject().put("game_id","pool").put("schema",1).put("version","1.10.0")
            .put("min_app_version_code",52)
        assertEquals("1.10.0",PoolRelease.discover(index.toString().toByteArray(),52))
        assertTrue(PoolRelease.newer("1.10.0","1.9.9"))
        assertFalse(PoolRelease.newer("1.0.0","1.0.0"))
        assertFalse(PoolRelease.newer("1.0.0","1.0.1"))
        rejected{PoolRelease.discover(index.put("game_id","hayday").toString().toByteArray(),52)}
        rejected{PoolRelease.discover(index.put("game_id","pool").toString().toByteArray(),51)}
    }
}
