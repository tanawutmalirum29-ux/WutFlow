package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class WpRecoveredCalibrationTest {
    private val screen=LabScreen(1024,576,1280,720)
    private val cue=Reading(0,V(1.0,.5),.03,.97)
    private val target=Reading(1,V(1.6,.5),.03,.95)
    private val board=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,listOf(cue,target),
        Indicators(0.0,0.0,V(1.54,.5),spin=V.ZERO,meter=Bounds(39,195,43,474),pull=.0),positionsOnly=true)
    // Verified real recovered long-range gain observations, in record order.
    // Numeric replay fixture only; never added to a device learning store.
    private val gains=listOf(.97404,.96921,.93727,.9669,.95706,.86865,1.03074,.95878,.91432,.88624,1.02955,.8688)
    private val times=listOf(4135,3500,4235,4468,3435,4636,1831,4363,3706,3154,1331,2743)
    private fun memory():JSONObject {
        val rows=JSONArray(gains.zip(times).map{(g,t)->JSONArray(listOf(31270,g,0,2,t,1))})
        return JSONObject().put("swipes_v1",JSONObject().put("1280x720/1024x576/24",rows))
    }
    private fun profile(s:JSONObject=memory(),ss:LabScreen=screen)=PoolSwipeMemory(s,ss,390,fit=true,drillSeed=true)
    private fun at(angle:Double)=board.copy(ui=board.ui.copy(aimAngle=angle,cueAngle=angle))

    @Test fun recoveredMedianEnablesLongArcOnlyWithMatchingLocalEvidence() {
        assertEquals(.95792,requireNotNull(profile().longDrillGain(31270)),.000001)
        assertNull(profile().longDrillGain(31180))
        assertNull(profile(ss=screen.copy(sw=1920,sh=1080)).longDrillGain(31270))
        assertNull(profile(JSONObject()).longDrillGain(31270))
        assertEquals(.95792,requireNotNull(profile(JSONObject()).drillLaneGain(31270)),.000001)
        val bad=memory()
        bad.getJSONObject("swipes_v1").getJSONArray("1280x720/1024x576/24")
            .put(JSONArray(listOf(31270,-.9,0,2,1000,1)))
        assertNull(profile(bad).longDrillGain(31270))
        val failed=memory()
        failed.getJSONObject("swipes_v1").getJSONArray("1280x720/1024x576/24")
            .put(JSONArray(listOf(31270,.95,0,2,1000,0)))
        assertNull(profile(failed).longDrillGain(31270))
    }

    @Test fun onlyCalibratedQueuedLongTurnGetsWiderFirstPart() {
        fun command(p:PoolSwipeMemory,ballDrill:Boolean=true):Double {
            val aim=PoolAutoAim(p)
            val d=at(179.0)
            assertEquals(AimStep.Wait,aim.read(d,0.0,1,practice=true,ballDrill=ballDrill,unrestrictedDrill=true))
            val turn=aim.read(d,0.0,1,practice=true,ballDrill=ballDrill,unrestrictedDrill=true) as AimStep.Turn
            return abs(requireNotNull(turn.path.sweep).turn)
        }
        assertEquals(72.0,command(profile()),.001)
        assertTrue(command(profile(JSONObject()))<=56.0)
        assertTrue(command(profile(),ballDrill=false)<=56.0)
        assertFalse(profile().record(31180,70.0,67.0,0,1,140.0,.1,2000))
        assertTrue(profile().record(31270,70.0,67.0,0,1,140.0,.1,2000))
    }

    @Test fun deterministicReplayOfRecoveredGainsPreservesToleranceAndReducesParts() {
        var oldParts=0;var newParts=0;var verified=0
        fun run(goal:Double,gain:Double,wide:Boolean):Int {
            val signed=PoolAutoAim.error(goal,0.0)
            val max=if(wide)72.0 else 56.0
            val expected=.95792
            val turn=(signed*.94/expected).coerceIn(-max,max)
            var part=requireNotNull(PracticeSweep.make(at(0.0),cue.center,goal,0.0,turn,90.0,.31,
                fineDrill=true,wideGain=expected.takeIf{wide}))
            var angle=0.0
            repeat(12) { step ->
                angle=(angle+part.turn*gain+360)%360
                if(abs(PoolAutoAim.error(goal,angle))<=PoolAutoAim.TOLERANCE)return step+1
                part=part.follow(at(angle),true) ?: error("no continuation at $goal $gain $angle")
            }
            error("not accurate enough: $goal $gain $angle")
        }
        for(goal in listOf(140.0,179.0,220.0,181.0))for(gain in gains) {
            oldParts+=run(goal,gain,false);newParts+=run(goal,gain,true);verified++
        }
        println("Measured-gain deterministic replay: $verified/$verified cases; old=$oldParts new=$newParts parts")
        assertTrue("old $oldParts new $newParts",newParts<oldParts)
    }

    @Test fun widePartFallsBackAfterUnexpectedFeedback() {
        val first=requireNotNull(PracticeSweep.make(at(0.0),cue.center,179.0,0.0,72.0,90.0,.31,
            fineDrill=true,wideGain=.95792))
        val next=requireNotNull(first.follow(at(45.0),true))
        assertTrue(abs(next.turn)<=56.0)
        assertEquals(first.points.last(),next.points.first())
    }
}
