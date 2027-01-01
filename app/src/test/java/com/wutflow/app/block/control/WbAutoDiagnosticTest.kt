package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import com.wutflow.app.block.WbRect
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WbAutoDiagnosticTest {
    private val geo=WbGeometry("com.block.juggle",405,720,0,WbRect(0.0,0.0,1.0,1.0))
    private val target=WbLiveTarget(geo,7)
    private val board=0x27262601a7e2e000L
    private val shape="111/111/111"
    private val hash="a".repeat(64)
    private val scene="b".repeat(64)
    private val masks=listOf(WbObservedSlot.Piece(shape,WbRect(.13,.76,.29,.85)),WbObservedSlot.Empty,WbObservedSlot.Empty)
    private val frame=WbLiveFrame(target,geo.packageId,1000,WbSurface.PLAYABLE,true,board,
        WbRect(.05,.176,.95,.676),WbRect(.05,.69,.95,.92),masks,0,hash,scoreContext=true,scoreHash=hash,researchSceneSha256=scene)
    private class Clock(var at:Long=1000):WbControlClock{
        override fun elapsedMs()=at
        override fun epochMs()=at
    }
    private class Port(private val c:Clock,var target:WbLiveTarget?,private val dispatchAccepted:Boolean=true):WbGesturePort{
        var attempts=0;var callback:((Boolean)->Unit)?=null
        override fun currentTarget()=target
        override fun dispatch(request:WbDragRequest,finished:(Boolean)->Unit):Boolean{
            attempts++
            if(!dispatchAccepted)return false
            check(request.claim(c.elapsedMs(),target))
            callback=finished;return true
        }
    }
    private fun planner()=WbControlPlanner{input->
        val s=WbControlShape.parse(input.pieces.getValue(0))!!
        val r=WbControlRule.apply(input.board,s,2,0)!!
        WbPlanDecision.Ready(listOf(WbControlAction(0,2,0,r.board)))
    }
    @Test fun noGestureStillPersistsStartAndFailure(){
        val records=mutableListOf<JSONObject>()
        val d=WbAutoDiagnostics("test_session",geo.packageId,records::add)
        d.begin(geo)
        d.record(wbAutoEvent("auto_requested","explicit_local_tap",1000,"PENDING_AUTO"))
        repeat(20){d.record(wbAutoEvent("start_wait","frame_guard",1100L+it,"PENDING_AUTO",frame=frame))}
        d.record(wbAutoEvent("start_rejected","start_deadline",12000,"PENDING_AUTO"))
        assertEquals(2,records.size)
        assertEquals("wb_auto_diagnostic",records[0].getString("provenance"))
        assertEquals("auto_requested",records[0].getJSONArray("events").getJSONObject(0).getString("type"))
        val tail=records[1].getJSONArray("events")
        assertEquals(2,tail.length())
        assertEquals("start_rejected",tail.getJSONObject(1).getString("type"))
        assertFalse(records.toString().contains("crop_png"))
    }
    @Test fun attemptDispatchCallbackAndVerifiedBoardAreCorrelated(){
        val c=Clock();val p=Port(c,target);val events=mutableListOf<JSONObject>()
        val ctl=WbLiveController(c,p,planner(),{true},onDiagnostic=events::add)
        assertTrue(ctl.beginResearch(0.0,target))
        ctl.onFrame(frame);c.at=1300;ctl.onFrame(frame.copy(capturedAtMs=c.at))
        assertEquals(1,p.attempts)
        c.at=1500;p.callback!!.invoke(true)
        val after=frame.copy(capturedAtMs=1800,board=0x27262601a7fefc1cL,slots=listOf(WbObservedSlot.Empty,WbObservedSlot.Empty,WbObservedSlot.Empty))
        c.at=1800;ctl.onFrame(after);c.at=2100;ctl.onFrame(after.copy(capturedAtMs=c.at))
        val attempt=events.single{it.optString("type")=="gesture_attempt"}
        val token=attempt.getLong("attempt")
        assertEquals("27262601a7e2e000",attempt.getString("board"))
        assertEquals("27262601a7fefc1c",attempt.getString("expected_board"))
        assertTrue(attempt.has("source_x")&&attempt.has("destination_y"))
        assertTrue(events.single{it.optString("type")=="gesture_dispatch_result"}.getBoolean("accepted"))
        val callback=events.single{it.optString("type")=="gesture_callback"}
        assertEquals(token,callback.getLong("attempt"))
        val v=events.single{it.optString("type")=="gesture_verify"}
        assertEquals(token,v.getLong("attempt"));assertEquals("verified",v.getString("reason"))
        assertEquals("27262601a7fefc1c",v.getString("board"))
        assertEquals(1,p.attempts)
    }
    @Test fun differentRawScorePixelsWithSameHudAllowsOnlyCorrectStableMove(){
        val w=240;val h=100
        fun hud(glow:Int):WbResearchHudGuard?{
            val a=IntArray(w*h){glow}
            for(i in 0..4){val x=40+31*i
                for(y in 48 until 82)for(xx in x until x+5)a[y*w+xx]=0xf8f8f8
                for(y in 48 until 53)for(xx in x until x+18)a[y*w+xx]=0xf8f8f8
                for(y in 60 until 65)for(xx in x until x+18)a[y*w+xx]=0xf8f8f8
            }
            return WbResearchHudGuard.capture(w,h,a,WbRect(0.0,0.0,1.0,1.0))
        }
        val c=Clock();val p=Port(c,target);val ctl=WbLiveController(c,p,planner(),{true})
        assertTrue(ctl.beginResearch(0.0,target))
        ctl.onFrame(frame.copy(researchHudGuard=hud(0xc23a69)));assertEquals(0,p.attempts)
        c.at=1300
        ctl.onFrame(frame.copy(capturedAtMs=c.at,scoreHash="c".repeat(64),researchHudGuard=hud(0xc74d82)))
        assertEquals(1,p.attempts)
        // Window ownership still revokes the existing permit irrespective of HUD.
        p.target=WbLiveTarget(geo,8);c.at=1400;ctl.tick()
        assertEquals(WbControlState.SAFE_PAUSE,ctl.status.state)
        assertEquals(1,p.attempts)
    }
    @Test fun dispatchRejectedNeverRetriesAndLogsFailure(){
        val c=Clock();val p=Port(c,target,false);val events=mutableListOf<JSONObject>()
        val ctl=WbLiveController(c,p,planner(),{true},onDiagnostic=events::add)
        assertTrue(ctl.beginResearch(0.0,target))
        ctl.onFrame(frame);c.at=1300;ctl.onFrame(frame.copy(capturedAtMs=c.at))
        c.at=1700;ctl.onFrame(frame.copy(capturedAtMs=c.at))
        assertEquals(1,p.attempts);assertEquals(WbControlState.SAFE_PAUSE,ctl.status.state)
        val rejected=events.single{it.optString("type")=="gesture_dispatch_result"}
        assertFalse(rejected.getBoolean("accepted"));assertFalse(rejected.getBoolean("claimed"))
        assertTrue(events.any{it.optString("reason")=="dispatch_rejected"})
    }
    @Test fun chunkLimitSplitsLargeButValidEventsAndPreservesTerminal(){
        val rows=mutableListOf<JSONObject>()
        val d=WbAutoDiagnostics("test_session",geo.packageId,rows::add)
        d.begin(geo)
        d.record(wbAutoEvent("auto_requested","explicit_local_tap",1000,"PENDING_AUTO"))
        // Maximum legal masks and a representative optional field envelope.
        val big=List(8){"11111111"}.joinToString("/")
        repeat(6){i->
            val e=wbAutoEvent("gesture_attempt","complete_plan_verified",1100L+i,"AUTO_PLAY","EXECUTING",
                frame,WbControlAction(0,2,0,0x27262601a7fefc1cL),i.toLong(),accepted=true,claimed=true)
            e.put("masks",org.json.JSONArray(listOf(big,big,big)))
                .put("source_x",65535).put("source_y",65535).put("destination_x",65535).put("destination_y",65535)
            d.record(e)
        }
        d.record(wbAutoEvent("auto_stop","session_closed",1200,"OBSERVE"))
        val all=rows.flatMap{r->
            assertTrue(r.toString().toByteArray().size<=4096)
            val a=r.getJSONArray("events");(0 until a.length()).map{a.getJSONObject(it)}
        }
        assertEquals(8,all.size)
        assertEquals("auto_stop",all.last().getString("type"))
        assertEquals(6,all.count{it.getString("type")=="gesture_attempt"})
    }
}
