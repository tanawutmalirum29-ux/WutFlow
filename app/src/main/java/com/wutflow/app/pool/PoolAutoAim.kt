package com.wutflow.app.pool

import kotlin.math.*

internal data class LabDrag(val from:V,val to:V)
internal sealed interface AimStep {
    data object Wait:AimStep
    data object Locked:AimStep
    data object Abort:AimStep
    data class Turn(val path:LabDrag):AimStep
}

/** The command is a bounded arc on the visible cloth. Infer both the sign
 * and gain of the device's response from the next settled reading. */
internal class PoolAutoAim {
    companion object {
        const val TOLERANCE=.2
        fun error(target:Double,actual:Double)=Math.IEEEremainder(target-actual,360.0)
        fun resolved(range:Double,height:Int)=height>=260 && range*height*tan(Math.toRadians(TOLERANCE))>=.5
    }
    private var gain=1.0
    private var pending:Pair<Double,Double>?=null
    private var quiet=0
    private var stalled=0
    private var moves=0
    private var prior:Double?=null

    fun read(d:Detection,route:LabRoute)=read(d,route.angle,d.balls.indexOfFirst { it.number==route.ball })

    fun read(d:Detection,angle:Double,target:Int):AimStep {
        val actual=d.ui.aimAngle?.takeIf { it in 0.0..360.0 } ?: return AimStep.Abort
        val cue=d.known.singleOrNull { it.id==0 } ?: return AimStep.Abort
        val change=prior?.let { abs(error(actual,it)) }
        prior=actual
        if (change==null || change>.12) { quiet=0;return AimStep.Wait }
        val diff=error(angle,actual)
        if (abs(diff)<=TOLERANCE) {
            val ghost=d.ui.contact ?: return AimStep.Wait
            if (!resolved((ghost-cue.p).length(),d.table.h) ||
                abs(error((ghost-cue.p).degrees(),actual))>.25 ||
                d.ui.cueAngle?.let { abs(error(it,actual))>2.0 }==true ||
                target<0 || PoolFocus.direction(d)?.target!=target) return AimStep.Abort
            return if (++quiet>=3) AimStep.Locked else AimStep.Wait
        }
        quiet=0
        pending?.let { (before,command) ->
            val response=error(actual,before)
            if (abs(response)<.06) {
                if (++stalled>=2) return AimStep.Abort
            } else {
                val ratio=response/command
                if (abs(ratio) !in .05..8.0) return AimStep.Abort
                gain=if (gain*ratio<=0) ratio else .35*gain+.65*ratio
                stalled=0
            }
        }
        if (++moves>20) return AimStep.Abort
        val turn=(diff*.85/gain).coerceIn(-24.0,24.0)
        val b=d.table
        fun valid(p:V)=minOf(p.x,2-p.x,p.y,1-p.y)>.09 &&
            d.balls.none { (it.center-p).length()<it.radius*2 }
        // Prefer the axis behind the cue and a long lever for fine turns.
        for (radius in listOf(.72,.51,.35,.23)) for (shift in listOf(180,0,90,-90,135,-135,45,-45)) {
            val from=cue.p+V.direction(actual+shift)*radius
            val to=cue.p+V.direction(actual+shift+turn)*radius
            if ((to-from).length()*b.h<.5 || (0..8).any { !valid(from+(to-from)*(it/8.0)) }) continue
            pending=actual to turn
            prior=null
            return AimStep.Turn(LabDrag(GuideInk.pixel(b,from),GuideInk.pixel(b,to)))
        }
        return AimStep.Abort
    }
}
