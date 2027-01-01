package com.wutflow.app.pool.bridge

import com.wutflow.app.pool.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WpCombinedLabTest {
    private fun edits()=PoolLiveEdits(PoolLiveLab(173,PoolCourse.baseline,PoolCourse.baseline,PoolExpertModel(),PullHistory(),null))
    private fun command(action:String,revision:Long,args:JSONObject=JSONObject(),request:String="req")=
        WpCommand("paired","peer",request,action,revision,System.currentTimeMillis()+25_000,args)
    @Test fun remoteAndLocalEditsUseSameRevisionAndUndo() {
        val edits=edits()
        var changed=0
        var saved:PoolPhysicsProfile?=null
        val controller=PoolLabCommandController(edits.lab,{ saved=it;edits.saved(it) },null,edits::setAll,edits::reset,{changed++})
        val r=edits.revision()
        val values=JSONObject().put("parameters",JSONObject().put("drag",.76))
        assertEquals("OK",controller.execute(command("setParameters",r,values)).code)
        assertEquals(.76,edits.snapshot().model.k.drag,0.0)
        assertTrue(edits.canUndo)
        assertEquals("STALE_REVISION",controller.execute(command("setParameters",r,values)).code)
        edits.undo()
        assertEquals(.59,edits.snapshot().model.k.drag,0.0)
        edits.redo()
        assertEquals("OK",controller.execute(command("saveExperiment",edits.revision())).code)
        assertEquals(.76,saved!!.model.k.drag,0.0)
        assertTrue(edits.hasSaved)
        assertEquals("OK",controller.execute(command("resetExperiment",edits.revision())).code)
        assertEquals(.59,edits.snapshot().model.k.drag,0.0)
        assertEquals(3,changed)
    }
    @Test fun realPreviewAndReplayRemainNotReadyUntilActualResult() {
        val edits=edits()
        val ready=java.util.concurrent.CountDownLatch(1)
        val start=java.util.concurrent.CountDownLatch(1)
        var sawProfile:PoolPhysicsProfile?=null
        val extension=WpCombinedLabExtension(edits,{null},{null},{},{JSONArray()},{id,p->
            sawProfile=p;start.countDown();ready.await()
            JSONObject().put("shot_id",id).put("status","PREDICTION_ONLY").put("frame_id","elapsed:100").put("input_sha256","fixture-digest")
        })
        try {
            val controller=PoolLabCommandController(edits.lab,{},extension,edits::setAll,edits::reset)
            val r=edits.revision()
            val args=JSONObject().put("shotId","s1")
            assertEquals("NOT_READY",controller.execute(command("preview",r)).code)
            assertEquals("NOT_READY",controller.execute(command("freezeSnapshot",r)).code)
            assertEquals("NOT_READY",controller.execute(command("replayShot",r,args)).code)
            assertTrue(start.await(2,java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("NOT_READY",controller.execute(command("getComparison",r,args)).code)
            assertEquals("BUSY",controller.execute(command("replayShot",r,args)).code)
            ready.countDown()
            val deadline=System.nanoTime()+2_000_000_000
            var response=controller.execute(command("getComparison",r,args))
            while(response.code=="NOT_READY"&&System.nanoTime()<deadline) {
                Thread.sleep(5);response=controller.execute(command("getComparison",r,args))
            }
            assertEquals("OK",response.code)
            assertEquals("PREDICTION_ONLY",response.data!!.getString("status"))
            assertEquals("elapsed:100",response.json().getString("frameId"))
            assertEquals("fixture-digest",response.json().getString("snapshotId"))
            assertEquals(edits.snapshot().profile.digest,sawProfile!!.digest)
            edits.set("drag",.75)
            assertEquals("NOT_READY",controller.execute(command("getComparison",edits.revision(),args)).code)
            controller.stopRemote("paired")
        } finally {ready.countDown();extension.close()}
    }
}
