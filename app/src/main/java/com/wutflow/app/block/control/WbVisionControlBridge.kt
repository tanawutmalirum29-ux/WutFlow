package com.wutflow.app.block.control

import com.wutflow.app.block.WbBoardOccupancy
import com.wutflow.app.block.WbFullTray
import com.wutflow.app.block.WbRect
import com.wutflow.app.block.WbTrayProposal
import com.wutflow.app.block.model.WbModelFormat
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Worker-side bridge invoked on each *fresh accepted stable game crop* with
 * its measured board rectangle. Full tray proposals carry verified geometry
 * and masks from vision; partial slots are compared with last proven full
 * tray. Return read-only frame metadata; no Bitmap/full gray array retained.
 * Main looper must still recheck foreground/generation/age/bubble before
 * publishing to controller and evidence recorder.
 */
internal class WbVisionControlBridge(private val profileId:String) {
    private data class Reference(val identity:String,val board:WbRect,val tray:WbRect,val rotation:Int)
    private data class Proof(val key:List<String>,val identity:String,val board:WbRect,val tray:WbRect,
        val rotation:Int,val stamp:Long)
    private val partial=WbPartialTrayTracker()
    private var reference:Reference?=null
    private var proof:Proof?=null
    fun reset(){partial.reset();reference=null;proof=null}

    fun capture(target:WbLiveTarget,viewport:WbRect,stampElapsedMs:Long,w:Int,h:Int,gray:IntArray,
        board:WbRect,tray:WbTrayProposal.Candidate?,full:WbFullTray?,bubble:WbRect,
        sceneGuard:WbSceneGuard?=null,gameOverTemplate:WbGameOverTemplate?=null):WbLiveFrame? {
        if(w !in 160..768 || h !in 160..768 || gray.size!=w*h || !board.valid ||
            !target.geometry.viewport.contains(viewport) || stampElapsedMs<=0 || viewport.within(board).overlaps(bubble))return null
        val identity=target.geometrySha256+":"+target.generation+":"+w+":"+h
        if(reference?.identity!=null && reference?.identity!=identity)reset()
        var observed:List<WbObservedSlot>?=null
        if(tray!=null && full!=null && full.pieces.size==3 && tray.slots.size==3 &&
            full.pieces.all{it.rotationToUpright==tray.rotationToUpright} &&
            !viewport.within(tray.tray).overlaps(bubble) && !board.overlaps(tray.tray)){
            val pieces=full.pieces.map{WbObservedSlot.Piece(it.shape.serial,it.relative)}
            val key=pieces.map{it.mask}
            val prior=proof
            val proven=prior!=null && prior.identity==identity && prior.key==key && prior.rotation==tray.rotationToUpright &&
                stampElapsedMs-prior.stamp in 100L..3500L && iou(prior.board,board)>=.93 && iou(prior.tray,tray.tray)>=.70
            proof=Proof(key,identity,board,tray.tray,tray.rotationToUpright,stampElapsedMs)
            if(proven && partial.reference(w,h,gray,identity,tray.slots,pieces)){
                reference=Reference(identity,board,tray.tray,tray.rotationToUpright)
                observed=pieces
            }
        }else proof=null
        val r=reference?:return null
        if(r.identity!=identity || iou(r.board,board)<.93 || viewport.within(r.tray).overlaps(bubble) || board.overlaps(r.tray)){
            reset();return null
        }
        val slots=observed?:partial.read(w,h,gray,identity)
        val occupancy=WbBoardOccupancy.upright(w,h,gray,board,r.rotation)?:return null
        val captureDigest=regionHash(w,h,gray,listOf(board,r.tray))
        val guardHash=sceneGuard?.takeIf{it.matches(w,h,gray,board,r.tray)}?.digest
        val screenSlots=slots.map{slot->if(slot is WbObservedSlot.Piece)slot.copy(bounds=viewport.within(slot.bounds))else slot}
        val end=gameOverTemplate?.match(w,h,gray,captureDigest,target.geometrySha256)
        return WbLiveFrame(target,profileId,stampElapsedMs,if(end!=null)WbSurface.GAME_OVER else WbSurface.PLAYABLE,true,occupancy,
            viewport.within(board),viewport.within(r.tray),screenSlots,r.rotation,captureDigest,
            WbFrameOrigin.REAL_SCREEN,guardHash,WbEvidenceImage.capture(w,h,gray,board,r.tray,r.rotation),end)
    }
    private fun iou(a:WbRect,b:WbRect):Double{
        val i=max(0.0,min(a.right,b.right)-max(a.left,b.left))*max(0.0,min(a.bottom,b.bottom)-max(a.top,b.top))
        return i/(a.width*a.height+b.width*b.height-i).coerceAtLeast(1e-12)
    }
    private fun regionHash(w:Int,h:Int,p:IntArray,regions:List<WbRect>):String{
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        fun integer(v:Int){for(shift in listOf(24,16,8,0))digest.update((v ushr shift).toByte())}
        integer(w);integer(h)
        for(r in regions){
            val x0=ceil(r.left*w).toInt();val x1=floor(r.right*w).toInt()
            val y0=ceil(r.top*h).toInt();val y1=floor(r.bottom*h).toInt()
            integer(x0);integer(x1);integer(y0);integer(y1)
            for(y in y0 until y1)for(x in x0 until x1)digest.update(p[y*w+x].toByte())
        }
        return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
}
