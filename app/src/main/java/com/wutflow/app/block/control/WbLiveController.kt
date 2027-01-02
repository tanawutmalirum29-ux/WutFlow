package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
import com.wutflow.app.block.model.WbModelFormat
import com.wutflow.app.block.model.WbPlayExpectations
import com.wutflow.app.block.model.WbPlayGate
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal enum class WbLiveMode{OBSERVE,ASSIST,AUTO_PLAY}
internal enum class WbControlState{OBSERVING,WAIT_STABLE,ASSISTING,PLANNING,EXECUTING,VERIFYING,WAIT_REFILL,SAFE_PAUSE,STOPPED,GAME_OVER}
internal interface WbControlClock{fun elapsedMs():Long;fun epochMs():Long}
internal interface WbGesturePort {
    fun currentTarget():WbLiveTarget?
    /** Must claim the one-use lease immediately before the real dispatch.
     * No taps, restarts, ads, permission UI, purchase, retry loops.
     */
    fun dispatch(request:WbDragRequest,finished:(Boolean)->Unit):Boolean
}
internal data class WbControlStatus(val mode:WbLiveMode,val state:WbControlState,val message:String,
    val suggestion:WbControlAction?=null,val plan:List<WbControlAction> = emptyList(),val emptyFinish:Boolean=false,val hint:WbAssistHint?=null)

/**
 * One-use, short-lived request derived from an independently verified legal
 * placement in the current exact window. Port must enforce actual OS window
 * and path checks in addition to this lease; it is not a reusable command.
 */
