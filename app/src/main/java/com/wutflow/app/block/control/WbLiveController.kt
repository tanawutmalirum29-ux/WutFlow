package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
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
    val suggestion:WbControlAction?=null)

/**
 * One-use, short-lived request derived from an independently verified legal
 * placement in the current exact window. Port must enforce actual OS window
 * and path checks in addition to this lease; it is not a reusable command.
 */
internal class WbDragRequest private constructor(
    val target:WbLiveTarget,val frameStampMs:Long,val expiresMs:Long,
    val source:WbDragPoint,val destination:WbDragPoint,val durationMs:Long,
    val sourceBounds:WbRect,val destinationBounds:WbRect,private val activeLease:()->Boolean
){
    private val claimed=AtomicBoolean(false)
    val wasClaimed get()=claimed.get()
    private fun geometricValid(nowMs:Long,current:WbLiveTarget?)=
        nowMs>=frameStampMs && nowMs<=expiresMs && nowMs-frameStampMs<=1600 &&
            target==current && durationMs in 200..1200 &&
            inBounds(source,sourceBounds) && inBounds(destination,destinationBounds) && source!=destination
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
            activeLease:()->Boolean):WbDragRequest?{
            val piece=frame.slots.getOrNull(action.slot) as? WbObservedSlot.Piece?:return null
            val board=frame.boardBounds?:return null
            val shape=WbControlShape.parse(piece.mask)?:return null
            val cell=shape.cells.first()
            val (sx,sy)=unrotate((cell.first+.5)/shape.width,(cell.second+.5)/shape.height,frame.rotationToUpright)
            val (dx,dy)=unrotate((action.x+cell.first+.5+gate.liftXCells)/8.0,
                (action.y+cell.second+.5+gate.liftYCells)/8.0,frame.rotationToUpright)
            val g=frame.target.geometry
            fun point(r:WbRect,x:Double,y:Double)=WbDragPoint(
                ((r.left+x*r.width)*g.screenWidth).roundToInt(),
                ((r.top+y*r.height)*g.screenHeight).roundToInt())
            return WbDragRequest(frame.target,frame.capturedAtMs,minOf(frame.capturedAtMs+1600,nowMs+250),
                point(piece.bounds,sx,sy),point(board,dx,dy),gate.dragDurationMs,piece.bounds,board,activeLease)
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
    private val onStatus:(WbControlStatus)->Unit={}
){
    private data class Permit(val gate:WbPlayGate,val scope:WbPlayExpectations,val target:WbLiveTarget)
    private data class Pending(val token:Long,val before:WbLiveFrame,val action:WbControlAction,
        val sentAtMs:Long,var completedAtMs:Long?=null)
    private var token=0L
    private var permit:Permit?=null
    private var pending:Pending?=null
    private var stableProof:WbLiveFrame?=null
    private var lastStamp=0L
    private var refillBoard:Long?=null
    private var stopped=false
    var status=WbControlStatus(WbLiveMode.OBSERVE,WbControlState.OBSERVING,"อ่านเกมเท่านั้น")
        private set

    private fun report(mode:WbLiveMode,state:WbControlState,message:String,action:WbControlAction?=null){
        status=WbControlStatus(mode,state,message,action);onStatus(status)
    }
    private fun clearAuthority(){token++;permit=null;pending=null;stableProof=null;refillBoard=null}
    /** Only an actual local user action may call this begin method. Model
     * downloads and sync callbacks have no route to it.
     */
    @Synchronized fun beginAuto(gate:WbPlayGate?,scope:WbPlayExpectations?):Boolean{
        clearAuthority();stopped=false
        val current=port.currentTarget()
        if(gate==null || scope==null || current==null || !gate.valid(scope,clock.epochMs()) ||
            scope.gamePackage!=current.geometry.packageId || scope.geometrySha256!=current.geometrySha256){
            report(WbLiveMode.OBSERVE,WbControlState.SAFE_PAUSE,"ยังไม่ผ่านการตรวจอุปกรณ์และกติกา • อ่านเกมเท่านั้น")
            return false
        }
        permit=Permit(gate,scope,current)
        report(WbLiveMode.AUTO_PLAY,WbControlState.WAIT_STABLE,"รอภาพที่ยืนยันได้");return true
    }
    @Synchronized fun beginObserve(assist:Boolean=false){
        clearAuthority();stopped=false
        report(if(assist)WbLiveMode.ASSIST else WbLiveMode.OBSERVE,
            if(assist)WbControlState.WAIT_STABLE else WbControlState.OBSERVING,"อ่านเกมเท่านั้น")
    }
    @Synchronized fun stop(){
        clearAuthority();stopped=true;observe?.invalidate();batches?.invalidate()
        report(WbLiveMode.OBSERVE,WbControlState.STOPPED,"หยุด WB")
    }
    @Synchronized fun invalidate(reason:String){
        observe?.invalidate();batches?.invalidate();stableProof=null
        if(status.mode==WbLiveMode.AUTO_PLAY)pause(reason)
        else if(!stopped)report(status.mode,WbControlState.WAIT_STABLE,reason)
    }
    @Synchronized fun tick(){
        if(stopped)return
        if(status.mode==WbLiveMode.AUTO_PLAY && !authorityValid())pause("เจ้าของหน้าต่างหรือสิทธิ์เล่นเปลี่ยน")
        else if(pending?.let{clock.elapsedMs()-it.sentAtMs>4500}==true)
            pause("ยังยืนยันผลการวางไม่ได้ • หยุดอัตโนมัติ")
    }
    private fun pause(reason:String){
        clearAuthority()
        report(WbLiveMode.OBSERVE,WbControlState.SAFE_PAUSE,reason)
    }
    private fun authorityValid():Boolean{
        val p=permit?:return false
        return !stopped && status.mode==WbLiveMode.AUTO_PLAY &&
            p.gate.valid(p.scope,clock.epochMs()) && port.currentTarget()==p.target
    }

    @Synchronized fun onFrame(f:WbLiveFrame){
        if(stopped)return
        val now=clock.elapsedMs();tick()
        if(stopped)return
        // No automatic restart and no interaction with unknown or payment UI.
        if(f.target!=port.currentTarget() || f.origin!=WbFrameOrigin.REAL_SCREEN){
            invalidate("หน้าต่างเกมไม่ตรงหรือภาพไม่ใช่เกมจริง");return
        }
        if(f.surface==WbSurface.GAME_OVER && f.stable && f.capturedAtMs>lastStamp && now>=f.capturedAtMs && now-f.capturedAtMs<=1600){
            clearAuthority();stopped=true;observe?.invalidate();batches?.invalidate()
            report(WbLiveMode.OBSERVE,WbControlState.GAME_OVER,"เกมจบ • ไม่เริ่มใหม่เอง");return
        }
        if(f.surface!=WbSurface.PLAYABLE){
            invalidate("ไม่อยู่บนกระดานที่ยืนยันได้");return
        }
        if(!f.usable(now) || f.capturedAtMs<=lastStamp){
            stableProof=null
            // Normal animation can be unstable; a pending gesture still
            // times out rather than dispatching anything else.
            return
        }
        lastStamp=f.capturedAtMs
        val masks=f.masks()
        if(masks==null || masks.filterNotNull().any{!confirmedShape(it)}){
            stableProof=null;observe?.gap()
            if(status.mode==WbLiveMode.AUTO_PLAY && pending==null)
                pause("บล็อกยังไม่ยืนยันครบ • หยุดอัตโนมัติ")
            return
        }
        observe?.observe(f,now);batches?.observe(f,now)
        if(status.mode==WbLiveMode.OBSERVE)return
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
            old.masks()!=masks || old.rotationToUpright!=f.rotationToUpright || f.capturedAtMs-old.capturedAtMs !in 100L..3500L)
            return
        val pieces=masks.mapIndexedNotNull{i,m->m?.let{i to it}}.toMap()
        if(pieces.isEmpty()){
            report(status.mode,WbControlState.WAIT_REFILL,"รอบล็อกชุดถัดไป");return
        }
        val mode=status.mode
        if(mode==WbLiveMode.AUTO_PLAY && (!authorityValid() || permit?.scope?.modelCompatibility?.profileId!=f.profileId ||
                f.sceneGuardSha256!=permit?.gate?.sceneGuardSha256)){
            pause("สิทธิ์อุปกรณ์หรือโปรไฟล์ไม่ตรง");return
        }
        report(mode,WbControlState.PLANNING,"กำลังหาตำแหน่งวาง")
        val board=f.board!!
        val action=runCatching{planner.firstAction(WbPlanInput(board,pieces,clock.elapsedMs()+350))}.getOrNull()
        if(action==null){pause("ไม่พบแผนที่ยืนยันว่าถูกต้อง • ไม่ยอมแพ้หรือเริ่มใหม่เอง");return}
        val shape=pieces[action.slot]?.let{WbControlShape.parse(it)}
        val check=shape?.let{WbControlRule.apply(board,it,action.x,action.y)}
        if(check==null || check.board!=action.expectedBoard){pause("ผลจำลองไม่สอดคล้อง • หยุด");return}
        if(!f.usable(clock.elapsedMs()) || f.target!=port.currentTarget()){
            stableProof=null
            if(mode==WbLiveMode.AUTO_PLAY)pause("ภาพเก่าระหว่างคำนวณ")
            return
        }
        if(mode==WbLiveMode.ASSIST){
            report(mode,WbControlState.ASSISTING,"ตำแหน่งแนะนำ • คุณวางเอง",action);return
        }
        if(!authorityValid()){pause("สิทธิ์หรือเกมเปลี่ยน");return}
        val p=permit?:return
        val seq=++token;val issued=clock.elapsedMs()
        val request=WbDragRequest.forAction(f,action,p.gate,issued){
            pending?.token==seq && authorityValid()
        }
        // Lease becomes active only after pending is installed. Constructing
        // the coordinates cannot itself authorize dispatch.
        val validated=request ?: run {
            // Some signed device offsets cannot reach a safe board endpoint.
            pause("ตำแหน่งลากไม่อยู่ในพื้นที่เกมที่ตรวจสอบ");return
        }
        val next=Pending(seq,f,action,issued)
        pending=next;stableProof=null
        report(mode,WbControlState.EXECUTING,"กำลังวางบล็อก")
        val accepted=runCatching{port.dispatch(validated){done->gestureResult(seq,done)}}.getOrDefault(false)
        if(!accepted || !validated.wasClaimed){if(pending?.token==seq)pause("การลากถูกปฏิเสธ • ไม่ลองซ้ำ")}
    }
    @Synchronized private fun gestureResult(seq:Long,ok:Boolean){
        val p=pending?:return
        if(p.token!=seq)return // Late/duplicate callback after stop.
        if(p.completedAtMs!=null)return
        if(!ok || !authorityValid()){pause("การลากถูกยกเลิกหรือเจ้าของหน้าต่างเปลี่ยน");return}
        p.completedAtMs=clock.elapsedMs()
        report(WbLiveMode.AUTO_PLAY,WbControlState.VERIFYING,"รอตรวจผลบนกระดานจริง")
    }
    private fun verify(frame:WbLiveFrame,p:Pending){
        val completed=p.completedAtMs?:return
        if(frame.capturedAtMs<=completed+120 || frame.target!=p.before.target)return
        if(frame.sceneGuardSha256!=permit?.gate?.sceneGuardSha256){pause("หน้าจอไม่ตรงกับหลักฐานที่อนุมัติ");return}
        val old=p.before.masks()!!;val after=frame.masks()?:return
        if(frame.board==p.before.board && after==old)return // Still showing old state, wait; no duplicate drag.
        val remaining=old.toMutableList().also{it[p.action.slot]=null}
        val last=remaining.all{it==null}
        val observedOk=frame.board==p.action.expectedBoard &&
            (after==remaining || last && after.all{it!=null})
        if(!observedOk){pause("ผลจริงไม่ตรงกับผลจำลอง • หยุดเพื่อเก็บหลักฐาน");return}
        pending=null;stableProof=null
        if(last && after.all{it==null}){
            refillBoard=frame.board
            report(WbLiveMode.AUTO_PLAY,WbControlState.WAIT_REFILL,"ยืนยันการวางแล้ว • รอชุดใหม่")
        }else report(WbLiveMode.AUTO_PLAY,WbControlState.WAIT_STABLE,"ยืนยันผลวางแล้ว")
    }
}
