package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Coordinates from the real 16.341-second WP 1.2.6 recording;
 * pointer feedback here is deterministic, not a real device input. */
class WpAssistClipRegressionTest {
    @Test fun nominatedPotHasAPlanAndSharesHeldPracticeMotorInClosedEditor() {
        val screen=LabScreen(1024,576,1280,720)
        val cue=Reading(0,V(.39153*2,.2982),.0295,.98)
        val target=Reading(null,V(.88062*2,.67352),.0295,.35)
        val holes=listOf(V(-.01013*2,-.01378),V(.49936*2,-.04627),V(1.00986*2,-.01327),
            V(-.01004*2,1.02171),V(.4997*2,1.03775),V(1.00385*2,1.01542))
        val startAngle=280.6108808345646
        val board=Detection(Bounds(122,136,901,525),holes,listOf(cue,target),
            Indicators(281.0,startAngle,V(.41658*2,.03071),meter=Bounds(39,195,43,474),pull=0.0),positionsOnly=true)
        // Simulated confirmed local slow-gain readings; no aggregate report
        // means injected into the learning database.
        val rows=JSONArray((1..6).map{JSONArray(listOf(31270,.54,0,2,5000,1))})
        val profile=JSONObject().put("swipes_v1",JSONObject().put("1280x720/1024x576/24",rows))
        val saved=profile.toString()
        val a=PoolAssistAim(trainedProfile={profile})
        var now=1000L
        fun frame(d:Detection=board,editor:Boolean=true)=AssistFrame(screen,now,d,true,true,editor)
        a.start(frame(),30,now)
        fun tap(p:V)=a.tap(screen.project(GuideInk.pixel(board.table,p)),now)
        tap(target.center);tap(holes[5])
        val job=requireNotNull(a.work)
        // Actual clip model coefficients, baseline pull history (device pull
        // history wasn't exported); this is a replay of the solver only.
        val model=Model("1.0.2",Coefficients(2.24,.64,.82,.95,.12001))
        val goal=requireNotNull(job.solve(model,PullHistory(),PoolExpertModel()))
        assertEquals(19.148,goal,.05)
        a.solved(job,goal,now)
        var turn:AssistTurn?=null
        repeat(8) {
            now+=120
            a.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,now)?.let{turn=it}
            if(turn!=null)return@repeat
        }
        val initial=requireNotNull(turn)
        val sweep=requireNotNull(initial.drag.sweep)
        assertTrue(a.owns(initial))
        assertNotNull(a.turnFrame)
        assertTrue(a.blocksShot)
        val actual=(startAngle+sweep.turn*.54+360)%360
        val observed=board.copy(ui=board.ui.copy(aimAngle=actual,cueAngle=actual,contact=null))
        val next=requireNotNull(sweep.follow(observed,true))
        assertEquals(sweep.points.last(),next.points.first())
        now+=120
        a.observe(frame(observed),PoolTurnGuard.Signal.UNKNOWN,now)
        a.continued(initial,next,now-10,now)
        assertTrue(a.owns(initial))
        assertTrue(a.blocksShot)
        assertEquals(saved,profile.toString())
        // A conflicting turn signal revokes the same pointer immediately.
        now+=120
        a.observe(frame(observed,false),PoolTurnGuard.Signal.RIGHT,now)
        assertFalse(a.owns(initial))
    }
}