internal class WbDragRequest private constructor(
    val target:WbLiveTarget,val frameStampMs:Long,val expiresMs:Long,
    val source:WbDragPoint,val destination:WbDragPoint,val durationMs:Long,
    val sourceBounds:WbRect,val destinationBounds:WbRect,val attemptId:Long,private val activeLease:()->Boolean,
    val waypoint:WbDragPoint?=null,val measuredLift:Boolean=false
){
    private val claimed=AtomicBoolean(false)
    val wasClaimed get()=claimed.get()
    private fun geometricValid(nowMs:Long,current:WbLiveTarget?)=
        nowMs>=frameStampMs && nowMs<=expiresMs && nowMs-frameStampMs<=1600 &&
            target==current && durationMs in 200..1200 &&
            inBounds(source,sourceBounds) && inBounds(destination,destinationBounds) &&
            (waypoint?.let{inBounds(it,destinationBounds)&&it!=source&&it!=destination} ?: (source!=destination))
    fun valid(nowMs:Long,current:WbLiveTarget?)=geometricValid(nowMs,current) && activeLease()
    fun claim(nowMs:Long,current:WbLiveTarget?):Boolean=
        valid(nowMs,current) && claimed.compareAndSet(false,true)
    private fun inBounds(point:WbDragPoint,r:WbRect):Boolean{
        val g=target.geometry
        val x=point.x.toDouble()/g.screenWidth;val y=point.y.toDouble()/g.screenHeight
        return r.valid && g.viewport.contains(r) && x>r.left && x<r.right && y>r.top && y<r.bottom
    }
    companion object{
        /** Map the same actual occupied cell in the tray and board. Device
         * lift offset is a signed field-test calibration, not an assumed
         * global pixel offset. If a safe endpoint is impossible, abstain.
         */
        fun forAction(frame:WbLiveFrame,action:WbControlAction,gate:WbPlayGate,nowMs:Long,
            activeLease:()->Boolean,attemptId:Long=0L):WbDragRequest?=forPosition(frame,action,gate.dragDurationMs,gate.liftXCells,gate.liftYCells,nowMs,activeLease,attemptId)
        internal fun forPosition(frame:WbLiveFrame,action:WbControlAction,durationMs:Long,liftX:Double,liftY:Double,nowMs:Long,
            activeLease:()->Boolean,attemptId:Long=0L):WbDragRequest?{
            val piece=frame.slots.getOrNull(action.slot) as? WbObservedSlot.Piece?:return null
            val board=frame.boardBounds?:return null
            val shape=WbControlShape.parse(piece.mask)?:return null
            val cell=shape.cells.first()
            val (sx,sy)=unrotate((cell.first+.5)/shape.width,(cell.second+.5)/shape.height,frame.rotationToUpright)
            val (dx,dy)=unrotate((action.x+cell.first+.5+liftX)/8.0,
                (action.y+cell.second+.5+liftY)/8.0,frame.rotationToUpright)
            val g=frame.target.geometry
            fun point(r:WbRect,x:Double,y:Double)=WbDragPoint(
                ((r.left+x*r.width)*g.screenWidth).roundToInt(),
                ((r.top+y*r.height)*g.screenHeight).roundToInt())
            return WbDragRequest(frame.target,frame.capturedAtMs,minOf(frame.capturedAtMs+1600,nowMs+250),
                point(piece.bounds,sx,sy),point(board,dx,dy),durationMs,piece.bounds,board,attemptId,activeLease)
                .takeIf{it.geometricValid(nowMs,frame.target)}
        }
        /** Research-only calibration fitted to the owner's observed lifted
         * piece in Block Blast 1.4.5. The base lift is in board-cell units,
         * not absolute pixels; tray anchor displacement is remeasured for
         * every shape. Other shapes/device layouts remain hypotheses.
         * Signed field-test credentials retain their existing strict route. */
        internal fun forResearch(frame:WbLiveFrame,action:WbControlAction,trimY:Double,nowMs:Long,
            activeLease:()->Boolean,attemptId:Long=0L):WbDragRequest? {
            if(frame.target.geometry.packageId!="com.block.juggle")
                return forPosition(frame,action,450,0.0,trimY,nowMs,activeLease,attemptId)
            val g=frame.target.geometry
            val board=frame.boardBounds?:return null
            val tray=frame.trayBounds?:return null
            val piece=frame.slots.getOrNull(action.slot) as? WbObservedSlot.Piece?:return null
            val shape=WbControlShape.parse(piece.mask)?:return null
            if(frame.rotationToUpright!=0||!trimY.isFinite()||trimY !in -2.0..2.0||
                board.bottom>=tray.top||!g.viewport.contains(board)||!g.viewport.contains(tray)||
                !tray.contains(piece.bounds))return null
            val px=board.width/8;val py=board.height/8
            // Never extend into the top HUD or below the recognized
            // play/tray surface. Lower-row releases usually fall in the
            // tray itself; if a changed layout cannot support that, abstain.
            val corridor=WbRect(maxOf(g.viewport.left,minOf(board.left,tray.left)),
                board.top,minOf(g.viewport.right,maxOf(board.right,tray.right)),
                minOf(g.viewport.bottom-py*.5,tray.bottom))
            if(!corridor.valid||!g.viewport.contains(corridor))return null
            val cell=shape.cells.first()
            val cx=(piece.bounds.left+piece.bounds.right)/2
            val cy=(piece.bounds.top+piece.bounds.bottom)/2
            val sx=piece.bounds.left+(cell.first+.5)*piece.bounds.width/shape.width
            val sy=piece.bounds.top+(cell.second+.5)*piece.bounds.height/shape.height
            // Measured source-to-held-center relationship from one real
            // mirrored-L drag: replayed vision bbox pickup (+16.33,-31.11)
            // px relative to its center at 576x1024; held center
            // (-16.5,-218) px relative to finger, board pitch ~64px.
            // Fit the constant against the vision bbox, including shadows,
            // rather than mixing it with the manual visible-face bounds.
            val dx=board.left+(action.x+shape.width/2.0)*px+(sx-cx)+.003*px
            val dy=board.top+(action.y+shape.height/2.0)*py+(sy-cy)+(3.892+trimY)*py
            fun point(x:Double,y:Double)=WbDragPoint((x*g.screenWidth).roundToInt(),(y*g.screenHeight).roundToInt())
            val source=point(sx,sy);val destination=point(dx,dy)
            // A calibrated lower-row release can land back in the tray.
            // Real 2027-01-02 reports show the upper placement succeeded,
            // but a same-tray drag from (385,1037) to (621,1077) completed
            // twice without changing either board or tray. First lift the
            // selected piece into the board corridor, keeping the same
            // calibrated release. A direct upward board drag is unchanged.
            // This is one continuous stroke, not a retry or second touch.
            val distance=kotlin.math.hypot((dx-sx)/px,(dy-sy)/py)
            val needsLift=distance<.75 || dy>=tray.top || sy-dy<py
            val waypoint=if(needsLift)point(sx,minOf(sy-py,board.bottom-py*.5)) else null
            return WbDragRequest(frame.target,frame.capturedAtMs,minOf(frame.capturedAtMs+1600,nowMs+250),
                source,destination,650,piece.bounds,corridor,attemptId,activeLease,waypoint,true)
                .takeIf{it.geometricValid(nowMs,frame.target)}
        }
        /** Invert clockwise UI-uprighting transform. */
        private fun unrotate(x:Double,y:Double,k:Int):Pair<Double,Double> = when(k){
            0->x to y;1->y to (1-x);2->(1-x) to (1-y);3->(1-y) to x
            else->Double.NaN to Double.NaN
        }
    }
}

