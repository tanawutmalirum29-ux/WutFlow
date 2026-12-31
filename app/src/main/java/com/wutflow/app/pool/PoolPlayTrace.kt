package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

/** Optional screen report. Keep control events independently of the sampled
 * frames, including the final unfinished turn. A gesture without a callback
 * or settled angle must remain distinguishable from zero rotation. */
internal class PoolPlayTrace(private val start:Long) {
    private val events=ArrayDeque<JSONObject>()
    private val aiming=PracticeAimReport()
    val drags get()=aiming.drags
    val parts get()=aiming.parts
    @get:Synchronized var turnTravelPx=0.0
        private set
    fun abandon()=aiming.abandon()
    private var total=0
    private var gesture:JSONObject?=null
    private fun event(at:Long,shot:Int,kind:String):JSONObject {
        val row=JSONObject().put("t_ms",(at-start).coerceAtLeast(0)).put("shot",shot).put("kind",kind)
        if (events.size>=256) events.removeFirst()
        events.addLast(row)
        total++
        return row
    }

    @Synchronized fun plan(at:Long,shot:Int,search:PoolShotOptimizer,elapsed:Long,computeUs:Long) {
        val c=search.winner
        event(at,shot,"PLAN").put("elapsed_ms",elapsed).put("compute_us",computeUs)
            .put("steps",search.steps).put("simulations",search.simulations).put("expedited",search.expedited)
            .put("route",c?.route?.kind).put("pocket",c?.route?.pocket).put("goal_deg",c?.route?.angle)
            .put("power_pct",c?.percent).put("spin",c?.spin?.vector()).put("pots_of_3",c?.stablePots)
    }

    @Synchronized fun clock(at:Long,shot:Int,turn:PoolTurnGuard) {
        event(at,shot,"TURN").put("clock",turn.signal.name).put("green",turn.remaining)
    }

    @Synchronized fun recheck(at:Long,shot:Int,stage:String,reason:String) {
        event(at,shot,"RECHECK").put("stage",stage).put("reason",reason)
        // A gesture already dispatched can still receive a callback.
        if (gesture?.has("delivered")==true) gesture=null
    }

    @Synchronized fun rotate(at:Long,shot:Int,screen:LabScreen,path:LabDrag,aim:PoolAutoAim,angle:Double,goal:Double,reset:Boolean=false) {
        gesture=event(at,shot,"ROTATE").put("before_deg",angle).put("goal_deg",goal)
            .put("turn_deg",aim.command).put("retry",path.retry).put("gain",aim.sensitivity)
            .put("memory",aim.fromMemory).put("drag_ms",path.duration(screen))
            .put("arc_part",path.sweep?.index).put("pivot_px",path.sweep?.let { screen.project(it.pivot).vector() })
            .put("path_px",path.sweep?.let { JSONArray(it.points.map { p -> screen.project(p).vector() }) })
            .put("screen",JSONArray(listOf(screen.sw,screen.sh)))
            .put("from_px",screen.project(path.from).vector()).put("to_px",screen.project(path.to).vector())
        if (reset) gesture?.put("reset",true)
        if (!reset && path.sweep!=null && path.sweep.index>0 && aiming.drags>0) {
            aiming.parts++
            gesture?.put("drag_no",aiming.drags)
        }
    }

    @Synchronized fun pressed(at:Long) {
        val row=gesture ?: return
        if (row.optBoolean("reset") || row.optInt("arc_part",-1)!=0 || row.has("drag_no")) return
        aiming.down(at)
        row.put("drag_no",aiming.drags).put("accepted_ms",(at-start).coerceAtLeast(0))
    }

    @Synchronized fun locked(at:Long,error:Double)=aiming.lock(at,error)

    @Synchronized fun control(action:LabAction,shot:Int) {
        when (action) {
            is LabAction.Rotate -> Unit // steer() already captured the optical baseline.
            is LabAction.Edit -> gesture=event(action.time,shot,"SETUP").put("operation",action.kind.name)
            is LabAction.Rack -> gesture=event(action.time,shot,"RACK")
            is LabAction.Shoot -> gesture=event(action.time,shot,"SHOOT")
                .put("power_pct",action.plan.target).put("angle_deg",action.plan.angle)
                .put("drag_ms",action.plan.dragMs).put("hold_ms",action.plan.holdMs)
            is LabAction.Spin -> gesture=event(action.time,shot,"SPIN")
                .put("selection",action.selection?.vector())
        }
    }

    @Synchronized fun delivered(at:Long,ok:Boolean) {
        val row=gesture
        if(ok && row!=null && !row.has("delivered") && row.optString("kind")=="ROTATE" && !row.optBoolean("reset")) {
            // Count the actual dispatched arc length, once per completed
            // segment; a rejected/uncalled or setup movement is not proof.
            val path=row.optJSONArray("path_px")
            if(path!=null) for(i in 1 until path.length()) {
                val a=path.getJSONArray(i-1);val b=path.getJSONArray(i)
                turnTravelPx+=kotlin.math.hypot(b.getDouble(0)-a.getDouble(0),b.getDouble(1)-a.getDouble(1))
            }
        }
        gesture?.put("delivered",ok)?.put("end_ms",(at-start).coerceAtLeast(0))
        if (!ok || gesture?.optString("kind")!="ROTATE") gesture=null
    }

    @Synchronized fun response(at:Long,delta:Double,learned:Boolean,command:Double?=null,observed:Double?=null) {
        if (learned && gesture?.has("drag_no")==true) aiming.learned++
        if ((gesture?.optInt("arc_part") ?: 0)>0 && command!=null && observed!=null)
            gesture?.put("sweep_turn_deg",command)?.put("sweep_response_deg",observed.rounded())
        gesture?.put("read_ms",(at-start).coerceAtLeast(0))?.put("response_deg",delta.rounded())
            ?.put("learned",learned)
        gesture=null
    }

    @Synchronized fun finish():JSONObject {
        // Keep the tail on a long session. Frame and shot budgets are
        // separate. Size the JSON once at close, outside the action loop.
        val rows=ArrayDeque<JSONObject>()
        var bytes=0
        for (row in events.asReversed()) {
            bytes+=row.toString().toByteArray().size+1
            if (bytes>30_000) break
            rows.addFirst(row)
        }
        return JSONObject().put("count",total).put("omitted",total-rows.size).put("events",JSONArray(rows))
            .put("aim",aiming.json())
    }
}
