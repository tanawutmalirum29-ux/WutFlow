package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WpGainReportTest {
    @Test fun onlyLockedRoundContributesToReportedGain() {
        val screen=LabScreen(1024,576,1280,720)
        val cue=Reading(0,V(1.0,.5),.03,.97)
        val target=Reading(1,V(1.6,.5),.03,.95)
        val board=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,listOf(cue,target),
            Indicators(0.0,0.0,spin=V.ZERO,meter=Bounds(39,195,43,474),pull=0.0),positionsOnly=true)
        val state=JSONObject()
        val drill=AimDrill(AimLesson.BALL,1,1000,state)
        fun start(at:Long,gain:Double):PoolAutoAim {
            val frame=AssistFrame(screen,at,board,true,true,true)
            drill.select(frame,target,null,at)
            val aim=drill.aim(frame,0.0)
            val p=PoolSwipeMemory(state,screen,390,fit=true,drillSeed=true)
            assertTrue(p.record(31270,20.0,20*gain,0,1,40.0,.1,1000L))
            drill.feedback()
            return aim
        }
        start(1000,.9)
        drill.miss(false,2000)
        start(3000,.8)
        drill.miss(true,4000)
        val aim=start(5000,.54)
        val sweep=requireNotNull(PracticeSweep.make(board,cue.center,0.0,340.0,20.0,90.0,.31))
        drill.trace.rotate(5050,drill.number,screen,sweep.drag(),aim,340.0,0.0)
        drill.trace.pressed(5100)
        drill.verified(AssistFrame(screen,6000,board,true,true,true),6000)
        val report=requireNotNull(drill.sessionReport("1.2.5",JSONObject().put("version","1.0.2")))
        val lanes=report.getJSONArray("lane_gain")
        assertEquals(1,lanes.length())
        assertEquals(1,lanes.getJSONObject(0).getInt("n"))
        assertEquals(.54,lanes.getJSONObject(0).getDouble("mean"),.00001)
        assertEquals(1,report.getInt("failed"))
        assertEquals(1,report.getInt("cancelled"))
        assertEquals(1,report.getInt("locked"))
    }
}
