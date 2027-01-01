package com.wutflow.app.pool

import com.wutflow.app.VideoInbox
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolReceiptTest {
    @Test fun ordinaryWpScreenHasStableRetryKeyWithoutChangingOtherGames() {
        val session=JSONObject().put("source","screen").put("session_id","sample")
        val event=JSONObject().put("type","pool_screen").put("data",session)
        val settings=JSONObject().put("game_id","pool").put("mode","POOL_REPLAY")
        val root=JSONObject().put("settings",settings).put("events",org.json.JSONArray().put(event))
        val original=root.toString()
        assertEquals(original.studyHash(),VideoInbox.screenKey(original))
        session.put("session_id","second")
        assertNotEquals(VideoInbox.screenKey(original),VideoInbox.screenKey(root.toString()))
        settings.put("game_id","hayday")
        assertNull(VideoInbox.screenKey(root.toString()))
    }
    @Test fun onlyMatchingFinalReceiptConfirmsBothFiles() {
        val receipt=JSONObject().put("state","queued").put("accepted",true).put("id","job")
            .put("sha256","movie").put("trace_sha256","trace").put("bytes",312L)
        fun verified(r:JSONObject)=VideoInbox.replayStored(r,"job","movie",312L,"trace")
        assertFalse(verified(receipt))
        assertFalse(verified(receipt.put("state","cleanup")))
        assertTrue(verified(receipt.put("state","stored")))
        for ((key,value) in mapOf("state" to "uploaded","accepted" to false,"bytes" to 313L,
            "id" to "other","trace_sha256" to "other","sha256" to "other")) {
            assertThrows(IllegalStateException::class.java) { verified(JSONObject(receipt.toString()).put(key,value)) }
        }
    }
}
