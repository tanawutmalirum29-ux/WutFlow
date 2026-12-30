package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Small optical reference for one solved preview. Measure the shaft BEHIND
 * the cue and the incoming white line in FRONT, away from the collision.
 * Always resample at the original screen coordinates: re-centring on the
 * newly detected ball would turn one pixel of rim noise into a rotation.
 * No screenshot, estimated endpoint or WP line is a reference for aiming.
 */
internal class PoolAim(image:Pixels,table:Bounds,cue:Ball,angle:Double,until:V) {
    private val width=image.w
    private val height=image.h
    private val start=GuideInk.pixel(table,cue.p)
    private val axis=V.direction(angle)
    private val radius=cue.radius*table.h
    private val step=maxOf(2,(radius*.4).roundToInt())
    private val reach=(minOf((until-cue.p).length()*table.h-2*radius,table.h*1.5)/step).toInt()
    private val back=(30*radius/step).toInt()
    private val samples=DoubleArray(back+maxOf(0,reach)+1) { i ->
        val distance=(i-back)*step
        if (abs(distance)<3*radius) Double.NaN else centre(image,distance)
    }

    // Transverse centre of a thin white or wood-coloured stroke. Reject
    // broad patches (e.g. a rail, a menu or a disk) and clipped sections.
    private fun centre(f:Pixels,distance:Int):Double {
        val x=start.x+distance*axis.x
        val y=start.y+distance*axis.y
        val span=maxOf(4.0,radius*.8+abs(distance)*.03).roundToInt()
        if (x<span || y<span || x>=width-span-1 || y>=height-span-1) return Double.NaN
        var sum=0
        var weight=0
        var count=0
        var left=-span-1
        var right=span+1
        for (j in -span..span) {
            val c=f[(x-j*axis.y).roundToInt(),(y+j*axis.x).roundToInt()]
            val r=c shr 16
            val g=c shr 8 and 255
            val b=c and 255
            // A recorded cyan overlay can tint the white core. Its two
            // dark outlines are independent of WP's coloured strokes.
            if (distance>0 && maxOf(r,g,b)<85) {
                if (count==0) left=j else { right=j; break }
            }
            val strength=when {
                distance>0 && r>95 && minOf(g,b)>180 -> minOf(g,b)-150
                distance<0 && r>100 && r>g+14 && g>b+12 -> r-b
                else -> continue
            }
            if (abs(j)==span) return Double.NaN
            count++
            sum+=j*strength
            weight+=strength
        }
        if (distance>0) {
            if (left< -span || right>span || right-left>radius || count==0) return Double.NaN
            return (left+right)*.5
        }
        return if (count in 2..radius.roundToInt()) sum.toDouble()/weight else Double.NaN
    }

    /** Insufficient common stroke leaves the strict geometry checks in force. */
    fun stationary(image:Pixels):Boolean {
        if (width!=image.w || height!=image.h) return false
        var common=0
        var available=0
        var shift=0.0
        var length=0.0
        for (i in samples.indices) {
            val old=samples[i]
            if (!old.isFinite()) continue
            available++
            val distance=(i-back)*step
            val next=centre(image,distance)
            if (!next.isFinite()) continue
            common++
            // Both sides rotate together, but move in opposite directions.
            // Limit the leverage of isolated interference from a painted line.
            shift+=(next-old).coerceIn(-2.0,2.0)*if (distance<0) -1 else 1
            length+=abs(distance)
        }
        if (common*step<6*radius || common<8 || common*2<available) return false
        // Mean lateral noise floor in pixels and angular tolerance in
        // radians. Compare to the solved stroke, so slow turns accumulate.
        return abs(shift)<=maxOf(.14*common,.0012*length)
    }
}
