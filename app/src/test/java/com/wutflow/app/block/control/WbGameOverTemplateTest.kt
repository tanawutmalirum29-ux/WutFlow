package com.wutflow.app.block.control

import com.wutflow.app.block.model.WbModelFormat
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Fake template generated only for matcher tests, not an observed game UI. */
class WbGameOverTemplateTest {
    @Test fun signedPositiveTemplateExactScopeAndActualPixelMatch(){
        val w=200;val h=320
        val raw=IntArray(w*h){20}
        val l=40;val t=80;val r=100;val b=112
        for(y in t until b)for(x in l until r)raw[y*w+x]=if((x+y)%5==0)170 else 40
        val bytes=ByteArray((r-l)*(b-t)){i->raw[(t+i/(r-l))*w+l+i%(r-l)].toByte()}
        val hash="1".repeat(64);val geometry="2".repeat(64)
        val m=JSONObject().put("schema",1).put("kind","wb_game_over_template").put("runtime",1)
            .put("profile_id","fixture.block").put("game_package","fixture.block").put("source","real")
            .put("review_status","verified").put("review_attestation","actual_visible_evidence_reviewed")
            .put("evidence_sha256",hash).put("template_sha256",WbModelFormat.sha256(bytes))
            .put("geometry_sha256",geometry).put("width",w).put("height",h)
            .put("region",JSONObject().put("left",.2).put("top",.25).put("right",.5).put("bottom",.35))
            .put("max_mean_abs",0).put("max_diff_permille",0).toString().toByteArray()
        val k=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val sig=Signature.getInstance("SHA256withECDSA").run{initSign(k.private);update(m);sign()}
        val p=WbGameOverTemplatePackage(m,sig,bytes)
        assertNull(WbGameOverTemplate.verify(p,null,"fixture.block","fixture.block"))
        assertNull(WbGameOverTemplate.verify(p,k.public,"other.block","fixture.block"))
        val detector=WbGameOverTemplate.verify(p,k.public,"fixture.block","fixture.block")!!
        assertNotNull(detector.match(w,h,raw,hash,geometry)?.uiEvidencePng)
        assertNull(detector.match(w,h,raw,hash,hash))
        raw[t*w+l]=255
        assertNull(detector.match(w,h,raw,hash,geometry))
    }
}
