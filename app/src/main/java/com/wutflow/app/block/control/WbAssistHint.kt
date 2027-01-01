package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect

/** Each ghost and tray highlight shares a visible order number and slot. */
internal data class WbAssistPlacement(val order:Int,val slot:Int,val cells:List<WbRect>,val source:WbRect)

/** Read-only ghost bound to a fresh verified frame. Only a prefix of the
 * proven sequence can be shown together: all its footprints must be empty
 * on the current board and disjoint, even if an earlier clear would free
 * more cells. Order is still mandatory to preserve the planned combo. */
internal data class WbAssistHint(val target:WbLiveTarget,val frameStampMs:Long,val slot:Int,
    val cells:List<WbRect>,val source:WbRect,val emptyFinish:Boolean,
    val placements:List<WbAssistPlacement> = listOf(WbAssistPlacement(1,slot,cells,source)),
    val remainingSteps:Int=placements.size){
    companion object {
        private fun placement(frame:WbLiveFrame,action:WbControlAction,order:Int):WbAssistPlacement?{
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
            return WbAssistPlacement(order,action.slot,cells,piece.bounds)
        }
        fun from(frame:WbLiveFrame,action:WbControlAction,emptyFinish:Boolean):WbAssistHint?{
            val p=placement(frame,action,1)?:return null
            return WbAssistHint(frame.target,frame.capturedAtMs,p.slot,p.cells,p.source,emptyFinish,listOf(p),1)
        }
        fun fromPlan(frame:WbLiveFrame,sequence:List<WbControlAction>,firstOrder:Int=1):WbAssistHint?{
            val initial=frame.board?:return null
            val masks=frame.masks()?:return null
            val slots=masks.mapIndexedNotNull{i,m->m?.let{i}}.toSet()
            if(sequence.isEmpty()||sequence.size!=slots.size||sequence.map{it.slot}.toSet()!=slots||
                firstOrder<1||firstOrder+sequence.size-1>3)return null
            var simulated=initial
            var reserved=initial
            var canShow=true
            val visible=mutableListOf<WbAssistPlacement>()
            for((i,action) in sequence.withIndex()){
                val shape=masks.getOrNull(action.slot)?.let(WbControlShape::parse)?:return null
                val checked=WbControlRule.apply(simulated,shape,action.x,action.y)?:return null
                if(checked.board!=action.expectedBoard)return null
                val footprint=shape.cells.fold(0L){bits,(x,y)->bits or (1L shl ((action.y+y)*8+action.x+x))}
                // Never show an overlapping or clear-dependent ghost. Once a
                // step requires a clear, stop the displayed prefix; the later
                // positions will be shown after the actual board is verified.
                if(canShow && reserved and footprint==0L){
                    visible+=placement(frame,action,firstOrder+i)?:return null
                    reserved=reserved or footprint
                }else canShow=false
                simulated=checked.board
            }
            val first=visible.firstOrNull()?:return null
            return WbAssistHint(frame.target,frame.capturedAtMs,first.slot,first.cells,first.source,simulated==0L,visible,sequence.size)
        }
    }
}
