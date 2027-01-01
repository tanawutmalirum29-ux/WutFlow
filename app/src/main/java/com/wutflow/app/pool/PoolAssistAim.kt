package com.wutflow.app.pool

import kotlin.math.abs
import org.json.JSONObject

// The game displays the left force control only on a stopped table.
// This is independent of optical disk tracking; a visible pull or ball
// placement still cannot authorise a rotation or a W stroke.
internal fun Indicators.manualAimRest():Boolean = meter!=null && !placing && (pull ?: .0) in .0.. .015

internal data class AssistFrame(val screen:LabScreen,val at:Long,val d:Detection,
                               val idle:Boolean,val stable:Boolean,val editor:Boolean=false,
                               val shortRail:Boolean=false) {
    val heading get()=d.ui.aimAngle ?: d.ui.cueAngle?.takeIf {
        shortRail && editor && d.positionsOnly && d.ui.prohibited==null
    }
    fun usable(ballDrill:Boolean=false)=blockedBy(ballDrill)==null

    fun blockedBy(ballDrill:Boolean=false,probe:Boolean=false):String? {
        val u=d.ui
        val angle=heading ?: u.cueAngle?.takeIf { probe && editor && d.positionsOnly }
        return when {
            !screen.valid || d.table.h<260 -> "รอขนาดโต๊ะ"
            d.packed || d.missingBlockers -> "รอเห็นตำแหน่งลูก"
            PoolMouths.read(d.pockets)==null && !(ballDrill && editor && d.positionsOnly && (pocketSlots(d.pockets)?.size ?: 0)>=4) -> "รอขอบหลุมชัด"
            (d.balls.size<2 || !ballDrill && d.balls.size>16) -> "รอเห็นลูกครบ"
            d.balls.singleOrNull{it.number==0}?.confidence?.let{it>=.74}!=true -> "รอเห็นลูกขาว"
            d.balls.any{it.remembered} -> "รอตำแหน่งลูกจากภาพใหม่"
            d.balls.any{it.radius !in .014.. .04 || it.center.x !in 0.0..2.0 || it.center.y !in 0.0..1.0} -> "รออ่านขอบลูก"
            !idle || u.meter==null || (u.pull ?: .0) !in .0.. .015 -> "รอแถบแรงซ้าย"
            u.placing || u.aimOnly -> "รอแนวเล็งพร้อม"
            angle==null || angle !in .0..360.0 -> "รออ่านเส้นขาว"
            u.cueAngle==null || u.cueAngle !in .0..360.0 -> "รออ่านไม้คิว"
            (u.spin ?: V.ZERO).length()>1 -> "รออ่านสปิน"
            else -> null
        }
    }

    /** The centre-turn lesson never fires or forecasts a shot. Old hidden
     * noncue outlines cannot block it forever, but the nominated ball and
     * cue must still be present and measured on this exact image. */
    fun measuredForBallDrill():AssistFrame {
        if(!editor || !d.positionsOnly || d.balls.none{it.remembered})return this
        val kept=d.balls.indices.filter{!d.balls[it].remembered || d.balls[it].number==0}
        val guide=d.ui.guide?.let{g -> kept.indexOf(g.target).takeIf{it>=0}?.let{g.copy(target=it)}}
        return copy(d=d.copy(balls=kept.map{d.balls[it]},ui=d.ui.copy(guide=guide)))
    }

    /** Rebase only a rotation-only exercise if both essential balls have
     * independent fresh matches. A positive moved board is never ignored. */
    fun canRefreshBallReference(other:AssistFrame,target:Reading):Boolean {
        val cue=d.balls.singleOrNull{it.number==0} ?: return false
        return screen==other.screen && editor && other.editor && d.positionsOnly && other.d.positionsOnly &&
            !positiveBoardChange(other) && matchingDisk(other.d,cue)!=null &&
            matchingDisk(other.d,target,turningFrom=d,recheckOnly=true)!=null
    }

    // A centre-only exercise does not target any pocket. Distinct slots
    // establish the table; fluctuations in fitted rim centres are not motion.
    private fun pocketSlots(holes:List<V>):Map<Int,V>? {
        val slots=holes.associateBy { PoolMouths.slot(it) }
        return slots.takeIf { -1 !in it && it.size==holes.size }
    }

    private fun shaftAcross(well:V):Boolean {
        val shaft=d.ui.cueAngle ?: return false
        val line=d.ui.aimAngle ?: return false
        if (abs(PoolAutoAim.error(shaft,line))>2.0) return false
        val cue=d.balls.singleOrNull { it.number==0 && !it.remembered } ?: return false
        val offset=cue.center-well
        val axis=V.direction(shaft)
        // Corner openings are wider than the dark fitted centre;
        // allow the shaft to cross the near rim, not just that centre.
        val radius=if (abs(well.x-1)<.085) .044 else .085
        // The actual shaft extends across the entire table. In the clip
        // the opposite corner rim was covered roughly 30 radii behind cue.
        return (offset dot axis) in 2*cue.radius..2.24 &&
            abs(offset dot axis.normal())<radius
    }

    fun sameBoard(other:AssistFrame,ballDrill:Boolean=false,turnPocket:V?=null):Boolean {
        val current=other.d
        val a=d.table
        val b=current.table
        val centreOnly=ballDrill && editor && other.editor && d.positionsOnly && current.positionsOnly
        if (screen!=other.screen || maxOf(abs(a.l-b.l),abs(a.r-b.r),abs(a.t-b.t),abs(a.b-b.b))>3 ||
            d.balls.size!=current.balls.size || !centreOnly && ((d.ui.spin ?: V.ZERO)-(current.ui.spin ?: V.ZERO)).length()>.05)
            return false
        val aSlots=pocketSlots(d.pockets) ?: return false
        val bSlots=pocketSlots(current.pockets) ?: return false
        if(centreOnly) {
            // Real replay: cue/guide crossed the lower and upper-right
            // rims, displacing fitted well centres while all three disks
            // stayed put. Neither rim centres nor spin determine BALL aim.
            if(aSlots.size !in 4..6 || bSlots.size !in 4..6)return false
        } else {
            if(aSlots.size!=6 || bSlots.size!=6 || aSlots.keys!=bSlots.keys)return false
            // A shaft can split the dark well behind the cue. During a
            // manual editor turn only one unselected rim may shift, and
            // only when the shaft actually crosses it in either image.
            var crossed=false
            for ((slot,p) in aSlots) {
                val q=bSlots.getValue(slot)
                val shift=(p-q).length()
                if (shift<.012) continue
                if (turnPocket==null || !editor || !other.editor || !d.positionsOnly || !current.positionsOnly ||
                    crossed || (p-turnPocket).length()<.012 || (q-turnPocket).length()<.012 ||
                    !shaftAcross(p) && !other.shaftAcross(q)) return false
                if (shift>=.020) {
                    // A stick through the outside arc can displace a single
                    // corner by almost one radius. Both views must still
                    // identify the same recessed layout and the masked slot.
                    val before=PoolMouths.read(d.pockets) ?: return false
                    val after=PoolMouths.read(current.pockets) ?: return false
                    if (shift>=.030 || !before.recessed || !after.recessed ||
                        before.obscuredCorner!=slot && after.obscuredCorner!=slot) return false
                }
                crossed=true
            }
        }
        val seen=BooleanArray(d.balls.size)
        for (ball in d.balls) {
            val i=matchingDisk(current,ball,turningFrom=d.takeIf{centreOnly},recheckOnly=centreOnly) ?: return false
            val now=current.balls[i]
            if (seen[i] || ball.number!=null && now.number!=null && ball.number!=now.number) return false
            seen[i]=true
        }
        return true
    }

    /** During an existing held turn the shaft can cover the nominated
     * corner itself. Match all other geometry strictly. The caller may
     * use only the measured heading, never this fit for a solve or lock. */
    fun shaftMasksSelection(other:AssistFrame,selected:V):Boolean {
        if (!editor || !other.editor || !d.positionsOnly || !other.d.positionsOnly ||
            !other.stable || !other.usable() || other.d.ui.prohibited!=null) return false
        val before=PoolMouths.read(d.pockets) ?: return false
        val after=PoolMouths.read(other.d.pockets) ?: return false
        val slot=after.obscuredCorner ?: return false
        if (!before.recessed || !after.recessed || before.obscuredCorner!=null) return false
        val old=pocketSlots(d.pockets)?.get(slot) ?: return false
        val mask=pocketSlots(other.d.pockets)?.get(slot) ?: return false
        if ((old-selected).length()>=.012 || (old-mask).length() !in .012..<.030 ||
            !other.shaftAcross(mask)) return false
        val comparison=d.copy(pockets=d.pockets.map { if (it==old) mask else it })
        return copy(d=comparison).sameBoard(other)
    }

    /** Missing or extra contours alone cannot prove movement. A positive
     * change ends a manual turn, while uncertain geometry blocks feedback
     * until it matches the original board again. */
    fun positiveBoardChange(other:AssistFrame):Boolean {
        val a=d.table;val b=other.d.table
        if(screen!=other.screen || maxOf(abs(a.l-b.l),abs(a.r-b.r),abs(a.t-b.t),abs(a.b-b.b))>5)return true
        if(d.balls.size!=other.d.balls.size || d.balls.any{it.remembered} || other.d.balls.any{it.remembered})return false
        return d.balls.any { old ->
            other.d.balls.none { fresh ->
                (old.number==0)==(fresh.number==0) && (fresh.center-old.center).length()<=.75*old.radius
            }
        }
    }

    // A temporary bad measurement can suspend a held practice turn. It is
    // never a source of coordinates and never replaces the nominated board.
    fun canWaitForAim(other:AssistFrame):Boolean {
        val u=other.d.ui
        return other.editor && other.idle && other.d.positionsOnly && d.positionsOnly &&
            !u.placing && u.prohibited==null && u.meter!=null && (u.pull ?: .0) in .0.. .015 &&
            ((d.ui.spin ?: V.ZERO)-(u.spin ?: V.ZERO)).length()<=.05 &&
            !positiveBoardChange(other)
    }

    /** One recessed corner fit can shift when the overlay disappears, or
     * the contact ring can split one anonymous disk. Do not relax the cue,
     * selected pocket, other disks, or final verification. The caller must
     * obtain a second, independent strict match before changing reference. */
    fun editorRefit(other:AssistFrame,selected:V?):Boolean {
        if (!editor || !other.editor || !d.positionsOnly || !other.d.positionsOnly ||
            !other.stable || !other.usable() || !canWaitForAim(other) ||
            d.balls.size!=other.d.balls.size || d.balls.any { it.remembered } ||
            PoolMouths.read(d.pockets)?.recessed!=true || PoolMouths.read(other.d.pockets)?.recessed!=true)
            return false
        val a=pocketSlots(d.pockets) ?: return false
        val b=pocketSlots(other.d.pockets) ?: return false
        val shifted=a.keys.filter { (a.getValue(it)-b.getValue(it)).length()>=.012 }
        if (shifted.size==1) {
            val slot=shifted.single()
            val p=a.getValue(slot)
            if (slot%3==1 || (p-b.getValue(slot)).length()>=.020 ||
                selected!=null && (p-selected).length()<.012) return false
            return copy(d=d.copy(pockets=other.d.pockets)).sameBoard(other)
        }
        if (shifted.isNotEmpty()) return false
        val disk=d.balls.singleOrNull { matchingDisk(other.d,it)==null } ?: return false
        if (disk.number!=null) return false
        val match=matchingDisk(other.d,disk,d,recheckOnly=true) ?: return false
        val fresh=other.d.balls[match]
        if (fresh.number!=null || listOf(d,other.d).none { view ->
                view.ui.contact?.let { (it-disk.center).length()<3*disk.radius }==true
            }) return false
        return copy(d=d.copy(balls=d.balls.map { if(it===disk) fresh else it })).sameBoard(other)
    }

    /** Before any rotation, a fresh editor view may replace a stale picker
     * reference, but only on the same table and with the same measured cue. */
    fun samePickerField(other:AssistFrame):Boolean {
        val a=d.table;val b=other.d.table
        if (!editor || !other.editor || screen!=other.screen || !d.positionsOnly || !other.d.positionsOnly ||
            !other.stable || !other.usable() || other.d.ui.prohibited!=null ||
            maxOf(abs(a.l-b.l),abs(a.r-b.r),abs(a.t-b.t),abs(a.b-b.b))>3 ||
            ((d.ui.spin ?: V.ZERO)-(other.d.ui.spin ?: V.ZERO)).length()>.05) return false
        val white=d.balls.singleOrNull { it.number==0 && !it.remembered } ?: return false
        if (matchingDisk(other.d,white)==null) return false
        val old=pocketSlots(d.pockets) ?: return false
        val fresh=pocketSlots(other.d.pockets) ?: return false
        return old.size==6 && old.keys==fresh.keys && old.all { (slot,p)->(p-fresh.getValue(slot)).length()<.012 }
    }

    /** Retain a nominated disk across one vanished *virtual contact* only
     * when every real disk still matches uniquely. Never drop an independent
     * blocker, a remembered ball or a different selected target. */
    fun pickerContactRefit(other:AssistFrame,target:Reading):Boolean {
        if (!samePickerField(other) || d.balls.size!=other.d.balls.size+1 ||
            d.balls.any { it.remembered } || matchingDisk(other.d,target)==null) return false
        val oldRing=d.ui.contact ?: return false
        val newRing=other.d.ui.contact ?: return false
        val extra=d.balls.singleOrNull { matchingDisk(other.d,it)==null } ?: return false
        if (extra.number!=null || extra.darkDisk || extra.tint!=null || extra===target ||
            (extra.center-oldRing).length()>.45*extra.radius || (oldRing-newRing).length()>.45*extra.radius ||
            abs((target.center-oldRing).length()-target.radius-extra.radius)>.35*extra.radius) return false
        return copy(d=d.copy(balls=d.balls.filterNot { it===extra })).sameBoard(other)
    }

    fun point(raw:V):V {
        val scale=minOf(screen.w.toDouble()/screen.sw,screen.h.toDouble()/screen.sh)
        return d.table.point(raw.x*scale+(screen.w-screen.sw*scale)/2,
            raw.y*scale+(screen.h-screen.sh*scale)/2)
    }
}

