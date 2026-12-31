package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

internal fun studyId()=UUID.randomUUID().toString()
internal data class StudyRun(
    val id:String, val group:String, val role:StudyRole, val original:Model,
    val candidate:StudyModel?, val duration:Long, val active:Long=0, val paused:Long=0,
    val trials:Int=0, val usable:Int=0, val board:String=studyId(), val quotaMb:Int=512,
    val controller:Model=original,val rackBlocked:Boolean=false,val drill:StudyDrill=StudyDrill.GAME,
    val editor:Boolean=drill!=StudyDrill.GAME,val cap:Int=60,
    val lockedPower:Int?=null,val manualSolo:Boolean=false
) {
    init {
        require(lockedPower==null || role==StudyRole.TRAIN && lockedPower in SoloPractice.MIN_POWER..cap)
        require(!manualSolo || drill==StudyDrill.SOLO && lockedPower!=null && editor)
    }
}
internal interface StudyJournal {
    fun prepare(id:String,board:String,at:Long,hypothesis:JSONObject)
    fun event(id:String,at:Long,state:String)
    fun finish(id:String,at:Long,result:EvidenceResult):EvidenceResult
    fun checkpoint(board:String,elapsed:Long,state:String,reason:String)
    fun telemetry(values:JSONObject) {}
    val loop:PracticeLoop? get()=null
}

/** One fresh capture grant. Resuming creates a new controller and fresh
 * track keys. No gesture or pre-pause coordinate is deserialised. */
internal class LearningSession(val run:StudyRun,private val journal:StudyJournal,private val clock:()->Long) {
    val loop get()=journal.loop?.takeIf { run.role==StudyRole.TRAIN }
    private var matched=true
    private val compare get()=run.editor && matched
    val controller get()=loop?.shooter(compare)?.model ?: run.controller
    val opponent get()=loop?.opponent(compare)?.model ?: run.candidate?.model

    // Manual play never moves the cue for a comparison. Keep the original
    // pair open and record other positions separately as winner-only FIT.
    fun manualLayout(d:Detection,angle:Double):Boolean {
        check(run.manualSolo && frozen==null)
        val first=loop?.first
        matched=first==null || comparable(d) && StudyLayout.read(first.getJSONObject("layout")).let {
            it.matches(d) && it.soloPower==run.lockedPower &&
                kotlin.math.abs(PoolAutoAim.error((it.target-it.cue).degrees(),angle))<=.30
        }
        return matched
    }
    val arranging get()=run.role==StudyRole.TRAIN && run.editor &&
        (run.drill!=StudyDrill.GAME || loop?.paired==true)
    private val reviews=SoloPractice.Reviews()
    fun nextLayout(spin:Boolean,skipped:Int):StudyLayout {
        check(arranging)
        val pending=loop?.first?.getJSONObject("layout")
        if (pending!=null) return StudyLayout.read(pending)
        val mode=if (run.drill==StudyDrill.GAME) StudyDrill.AUTO else run.drill
        val lesson=loop?.lessons ?: trials
        val goal=if (mode==StudyDrill.SOLO) {
            val level=SoloPractice.choose(run.cap,trials==0,lesson,skipped,curriculum,reviews)
            run.lockedPower?.let { level.copy(level=it) } ?: level
        } else StudyLayout.choose(mode,lesson+skipped,spin,curriculum)
        return if (loop?.paired==true) goal.copy(tolerance=StudyLayout.TOLERANCE/2) else goal
    }
    fun swipeProfile(screen:LabScreen,height:Int)=loop?.let {
        PoolSwipeMemory(it.touch,screen,height,fit=it.part(run.editor)==PracticePart.FIT)
    }
    fun comparable(d:Detection)=loop?.first?.let {
        PracticeLoop.comparable(it.getJSONObject("placement"),PracticeLoop.placement(d,run.cap))
    } ?: true
    private var recording:PracticeClip?=null
    fun recordingStarted(session:String,at:Long) {
        loop?.let { recording=PracticeClip(session,run,at,it) }
    }
    fun recordingReport()=recording?.finish(requireNotNull(loop),elapsed(),curriculum)
    var curriculum:JSONObject?=null
    var layout:StudyLayout?=null
    private var board=run.board
    private var keys=emptyList<Int>()
    private var current:Detection?=null
    private var track:StudyTrack?=null
    private var frozen:JSONObject?=null
    private var lastSave=0L
    private var frameCount=0L
    private var longIntervals=0L
    private var lastFrame=0L
    private var framesLost=0L
    private val response=ArrayDeque<Double>()
    private var sent=false
    private var delivered=false
    private var settled=false
    private var closed=false
    @Volatile private var start:Long?=null
    @Volatile private var stopped:Long?=null
    @Volatile private var command:String?=null
    @Volatile var trials=run.trials
        private set
    @Volatile var usable=run.usable
        private set
    @Volatile var lesson="สปินกลาง"
        private set
    @Volatile var feedback=""
        private set
    private data class Signal(val id:String,val at:Long,val state:String)
    private val signals=ConcurrentLinkedQueue<Signal>()
    fun elapsed(now:Long=clock())=run.active+(start?.let { ((stopped ?: now)-it).coerceAtLeast(0) } ?: 0)
    fun expired(now:Long=clock())=run.duration>0 && elapsed(now)>=run.duration
    fun live(at:Long,now:Long=clock())=stopped==null && !expired(now) && now-at in 0..200
    fun stop() { if (stopped==null) stopped=clock() }
    fun label():String {
        val secs=elapsed()/1000
        val hint=if (run.drill==StudyDrill.SOLO) "ขาว • รุ่น ${loop?.generation ?: 0}"
            else if (usable==0 && feedback.isNotBlank()) feedback else lesson
        return "${secs/60}:${(secs%60).toString().padStart(2,'0')} • $usable/$trials • $hint"
    }

