package com.wutflow.app.pool

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

// Only fixed categories go into the optional recording, never raw UI text.
internal enum class LabStop { ENDED, USER, CONTROL, VISION, MOVED, AIM, NO_RESPONSE, TIMEOUT, CHECK, LIMIT }

/** The WP worker owns all planning and persistence. Only a fresh frame
 * may propose one action. The UI thread consumes that exact proposal once.
 * STOP is terminal, including while a search or a gesture is in flight. */
internal class PoolAutoPlay(val settings:LabSettings,private val dataset:PoolAutoDataset,
    private val practice:PowerPractice,val learning:LearningSession?=null,val grid:GridSession?=null) {
    init {
        require(settings.learning==(learning!=null))
        require(grid==null || settings.untimed && learning==null && settings.cap==100 &&
            !settings.spin && !settings.fixed)
    }
    private enum class Stage { WAIT, WAIT_TURN, RACK, SEARCH, SPIN_OPEN, SPIN_VERIFY, AIM, WAIT_AIM, WAIT_ROUTE, TRACK }
    private var stage=Stage.WAIT
    val stageName get()=if (running) stage.name else "STOP"
    private val memory by lazy {
        if (learning==null) dataset.memory() else PoolExperiment(JSONObject().put("curriculum",learning.curriculum))
    }
    private data class Halt(val reason:String,val code:LabStop)
    private val halt=AtomicReference<Halt?>()
    private val pending=AtomicReference<LabAction?>()
    @Volatile private var busy=false
    @Volatile private var after=0L
    @Volatile private var status="รอภาพโต๊ะ"
    val running get()=halt.get()==null
    val label get()=halt.get()?.let { "หยุด • ${it.reason}" } ?: status
    val stopCode get()=halt.get()?.code
    private var trial:LabTrial?=null
    private var cueStop:V?=null
    private var reference:Detection?=null
    private var search:PoolShotOptimizer?=null
    private var aim=PoolAutoAim()
    private var refineAim=false
    private var bestMiss=Double.POSITIVE_INFINITY
    private var calibration:PoolSwipeMemory?=null
    private var turn=PoolTurnGuard()
    @Volatile private var practiceReady=false
    private val canAct get()=if (settings.untimed) practiceReady else turn.signal==PoolTurnGuard.Signal.LEFT
    private val shotLabel get()=when {
        learning?.run?.drill==StudyDrill.SOLO -> "ขาว • รุ่น ${learning.loop?.generation ?: 0} • ช็อต ${count+1}"
        settings.untimed -> "ฝึก • ช็อต ${count+1}"
        else -> "${count+1}/${settings.limit}"
    }
    private var computeNs=0L
    private var rotating=false
    data class TurnFrame(val at:Long,val detection:Detection?)
    @Volatile var turnFrame:TurnFrame?=null
        private set

    /** During a held turn the worker only publishes current optical feedback.
     * The service owns this pointer until the final UP. */
    fun continued(part:PracticeSweep,s:LabScreen,ended:Long,read:Long) {
        if (!busy || !rotating || !running) return
        trace?.delivered(ended,true)
        trace?.response(read,PoolAutoAim.error(part.before,requireNotNull(lastPart).before),false)
        aim.continued(part)
        lastPart=part
        trace?.rotate(read,count+1,s,part.drag(),aim,part.before,part.goal)
    }
    private var lastPart:PracticeSweep?=null
    @Volatile private var rotationEnd:Long?=null
    @Volatile var trace:PoolPlayTrace?=null
    private var silentAngle:Double?=null
    private var changedAngle:Double?=null
    private var screen:LabScreen?=null
    private var first=0L
    private var last=0L
    private var count=0
    private var openingAllowed=true
    private val rack=PoolPracticeRack()
    private var setup:StudyTable?=null
    private var soloSetupTried=false
    private var soloSetupAt=0L
    private data class SoloKey(val ball:Ball,val shot:Shot,val holes:List<V>,val model:Model,
                               val expert:PoolExpertModel)
    private val soloPredictions=linkedMapOf<SoloKey,Trace>()
    private val staleSolo=AtomicReference<LabAction?>()
    private var skipped=0
    val soloTraining get()=learning?.run?.drill==StudyDrill.SOLO
    val manualSolo get()=learning?.run?.manualSolo==true
    private data class ManualPull(val plan:PowerPlan,val pressed:Long?=null)
    private val manual=AtomicReference<ManualPull?>()
    fun manualReady(now:Long)=manualSolo && running && !busy && pending.get()==null &&
        manual.get()?.let { it.pressed==null && now-it.plan.capturedAt in 0..200 }==true

    // W authorizes just one verification on the next live frame. This
    // button cannot arm a future shot while moving or before a plan exists.
    fun pressW(now:Long):Boolean {
        val ready=manual.get() ?: return false
        if (!manualReady(now) || ready.pressed!=null || now-ready.plan.capturedAt !in 0..200) return false
        return manual.compareAndSet(ready,ready.copy(pressed=now))
    }

    private val drills get()=learning?.arranging==true && !soloTraining
    private val continuousPlay get()=continuousPractice && grid==null
    val continuousPractice get()=settings.untimed && settings.mode==LabMode.PLAY && learning==null
    private val setupPending get()=drills && stage==Stage.WAIT && setup?.ready!=true
    private fun arrange(image:Pixels,s:LabScreen,at:Long,d:Detection?,stableFrame:Boolean):LabAction? {
        val session=requireNotNull(learning)
        val table=setup ?: StudyTable(session.nextLayout(settings.spin,skipped)).also { setup=it; session.layout=it.goal }
        val queued=pending.get() as? LabAction.Edit
        if (queued!=null) {
            if (at-queued.time !in 0..200 || !stableFrame || !table.current(image,d))
                return abort("ภาพเปลี่ยนก่อนจัดลูก",LabStop.CONTROL)
            return null
        }
        if (busy || at<after) return null
        if (at-first>45000) return abort("ยืนยันโต๊ะฝึกไม่ได้ • ตรวจแถบจัดลูก",LabStop.TIMEOUT)
        practiceReady=d?.positionsOnly==true
        val action=table.observe(image,s,at,d,stableFrame,session::placed)
        table.failure?.let { return abort(it,LabStop.CHECK) }
        status=table.status
        if (table.ready) {
            openingAllowed=false
            recovering=true
            reference=null
            stable=0
            first=at
        }
        return action?.let { offer(it) }
    }
    // Allow starting on a cleared table, or continuing after the last
    // object. Loss of the entire field mid-game must not reset it.
    private var rackAllowed=learning?.run?.rackBlocked!=true
    private var stable=0
    // The game saves the release point, including a drag back to centre.
    // A failed Android dispatch leaves the actual release point unknown.
    private var draggingSpin:V?=null
    @Volatile var selectedSpin:V?=null
        private set
    val selectingSpin get()=stage==Stage.SPIN_OPEN || stage==Stage.SPIN_VERIFY
    private var spinCommanded=false
    private var offCentre=false

    // A new turn starts at centre. A hidden button doesn't change it.
    // Keep the camera observation unmodified for the power gate and logs.
    private fun usesCentre(d:Detection)=(learning==null || !settings.spin) && settings.mode==LabMode.PLAY && d.positionsOnly &&
        !spinCommanded && !offCentre && d.ui.spin==null

    private var previousSpin:LabDrag?=null
    // Failed completed shots are observational evidence, not a reason to
    // terminate a session or reuse coordinates from the previous shot.
    private var recovering=false
    private var cueReacquire=false
    // A red mark bars this first target for the current turn only. The
    // disk remains in the simulation, including later incidental contacts.
    private val prohibited=mutableListOf<Reading>()

    private val rings=PoolTurnRings()
    private var updatedRings=false

    /** Called on the cleaned capture, including the frames at the end of
     * TRACK before complete() transitions to the next search. */
    fun observeRings(image:Pixels,d:Detection?) {
        if (!running || settings.untimed || settings.mode!=LabMode.PLAY || d==null ||
            stage!=Stage.WAIT && stage!=Stage.TRACK && stage!=Stage.WAIT_ROUTE && stage!=Stage.SEARCH && stage!=Stage.AIM) return
        if (rings.observe(image,d)) updatedRings=true
    }

    fun preview(d:Detection,expert:PoolExpertModel=PoolExpertModel()):PoolFocus? {
        if (running && soloTraining && stage==Stage.WAIT && !d.ui.placing && !d.ui.aimOnly &&
            d.ui.prohibited==null && d.pockets.size==6 && (d.ui.spin ?: V.ZERO)==V.ZERO) {
            val b=d.balls.singleOrNull()?.takeIf { it.number==0 && !it.remembered && it.confidence>=.74 } ?: return null
            val heading=d.ui.aimAngle ?: d.ui.cueAngle ?: return null
            val session=requireNotNull(learning)
            val pct=session.run.lockedPower ?: practice.target
            if (pct !in 10..100) return null
            val body=Ball(0,b.center,b.radius)
            val trace=soloPrediction(body,d.pockets,Shot(heading,pct*.01),session.controller,expert)
            return PoolFocus.fromTrace(listOf(body),trace,pct,pockets=d.pockets)
        }
        if (!running || stage!=Stage.AIM || updatedRings || d.ui.placing || d.ui.prohibited!=null) return null
        val solver=search ?: return null
        val c=solver.winner ?: return null
        // Once aligned, use the measured game line and the actual pull.
        val angle=d.ui.aimAngle ?: return null
        if (c.route.kick==null && abs(PoolAutoAim.error(c.route.angle,angle))<=PoolAutoAim.TOLERANCE ||
            reference?.let { sameTable(it,d) }!=true) return null
        return solver.preview(d)
    }

    private fun tracking(d:Detection?=null,hit:Reading?=null) {
        // The next turn can flash before the previous result settles.
        if (d!=null && hit!=null) rings.release(d,hit) else rings.reset()
        updatedRings=false
        rackAllowed=d?.balls?.size==2 || setup?.goal?.cueOnly==true
        stage=Stage.TRACK
    }

    fun report(decision:JSONObject,d:Detection?=null) {
        val current=stageName
        decision.put("lab_stage",current)
        if (d?.ui?.placing==true) decision.put("lab_cue","PLACING")
        else if (d?.ui?.aimOnly==true) decision.put("lab_cue","AIM_ONLY")
        if (d!=null && usesCentre(d)) decision.put("lab_spin_basis","DEFAULT_CENTER")
        selectedSpin?.let { decision.put("lab_spin_selected",it.vector()) }
        if (rings.targets.isNotEmpty()) decision.put("lab_target_basis","WHITE_RIM")
        else if (d!=null && stage!=Stage.TRACK && rings.eligible(d).isNotEmpty())
            decision.put("lab_target_basis","PRIOR_WHITE_RIM")
        if (!settings.untimed && stage!=Stage.TRACK) decision.put("lab_clock",turn.signal.name).put("lab_green",turn.remaining)
        if (current=="WAIT_AIM") decision.put("lab_wait","AIM_RESPONSE")
        if (current=="WAIT_ROUTE") decision.put("lab_wait","NO_SAFE_ROUTE")
        if (cueReacquire && current=="WAIT") decision.put("lab_wait","CUE_REACQUIRE")
        // Like the measured frame, this describes the state BEFORE the next
        // action. End-of-session diagnostics carry the terminal decision.
        if (current=="AIM") {
            decision.put("lab_goal_deg",grid?.goal?.let { g->g.angle(grid.placed ?: g.point) } ?: search?.winner?.route?.angle)
                .put("lab_turn_deg",aim.command)
                .put("lab_turns",aim.moves)
                .put("lab_retries",aim.retries)
                .put("lab_bank",search?.winner?.route?.bank)
                .put("lab_route",search?.winner?.route?.kind)
                .put("lab_kick_rail",search?.winner?.route?.kick)
        }
    }

    fun stop(reason:String,code:LabStop=LabStop.ENDED) {
        manual.set(null)
        if (halt.compareAndSet(null,Halt(reason,code))) learning?.stop()
        pending.set(null)
    }
    fun claim(action:LabAction,now:Long):Boolean {
        if (manualSolo && (action !is LabAction.Shoot || action.plan.target!=learning?.run?.lockedPower)) return false
        if (learning?.live(action.time,now)==false || !running || busy || !canAct || now-action.time !in 0..200 || !pending.compareAndSet(action,null)) return false
        busy=true
        rotating=action is LabAction.Rotate
        lastPart=(action as? LabAction.Rotate)?.path?.sweep
        turnFrame=null
        draggingSpin=(action as? LabAction.Spin)?.selection
        return running
    }
    /** Main thread rejection due solely to the old capture, before claim.
     * Finish the cancelled journal entry on the worker, never dispatch it. */
    fun deferStaleSolo(action:LabAction,now:Long):Boolean =
        (soloTraining || grid!=null) && now-action.time>200 && pending.compareAndSet(action,null) &&
            staleSolo.compareAndSet(null,action)
    fun blockedPlacement(action:LabAction.Edit):Boolean =
        grid!=null && pending.compareAndSet(action,null) && staleSolo.compareAndSet(null,action)

    fun delivered(ok:Boolean,at:Long) {
        learning?.callback(ok,at)
        if (!ok) stop("ส่งคำสั่งไม่สำเร็จ",LabStop.CONTROL)
        else if (running) draggingSpin?.let { selectedSpin=it }
        draggingSpin=null
        trace?.delivered(at,ok)
        if (rotating) {
            rotationEnd=at.takeIf { ok && running }
        }
        after=at+if (rotating) 80 else 140
        rotating=false
        lastPart=null
        turnFrame=null
        busy=false
    }
    private fun offer(action:LabAction,choice:LabChoice?=null,target:Int?=null,
                      forecast:Trace?=null,shadow:Trace?=null,baseline:Trace?=null):LabAction? {
        if (!running || !canAct || !pending.compareAndSet(null,action)) return null
        if (learning!=null) {
            try {
                learning.prepare(action,choice,target,forecast,shadow,baseline,
                    if (soloTraining) forecast?.potted?.contains(0)==true || shadow?.let { !it.stopped || 0 in it.potted }==true
                    else shadow!=null && choice!=null && search?.safe(shadow,choice)!=true)
            } catch (_:Exception) {
                return abort("บันทึกก่อนสั่งไม่ได้ • ตรวจพื้นที่และหลักฐาน",LabStop.CONTROL)
            }
            if (!running || !learning.live(action.time)) {
                if (soloTraining && running) {
                    pending.compareAndSet(action,null)
                    learning.cancelUnsent()
                    setup=null
                    return recheck(reason="STALE_SOLO")
                }
                return abort("ภาพหมดอายุก่อนส่ง • ตรวจสนามใหม่",LabStop.VISION)
            }
        }
        trace?.control(action,count+1)
        return action
    }
    private fun abort(reason:String,code:LabStop=LabStop.CHECK):LabAction? { stop(reason,code);return null }
    private fun aimFailed(d:Detection,opening:Boolean=false):LabAction? = when {
        aim.unresponsive && !drills && settings.mode==LabMode.PLAY && d.positionsOnly -> {
            // Never send an unbounded stream of swipes. Keep observing on
            // the same table until actual rotation, then plan from scratch.
            pending.set(null)
            search=null
            silentAngle=d.ui.aimAngle
            changedAngle=null
            reference=d
            stage=Stage.WAIT_AIM
            status="รอไม้ขยับ • เลื่อนไม้เล็กน้อยเพื่อเล่นต่อ"
            null
        }
        aim.unresponsive -> abort("ไม้ไม่ขยับหลังลาก 2 ครั้ง • ตรวจการเล็งในเกม",LabStop.NO_RESPONSE)
        continuousPlay && d.positionsOnly && !opening -> waitForRoute(d)
        opening -> abort("ยืนยันแนวเปิดโต๊ะไม่ได้",LabStop.AIM)
        else -> abort("ยืนยันมุมไม่ได้",LabStop.AIM)
    }
    private fun persistSwipes() {
        if (learning!=null) return
        val profile=calibration ?: return
        if (profile.dirty) {
            dataset.saveCueMemory(memory)
            profile.saved()
        }
    }

    // Worker thread, ordered after the last frame preceding the touch.
    // Drop unclaimed controls. Never repeat an already dispatched stroke
    // or rack tap just because the status strip moved.
    fun stripTouched() {
        if (!running) return
        if (grid!=null) {
            pending.getAndSet(null)?.let{staleSolo.set(it)}
            practiceReady=false
            last=0
            return
        }
        if (learning!=null) {
            stop("พักห้องฝึก • ยืนยันสนามใหม่",LabStop.CONTROL)
            return
        }
        val queued=pending.getAndSet(null)
        rack.reset()
        previousSpin=null
        practiceReady=false
        if (queued!=null || stage!=Stage.TRACK && stage!=Stage.RACK && !selectingSpin) {
            if (queued is LabAction.Shoot) interrupt()
            if (queued is LabAction.Spin && queued.selection==null) spinCommanded=false
            recheck(reason="CONTROL")
        }
        // The capture service intentionally pauses frames during a drag.
        // Keep the clock deadline and the normal gap check on later frames.
        last=0L
    }

    fun interrupt() {
        persistSwipes()
        val t=trial ?: return
        trial=null
        dataset.finish(t,null,LabResult("INTERRUPTED"),memory)
    }
    fun sample(at:Long,d:Detection?,keys:List<Int>,moving:Boolean=false,settled:Boolean=false) {
        trial?.observe(at,d,keys)
        learning?.sample(at,d,keys,moving,settled)
    }

    /** Return permission for the existing measured physics learner, never
     * a permission to shoot. A failed action cannot score a later shot. */
    fun complete(shot:JSONObject):Boolean {
        val action=shot.optJSONObject("power_action") ?: return false
        if(grid!=null) {
            if(stage!=Stage.TRACK)return false
            val accepted=grid.finish(shot)
            grid.reset(accepted)
            if(accepted)count++
            status=if(accepted)"ยืนยัน ${grid.book.count} • ตรวจสนาม" else "หลักฐานไม่ครบ • จัดโจทย์ใหม่"
            stage=Stage.WAIT
            practiceReady=false
            stable=0
            aim=PoolAutoAim()
            rotationEnd=null
            if(accepted && grid.book.done)stop("ข้อมูลครบและผลทดสอบคงที่",LabStop.LIMIT)
            return false
        }
        if (!running || stage!=Stage.TRACK) return false
        if (learning!=null) {
            val judged=learning.complete(shot)
            if (soloTraining && judged!=null) {
                shot.put("study_topics",judged.data.optJSONObject("topics"))
                nextShot(recover=true)
            } else if (judged==null || !judged.data.optBoolean("settled") ||
                judged.data.optString("reason") in setOf("NO_MOTION","CONTROL") && !judged.data.has("moving_ms"))
                stop("ยืนยันการเคลื่อนหรือหยุดไม่ได้ • ตรวจสนามใหม่",LabStop.CHECK)
            else {
                shot.put("study_topics",judged.data.optJSONObject("topics"))
                nextShot(recover=true)
            }
            return false
        }
        if (reference?.packed==true || search?.byPosition==true) {
            // A settled result can start a fresh positional search. Do not
            // train numbered endpoints or infer pots from missing labels.
            val target=search?.winner?.percent ?: settings.cap
            val measured=action.optDouble("measured_pct")
            val after=shot.optJSONObject("actual_results")?.optJSONArray("balls")
            val powerFailed=action.optString("status")!="MEASURED" ||
                action.optInt("target_pct")!=target || !measured.isFinite() ||
                abs(measured-target)>2 || measured>settings.cap
            reference?.let { before -> shot.optJSONObject("actual_results")?.let { result ->
                shot.put("positional_outcome",PoolPositionalOutcome.read(before,result))
            } }
            val choice=search?.winner
            val predicted=cueStop
            if (predicted!=null && choice!=null && !powerFailed && memory.observeCue(choice,predicted,shot))
                dataset.saveCueMemory(memory)
            val cueMissing=after==null ||
                (0 until after.length()).none { after.getJSONArray(it).getInt(0)==0 }
            // No post-shot result means dispatch/motion itself was not
            // confirmed. Never fire another stroke on that evidence alone.
            if (after==null) {
                stop("ยืนยันการเคลื่อนหลังแทงไม่ได้ • ตรวจโต๊ะอีกครั้ง",LabStop.CHECK)
            }
            val reason=when {
                after==null -> "NO_SHOT_EVIDENCE"
                powerFailed -> "POWER"
                cueMissing -> "CUE_REACQUIRE"
                shot.optString("failed_cases")!="none" -> "UNCERTAIN"
                else -> "FRESH_TABLE"
            }
            shot.put("lab_recovery",JSONObject().put("reason",reason)
                .put("continue",after!=null && (settings.untimed || count+1<settings.limit)).put("learn",false))
            nextShot(recover=after!=null)
            return false
        }
        val t=trial ?: return false
        val result=if (running) t.evaluate(shot) else LabResult("INTERRUPTED")
        shot.put("lab",t.summary(result))
        if (running) memory.record(settings,t.choice.key,result)
        dataset.finish(t,shot,result,memory)
        trial=null
        val pots=shot.optJSONArray("potted")
        val end=pots!=null && (0 until pots.length()).any { pots.getInt(it)==8 }
        val observed=shot.optJSONObject("actual_results")?.optJSONArray("balls")!=null
        // Keep the failed attempt and its measured control error in the
        // report, without treating it as a valid physics-learning example.
        if (!observed) stop("ยืนยันการเคลื่อนหลังแทงไม่ได้ • ตรวจโต๊ะอีกครั้ง",LabStop.CHECK)
        else if (end)
            stop("จบเกม • ตรวจโต๊ะใหม่")
        else if (!result.learn || result.scratch || end) shot.put("lab_recovery",
            JSONObject().put("reason",if (result.scratch || end) "FOUL_OR_TURN" else result.reason)
                .put("continue",count+1<settings.limit).put("learn",false))
        nextShot(recover=observed && (!result.learn || result.scratch || end))
        return result.learn && !result.scratch && !end
    }

    private fun nextShot(recover:Boolean=false) {
        setup=null
        soloSetupTried=false
        soloSetupAt=0L
        soloPredictions.clear()
        learning?.layout=null
        skipped=0
        recovering=recover
        spinCommanded=false
        selectedSpin=null
        cueStop=null
        offCentre=false
        cueReacquire=false
        prohibited.clear()
        count++
        openingAllowed=false
        turn=PoolTurnGuard()
        practiceReady=false
        rotationEnd=null
        if (!settings.untimed && count>=settings.limit) stop("ครบ $count ช็อต",LabStop.LIMIT)
        stage=Stage.WAIT
        silentAngle=null
        reference=null
        search=null
        first=0L
        stable=0
        aim=PoolAutoAim()
        status="เล่นแล้ว $count • รอโต๊ะ"
    }

    private fun recheck(cueLost:Boolean=false,reason:String=if (cueLost) "CUE" else "LAYOUT"):LabAction? {
        trace?.recheck(last,count+1,stage.name,reason)
        rotationEnd=null
        if (cueLost) { recovering=true; cueReacquire=true }
        stage=Stage.WAIT
        silentAngle=null
        reference=null
        stable=0
        search=null
        aim=PoolAutoAim()
        first=last
        status=if (cueLost) "รอลูกขาว • ตรวจโต๊ะใหม่เมื่อข้อความหาย" else "ตรวจแนวแทงใหม่"
        return null
    }

    // In continuous practice, a swipe near the cue can briefly look like
    // ball motion to the tracker. Actual unexpected motion is also possible.
    // Neither is permission to shoot: revoke the old plan and wait for four
    // new stationary observations on the same table. Keep the strict stop
    // for timed play, isolated study drills, and an unrecognisable table.
    private fun moved(d:Detection,reason:String):LabAction? {
        if (settings.untimed && settings.mode==LabMode.PLAY && !drills && learning==null &&
            d.positionsOnly && reference?.let { sameTable(it,d) }==true &&
            stage in setOf(Stage.SEARCH,Stage.AIM,Stage.SPIN_VERIFY)) {
            pending.set(null)
            recovering=true
            recheck(reason="MOVED")
            status="รอลูกหยุด • ตรวจตำแหน่งใหม่"
            return null
        }
        return abort(reason,LabStop.MOVED)
    }

    private fun waitForPlacement():LabAction? {
        pending.set(null)
        recheck(cueLost=true,reason="PLACEMENT")
        status="วางลูกขาวให้เสร็จก่อน"
        return null
    }

    // Never let the opponent's table, white rings or spin become our next
    // shot. A missing timer revokes a pending gesture immediately as well.
    private fun waitForTurn():LabAction? {
        rack.reset()
        pending.set(null)
        if (stage!=Stage.WAIT_TURN) {
            recheck(reason="TURN")
            stage=Stage.WAIT_TURN
            rings.reset()
            updatedRings=false
            previousSpin=null
        }
        if (turn.signal==PoolTurnGuard.Signal.RIGHT) {
            prohibited.clear()
            selectedSpin=null
            spinCommanded=false
            offCentre=false
        }
        status=if (settings.untimed) "รอโต๊ะฝึก • เปิดโต๊ะเต็มจอ"
            else if (turn.signal==PoolTurnGuard.Signal.RIGHT) "รอเทิร์นเรา • อีกฝ่ายกำลังเล่น"
            else "รอกรอบเขียวเคลื่อนที่ • โปรไฟล์ซ้าย"
        return null
    }

    // No legal path on this layout is not a terminal device failure.
    // Never send another gesture or rerun the same failed search until
    // the table, legal highlight or actual aim provides new evidence.
    private fun waitForRoute(d:Detection):LabAction? {
        pending.set(null)
        search=null
        reference=d
        silentAngle=d.ui.aimAngle
        changedAngle=null
        stage=Stage.WAIT_ROUTE
        status="ยังไม่มีแนวปลอดภัย • ขยับไม้เพื่อหาแนวใหม่"
        return null
    }

    /** Resume on a newly readable heading or a small but repeatable
     * adjustment. A single noisy sample cannot start another swipe loop. */
    private fun newHeading(d:Detection):Boolean {
        val angle=d.ui.aimAngle
        val prior=changedAngle
        changedAngle=null
        if (angle==null) return false
        val old=silentAngle ?: return true
        val delta=abs(PoolAutoAim.error(angle,old))
        if (delta>.35) return true
        if (!continuousPlay || delta<=.12 || d.ui.cueAngle?.let {
                abs(PoolAutoAim.error(angle,it))<=2.0 }!=true) return false
        changedAngle=angle
        return prior!=null && abs(PoolAutoAim.error(angle,prior))<=.06
    }

    private fun sameTable(before:Detection,d:Detection):Boolean {
        if (PoolMouths.read(d.pockets)==null || before.pockets.size!=d.pockets.size ||
            before.pockets.any { p -> d.pockets.none { (it-p).length()<.018 } }) return false
        val a=before.table
        val b=d.table
        return maxOf(abs(a.t-b.t),abs(a.l-b.l),abs(a.r-b.r),abs(a.b-b.b))<=3
    }

    private fun same(before:Detection,d:Detection,turning:Boolean=stage==Stage.AIM,
                     recheckOnly:Boolean=false):Boolean {
        if (before.packed!=d.packed) return false
        if (before.pockets.any { p->d.pockets.none { (it-p).length()<.018 } }) return false
        val a=before.table
        val b=d.table
        if (maxOf(abs(a.t-b.t),abs(a.l-b.l),abs(a.r-b.r),abs(a.b-b.b))>3) return false
        val matched=BooleanArray(d.balls.size)
        val turningFrom=before.takeIf { turning && !it.packed }
        for (ball in before.balls) {
            val i=matchingDisk(d,ball,turningFrom,recheckOnly) ?: return false
            if (matched[i]) return false
            if (settings.untimed && ball.blackCandidate!=d.balls[i].blackCandidate) return false
            matched[i]=true
        }
        // A new physical blocker must be considered even if another is covered.
        return matched.all { it }
    }

    private fun steer(d:Detection,s:LabScreen,at:Long,patch:AimPatch?,goal:Double,target:Int,kick:Int?=null,
                      shortCut:Boolean=false):AimStep {
        val angle=requireNotNull(d.ui.aimAngle)
        // A stream may repeat a pre-swipe frame well after Android's
        // callback. React promptly to a change but never queue blind drags.
        if (d.positionsOnly && at-after<500 && aim.unchanged(angle)) return AimStep.Wait
        // On the regular practice table, a near-target continuation may
        // still be rendered after UP. Do not lock or issue another correction
        // from those early frames; then let the optical lock check fresh angles.
        if (continuousPractice && rotationEnd?.let { at-it<180 }==true) return AimStep.Wait
        val verified=rotationEnd?.let { at-it in 80..1_200 }==true
        val step=aim.read(d,goal,target,kick,shortCut,verified,patch,practice=settings.untimed,at=at,
            recoverOversteer=continuousPractice && d.positionsOnly,
            fineCorrection=refineAim && d.ui.guide?.target==target) { delta,learned,command,observed ->
            trace?.response(at,delta,learned,command,observed)
            rotationEnd=null
        }
        if (step!=AimStep.Wait) refineAim=false
        if (step==AimStep.Locked) trace?.locked(at,PoolAutoAim.error(goal,angle))
        if (step is AimStep.Turn) {
            rotationEnd=null
            trace?.rotate(at,count+1,s,step.path,aim,angle,goal)
        }
        return step
    }

    private fun soloPrediction(body:Ball,holes:List<V>,shot:Shot,m:Model,expert:PoolExpertModel):Trace {
        val key=SoloKey(body,shot,holes,m,expert)
        soloPredictions[key]?.let { return it }
        val result=SoloPractice.predict(body,holes,shot,m,requireNotNull(learning).run.original.k.speed,expert)
        if (soloPredictions.size>=6) soloPredictions.remove(soloPredictions.keys.first())
        soloPredictions[key]=result
        return result
    }

    /** SOLO is a passive physics experiment: only the left force gauge is
     * used for a shot. Optional verified cue placement varies distance or
     * recovers a safe lane; never search/rotate aim or set spin. The actual
     * optical heading and position are the hypothesis for each shot. */
    private fun soloFrame(image:Pixels,s:LabScreen,at:Long,d:Detection?,idle:Boolean,stableFrame:Boolean,
                          moving:Boolean,expert:PoolExpertModel):LabAction? {
        val session=requireNotNull(learning)
        val input=if (manualSolo) manual.getAndSet(null) else null
        if (session.expired()) return abort("ครบเวลาฝึก",LabStop.LIMIT)
        if (!s.valid || image.w!=s.w || image.h!=s.h || screen?.let { it!=s }==true)
            return abort("เปิดเกมเต็มจอแนวนอน แล้วแชร์ทั้งหน้าจอ")
        screen=s
        if (staleSolo.getAndSet(null)!=null) {
            session.cancelUnsent()
            setup=null
            recheck(reason="STALE_SOLO")
        }
        if (busy || pending.get()!=null || stage==Stage.TRACK || at<after) return null
        if (!session.live(at) || last!=0L && at<=last) {
            status="รอภาพสดสำหรับดึงไม้"
            return null
        }
        last=at
        val cue=d?.balls?.singleOrNull()?.takeIf { it.number==0 && it.confidence>=.74 && !it.remembered }
        setup?.let { table ->
            practiceReady=d?.positionsOnly==true
            val edit=table.observe(image,s,at,d?.takeIf { cue!=null },idle && stableFrame && !moving,session::placed)
            if (table.failure!=null || at-soloSetupAt>10_000) {
                session.abandonSetup()
                setup=null
                status="จัดระยะไม่ได้ • ใช้ตำแหน่งจริง"
                return null
            }
            if (table.ready) {
                setup=null
                status="ตรวจตำแหน่งจริงหลังขยับ"
                return null
            }
            status=table.status
            return edit?.let { offer(it) }
        }
        if (d==null || cue==null || !d.positionsOnly || d.ui.placing || d.ui.aimOnly ||
            d.ui.prohibited!=null || d.missingBlockers || moving || !idle || !stableFrame ||
            PoolMouths.read(d.pockets)==null || (d.ui.spin ?: V.ZERO)!=V.ZERO) {
            practiceReady=false
            status="รอลูกขาวลูกเดียวและไม้แรงซ้ายพร้อม"
            return null
        }
        practiceReady=true
        val scheduled=session.nextLayout(false,0)
        val pct=requireNotNull(scheduled.soloPower)
        if (practice.target!=pct) practice.select(pct)
        val progress=session.loop?.progress() ?: "ขาว"
        status="$pct% $progress • $shotLabel"
        val plan=practice.currentPlan() ?: return null
        val angle=plan.angle ?: return null
        if (plan.frame!==d || !PoolAutoStroke.valid(plan,s,pct,angle,at,settings)) return null
        val matched=!manualSolo || session.manualLayout(d,angle)
        val body=Ball(0,cue.center,cue.radius)
        val active=session.controller
        val shot=Shot(angle,pct*.01)
        fun predict(m:Model)=soloPrediction(body,d.pockets,shot,m,expert)
        val forecast=predict(active)
        val paired=matched && session.loop?.first!=null
        if (manualSolo) {
            if (d.ui.spin!=V.ZERO || d.ui.aimAngle==null || !forecast.stopped || 0 in forecast.potted) {
                status=when {
                    d.ui.spin!=V.ZERO -> "ตรวจสปินกลาง"
                    d.ui.aimAngle==null -> "รอแนวเล็ง"
                    else -> "เสี่ยงขาวตก • ปรับมุม"
                }
                return null
            }
            val press=input?.pressed
            if (press==null) {
                status=when {
                    !matched -> {
                        val heading=((scheduled.target-scheduled.cue).degrees()+360)%360
                        "ซ้ำ %.0f,%.0f %.1f°".format(scheduled.cue.x*50,scheduled.cue.y*100,heading)+
                            " • W $pct% เก็บระยะที่เลือกได้"
                    }
                    paired -> "W $pct% ยิงคู่"
                    else -> "W $pct% $progress"
                }
                manual.set(ManualPull(plan))
                return null
            }
            // A capture already in the worker at UP cannot authorize a pull.
            if (at<press) {
                status="ตรวจแนวก่อนยิง"
                manual.set(input)
                return null
            }
            val previous=input.plan
            if (at-press>350 || previous.target!=pct || !sameTable(previous.frame,d) ||
                (previous.frame.balls.single().center-cue.center).length()>.008 ||
                abs(PoolAutoAim.error(requireNotNull(previous.angle),angle))>.30) {
                status="ภาพเปลี่ยน • แตะ W ใหม่"
                return null
            }
        }
        // If necessary, shift the cue to a safe lane or recover a comparable
        // paired distance. Only the recognized practice editor may move it.
        // A failed placement is not a reason to stop the training session.
        if (!manualSolo && (!forecast.stopped || 0 in forecast.potted || paired && !session.comparable(d)) &&
            !soloSetupTried && StudyTools.read(image,d.table)!=null) {
            soloSetupTried=true
            val desired=listOf(scheduled.cue,V(.55,.35),V(1.45,.65),V(.55,.65),V(1.45,.35))
            val next=desired.firstOrNull { point ->
                (point-cue.center).length()>.03 && SoloPractice.predict(body.copy(p=point),d.pockets,
                    shot,active,session.run.original.k.speed,expert)
                    .let { it.stopped && 0 !in it.potted }
            }
            if (next!=null) {
                val goal=scheduled.copy(cue=next,target=next+V.direction(angle)*.25)
                session.layout=goal
                setup=StudyTable(goal)
                soloSetupAt=at
                return null
            }
        }
        if (0 in forecast.potted) {
            status="เสี่ยงขาวตก • ปรับมุม"
            return null
        }
        if (!forecast.stopped) {
            // A failed prediction is diagnostics, not a valid training
            // label. The next confirmed frame can retry without stopping.
            status="คำนวณจุดหยุดใหม่"
            return null
        }
        val rail=forecast.events.firstOrNull { it.id==0 && it.kind==Impact.CUSHION }?.other
        val end=forecast.end.single().p
        val actual=StudyLayout(StudyDrill.SOLO,cue.center,cue.center+V.direction(angle)*.25,null,V.ZERO,level=pct)
        val goal=scheduled.takeIf { paired && it.matches(d) &&
            abs(PoolAutoAim.error((it.target-it.cue).degrees(),angle))<=.30 } ?: actual
        session.layout=goal
        val distance=(end-cue.center).length()
        val choice=LabChoice(LabRoute(0,null,angle,0.0,distance,distance,false,kick=rail),pct,V.ZERO,0.0,"solo",false)
        val shadow=session.opponent?.let(::predict)
        val baseline=if (active==session.run.original) forecast else predict(session.run.original)
        reference=d
        tracking()
        first=at
        status=if (manualSolo) "กำลังยิง $pct% • $shotLabel" else "$pct% $progress • รอไม้แรงซ้ายกลับ • $shotLabel"
        return offer(LabAction.Shoot(s,at,plan),choice,forecast=forecast,shadow=shadow,baseline=baseline)
    }

    private fun gridFrame(g:GridSession,image:Pixels,s:LabScreen,at:Long,d:Detection?,idle:Boolean,
                          stableFrame:Boolean,moving:Boolean,patch:AimPatch?,model:Model):LabAction? {
        if(!s.valid || image.w!=s.w || image.h!=s.h || screen?.let{it!=s}==true)
            return abort("ตรวจจอแนวนอนใหม่",LabStop.MOVED)
        screen=s
        fun retry():LabAction? {
            g.reset()
            trace?.abandon()
            recheck(reason="PLACEMENT")
            status="เปลี่ยนจุด • ตรวจสนามใหม่"
            return null
        }
        if(staleSolo.getAndSet(null)!=null)return retry()
        val verified=g.verified(d,at)
        if(busy && rotating)turnFrame=TurnFrame(at,d?.takeIf{verified && !moving && !it.ui.placing})
        if(busy || pending.get()!=null || at<after)return null
        if(stage==Stage.TRACK || practice.shotInProgress()) {
            status="รอไม้แรงซ้ายกลับ • ${g.book.count}"
            return null
        }
        if(last!=0L && at-last !in 1..500) {
            stable=0
            g.placed=null
            aim=PoolAutoAim()
            if(at<=last)return null
        }
        last=at
        practiceReady=false
        if(!verified || d==null || !idle || !stableFrame || moving || d.ui.placing ||
            d.ui.aimOnly || d.ui.prohibited!=null) {
            stable=0
            g.placed=null
            aim.resetLock()
            status=when {
                g.signal!=PoolTurnGuard.Signal.UNKNOWN -> "พบตัวจับเวลา • งดควบคุม"
                g.tools==null -> "รอตัวแก้ไขฝึก • ลูกขาวลูกเดียว"
                !verified -> "ตรวจจุดขาวขอบล่าง 6 จุด และด้านข้างฝั่งละ 3 จุด"
                else -> "รอไม้แรงซ้ายและตรวจภาพ"
            }
            if(g.goal!=null && at-g.start>12_000)return retry()
            return null
        }
        if(++stable<2)return null
        val cue=d.balls.single()
        if(g.book.done)return abort("ข้อมูลครบและผลทดสอบคงที่",LabStop.LIMIT)
        if(g.goal==null) {
            val next=g.select(cue,at,model) ?: return retry()
            status=next.label()
            return null // selection can take longer than the input freshness window
        }
        val goal=requireNotNull(g.goal)
        if(at-g.start>25_000)return retry()
        practiceReady=true
        if(practice.target!=goal.percent)practice.select(goal.percent)
        if((cue.center-goal.point).length()>.014) {
            if(g.issued!=null) {
                if(at-requireNotNull(g.issued)>1800)return retry()
                status="ตรวจพิกัดจริง ${goal.zone}"
                return null
            }
            if(stage==Stage.AIM)return retry()
            val layout=StudyLayout(StudyDrill.SOLO,goal.point,goal.rim,null,V.ZERO,goal.percent)
            val drag=LabDrag(d.table.onScreen(cue.center),d.table.onScreen(goal.point))
            status="วาง ${goal.label()}"
            stable=0
            return offer(LabAction.Edit(s,at,drag,TableEdit.CUE,layout,d,requireNotNull(g.tools)))
                ?.also{g.issued=at}
        }
        val previous=g.placed
        if(previous==null || (previous-cue.center).length()>.006) {
            g.placed=cue.center
            aim=PoolAutoAim()
            status="ยืนยัน ${goal.zone} จากภาพซ้ำ"
            return null
        }
        if(d.ui.aimAngle==null || d.ui.spin!=V.ZERO) {
            status="รออ่านแนวเล็งและสปินกลาง"
            if(at-g.start>6500)return retry()
            return null
        }
        stage=Stage.AIM
        val angle=goal.angle(cue.center)
        status=goal.label()
        when(val step=steer(d,s,at,patch,angle,0,goal.rail)) {
            AimStep.Abort -> return retry()
            AimStep.Wait -> return null
            is AimStep.Turn -> return offer(LabAction.Rotate(s,at,step.path))
            AimStep.Locked -> Unit
        }
        val plan=practice.currentPlan() ?: return null
        if(plan.frame!==d || !PoolAutoStroke.valid(plan,s,goal.percent,angle,at,settings))return null
        return offer(LabAction.Shoot(s,at,plan))?.also {
            g.arm(plan)
            stage=Stage.TRACK
            status="เก็บวิถี • ${goal.percent}%"
        }
    }

    fun frame(image:Pixels,s:LabScreen,at:Long,d:Detection?,idle:Boolean,stableFrame:Boolean,
              moving:Boolean,model:Model,history:PullHistory,expert:PoolExpertModel,patch:AimPatch?=null):LabAction? {
        if (!running) return null
        if (grid!=null) return gridFrame(grid,image,s,at,d,idle,stableFrame,moving,patch,model)
        if (soloTraining) return soloFrame(image,s,at,d,idle,stableFrame,moving,expert)
        val active=learning?.controller ?: model
        if (learning!=null) {
            if (learning.expired()) return abort("ครบเวลาฝึก",LabStop.LIMIT)
            if (!learning.live(at)) return abort("ภาพเก่า • เริ่มจากภาพสดใหม่",LabStop.VISION)
            if (last!=0L && at-last !in 1..500) return abort("ภาพขาดช่วง • ตรวจสนามใหม่",LabStop.VISION)
            if (!selectingSpin && !setupPending && practiceReady && d==null && stage!=Stage.RACK)
                return abort("ไม่เห็นโต๊ะ • ยืนยันสนามใหม่",LabStop.VISION)
        }
        if (!s.valid || image.w!=s.w || image.h!=s.h || screen?.let { it!=s }==true)
            return abort("เปิดเกมเต็มจอแนวนอน แล้วแชร์ทั้งหน้าจอ")
        screen=s
        // Flush only on the following capture, not between computing a
        // correction and dispatching the fresh gesture.
        persistSwipes()
        // Projection startup or post-shot recovery can stall before a
        // fresh table is visible. Restart confirmation without ever
        // admitting out-of-order frames or issuing a stale action.
        val starting=stage==Stage.WAIT && openingAllowed
        val reacquiring=stage==Stage.WAIT && recovering || stage==Stage.WAIT_TURN
        if (last!=0L && at-last !in 1..500) {
            // A slow reader on the same untimed practice table loses the
            // plan, not the session. Never revive a pending shot, held
            // gesture, out-of-order capture or a timed opponent turn.
            if (continuousPlay && at-last in 501..1800 && !busy && pending.get()==null &&
                (stage==Stage.SEARCH || stage==Stage.AIM || stage==Stage.WAIT) &&
                d!=null && d.positionsOnly && reference?.let { sameTable(it,d) }!=false) {
                last=at
                recovering=true
                return recheck(reason="CONTROL")
            }
            if ((!starting && !reacquiring) || at<=last) return abort("ภาพขาดช่วง",LabStop.VISION)
            stable=0
            reference=null
        }
        last=at
        if (busy && settings.untimed && stage==Stage.AIM)
            turnFrame=TurnFrame(at,d?.takeIf { !moving && it.positionsOnly && !it.ui.placing })
        if (first==0L) first=at
        val felt=patch.takeIf { settings.untimed }
        val queuedTurn=pending.get() as? LabAction.Rotate
        if (settings.untimed && queuedTurn!=null && d!=null && reference?.let { !sameTable(it,d) }==true)
            return abort("โต๊ะเปลี่ยนก่อนหมุนคิว",LabStop.MOVED)
        if (settings.untimed && queuedTurn!=null && (moving || d==null ||
            !PoolAutoAim.clearTurn(d,queuedTurn.path,felt)) && pending.compareAndSet(queuedTurn,null)) {
            learning?.dispatched(false,at)
            return recheck(reason="PLACEMENT")
        }
        if (setupPending) return arrange(image,s,at,d,idle && stableFrame && !moving)
        if (stage==Stage.RACK) {
            // While the UI has not consumed this exact proposal, loss of
            // the empty table or button revokes it. Once sent, never retry
            // on an unchanged table, even across a missing toolbar.
            val request=pending.get() as? LabAction.Rack
            if (request!=null) {
                val point=rack.observe(image,d,at,idle,stableFrame,moving)
                if (at-request.time>200 || point==null || (point-request.point).length()>2)
                    return abort("ยกเลิกตั้งโต๊ะ • ภาพหรือปุ่มเปลี่ยน",LabStop.CONTROL)
                return null
            }
            if (at-first>10000) return abort("ยังไม่เห็นลูกครบ 15 ลูก • ตรวจโต๊ะฝึก")
            if (busy || at<after || d==null || !d.positionsOnly || !d.packed || moving ||
                !stableFrame || !idle ||
                PoolOpening.read(d,practice=true)==null) return null
            if (learning!=null) {
                if (d.balls.any { it.remembered } || d.balls.size!=16) return null
                learning.racked()
            }
            rack.reset()
            openingAllowed=true
            stage=Stage.WAIT
            status="จัดลูกแล้ว • ตรวจแนวเปิดโต๊ะ"
            first=at
            return null
        }
        val queuedShot=stage==Stage.TRACK && pending.get() is LabAction.Shoot
        if (queuedShot || stage!=Stage.TRACK && (settings.untimed || d!=null || selectingSpin || stage==Stage.WAIT_TURN)) {
            if (settings.untimed) {
                // The user selected practice for this run. Only re-racking
                // needs a button. The spin selector can obscure the cloth.
                if (!selectingSpin || d!=null) practiceReady=d?.positionsOnly==true
                if (!practiceReady) {
                    if (queuedShot) return abort("ยกเลิกแทง • ไม่เห็นโต๊ะฝึก",LabStop.CONTROL)
                    return waitForTurn()
                }
            } else {
                val prior=turn.signal
                val bounds=d?.table ?: reference?.table?.takeIf { selectingSpin }
                val light=turn.observe(image,bounds,at)
                if (light!=prior) trace?.clock(at,count+1,turn)
                if (queuedShot && light!=PoolTurnGuard.Signal.LEFT)
                    return abort("ยกเลิกแทง • ไม่เห็นกรอบเขียวฝั่งซ้าย",LabStop.CONTROL)
                // Table confirmation can overlap the first clock readings.
                if (light!=PoolTurnGuard.Signal.LEFT &&
                    !(light==PoolTurnGuard.Signal.STILL && stage==Stage.WAIT &&
                        prior!=PoolTurnGuard.Signal.LEFT && at-first<1_000))
                    return waitForTurn()
                if (turn.expired(at)) return abort("หมดเวลาเล็งรอบนี้ • ตรวจเทิร์นใหม่",LabStop.TIMEOUT)
            }
            if (stage==Stage.WAIT_TURN) {
                stage=Stage.WAIT
                first=at
            }
        }
        if (!drills && settings.untimed && stage==Stage.WAIT && rackAllowed) {
            val point=rack.observe(image,d,at,idle,stableFrame,moving)
            if (d?.balls?.singleOrNull()?.number==0 && !d.ui.placing) {
                reference=null
                stable=0
                status="ตรวจโต๊ะว่าง • ให้เห็นปุ่มสามเหลี่ยม 15 ลูก"
                if (point==null || busy || at<after) return null
                first=at
                stage=Stage.RACK
                status="เรียงลูกใหม่ • รอครบ 15 ลูก"
                return offer(LabAction.Rack(s,at,point))
            }
        }
        if (stage==Stage.WAIT_ROUTE) {
            val base=reference ?: return recheck()
            if (d==null || !sameTable(base,d)) return abort("ภาพโต๊ะเปลี่ยน",LabStop.VISION)
            if (d.ui.placing) return waitForPlacement()
            if (!moving && idle && stableFrame && d.positionsOnly) {
                val changed=newHeading(d)
                if (changed || updatedRings || !same(base,d)) return recheck()
            } else changedAngle=null
            return null
        }
        if (stage==Stage.WAIT_AIM) {
            val base=reference ?: return abort("รอตรวจโต๊ะใหม่",LabStop.VISION)
            if (d==null || !sameTable(base,d)) return abort("ภาพโต๊ะเปลี่ยน",LabStop.VISION)
            if (d.ui.placing) return waitForPlacement()
            if (!moving && idle && stableFrame && d.positionsOnly) {
                if (newHeading(d)) return recheck()
            } else changedAngle=null
            return null
        }
        // The untimed search queue is finite. Let it finish, yielding to
        // the camera between batches instead of aborting on a slow phone.
        if (!reacquiring && !(settings.untimed && stage==Stage.WAIT) &&
            !(continuousPlay && stage==Stage.SEARCH) && at-first>when(stage) {
                Stage.TRACK -> 30000
                Stage.SPIN_OPEN,Stage.SPIN_VERIFY -> 2500
                Stage.SEARCH -> 14000
                Stage.AIM -> if (aim.moves>=12) 18000 else 12000
                else -> 12000
            }) {
            if (continuousPlay && stage==Stage.AIM && !busy && pending.get()==null &&
                d!=null && d.positionsOnly && reference?.let { sameTable(it,d) }==true) {
                if (!idle || moving || !stableFrame || d.ui.aimAngle==null) {
                    recovering=true
                    return recheck(reason="CONTROL")
                }
                return waitForRoute(d)
            }
            return abort(when(stage) {
                Stage.WAIT -> status
                Stage.AIM -> "ยืนยันแนวเล็งหรือแรงไม่ทัน"
                else -> "ยืนยันภาพไม่ทัน"
            },LabStop.TIMEOUT)
        }
        if ((starting || reacquiring) && (d==null || d.ui.placing || d.balls.isEmpty() || moving)) {
            stable=0
            reference=null
            status=when {
                d==null -> "เปิดโต๊ะฝึกเต็มจอ • แชร์ทั้งหน้าจอ"
                d.ui.placing -> "วางลูกขาวให้เสร็จก่อน"
                moving -> "รอให้ลูกหยุดนิ่ง"
                else -> "มองไม่เห็นลูก • ปิดเมนูเกม"
            }
            return null
        }
        // Manual placement invalidates a queued rotation.
        // Wait for a fresh confirmation from the new position on this table.
        if (d!=null && d.ui.placing && d.positionsOnly && settings.mode==LabMode.PLAY &&
            (stage==Stage.SEARCH || stage==Stage.AIM) && reference?.let { sameTable(it,d) }==true)
            return waitForPlacement()
        if (stage!=Stage.SPIN_OPEN && stage!=Stage.SPIN_VERIFY && (d==null || d.ui.placing || d.balls.isEmpty()))
            return abort("อ่านโต๊ะไม่ได้",LabStop.VISION)
        if (stage!=Stage.TRACK) d?.ui?.spin?.let { offCentre=it!=V.ZERO }
        if (busy || pending.get()!=null || at<after) return null
        if (stage==Stage.SPIN_OPEN) {
            val value=requireNotNull(search?.winner).spin
            val path=PoolAutoStroke.selector(image,value) ?: run { previousSpin=null;return null }
            val prior=previousSpin
            previousSpin=path
            if (prior==null || (prior.from-path.from).length()>=2 || (prior.to-path.to).length()>=2) return null
            stage=Stage.SPIN_VERIFY
            status="ลากสปิน • รอภาพโต๊ะ"
            first=at
            return offer(LabAction.Spin(s,at,path,value))
        }
        if (stage==Stage.SPIN_VERIFY && (d==null || d.balls.isEmpty() || !stableFrame || !idle)) return null
        if (d==null || d.ui.placing || d.balls.isEmpty()) return abort("อ่านโต๊ะไม่ได้",LabStop.VISION)
        if (stage==Stage.TRACK) return null
        if (drills && (setup?.goal?.matches(d)!=true || learning?.comparable(d)!=true)) {
            if (++skipped>3 || busy || pending.get()!=null) return abort("ยืนยันตำแหน่งซ้ำไม่ได้ • งดแทง",LabStop.MOVED)
            setup=null
            return recheck(reason="LAYOUT")
        }
        if (updatedRings) {
            updatedRings=false
            if (stage==Stage.SEARCH || stage==Stage.AIM) return recheck(reason="RINGS")
        }
        val marked=d.ui.prohibited!=null
        if (marked) {
            val blocked=PoolProhibition.target(d)
            if (blocked!=null && prohibited.none { (it.center-blocked.center).length()<it.radius*.75 }) {
                prohibited+=blocked
                // Sweeping past a different disk does not change our first
                // target. Keep the new exclusion for future searches.
                val solver=search
                val target=if (stage==Stage.AIM) solver?.winner?.let { solver.target(d,it) } else null
                if (stage!=Stage.WAIT && solver?.excludes(blocked)!=true &&
                    (target==null || d.balls[target]===blocked)) return recheck(reason="RED")
            }
        }
        val previous=reference
        val positional=settings.mode==LabMode.PLAY && d.positionsOnly
        // Transient game captions and ball-in-hand hints may hide the
        // cue while the next aim is already in progress. Only a still
        // recognisable table qualifies. Drop every old target/lock and
        // wait for four fresh confirmed frames; never aim through a caption.
        if (positional && (stage==Stage.SEARCH || stage==Stage.AIM) &&
            previous!=null && sameTable(previous,d) &&
            d.balls.none { it.number==0 && it.confidence>=.74 }) {
            return recheck(cueLost=true)
        }
        // A verified idle control overrides motion inferred from outlines.
        // It cannot validate a path. Discard the search and all aim evidence
        // before collecting four fresh frames on the same screen.
        val atRest=positional && idle && d.ui.meter!=null && (d.ui.pull ?: 0.0) in 0.0.. .015 &&
            d.balls.count { it.number==0 && it.confidence>=.74 }==1
        if (moving && settings.untimed && learning==null && positional &&
            stage in setOf(Stage.SEARCH,Stage.AIM,Stage.SPIN_VERIFY))
            return moved(d,"โต๊ะเคลื่อนก่อนยิง")
        if (atRest && (moving || previous!=null && stage!=Stage.WAIT && !same(previous,d))) return recheck()
        if (moving) return moved(d,"โต๊ะเคลื่อนก่อนยิง")
        if (!positional && previous!=null && stage!=Stage.WAIT &&
            settings.mode==LabMode.PLAY && d.balls.any { it.number==0 && it.confidence>=.74 } &&
            d.balls.any { matchingDisk(previous,it)==null }) {
            val cue=previous.balls.single { it.number==0 }
            if (matchingDisk(d,cue)==null) return abort("ลูกขาวเคลื่อนก่อนยิง",LabStop.MOVED)
            return recheck()
        }
        // With a ring but no reliable exit direction, small outline drift
        // can only discard the search. It never authorizes a gesture.
        if (stage==Stage.AIM && positional && previous!=null && !previous.packed &&
            !same(previous,d) && same(previous,d,recheckOnly=true)) return recheck()
        val opening=if (openingAllowed && settings.group==LabGroup.OPEN) PoolOpening.read(d,settings.untimed) else null
        val bar=powerBarHint(d.ui,idle)
        val observedSpin=d.ui.spin ?: if (usesCentre(d)) V.ZERO else selectedSpin?.takeIf { positional && learning==null }
        val problem=when {
            learning!=null && d.balls.any { it.remembered } -> "รอภาพลูกจริงทุกลูก"
            learning!=null && !settings.spin && observedSpin!=V.ZERO -> "ตั้งสปินกลางก่อนเล่นต่อ"
            learning!=null && d.balls.size==2 && d.balls.any { it.number!=0 && !it.blackCandidate && it.tint==null } ->
                "ยังแยกลูกสุดท้ายไม่ได้"
            d.packed && settings.group!=LabGroup.OPEN -> "เลือกโต๊ะเปิดในตั้งค่าเล่นอัตโนมัติ"
            d.packed && opening==null -> "ยืนยันลูกเรียงสามเหลี่ยมไม่ได้"
            opening!=null && marked -> "วงแดงห้ามแทง • รอแนวเปิดโต๊ะ"
            opening!=null && d.ui.contact==null -> "รอแนวเปิดโต๊ะและวงเล็ง"
            PoolMouths.read(d.pockets)==null -> "ให้เห็นครบทั้ง 6 หลุม"
            d.balls.count { it.number==0 && it.confidence>=.74 }!=1 ->
                if (reacquiring) "รอลูกขาว • ถ้ามีรูปมือ ให้วางลูกให้พ้นกลุ่ม" else "ให้เห็นลูกขาวชัด ๆ"
            d.balls.none { it.number!=0 } && setup?.goal?.cueOnly!=true -> "รอลูกเป้า"
            settings.untimed && d.balls.size==2 && d.balls.any { it.remembered } -> "รอยืนยันลูกสุดท้าย"
            d.balls.any { it.radius !in .014.. .04 || it.center.x !in 0.0..2.0 || it.center.y !in 0.0..1.0 } ->
                "รอให้เห็นขอบลูกชัด ๆ"
            d.table.h<260 -> "ภาพโต๊ะเล็กเกินไป • เปิดเกมเต็มจอ"
            observedSpin==null || observedSpin.length()>1 -> "ให้เห็นปุ่มสปินขวาบน"
            opening!=null && observedSpin.length()>.10 -> "ตั้งสปินกลางก่อนเปิดโต๊ะ"
            bar!=null -> bar
            d.ui.aimAngle==null -> "ให้เห็นเส้นเล็งสีขาว"
            !stableFrame -> "รอให้ภาพโต๊ะนิ่ง"
            else -> null
        }
        if (problem!=null) {
            // Losing the left control during a turn is a wait condition,
            // not a reason to terminate an untimed practice session.
            if (positional && settings.untimed && learning==null && bar!=null &&
                stage in setOf(Stage.SEARCH,Stage.AIM) && previous?.let { sameTable(it,d) }==true) {
                recovering=true
                recheck(reason="LEFT_CONTROL")
                status="รอแถบแรงซ้ายพร้อม"
                return null
            }
            // A short gap in the painted line while rotating is not a
            // finished turn. Retain the original timeout and drop all lock
            // evidence. Movement, placement and loss of the table still stop.
            if (stage==Stage.AIM && positional &&
                previous!=null && !previous.packed && same(previous,d) &&
                (d.ui.aimAngle==null || !stableFrame || bar!=null || observedSpin==null)) {
                aim.resetLock()
                rotationEnd=null
                status=problem
                return null
            }
            if (stage==Stage.SEARCH && positional && !moving &&
                (bar!=null || atRest && (!stableFrame || d.ui.aimAngle==null || observedSpin==null))) return recheck(reason="CONTROL")
            if (continuousPlay && positional && !busy && (stage==Stage.SEARCH || stage==Stage.AIM) &&
                previous!=null && sameTable(previous,d)) {
                recovering=true
                recheck(reason="CONTROL")
                status=problem
                return null
            }
            if (stage!=Stage.WAIT && stage!=Stage.SPIN_VERIFY) return abort(problem)
            if (stage==Stage.WAIT) reference=null
            stable=0
            status=problem
            return null
        }
        val spin=requireNotNull(observedSpin)
        val physicsFrame=if (d.ui.spin==null) d.copy(ui=d.ui.copy(spin=spin)) else d
        val base=reference
        if (base!=null && !same(base,d)) {
            if (stage!=Stage.WAIT) return moved(d,"ตำแหน่งลูกเปลี่ยน")
            stable=0
            reference=null
        }
        if (stage==Stage.WAIT) {
            if (reference==null) reference=d
            stable++
            status="ตรวจโต๊ะ $stable/4"
            if (!canAct) {
                status="รอกรอบเขียวเคลื่อนที่ • โปรไฟล์ซ้าย"
                stable=stable.coerceAtMost(3)
                return null
            }
            if (stable<4) return null
            rackAllowed=false
            recovering=false
            cueReacquire=false
            first=at
            if (positional) {
                if (!settings.untimed) turn.begin(at)
                calibration=if (learning==null) PoolSwipeMemory(memory.state,s,d.table.h)
                    else learning.swipeProfile(s,d.table.h)
                aim=PoolAutoAim(calibration)
                refineAim=false
                bestMiss=Double.POSITIVE_INFINITY
            }
            if (opening!=null) {
                if (!opening.reaches(physicsFrame,settings.target,active,history)) return abort("แรงไม่ถึงลูกหน้า • ลองเพิ่มแรง")
                practice.select(settings.target)
                stage=Stage.AIM
            } else {
                // Replanning after a release must not open the selector again.
                val options=if (selectedSpin==null) settings else settings.copy(spin=false)
                val begin=System.nanoTime()
                search=PoolShotOptimizer(physicsFrame,options,active,history,expert,memory,prohibited,rings.eligible(d),setup?.goal)
                computeNs=System.nanoTime()-begin
                stage=Stage.SEARCH
            }
        }
        if (opening!=null) {
            status="เล็งเปิดโต๊ะ • ${settings.target}%"
            when (val next=steer(d,s,at,felt,opening.angle,opening.target)) {
                AimStep.Abort -> return aimFailed(d,opening=true)
                AimStep.Wait -> return null
                is AimStep.Turn -> return offer(LabAction.Rotate(s,at,next.path))
                AimStep.Locked -> Unit
            }
            val plan=practice.currentPlan() ?: return null
            val contact=d.ui.contact ?: return null
            if ((contact-opening.ghost).length()>.012 || plan.frame!==d ||
                !PoolAutoStroke.valid(plan,s,settings.target,opening.angle,at,settings) ||
                !opening.reaches(physicsFrame,settings.target,active,history)) return abort("ยืนยันการชนลูกหน้าไม่ได้")
            val spread=if (learning!=null) {
                val disks=d.positionBodies()
                val projected=PoolPhysics.play(disks,Shot(requireNotNull(plan.angle),settings.target*.01,spin),
                    active.k,holes=d.pockets,expert=expert,practice=active.practice)
                if (!projected.stopped || 0 in projected.potted || disks.indices.any { i ->
                        val b=d.balls[i]
                        disks[i].id in projected.potted && (b.blackCandidate || b.tint==null)
                    }) return abort("วิถีเปิดโต๊ะเสี่ยง • ลองลดแรง")
                projected
            } else null
            tracking()
            first=at
            status="เปิดโต๊ะ • รอลูกหยุด"
            return offer(LabAction.Shoot(s,at,plan),target=opening.target,forecast=spread)
        }
        val optimizer=requireNotNull(search)
        if (stage==Stage.SEARCH) {
            status="จำลองวิถี • $shotLabel"
            val begin=System.nanoTime()
            if (settings.untimed) optimizer.step() else optimizer.step(turn.elapsed(at),lowTime=turn.remaining<120)
            computeNs+=System.nanoTime()-begin
            if (!optimizer.done) return null
            trace?.plan(at,count+1,optimizer,at-first,computeNs/1000)
            if (drills && optimizer.winner==null) {
                if (++skipped>2 || spinCommanded) return abort("ไม่มีแนวปลอดภัยสำหรับโจทย์นี้")
                setup=null
                return recheck(reason="DRILL_ROUTE")
            }
            val winner=optimizer.winner ?: return if (positional) waitForRoute(d)
                else abort(if (prohibited.isNotEmpty())
                "ไม่พบเป้าอื่นที่ปลอดภัย • ไม่แทงลูกติดวงแดง"
                else "ไม่มีทางแทงที่ปลอดภัยที่แรงนี้ • ลองปรับแรง")
            practice.select(winner.percent)
            first=at
            if ((winner.spin-spin).length()>.10) {
                val point=d.ui.spinButton ?: return abort("หาปุ่มสปินไม่ได้")
                if (!settings.spin || point.x<=d.table.r || point.y>=d.table.t) return abort("ยืนยันสปินไม่ได้")
                spinCommanded=true
                stage=Stage.SPIN_OPEN
                status="ตรวจปุ่มสปิน"
                previousSpin=null
                return offer(LabAction.Spin(s,at,LabDrag(point,point)))
            }
            stage=Stage.AIM
        }
        val c=requireNotNull(optimizer.winner)
        if (stage==Stage.SPIN_VERIFY) {
            if (selectedSpin!=c.spin || (spin-c.spin).length()>.10) return null
            first=at
            stage=Stage.AIM
        }
        if ((spin-c.spin).length()>.10) return abort("สปินเปลี่ยน")
        status=if (aim.moves==0 && setup?.goal?.soloPower!=null) "ยิงลูกเปล่า • ${c.percent}%"
            else if (aim.moves==0 && c.route.pocket==null) "เล็งชนตรง • ${c.percent}%"
            else if (aim.moves==0 && c.route.kick!=null) "ชิ่งลูกขาว • ${c.percent}%"
            else if (aim.moves==0 && c.route.glance) "แฉลบลูกฝ่ายเรา • ${c.percent}%"
            else if (aim.moves==0 && c.route.second!=null) "ชนต่อสองลูก • ${c.percent}%"
            else if (aim.moves==0 && c.route.bank) "ชิ่งลูกเป้า • ${c.percent}%"
            else if (aim.moves==0) "เล็ง • ${c.percent}%"
            else if (aim.retries>0) "เปลี่ยนจุดลาก • ${c.percent}%"
            else "ปรับมุมครั้งที่ ${aim.moves} • ${c.percent}%"
        val target=optimizer.target(d,c) ?: return if (positional) recheck()
            else abort("ตำแหน่งลูกเป้าเปลี่ยน",LabStop.MOVED)
        when (val next=steer(d,s,at,felt,c.route.angle,target,c.route.kick,optimizer.shortCut(c.route))) {
            AimStep.Abort -> return if (optimizer.shortCut(c.route) && !aim.unresponsive) waitForRoute(d)
                else aimFailed(d)
            AimStep.Wait -> return null
            is AimStep.Turn -> return offer(LabAction.Rotate(s,at,next.path))
            AimStep.Locked -> Unit
        }
        // An outline tolerated under a painted line must never relax the
        // final shot. Rebuild the search from four new stationary frames.
        if (positional && !same(requireNotNull(reference),d,turning=false)) return recheck()
        if (marked) return recheck()
        val plan=practice.currentPlan() ?: return null
        if (learning!=null && (d.ui.spin==null && !usesCentre(d) || d.balls.any { it.remembered } ||
            d.balls.size==2 && d.balls[target].blackCandidate && d.balls[target].tint!=8 && !d.balls[target].darkDisk))
            return abort("ยืนยันขาว ดำ หรือสปินไม่ได้")
        if (plan.frame!==d || !PoolAutoStroke.valid(plan,s,c.percent,c.route.angle,at,settings)) return abort("แถบแรงไม่ตรง",LabStop.CONTROL)
        val forecast=optimizer.freeze(physicsFrame,c) ?: return moved(d,"ตำแหน่งลูกเปลี่ยน")
        if (!optimizer.safe(forecast,c)) {
            val error=abs(PoolAutoAim.error(c.route.angle,requireNotNull(d.ui.aimAngle)))
            if (continuousPlay && positional && d.ui.guide?.target==target && d.ui.manualAimRest() &&
                error in PoolAutoAim.FINE_STEP..PoolAutoAim.TOLERANCE && error+.02<bestMiss) {
                bestMiss=error
                refineAim=true
                aim.resetLock()
                first=at
                status="ตรวจวิถีอีกครั้ง • ปรับมุมละเอียด"
                return null
            }
            // A small alignment error can send a long bank toward a jaw.
            // Drop the plan and try another safe lane at the same power.
            if (setup?.goal?.soloPower!=null) {
                if (++skipped>2 || learning?.loop?.first!=null) return abort("วิถีก่อนยิงลูกเปล่าเสี่ยงลงหลุม")
                setup=null
                return recheck(reason="DRILL_ROUTE")
            }
            return if (positional) waitForRoute(d) else abort("วิถีจริงก่อนแทงเสี่ยงฟาวล์")
        }
        if (positional) cueStop=forecast.end.singleOrNull { it.id==0 }?.p
        if (!optimizer.byPosition) {
            val t=LabTrial(settings,c,plan,forecast,active,optimizer.speed(c.percent),expert.activeOutputs,memory.scored)
            dataset.begin(t,image)
            trial=t
        }
        first=at
        tracking(d,d.balls[target].takeUnless { setup?.goal?.cueOnly==true })
        status="รอลูกหยุด • ${c.percent}% • $shotLabel"
        val shadow=learning?.opponent?.let { optimizer.freeze(physicsFrame,c,it) }
        val baseline=learning?.run?.let {
            if (active==it.original) forecast else optimizer.freeze(physicsFrame,c,it.original)
        }
        return offer(LabAction.Shoot(s,at,plan),c,target.takeUnless { setup?.goal?.cueOnly==true },forecast,shadow,baseline)
    }
}
