package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
import kotlin.math.abs
import kotlin.math.roundToInt

/** Read-only evidence of local stability, not a board recognition result.
 * Ignore unrelated score/background animation. A changed region must still
 * be freshly recognized and independently corroborated by controller. */
internal class WbAssistRegionStability {
    private data class Key(val target:WbLiveTarget,val viewport:WbRect,val board:WbRect,val tray:WbRect,val w:Int,val h:Int)
    private var key:Key?=null;private var pixels:IntArray?=null;private var stamp=0L;private var count=0
    fun reset(){key=null;pixels=null;stamp=0L;count=0}
    fun offer(target:WbLiveTarget,viewport:WbRect,board:WbRect,tray:WbRect,bubble:WbRect,
        w:Int,h:Int,rgb:IntArray,at:Long):Boolean{
        if(w !in 160..768||h !in 160..768||rgb.size!=w*h||at<=0||
            !viewport.contains(board)||!viewport.contains(tray)||board.overlaps(bubble)||tray.overlaps(bubble)){reset();return false}
        val nextKey=Key(target,viewport,board,tray,w,h)
        fun sample(r:WbRect,out:MutableList<Int>){
            val x0=(((r.left-viewport.left)/viewport.width)*w).roundToInt().coerceIn(0,w)
            val x1=(((r.right-viewport.left)/viewport.width)*w).roundToInt().coerceIn(0,w)
            val y0=(((r.top-viewport.top)/viewport.height)*h).roundToInt().coerceIn(0,h)
            val y1=(((r.bottom-viewport.top)/viewport.height)*h).roundToInt().coerceIn(0,h)
            val step=maxOf(1,minOf(w,h)/96)
            for(y in y0 until y1 step step)for(x in x0 until x1 step step)out.add(rgb[y*w+x])
        }
        val buf=ArrayList<Int>();sample(board,buf);sample(tray,buf);val next=buf.toIntArray()
        val prev=pixels
        val compatible=key==nextKey&&prev!=null&&prev.size==next.size&&at-stamp in 100L..3500L&&next.isNotEmpty()
        var changed=0;var sum=0L
        if(compatible&&prev!=null)for(i in next.indices){
            val a=prev[i];val b=next[i]
            val d=maxOf(abs((a shr 16 and 255)-(b shr 16 and 255)),abs((a shr 8 and 255)-(b shr 8 and 255)),abs((a and 255)-(b and 255)))
            sum+=d;if(d>18)changed++
        }
        val stable=compatible&&sum.toDouble()/next.size<=3.0&&changed<=next.size*.025
        count=if(stable)(count+1).coerceAtMost(10)else 1
        key=nextKey;pixels=next;stamp=at
        return stable&&count>=2
    }
}
