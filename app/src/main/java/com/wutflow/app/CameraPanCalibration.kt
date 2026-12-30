package com.wutflow.app

import kotlin.math.hypot
import kotlin.math.roundToInt

/** RAM-only calibration, seeded for a device that coasts after release.
 * Both vectors are in analysis-frame pixels. Never learn from an Android
 * success callback, a predicted position, or unverified motion. */
internal class CameraPanCalibration(private val initialGain:Double=FIRST_GAIN) {
    val lawn = CameraLawn.Memory()
    private val gains=ArrayDeque<Double>()
    val gain:Double get()=if(gains.isEmpty())initialGain else {
        val sorted=gains.sorted()
        val mid=sorted.size/2
        val median=if(sorted.size%2==0)(sorted[mid-1]+sorted[mid])/2 else sorted[mid]
        // A newly observed overshoot should shorten the very next leg.
        maxOf(median,gains.last())
    }
    fun observe(request:OverlayPoint,motion:ScreenPan,glide:Boolean=false) {
        val length=hypot(request.x.toDouble(),request.y.toDouble())
        if(length<24 || motion.score<.48 || !WheatSearch.aligned(request,motion,glide))return
        val ratio=(request.x.toDouble()*motion.dx+request.y.toDouble()*motion.dy)/(length*length)
        if(!ratio.isFinite() || ratio !in .65..(if(glide) CameraGlide.MAX_GAIN else 1.80))return
        // Short/long drags and different screen sizes share a dimensionless
        // ratio. Recent verified observations adapt to the current device.
        gains.addLast(ratio)
        if(gains.size>11)gains.removeFirst()
    }
    companion object {
        // Two 720p recordings coasted 2.87x and 3.35x including the drag.
        // Until the first verified shift, budget for the larger response.
        const val FIRST_GAIN = 3.5
        internal fun evidenceBounded(proposed:OverlayPoint,normal:OverlayPoint,upperGain:Double,
                                     overlap:ScreenCameraMotion.PanOverlap):OverlayPoint {
            val minimum=hypot(normal.x.toDouble(),normal.y.toDouble())
            return (20 downTo 1).asSequence().map{n->
                OverlayPoint((proposed.x*n/20.0).roundToInt(),(proposed.y*n/20.0).roundToInt())
            }.firstOrNull{d->
                hypot(d.x.toDouble(),d.y.toDouble())>=minimum &&
                    overlap.supports((d.x*upperGain).roundToInt(),(d.y*upperGain).roundToInt())
            }?:normal
        }

        fun command(dx:Double,dy:Double,width:Int,height:Int,gain:Double,reach:Double,length:Double=1.0):OverlayPoint {
            val response = gain.coerceAtLeast(1.0)
            val x = dx/response
            val y = dy/response
            // A radial cap also bounds horizontal and diagonal flicks on a
            // wide screen. Limit the predicted view shift to 38% of height.
            val limit = minOf(width,height) * minOf(reach,.17,.38/response)
            val factor = maxOf(1.0,hypot(x,y)/limit)
            return OverlayPoint((x*length/factor).roundToInt(),(y*length/factor).roundToInt())
        }
    }
}
