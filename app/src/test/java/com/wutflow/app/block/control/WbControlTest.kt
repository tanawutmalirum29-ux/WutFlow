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
    @Test fun researchAutoExplicitStartTwoFreshFramesAndVerifiedScoreAfterDrag(){
        val c=Clock();val p=Port(target,c)
        val planner=WbControlPlanner{input->
            when(input.pieces.keys){setOf(0,1,2)->complete()
                setOf(1,2)->WbPlanDecision.Ready(complete().sequence.drop(1))
                else->WbPlanDecision.Unavailable}
        }
        val controller=WbLiveController(c,p,planner,{true})
        fun f(at:Long,bits:Long=0,slots:List<WbObservedSlot> = listOf(one,two,three),guard:String=scene,score:String=hash)=
            frame(at,bits,slots).copy(researchSceneSha256=guard,scoreHash=score,scoreContext=true)
        fun offer(f:WbLiveFrame){c.time=f.capturedAtMs;controller.onFrame(f)}
        offer(f(1000));offer(f(1300));assertEquals(0,p.calls)
        assertTrue(controller.beginResearch(0.0))
        offer(f(1600));offer(f(1900));assertEquals(1,p.calls)
        assertEquals(WbControlState.EXECUTING,controller.status.state)
        c.time=2000;p.callback!!(true)
        val remaining=listOf(WbObservedSlot.Empty,two,three)
        offer(f(2300,1,remaining));assertEquals(WbControlState.VERIFYING,controller.status.state)
        offer(f(2600,1,remaining,score="d".repeat(64)));assertEquals(WbControlState.VERIFYING,controller.status.state)
        offer(f(2900,1,remaining,score="d".repeat(64)));assertEquals(WbControlState.WAIT_STABLE,controller.status.state)
        offer(f(3200,1,remaining,score="d".repeat(64)));assertEquals(1,p.calls)
        offer(f(3500,1,remaining,score="d".repeat(64)));assertEquals(2,p.calls)
        controller.stop();assertFalse(controller.researchActive)
    }
    @Test fun researchAutoMismatchOrSceneChangeNeverRetries(){
        val c=Clock();val p=Port(target,c)
        val controller=WbLiveController(c,p,WbControlPlanner{complete()},{true})
        fun offer(at:Long,bits:Long=0,slots:List<WbObservedSlot> = listOf(one,two,three),guard:String=scene){
            c.time=at;controller.onFrame(frame(at,bits,slots).copy(researchSceneSha256=guard,scoreHash=hash,scoreContext=true))
        }
        assertFalse(controller.beginResearch(Double.NaN))
        assertTrue(controller.beginResearch(1.0));offer(1000);offer(1300);assertEquals(1,p.calls)
        c.time=1400;p.callback!!(true)
        offer(1700,2,listOf(WbObservedSlot.Empty,two,three))
        assertEquals(WbControlState.SAFE_PAUSE,controller.status.state)
        offer(2000);offer(2300);assertEquals(1,p.calls)
        assertTrue(controller.beginResearch(0.0));offer(2600);offer(2900);assertEquals(2,p.calls)
        c.time=3000;p.callback!!(true)
        offer(3300,1,listOf(WbObservedSlot.Empty,two,three),guard="f".repeat(64))
        assertEquals(WbControlState.SAFE_PAUSE,controller.status.state)
        offer(3600);offer(3900);assertEquals(2,p.calls)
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
    @Test fun assistSurvivesManualRestartAndTemporaryBackground(){
        val c=Clock();val p=Port(target,c)
        val controller=WbLiveController(c,p,WbControlPlanner{complete()},{true})
        controller.beginObserve(true)
        fun feed(t:Long,surface:WbSurface=WbSurface.PLAYABLE){c.time=t;controller.onFrame(frame(t,surface=surface))}
        feed(1000);feed(1300);assertEquals(WbControlState.ASSISTING,controller.status.state)
        feed(1600,WbSurface.GAME_OVER);assertEquals(WbLiveMode.ASSIST,controller.status.mode);assertNull(controller.status.hint)
        p.active=null;feed(1900);assertEquals(WbLiveMode.ASSIST,controller.status.mode);assertNull(controller.status.hint)
        p.active=target;feed(2200);feed(2500);assertEquals(WbControlState.ASSISTING,controller.status.state)
        // Repeated stable frames stay active for arbitrarily many user turns.
        repeat(100){feed(2800L+it*300L);assertEquals(WbLiveMode.ASSIST,controller.status.mode)}
        controller.stop();feed(34000);assertEquals(WbLiveMode.OBSERVE,controller.status.mode);assertNull(controller.status.hint)
        assertEquals(0,p.calls)
    }
    @Test fun researchRequiresTwoFreshLogicalStatesAndNeverLabelsUnknown(){
        val gate=WbResearchFrameGate()
        val a=frame(1000)
        assertFalse(gate.accept(a,1000))
        assertFalse(gate.accept(a.copy(capturedAtMs=1050),1050))
        assertTrue(gate.accept(a.copy(capturedAtMs=1200),1200))
        assertFalse(gate.accept(frame(1500,1,listOf(WbObservedSlot.Empty,two,three)),1500))
        assertTrue(gate.accept(frame(1700,1,listOf(WbObservedSlot.Empty,two,three)),1700))
        assertFalse(gate.accept(frame(1900,1,listOf(WbObservedSlot.Unknown,two,three)),1900))
        assertFalse(gate.accept(frame(2100,1,listOf(WbObservedSlot.Empty,two,three)),2100))
        assertFalse(gate.accept(frame(2200,1,listOf(WbObservedSlot.Empty,two,three)),5000))
    }
    /** This exercises the actual gate -> batch serialization -> durable
     * observation store path (no synthetic hardware or Cloud receipt claim). */
    @Test fun fullBoardPhotosCaptureEveryWitnessedRefillWithoutDuplicates(){
        val image=WbEvidenceImage.colorCapture(240,320,IntArray(240*320){0xff102030.toInt()},
            WbRect(.1,.1,.9,.6),WbRect(.1,.7,.9,.9))!!
        val dir=java.nio.file.Files.createTempDirectory("wb-full-photo-fixture").toFile()
        try{
            val store=WbTransitionStore(dir)
            var saved=0
            val batches=WbObservedBatches("fixture",{WbControlShape.parse(it)!=null},
                {r,images->store.appendRecord(r,images,requireEvidence=true)},captureEveryBatch=true,onPhotoSaved={saved++})
            val gate=WbResearchFrameGate()
            fun feed(at:Long,bits:Long=0,slots:List<WbObservedSlot> = listOf(one,two,three),
                     source:WbFrameOrigin=WbFrameOrigin.REAL_SCREEN):Boolean{
                val f=frame(at,bits,slots).copy(evidenceImage=image,origin=source)
                return gate.accept(f,at)&&batches.observe(f,at)
            }
            assertFalse(feed(1000));assertTrue(feed(1200));assertFalse(feed(1400))
            // Return from an overlay/read interruption with the same image,
            // no repeated upload of the unchanged full state.
            batches.invalidate();gate.reset()
            assertFalse(feed(1600));assertFalse(feed(1800))
            // Identical three masks and board can legitimately be seen again
            // after a separately witnessed partial tray.
            val partial=listOf(WbObservedSlot.Empty,two,three)
            assertFalse(feed(2000,1,partial));assertFalse(feed(2200,1,partial))
            batches.gap();gate.reset()
            assertFalse(feed(2400));assertTrue(feed(2600));assertFalse(feed(2800))
            // Unknown slot is not a real partial tray.
            val unknown=listOf(WbObservedSlot.Unknown,two,three)
            assertFalse(feed(3000,1,unknown));assertFalse(feed(3200,1,unknown))
            assertFalse(feed(3400));assertFalse(feed(3600))
            // A fully cleared row still showing is unsettled, not a snapshot.
            assertFalse(feed(3800,255));assertFalse(feed(4000,255))
            // Same mask tuple can recur even without an intervening gap if
            // a fresh partial was independently observed this time.
            assertFalse(feed(4200,1,partial));assertFalse(feed(4400,1,partial))
            assertFalse(feed(4600));assertTrue(feed(4800));assertFalse(feed(5000))
            assertEquals(3,saved)
            val pending=store.pending().map{r->JSONObject(String(r.payload,Charsets.UTF_8)) to r}.sortedBy{it.first.getInt("sequence")}
            assertEquals(3,pending.size)
            for((index,record) in pending.withIndex()){
                val (r,event)=record
                assertEquals(index,r.getInt("sequence"))
                assertEquals("observed_full_tray",r.getString("provenance"))
                assertEquals("needs_validation",r.getString("review_status"))
                assertEquals("0000000000000000",r.getString("board"))
                assertEquals(listOf("1","11","1/1"),(0..2).map{r.getJSONArray("masks").getString(it)})
                assertEquals(setOf("capture"),event.images.keys)
                val photo=event.images.getValue("capture")
                assertEquals(WbModelFormat.sha256(photo),r.getString("capture_evidence_sha256"))
                assertEquals(WbModelFormat.sha256(event.payload),event.evidenceSha256)
                assertNotNull(javax.imageio.ImageIO.read(photo.inputStream()))
                assertEquals(index!=1,r.getBoolean("continuity"))
            }
            // The exact unchanged record remains independently retryable
            // after a new store instance (process restart / offline).
            assertEquals(pending.map{it.second.evidenceSha256}.toSet(),
                WbTransitionStore(dir).pending().map{it.evidenceSha256}.toSet())
        }finally{dir.deleteRecursively()}
    }
    @Test fun fullBoardPhotosDoNotPretendMissingPicturesOrUnwitnessedRefillAreConfirmed(){
        val image=WbEvidenceImage.colorCapture(240,320,IntArray(240*320){0xff102030.toInt()},
            WbRect(.1,.1,.9,.6),WbRect(.1,.7,.9,.9))!!
        val records=mutableListOf<JSONObject>();var failures=0;var saveAllowed=false
        val batches=WbObservedBatches("fixture",{true},{r,_->if(saveAllowed){records+=r;true}else false},
            captureEveryBatch=true,onPhotoFailed={failures++})
        assertFalse(batches.observe(frame(1000),1000));assertEquals(1,failures)
        assertFalse(batches.observe(frame(1200).copy(evidenceImage=image),1200));assertEquals(2,failures)
        saveAllowed=true
        assertTrue(batches.observe(frame(1400).copy(evidenceImage=image),1400))
        // Distinct full tuple and board, partial interval was not seen.
        val changed=listOf(two.copy(bounds=one.bounds),two,three)
        assertTrue(batches.observe(frame(1600,1,changed).copy(evidenceImage=image),1600))
        assertFalse(records.last().getBoolean("continuity"))
        assertFalse(batches.observe(frame(1800,1,changed).copy(evidenceImage=image),1800))
        assertEquals(listOf(0,1),records.map{it.getInt("sequence")})
    }
    @Test fun explicitSnapshotCannotDegradeToMetadataWhenEvidenceQuotaIsExceeded(){
        val dir=java.nio.file.Files.createTempDirectory("wb-photo-quota-fixture").toFile()
        try{
            repeat(512){i->java.io.File(dir,i.toString(16).padStart(64,'0')+".capture.png").writeBytes(byteArrayOf(0))}
            val store=WbTransitionStore(dir)
            val png=WbEvidenceImage.colorCapture(240,320,IntArray(240*320){0xff102030.toInt()},
                WbRect(.1,.1,.9,.6),WbRect(.1,.7,.9,.9))!!.png()!!
            val r=JSONObject().put("provenance","observed_full_tray").put("capture_evidence_sha256",WbModelFormat.sha256(png))
            assertFalse(store.appendRecord(r,mapOf("capture" to png),requireEvidence=true))
            assertTrue(store.pending().isEmpty())
            // Legacy sampled metadata behavior remains unchanged.
            assertTrue(store.appendRecord(r,mapOf("capture" to png)))
            assertTrue(store.pending().single().images.isEmpty())
        }finally{dir.deleteRecursively()}
    }
    @Test fun acknowledgedArchiveRollsButPendingNeverDeleted(){
        val dir=java.nio.file.Files.createTempDirectory("wb-roll-fixture").toFile()
        try{
            val store=WbTransitionStore(dir,maxRecords=2)
            fun record(i:Int)=JSONObject().put("sequence",i)
            assertTrue(store.appendRecord(record(1)));val first=store.pending().single()
            assertTrue(store.acknowledge(first.evidenceSha256,first.evidenceSha256))
            assertTrue(store.appendRecord(record(2)));val pending=store.pending().single()
            assertTrue(store.appendRecord(record(3)));assertEquals(2,store.pending().size)
            assertTrue(store.pending().any{it.evidenceSha256==pending.evidenceSha256})
            assertFalse(store.appendRecord(record(4)));assertEquals(2,store.pending().size)
        }finally{dir.deleteRecursively()}
    }
    @Test fun colorEvidenceRetainsActualRgbAndExcludesOutside(){
        val w=240;val h=320;val p=IntArray(w*h){0xffff00ff.toInt()}
        val b=WbRect(.1,.1,.9,.6);val t=WbRect(.1,.7,.9,.9)
        for(y in 32 until 192)for(x in 24 until 216)p[y*w+x]=0xff00d0c8.toInt()
        for(y in 224 until 288)for(x in 24 until 216)p[y*w+x]=0xffed6e10.toInt()
        val png=WbEvidenceImage.colorCapture(w,h,p,b,t)!!.png()!!
        val im=javax.imageio.ImageIO.read(png.inputStream())
        assertTrue(im.width>8&&im.height>8)
        val colors=(0 until im.height).flatMap{y->(0 until im.width).map{x->im.getRGB(x,y) and 0xffffff}}.toSet()
        assertTrue(colors.contains(0x00d0c8));assertTrue(colors.contains(0xed6e10));assertFalse(colors.contains(0xff00ff))
    }
    @Test fun scoreMontageAndAdviceAreEvidenceNotInventedScore(){
        val w=240;val h=320;val p=IntArray(w*h){0xffff00ff.toInt()}
        val b=WbRect(.1,.2,.9,.65);val t=WbRect(.1,.7,.9,.9);val sr=WbRect(.2,.01,.8,.15)
        fun paint(r:WbRect,c:Int){for(y in kotlin.math.ceil(r.top*h).toInt() until kotlin.math.floor(r.bottom*h).toInt())for(x in kotlin.math.ceil(r.left*w).toInt() until kotlin.math.floor(r.right*w).toInt())p[y*w+x]=c}
        paint(b,0xff00d0c8.toInt());paint(t,0xffed6e10.toInt());paint(sr,0xff112233.toInt())
        val image=WbEvidenceImage.colorCapture(w,h,p,b,t,sr)!!
        val result=WbControlRule.apply(0,WbControlShape.parse("1")!!,0,0)!!
        val old=frame(1000).copy(evidenceImage=image,scoreContext=true,advice=WbControlAction(0,0,0,result.board))
        val new=frame(1500,1,listOf(WbObservedSlot.Empty,two,three)).copy(evidenceImage=image,scoreContext=true,feedback=image)
        val tr=WbTransition("fixture",old,new,0,"1",0,0,result,false,includeEvidence=true)
        val images=tr.evidenceParts();assertEquals(setOf("before","after"),images.keys)
        val record=tr.record(images);assertFalse(record.has("score"))
        val research=record.getJSONObject("research");assertEquals("score_board_tray",research.getString("score_layout"));assertTrue(research.getBoolean("feedback_in_after"))
        assertTrue(research.getJSONObject("recommendation").getBoolean("matched_observed"))
        val decoded=javax.imageio.ImageIO.read(images.getValue("before").inputStream())
        val colors=(0 until decoded.height).flatMap{y->(0 until decoded.width).map{x->decoded.getRGB(x,y) and 0xffffff}}.toSet()
        assertTrue(0x112233 in colors);assertFalse(0xff00ff in colors)
    }
    @Test fun assistedBoardWithFullLineWaitsForActualClear(){
        val c=Clock();val p=Port(target,c);val controller=WbLiveController(c,p,WbControlPlanner{complete()},{true})
        controller.beginObserve(true);controller.onFrame(frame(1000,255));c.time=1300;controller.onFrame(frame(1300,255))
        assertEquals(WbLiveMode.ASSIST,controller.status.mode);assertNull(controller.status.hint)
        assertEquals(WbControlState.WAIT_STABLE,controller.status.state)
        c.time=1600;controller.onFrame(frame(1600));c.time=1900;controller.onFrame(frame(1900))
        assertEquals(WbControlState.ASSISTING,controller.status.state);assertEquals(0,p.calls)
    }
    @Test fun scoreTransitionWaitsForStableHudOnSameAfterBoard(){
        val w=240;val h=320;val rgb=IntArray(w*h){0xff123456.toInt()}
        val image=WbEvidenceImage.colorCapture(w,h,rgb,WbRect(.1,.2,.9,.65),WbRect(.1,.7,.9,.9),WbRect(.2,.01,.8,.15))!!
        val records=mutableListOf<WbTransition>();val rec=WbObserveTransitions("score-fixture",{true},WbTransitionSink{records.add(it)})
        val old=frame(1000).copy(evidenceImage=image,scoreContext=true,scoreStable=true,advice=WbControlAction(0,0,0,1))
        val after=frame(1500,1,listOf(WbObservedSlot.Empty,two,three)).copy(evidenceImage=image,scoreContext=true,scoreStable=false,feedback=image)
        assertNull(rec.observe(old,1000))
        assertNull(rec.observe(after,1500));assertTrue(records.isEmpty())
        val stable=after.copy(capturedAtMs=1750,scoreStable=true,feedback=null)
        assertNotNull(rec.observe(stable,1750));assertEquals(1,records.size)
        assertEquals(1750L,records.single().after.capturedAtMs);assertNotNull(records.single().after.feedback)
        assertTrue(records.single().record(records.single().evidenceParts()).getJSONObject("research").getBoolean("after_score_pixels_stable"))
    }
    @Test fun assistRetainsNumberedSuffixOnlyAfterTwoFreshVerifiedFrames(){
        val clock=Clock();val port=Port(target,clock);var calls=0
        val plan=complete()
        val controller=WbLiveController(clock,port,WbControlPlanner{calls++;plan},{true})
        controller.beginObserve(true)
        controller.onFrame(frame(1000));clock.time=1300;controller.onFrame(frame(1300))
        assertEquals(listOf(1),controller.status.hint!!.placements.map{it.order})
        assertEquals(1,calls)
        controller.clearAssistAdvice("motion",keepPlan=true)
        assertNull(controller.status.hint)
        val slots=listOf(WbObservedSlot.Empty,two,three)
        clock.time=1600;controller.onFrame(frame(1600,plan.sequence.first().expectedBoard,slots))
        assertNull(controller.status.hint)
        clock.time=1900;controller.onFrame(frame(1900,plan.sequence.first().expectedBoard,slots))
        assertEquals(listOf(2),controller.status.hint!!.placements.map{it.order})
        controller.clearAssistAdvice("motion",keepPlan=true)
        val lastSlots=listOf(WbObservedSlot.Empty,WbObservedSlot.Empty,three)
        clock.time=2200;controller.onFrame(frame(2200,plan.sequence[1].expectedBoard,lastSlots))
        assertNull(controller.status.hint)
        clock.time=2500;controller.onFrame(frame(2500,plan.sequence[1].expectedBoard,lastSlots))
        assertEquals(listOf(3),controller.status.hint!!.placements.map{it.order})
        assertEquals(1,calls) // no new search for a proven exact suffix
        assertEquals(0,port.calls) // all advice is read-only
        controller.stop()
        assertNull(controller.status.hint)
    }
}
