package com.wutflow.app.pool

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class PoolRemoteStoreTest {
    private fun verified(model:Model):PoolRelease.Verified {
        val key=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val data=model.json().toString().toByteArray()
        val manifest=JSONObject().put("game_id","pool").put("schema",1).put("kind","pool-physics-model")
            .put("version",model.version).put("min_app_version_code",52)
            .put("model",JSONObject().put("bytes",data.size).put("sha256",PoolRelease.digest(data)))
            .toString().toByteArray()
        val signature=Signature.getInstance("SHA256withECDSA").apply{initSign(key.private);update(manifest)}.sign()
        return PoolRelease.verify(model.version,manifest,signature,key.public.encoded,data,52)
    }
    @Test fun activationPersistsAndRollsBackWithoutChangingLocalRecords(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="pool-remote-update-test.db"
        context.deleteDatabase(name)
        try{
            val original=PoolCourse.baseline
            val candidate=verified(Model("1.0.1",Coefficients(2.24,.64,.82,.95,.12)))
            PoolStore(context,name).use{store->
                assertEquals(original,store.model())
                assertTrue(store.installOfficial(candidate))
                assertEquals(candidate.model,store.model())
                assertEquals("1.0.1",store.officialVersion())
                assertFalse(store.installOfficial(candidate))
                assertFalse(store.installOfficial(verified(Model("1.0.2",original.k))))
                assertEquals(0,store.progress().total)
            }
            PoolStore(context,name).use{store->
                assertEquals(candidate.model,store.model())
                assertTrue(store.rollback())
                assertEquals(original,store.model())
                assertEquals("1.0.0",store.officialVersion())
                // The signed version-to-hash binding survives explicit rollback.
                assertFalse(store.installOfficial(verified(Model("1.0.1",Coefficients(2.23,.64,.82,.95,.12)))))
                assertTrue(store.installOfficial(candidate))
            }
        } finally { context.deleteDatabase(name) }
    }
}
