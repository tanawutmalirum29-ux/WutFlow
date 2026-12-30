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
    private var gain:Double?=null
    private var pending:Pair<Double,Double>?=null
    private var quiet=0
    private var stalled=0
    var moves=0
        private set
    val command get()=pending?.second
    var unresponsive=false
        private set
    private var prior:Double?=null

    fun resetLock() {
        prior=null
        quiet=0
    }

    fun unchanged(angle:Double)=pending?.let { abs(error(angle,it.first))<.06 }==true

    fun read(d:Detection,route:LabRoute)=read(d,route.angle,d.balls.indexOfFirst { it.number==route.ball })

    fun read(d:Detection,angle:Double,target:Int):AimStep {
        val actual=d.ui.aimAngle?.takeIf { it in 0.0..360.0 } ?: return AimStep.Abort
        val cue=d.known.singleOrNull { it.id==0 } ?: return AimStep.Abort
        val change=prior?.let { abs(error(actual,it)) }
        prior=actual
        if (change==null || change>.12) { quiet=0;return AimStep.Wait }
        val diff=error(angle,actual)
        if (abs(diff)<=TOLERANCE) {
            if (d.ui.prohibited!=null) { resetLock();return AimStep.Wait }
            pending=null
            val ghost=d.ui.contact ?: run { quiet=0;return AimStep.Wait }
            if (!resolved((ghost-cue.p).length(),d.table.h) ||
                abs(error((ghost-cue.p).degrees(),actual))>.25 ||
                d.ui.cueAngle?.let { abs(error(it,actual))>2.0 }==true ||
                target<0 || PoolFocus.direction(d)?.target!=target) return AimStep.Abort
            return if (++quiet>=3) AimStep.Locked else AimStep.Wait
        }
        quiet=0
        pending?.let { (before,command) ->
            val response=error(actual,before)
            pending=null
            val ratio=response/command
            // A low-sensitivity table may turn less than 5% of the swipe.
            // Trust a settled change above the optical noise floor, not
            // a tiny ratio caused by jitter on a long drag.
            if (abs(response)<.06 || abs(ratio)<.05 && abs(response)<=TOLERANCE) {
                if (++stalled>=2) {
                    unresponsive=true
                    return AimStep.Abort
                }
            } else {
                if (abs(ratio) !in .01..8.0) return AimStep.Abort
                val old=gain
                gain=if (old==null || old*ratio<=0) ratio else .35*old+.65*ratio
                stalled=0
            }
        }
        if (++moves>20) return AimStep.Abort
        val sensitivity=gain ?: 1.0
        val limit=if (abs(sensitivity)<.2) 42.0 else 24.0
        val request=(diff*.85/sensitivity).coerceIn(-limit,limit)
        // A fine first correction can be shorter than the input dead zone.
        // Probe once with a visible stroke, then require an actual response.
        val turn=if (stalled==1 && abs(request)<6) 6.0.withSign(request) else request
        val b=d.table
        fun valid(p:V)=minOf(p.x,2-p.x,p.y,1-p.y)>.09 &&
            d.balls.none { (it.center-p).length()<it.radius*2 }
        // Prefer the axis behind the cue and a long lever for fine turns.
        for (radius in listOf(.72,.51,.35,.23)) for (shift in listOf(180,0,90,-90,135,-135,45,-45)) {
            val from=cue.p+V.direction(actual+shift)*radius
            val to=cue.p+V.direction(actual+shift+turn)*radius
            // Keep the projected stroke under the accessibility service's
            // 40% screen-height bound, even for a long, slow correction.
            val length=(to-from).length()*b.h
            if (length !in .5..b.b*.38 || (0..8).any { !valid(from+(to-from)*(it/8.0)) }) continue
            pending=actual to turn
            prior=null
            return AimStep.Turn(LabDrag(GuideInk.pixel(b,from),GuideInk.pixel(b,to)))
        }
        return AimStep.Abort
    }
}
