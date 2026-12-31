package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Conservative partial-tray reader using only the last validated full tray,
 * NOT guessed shapes. Geometry and grayscale references are in the original
 * game crop (before logical rotation); caller rotates board separately.
 * Unknown is deliberately distinct from Empty and cannot drive a move.
 *
 * Only reference slot pixels (not full frames/RGB/score) remain in RAM.
 * On geometry/session/target changes call reset. No cloud or disk writes.
 */
internal class WbPartialTrayTracker {
    private data class Box(val left:Int,val top:Int,val right:Int,val bottom:Int){
        val width get()=right-left;val height get()=bottom-top
        fun contains(x:Int,y:Int)=x in left until right && y in top until bottom
    }
    private data class Ref(val slot:Box,val piece:Box,val bounds:WbRect,val mask:String,val pixels:ByteArray,
        val background:Int,val tolerance:Int,val clearProof:Boolean)
    private var refs:List<Ref>?=null
    private var width=0;private var height=0;private var token=""
    fun reset(){refs=null;width=0;height=0;token=""}
    private fun box(r:WbRect,w:Int,h:Int):Box?{
        if(!r.valid)return null
        // Keep only pixels entirely within the measured ROI.
        val b=Box(ceil(r.left*w).toInt(),ceil(r.top*h).toInt(),floor(r.right*w).toInt(),floor(r.bottom*h).toInt())
        return b.takeIf{it.width>=10 && it.height>=10 && it.width*it.height<=120_000}
    }
    fun reference(w:Int,h:Int,pixels:IntArray,identity:String,slots:List<WbRect>,pieces:List<WbObservedSlot.Piece>):Boolean{
        if(w !in 64..768 || h !in 64..768 || pixels.size!=w*h || slots.size!=3 || pieces.size!=3 ||
            identity.isEmpty() || pixels.any{it !in 0..255}){reset();return false}
        val all=ArrayList<Ref>()
        for(i in 0..2){
            val r=slots[i];val p=pieces[i]
            if(!r.contains(p.bounds) || WbControlShape.parse(p.mask)==null){reset();return false}
            val slot=box(r,w,h);val piece=box(p.bounds,w,h)
            if(slot==null || piece==null){reset();return false}
            val values=IntArray(slot.width*slot.height)
            var j=0
            val bg=ArrayList<Int>()
            for(y in slot.top until slot.bottom)for(x in slot.left until slot.right){
                val g=pixels[y*w+x];values[j++]=g
                if(x < piece.left-3 || x>=piece.right+3 || y<piece.top-3 || y>=piece.bottom+3)bg.add(g)
            }
            if(bg.size<max(48,values.size/5)){reset();return false}
            bg.sort();val median=bg[bg.size/2];val q95=bg[(bg.size*.95).toInt().coerceAtMost(bg.lastIndex)]
            val q05=bg[(bg.size*.05).toInt()]
            val tolerance=max(5,max(median-q05,q95-median)+3)
            // A highly textured/gradient background cannot prove an empty slot.
            val contrast=values.count{abs(it-median)>=max(18,tolerance*2)}
            val proof=tolerance<=14 && contrast>=max(30,(values.size*.045).toInt())
            all+=Ref(slot,piece,p.bounds,p.mask,ByteArray(values.size){values[it].toByte()},median,tolerance,proof)
        }
        for(i in 0..2)for(j in i+1..2)if(slots[i].overlaps(slots[j])){reset();return false}
        width=w;height=h;token=identity;refs=all
        return true
    }
    fun read(w:Int,h:Int,pixels:IntArray,identity:String):List<WbObservedSlot>{
        val reference=refs
        if(reference==null || w!=width || h!=height || identity!=token || pixels.size!=w*h || pixels.any{it !in 0..255}){
            reset();return List(3){WbObservedSlot.Unknown}
        }
        return reference.map{r->
            var diff=0L;var changes=0;var offBackground=0;var clearedContrast=0;var priorContrast=0
            var j=0
            for(y in r.slot.top until r.slot.bottom)for(x in r.slot.left until r.slot.right){
                val old=r.pixels[j++].toInt() and 255
                val current=pixels[y*w+x]
                val d=abs(old-current);diff+=d
                if(d>12)changes++
                val off=abs(current-r.background)>r.tolerance
                if(off)offBackground++
                if(r.piece.contains(x,y) && abs(old-r.background)>=max(18,r.tolerance*2)){
                    priorContrast++;if(!off)clearedContrast++
                }
            }
            val total=r.pixels.size
            when{
                // Byte-level reference comparison of the entire measured slot,
                // not just its bounding box color or sparse sample.
                diff.toDouble()/total<=1.0 && changes<=max(2,total/300) -> WbObservedSlot.Piece(r.mask,r.bounds)
                r.clearProof && priorContrast>=30 && clearedContrast>=priorContrast*.995 &&
                    offBackground<=max(3,total/400) -> WbObservedSlot.Empty
                else -> WbObservedSlot.Unknown
            }
        }
    }
}
