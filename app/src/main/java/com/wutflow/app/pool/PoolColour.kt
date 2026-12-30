package com.wutflow.app.pool

import kotlin.math.abs

/** Local fallback for an ambiguous white number patch on glossy blue cloth.
 * L1 centroids and white rim support from reviewed WP training clips only.
 * Never creates a detection, fills a missing colour or changes the cue. */
internal object PoolColour {
    private val centres=intArrayOf(0xe5a316,0x4070b8,0xd81926,0x56328c,0xd4702c,0x2a8e3c,0x642214)
    fun solid(r:Int,g:Int,b:Int,edge:Double):Int? {
        // The gap between maximum solid and minimum stripe remains unknown.
        if (edge>.102) return null
        var first=Int.MAX_VALUE
        var second=Int.MAX_VALUE
        var number=0
        for ((i,c) in centres.withIndex()) {
            val d=abs(r-(c shr 16))+abs(g-(c shr 8 and 255))+abs(b-(c and 255))
            if (d<first) { second=first; first=d; number=i+1 }
            else if (d<second) second=d
        }
        return number.takeIf { first<=55 && second-first>=35 }
    }
}
