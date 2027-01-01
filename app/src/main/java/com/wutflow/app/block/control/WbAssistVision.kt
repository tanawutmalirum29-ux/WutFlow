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
        val hash=rgbHash(w,h,rgb,listOf(board,tray))?:return null
        val score=scoreRegion(viewport,board,bubble,w,h)
        val colorEvidence=WbEvidenceImage.colorCapture(w,h,rgb,board,tray,score)
        return WbLiveFrame(target,target.geometry.packageId,stamp,WbSurface.PLAYABLE,true,occupancy,
            viewport.within(board),viewport.within(tray),slots,0,hash,WbFrameOrigin.REAL_SCREEN,null,
            colorEvidence?:WbEvidenceImage.capture(w,h,gray,board,tray,0),null,scoreContext=score!=null&&colorEvidence!=null,scoreHash=score?.let{rgbHash(w,h,rgb,listOf(it))},
            researchSceneSha256=researchScene(viewport,board,tray,bubble,w,h,rgb),
            researchHudGuard=score?.let{WbResearchHudGuard.capture(w,h,rgb,it)})
    }
    /** Local, session-only scene fingerprint for experimental research drag.
     * Static sidelines and board-to-tray gap, never block cells, score, or
     * tray pieces. Fresh recognition is still mandatory for every dispatch.
     * No background/overlay/geometry change is silently accepted. */
    internal fun researchScene(viewport:WbRect,board:WbRect,tray:WbRect,bubble:WbRect,w:Int,h:Int,rgb:IntArray):String?{
        val inset=.008
        val slices=listOf(
            WbRect(inset,board.top+board.height*.10,board.left-inset,board.bottom-board.height*.10),
            WbRect(board.right+inset,board.top+board.height*.10,1.0-inset,board.bottom-board.height*.10),
            WbRect(board.left+board.width*.20,board.bottom+inset,board.right-board.width*.20,tray.top-inset))
            .filter{it.valid&&it.width*w>=4&&it.height*h>=4&&!viewport.within(it).overlaps(bubble)}
        if(slices.size<2)return null
        return rgbHash(w,h,rgb,slices)
    }
    /** The exact same RGB byte order as the original capture fingerprint.
     * Bulk rows avoid hundreds of thousands of individual digest calls. */
    internal fun rgbHash(w:Int,h:Int,rgb:IntArray,regions:List<WbRect>):String?{
        if(w<=0||h<=0||rgb.size!=w*h||regions.any{!it.valid})return null
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        for(rect in regions){
            val x0=(rect.left*w).roundToInt();val x1=(rect.right*w).roundToInt()
            val y0=(rect.top*h).roundToInt();val y1=(rect.bottom*h).roundToInt()
            if(x0<0||x1>w||y0<0||y1>h||x1<=x0||y1<=y0)return null
            val row=ByteArray((x1-x0)*3)
            for(y in y0 until y1){
                var at=0
                for(x in x0 until x1){val p=rgb[y*w+x];row[at++]=(p shr 16).toByte();row[at++]=(p shr 8).toByte();row[at++]=p.toByte()}
                digest.update(row)
            }
        }
        val hex="0123456789abcdef"
        return buildString(64){for(b in digest.digest()){val v=b.toInt() and 255;append(hex[v shr 4]);append(hex[v and 15])}}
    }
    /** The previous read-only state can be refreshed only if the freshly
     * captured board AND entire tray have byte-identical RGB fingerprints.
     * The caller still checks ownership, timestamp, bubble and foreground.
     * Never reuse it for Auto or use a stale timestamp. */
    fun exactRefresh(previous:WbLiveFrame,target:WbLiveTarget,viewport:WbRect,stamp:Long,w:Int,h:Int,rgb:IntArray,bubble:WbRect):WbLiveFrame?{
        if(previous.target!=target||previous.surface!=WbSurface.PLAYABLE||previous.masks()==null||
            stamp<=previous.capturedAtMs||!target.geometry.viewport.contains(viewport))return null
        val board=previous.boardBounds?:return null;val tray=previous.trayBounds?:return null
        if(!viewport.contains(board)||!viewport.contains(tray)||board.overlaps(bubble)||tray.overlaps(bubble))return null
        fun relative(r:WbRect)=WbRect((r.left-viewport.left)/viewport.width,(r.top-viewport.top)/viewport.height,
            (r.right-viewport.left)/viewport.width,(r.bottom-viewport.top)/viewport.height)
        if(rgbHash(w,h,rgb,listOf(relative(board),relative(tray)))!=previous.captureSha256)return null
        val relativeBoard=relative(board);val relativeTray=relative(tray)
        val score=scoreRegion(viewport,relativeBoard,bubble,w,h)
        val image=WbEvidenceImage.colorCapture(w,h,rgb,relativeBoard,relativeTray,score)
        return previous.copy(capturedAtMs=stamp,evidenceImage=image,scoreContext=score!=null&&image!=null,advice=null,scoreHash=score?.let{rgbHash(w,h,rgb,listOf(it))},scoreStable=false,researchHudGuard=score?.let{WbResearchHudGuard.capture(w,h,rgb,it)})
    }
    /** The current score HUD is above the measured board. Keep a game-only
     * central strip; omit if obscured by the assistant bubble. Do not OCR or
     * infer a number before the real imagery is independently reviewed. */
    internal fun scoreRegion(viewport:WbRect,board:WbRect,bubble:WbRect,w:Int,h:Int):WbRect?{
        val r=WbRect(board.left+board.width*.12,0.0,board.right-board.width*.12,board.top-.012)
        if(!r.valid||r.width*w<8||r.height*h<12||r.height>.30||viewport.within(r).overlaps(bubble))return null
        return r
    }
    /** A single changed-frame montage for transient game feedback. It is
     * evidence, not board recognition. Never used to calculate moves. */
    fun feedback(previous:WbLiveFrame,target:WbLiveTarget,viewport:WbRect,w:Int,h:Int,rgb:IntArray,bubble:WbRect):WbEvidenceImage?{
        if(previous.target!=target)return null
        val b=previous.boardBounds?:return null;val t=previous.trayBounds?:return null
        if(!viewport.contains(b)||!viewport.contains(t)||b.overlaps(bubble)||t.overlaps(bubble))return null
        fun relative(r:WbRect)=WbRect((r.left-viewport.left)/viewport.width,(r.top-viewport.top)/viewport.height,
            (r.right-viewport.left)/viewport.width,(r.bottom-viewport.top)/viewport.height)
        val board=relative(b);val tray=relative(t);val score=scoreRegion(viewport,board,bubble,w,h)
        return WbEvidenceImage.colorCapture(w,h,rgb,board,tray,score)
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
