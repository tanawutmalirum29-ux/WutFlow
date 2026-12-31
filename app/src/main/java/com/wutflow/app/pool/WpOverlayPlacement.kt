package com.wutflow.app.pool

import com.wutflow.app.OverlayBounds
import com.wutflow.app.OverlayPoint
import com.wutflow.app.OverlayPosition
import kotlin.math.abs

/** Physical left/right anchors: independent of RTL, old saved preferences
 * and changes to the width of the status group. */
internal object WpOverlayPlacement {
    val shotStart=OverlayPosition(0f,0f)
    val monitorStart=OverlayPosition(1f,0f)

    data class Box(val left:Int,val top:Int,val right:Int,val bottom:Int) {
        fun intersects(other:Box)=left<other.right && right>other.left &&
            top<other.bottom && bottom>other.top
    }

    /** Preserve a freely moved control unless it overlaps. First try a
     * horizontal displacement at the same height; only use another row
     * when there is physically no legal same-row location. */
    fun avoid(bounds:OverlayBounds,width:Int,height:Int,point:OverlayPoint,
              obstacles:List<Box>,gap:Int):OverlayPoint {
        val start=bounds.clamp(point.x,point.y)
        val max=bounds.clamp(Int.MAX_VALUE,Int.MAX_VALUE)
        fun legal(p:OverlayPoint)=p.x in 0..max.x && p.y in 0..max.y &&
            obstacles.none { Box(p.x,p.y,p.x+width,p.y+height).intersects(it) }
        if(legal(start))return start
        val xs=(listOf(0,max.x,start.x)+obstacles.flatMap{listOf(it.left-width-gap,it.right+gap,it.left-width,it.right)})
            .filter{it in 0..max.x}.distinct()
        val same=xs.map{OverlayPoint(it,start.y)}.filter(::legal).minByOrNull{abs(it.x-start.x)}
        if(same!=null)return same
        val ys=(listOf(0,max.y,start.y)+obstacles.flatMap{listOf(it.top-height-gap,it.bottom+gap,it.top-height,it.bottom)})
            .filter{it in 0..max.y}.distinct()
        return ys.flatMap{y->xs.map{x->OverlayPoint(x,y)}}.filter(::legal)
            .minByOrNull{abs(it.x-start.x)+abs(it.y-start.y)} ?: start
    }
}
