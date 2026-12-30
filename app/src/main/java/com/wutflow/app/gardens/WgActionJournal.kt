package com.wutflow.app.gardens

import android.os.SystemClock
import com.wutflow.app.BuildConfig
import com.wutflow.app.Game
import com.wutflow.app.RecordingTrace
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Diagnostics only. All video pixels belong to shared GameRecording;
 * no alternate screenshot archive, ZIP or standalone sharing flow. */
internal class WgActionJournal(clock:()->Long=SystemClock::elapsedRealtime) {
    private data class Frame(val observation:WgObservation,val width:Int,val height:Int)
    private var latest:Frame?=null
    private var awaitingAfter:Pair<Int,Long>?=null
    private var awaitingResult:Pair<Int,JSONArray>?=null
    private var sequence=0
    private val session=UUID.randomUUID().toString()
    private val trace=RecordingTrace(true,clock)
    fun configureRecording(observeOnly:Boolean) {
        trace.settings(JSONObject().put("game_id",Game.GARDENSCAPES.id)
            .put("app_version",BuildConfig.VERSION_NAME).put("ai_version",BuildConfig.VERSION_NAME)
            .put("mode","WG_SESSION").put("observe_only",observeOnly)
            .put("coin_only",true).put("session_id",session))
    }
    fun recordingStarted()=trace.recordingStarted()
    fun recordingFinished():String {
        trace.event("recording_finished",null)
        return trace.snapshot()
    }
    fun recordRuntime(phase:String,reason:String,ageMs:Long?=null,count:Int?=null) {
        trace.event("wg_runtime",null,JSONObject().put("phase",phase.take(40)).put("reason",reason.take(150))
            .put("age_ms",ageMs?:JSONObject.NULL).put("consecutive",count?:JSONObject.NULL),sample=true)
    }
    fun recordDecision(decision:WgDecision) {
        trace.event("wg_decision",null,JSONObject().put("state",decision.state.toString())
            .put("reason",decision.reason.take(150)).put("victory_locked",decision.victoryLocked),sample=true)
    }
    private fun point(p:WgPoint)=JSONObject().put("x",p.x).put("y",p.y)
    private fun bounds(b:WgBounds)=JSONObject().put("left",b.left).put("top",b.top).put("right",b.right).put("bottom",b.bottom)
    private fun compact(f:Frame):JSONObject {
        val o=f.observation
        return JSONObject().put("frameId",o.frameId).put("scene",o.scene.name).put("stable",o.stable)
            .put("confidence",o.confidence).put("width",f.width).put("height",f.height)
            .put("level",o.level?:JSONObject.NULL).put("moves",o.moves?:JSONObject.NULL)
            .put("darts",o.darts?:JSONObject.NULL).put("coins",o.coins?:JSONObject.NULL)
            .put("currency",o.currency.name).put("price",o.price?:JSONObject.NULL)
            .put("selected_boosters",JSONArray(o.selectedBoosters.sorted()))
            .put("booster_prices",JSONObject(o.boosterPrices.mapKeys{it.key.toString()}))
            .put("booster_needs_offer",JSONArray(o.boosterNeedsOffer.sorted()))
            .put("offer_booster",o.offerBooster?:JSONObject.NULL)
            .put("targets",JSONObject(o.targets))
            .put("board",JSONArray(o.board.map { c->JSONArray(listOf(c.row,c.col,c.label,c.confidence,c.obstacleLayers)) }))
    }
    @Synchronized fun recordObservation(o:WgObservation,width:Int,height:Int) {
        if(o.packageName!=WgEngine.PACKAGE || width<=0 || height<=0) { latest=null;return }
        val f=Frame(o,width,height)
        val previous=awaitingAfter
        if(previous!=null && o.frameId>previous.second) {
            trace.event("wg_next_observation",null,compact(f).put("sequence",previous.first))
            awaitingAfter=null
        }
        latest=f
        trace.event("wg_observation",null,compact(f),sample=true)
    }
    @Synchronized fun recordDispatch(o:WgObservation,a:WgAction,points:List<WgPixel>,width:Int,height:Int) {
        val f=latest?.takeIf { it.observation.frameId==o.frameId } ?: Frame(o,width,height)
        val raw=when(a){is WgAction.Tap->listOf(a.point);is WgAction.Swipe->listOf(a.from,a.to)}
        val detected=a.control?.let { o.controlBounds[it] }
        val actual=JSONArray(points.map { JSONObject().put("x",it.x).put("y",it.y) })
        val item=JSONObject().put("sequence",++sequence).put("beforeFrameId",o.frameId)
            .put("observation",compact(f)).put("action",if(a is WgAction.Tap)"tap" else "swipe")
            .put("control",a.control?.name?:JSONObject.NULL).put("detectedBounds",detected?.let(::bounds)?:JSONObject.NULL)
            .put("requestedNormalized",JSONArray(raw.map(::point)))
            .put("actionBounds",JSONArray(raw.map { p -> (detected ?: o.board.singleOrNull{it.point==p}?.bounds)?.let(::bounds) ?: JSONObject.NULL }))
            .put("requestedDisplayPixels",actual).put("screenWidth",width).put("screenHeight",height)
            .put("gestureResult","pending")
        trace.event("wg_dispatch",null,item)
        awaitingAfter=sequence to o.frameId
        awaitingResult=sequence to actual
    }
    @Synchronized fun recordResult(ok:Boolean,reason:String) {
        awaitingResult?.let { (number,actual) ->
            trace.event("wg_gesture_result",null,JSONObject().put("sequence",number)
                .put("gestureResult",if(ok)"completed" else "unverified").put("gestureDetail",reason.take(120))
                .put("completedDispatchPixels",if(ok)actual else JSONObject.NULL))
        }
        awaitingResult=null
    }
}