/** The only output capable of touching the game. No spin, tap or pull variant. */
internal class AssistTurn(val screen:LabScreen,val at:Long,val drag:LabDrag)

/** Main-thread state. Worker calculations and gesture callbacks have one-use
 * identities. Neither can restart a cancelled session or initiate a shot. */
internal class PoolAssistAim(private val drill:AimDrill?=null,private val trainedProfile:()->JSONObject={JSONObject()}) {
    enum class State(val text:String) {
        IDLE("พร้อมช่วยเล็ง"), ACQUIRING("รอภาพโต๊ะใหม่"), SELECT_BALL("เลือกลูกบอล"), SELECT_POCKET("เลือกหลุม"),
        WAIT_TARGET("รอเห็นลูกในคิว"), CALCULATING("กำลังคำนวณ"), AIMING("กำลังเล็ง"), VERIFYING("กำลังปรับมุม"),
        READY("เล็งเสร็จแล้ว"), FAILED("อ่านภาพไม่ชัด"), CANCELLED("ยกเลิกแล้ว")
    }

    @Volatile var state=State.IDLE
        private set
    private var error:String?=null
    val label get()=error ?: when {
        acquiring || drill==null && active && !readableTurnFrame -> waitLabel
        queue!=null && state==State.SELECT_BALL -> "เลือก ${queue.targets.size} ลูก • แตะเป้าเริ่ม"
        queue!=null && state==State.WAIT_TARGET -> (if(readableTurnFrame)"รอลูกที่ยังไม่ผ่าน" else waitLabel)+" • "+queue.label
        queue!=null && active && readableTurnFrame && state in listOf(State.AIMING,State.VERIFYING) -> queue.label+" • "+drill?.progress
        bestPocket && state==State.SELECT_BALL -> "เลือกลูก • หาหลุมให้"
        bestPocket && state==State.CALCULATING -> "กำลังเทียบหลุม"
        drill==null -> state.text+(if(chosenRoute!=null && state in listOf(State.AIMING,State.VERIFYING,State.READY)) " $power%" else "")
        state==State.IDLE -> "แตะเป้าเลือกลูก"
        active && !readableTurnFrame -> waitLabel
        state==State.READY -> drill.result
        state==State.AIMING || state==State.VERIFYING -> drill.progress
        else -> state.text
    }
    val manualTurning get()=drill==null && (state==State.AIMING || state==State.VERIFYING)
    val waitingForEditor get()=manualTurning && control==Control.EDITOR && !readableTurnFrame
    val exactPrediction get()=state==State.VERIFYING || state==State.READY
    val selecting get()=state==State.SELECT_BALL || state==State.SELECT_POCKET
    val acquiring get()=state==State.ACQUIRING
    val active get()=acquiring || base!=null
    val blocksShot get()=drill!=null || active && state!=State.READY
    private var base:AssistFrame?=null
    private var live:AssistFrame?=null
    var ball:Reading?=null
        private set
    var hole:V?=null
        private set
    private var aim=PoolAutoAim()
    private var power=0
    private var goal=0.0
    private val failedHeadings=mutableListOf<Pair<Double,Int>>()
    private val exhaustedAngles=mutableListOf<Double>()
    @Volatile var preparation:AimPreparation?=null
        private set
    private var prepared=false
    // Unlike aim.moves, these span a replan. Count a completed, owned
    // drag once, even when the held gesture had multiple corrections.
    private var turnsCompleted=0
    private var searches=0
    var bestPocket=false
        private set
    private var attemptDeadline=0L
    private var bestTurnError=Double.POSITIVE_INFINITY
    private var chosenRoute:LabRoute?=null
    private var nearCheck:Double?=null
    private var checkedNear=false
    private var checkedPreview=false
    private var fineCorrection=false
    private var bestMiss=Double.POSITIVE_INFINITY
    private var missedLock=false
    private var autoPower=true
    val plannedPower get()=power
    val routeKind get()=chosenRoute?.kind
    private var until=0L
    private var after=0L
    private enum class Control { LEFT_CLOCK, EDITOR }
    private var control:Control?=null
    private var pending:AssistTurn?=null
    private var probeFrom:AssistFrame?=null
    private var lastPart:PracticeSweep?=null
    private var deliveredAt:Long?=null
    private var readableTurnFrame=true
    private var recheck:AssistFrame?=null
    // A practice picker does not own a game gesture yet. Keep that user's
    // explicit nomination through a short camera gap, not a stale aim plan.
    private var pickerSeenAt=0L
    private var pickerRecovering=false
    private var pickerCandidate:AssistFrame?=null
    private var pickerPocket:V?=null
    private val editorPicker get()=drill==null && selecting && base?.editor==true && pending==null

