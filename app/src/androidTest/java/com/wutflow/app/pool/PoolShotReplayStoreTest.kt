package com.wutflow.app.pool

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PoolShotReplayStoreTest {
    @Test fun privateSnapshotSurvivesRestartButNeverEntersStandardRecord() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="wp-replay-${UUID.randomUUID()}.db"
        val model=PoolCourse.baseline
        val d=Detection(Bounds(0,0,800,400),PoolPhysics.pockets,listOf(Reading(0,V(.4,.4),.025,.99)),
            Indicators(aimAngle=0.0,spin=V.ZERO,pull=.18),positionsOnly=true)
        val forecast=requireNotNull(PoolForecast.make(d,model,MeasuredLaunch(.6,6)))
        val record=PoolData.base("test",model,"observation",800,400,1000)
            .put("observations",PoolData.detection(d,800,400))
            .put("trajectories",JSONArray()).put("potted",JSONArray()).put("failed_cases","uncertain")
        val id=record.getString("id")
        record.put("wp_replay_private",forecast.replayInput.freeze(172,"test",900,id))
        try {
            PoolStore(context,name).use { store->
                assertEquals(0,store.replayIndex().length())
                store.saveObserved(record,linked=true,expertSession="fixture",updateLearning=false)
                assertFalse(record.has("wp_replay_private"))
                assertEquals(1,store.replayIndex().length())
            }
            PoolStore(context,name).use { store->
                val row=store.replayIndex().getJSONObject(0)
                assertTrue(row.getBoolean("has_snapshot"))
                assertEquals("fixture",row.getString("session_id"))
                assertEquals("PREDICTION_ONLY",store.replayShot(id)?.getString("status"))
                store.readableDatabase.rawQuery("SELECT payload FROM records WHERE id=?",arrayOf(id)).use { c->
                    assertTrue(c.moveToFirst())
                    assertFalse(JSONObject(c.getString(0)).has("wp_replay_private"))
                }
                assertNull(store.replayShot("missing"))
            }
        } finally { context.deleteDatabase(name) }
    }
}
