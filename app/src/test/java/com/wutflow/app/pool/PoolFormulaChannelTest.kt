package com.wutflow.app.pool

import java.security.KeyPairGenerator
import java.security.Signature
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolFormulaChannelTest {
    private fun baseline()=PoolCourse.baseline
    private fun values()=JSONObject().also { p->PoolParameter.writable.forEach{p.put(it.id,it.baseline)} }
    @Test fun localEditsStaySparseAndFollowNewGlobalValues() {
        val first=baseline()
        val local=PoolParameter.ROLL_DRAG.edit(first,.11)
        val edits=PoolFormulaChannel.deviceEdits(emptyMap(),first,local)
        assertEquals(mapOf("roll_drag" to .11),edits)
        val updated=PoolFormulaChannel.merge(first,mapOf("square_return" to .61,"roll_drag" to .09))
        val effective=PoolFormulaChannel.merge(updated,edits)
        assertEquals(.11,PoolParameter.ROLL_DRAG.value(effective),0.0)
        assertEquals(.61,PoolParameter.SQUARE_RETURN.value(effective),0.0)
        assertEquals(effective,parseModel(effective.json()))
    }
    @Test fun releaseCurveAndWireModelUseNewValues() {
        val m=PoolFormulaChannel.merge(baseline(),mapOf("release_25" to .79)).copy(formulaVersion="1.1.0")
        assertEquals(.79,PoolReleaseCurve.nominal(.25,m.dynamics),0.0)
        assertEquals(.77,PoolReleaseCurve.nominal(.25),0.0)
        assertEquals(m,parseModel(m.json()))
    }
    @Test fun authenticatedProfileRejectsTamperedOrUnknownData() {
        val version="1.0.0"
        val common=JSONObject().put("game_id","pool").put("schema",1).put("engine",PoolFormulaChannel.ENGINE).put("version",version)
        val payload=JSONObject(common.toString()).put("values",values()).toString().encodeToByteArray()
        val manifest=JSONObject(common.toString()).put("min_app_version_code",179)
            .put("payload",JSONObject().put("bytes",payload.size).put("sha256",PoolRelease.digest(payload))).toString().encodeToByteArray()
        val key=KeyPairGenerator.getInstance("EC").apply{initialize(256)}.generateKeyPair()
        val sig=Signature.getInstance("SHA256withECDSA").apply{initSign(key.private);update(manifest)}.sign()
        val pack=PoolFormulaChannel.verify(version,manifest,sig,key.public.encoded,payload,179)
        assertEquals(16,pack.values.size)
        assertEquals(version,pack.apply(baseline()).formulaVersion)
        assertThrows(IllegalArgumentException::class.java){ PoolFormulaChannel.values(values().put("unknown",1),true) }
        assertThrows(IllegalArgumentException::class.java){ PoolFormulaChannel.verify(version,manifest,sig,key.public.encoded,payload,178) }
        assertThrows(IllegalArgumentException::class.java){
            PoolFormulaChannel.verify(version,manifest,sig,key.public.encoded,payload.copyOf().apply{this[0]=0},179)
        }
    }
}