    private var changedCandidate:AssistFrame?=null
    private var changeFirst=0L
    private var changeCount=0
    private var waitLabel="รอภาพแนวเล็ง"
    private var retryRound=false
    private val queue=drill?.queue
    private var queueAnchor:AssistFrame?=null
    private var queueMissingSince:Long?=null
    private var queueFailures=0
    private val continuous get()=drill?.continuous==true
    private val ballDrill get()=drill?.lesson==AimLesson.BALL
    val turnFrame get()=live?.takeIf { readableTurnFrame && pending!=null && it.stable && it.d.ui.aimAngle!=null &&
        (control==Control.EDITOR && it.editor || drill==null && control==Control.LEFT_CLOCK) }
        ?.let { PoolAutoPlay.TurnFrame(it.at,it.d) }
    private val gestureLimit=7800L

    private fun sharedAim(f:AssistFrame)=PoolAutoAim(PoolSwipeMemory(trainedProfile(),f.screen,f.d.table.h,fit=false,drillSeed=true))

    var lastSolveMs:Long?=null
    var lastVerify:Boolean?=null
    // Diagnostic context survives a failed reset, without retaining a
    // usable frame, target, pending gesture or permission to continue.
    private var failureContext:JSONObject?=null
    private var checkReason:String?=null
    private var cameraGap:Long?=null
    private var cameraAge:Long?=null
    fun traceState(at:Long)=JSONObject().put("at_ms",at).put("assist_state",state.name)
        .put("label",label).put("control",control?.name).put("goal_deg",goal.takeIf{chosenRoute!=null})
        .put("pocket_slot",hole?.let { PoolMouths.slot(it) }?.takeIf { it>=0 })
        .put("power_pct",power.takeIf{chosenRoute!=null}).put("route_kind",chosenRoute?.kind)
        .put("actual_deg",live?.d?.ui?.aimAngle).put("moves",aim.moves)
        .put("turns_completed",turnsCompleted.takeIf { drill==null })
        .put("search_simulations",searches.takeIf { drill==null && it>0 })
        .put("short_rail",live?.shortRail?.takeIf { it })
        .put("pending",pending!=null).put("solver",work!=null).put("solve_ms",lastSolveMs).put("editor",live?.editor)
        .put("solve_phase",lastVerify?.let { if(it) "VERIFY" else "SEARCH" })
        .put("prepared",true.takeIf { prepared }).put("replans",(failedHeadings.size/2).takeIf { it>0 })
        .put("reason",checkReason).put("frame_gap_ms",cameraGap).put("frame_age_ms",cameraAge)
        .apply {
            failureContext?.let { prior ->
                put("from_state",prior.getString("assist_state"))
                for (k in listOf("control","pocket_slot","goal_deg","actual_deg","power_pct","route_kind","moves","editor",
                        "prepared","replans","reason","frame_gap_ms","frame_age_ms","solve_ms","solve_phase",
                        "turns_completed","search_simulations"))
                    if (prior.has(k) && (!k.startsWith("solve_") || !has(k))) put(k,prior.get(k))
            }
        }
    var work:DirectShot?=null
        private set

    fun reset(next:State=State.IDLE) {
        val stopped=if (next==State.CANCELLED && active && drill==null) traceState(0L) else null
        drill?.miss(next!=State.FAILED,live?.at ?: 0)
        lastSolveMs=null
        lastVerify=null
        failureContext=stopped
        checkReason=null
        cameraGap=null
        cameraAge=null
        failedHeadings.clear()
        exhaustedAngles.clear()
        preparation=null
        prepared=false
        turnsCompleted=0
        searches=0
        bestPocket=false
        attemptDeadline=0L
        bestTurnError=Double.POSITIVE_INFINITY
        chosenRoute=null
        nearCheck=null
        checkedNear=false
        checkedPreview=false
        bestMiss=Double.POSITIVE_INFINITY
        fineCorrection=false
        missedLock=false
        autoPower=true
        deliveredAt=null
        lastPart=null
        base=null
        live=null
        ball=null
        hole=null
        pending=null
        probeFrom=null
        readableTurnFrame=true
        recheck=null
        pickerSeenAt=0L
        pickerRecovering=false
        pickerCandidate=null
        pickerPocket=null
        changedCandidate=null
        changeCount=0
        retryRound=false
        queueMissingSince=null
        queueFailures=0
        work=null
        error=null
        state=next
        control=null
        after=0
        aim=PoolAutoAim()
    }

    fun previewAgrees(frame:Detection,focus:PoolFocus?):Boolean? {
        if(drill!=null || state!=State.READY)return null
        val board=focus?.board ?: return null
        if(board.contactOnly || board.previewPct!=power)return null
        val target=ball?.let{matchingDisk(frame,it)} ?: return null
        val pocket=hole ?: return null
        if (board.lines.any { it.cue && it.potted }) return false
        val line=board.lines.firstOrNull{it.index==target} ?: return false
        return board.target==target && line.potted && line.pocket?.let{(it-pocket).length()<.012}==true
    }

    /** The actual post-turn forecast missed. Keep the nominated pair and
     * try another physics-proven angle, not the same rejected heading. */
    fun replanPrediction(frame:AssistFrame,now:Long,exhausted:Double?=null,missedContact:Boolean=false) {
        checkReason=when {
            missedContact -> "LOCK_MISSED"
            exhausted==null -> "PREVIEW_MISSED"
            else -> "VERIFY_MISSED"
        }
        val index=ball?.let{matchingDisk(frame.d,it)}
        val pocket=hole?.let{p->frame.d.pockets.indices.singleOrNull{(frame.d.pockets[it]-p).length()<.012}}
        val angle=frame.d.ui.aimAngle
        if(drill!=null || index==null || pocket==null || angle==null || !frame.stable || !frame.usable() ||
            now-frame.at !in 0..500 || !readableTurnFrame || failedHeadings.size>=8 ||
            now>=attemptDeadline)return fail("แนวทำนายยังไม่ลงหลุม")
        // A single pixel of rim jitter can flip an exact preview after a
        // successful solve. Block W immediately, then reacquire the optical
        // lock and check permitted powers before ordering another rotation.
        // Keep closing the measured residual while each correction beats
        // optical jitter. Once progress stalls, try another route instead
        // of alternating between the same two angles.
        val residual=abs(PoolAutoAim.error(goal,angle))
        val refine=chosenRoute?.kick==null && !missedContact && frame.d.ui.prohibited==null &&
            frame.d.ui.guide?.target==index && residual in PoolAutoAim.FINE_STEP..PoolAutoAim.TOLERANCE &&
            residual+.02<bestMiss
        if ((refine || !checkedPreview && exhausted==null && state==State.READY) &&
            control==Control.EDITOR && pending==null && frame.editor && now-frame.at<=200) {
            checkedPreview=true
            fineCorrection=refine
            if (refine) bestMiss=residual
            aim.resetLock()
            after=now
            until=attemptDeadline
            state=if (fineCorrection) State.AIMING else State.VERIFYING
            return
        }
        // An unconfirmable contact or a heading exhausted at all permitted
        // powers cannot be recovered by asking for the same lock again.
        if (exhausted!=null) exhaustedAngles.add(exhausted)
        failedHeadings.add(goal to power)
        failedHeadings.add(angle to power)
        base=frame
        aim=PoolAutoAim()
        deliveredAt=null
        lastPart=null
        after=now
        until=attemptDeadline
        state=State.CALCULATING
        work=DirectShot(frame.d,index,pocket,power,excludedShots=failedHeadings.toList(),
            autoPower=autoPower,allowIndirect=true,rejectedAngles=exhaustedAngles.toList())
    }

    /** The selected queue survives recoverable interruptions. The caller
     * must still stop sending gestures until the game/table is verified. */
    fun recoverInput(message:String):Boolean {
        if(queue==null || !active)return false
        readableTurnFrame=false
        waitLabel=message
        aim.resetLock()
        return true
    }

