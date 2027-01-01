package com.wutflow.app.block.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Synthetic test-only signed fixture, no actual corpus is created/promoted. */
class WbSignedCorpusTest {
    private val keys=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
    private fun hash(n:Int)=n.toString(16).padStart(64,'0')
    private fun hex(n:Long)=java.lang.Long.toUnsignedString(n,16).padStart(16,'0')
    private fun reviewed(n:Int)=JSONObject().put("session_id","fixture-$n").put("evidence_sha256",hash(n))
        .put("source","real").put("review_status","verified").put("review_attestation","actual_visible_evidence_reviewed")
    private fun packageOf(legalGameOver:Boolean=false):WbCorpusPackage{
        val profile="fixture.block"
        val registry=JSONArray(listOf("1","11").mapIndexed{i,m->
            JSONObject().put("id",WbModelFormat.sha256((profile+"\u0000"+m).toByteArray()))
                .put("mask",m).put("evidence_sha256",hash(i+10)).put("review_provenance","user_tap_on_game_overlay")
        })
        val row=254L;val col=(0x0101010101010101L and 1L.inv())
        val rules=JSONArray(listOf(0L,row,col,row or col).mapIndexed{i,b->
            reviewed(i+1).put("before",hex(b)).put("after",hex(if(i==0)1L else 0L)).put("mask","1")
                .put("x",0).put("y",0).put("row_mask",if(i==1||i==3)1 else 0).put("col_mask",if(i==2||i==3)1 else 0)
        })
        val refill=JSONArray().put(reviewed(5).put("before_remaining",JSONArray()).put("after_masks",JSONArray(listOf("1","1","11"))))
        val end=JSONArray().put(reviewed(6).put("board",if(legalGameOver)hex(0L) else "aa55aa55aa55aa55")
            .put("remaining_masks",JSONArray(listOf("11"))))
        val counts=JSONObject().put("confirmed_shapes",2).put("real_sessions",2).put("train_sessions",1)
            .put("heldout_sessions",1).put("rule_evidence_count",4).put("refill_evidence_count",1).put("game_over_evidence_count",1)
        val m=JSONObject().put("schema",1).put("kind","wb_verified_corpus").put("profile_id",profile)
            .put("validation_status","verified").put("runtime",1).put("dataset_sha256",hash(20))
            .put("registry_sha256",hash(21)).put("rule_sha256",hash(22)).put("registry",registry)
            .put("rule_evidence",rules).put("refill_verified",true).put("game_over_verified",true)
            .put("refill_evidence",refill).put("game_over_evidence",end).put("counts",counts)
        val bytes=m.toString().toByteArray()
        val signature=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(bytes);sign()}
        return WbCorpusPackage(bytes,signature)
    }
    @Test fun actualProofSchemaAndNoUnsignedOrIncompatibleActivation(){
        val p=packageOf();val verifier=WbCorpusVerifier(keys.public)
        val checked=verifier.verify(p,"fixture.block",setOf("1"))
        assertTrue(checked.result.report.ready)
        assertEquals(setOf("1","11"),checked.masks)
        assertEquals(hash(20),checked.compatibility.datasetSha256)
        assertTrue(runCatching{verifier.verify(p,"fixture.block",setOf("111"))}.isFailure)
        assertTrue(runCatching{verifier.verify(packageOf(true),"fixture.block",emptySet())}.isFailure)
        assertTrue(runCatching{WbCorpusVerifier(null).verify(p,"fixture.block",emptySet())}.isFailure)
        val bad=p.manifest.copyOf().apply{this[lastIndex]=(last().toInt() xor 1).toByte()}
        assertTrue(runCatching{verifier.verify(WbCorpusPackage(bad,p.signature),"fixture.block",emptySet())}.isFailure)
    }
}