/**
 * Serial state machine; caller owns one active controller per authorized
 * capture session. Auto requires verified signed device gate, fresh explicit
 * local session start, exact current target and confirmed shapes. It never
 * reuses a screenshot or retries a gesture. At most one in-flight action;
 * only an observed board + tray match advances to the next action.
 */
internal class WbLiveController(
    private val clock:WbControlClock,
    private val port:WbGesturePort,
    private val planner:WbControlPlanner,
    private val confirmedShape:(String)->Boolean,
    private val observe:WbObserveTransitions?=null,
    private val batches:WbObservedBatches?=null,
    private val onStatus:(WbControlStatus)->Unit={},private val onDiagnostic:(org.json.JSONObject)->Unit={}
){
    private data class Permit(val gate:WbPlayGate,val scope:WbPlayExpectations,val target:WbLiveTarget)
    private data class Pending(val token:Long,val before:WbLiveFrame,val action:WbControlAction,
        val sentAtMs:Long,var completedAtMs:Long?=null,var verificationProof:WbLiveFrame?=null)
    private var token=0L
    // Do not let later passive observation hide why explicit Auto stopped.
    // Only a new local mode selection clears this status.
    private var autoStopSticky=false
    private var permit:Permit?=null
    private data class ResearchPermit(val target:WbLiveTarget,val expiresMs:Long,val liftY:Double,
        var lastUsableMs:Long,var lastProgressMs:Long,var scene:String?=null,var verifiedMoves:Int=0)
    private var research:ResearchPermit?=null
    val researchActive get()=research!=null
    val activeResearchAction get()=pending?.action
    @Synchronized fun beginResearch(liftY:Double,expectedTarget:WbLiveTarget?=null):Boolean{
        clearAuthority();stopped=false;autoStopSticky=false
        val t=port.currentTarget()
        if(t==null||(expectedTarget!=null&&t!=expectedTarget)||!liftY.isFinite()||liftY !in -2.0..2.0){
            autoStopSticky=true
            diag("start_rejected","target_or_lift")
            report(WbLiveMode.OBSERVE,WbControlState.SAFE_PAUSE,"ยังไม่พร้อมทดลองลาก • กดเริ่ม Auto ใหม่");return false
        }
        val now=clock.elapsedMs()
        research=ResearchPermit(t,now+12*60*60*1000L,liftY,now,now)
        report(WbLiveMode.AUTO_PLAY,WbControlState.WAIT_STABLE,"ทดลองเล่นเพื่อเก็บคะแนน • ตรวจการลากครั้งแรก")
        diag("start_bound","research_permit");return true
    }
    @Synchronized fun rejectResearchStart(reason:String){
        diag("safe_pause","start_invalidated")
        clearAuthority();stopped=false;autoStopSticky=true
        report(WbLiveMode.OBSERVE,WbControlState.SAFE_PAUSE,reason)
    }
    private var pending:Pending?=null
    private var stableProof:WbLiveFrame?=null
    private val assistPlanMemory=WbAssistPlanMemory()
    private var lastStamp=0L
    private var refillBoard:Long?=null
    private var stopped=false
    var status=WbControlStatus(WbLiveMode.OBSERVE,WbControlState.OBSERVING,"อ่านเกมเท่านั้น")
        private set

    private fun diag(type:String,reason:String,frame:WbLiveFrame?=null,action:WbControlAction?=null,
        attempt:Long?=null,request:WbDragRequest?=null,accepted:Boolean?=null,claimed:Boolean?=null,hudMatches:Boolean?=null){
        onDiagnostic(wbAutoEvent(type,reason,clock.elapsedMs(),status.mode.name,status.state.name,frame,action,attempt,request,accepted,claimed,hudMatches))
    }
    private fun report(mode:WbLiveMode,state:WbControlState,message:String,action:WbControlAction?=null,
        plan:List<WbControlAction> = emptyList(),emptyFinish:Boolean=false,hint:WbAssistHint?=null){
        val before=status
        status=WbControlStatus(mode,state,message,action,plan,emptyFinish,hint);onStatus(status)
        if((before.mode==WbLiveMode.AUTO_PLAY||mode==WbLiveMode.AUTO_PLAY||state==WbControlState.SAFE_PAUSE)&&
            (before.mode!=mode||before.state!=state))diag("controller_state","state_transition",action=action)
    }
    /** Motion hides advisory state immediately; it must not invalidate the
     * before/after evidence recorder or arm any gesture. */
    @Synchronized fun clearAssistAdvice(reason:String,keepPlan:Boolean=false){
        if(status.mode!=WbLiveMode.ASSIST)return
        if(!keepPlan)assistPlanMemory.reset()
        stableProof=null;planner.cancel()
        report(WbLiveMode.ASSIST,WbControlState.WAIT_STABLE,reason)
    }
    private fun clearAuthority(){token++;assistPlanMemory.reset();planner.cancel();permit=null;research=null;pending=null;stableProof=null;refillBoard=null}
    /** Only an actual local user action may call this begin method. Model
     * downloads and sync callbacks have no route to it.
     */
    @Synchronized fun beginAuto(gate:WbPlayGate?,scope:WbPlayExpectations?):Boolean{
        clearAuthority();stopped=false;autoStopSticky=false
        val current=port.currentTarget()
        if(gate==null || scope==null || current==null || !gate.valid(scope,clock.epochMs()) ||
            scope.gamePackage!=current.geometry.packageId || scope.geometrySha256!=current.geometrySha256){
            autoStopSticky=true
            report(WbLiveMode.OBSERVE,WbControlState.SAFE_PAUSE,"ยังไม่ผ่านการตรวจอุปกรณ์และกติกา • อ่านเกมเท่านั้น")
            return false
        }
        permit=Permit(gate,scope,current)
        report(WbLiveMode.AUTO_PLAY,WbControlState.WAIT_STABLE,"รอภาพที่ยืนยันได้");return true
    }
    @Synchronized fun beginObserve(assist:Boolean=false){
        clearAuthority();stopped=false;autoStopSticky=false
        report(if(assist)WbLiveMode.ASSIST else WbLiveMode.OBSERVE,
            if(assist)WbControlState.WAIT_STABLE else WbControlState.OBSERVING,"อ่านเกมเท่านั้น")
    }
    @Synchronized fun stop(){
        clearAuthority();stopped=true;autoStopSticky=false;observe?.invalidate();batches?.invalidate()
        report(WbLiveMode.OBSERVE,WbControlState.STOPPED,"หยุด WB")
    }
    @Synchronized fun invalidate(reason:String){
        observe?.invalidate();batches?.invalidate();assistPlanMemory.reset();stableProof=null;planner.cancel()
        if(status.mode==WbLiveMode.AUTO_PLAY)pause(reason)
        else if(!stopped&&!autoStopSticky)report(status.mode,WbControlState.WAIT_STABLE,reason)
    }
    /** Transient missing or moving pixels on the same strict target revoke
     * frame proof, without dispatching another drag or granting a new permit.
     * A foreign window/geometry change still uses invalidate immediately. */
    @Synchronized fun researchUnsettled(){
        if(research==null)return
        diag("precondition_rejected","frame_unsettled")
        stableProof=null
        pending?.verificationProof=null
        if(pending==null)planner.cancel()
        if(pending==null)report(WbLiveMode.AUTO_PLAY,WbControlState.WAIT_STABLE,"Auto • รอภาพกระดานและถาดนิ่ง")
    }
    @Synchronized fun tick(){
        if(stopped)return
        val now=clock.elapsedMs()
        if(status.mode==WbLiveMode.AUTO_PLAY && !authorityValid())pause("เจ้าของหน้าต่างหรือสิทธิ์เล่นเปลี่ยน","authority_lost")
        else if(pending?.let{now-it.sentAtMs>(if(research!=null)12_000L else 4500L)}==true){
            pending?.let{diag("gesture_timeout","verify_deadline",it.before,it.action,it.token)}
            pause("ยังยืนยันผลการวางไม่ได้ • หยุดอัตโนมัติ","verify_deadline")
        }
        else if(research?.let{now-it.lastUsableMs>15_000L || now-it.lastProgressMs>60_000L}==true)
            pause("Auto • ไม่พบผลที่ยืนยันได้ในเวลาที่กำหนด • กดเริ่มใหม่เมื่อพร้อม","no_progress")
    }
    private fun pause(reason:String,code:String="safe_stop"){
        if(status.mode==WbLiveMode.AUTO_PLAY)diag("safe_pause",code,pending?.before,pending?.action,pending?.token)
        val keepAssist=status.mode==WbLiveMode.ASSIST
        if(status.mode==WbLiveMode.AUTO_PLAY)autoStopSticky=true
        clearAuthority()
        report(if(keepAssist)WbLiveMode.ASSIST else WbLiveMode.OBSERVE,WbControlState.SAFE_PAUSE,reason)
    }
    private fun authorityValid():Boolean{
        val r=research
        if(r!=null)return !stopped&&status.mode==WbLiveMode.AUTO_PLAY&&clock.elapsedMs()<r.expiresMs&&port.currentTarget()==r.target
        val p=permit?:return false
        return !stopped && status.mode==WbLiveMode.AUTO_PLAY &&
            p.gate.valid(p.scope,clock.epochMs()) && port.currentTarget()==p.target
    }

    @Synchronized fun onFrame(f:WbLiveFrame){
        if(stopped||autoStopSticky)return
        val now=clock.elapsedMs();tick()
        if(stopped||autoStopSticky)return
        // No automatic restart and no interaction with unknown or payment UI.
        if(f.target!=port.currentTarget() || f.origin!=WbFrameOrigin.REAL_SCREEN){
            if(status.mode==WbLiveMode.AUTO_PLAY)diag("precondition_rejected","target_or_origin",f)
            invalidate("หน้าต่างเกมไม่ตรงหรือภาพไม่ใช่เกมจริง");return
        }
        if(f.surface==WbSurface.GAME_OVER && f.stable && f.capturedAtMs>lastStamp && now>=f.capturedAtMs && now-f.capturedAtMs<=1600){
            val keepAssist=status.mode==WbLiveMode.ASSIST
            clearAuthority();stopped=!keepAssist;observe?.invalidate();batches?.invalidate()
            report(if(keepAssist)WbLiveMode.ASSIST else WbLiveMode.OBSERVE,WbControlState.GAME_OVER,
                if(keepAssist)"เกมจบ • รอคุณเริ่มเกมใหม่" else "เกมจบ • ไม่เริ่มใหม่เอง");return
        }
        if(f.surface!=WbSurface.PLAYABLE){
            if(status.mode==WbLiveMode.AUTO_PLAY)diag("precondition_rejected","not_playable",f)
            invalidate("ไม่อยู่บนกระดานที่ยืนยันได้");return
        }
        if(!f.usable(now) || f.capturedAtMs<=lastStamp){
            if(status.mode==WbLiveMode.AUTO_PLAY)diag("precondition_rejected","stale_or_unusable_frame",f)
            stableProof=null
            if(research!=null)pending?.verificationProof=null
            if(pending==null)planner.cancel()
            if(status.mode==WbLiveMode.ASSIST)report(WbLiveMode.ASSIST,WbControlState.WAIT_STABLE,"กำลังอ่านกระดานใหม่")
            // Normal animation can be unstable; a pending gesture still
            // times out rather than dispatching anything else.
            return
        }
        lastStamp=f.capturedAtMs
        val masks=f.masks()
        if(masks==null || masks.filterNotNull().any{!confirmedShape(it)}){
            stableProof=null;planner.cancel();observe?.gap()
            if(status.mode==WbLiveMode.AUTO_PLAY && pending==null)
                pause("บล็อกยังไม่ยืนยันครบ • หยุดอัตโนมัติ","unknown_mask")
            else if(status.mode==WbLiveMode.ASSIST)report(WbLiveMode.ASSIST,WbControlState.WAIT_STABLE,"บล็อกหรือช่องยังไม่ชัด • รอภาพใหม่")
            return
        }
        observe?.observe(f,now);batches?.observe(f,now)
        if(status.mode==WbLiveMode.OBSERVE)return
        if((status.mode==WbLiveMode.ASSIST||research!=null)&&WbControlRule.alreadyFullLine(f.board!!)){
            stableProof=null;planner.cancel();report(status.mode,WbControlState.WAIT_STABLE,"รอการแตกเส้นและคะแนนนิ่ง");return
        }
        research?.lastUsableMs=now
        val waiting=pending
        if(waiting!=null){verify(f,waiting);return}
        if(refillBoard!=null){
            if(f.board!=refillBoard){pause("กระดานเปลี่ยนโดยไม่ได้ยืนยัน • หยุดอัตโนมัติ");return}
            if(masks.any{it==null})return
            refillBoard=null;stableProof=null
        }
        val old=stableProof
        stableProof=f
        if(old==null || old.target!=f.target || old.profileId!=f.profileId || old.board!=f.board ||
            old.masks()!=masks || old.rotationToUpright!=f.rotationToUpright){
            planner.cancel()
            if(status.mode==WbLiveMode.AUTO_PLAY)diag("precondition_rejected","await_matching_frame",f)
            if(status.mode==WbLiveMode.ASSIST)report(WbLiveMode.ASSIST,WbControlState.WAIT_STABLE,"กระดานเปลี่ยน • คิดใหม่")
            return
        }
        // A larger interval does not make the *current* fresh frame stale
        // but still require a second fresh consistent frame before input.
        if(f.capturedAtMs-old.capturedAtMs !in 100L..3500L){
            if(status.mode==WbLiveMode.AUTO_PLAY)diag("precondition_rejected","frame_interval",f)
            return
        }
        val pieces=masks.mapIndexedNotNull{i,m->m?.let{i to it}}.toMap()
        if(pieces.isEmpty()){
            planner.cancel();report(status.mode,WbControlState.WAIT_REFILL,"รอบล็อกชุดถัดไป");return
        }
        val mode=status.mode
        val r=research
        if(r!=null){
            val scene=f.researchSceneSha256
            if(scene==null||!WbModelFormat.hashPattern.matches(scene)||scene!=old.researchSceneSha256||
                !f.researchHudMatches(old)){
                diag("precondition_rejected",if(scene==null||scene!=old.researchSceneSha256)"scene_unstable" else "hud_unstable",f,hudMatches=f.researchHudMatches(old))
                planner.cancel();report(mode,WbControlState.WAIT_STABLE,"รอฉากและคะแนนนิ่งก่อนลาก");return
            }
            if(r.scene==null)r.scene=scene
            if(r.scene!=scene){pause("ฉากเกมเปลี่ยน • หยุดทดลองเพื่อความปลอดภัย","scene_changed");return}
        }
        if(r==null&&mode==WbLiveMode.AUTO_PLAY && (!authorityValid() || permit?.scope?.modelCompatibility?.profileId!=f.profileId ||
                f.sceneGuardSha256!=permit?.gate?.sceneGuardSha256)){
            pause("สิทธิ์อุปกรณ์หรือโปรไฟล์ไม่ตรง");return
        }
        val board=f.board!!
        val retained=if(mode==WbLiveMode.ASSIST)assistPlanMemory.resolve(f)else null
        val decision=retained?.decision ?: runCatching{planner.plan(WbPlanInput(board,pieces,clock.elapsedMs()+350,f.profileId,f.target))}
            .getOrDefault(WbPlanDecision.Unavailable)
        val sequence=when(decision){
            is WbPlanDecision.Thinking->{
                if(mode==WbLiveMode.AUTO_PLAY)diag("planning","solver_wait",f)
                report(mode,WbControlState.PLANNING,decision.message);return
            }
            WbPlanDecision.NoCompleteBatch->{
                // This is an exhausted search under the *read* board/masks,
                // not evidence of real game-over. Keep observing fresh state;
                // never play a partial move or restart to force progress.
                if(r!=null)pause("Auto • ตรวจครบแล้วยังไม่มีแผนวางครบชุด • ไม่ลากหรือเริ่มเกมใหม่","no_complete_plan")
                else report(mode,WbControlState.WAIT_STABLE,"ตรวจครบแล้วแต่ยังไม่พบวิธีวางครบชุด • รออ่านกระดานใหม่")
                return
            }
            WbPlanDecision.Unavailable->{
                if(mode==WbLiveMode.ASSIST)report(mode,WbControlState.WAIT_STABLE,"ยังอ่านบล็อกไม่ครบ • รอตรวจภาพ")
                else pause("แผนหรือคลังที่ยืนยันยังไม่พร้อม","planner_unavailable")
                return
            }
            is WbPlanDecision.Ready->decision.sequence
        }
        // Independently replay EVERY remaining piece before considering the
        // first action. A partial or inconsistent search result can never
        // become an Assist suggestion or an automatic drag.
        if(sequence.size!=pieces.size || sequence.isEmpty() || sequence.map{it.slot}.toSet()!=pieces.keys){
            pause("แผนยังวางไม่ครบทุกชิ้น • ไม่กด","partial_plan");return
        }
        var simulated=board
        for(step in sequence){
            val shape=pieces[step.slot]?.let{WbControlShape.parse(it)}
            val check=shape?.let{WbControlRule.apply(simulated,it,step.x,step.y)}
            if(check==null || check.board!=step.expectedBoard){pause("ผลจำลองทั้งชุดไม่สอดคล้อง • หยุด","plan_replay_failed");return}
            simulated=check.board
        }
        val action=sequence.first()
        if(!f.usable(clock.elapsedMs()) || f.target!=port.currentTarget()){
            if(mode==WbLiveMode.AUTO_PLAY)diag("precondition_rejected","frame_aged_during_plan",f,action)
            stableProof=null
            planner.cancel()
            report(mode,WbControlState.WAIT_STABLE,"ภาพเก่าระหว่างคำนวณ • รอภาพใหม่")
            return
        }
        if(mode==WbLiveMode.ASSIST){
            val empty=simulated==0L
            val message=if(empty)"พบแผนวางครบและล้างกระดาน" else if((decision as? WbPlanDecision.Ready)?.comboPlanned==true)
                "วางครบชุด • คิดคอมโบและพื้นที่" else if((decision as? WbPlanDecision.Ready)?.emptySearchExhausted==true)
                "วางครบชุด • ไม่พบแผนล้างหมดในกระดานนี้" else "วางครบชุด • ยังค้นไม่ครบทุกทางล้างหมด"
            val order=retained?.firstOrder?:1
            val hint=WbAssistHint.fromPlan(f,sequence,order)?:run{assistPlanMemory.reset();report(mode,WbControlState.WAIT_STABLE,"ยืนยันตำแหน่งเงาไม่ได้");return}
            assistPlanMemory.remember(f,decision as WbPlanDecision.Ready,order)
            val instruction="วางชิ้นเลข "+hint.placements.single().order+
                if(hint.remainingSteps>1)" • วางแล้วจะแสดงชิ้นถัดไป" else ""
            val memoryNote=if(decision.reusedMemory)" • จำแผนเดิม" else ""
            report(mode,WbControlState.ASSISTING,"$instruction • $message$memoryNote",action,sequence,empty,hint);return
        }
        if(!authorityValid()){pause("สิทธิ์หรือเกมเปลี่ยน","authority_lost");return}
        val p=permit
        val seq=++token;val issued=clock.elapsedMs()
        val lease={pending?.token==seq && authorityValid()}
        val request=if(r!=null)WbDragRequest.forResearch(f,action,r.liftY,issued,lease,seq)
            else p?.let{WbDragRequest.forAction(f,action,it.gate,issued,lease,seq)}
        diag("gesture_attempt",when{request?.waypoint!=null->"measured_lift_waypoint";request?.measuredLift==true->"measured_lift";else->"complete_plan_verified"},f,action,seq,request)
        // Lease becomes active only after pending is installed. Constructing
        // the coordinates cannot itself authorize dispatch.
        val validated=request ?: run {
            // Some signed device offsets cannot reach a safe board endpoint.
            pause("ตำแหน่งลากไม่อยู่ในพื้นที่เกมที่ตรวจสอบ","unsafe_coordinates");return
        }
        val next=Pending(seq,f,action,issued)
        pending=next;stableProof=null;planner.cancel()
        report(mode,WbControlState.EXECUTING,"กำลังวางบล็อก",action,sequence)
        val accepted=runCatching{port.dispatch(validated){done->gestureResult(seq,done)}}.getOrDefault(false)
        diag("gesture_dispatch_result",if(accepted&&validated.wasClaimed)"accepted" else "rejected",f,action,seq,validated,accepted,validated.wasClaimed)
        if(!accepted || !validated.wasClaimed){if(pending?.token==seq)pause("การลากถูกปฏิเสธ • ไม่ลองซ้ำ","dispatch_rejected")}
    }
    @Synchronized private fun gestureResult(seq:Long,ok:Boolean){
        val p=pending
        if(p==null||p.token!=seq||p.completedAtMs!=null){diag("gesture_callback","late_or_duplicate",attempt=seq,accepted=ok);return}
        diag("gesture_callback",if(ok)"completed" else "cancelled",p.before,p.action,seq,accepted=ok)
        if(!ok || !authorityValid()){pause("การลากถูกยกเลิกหรือเจ้าของหน้าต่างเปลี่ยน","callback_cancelled_or_lost");return}
        p.completedAtMs=clock.elapsedMs()
        report(WbLiveMode.AUTO_PLAY,WbControlState.VERIFYING,"รอตรวจผลบนกระดานจริง")
    }
    private fun verify(frame:WbLiveFrame,p:Pending){
        val completed=p.completedAtMs?:return
        if(frame.capturedAtMs<=completed+120 || frame.target!=p.before.target)return
        val r=research
        if(r==null&&frame.sceneGuardSha256!=permit?.gate?.sceneGuardSha256){pause("หน้าจอไม่ตรงกับหลักฐานที่อนุมัติ");return}
        if(r!=null&&frame.researchSceneSha256!=r.scene&&p.action.expectedBoard!=0L){
            diag("gesture_verify","scene_changed_after",frame,p.action,p.token)
            pause("ฉากเปลี่ยนหลังวาง • เก็บหลักฐานและหยุดทดลอง","scene_changed_after");return
        }
        val old=p.before.masks()!!;val after=frame.masks()?:return
        if(frame.board==p.before.board && after==old){diag("verify_pending","still_before",frame,p.action,p.token);return} // Never retry.
        val remaining=old.toMutableList().also{it[p.action.slot]=null}
        val last=remaining.all{it==null}
        val observedOk=frame.board==p.action.expectedBoard &&
            (after==remaining || last && after.all{it!=null})
        if(!observedOk){diag("gesture_verify","mismatch",frame,p.action,p.token);pause("ผลจริงไม่ตรงกับผลจำลอง • หยุดเพื่อเก็บหลักฐาน","verify_mismatch");return}
        if(r!=null){
            val first=p.verificationProof
            p.verificationProof=frame
            val scene=frame.researchSceneSha256
            if(scene==null||!WbModelFormat.hashPattern.matches(scene)||!frame.scoreContext||frame.scoreHash==null||
                first==null||first.board!=frame.board||first.masks()!=after||first.researchSceneSha256!=scene||
                !frame.researchHudMatches(first)||frame.capturedAtMs-first.capturedAtMs !in 100L..3500L)return
            // Theme can change only after a correctly predicted empty board,
            // confirmed twice with the next tray and stable score.
            if(frame.board==0L)r.scene=scene
            r.verifiedMoves++;r.lastProgressMs=clock.elapsedMs()
        }
        diag("gesture_verify","verified",frame,p.action,p.token)
        pending=null;stableProof=null
        if(last && after.all{it==null}){
            refillBoard=frame.board
            report(WbLiveMode.AUTO_PLAY,WbControlState.WAIT_REFILL,"ยืนยันการวางแล้ว • รอชุดใหม่")
        }else report(WbLiveMode.AUTO_PLAY,WbControlState.WAIT_STABLE,"ยืนยันผลวางแล้ว")
    }
}
