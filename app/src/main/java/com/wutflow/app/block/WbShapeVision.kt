package com.wutflow.app.block

import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Pending visual identity. Trim outer empty rows/columns only; never rotate or mirror
 * a shape. Rotation belongs to viewport calibration, not the mask identity. */
@ConsistentCopyVisibility
internal data class WbShapeMask private constructor(val rows:List<String>) {
    val width get()=rows.first().length
    val height get()=rows.size
    val cells get()=rows.sumOf{r->r.count{it=='1'}}
    val serial get()=rows.joinToString("/")
    val id get()=wbSha("WB_SHAPE_V1:${width}x${height}:$serial")
    companion object {
        fun parse(input:List<String>):WbShapeMask? {
            if(input.size !in 1..8 || input.first().length !in 1..8 ||
                input.any{it.length!=input.first().length || it.any{c->c!='0'&&c!='1'}})return null
            val pts=input.flatMapIndexed{y,row->row.mapIndexedNotNull{x,c->(x to y).takeIf{c=='1'}}}
            if(pts.isEmpty())return null
            val set=pts.toSet();val seen=mutableSetOf(pts.first());val queue=ArrayDeque<Pair<Int,Int>>()
            queue.add(pts.first())
            while(queue.isNotEmpty()){
                val (x,y)=queue.removeFirst()
                for(p in listOf(x+1 to y,x-1 to y,x to y+1,x to y-1))
                    if(p in set && seen.add(p))queue.add(p)
            }
            val left=pts.minOf{it.first};val right=pts.maxOf{it.first}
            val top=pts.minOf{it.second};val bottom=pts.maxOf{it.second}
            val normalized=(top..bottom).map{y->input[y].substring(left,right+1)}
            // Real clip showed single-slot corner-touching chains; no inferred mirror or rotation.
            if(seen.size!=set.size && !wbObservedDiagonal(normalized.joinToString("/")))return null
            return WbShapeMask(normalized)
        }
    }
}
internal fun wbObservedDiagonal(mask:String)=mask in setOf("01/10","100/010/001","001/010/100")
internal fun wbSha(value:String):String=MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}

internal data class WbPieceCandidate(val shape:WbShapeMask,val relative:WbRect,val rotationToUpright:Int)
internal data class WbFullTray(val pieces:List<WbPieceCandidate>) {
    init { require(pieces.size==3) }
    val key get()=wbSha(pieces.map{it.shape.id}.sorted().joinToString(":"))
}

/** Calibrated, grayscale-only shape candidate from a FULL measured tray. Raw cell
 * cores are sampled; morphology and filled component holes are never occupancy
 * evidence. A missing/partial/noisy/low-contrast cell rejects the entire tray.
 * This is not a verified simulator input, gesture or game-rule detector. */
