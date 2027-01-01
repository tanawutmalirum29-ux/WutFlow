package com.wutflow.app.pool.bridge

import com.wutflow.app.pool.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WpRecordingExtensionTest {
    private val edits=PoolLiveEdits(PoolLiveLab(174,PoolCourse.baseline,PoolCourse.baseline,PoolExpertModel(),PullHistory(),null))
    private val work=ArrayDeque<Runnable>()
    private var local="IDLE"
    private var authorized=true
    private var dispatches=0
    private var stopped=false
    private var lastId:String?=null
    private val extension=WpRecordingExtension(object:WpLabExtension {
        override fun capabilities()=setOf("getBoard")
        override fun execute(command:WpCommand,snapshot:PoolPhysicsSnapshot,revision:Long)=WpReply("NOT_READY",revision)
        override fun stopRemote(session:String){stopped=true}
    },{work.addLast(it);true},{JSONObject().put("state",local)},{name,id->
        dispatches++;lastId=id
        local=when(name) {
            "startPracticeRecording" -> "RECORDING"
            "stopPracticeRecording" -> "OFFER_READY"
            "sendPracticeRecording" -> "UPLOADING"
            else -> error("command")
        }
        JSONObject().put("state",local).apply{if(local=="OFFER_READY")put("clipId","clip-1")}
    },{_,run->if(authorized){run();true}else false})
    private fun call(action:String,args:JSONObject=JSONObject(),id:String="req")=
        extension.execute(WpCommand("owner","device",id,action,0,System.currentTimeMillis()+25_000,args),edits.snapshot(),0)
    private fun drain(){while(work.isNotEmpty())work.removeFirst().run()}

    @Test fun startStopAndSendAreExplicitAndDeferred() {
        assertTrue(extension.capabilities().containsAll(WpRecordingExtension.commands))
        assertTrue(extension.capabilities().contains("getBoard"))
        call("getRecordingStatus");drain()
        assertEquals("IDLE",call("getRecordingStatus").data!!.getString("state"))
        val start=call("startPracticeRecording")
        assertTrue(start.data!!.getBoolean("pending"))
        assertEquals("IDLE",start.data!!.getString("state"))
        assertEquals(0,dispatches)
        assertEquals("BUSY",call("stopPracticeRecording").code)
        drain()
        assertEquals("RECORDING",call("getRecordingStatus").data!!.getString("state"))
        call("stopPracticeRecording");drain()
        val offered=call("getRecordingStatus").data!!
        assertEquals("OFFER_READY",offered.getString("state"))
        assertEquals("clip-1",offered.getString("clipId"))
        assertEquals(2,dispatches)
        call("sendPracticeRecording",JSONObject().put("clipId","clip-1"));drain()
        assertEquals("clip-1",lastId)
        assertEquals(3,dispatches)
        assertEquals("UPLOADING",call("getRecordingStatus").data!!.getString("state"))
    }
    @Test fun revokedQueuedRequestDoesNotRecordOrSend() {
        call("startPracticeRecording")
        extension.stopRemote("owner")
        drain()
        assertEquals(0,dispatches)
        assertEquals("IDLE",local)
        assertTrue(stopped)
    }
    @Test fun authorizationRecheckedBeforeMainThreadCommit() {
        call("sendPracticeRecording",JSONObject().put("clipId","clip-1"))
        authorized=false
        drain()
        assertEquals(0,dispatches)
        assertEquals("NOT_AUTHORIZED",call("getRecordingStatus").data!!.getString("reason"))
    }
    @Test fun strictArgumentsRejectArbitrarySourcesAndMissingSendId() {
        assertThrows(IllegalArgumentException::class.java) {
            call("startPracticeRecording",JSONObject().put("uri","content://private/arbitrary"))
        }
        assertThrows(IllegalArgumentException::class.java) { call("sendPracticeRecording") }
        assertThrows(IllegalArgumentException::class.java) {
            call("sendPracticeRecording",JSONObject().put("clipId","../../other"))
        }
        drain()
        assertEquals(0,dispatches)
    }
}
