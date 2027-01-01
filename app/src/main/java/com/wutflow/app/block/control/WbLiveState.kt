package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import com.wutflow.app.block.WbRect
import com.wutflow.app.block.wbObservedDiagonal
import com.wutflow.app.block.model.WbModelFormat
import kotlin.math.roundToInt

/** Board and masks use canonical upright x-right, y-down, bit y*8+x. */
@ConsistentCopyVisibility
internal data class WbControlShape private constructor(val mask:String,val width:Int,val height:Int,val cells:List<Pair<Int,Int>>){
    companion object{
        fun parse(mask:String):WbControlShape?{
            if(mask.length !in 1..71)return null
            val rows=mask.split('/')
            if(rows.size !in 1..8 || rows[0].length !in 1..8 || rows.any{it.length!=rows[0].length || it.any{c->c!='0' && c!='1'}})return null
            if('1' !in rows.first() || '1' !in rows.last() || rows.none{it.first()=='1'} || rows.none{it.last()=='1'})return null
            val cells=rows.flatMapIndexed{y,r->r.mapIndexedNotNull{x,c->if(c=='1')x to y else null}}
            // A disconnected/empty contour is not a safe piece candidate.
            val connected=mutableSetOf(cells.first())
            while(true){
                val next=cells.filter{(x,y)->connected.any{(a,b)->kotlin.math.abs(x-a)+kotlin.math.abs(y-b)==1}}
                if(!connected.addAll(next))break
            }
            if(connected.size!=cells.size && !wbObservedDiagonal(mask))return null
            return WbControlShape(mask,rows[0].length,rows.size,cells)
        }
    }
}
internal data class WbControlResult(val board:Long,val rows:Int,val columns:Int,val beforeClear:Long)
/** Independent, simple check of the owner-specified simultaneous-line rule.
 * It is a hypothesis until compared with actual reliably read transitions. */
internal object WbControlRule {
    fun alreadyFullLine(board:Long):Boolean=(0..7).any{i->
        val row=255L shl (8*i);val col=0x0101010101010101L shl i
        board and row==row||board and col==col
    }
    fun apply(board:Long,shape:WbControlShape,x:Int,y:Int):WbControlResult?{
        if(x !in 0..8-shape.width || y !in 0..8-shape.height)return null
        var added=0L
        for((dx,dy) in shape.cells){added=added or (1L shl ((y+dy)*8+x+dx))}
        if(added and board!=0L)return null
        val full=board or added
        var rowMask=0;var colMask=0;var clear=0L
        for(i in 0..7){
            val row=255L shl (8*i);val column=0x0101010101010101L shl i
            if(full and row==row){rowMask=rowMask or (1 shl i);clear=clear or row}
            if(full and column==column){colMask=colMask or (1 shl i);clear=clear or column}
        }
        return WbControlResult(full and clear.inv(),rowMask,colMask,full)
    }
    fun hex(board:Long)=java.lang.Long.toUnsignedString(board,16).padStart(16,'0')
}
internal enum class WbFrameOrigin{REAL_SCREEN,SYNTHETIC_TEST}
internal enum class WbSurface{PLAYABLE,UNKNOWN,GAME_OVER,UNSAFE_POPUP}
internal sealed class WbObservedSlot {
    object Unknown:WbObservedSlot()
    object Empty:WbObservedSlot()
    data class Piece(val mask:String,val bounds:WbRect):WbObservedSlot()
}
internal data class WbLiveTarget(val geometry:WbGeometry,val generation:Long){
    val geometrySha256:String get()=WbModelFormat.sha256(buildString{
        append(geometry.packageId).append('|').append(geometry.screenWidth).append('|')
            .append(geometry.screenHeight).append('|').append(geometry.rotation)
        val v=geometry.viewport
        listOf(v.left,v.top,v.right,v.bottom).forEach{append('|').append((it*1_000_000).roundToInt())}
    }.toByteArray(Charsets.UTF_8))
}

/** Construct only from WB's current stable, owner-checked MediaProjection
 * crop and validated vision, never from an imported file or network event.
 * Partial tray unknown is NOT empty. Replace every frame; do not cache a
 * guessed board or overlay a past mask onto a changed image.
 */
internal data class WbLiveFrame(
    val target:WbLiveTarget,val profileId:String,val capturedAtMs:Long,
    val surface:WbSurface,val stable:Boolean,val board:Long?,val boardBounds:WbRect?,
    val trayBounds:WbRect?,val slots:List<WbObservedSlot>,
    val rotationToUpright:Int,val captureSha256:String,
    val origin:WbFrameOrigin=WbFrameOrigin.REAL_SCREEN,val sceneGuardSha256:String?=null,val evidenceImage:WbEvidenceImage?=null,val gameOverMatch:WbGameOverTemplateMatch?=null,
    val scoreContext:Boolean=false,val advice:WbControlAction?=null,val feedback:WbEvidenceImage?=null,
    val scoreHash:String?=null,val scoreStable:Boolean=false,val researchSceneSha256:String?=null,val researchHudGuard:WbResearchHudGuard?=null
){
    fun usable(nowMs:Long):Boolean=surface==WbSurface.PLAYABLE && validCapture(nowMs)
    fun validCapture(nowMs:Long):Boolean{
        val b=boardBounds ?:return false;val t=trayBounds ?:return false
        val v=target.geometry.viewport
        return origin==WbFrameOrigin.REAL_SCREEN && target.geometry.valid && capturedAtMs>0 &&
            nowMs>=capturedAtMs && nowMs-capturedAtMs<=1600 &&
            stable && board!=null && rotationToUpright in 0..3 &&
            WbModelFormat.identifier.matches(profileId) && WbModelFormat.hashPattern.matches(captureSha256) &&
            v.contains(b) && v.contains(t) && !b.overlaps(t) && slots.size==3 &&
            slots.filterIsInstance<WbObservedSlot.Piece>().all{t.contains(it.bounds) && WbControlShape.parse(it.mask)!=null} &&
            slots.filterIsInstance<WbObservedSlot.Piece>().let{p->p.indices.none{i->p.drop(i+1).any{p[i].bounds.overlaps(it.bounds)}}}
    }
    fun masks():List<String?>?=if(slots.any{it is WbObservedSlot.Unknown})null
        else slots.map{(it as? WbObservedSlot.Piece)?.mask}
}
internal data class WbControlAction(val slot:Int,val x:Int,val y:Int,val expectedBoard:Long)
internal data class WbPlanInput(val board:Long,val pieces:Map<Int,String>,val deadlineMs:Long,
    val profileId:String="",val target:WbLiveTarget?=null)
/** A move authority requires the entire remaining tray sequence, not just a
 * plausible first move. Budget uncertainty is distinct from proven absence. */
internal sealed class WbPlanDecision {
    data class Ready(val sequence:List<WbControlAction>,val emptySearchExhausted:Boolean=false,val comboPlanned:Boolean=false,val reusedMemory:Boolean=false):WbPlanDecision()
    data class Thinking(val message:String="กำลังคิดให้วางครบชุด • ยังไม่กด"):WbPlanDecision()
    object NoCompleteBatch:WbPlanDecision()
    object Unavailable:WbPlanDecision()
}
internal fun interface WbControlPlanner {
    fun plan(state:WbPlanInput):WbPlanDecision
    fun cancel() {}
}
internal data class WbDragPoint(val x:Int,val y:Int)
