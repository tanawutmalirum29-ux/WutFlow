package com.wutflow.app.pool

import kotlin.math.roundToInt

/** On timed tables only a shrinking green arc on the LEFT authorises input.
 * A frozen green arc also occurs while the balls are rolling. A white
 * flash, an orange clock and an unreadable profile are all non-playing. */
internal class PoolTurnGuard {
    enum class Signal { LEFT, STILL, RIGHT, UNKNOWN }
    private var started:Long?=null
    private var previous=0
    private var drops=0
    private var moved:Long?=null
    private var last:Long?=null
    private var lastGreen=0
    @Volatile var signal=Signal.UNKNOWN
        private set
    var remaining=0
        private set

    fun elapsed(at:Long)=started?.let { at-it } ?: 0L
    fun begin(at:Long) { if (started==null) started=at }
    fun expired(at:Long)=elapsed(at)>=24_000L

    // Follow the perimeter from twelve o'clock, counterclockwise. Express
    // offsets in cloth heights so the HUD follows the capture resolution.
    private fun arc(image:Pixels,b:Bounds,left:Boolean):Int {
        if (b.h<260) return 0
        val scale=b.h/390.0
        val cx=(b.l+b.r)*.5+(if (left) -91 else 91)*scale
        val cy=b.t-88.5*scale
        fun green(x:Int,y:Int):Boolean {
            if (x !in 0 until image.w || y !in 0 until image.h) return false
            val c=image[x,y]
            val g=c shr 8 and 255
            return g>=170 && g>(c shr 16)+90 && g>(c and 255)+90
        }
        var seen=0
        var end=0
        val tolerance=(2*scale).roundToInt()
        val outside=(8*scale).roundToInt()
        for (i in 0 until 244) {
            val edge=(i+30)/61
            val along=(i+30)%61-30
            val dx=when(edge) { 1 -> -30; 2 -> along; 3 -> 30; else -> -along }
            val dy=when(edge) { 1 -> along; 2 -> 30; 3 -> -along; else -> -30 }
            val x=(cx+dx*scale).roundToInt()
            val y=(cy+dy*scale).roundToInt()
            val nx=if (edge%2==1) dx/30 else 0
            val ny=if (edge%2==0) dy/30 else 0
            // Reject solid green banners and the interior of the avatar.
            if (green(x+outside*nx,y+outside*ny)) continue
            if ((-tolerance..tolerance).any { green(x+it*nx,y+it*ny) }) {
                seen++
                if (i<238) end=i+1 // rounded cap can spill across twelve
            }
        }
        // A partially covered right timer is enough to veto. The left
        // must be a contiguous arc starting at the top, past the corner.
        if (!left) return seen
        return if (seen>=50 && seen*10>=end*9) seen else 0
    }

    fun observe(image:Pixels,table:Bounds?,at:Long):Signal {
        val right=table!=null && arc(image,table,false)>=34
        val left=if (right || table==null) 0 else arc(image,table,true)
        // A new full arc after the orange countdown can be visible even
        // if the opponent's entire profile was hidden by a banner.
        if (right || lastGreen>0 && left>lastGreen+24) started=null
        if (left>0) lastGreen=left
        val delta=previous-left
        if (delta<=0 && moved?.let { at-it>800 }==true) {
            drops=0
            moved=null
        }
        if (left==0 || previous==0 || delta !in -3..12 || last?.let { at-it !in 1..500 }==true) {
            drops=0
            moved=null
            previous=left
        } else if (delta>0) {
            previous=left
            drops++
            moved=at
        }
        last=at
        remaining=left
        signal=when {
            right -> Signal.RIGHT
            left==0 -> Signal.UNKNOWN
            drops<2 -> Signal.STILL
            else -> Signal.LEFT
        }
        return signal
    }
}