    // Gesture callbacks run on main. Only this queue crosses to the worker.
    fun dispatched(ok:Boolean,at:Long) {
        command?.let { signals.add(Signal(it,at,if (ok) "SENT" else "REJECTED")) }
    }
    fun callback(ok:Boolean,at:Long) {
        command?.let { signals.add(Signal(it,at,if (ok) "DELIVERED" else "CANCELLED")) }
    }
    private fun drain() {
        while (true) {
            val s=signals.poll() ?: break
            journal.event(s.id,s.at,s.state)
            if (s.id==command) {
                if (s.state=="SENT") sent=true
                if (s.state=="DELIVERED") delivered=true
            }
        }
    }
    fun sample(at:Long,d:Detection?,trackKeys:List<Int>,moving:Boolean,settledResult:Boolean) {
        if (closed) return
        if (start==null) start=at
        if (lastFrame>0 && at-lastFrame !in 1..350) longIntervals++
        if (d==null) framesLost++
        lastFrame=at
        frameCount++
        if (response.size>=512) response.removeFirst()
        response.addLast((clock()-at).coerceAtLeast(0).toDouble())
        drain()
        current=d
        keys=trackKeys
        settled=settledResult
        if (sent && track?.sample(at,d,trackKeys,moving)==true)
            journal.event(requireNotNull(command),at,"MOVING")
        if (at-lastSave>=5000) {
            snapshot()
            journal.checkpoint(board,elapsed(),"RUNNING","")
            lastSave=at
        }
    }

    private fun snapshot() {
        val values=JSONObject().put("frames",frameCount).put("gaps",longIntervals)
            .put("unreadable",framesLost).put("response_window",response.size)
        if (response.isNotEmpty()) {
            val samples=response.toList()
            values.put("p50_ms",LearningBatch.quantile(samples,.50)).put("p95_ms",LearningBatch.quantile(samples,.95))
        }
        journal.telemetry(values)
    }

