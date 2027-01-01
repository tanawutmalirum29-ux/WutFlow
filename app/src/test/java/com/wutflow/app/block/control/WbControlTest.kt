package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import com.wutflow.app.block.WbRect
import com.wutflow.app.block.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Synthetic controller/rules fixtures only. No actual screenshot, field gate,
 * game state, user approval, model performance or device gesture is claimed.
 */
class WbControlTest {
    private val target=WbLiveTarget(WbGeometry("test.block",800,1200,0,WbRect(0.0,0.0,1.0,1.0)),7)
    private val board=WbRect(.1,.1,.9,.63333)
    private val tray=WbRect(.05,.70,.95,.9)
    private val one=WbObservedSlot.Piece("1",WbRect(.12,.74,.18,.80))
    private val two=WbObservedSlot.Piece("11",WbRect(.42,.74,.54,.80))
    private val three=WbObservedSlot.Piece("1/1",WbRect(.77,.74,.83,.85))
    private val hash="a".repeat(64);private val scene="c".repeat(64)
    private fun frame(at:Long,bits:Long=0,slots:List<WbObservedSlot> = listOf(one,two,three),
        surface:WbSurface=WbSurface.PLAYABLE,guard:String?=scene)=WbLiveFrame(target,"test.block",at,surface,true,
        bits,board,tray,slots,0,hash,WbFrameOrigin.REAL_SCREEN,guard)
    private class Clock(var time:Long=1000):WbControlClock{
        override fun elapsedMs()=time
        override fun epochMs()=1_800_000_000_000L+time
    }
    private class Port(var active:WbLiveTarget?,private val clock:Clock):WbGesturePort{
        var calls=0;var callback:((Boolean)->Unit)?=null
        override fun currentTarget()=active
        override fun dispatch(request:WbDragRequest,finished:(Boolean)->Unit):Boolean{
            assertTrue(request.claim(clock.elapsedMs(),active))
            assertFalse(request.claim(clock.elapsedMs(),active))
            calls++;callback=finished;return true
        }
    }
    private fun gate(clock:Clock):Pair<WbPlayGate,WbPlayExpectations>{
        val scope=WbPlayExpectations(WbModelCompatibility("test.block",hash,hash),"fixture-device","test.block",target.geometrySha256)
        val keys=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val m=JSONObject().put("schema",1).put("kind","wb_live_play_gate").put("status","approved_field_test")
            .put("approval_id","fixture-not-field-proof").put("profile_id","test.block").put("runtime",1)
            .put("rule_sha256",hash).put("registry_sha256",hash).put("installation_id","fixture-device")
            .put("game_package","test.block").put("geometry_sha256",target.geometrySha256)
            .put("vision_report_sha256",hash).put("rules_report_sha256",hash).put("simulator_report_sha256",hash)
            .put("live_drag_report_sha256",hash).put("scene_guard_sha256",scene)
            .put("expires_epoch_ms",clock.epochMs()+60_000).put("drag_duration_ms",350)
            .put("lift_x_millicells",0).put("lift_y_millicells",0).toString().toByteArray()
        val sig=Signature.getInstance("SHA256withECDSA").run{initSign(keys.private);update(m);sign()}
        assertNull(WbPlayGate.verify(m,sig,null,scope,clock.epochMs()))
        assertNull(WbPlayGate.verify(m,sig,keys.public,scope.copy(installationId="other"),clock.epochMs()))
        return WbPlayGate.verify(m,sig,keys.public,scope,clock.epochMs())!! to scope
    }
    // Synthetic full sequence used only to exercise live controller guards.
    private fun complete():WbPlanDecision.Ready {
        val a=WbControlRule.apply(0,WbControlShape.parse("1")!!,0,0)!!
        val b=WbControlRule.apply(a.board,WbControlShape.parse("11")!!,1,0)!!
        val c=WbControlRule.apply(b.board,WbControlShape.parse("1/1")!!,3,0)!!
        return WbPlanDecision.Ready(listOf(WbControlAction(0,0,0,a.board),WbControlAction(1,1,0,b.board),WbControlAction(2,3,0,c.board)))
    }
    @Test fun observeDefaultAndNoGateDoNotDispatch(){
        val c=Clock();val port=Port(target,c)
        val controller=WbLiveController(c,port,WbControlPlanner{complete()},{true})
        controller.onFrame(frame(1000));c.time=1300;controller.onFrame(frame(1300))
        assertEquals(0,port.calls);assertFalse(controller.beginAuto(null,null))
        c.time=1600;controller.onFrame(frame(1600));assertEquals(0,port.calls)
        controller.beginObserve(true)
        c.time=1900;controller.onFrame(frame(1900));c.time=2200;controller.onFrame(frame(2200))
        assertEquals(WbControlState.ASSISTING,controller.status.state)
        assertEquals(0,port.calls)
    }
    @Test fun oneUseDispatchAndVerifyActualBoardTrayBeforeSecondMove(){
        val c=Clock();val p=Port(target,c)
        val (gate,scope)=gate(c)
        val controller=WbLiveController(c,p,WbControlPlanner{complete()},{true})
        assertTrue(controller.beginAuto(gate,scope))
        controller.onFrame(frame(1000));c.time=1300;controller.onFrame(frame(1300))
        assertEquals(1,p.calls);assertEquals(WbControlState.EXECUTING,controller.status.state)
        c.time=1400;p.callback!!(true)
        c.time=1600;controller.onFrame(frame(1600));assertEquals(1,p.calls)
        c.time=1900;controller.onFrame(frame(1900,1,listOf(WbObservedSlot.Empty,two,three)))
        assertEquals(WbControlState.WAIT_STABLE,controller.status.state)
        assertEquals(1,p.calls)
        controller.stop();c.time=2200;controller.onFrame(frame(2200,1,listOf(WbObservedSlot.Empty,two,three)))
        assertEquals(1,p.calls)
    }
    @Test fun unsafeSceneStaleFrameAndMismatchFailClosed(){
        val c=Clock();val p=Port(target,c);val (g,s)=gate(c)
        val controller=WbLiveController(c,p,WbControlPlanner{complete()},{true})
        assertTrue(controller.beginAuto(g,s))
        c.time=3000;controller.onFrame(frame(1000));assertEquals(0,p.calls)
        c.time=3100;controller.onFrame(frame(3100,guard=null));c.time=3400;controller.onFrame(frame(3400,guard=null))
        assertEquals(0,p.calls);assertEquals(WbControlState.SAFE_PAUSE,controller.status.state)
        assertTrue(controller.beginAuto(g,s));c.time=3700;controller.onFrame(frame(3700))
        c.time=4000;controller.onFrame(frame(4000));assertEquals(1,p.calls)
        c.time=4100;p.callback!!(true);c.time=4400
        controller.onFrame(frame(4400,2,listOf(WbObservedSlot.Empty,two,three)))
        assertEquals(WbControlState.SAFE_PAUSE,controller.status.state);assertEquals(1,p.calls)
    }
    @Test fun observeOnlyUniqueSlotAndPlacementNoDuplicateNoAmbiguous(){
        val recorded=mutableListOf<WbTransition>()
        val recorder=WbObserveTransitions("fixture",{true},WbTransitionSink{recorded.add(it)})
        assertNull(recorder.observe(frame(1000),1000))
        val after=frame(1500,1,listOf(WbObservedSlot.Empty,two,three))
        val t=recorder.observe(after,1500)!!
        assertEquals(0,t.x);assertEquals(0,t.y);assertEquals("needs_validation",t.record().getString("review_status"))
        assertNull(recorder.observe(after.copy(capturedAtMs=1800),1800))
        recorder.invalidate()
        val long=one.copy(mask="11111111")
        recorder.observe(frame(2000,0,listOf(long,two,three)),2000)
        assertNull(recorder.observe(frame(2400,0,listOf(WbObservedSlot.Empty,two,three)),2400))
        assertEquals(1,recorded.size)
    }
    @Test fun simultaneousLineUnionNoScore(){
        val row=255L and 1L.inv()
        val col=0x0101010101010101L and 1L.inv()
        val result=WbControlRule.apply(row or col,WbControlShape.parse("1")!!,0,0)!!
        assertEquals(1,result.rows);assertEquals(1,result.columns);assertEquals(0L,result.board)
    }
    @Test fun partialReferenceExplicitEmptyAndUnknown(){
        val w=120;val h=90
        val regions=listOf(WbRect(.02,.3,.31,.8),WbRect(.35,.3,.64,.8),WbRect(.68,.3,.97,.8))
        val pieces=listOf(WbObservedSlot.Piece("1",WbRect(.08,.46,.21,.65)),
            WbObservedSlot.Piece("11",WbRect(.42,.46,.57,.65)),
            WbObservedSlot.Piece("1/1",WbRect(.76,.43,.89,.68)))
        fun paint(p:IntArray,r:WbRect,value:Int){
            for(y in kotlin.math.ceil(r.top*h).toInt() until kotlin.math.floor(r.bottom*h).toInt())
                for(x in kotlin.math.ceil(r.left*w).toInt() until kotlin.math.floor(r.right*w).toInt())p[y*w+x]=value
        }
        val before=IntArray(w*h){20};pieces.forEach{paint(before,it.bounds,150)}
        val tracker=WbPartialTrayTracker()
        assertTrue(tracker.reference(w,h,before,"fixture",regions,pieces))
        val after=before.copyOf()
        paint(after,pieces[0].bounds,20)
        paint(after,pieces[2].bounds,75)
        val slots=tracker.read(w,h,after,"fixture")
        assertTrue(slots[0] is WbObservedSlot.Empty)
        assertTrue(slots[1] is WbObservedSlot.Piece)
        assertTrue(slots[2] is WbObservedSlot.Unknown)
        assertTrue(tracker.read(w,h,after,"changed").all{it is WbObservedSlot.Unknown})
    }
    @Test fun gameOverNoTemplateNoEvidence(){
        val records=mutableListOf<JSONObject>()
        val e=WbGameOverEvidence("fixture",emptySet(),{true}){r,_->records.add(r)}
        val f=frame(1000,-1, surface=WbSurface.GAME_OVER)
        assertFalse(e.observe(f,null,1000))
        assertFalse(e.observe(f,WbGameOverTemplateMatch(hash,hash,hash),1000))
        assertTrue(records.isEmpty())
    }
    @Test fun croppedImageEvidenceIsPngAndEscrowHashesMatch(){
        val w=240;val h=320
        val gray=IntArray(w*h){250}
        val b=WbRect(.1,.1,.9,.6);val t=WbRect(.1,.7,.9,.9)
        for(r in listOf(b,t)){
            for(y in kotlin.math.ceil(r.top*h).toInt() until kotlin.math.floor(r.bottom*h).toInt())
                for(x in kotlin.math.ceil(r.left*w).toInt() until kotlin.math.floor(r.right*w).toInt())gray[y*w+x]=40
        }
        val image=WbEvidenceImage.capture(w,h,gray,b,t,0)!!
        val png=image.png()!!
        assertTrue(png.size<=65536)
        val decoded=javax.imageio.ImageIO.read(png.inputStream())
        assertNotNull(decoded)
        // Pixel source outside board/tray is 250; it must not enter montage.
        for(y in 0 until decoded.height)for(x in 0 until decoded.width)assertTrue(decoded.raster.getSample(x,y,0)<=40)
        val dir=java.nio.file.Files.createTempDirectory("wb-event-fixture").toFile()
        try {
            val store=WbTransitionStore(dir)
            val old=frame(1000).copy(evidenceImage=image)
            val new=frame(1500,1,listOf(WbObservedSlot.Empty,two,three)).copy(evidenceImage=image)
            val result=WbControlRule.apply(0,WbControlShape.parse("1")!!,0,0)!!
            assertTrue(store.append(WbTransition("fixture",old,new,0,"1",0,0,result,false,includeEvidence=true)))
            val pending=store.pending().single()
            val payload=JSONObject(pending.payload.toString(Charsets.UTF_8))
            assertEquals(WbModelFormat.sha256(png),payload.getString("before_evidence_sha256"))
            assertEquals(setOf("before","after"),pending.images.keys)
            assertFalse(store.acknowledge(pending.evidenceSha256,"bad"))
            assertTrue(store.acknowledge(pending.evidenceSha256,pending.evidenceSha256))
            assertTrue(store.pending().isEmpty())
            assertEquals(3,java.io.File(dir,"acknowledged").listFiles()?.size)
        }finally{dir.deleteRecursively()}
    }
    @Test fun partialPlanCannotAssistOrDispatch(){
        val c=Clock();val p=Port(target,c);val (g,scope)=gate(c)
        val planner=WbControlPlanner{WbPlanDecision.Ready(listOf(WbControlAction(0,0,0,1)))}
        val controller=WbLiveController(c,p,planner,{true})
        controller.beginObserve(true)
        controller.onFrame(frame(1000));c.time=1300;controller.onFrame(frame(1300))
        assertNull(controller.status.suggestion);assertEquals(0,p.calls)
        assertTrue(controller.beginAuto(g,scope))
        c.time=1600;controller.onFrame(frame(1600));c.time=1900;controller.onFrame(frame(1900))
        assertEquals(WbControlState.SAFE_PAUSE,controller.status.state);assertEquals(0,p.calls)
    }
    @Test fun timeoutDoesNotPauseAndLaterFreshCompleteSequenceCanDispatch(){
        val c=Clock();val p=Port(target,c);val (g,scope)=gate(c)
        var attempts=0
        val controller=WbLiveController(c,p,WbControlPlanner{
            if(attempts++==0)WbPlanDecision.Thinking() else complete()
        },{true})
        assertTrue(controller.beginAuto(g,scope))
        controller.onFrame(frame(1000));c.time=1300;controller.onFrame(frame(1300))
        assertEquals(WbLiveMode.AUTO_PLAY,controller.status.mode)
        assertEquals(WbControlState.PLANNING,controller.status.state);assertEquals(0,p.calls)
        c.time=1600;controller.onFrame(frame(1600));assertEquals(1,p.calls)
    }
}
