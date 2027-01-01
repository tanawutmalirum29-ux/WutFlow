package com.wutflow.app.block.control

/** Candidate-only evidence gate: two independently captured stable states with
 * matching board and slots. Unknown is never treated as empty. Not a source
 * of gesture permission, no effect on the signed Auto gate. */
internal class WbResearchFrameGate {
    private var previous:WbLiveFrame?=null
    var scoreStable=false
        private set
    fun reset(){previous=null;scoreStable=false}
    fun accept(frame:WbLiveFrame,nowMs:Long):Boolean{
        if(!frame.usable(nowMs)||frame.masks()==null){reset();return false}
        val old=previous
        previous=frame
        val matched=old!=null && old.target==frame.target && old.profileId==frame.profileId &&
            old.rotationToUpright==frame.rotationToUpright && old.board==frame.board &&
            old.masks()==frame.masks() && frame.capturedAtMs-old.capturedAtMs in 100L..3500L
        scoreStable=matched&&frame.scoreContext&&frame.scoreHash!=null&&old?.scoreHash==frame.scoreHash
        return matched
    }
}