    fun prepare(action:LabAction,choice:LabChoice?,target:Int?,forecast:Trace?,shadow:Trace?,baseline:Trace?,unsafe:Boolean=false) {
        drain()
        check(frozen==null && stopped==null)
        if (run.manualSolo) {
            check(action is LabAction.Shoot)
            if (compare && loop?.first!=null) check(comparable(action.plan.frame) &&
                requireNotNull(layout).json().toString()==loop?.first?.getJSONObject("layout").toString())
        }
        if (action is LabAction.Shoot && run.lockedPower!=null) check(action.plan.target==run.lockedPower)
        val d=if (action is LabAction.Shoot) action.plan.frame else current
        val kind=when (action) {
            is LabAction.Shoot -> if (choice==null) "BREAK" else "SHOT"
            is LabAction.Edit -> "SETUP"
            is LabAction.Rack -> "RACK"
            is LabAction.Rotate -> "ROTATE"
            is LabAction.Spin -> "SPIN"
        }
        val id=studyId()
        val info=JSONObject().put("command_id",id).put("kind",kind).put("capture_ms",action.time)
            .put("screen",JSONArray(listOf(action.screen.sw,action.screen.sh)))
            .put("resolution",JSONArray(listOf(action.screen.w,action.screen.h)))
        if (arranging) {
            check(run.role==StudyRole.TRAIN && action !is LabAction.Rack)
            val goal=requireNotNull(layout)
            info.put("layout",goal.json())
            if (action is LabAction.Shoot) check(goal.matches(action.plan.frame) && (run.drill==StudyDrill.SOLO || comparable(action.plan.frame)) && choice!=null &&
                (goal.soloPower==null || goal.soloPower==choice.percent && choice.percent==action.plan.target) &&
                goal.accepts(choice.route) && (choice.spin-goal.spin).length()<=.10)
        } else check(action !is LabAction.Edit)
        if (d!=null) info.put("observations",PoolData.detection(d,action.screen.w,action.screen.h))
            .put("tracks",JSONArray(d.balls.mapIndexed { i,b ->
                JSONArray(listOf(keys.getOrNull(i) ?: -1,b.tint ?: -1,b.darkDisk,b.remembered))
            }))
        when (action) {
            is LabAction.Rotate -> info.put("from",action.path.from.vector()).put("to",action.path.to.vector())
                .put("pivot_px",action.path.sweep?.pivot?.vector()).put("goal_deg",action.path.sweep?.goal)
            is LabAction.Spin -> info.put("from",action.path.from.vector()).put("to",action.path.to.vector())
            is LabAction.Edit -> info.put("operation",action.kind.name).put("page",action.tools.page)
                .put("from",action.path.from.vector()).put("to",action.path.to.vector())
            is LabAction.Rack -> info.put("triangle",action.point.vector())
            is LabAction.Shoot -> {
                val frame=action.plan.frame
                check(forecast!=null && forecast.stopped && 0 !in forecast.potted)
                check(frame.balls.none { it.remembered } && keys.size==frame.balls.size)
                val cue=forecast.end.single { it.id==0 }.p
                lesson=if (run.drill==StudyDrill.SOLO) "ชิ่ง" else choice?.let { studyLesson(it.route,it.spin) } ?: "เปิดโต๊ะ"
                info.put("shot_id",studyId()).put("lesson",lesson).put("route",choice?.route?.kind)
                    .put("selection",if (choice==null) "RACK_OPEN" else if (run.drill==StudyDrill.SOLO) "SOLO_POWER" else if (choice.exploring) "TRAIN_COVERAGE" else "SAFE_ROUTE")
                    .put("goal_deg",choice?.route?.angle ?: action.plan.angle).put("target_pct",action.plan.target)
                    .put("target_index",target).put("controls",action.plan.json())
                    .put("object_stop",choice?.takeIf { target!=null }?.let { c -> forecast.end.singleOrNull {
                        it.id==c.route.ball && it.id !in forecast.potted }?.p?.xy() })
                    .put("spin_target",(choice?.spin ?: V.ZERO).vector())
                    .put("spin_basis",if (frame.ui.spin==null) "DEFAULT_CENTER" else "OBSERVED")
                    .put("prediction",forecast.json())
                    .put("model",controller.json()).put("cue_stop",cue.xy()).put("candidate_id",run.candidate?.id)
                    .put("experimental_bend",run.candidate?.history?.opt("experimental_bend"))
                    .put("candidate_stop",shadow?.takeIf { it.stopped && 0 !in it.potted }?.end?.singleOrNull { it.id==0 }?.p?.xy())
                    .put("candidate_scratch",shadow?.potted?.contains(0)).put("unsafe",unsafe)
                    .put("candidate_object_stop",choice?.takeIf { target!=null }?.let { c -> shadow?.end?.singleOrNull {
                        it.id==c.route.ball && shadow.stopped && it.id !in shadow.potted }?.p?.xy() })
                    .put("candidate_prediction",shadow?.json())
                    .put("baseline_prediction",baseline?.takeIf { it!==forecast }?.json())
                    .put("baseline_stop",baseline?.takeIf { it.stopped && 0 !in it.potted }?.end?.singleOrNull { it.id==0 }?.p?.xy())
                    .put("height_px",frame.table.h)
                loop?.let { state ->
                    if (choice!=null) {
                        val shooter=state.shooter(compare)
                        info.put("partition",state.part(compare).name).put("shooter",shooter.id)
                            .put("trial",state.candidate?.id).put("candidate_id",state.opponent(compare)?.id)
                            .put("weights",shooter.json()).put("opponent",state.opponent(compare)?.json())
                            .put("placement",PracticeLoop.placement(frame,run.cap))
                            .put("paired_with",state.first?.takeIf { compare }?.getString("shot_id"))
                    }
                }
                if (run.drill==StudyDrill.SOLO) {
                    info.put("solo_reference",run.original.k.speed).put("manual_solo",run.manualSolo)
                        .put("locked_pct",run.lockedPower)
                    if (PoolMouths.read(frame.pockets)?.recessed==true)
                        info.put("release_prior_h_s",SoloPractice.release(action.plan.target*.01,controller,run.original.k.speed))
                }
                track=StudyTrack(action.time,frame,keys,target)
            }
        }
        info.put("lock_ms",clock())
        journal.prepare(id,board,action.time,info)
        command=id
        sent=false
        delivered=false
        if (action is LabAction.Shoot || action is LabAction.Rack || action is LabAction.Edit) frozen=info
    }
    /** The journaled proposal expired before Android received a DOWN.
     * Close it as a cancelled (non-learning) proposal; never reuse its plan. */
    fun cancelUnsent() {
        drain()
        val id=command ?: return
        check(!sent && !delivered)
        journal.finish(id,clock(),EvidenceResult("CANCELLED",JSONObject().put("reason","STALE_FRAME")))
        frozen=null
        track=null
        command=null
    }
    fun abandonSetup() {
        drain()
        if (frozen?.optString("kind")!="SETUP") return
        journal.finish(requireNotNull(command),clock(),EvidenceResult("INTERRUPTED",
            JSONObject().put("reason","SETUP_UNCONFIRMED").put("delivered",delivered)))
        frozen=null
        command=null
    }
    fun placed(action:LabAction.Edit,d:Detection) {
        drain()
        val previous=requireNotNull(frozen)
        check(sent && delivered && previous.getString("kind")=="SETUP" && action.kind.name==previous.getString("operation"))
        val result=JSONObject().put("reason","SETUP").put("operation",action.kind.name)
            .put("observed",PoolData.detection(d,action.screen.w,action.screen.h))
            .put("matched",action.layout.matches(d))
        journal.finish(requireNotNull(command),clock(),EvidenceResult("PLACED",result))
        frozen=null
        if (action.kind==TableEdit.CLEAR || action.kind==TableEdit.ADD) board=studyId()
        journal.checkpoint(board,elapsed(),"RUNNING","")
    }
    fun racked() {
        drain()
        check(frozen?.optString("kind")=="RACK" && sent && delivered)
        val next=studyId()
        journal.finish(requireNotNull(command),clock(),EvidenceResult("RACKED",
            JSONObject().put("reason","RACK").put("next_board",next).put("count",16)))
        board=next
        frozen=null
        journal.checkpoint(board,elapsed(),"RUNNING","")
    }
    fun complete(record:JSONObject):EvidenceResult? {
        drain()
        val pending=frozen ?: return null
        val motion=track ?: return null
        if (stopped!=null || expired()) return null
        val id=requireNotNull(command)
        if (motion.motion && settled) journal.event(id,clock(),"SETTLED")
        val judged=motion.judge(pending,record,sent && delivered,settled)
        if (run.role==StudyRole.VALIDATION && run.candidate!=null && stopped==null && !expired())
            motion.curveReplay(pending,judged,run.candidate)
        val result=journal.finish(id,clock(),judged)
        if (run.drill==StudyDrill.SOLO && pending.has("partition")) {
            val data=result.data
            val basis=when {
                !result.usable -> "SKIP"
                data.optBoolean("solo_endpoint") -> "STOP"
                else -> "PATH"
            }
            record.put("solo_result",JSONObject().put("basis",basis).put("reason",data.getString("reason"))
                .put("partition",pending.getString("partition")).put("target_pct",pending.getInt("target_pct"))
                .put("measured_pct",data.opt("measured_pct")).put("cue_stop",pending.getJSONArray("cue_stop"))
                .put("error_h",data.opt("error_h")).put("generation",loop?.generation ?: 0))
        }
        recording?.shot(pending,result,requireNotNull(loop))
        if (sent) trials++
        if (sent && run.drill==StudyDrill.SOLO && run.role==StudyRole.TRAIN && pending.optString("partition")=="FIT")
            reviews.record(pending.getInt("target_pct"),result.data.optDouble("error_h").takeIf { result.usable })
        if (run.role==StudyRole.TRAIN && pending.optString("partition","FIT")=="FIT" && result.usable &&
            result.data.optJSONObject("topics")?.optString("cue_motion")=="OK" &&
            (run.drill!=StudyDrill.SOLO || result.data.optBoolean("solo_valid")) && result.data.has("error_h")) {
            curriculum?.let { plan ->
                val key=StudyPlan.key(lesson,pending.getInt("target_pct"))
                // Only a new run can add a group. Reopening a paused one
                // keeps the original group and advances the lesson ages.
                for (topic in plan.keys()) plan.optJSONObject(topic)?.let { item ->
                    item.put("since",item.optInt("since")+1)
                }
                val row=plan.optJSONObject(key) ?: JSONObject().put("groups",0)
                val value=result.data.getDouble("error_h")
                if (!row.optBoolean("current")) row.put("current",true).put("groups",row.optInt("groups")+1)
                row.put("error",.75*row.optDouble("error",value)+.25*value).put("since",0)
                plan.put(key,row).put("seen",plan.optInt("seen")+1)
            }
        }
        if (result.usable) usable++
        feedback=studyHint(result.data.optString("reason"))
        frozen=null
        track=null
        journal.checkpoint(board,elapsed(),"RUNNING","")
        return result
    }
    fun close(state:String,reason:String) {
        if (closed) return
        stop()
        drain()
        if (frozen!=null) {
            val phase=if (sent) "INTERRUPTED" else "CANCELLED"
            journal.finish(requireNotNull(command),clock(),EvidenceResult(phase,
                (track?.audit() ?: JSONObject()).put("reason",phase).put("delivered",delivered)))
        }
        snapshot()
        journal.checkpoint(board,elapsed(),state,reason)
        closed=true
    }
}

internal fun studyLesson(route:LabRoute,spin:V)=when {
    spin.x!=0.0 && spin.y!=0.0 -> "สปินผสม"
    spin.x!=0.0 -> if (spin.x>0) "สปินขวา" else "สปินซ้าย"
    spin.y!=0.0 -> if (spin.y>0) "สปินบน" else "สปินล่าง"
    route.second!=null -> "ชนต่อ"
    route.kick!=null && route.bank -> "หลายขอบ"
    route.bank || route.kick!=null -> "ชิ่ง"
    route.cut<.10 -> "ชนตรง"
    else -> "ชนเฉียง"
}