internal object WbShapeVision {
    private data class Stats(val median:Double,val foreground:Double)
    private fun patch(p:IntArray,w:Int,h:Int,l:Double,t:Double,r:Double,b:Double,bg:Double,threshold:Double):Stats? {
        val x0=l.roundToInt();val y0=t.roundToInt();val x1=r.roundToInt();val y1=b.roundToInt()
        if(x0<0||y0<0||x1>w||y1>h||x1-x0<2||y1-y0<2)return null
        val hist=IntArray(256);var foreground=0
        for(y in y0 until y1)for(x in x0 until x1){
            val v=p[y*w+x];hist[v]++;if(abs(v-bg)>threshold)foreground++
        }
        val count=(x1-x0)*(y1-y0);var total=0;var med=0
        for(i in hist.indices){total+=hist[i];if(total>count/2){med=i;break}}
        return Stats(med.toDouble(),foreground.toDouble()/count)
    }
    fun find(w:Int,h:Int,pixels:IntArray,board:WbRect,tray:WbTrayProposal.Candidate):WbFullTray? {
        if(w !in 160..768 || h !in 160..768 || pixels.size!=w*h || pixels.any{it !in 0..255} ||
            !board.valid || tray.rotationToUpright !in 0..3 || tray.pieces.size!=3 || tray.slots.size!=3 ||
            !tray.tray.valid || tray.tray.overlaps(board) || tray.fitError>.065 || tray.noise>8.0 ||
            !tray.background.isFinite() || !tray.pitchRatio.isFinite() || !tray.shadowRatio.isFinite() ||
            tray.shadowRatio !in 0.0..0.30 || tray.slots.indices.any{!tray.tray.contains(tray.slots[it])||
                !tray.slots[it].contains(tray.pieces[it]) || tray.pieces[it].overlaps(board)})return null
        val (rw,rh,p)=WbTrayProposal.rotate(w,h,pixels,tray.rotationToUpright)
        val uprightBoard=WbTrayProposal.rectToRotation(board,tray.rotationToUpright)
        val pitch=(uprightBoard.width*rw+uprightBoard.height*rh)/16.0*tray.pitchRatio
        val shadow=pitch*tray.shadowRatio
        if(pitch<10)return null
        val threshold=max(7.0,tray.noise*6)
        val shapes=ArrayList<WbPieceCandidate>()
        for(original in tray.pieces){
            val r=WbTrayProposal.rectToRotation(original,tray.rotationToUpright)
            val left=r.left*rw;val top=r.top*rh;val width=r.width*rw;val height=r.height*rh
            val cols=((width-shadow)/pitch).roundToInt();val rows=((height-shadow)/pitch).roundToInt()
            if(cols !in 1..8 || rows !in 1..8 ||
                abs(width-cols*pitch-shadow)>pitch*.14 || abs(height-rows*pitch-shadow)>pitch*.14)return null
            val ox=left+(width-cols*pitch)*.5;val oy=top+(height-rows*pitch)*.5
            val bits=ArrayList<String>()
            for(y in 0 until rows){
                val row=StringBuilder()
                for(x in 0 until cols){
                    val sx=ox+x*pitch;val sy=oy+y*pitch
                    fun sample(a:Double,b:Double,c:Double,d:Double)=patch(p,rw,rh,sx+a*pitch,sy+b*pitch,
                        sx+c*pitch,sy+d*pitch,tray.background,threshold)
                    val center=sample(.22,.22,.78,.78)?:return null
                    val edge=listOf(sample(.04,.27,.18,.73),sample(.82,.27,.96,.73),
                        sample(.27,.04,.73,.18),sample(.27,.82,.73,.96)).map{it?:return null}
                    val range=edge.maxOf{it.median}-edge.minOf{it.median}
                    val contrast=edge.maxOf{abs(it.median-center.median)}
                    // Raised-bevel/contrast proof prevents blindly subdividing
                    // a flat foreground rectangle via dimensions alone.
                    when {
                        center.foreground>=.76 && (range>=10.0 || contrast>=13.0) -> row.append('1')
                        // A piece cell may have center brightness close to tray
                        // background. Require three distinct strong bevel edges,
                        // large edge range and substantial non-background core.
                        center.foreground>=.38 && abs(center.median-tray.background)>=max(5.0,tray.noise*3) &&
                            range>=max(30.0,threshold*2.5) && edge.count{it.foreground>=.60}>=3 -> row.append('1')
                        // An observed orange face can be nearly isoluminant with
                        // the tray. Prove the raised cell by two perpendicular
                        // dark bevels on its right and bottom; no hue identity.
                        center.foreground<=.38 && abs(center.median-tray.background)<=max(8.0,threshold) &&
                            range>=max(25.0,threshold*2.5) &&
                            listOf(edge[1],edge[3]).all{it.foreground>=.60 && it.median<=tray.background-max(14.0,threshold*1.5)} &&
                            listOf(edge[0],edge[2]).all{it.median>=tray.background-max(8.0,threshold)} -> row.append('1')
                        center.foreground<=.14 && edge.count{it.foreground>.45}<=1 -> row.append('0')
                        // Empty cells beside genuine occupied cells may contain
                        // their cast shadow on the left/top. Require the center,
                        // right and bottom to be background and explain each
                        // contaminated edge by an already-proven neighbor.
                        center.foreground<=.14 && edge[1].foreground<=.20 && edge[3].foreground<=.20 &&
                            (edge[0].foreground<=.45 || x>0&&row[x-1]=='1') &&
                            (edge[2].foreground<=.45 || y>0&&bits[y-1][x]=='1') -> row.append('0')
                        else -> return null
                    }
                }
                bits+=row.toString()
            }
            val shape=WbShapeMask.parse(bits)?:return null
            // Component extents must be explained by actual occupied cells.
            if(shape.width!=cols || shape.height!=rows)return null
            shapes+=WbPieceCandidate(shape,original,tray.rotationToUpright)
        }
        return WbFullTray(shapes)
    }
}

/** A full tray candidate is not recorded on first sight. Two compatible stable
 * captures with distinct timestamps and the same oriented masks are required.
 * Invalid/partial frames reset proof, not the persistent duplicate boundary. */
internal class WbShapeProof {
    private var prior:WbCalibration?=null
    private var key:String?=null
    private var stamp=0L
    fun reset(){prior=null;key=null;stamp=0L}
    fun offer(calibration:WbCalibration?,tray:WbFullTray?,stampMs:Long,bubble:WbRect?,shapeOnly:Boolean=false):Boolean {
        if(calibration==null||tray==null||stampMs<=0||(if(shapeOnly)calibration.shapeIssue(bubble) else calibration.issue(bubble))!=null){reset();return false}
        val prev=prior
        if(prev!=null && stampMs<=stamp)return false
        val same=prev!=null && stampMs-stamp<=4500L && key==tray.key &&
            WbAutoCalibration.compatible(prev,calibration)
        prior=calibration;key=tray.key;stamp=stampMs
        return same
    }
}
