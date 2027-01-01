package com.wutflow.app.block.control

import com.wutflow.app.block.*
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Separate advisory-only route for the observed portrait game layout. Uses
 * current fresh grid, independently read pieces, and positively flat empty
 * slots. Never provides a scene guard or automatic drag authority. */
internal object WbAssistVision {
    fun capture(target:WbLiveTarget,viewport:WbRect,stamp:Long,w:Int,h:Int,rgb:IntArray,gray:IntArray,
        board:WbRect,bubble:WbRect,candidates:List<WbPieceDiscovery.Candidate>):WbLiveFrame?{
        if(w !in 160..768||h !in 160..768||rgb.size!=w*h||gray.size!=rgb.size||!board.valid||stamp<=0||
            !target.geometry.viewport.contains(viewport)||viewport.within(board).overlaps(bubble))return null
        val cell=(board.width*w+board.height*h)/16.0
        if(cell<16||abs(board.width*w-board.height*h)>cell*.5)return null
        val left=(board.left*w).roundToInt();val right=(board.right*w).roundToInt()
        val top=(board.bottom*h+cell*.20).roundToInt();val bottom=min(h,(board.bottom*h+cell*4.0).roundToInt())
        if(top<0||bottom-top<cell*2||right-left<cell*7)return null
        val tray=WbRect(left.toDouble()/w,top.toDouble()/h,right.toDouble()/w,bottom.toDouble()/h)
        if(!tray.valid||board.overlaps(tray)||viewport.within(tray).overlaps(bubble))return null
        val by=candidates.associateBy{it.slot};if(by.size!=candidates.size||by.keys.any{it !in 0..2})return null
        val slots=(0..2).map{slot->
            val l=(left+(right-left)*slot/3.0).roundToInt();val r=(left+(right-left)*(slot+1)/3.0).roundToInt()
            val slotRect=WbRect(l.toDouble()/w,top.toDouble()/h,r.toDouble()/w,bottom.toDouble()/h)
            val piece=by[slot]?.piece
            if(piece!=null){
                if(piece.rotationToUpright!=0||!slotRect.contains(piece.relative))return null
                WbObservedSlot.Piece(piece.shape.serial,viewport.within(piece.relative))
            }else if(proveEmpty(w,rgb,l,r,top,bottom))WbObservedSlot.Empty else WbObservedSlot.Unknown
        }
        // Two independent accepted stable frames with exact same board + mask
        // slots are still required by the controller; unknown is never empty.
        if(slots.any{it is WbObservedSlot.Unknown})return null
        val grayBoard=WbBoardOccupancy.find(w,h,gray,board)
        val rgbBoard=WbBoardRgb.find(w,h,rgb,board)
        if(grayBoard!=null&&rgbBoard!=null&&grayBoard!=rgbBoard)return null
        val occupancy=grayBoard?:rgbBoard?:return null
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        for(rect in listOf(board,tray)){
            val x0=(rect.left*w).roundToInt();val x1=(rect.right*w).roundToInt();val y0=(rect.top*h).roundToInt();val y1=(rect.bottom*h).roundToInt()
            for(y in y0 until y1)for(x in x0 until x1){val p=rgb[y*w+x];digest.update((p shr 16).toByte());digest.update((p shr 8).toByte());digest.update(p.toByte())}
        }
        val hash=digest.digest().joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
        return WbLiveFrame(target,target.geometry.packageId,stamp,WbSurface.PLAYABLE,true,occupancy,
            viewport.within(board),viewport.within(tray),slots,0,hash,WbFrameOrigin.REAL_SCREEN,null,
            WbEvidenceImage.colorCapture(w,h,rgb,board,tray)?:WbEvidenceImage.capture(w,h,gray,board,tray,0),null)
    }
    private fun proveEmpty(w:Int,rgb:IntArray,l:Int,r:Int,t:Int,b:Int):Boolean{
        val n=(r-l)*(b-t);if(n<=0)return false
        val hist=Array(3){IntArray(256)}
        for(y in t until b)for(x in l until r){val p=rgb[y*w+x];hist[0][p shr 16 and 255]++;hist[1][p shr 8 and 255]++;hist[2][p and 255]++}
        val bg=IntArray(3){i->var c=0;hist[i].indices.first{v->c+=hist[i][v];c>n/2}}
        var bad=0;var hard=0
        for(y in t until b)for(x in l until r){val p=rgb[y*w+x];val d=maxOf(abs((p shr 16 and 255)-bg[0]),abs((p shr 8 and 255)-bg[1]),abs((p and 255)-bg[2]));if(d>8)bad++;if(d>18)hard++}
        return bad<=n*.015&&hard<=n*.003
    }
}
