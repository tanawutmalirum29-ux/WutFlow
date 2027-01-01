package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
import kotlin.math.abs

/**
 * Composited frames are used only as a small motion sentinel while the
 * already-verified read-only ghost is visible. They must never enter vision,
 * the solver, evidence, or any gesture authority. An identical hint is
 * allowed to remain visible until motion or a bounded clean-refresh interval.
 */
internal class WbAssistMotionWatch {
    companion object {
        const val POLL_MS=240L
        const val MAX_WATCH_MS=3500L
        const val FIRST_POLL_MS=80L
    }
    private var key:String?=null
    private var startedAt=0L
    private var regions:List<WbRect> = emptyList()
    private var reference:IntArray?=null
    fun begin(key:String,at:Long,board:WbRect,tray:WbRect){
        if(at<=0||!board.valid||!tray.valid){reset();return}
        this.key=key;startedAt=at;regions=listOf(board,tray);reference=null
    }
    fun reset(){key=null;startedAt=0;regions=emptyList();reference=null}
    fun canWatch(key:String,now:Long)=this.key==key&&now-startedAt in 0 until MAX_WATCH_MS
    /** Returns true only to CONTINUE the sentinel, not to authorize any
     * position. Fail closed to a fresh clean capture on invalid/moved pixels. */
    fun unchanged(key:String,now:Long,w:Int,h:Int,rgb:IntArray):Boolean{
        if(!canWatch(key,now)||w<32||h<32||rgb.size!=w*h){reset();return false}
        val values=ArrayList<Int>()
        for((index,r) in regions.withIndex()){
            val nx=32
            val ny=if(index==0)32 else 12
            for(y in 0 until ny)for(x in 0 until nx){
                val px=((r.left+r.width*(x+.5)/nx)*w).toInt().coerceIn(0,w-1)
                val py=((r.top+r.height*(y+.5)/ny)*h).toInt().coerceIn(0,h-1)
                values.add(rgb[py*w+px])
            }
        }
        val sample=values.toIntArray()
        val old=reference
        if(old==null){reference=sample;return true}
        if(old.size!=sample.size){reset();return false}
        var changed=0;var total=0L
        for(i in old.indices){
            val a=old[i];val b=sample[i]
            val d=maxOf(abs((a shr 16 and 255)-(b shr 16 and 255)),abs((a shr 8 and 255)-(b shr 8 and 255)),abs((a and 255)-(b and 255)))
            total+=d;if(d>22)changed++
        }
        // Compare against the first composited sample, not consecutive
        // samples, so slow changes cannot accumulate indefinitely.
        if(changed>=5||total>sample.size*2L){reset();return false}
        return true
    }
}