    fun fail(message:String=State.FAILED.text) {
        if(queue!=null && active && queueAnchor!=null && !selecting && !queue.complete) {
            if(pending!=null) { recoverInput(message);return }
            deferQueued(live?.at ?: 0)
            waitLabel=message
            readableTurnFrame=false
            return
        }
        val previous=if(drill==null) traceState(0L) else null
        reset(State.FAILED)
        failureContext=previous
        error=message
    }

    // A manual request can clear an obstructed view in the editor once.
    // Only the user can subsequently select a ball and pocket.
    fun requestManual(now:Long) {
        check(drill==null && !active)
        reset(State.ACQUIRING)
        after=now
        until=now+1800
        waitLabel=State.ACQUIRING.text
    }

    /** Consume a request once, only on two matching post-tap observations.
     * The caller checks foreground, controls and the picker bounds again. */
    fun acquire(frame:AssistFrame?,signal:PoolTurnGuard.Signal,now:Long,
                patch:AimPatch?=null,rotate:((AssistTurn)->Boolean)?=null):Boolean {
        if (!acquiring) return false
        checkTime(now)
        if (!acquiring) return false
        val origin=probeFrom
        if (signal==PoolTurnGuard.Signal.RIGHT || origin!=null && signal!=PoolTurnGuard.Signal.UNKNOWN) {
            fail("รอเทิร์นเรา")
            return false
        }
        if (pending!=null) return false
        if (frame==null || frame.at<=after || now-frame.at !in 0..500) {
            checkReason=if (frame==null) "NO_FRAME" else "STALE"
            cameraAge=frame?.let { (now-it.at).coerceAtLeast(0) }
            live=null
            waitLabel="รอภาพโต๊ะใหม่"
            return false
        }
        checkReason=null
        cameraAge=null
        if (origin!=null && (!frame.editor || !origin.canWaitForAim(frame))) {
            fail("หยุดหัน • ตรวจโต๊ะใหม่")
            return false
        }
        val problem=frame.blockedBy()
        val shaft=frame.d.ui.cueAngle
        val probe=origin==null && signal==PoolTurnGuard.Signal.UNKNOWN && frame.editor &&
            shaft!=null && shaft in .0..360.0 && frame.d.ui.aimAngle==null &&
            frame.d.ui.contact==null && frame.d.ui.guide==null && frame.d.ui.prohibited==null &&
            frame.d.positionsOnly && (frame.d.ui.spin ?: V.ZERO).length()<=1 &&
            frame.blockedBy(probe=true)==null
        if (problem!=null && !probe || origin!=null && (frame.d.ui.aimAngle==null ||
                !origin.sameBoard(frame) || shaft==null ||
                abs(PoolAutoAim.error(shaft,requireNotNull(origin.d.ui.cueAngle)))<1.0)) {
            live=null
            waitLabel=problem ?: "รอเส้นขาวหลังหันคิว"
            return false
        }
        val last=live
        live=frame
        waitLabel="รอโต๊ะนิ่ง"
        if (!frame.stable || last==null || frame.at-last.at !in 1..500 || !last.sameBoard(frame)) return false
        if (probe) {
            val previous=last.d.ui.cueAngle ?: return false
            if (!last.editor || !last.stable || last.d.ui.aimAngle!=null || now-frame.at>200 ||
                frame.at-last.at>350 || abs(PoolAutoAim.error(requireNotNull(shaft),previous))>1.0 ||
                patch==null || rotate==null || until-now<550) return false
            val drag=PoolAutoAim.reveal(frame.d,patch) ?: return false
            val turn=AssistTurn(frame.screen,frame.at,drag)
            pending=turn
            probeFrom=frame
            live=null
            waitLabel="ลองหันคิวเพื่ออ่านภาพ"
            if (!rotate(turn)) fail("หันคิวไม่ได้ • ตรวจพื้นที่โต๊ะ")
            return false
        }
        if (!last.usable() || origin!=null && (!last.stable || last.d.ui.aimAngle==null ||
            abs(PoolAutoAim.error(requireNotNull(last.d.ui.aimAngle),requireNotNull(frame.d.ui.aimAngle)))>1.0)) return false
        reset()
        return true
    }

    fun start(frame:AssistFrame?,percent:Int,now:Long,choosePocket:Boolean=false) {
        if (active && drill!=null && state==State.READY) reset()
        if (active) return reset(State.CANCELLED)
        if (frame==null || now-frame.at !in 0..500) return fail("รอภาพโต๊ะใหม่")
        if (!frame.stable || !frame.usable(ballDrill)) return fail(when {
            drill==null -> frame.blockedBy() ?: "รอโต๊ะนิ่ง"
            frame.d.ui.placing -> "รอวางลูกเสร็จ"
            frame.d.balls.any { it.remembered } -> "รอเห็นลูกครบ"
            !ballDrill && PoolMouths.read(frame.d.pockets)==null -> "รอเห็นครบ 6 หลุม"
            !frame.idle -> "รอแถบแรงซ้ายนิ่ง"
            frame.d.ui.aimAngle==null || frame.d.ui.cueAngle==null -> "รอเห็นไม้และเส้นเล็ง"
            else -> "รอหลักฐานมุมและลูกเป้า"
        })
        reset(State.SELECT_BALL)
        bestPocket=choosePocket && drill==null
        power=percent
        base=frame
        live=frame
        until=now+30_000
        pickerSeenAt=frame.at
        if(queue!=null && queueAnchor!=null) {
            state=State.WAIT_TARGET
            queue.advance()
        }
    }

    /** Same crosshair confirms the selection; no additional action button. */
    fun confirmQueue(now:Long):Boolean {
        val q=queue ?: return false
        if(state!=State.SELECT_BALL || q.targets.isEmpty())return false
        val f=live ?: return false
        if(now-f.at !in 0..500 || !f.editor || !f.stable || !f.usable(true))return false
        queueAnchor=f
        state=State.WAIT_TARGET
        ball=null
        nextQueued(f,now)
        return true
    }

    private fun queueBoard(f:AssistFrame):Boolean {
        val anchor=queueAnchor ?: return true
        val a=anchor.d.table;val b=f.d.table
        val white=anchor.d.balls.singleOrNull{it.number==0} ?: return false
        return anchor.screen==f.screen && maxOf(abs(a.l-b.l),abs(a.r-b.r),abs(a.t-b.t),abs(a.b-b.b))<=5 &&
            matchingDisk(f.d,white)?.let{!f.d.balls[it].remembered}==true
    }

    private fun nextQueued(f:AssistFrame,now:Long) {
        val q=queue ?: return
        if(!f.editor || !f.stable || !f.usable(true) || !queueBoard(f) || now-f.at !in 0..200)return
        val (_,index)=q.next(f.d) ?: return
        val target=f.d.balls[index]
        val angle=AimDrill.centre(f.d,index,allowBlocked=true) ?: return
        val lesson=requireNotNull(drill)
        lesson.select(f,target,null,now)
        base=f;live=f;ball=target
        goal=angle;aim=lesson.aim(f,goal)
        pending=null;work=null;lastPart=null;deliveredAt=null;control=null
        changedCandidate=null;changeCount=0;retryRound=false
        queueMissingSince=null;queueFailures=0
        readableTurnFrame=true;after=now;until=now+18_000
        state=State.AIMING
    }

    private fun deferQueued(now:Long) {
        val q=queue ?: return
        drill?.miss(false,now)
        q.defer()
        ball=null;work=null;pending=null;lastPart=null;deliveredAt=null;control=null
        changedCandidate=null;changeCount=0;retryRound=false
        queueMissingSince=null;queueFailures=0
        state=State.WAIT_TARGET
    }

    val canChangeManualPower get()=drill==null && !acquiring && pending==null

    /** Invalidate the previous direct-shot solution when the user picks
     * another force. Keep their nominated ball/pocket where still valid. */
    fun changeManualPower(percent:Int,now:Long) {
        if (!canChangeManualPower || power==percent) return
        power=percent
        failedHeadings.clear()
        exhaustedAngles.clear()
        preparation=null
        prepared=false
        autoPower=false
        bestMiss=Double.POSITIVE_INFINITY
        fineCorrection=false
        checkedPreview=false
        if (!active || selecting) return
        val f=live ?: return fail("เปลี่ยนแรงแล้ว • เลือกเป้าใหม่")
        val target=ball?.let { matchingDisk(f.d,it) }
        val pocket=hole?.let { p -> f.d.pockets.indices.singleOrNull { (f.d.pockets[it]-p).length()<.012 } }
        if (target==null || pocket==null && !bestPocket || !f.usable() || !f.stable ||
            now-f.at !in 0..500 || base?.sameBoard(f)!=true) {
            fail("เปลี่ยนแรงแล้ว • เลือกเป้าใหม่")
            return
        }
        base=f
        aim=PoolAutoAim()
        deliveredAt=null
        lastPart=null
        after=now
        until=now+18_000
        attemptDeadline=until
        state=State.CALCULATING
        if (bestPocket) hole=null
        work=DirectShot(f.d,target,if (bestPocket) DirectShot.BEST_POCKET else requireNotNull(pocket),
            percent,allowIndirect=true)
    }

