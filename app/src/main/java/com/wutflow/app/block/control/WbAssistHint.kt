package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect

/** One first-step advisory overlay, bound to the current real read-only frame.
 * Destinations are occupied mask cells, not a rectangular bounding box. */
internal data class WbAssistHint(val target:WbLiveTarget,val frameStampMs:Long,val slot:Int,
    val cells:List<WbRect>,val source:WbRect,val emptyFinish:Boolean){
    companion object {
        fun from(frame:WbLiveFrame,action:WbControlAction,emptyFinish:Boolean):WbAssistHint?{
            val board=frame.boardBounds?:return null
            val piece=frame.slots.getOrNull(action.slot) as? WbObservedSlot.Piece?:return null
            val shape=WbControlShape.parse(piece.mask)?:return null
            if(action.x !in 0..8-shape.width||action.y !in 0..8-shape.height||frame.rotationToUpright !in 0..3)return null
            fun unrotate(x:Double,y:Double)=when(frame.rotationToUpright){0->x to y;1->y to 1-x;2->1-x to 1-y;else->1-y to x}
            val cells=shape.cells.map{(x,y)->
                val l=(action.x+x)/8.0;val t=(action.y+y)/8.0
                val a=unrotate(l,t);val b=unrotate(l+1.0/8,t+1.0/8)
                board.within(WbRect(minOf(a.first,b.first),minOf(a.second,b.second),maxOf(a.first,b.first),maxOf(a.second,b.second)))
            }
            if(cells.any{!board.contains(it)}||!frame.target.geometry.viewport.contains(piece.bounds))return null
            return WbAssistHint(frame.target,frame.capturedAtMs,action.slot,cells,piece.bounds,emptyFinish)
        }
    }
}
