package com.wutflow.app.pool.bridge

import com.wutflow.app.pool.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class WpCommandBridgeTest {
    private var now=100_000L
    private var elapsed=0L
    private val base=PoolCourse.baseline
    private val lab=PoolLiveLab(172,base,base,PoolExpertModel(),PullHistory(),null)
    private var saved:JSONObject?=null
    private val controller=PoolLabCommandController(lab,{saved=it.saveAgainst(lab.active)})
    private var installed:WpLabController?=controller
    private val bridge=WpCommandBridge({now},{elapsed},{installed},{PoolLabCommandController.schema()})
    private var grant=bridge.grant("session-1","device-1",WpScope.EXPERIMENT)
    private fun raw(action:String,request:String="r1",revision:Long=lab.commandRevision(),args:JSONObject=JSONObject(),
                    game:String="pool",expires:Long=now+1000)=JSONObject()
        .put("version",1).put("gameId",game).put("sessionId","session-1").put("deviceId","device-1")
        .put("requestId",request).put("command",action).put("expectedRevision",revision).put("expiryMs",expires).put("args",args).toString()
    private fun send(raw:String,lease:Boolean=true,generation:Long=grant.generation)=bridge.execute(WpCommand.parse(raw),lease,generation)
    private fun edits(vararg pairs:Pair<String,Any>)=JSONObject().put("parameters",JSONObject().apply{pairs.forEach{put(it.first,it.second)}})

    @Test fun strictJsonAndWrongGame() {
        val valid=raw("getProfile")
        for(bad in listOf(valid+"{}",valid.replace("\"version\":1","\"version\":1,\"version\":1"),
            valid.replace("\"version\":1","version:1"),valid.replace("\"version\":1","\"version\":1.0"),
            valid.replace("\"args\":{}","\"args\":{\"x\":NaN}"),"{",valid.replace("\"args\":{}","\"args\":{\"x\":01}"))){
            assertThrows(Exception::class.java){WpCommand.parse(bad)}
        }
        assertEquals("WRONG_GAME",assertThrows(WpFailure::class.java){WpCommand.parse(raw("getProfile",game="hayday"))}.code)
        assertEquals("UNSUPPORTED",assertThrows(WpFailure::class.java){WpCommand.parse(raw("shell"))}.code)
        assertEquals("UNSUPPORTED_VERSION",assertThrows(WpFailure::class.java){WpCommand.parse(valid.replace("\"version\":1","\"version\":2"))}.code)
    }

    @Test fun callerIdentityMustMatchExactPackageAndCertificate() {
        assertTrue(WpCaller.allowed(listOf(WpCaller.PACKAGE),listOf(WpCaller.CERT)))
        assertFalse(WpCaller.allowed(listOf("other.app"),listOf(WpCaller.CERT)))
        assertFalse(WpCaller.allowed(listOf(WpCaller.PACKAGE),listOf("wrong")))
        assertFalse(WpCaller.allowed(listOf(WpCaller.PACKAGE,"shared.uid"),listOf(WpCaller.CERT)))
        assertFalse(WpCaller.allowed(listOf(WpCaller.PACKAGE),listOf(WpCaller.CERT,"other")))
    }

    @Test fun permissionReadOnlyDisconnectReconnectAndRevocation() {
        val read=raw("getProfile")
        assertEquals("NOT_AUTHORIZED",send(read,false).code)
        assertEquals("OK",send(read).code)
        assertEquals("NOT_AUTHORIZED",send(raw("getProfile","r2"),false).code)
        assertEquals("DUPLICATE_REQUEST",send(read).code)
        assertEquals("OK",send(raw("getProfile","r2")).code)
        val previous=grant.generation
        grant=bridge.grant("session-1","device-1",WpScope.READ)
        assertEquals("NOT_AUTHORIZED",send(raw("getProfile","a"),generation=previous).code)
        assertEquals("READ_ONLY",send(raw("setParameters","b",args=edits("speed" to 2.2))).code)
        assertEquals("OK",send(raw("stop","c",-1)).code)
        assertEquals("NOT_AUTHORIZED",send(raw("getProfile","d")).code)
        grant=bridge.grant("session-1","device-1",WpScope.READ)
        elapsed=30*60_000L
        assertEquals("NOT_AUTHORIZED",send(raw("getProfile","e")).code)
    }

    @Test fun expiryStaleDuplicateAndAck() {
        assertEquals("EXPIRED",send(raw("getProfile",expires=now)).code)
        assertEquals("EXPIRED",send(raw("getProfile",expires=now+30_001)).code)
        val edit=raw("setParameters","a",0,edits("speed" to 2.2))
        val ack=send(edit)
        assertEquals("OK",ack.code)
        assertEquals(1L,ack.revision)
        assertEquals(2.2,lab.snapshot().profile.value("speed"),0.0)
        assertEquals(1L,ack.json("a").getLong("appliedRevision"))
        assertEquals("a",ack.json("a").getString("requestId"))
        assertEquals("DUPLICATE_REQUEST",send(edit).code)
        assertEquals("STALE_REVISION",send(raw("setParameters","b",0,edits("speed" to 2.3))).code)
        assertEquals("OK",send(raw("resetExperiment","c",1)).code)
        assertEquals(2L,lab.commandRevision())
        assertEquals("STALE_REVISION",send(raw("setParameters","d",0,edits("speed" to 2.3))).code)
    }

    @Test fun validationIsAtomicAndSaveOnlyExperiment() {
        val original=lab.snapshot().profile
        val invalid=listOf(edits("speed" to 2.2,"missing" to 1),edits("speed" to "2.2"),
            edits("speed" to -1),edits("speed" to 9999),edits("roll_gap_ms" to 240))
        for((i,args) in invalid.withIndex()){
            assertEquals("INVALID_PARAMETERS",send(raw("setParameters","bad$i",0,args)).code)
            assertSame(original,lab.snapshot().profile)
            assertEquals(0L,lab.commandRevision())
        }
        val nonfinite=runCatching { send(raw("setParameters","nan",0,edits("speed" to 2.2)).replace("2.2","1e999")).code }.getOrDefault("MALFORMED_JSON")
        assertTrue(nonfinite in setOf("INVALID_PARAMETERS","MALFORMED_JSON"))
        assertSame(original,lab.snapshot().profile)
        assertEquals("NOT_READY",send(raw("saveExperiment","s0",0)).code)
        assertNull(saved)
        assertEquals("OK",send(raw("setParameters","s1",0,edits("speed" to 2.2))).code)
        assertEquals("OK",send(raw("saveExperiment","s2",1)).code)
        assertEquals(lab.snapshot().profile.digest,lab.active.restore(saved!!).digest)
        assertEquals(base,lab.active.model)
        assertEquals(base,lab.original.model)
        assertEquals("OK",send(raw("resetExperiment","s3",1)).code)
        assertSame(original,lab.snapshot().profile)
    }

    @Test fun concurrentEditAndLocalEditInvalidateRevision() {
        val pool=Executors.newFixedThreadPool(2)
        val gate=CountDownLatch(1)
        try{
            val futures=(1..2).map{i->pool.submit<String>{gate.await();send(raw("setParameters","c$i",0,edits("speed" to 2.2))).code}}
            gate.countDown()
            assertEquals(listOf("OK","STALE_REVISION"),futures.map{it.get()}.sorted())
        }finally{pool.shutdownNow()}
        lab.edit(mapOf("speed" to 2.3))
        assertEquals("STALE_REVISION",send(raw("resetExperiment","local",1)).code)
    }

    @Test fun disconnectCancelsExtensionAndSaveFailureIsNotAcked() {
        var cancellations=0
        val extension=object:WpLabExtension {
            override fun capabilities()=setOf("freezeSnapshot")
            override fun execute(command:WpCommand,snapshot:PoolPhysicsSnapshot,revision:Long)=
                WpReply("NOT_READY",revision)
            override fun stopRemote(session:String){cancellations++}
        }
        installed=PoolLabCommandController(lab,{error("storage failed")},extension)
        bridge.disconnected(grant.generation)
        assertEquals(1,cancellations)
        assertEquals("OK",send(raw("setParameters","update",0,edits("speed" to 2.2))).code)
        val failed=send(raw("saveExperiment","fail",1))
        assertEquals("CONTROLLER_ERROR",failed.code)
        assertFalse(failed.json("fail").getBoolean("ok"))
        assertEquals("NOT_READY",send(raw("freezeSnapshot","freeze",1)).code)
        assertEquals("OK",send(raw("stop","stop",-1)).code)
        assertEquals(2,cancellations)
    }

    @Test fun detachedObserverIsNotRevocationAndPracticeNeedsExperimentScope() {
        val generation=grant.generation
        installed=null
        assertFalse(send(raw("getStatus","pause",-1)).data!!.getBoolean("ready"))
        assertEquals("NOT_READY",send(raw("movePracticeBall","paused",0)).code)
        assertEquals(generation,bridge.current()!!.generation)
        installed=controller
        assertTrue(send(raw("getStatus","resume",-1)).data!!.getBoolean("ready"))
        assertEquals(generation,bridge.current()!!.generation)
        grant=bridge.grant("session-1","device-1",WpScope.READ)
        assertEquals("READ_ONLY",send(raw("movePracticeBall","move",0)).code)
        assertEquals("READ_ONLY",send(raw("aimPracticeCue","aim",0)).code)
    }

    @Test fun unavailableExtensionsDoNotInventResults() {
        for((i,command) in listOf("preview","freezeSnapshot","replayShot","getComparison").withIndex()){
            assertEquals("NOT_READY",send(raw(command,"ext$i",0)).code)
        }
        installed=null
        assertEquals("NOT_READY",send(raw("getProfile","notready")).code)
        val status=send(raw("getStatus","status",-1))
        assertFalse(status.data!!.getBoolean("ready"))
        assertEquals(PoolParameter.entries.size,send(raw("getSchema","schema",-1)).data!!.getJSONArray("parameters").length())
    }
}