    fun checkTime(now:Long) {
        if (acquiring) {
            if (now>until) {
                if(checkReason==null)checkReason="TIME_LIMIT"
                fail(waitLabel)
            }
            return
        }
        val f=live ?: return
        if (editorPicker) {
            if (now>until || now-pickerSeenAt !in 0..1800) {
                if (checkReason==null)checkReason=if(now>until) "TIME_LIMIT" else "STALE"
                return fail(if (!readableTurnFrame) waitLabel else "หมดเวลาช่วยเล็ง")
            }
            if (now-f.at !in 0..500) {
                readableTurnFrame=false
                pickerRecovering=true
                preparation=null
                waitLabel="รอภาพโต๊ะใหม่"
            }
            return
        }
        // Continuous practice pauses input during missing frames. A failed
        // attempt is scored on the next verified board, not a session stop.
        if (continuous) {
            if (now-f.at>500) {
                readableTurnFrame=false
                aim.resetLock()
            }
            if (pending==null && !selecting && state!=State.WAIT_TARGET && now>until) retryRound=true
            return
        }
        if (now>until || now-f.at !in 0..800 || pending?.let { now-it.at>gestureLimit }==true) {
            if (drill==null) {
                cameraAge=(now-f.at).coerceAtLeast(0)
                if(checkReason==null)checkReason=if (now-f.at !in 0..800) "STALE" else "TIME_LIMIT"
            }
            if (state==State.READY) reset() else fail(if (!readableTurnFrame) waitLabel else "หมดเวลาช่วยเล็ง")
        }
    }

    fun tap(raw:V,now:Long) {
        checkTime(now)
        if (!selecting) return
        val f=live ?: return
        if (!readableTurnFrame) {
            // Remember only a user's explicit pocket tap in the existing
            // picker. It may be used after a fresh, strict board match.
            if (editorPicker && state==State.SELECT_POCKET && ball!=null && now-pickerSeenAt in 0..1800) {
                val p=f.point(raw)
                pickerPocket=f.d.pockets.singleOrNull { (it-p).length()<=GuideInk.POCKET_RADIUS }
            }
            return
        }
        if (now-f.at>500) { if(queue==null)fail("รอภาพโต๊ะใหม่");return }
        val point=f.point(raw)
        val nearest=f.d.balls.minByOrNull { (it.center-point).length() } ?: return
        if ((nearest.center-point).length()<=nearest.radius*1.25) {
            if (nearest.number!=0) {
                if(queue!=null) {
                    if(f.stable && f.editor)queue.toggle(nearest)
                    ball=queue.targets.lastOrNull()?.reading
                    return
                }
                ball=nearest
                if (drill?.lesson==AimLesson.BALL) {
                    if (!f.stable) return fail("รอโต๊ะนิ่ง")
                    // Only a valid nomination opens a scored round or a clip.
                    val angle=AimDrill.centre(f.d,f.d.balls.indexOf(nearest),rejected=::fail) ?: return
                    drill.select(f,nearest,null,now)
                    base=f
                    goal=angle
                    aim=drill.aim(f,goal)
                    state=State.AIMING
                    until=now+18_000
                    after=now
                } else if (bestPocket) {
                    if (!f.stable || !f.usable()) return fail("รอโต๊ะนิ่ง")
                    val index=matchingDisk(f.d,nearest) ?: return fail("ตรวจเป้าและหลุมใหม่")
                    nominate(f,index,DirectShot.BEST_POCKET,now)
                } else {
                    state=State.SELECT_POCKET
                    // A practice picker must not compete with fresh optical
                    // acquisition for CPU before the player picks a pocket.
                    preparation=if (drill==null && !f.editor && autoPower && f.stable && f.usable())
                        AimPreparation(f.d,f.d.balls.indexOf(nearest),power) else null
                }
            }
            return
        }
        val target=ball ?: return
        val pocket=f.d.pockets.singleOrNull { (it-point).length()<=GuideInk.POCKET_RADIUS } ?: return
        val index=matchingDisk(f.d,target) ?: return fail("ตรวจเป้าและหลุมใหม่")
        if (!f.stable) return fail("รอโต๊ะนิ่ง")
        drill?.select(f,target,pocket,now)
        nominate(f,index,f.d.pockets.indexOf(pocket),now)
    }

    private fun nominate(f:AssistFrame,index:Int,slot:Int,now:Long) {
        pickerPocket=null
        pickerCandidate=null
        pickerRecovering=false
        hole=f.d.pockets.getOrNull(slot)
        base=f
        state=State.CALCULATING
        until=now+18_000
        attemptDeadline=until
        after=now
        val hint=preparation?.candidate(f.d,index,slot)
        preparation=null
        work=DirectShot(f.d,index,slot,power,autoPower=autoPower,prepared=hint)
    }

    fun solved(job:DirectShot,angle:Double?,now:Long) {
        checkTime(now)
        if (job!==work) return
        work=null
        if (!job.verify && drill==null) {
            searches+=job.simulations
        }
        if (job.verify && drill==null && !readableTurnFrame) {
            // The camera lost the line during the solve. Resume only on
            // a fresh lock, even if the old verification found no shot.
            aim.resetLock()
            state=State.AIMING
            return
        }
        if (angle==null) {
            val f=live
            if (job.verify && nearCheck!=null) resumeCorrection(now)
            else if (continuous && job.verify && f!=null && f.stable && f.usable() && now-f.at in 0..200)
                retry(f,now,"แนวไม่ตรง • ลองใหม่")
            else if(drill==null && job.verify && f!=null) replanPrediction(f,now,job.frame.ui.aimAngle)
            else if(job.pocket==DirectShot.BEST_POCKET) fail("ไม่พบหลุมที่เล็งได้ • เลือกลูกใหม่")
            else if(drill==null && failedHeadings.isNotEmpty()) fail("แนวทำนายยังไม่ลงหลุม")
            else fail(if (job.allowIndirect) "ไม่พบวิถีที่ลงหลุมนี้อย่างปลอดภัย" else "ไม่พบวิถียิงตรง")
            return
        }
        if (job.verify) {
            val f=live ?: return fail("รอภาพใหม่")
            val measured=f.heading
            if(!readableTurnFrame || !f.stable || measured==null ||
                abs(PoolAutoAim.error(angle,measured))>PoolAutoAim.TOLERANCE) {
                // Async verification cannot certify an old heading while
                // the fresh camera is correcting or the line is occluded.
                aim.resetLock()
                state=State.AIMING
                return
            }
            // Confirm using the selected force on the actually measured
            // heading; verify may find a better force without moving the cue.
            if (nearCheck!=null) {
                goal=angle
                nearCheck=null
            }
            job.solution?.let { power=it.percent;chosenRoute=it.route }
            ready(requireNotNull(live),now)
        }
        else {
            nearCheck=null
            checkedNear=false
            checkedPreview=false
            bestMiss=Double.POSITIVE_INFINITY
            fineCorrection=false
            missedLock=false
            if (job.pocket==DirectShot.BEST_POCKET) {
                val slot=job.solution?.route?.pocket ?: return fail("ตรวจเป้าและหลุมใหม่")
                hole=job.frame.pockets.getOrNull(slot) ?: return fail("ตรวจเป้าและหลุมใหม่")
            }
            prepared=job.usedPreparation
            goal=angle
            bestTurnError=Double.POSITIVE_INFINITY
            job.solution?.let { plan ->
                power=plan.percent
                chosenRoute=plan.route
                drill?.plannedPocket(power,plan.route.kind)
            }
            aim=drill?.aim(requireNotNull(live),angle) ?: sharedAim(requireNotNull(live))
            state=State.AIMING
        }
    }

    private fun ready(f:AssistFrame,now:Long) {
        val next=drill?.verified(f,now)
        queueFailures=0
        val q=queue
        if(q!=null && drill?.targetMastered==true) {
            q.advance()
            if(!q.complete) {
                state=State.WAIT_TARGET;ball=null;pending=null;work=null
                live=f;base=f;after=now;until=Long.MAX_VALUE
                return
            }
        }
        if (next==null) {
            state=State.READY
            until=Long.MAX_VALUE
        } else {
            aim=drill?.setupAim(f) ?: PoolAutoAim()
            after=now
            deliveredAt=null
            goal=next
            state=State.AIMING
            until=now+18_000
        }
    }

