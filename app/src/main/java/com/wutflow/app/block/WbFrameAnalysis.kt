package com.wutflow.app.block

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class WbFrameCapture(val geometry:WbGeometry,val capturedWidth:Int,val capturedHeight:Int,
                                  val stampMs:Long,val windowGeneration:Long,val schemaVersion:Int=1)
internal enum class WbFrameState { BLACK_OR_FLAT, STALE, CHANGING, STABLE, UNCHANGED_TOO_LONG }
internal data class WbFrameAssessment(val state:WbFrameState,val difference:Double,val consecutive:Int)

/** A compact grayscale field: positions describe geometry, never color identity. */
internal data class WbGray(val width:Int,val height:Int,val pixels:IntArray) {
    init { require(width in 2..160 && height in 2..160 && pixels.size==width*height && pixels.all{it in 0..255}) }
    operator fun get(x:Int,y:Int)=pixels[y*width+x]
}
internal class WbStability {
    private var previous:WbGray?=null
    private var priorCapture:WbFrameCapture?=null
    private var count=0
    private var unchangedSince=0L
    fun reset(){previous=null;priorCapture=null;count=0;unchangedSince=0L}
    fun assess(frame:WbFrameCapture,gray:WbGray,ageMs:Long):WbFrameAssessment {
        val prior=priorCapture
        if(frame.schemaVersion!=1 || !frame.geometry.valid || frame.capturedWidth<1 || frame.capturedHeight<1 ||
            frame.stampMs<=0 || ageMs !in 0L..1600L ||
            prior!=null && frame.stampMs<=prior.stampMs){reset();return WbFrameAssessment(WbFrameState.STALE,0.0,0)}
        if(gray.pixels.maxOrNull()!!<25 || gray.pixels.maxOrNull()!!-gray.pixels.minOrNull()!!<10){
            reset();return WbFrameAssessment(WbFrameState.BLACK_OR_FLAT,0.0,0)
        }
        val compatible=prior!=null && frame.geometry==prior.geometry && frame.windowGeneration==prior.windowGeneration &&
            frame.capturedWidth==prior.capturedWidth && frame.capturedHeight==prior.capturedHeight &&
            frame.stampMs-prior.stampMs<=3000 && previous?.width==gray.width && previous?.height==gray.height
        val old=previous
        var total=0L; var changed=0
        if(compatible && old!=null)for(i in gray.pixels.indices){
            val d=abs(gray.pixels[i]-old.pixels[i]);total+=d;if(d>18)changed++
        }
        val diff=if(compatible)total.toDouble()/gray.pixels.size else 255.0
        val steady=compatible && diff<=3.0 && changed<=gray.pixels.size*.025
        if(!steady){count=1;unchangedSince=frame.stampMs}
        else {
            count=(count+1).coerceAtMost(100)
            if(diff>0.0)unchangedSince=frame.stampMs
        }
        previous=gray;priorCapture=frame
        val state=when{
            steady && frame.stampMs-unchangedSince>=12000L -> WbFrameState.UNCHANGED_TOO_LONG
            count>=3 && steady -> WbFrameState.STABLE
            else -> WbFrameState.CHANGING
        }
        return WbFrameAssessment(state,diff,count)
    }
}

/** Conservative 8×8 lattice proposal. Scores periodic grayscale edge energy,
 * comparing each grid line with the neighboring mid-cell line. No proposal is
 * marked calibrated or recognized; the preview must be confirmed by a human.
 * Tray, score and special screens remain manual until actual evidence. */
internal object WbBoardProposal {
    data class Candidate(val relative:WbRect,val contrast:Double)
    fun find(image:WbGray):Candidate? {
        val w=image.width;val h=image.height
        if(min(w,h)<36)return null
        val col=Array(w){DoubleArray(h+1)}
        val row=Array(h){DoubleArray(w+1)}
        for(x in 0 until w)for(y in 0 until h)
            col[x][y+1]=col[x][y]+if(x>0)abs(image[x,y]-image[x-1,y]).toDouble() else 0.0
        for(y in 0 until h)for(x in 0 until w)
            row[y][x+1]=row[y][x]+if(y>0)abs(image[x,y]-image[x,y-1]).toDouble() else 0.0
        fun vertical(x:Int,y:Int,size:Int)=((col[x][y+size]-col[x][y])/size)
        fun horizontal(y:Int,x:Int,size:Int)=((row[y][x+size]-row[y][x])/size)
        var best:Candidate?=null
        for(step in 4..(min(w,h)-2)/8){
            val side=step*8
            // Downsample preserves pixel aspect, so side length is square in this image.
            for(y in 1 until h-side)for(x in 1 until w-side){
                var lines=0.0;var centers=0.0;var strong=0
                for(i in 0..8){
                    val vx=vertical(x+i*step,y,side)
                    val hy=horizontal(y+i*step,x,side)
                    lines+=vx+hy
                    if(vx>=14)strong++
                    if(hy>=14)strong++
                    if(i<8){
                        centers+=vertical(x+i*step+step/2,y,side)
                        centers+=horizontal(y+i*step+step/2,x,side)
                    }
                }
                if(strong<15)continue
                val score=lines/18-centers/16
                if(score<14 || lines/18<centers/16*1.65)continue
                val r=WbRect(x.toDouble()/w,y.toDouble()/h,(x+side).toDouble()/w,(y+side).toDouble()/h)
                if(best==null || score>best!!.contrast)best=Candidate(r,score)
            }
        }
        return best
    }
}
