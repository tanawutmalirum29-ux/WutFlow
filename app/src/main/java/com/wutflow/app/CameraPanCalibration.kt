package com.wutflow.app

import kotlin.math.hypot
import kotlin.math.roundToInt

/** RAM-only calibration, seeded by the median of 21 measured farm drags.
 * Both vectors are in analysis-frame pixels. Never learn from an Android
 * success callback, a predicted position, or unverified motion. */
internal class CameraPanCalibration(private val initialGain:Double=1.12) {
    private val gains=ArrayDeque<Double>()
    val gain:Double get()=if(gains.isEmpty())initialGain else {
        val sorted=gains.sorted()
        val mid=sorted.size/2
        if(sorted.size%2==0)(sorted[mid-1]+sorted[mid])/2 else sorted[mid]
    }
    fun observe(request:OverlayPoint,motion:ScreenPan) {
        val length=hypot(request.x.toDouble(),request.y.toDouble())
        if(length<24 || motion.score<.48 || !WheatSearch.aligned(request,motion))return
        val ratio=(request.x.toDouble()*motion.dx+request.y.toDouble()*motion.dy)/(length*length)
        if(!ratio.isFinite() || ratio !in .65..1.40)return
        // Short/long drags and different screen sizes share a dimensionless
        // ratio. Recent verified observations adapt to the current device.
        gains.addLast(ratio)
        if(gains.size>11)gains.removeFirst()
    }
    companion object {
        fun command(dx:Double,dy:Double,width:Int,height:Int,gain:Double,reach:Double,length:Double=1.0):OverlayPoint {
            val x=dx/gain;val y=dy/gain
            val factor=maxOf(1.0,kotlin.math.abs(x)/(width*reach),kotlin.math.abs(y)/(height*reach))
            return OverlayPoint((x*length/factor).roundToInt(),(y*length/factor).roundToInt())
        }
    }
}
