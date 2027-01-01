package com.wutflow.app.block.control

/**
 * Keep the numbered plan across the user's actual, correctly followed
 * placements. Exact board AND tray comparison is required on a *fresh*
 * stable frame, then the controller independently replays the suffix.
 * If the player deviates or a new tray arrives, discard and replan.
 * Never shares a plan with Auto and never grants gesture authority.
 */
internal class WbAssistPlanMemory {
    data class Retained(val decision:WbPlanDecision.Ready,val firstOrder:Int)
    private data class Snapshot(val target:WbLiveTarget,val profile:String,val rotation:Int,val board:Long,
        val masks:List<String?>,val decision:WbPlanDecision.Ready,val firstOrder:Int)
    private var stored:Snapshot?=null
    fun reset(){stored=null}
    fun remember(frame:WbLiveFrame,decision:WbPlanDecision.Ready,order:Int=1){
        val board=frame.board?:return reset()
        val masks=frame.masks()?:return reset()
        stored=Snapshot(frame.target,frame.profileId,frame.rotationToUpright,board,masks,decision,order)
    }
    fun resolve(frame:WbLiveFrame):Retained?{
        val s=stored?:return null
        val masks=frame.masks()
        if(frame.target!=s.target||frame.profileId!=s.profile||frame.rotationToUpright!=s.rotation||masks==null){
            reset();return null
        }
        var board=s.board
        val remaining=s.masks.toMutableList()
        val sequence=s.decision.sequence
        for(k in 0 until sequence.size){
            if(frame.board==board&&masks==remaining){
                val suffix=s.decision.copy(sequence=sequence.drop(k))
                return Retained(suffix,s.firstOrder+k).also{remember(frame,suffix,it.firstOrder)}
            }
            val step=sequence[k]
            remaining[step.slot]=null
            board=step.expectedBoard
        }
        reset();return null
    }
}
