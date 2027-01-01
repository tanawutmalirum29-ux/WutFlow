package com.wutflow.app.block.simulator

/**
 * Candidate scoring policy, not an assertion of the game's exact HUD score.
 * Reviewed clips support 1,2,6,12,20 line factors and combo multipliers,
 * but reset timing/base score can differ by game version. Rank plans under
 * representative starting combo levels with a provisional three-nonclear
 * reset. No score OCR or speculative HUD score is reported.
 */
data class WbComboPolicy(val strength:Int=4) {
    init { require(strength in 0..16) }

    /** Sequence of line counts, in placement order. Never ranks an incomplete
     * plan above a complete legal one; caller separately prioritizes all-clear. */
    fun utility(lineCounts:List<Int>):Long {
        var sum=0L
        // Unknown current combo: evaluate representative neutral, 5 and 10
        // contexts rather than pretending to read a live combo number.
        for(initial in listOf(-1,4,9)) {
            var combo=initial
            var gap=0
            var score=0L
            for(lines in lineCounts) {
                if(lines>0) {
                    combo=(combo+lines).coerceAtMost(24)
                    gap=0
                    val factor=if(lines==1)1 else lines*(lines-1)
                    val base=if(combo<5)2 else if(combo<10)3 else 4
                    score+=base.toLong()*(combo+1)*factor
                } else {
                    gap++
                    if(gap>=3)combo=-1
                }
            }
            // A late clear leaves more room to sustain the chain in the
            // next tray; this is a preference, not a proven reset rule.
            if(combo>=0 && lineCounts.any{it>0}) score+=(3-gap)*2L
            sum+=score
        }
        return (sum/3*strength).coerceAtMost(600L)
    }
}