    private fun retry(f:AssistFrame,now:Long,message:String) {
        if (!continuous) { fail(message); return }
        val lesson=requireNotNull(drill)
        val q=queue
        if(q!=null && ++queueFailures>=3 && q.targets.any{!it.complete && it!==q.active?.let{index->q.targets[index]} && q.match(f.d,it)!=null}) {
            deferQueued(now)
            return
        }
        if (lesson.resetting) {
            // A failed setup angle isn't a trial. Begin the next actual
            // trial at the angle the game really shows.
            aim=lesson.repeatFrom(f,requireNotNull(ball),hole,now)
            goal=lesson.targetAngle
        } else {
            val next=lesson.failedRound(now)
            if (next==null) {
                fail(message)
                return
            }
            goal=next
            aim=lesson.setupAim(f)
        }
        base=f
        live=f
        pending=null
        lastPart=null
        deliveredAt=null
        work=null
        readableTurnFrame=true
        retryRound=false
        after=now
        until=now+18_000
        state=State.AIMING
    }

    // Rotation rejected by the system: retain the target, log the failed
    // gesture, and wait for a fresh editor frame before a new attempt.
    fun rotationRejected(turn:AssistTurn,now:Long) {
        if (!owns(turn)) return
        delivered(turn,false,now)
    }

    fun continued(turn:AssistTurn,part:PracticeSweep,ended:Long,read:Long) {
        if (!owns(turn)) return
        val before=lastPart ?: return
        drill?.let {
            it.trace.delivered(ended,true)
            it.trace.response(read,PoolAutoAim.error(part.before,before.before),false)
        }
        aim.continued(part)
        lastPart=part
        drill?.let { it.trace.rotate(read,it.number,turn.screen,part.drag(),aim,part.before,goal,it.resetting) }
    }

    fun owns(turn:AssistTurn)=pending===turn

    fun canCheckKick(turn:AssistTurn)=owns(turn) && drill==null && control==Control.EDITOR &&
        chosenRoute?.kick!=null && !checkedNear

    /** Stop the held drag once for this route. The planned goal stays
     * unchanged until fresh post-UP frames and a full simulation agree. */
    fun checkKick(turn:AssistTurn,angle:Double) {
        if (!canCheckKick(turn) || !readableTurnFrame ||
            abs(PoolAutoAim.error(angle,goal))>HeldAimFeedback.KICK_RECHECK) return
        nearCheck=angle
        checkedNear=true
        aim.resetLock()
    }

    private fun resumeCorrection(now:Long) {
        nearCheck=null
        work=null
        aim.resetLock()
        after=now
        state=State.AIMING
    }

    fun delivered(turn:AssistTurn,ok:Boolean,now:Long,reason:String?=null) {
        if (!owns(turn)) return
        pending=null
        lastPart=null
        if (acquiring) {
            if (!ok || now>until || now-turn.at !in 0..800) return fail("การหันถูกขัดจังหวะ")
            after=now
            live=null
            waitLabel="รอเส้นขาวหลังหันคิว"
            return
        }
        val confirmed=ok && now-turn.at in 0..gestureLimit
        drill?.trace?.delivered(now,confirmed)
        if (!confirmed) {
            if (drill==null) checkReason=reason ?: if (ok) "GESTURE_TIMEOUT" else "GESTURE_CANCELLED"
            if (!continuous) return fail("การหันถูกขัดจังหวะ")
            retryRound=true
            after=now
            state=State.VERIFYING
            return
        }
        if (drill==null) turnsCompleted++
        if (nearCheck!=null) checkReason="KICK_RECHECK"
        deliveredAt=now
        after=now
        state=State.VERIFYING
    }

    /** A short selection-time mismatch is not a verified board change.
     * Reacquire two fresh complete observations before re-arming the picker.
     * The normal solver and motor never receive the stale reference. */
    private fun recoverEditorPicker(ref:AssistFrame,last:AssistFrame,frame:AssistFrame?,
                                    signal:PoolTurnGuard.Signal,now:Long):Boolean {
        if (!editorPicker) return false
        if (signal!=PoolTurnGuard.Signal.UNKNOWN) { fail("รอเทิร์นเรา");return true }
        checkTime(now)
        if (!editorPicker) return true
        if (frame!=null && frame.at>pickerSeenAt && now-frame.at in 0..500) pickerSeenAt=frame.at
        val fresh=frame!=null && frame.at>last.at && now-frame.at in 0..500
        val changedCount=frame!=null && frame.d.balls.size!=ref.d.balls.size
        val gap=frame==null || frame.at-last.at>800
        val readable=frame!=null && fresh && frame.editor && frame.stable && frame.usable()
        // A visible left power bar keeps the picker on this table. A
        // coordinate/count disagreement is a new fit, not a new turn.
        val same=frame!=null && ref.sameBoard(frame)
        val smallRefit=frame!=null && ref.editorRefit(frame,null)
        if (!pickerRecovering && !changedCount && !gap && readable && (same || smallRefit)) {
            // The player may take time to choose. Only a live, matching
            // practice board refreshes this wait, never a gap or held drag.
            if (same) until=now+30_000
            return false
        }
        readableTurnFrame=false
        pickerRecovering=true
        preparation=null
        aim.resetLock()
        waitLabel=if (gap || !readable) "รอภาพโต๊ะใหม่" else "ตรวจตำแหน่งลูกและหลุม"
        checkReason=if (gap) "FRAME_GAP" else if (changedCount) "BALL_COUNT" else "UNREADABLE"
        cameraGap=frame?.let { (it.at-last.at).coerceAtLeast(0) }
        cameraAge=(now-(frame?.at ?: pickerSeenAt)).coerceAtLeast(0)
        if (!readable || frame==null) {
            pickerCandidate=null
            // A measured frame without the left control is not stationary.
            // Revoke any old pocket request; a missing capture alone is not
            // evidence that the game state changed.
            if (frame!=null && fresh && frame.d.ui.meter==null) {
                ball=null;pickerPocket=null;state=State.SELECT_BALL
            }
            return true
        }
        if (ref.screen!=frame.screen) { fail("ขนาดหน้าจอเปลี่ยน • เปิดตัวเลือกใหม่");return true }
        val prior=pickerCandidate
        pickerCandidate=frame
        if (prior==null || frame.at-prior.at !in 1..500 || !prior.sameBoard(frame)) return true
        val nominated=ball
        val retain=nominated!=null && matchingDisk(frame.d,nominated)!=null &&
            (ref.sameBoard(frame) || ref.editorRefit(frame,null) || ref.pickerContactRefit(frame,nominated))
        val requested=pickerPocket.takeIf { retain }
        base=frame;live=frame
        pickerSeenAt=frame.at
        until=now+30_000
        pickerCandidate=null;pickerPocket=null;pickerRecovering=false;recheck=null
        readableTurnFrame=true
        checkReason="REFIT"
        // A real addition/removal or ambiguous old contour is not ignored.
        // Start a fresh selection instead of cancelling the entire picker.
        if (!retain) { ball=null;state=State.SELECT_BALL }
        else {
            ball=frame.d.balls[requireNotNull(matchingDisk(frame.d,requireNotNull(nominated)))]
            state=State.SELECT_POCKET
            val hole=requested?.let { p->frame.d.pockets.singleOrNull { (it-p).length()<.012 } }
            if (hole!=null) tap(frame.screen.project(GuideInk.pixel(frame.d.table,hole)),now)
        }
        return true
    }

    fun observe(observedFrame:AssistFrame?,signal:PoolTurnGuard.Signal,now:Long,patch:AimPatch?=null):AssistTurn? {
        val frame=if(ballDrill)observedFrame?.measuredForBallDrill() else observedFrame
        val ref=base ?: return null
        val last=live ?: return null
        if (recoverEditorPicker(ref,last,frame,signal,now)) return null
        if (continuous) {
            if (signal!=PoolTurnGuard.Signal.UNKNOWN || frame?.d?.ui?.placing==true) {
                // Never rotate outside the authorised editor or while moving a ball.
                readableTurnFrame=false
                waitLabel=if (frame?.d?.ui?.placing==true) "กำลังจัดลูก" else "รอโต๊ะฝึก"
                aim.resetLock()
                if (pending==null && signal!=PoolTurnGuard.Signal.UNKNOWN && queue==null) fail("ใช้เฉพาะโต๊ะฝึก")
                return null
            }
            if (frame==null || !frame.usable(ballDrill) || !frame.editor || now-frame.at !in 0..500) {
                readableTurnFrame=false
                waitLabel=when {
                    frame==null -> "รอภาพเกมใหม่"
                    !frame.idle -> "รอแถบแรงซ้าย"
                    !frame.editor -> "รอโต๊ะฝึก"
                    else -> frame.blockedBy(ballDrill) ?: "รอภาพใหม่"
                }
                // A blink in the guide invalidates lock evidence. A fresh
                // view of the same board can resume the very same trial.
                aim.resetLock()
                return null
            }
            val q=queue
            if(q!=null) {
                if(!queueBoard(frame)) {
                    readableTurnFrame=false;waitLabel="ตำแหน่งโต๊ะเปลี่ยน • รอจัดกลับ";aim.resetLock()
                    return null
                }
                if(state==State.WAIT_TARGET) {
                    live=frame;base=frame;readableTurnFrame=true
                    if(frame.at>after && pending==null)nextQueued(frame,now)
                    return null
                }
                if(selecting) {
                    // Nomination list is immutable between taps, not tied to scan order.
                    live=frame;base=frame;readableTurnFrame=true;return null
                }
                val entry=q.active?.let{q.targets[it]}
                if(entry!=null && q.match(frame.d,entry)==null) {
                    readableTurnFrame=false;waitLabel="ลูกเป้าถูกบัง • รอหรือสลับ";aim.resetLock()
                    val since=queueMissingSince ?: now.also{queueMissingSince=it}
                    if(pending==null && frame.stable && now-since>=4000L &&
                        q.targets.any{it!==entry && !it.complete && q.match(frame.d,it)!=null}) {
                        deferQueued(now);live=frame;base=frame;readableTurnFrame=true
                        nextQueued(frame,now)
                    }
                    return null
                }
                queueMissingSince=null
            }
            if (!ref.sameBoard(frame,ballDrill)) {
                readableTurnFrame=false
                waitLabel="ตรวจตำแหน่งลูกเป้าใหม่"
                aim.resetLock()
                if(!ballDrill) {
                    if(pending==null && frame.stable)fail("โต๊ะเปลี่ยน เลือกใหม่")
                    return null
                }
                // No false board-change from a single contour. Do not emit
                // commands with uncertain locations while reacquiring.
                val previous=changedCandidate
                if(previous==null || frame.at<=previous.at || frame.at-previous.at>500 ||
                    !previous.sameBoard(frame,true)) {
                    changeFirst=frame.at
                    changeCount=1
                } else changeCount++
                changedCandidate=frame
                if(pending==null && frame.stable && changeCount>=3 && frame.at-changeFirst>=250) {
                    if(q==null && ref.positiveBoardChange(frame))fail("ตำแหน่งลูกเปลี่ยนจริง • เลือกใหม่")
                    else if((q!=null && q.active?.let{q.match(frame.d,q.targets[it])}!=null) ||
                        ball?.let{ref.canRefreshBallReference(frame,it)}==true) {
                        // Reacquire a stable current outline set instead of
                        // waiting indefinitely for a stale fragment to return.
                        base=frame;live=frame;changedCandidate=null;changeCount=0
                        val lesson=requireNotNull(drill)
                        aim=if(lesson.resetting)lesson.setupAim(frame) else lesson.aim(frame,goal)
                        deliveredAt=null;lastPart=null;work=null;readableTurnFrame=true
                        retryRound=false;after=now;until=now+18_000
                        state=State.AIMING
                    }
                }
                return null
            }
            val recovered=changedCandidate!=null
            changedCandidate=null
            changeCount=0
            if (frame.at<=last.at) return null
            if(recovered && ballDrill && frame.at-last.at>800 && now<=until && !retryRound) {
                live=frame
                readableTurnFrame=true
                aim.resetLock()
                return null
            }
            // A fresh observation after a gap replaces old coordinates.
            if (frame.at-last.at>800 || now>until || retryRound) {
                live=frame
                readableTurnFrame=false
                aim.resetLock()
                if (selecting) {
                    base=frame
                    until=now+30_000
                    readableTurnFrame=true
                    return null
                }
                retryRound=true
                if (pending!=null) return null
                if (frame.stable && now-frame.at<=200) retry(frame,now,"ยังไม่ตรง • ลองใหม่")
                return null
            }
        }
        // The guideline can disappear for a single frame during rotation.
        // With a held editor gesture, wait for a fresh usable frame rather
        // than cancel on that one sample. Never expose the prior frame as
        // current feedback; actual placement, turn loss or timeout still stop.
        if (drill!=null && pending!=null && control==Control.EDITOR &&
            (frame==null || !frame.usable(ballDrill))) {
            readableTurnFrame=false
            if (frame?.d?.ui?.placing==true || signal!=PoolTurnGuard.Signal.UNKNOWN ||
                now-last.at !in 0..800 || now>until) fail()
            return null
        }
        val fresh=frame!=null && frame.at-last.at in 1..800 && now-frame.at in 0..500 && now<=until
        val turnPocket=hole?.takeIf { drill==null && control==Control.EDITOR && chosenRoute!=null &&
            signal==PoolTurnGuard.Signal.UNKNOWN }
        val masked=turnPocket!=null && pending?.drag?.sweep!=null && frame!=null && fresh &&
            now-frame.at<=200 && last.editor && ref.shaftMasksSelection(frame,turnPocket)
        val problem=if (frame==null || !fresh) "รอภาพโต๊ะใหม่"
            else frame.blockedBy(ballDrill) ?: "ตรวจตำแหน่งลูกและหลุม".takeUnless { masked || ref.sameBoard(frame,ballDrill,turnPocket) }
        if (frame==null || problem!=null) {
            if (drill==null) {
                cameraGap=frame?.let { (it.at-last.at).coerceAtLeast(0) }
                cameraAge=(now-(frame?.at ?: last.at)).coerceAtLeast(0)
                checkReason=when {
                    frame==null -> "NO_FRAME"
                    now>until -> "TIME_LIMIT"
                    frame.at<=last.at -> "OUT_OF_ORDER"
                    frame.at-last.at>800 -> "FRAME_GAP"
                    now-frame.at !in 0..500 -> "STALE"
                    frame.blockedBy()!=null -> "UNREADABLE"
                    ref.d.balls.size!=frame.d.balls.size -> "BALL_COUNT"
                    ref.d.balls.any { matchingDisk(frame.d,it)==null } -> "DISK_FIT"
                    ref.d.table!=frame.d.table -> "TABLE_FIT"
                    ((ref.d.ui.spin ?: V.ZERO)-(frame.d.ui.spin ?: V.ZERO)).length()>.05 -> "SPIN"
                    else -> "POCKET_FIT"
                }
            }
            val editor=drill==null && (ref.editor || control==Control.EDITOR) && last.editor && signal==PoolTurnGuard.Signal.UNKNOWN &&
                now-last.at in 0..800 && now<=until
            if (editor && frame!=null && fresh && now-frame.at<=200 && pending==null &&
                (selecting || manualTurning && control==Control.EDITOR) && ref.editorRefit(frame,hole)) {
                // A new fit is evidence only after two clear frames. Re-arm
                // the original pair by measured position, never by list order.
                val prior=recheck
                readableTurnFrame=false
                waitLabel="ตรวจตำแหน่งลูกและหลุม"
                recheck=frame
                aim.resetLock()
                if (prior==null || frame.at-prior.at !in 1..350 || !prior.sameBoard(frame)) return null
                val index=ball?.let { matchingDisk(frame.d,it,ref.d,recheckOnly=true) }
                if (ball!=null && index==null) return null
                val slot=hole?.let { p -> frame.d.pockets.indices.singleOrNull { (frame.d.pockets[it]-p).length()<.012 } }
                if (!selecting && (index==null || slot==null)) return null
                base=frame
                live=frame
                ball=index?.let { frame.d.balls[it] }
                preparation=null
                recheck=null
                readableTurnFrame=true
                checkReason="REFIT"
                if (!selecting) {
                    work=DirectShot(frame.d,requireNotNull(index),requireNotNull(slot),power,autoPower=autoPower,
                        allowIndirect=true,excludedShots=failedHeadings.toList(),rejectedAngles=exhaustedAngles.toList())
                    state=State.CALCULATING
                    after=now
                }
                return null
            }
            val rotating=manualTurning && control==Control.EDITOR
            val briefGap=rotating && (frame==null || frame.at<=last.at && ref.canWaitForAim(frame))
            val unclear=(rotating || selecting || state==State.CALCULATING) && frame!=null && fresh && ref.canWaitForAim(frame)
            if (editor && (briefGap || unclear)) {
                // Keep the original deadline. Repeated bad frames must not
                // renew ownership of the pointer or seed a new motor gain.
                readableTurnFrame=false
                waitLabel=problem ?: "รอภาพโต๊ะใหม่"
                recheck=null
                aim.resetLock()
            } else if (state==State.READY) reset() else fail(problem ?: "รอภาพโต๊ะใหม่")
            return null
        }
        if (drill==null && !readableTurnFrame) {
            if (signal!=PoolTurnGuard.Signal.UNKNOWN || !frame.editor || now-last.at !in 0..800 ||
                !ref.canWaitForAim(frame)) {
                fail("หยุดหัน • ตรวจโต๊ะใหม่")
                return null
            }
            val prior=recheck
            recheck=frame.takeIf { it.stable && now-it.at<=200 }
            if (prior==null || recheck==null || frame.at-prior.at !in 1..350 || !prior.sameBoard(frame)) return null
            recheck=null
        }
        live=frame
        readableTurnFrame=true
        checkReason=null
        cameraGap=null
        cameraAge=null
        if (masked) {
            // Supply fresh optical feedback to the existing pointer only.
            // The original hole and board must match again after UP.
            checkReason="SHAFT_MASK"
            aim.resetLock()
            return null
        }
        val d=frame.d
        val actual=requireNotNull(frame.heading)
        // A nominal error is not a failed shot. On a settled editor
        // frame with the nominated painted contact, try the real heading
        // first. It must pass the full optical lock and fixed-step solve.
        // A miss resumes correction towards the original goal.
        if (drill==null && state==State.AIMING && control==Control.EDITOR &&
            signal==PoolTurnGuard.Signal.UNKNOWN && frame.editor && frame.stable && now-frame.at<=200 &&
            pending==null && work==null && !checkedNear && frame.at>after && chosenRoute?.kick==null &&
            d.ui.aimAngle!=null && d.ui.prohibited==null && d.ui.guide!=null &&
            ball?.let { matchingDisk(d,it) }==d.ui.guide.target &&
            abs(PoolAutoAim.error(goal,actual)) in PoolAutoAim.TOLERANCE..HeldAimFeedback.KICK_RECHECK) {
            nearCheck=actual
            checkedNear=true
            aim.resetLock()
        }
        val heading=nearCheck ?: goal
        val aligned=abs(PoolAutoAim.error(heading,actual))<=PoolAutoAim.TOLERANCE
        // Only an identified editor can authorise untimed manual aiming.
        // Never switch to a different source of permission mid-nomination.
        val current=when {
            signal==PoolTurnGuard.Signal.LEFT -> Control.LEFT_CLOCK
            signal==PoolTurnGuard.Signal.UNKNOWN && frame.editor && last.editor -> Control.EDITOR
            else -> null
        }
        if (drill!=null && signal!=PoolTurnGuard.Signal.UNKNOWN) {
            fail("ใช้เฉพาะโต๊ะฝึก")
            return null
        }
        if (signal==PoolTurnGuard.Signal.RIGHT || control!=null && current!=control) {
            if (state==State.READY) reset() else fail("รอเทิร์นเรา")
            return null
        }
        if (state==State.READY) {
            if (d.ui.aimAngle==null || !aligned || d.ui.prohibited!=null || chosenRoute?.kick==null && d.ui.contact==null) reset()
            return null
        }
        if (selecting || frame.at<=after) return null
        if (current==null) {
            if (!continuous && frame.at-after>1600) fail("รอแถบจัดลูกหรือกรอบเขียวซ้าย")
            return null
        }
        control=current
        // In the untimed editor, measure inactivity instead of the total
        // time since the tap. A finite solve may span many camera frames.
        // Once rotating, only measurable progress buys more time. The
        // pointer, freshness and opponent-turn limits are independent.
        if (drill==null && current==Control.EDITOR && pending==null && frame.stable &&
            now-frame.at<=200 && d.ui.manualAimRest() && d.ui.prohibited==null) {
            val remaining=abs(PoolAutoAim.error(goal,actual))
            val progress=state==State.AIMING && remaining+PoolAutoAim.FINE_STEP<bestTurnError
            if (progress) bestTurnError=remaining
            if (progress || state==State.CALCULATING && work!=null) {
                until=now+18_000
                attemptDeadline=until
            }
        }
        val target=ball?.let { matchingDisk(d,it,turningFrom=ref.d.takeIf{ballDrill},recheckOnly=ballDrill) }
        if(target==null && continuous && ballDrill && !selecting) {
            readableTurnFrame=false
            waitLabel="รอเห็นลูกเป้าชัด"
            aim.resetLock()
            return null
        }
        val pocket=hole?.let { p -> d.pockets.indices.singleOrNull { (d.pockets[it]-p).length()<.012 } }
        if (target!=null && state==State.CALCULATING && work?.pocket==DirectShot.BEST_POCKET) return null
        if (target==null || pocket==null && drill?.lesson!=AimLesson.BALL ||
            d.ui.prohibited!=null && aligned && work?.verify!=false && queue==null) {
            if (continuous && target!=null && frame.stable && pending==null) retry(frame,now,"แนวถูกบัง • ลองใหม่") else if (!continuous || target==null) fail("ตรวจเป้าและหลุมใหม่")
            return null
        }
        if (nearCheck!=null && pending==null && (!aligned ||
                abs(PoolAutoAim.error(goal,actual))>HeldAimFeedback.KICK_RECHECK)) {
            resumeCorrection(now)
            return null
        }
        if (work?.verify==true && (!aligned || if(chosenRoute?.kick!=null)
                PoolFocus.direction(d)?.end!="LIMIT" else d.ui.contact==null || PoolFocus.direction(d)?.target!=target)) {
            if (drill==null && control==Control.EDITOR && !aligned && frame.stable && now-frame.at<=200 &&
                d.ui.prohibited==null && d.ui.aimAngle!=null && abs(PoolAutoAim.error(goal,actual))<=2.0) {
                work=null
                checkReason="ANGLE_DRIFT"
                aim.resetLock()
                state=State.AIMING
                after=now
                return null
            }
            if (continuous && frame.stable && pending==null) retry(frame,now,"ผลแนวไม่ตรง • ลองใหม่") else if (!continuous) fail("แนวเล็งเปลี่ยน • เลือกใหม่")
            return null
        }
        if (!frame.stable || now-frame.at>200) {
            aim.resetLock()
            return null
        }
        if (work!=null || pending!=null || frame.at-after<100 ||
            frame.at-after<600 && aim.unchanged(actual)) return null
        // A silent response is handled by the common motor's bounded
        // fresh-frame retry, not by instantly dropping the nominated target.
        val verified=deliveredAt?.let { frame.at-it in 80..1200 }==true
        // The initial rail observation can only turn away from the cushion.
        // It cannot lock, train sensitivity, feed a held pointer or be reused
        // to send a second stroke without a measured white line.
        val motorFrame=if (d.ui.aimAngle!=null) d else {
            if (drill!=null || control!=Control.EDITOR || aim.moves!=0 ||
                abs(PoolAutoAim.error(goal,actual))<=8.0) {
                fail("ขยับแนวคิวให้พ้นชิ่ง")
                return null
            }
            d.copy(ui=d.ui.copy(aimAngle=actual,aimOnly=true))
        }
        val step=aim.read(motorFrame,heading,target,kick=chosenRoute?.kick,shortCut=true,patch=patch.takeIf { frame.editor },practice=frame.editor || drill==null,
            delivered=verified,at=frame.at,resetAngle=drill?.resetting==true,recoverOversteer=continuous || drill==null,
            ballDrill=ballDrill,unrestrictedDrill=drill!=null,centreQueue=queue!=null,sharedAssist=drill==null,
            fineCorrection=fineCorrection && frame.editor && d.ui.guide?.target==target) { delta,learned,command,observed ->
            drill?.trace?.response(frame.at,delta,learned,command,observed)
            if (learned) drill?.feedback()
            deliveredAt=null
        }
        if (step!=AimStep.Wait) fineCorrection=false
        when (step) {
            AimStep.Abort -> when {
                nearCheck!=null -> resumeCorrection(now)
                drill==null && control==Control.EDITOR && aligned && d.ui.prohibited==null -> {
                    // An aligned angle can still have an ambiguous contact.
                    // Re-read once, then exclude this unconfirmable heading.
                    if (missedLock) replanPrediction(frame,now,actual,missedContact=true)
                    else {
                        missedLock=true
                        aim.resetLock()
                        state=State.VERIFYING
                    }
                }
                else -> retry(frame,now,"หันไม่ตรง • ลองใหม่")
            }
            AimStep.Wait -> if (aligned) state=State.VERIFYING
            AimStep.Locked -> when {
                drill?.resetting==true -> {
                    aim=drill.repeatFrom(frame,requireNotNull(ball),hole,now)
                    goal=drill.targetAngle
                    until=now+18_000
                    after=now
                    deliveredAt=null
                    state=State.AIMING
                }
                drill?.lesson==AimLesson.BALL -> ready(frame,now)
                // A force rejected by the exact preview must stay excluded
                // when verification tries neighbouring powers after a replan.
                else -> work=DirectShot(d,target,requireNotNull(pocket),power,verify=true,chosen=chosenRoute,
                    autoPower=drill==null && autoPower,excludedShots=failedHeadings.toList(),
                    rejectedAngles=exhaustedAngles.toList())
            }
            is AimStep.Turn -> {
                val meter=requireNotNull(d.ui.meter)
                val t=d.table
                val safe=(step.path.sweep?.points ?: listOf(step.path.from,step.path.to)).all { p ->
                    p.x>maxOf(t.l,meter.r)+3 && p.x<t.r-3 && p.y>t.t+3 && p.y<t.b-3
                }
                if (aim.moves>20 || !safe) retry(frame,now,"ปรับแนวใหม่")
                else {
                    lastPart=step.path.sweep
                    drill?.let { it.trace.rotate(frame.at,it.number,frame.screen,step.path,aim,actual,goal,it.resetting) }
                    return AssistTurn(frame.screen,frame.at,step.path).also { pending=it }
                }
            }
        }
        return null
    }
}
