package com.wutflow.app.pool

import kotlin.math.*

internal data class LabDrag(val from:V,val to:V,val retry:Int=0)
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
        // A half-pixel error is larger on short cuts. Require an
        // independently observed contact and test the wider angle in play.
        fun shortRange(range:Double,height:Int)=height>=260 && range*height>=60
        fun uncertainty(range:Double,height:Int)=max(TOLERANCE,Math.toDegrees(atan2(.5,range*height)))
    }
    private var gain:Double?=null
    private var pending:Pair<Double,Double>?=null
    private var quiet=0
    private var stalled=0
    private val attempted=mutableListOf<V>()
    val retries get()=stalled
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

    fun read(d:Detection,route:LabRoute)=read(d,route.angle,d.balls.indexOfFirst { it.number==route.ball },route.kick)

    fun read(d:Detection,angle:Double,target:Int,kick:Int?=null,shortCut:Boolean=false):AimStep {
        val actual=d.ui.aimAngle?.takeIf { it in 0.0..360.0 } ?: return AimStep.Abort
        val cue=d.balls.singleOrNull { it.number==0 && it.confidence>=.74 } ?: return AimStep.Abort
        val change=prior?.let { abs(error(actual,it)) }
        prior=actual
        if (change==null || change>.12) { quiet=0;return AimStep.Wait }
        val diff=error(angle,actual)
        if (abs(diff)<=TOLERANCE) {
            if (d.ui.aimOnly || d.ui.prohibited!=null) { resetLock();return AimStep.Wait }
            pending=null
            stalled=0
            attempted.clear()
            if (target !in d.balls.indices || d.ui.cueAngle?.let { abs(error(it,actual))>2.0 }==true)
                return AimStep.Abort
            val focus=PoolFocus.direction(d) ?: return AimStep.Abort
            if (kick!=null) {
                // A kick has no painted object exit on its first leg.
                // Require an unobstructed, resolved white shaft to the
                // named rail, plus a matching ring or independent stick.
                val rim=focus.path.last()
                val side=when(kick) { 0->rim.x; 1->2-rim.x; 2->rim.y; 3->1-rim.y; else->return AimStep.Abort }
                if (focus.end!="LIMIT" || d.ui.guide!=null || abs(side-cue.radius)>.003 ||
                    d.pockets.any { (it-rim).length()<.10 } ||
                    !resolved((rim-cue.center).length(),d.table.h)) return AimStep.Abort
                val ring=d.ui.contact
                if (ring==null && d.ui.cueAngle==null) { quiet=0;return AimStep.Wait }
                if (ring!=null && (rim-ring).length()>cue.radius*.7) return AimStep.Abort
            } else {
                val ghost=d.ui.contact ?: run { quiet=0;return AimStep.Wait }
                val ray=ghost-cue.center
                val guide=d.ui.guide
                val supported=shortCut && d.positionsOnly && shortRange(ray.length(),d.table.h) &&
                    guide?.target==target && (guide.centre-ghost).length()*d.table.h<=1.0 &&
                    (guide.objectExit!=null || d.ui.cueAngle!=null)
                if (!resolved(ray.length(),d.table.h) && !supported ||
                    abs(error(ray.degrees(),actual))>.25 || focus.target!=target) return AimStep.Abort
            }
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
                val maxAttempts=if (d.positionsOnly) 4 else 2
                if (++stalled>=maxAttempts) {
                    unresponsive=true
                    return AimStep.Abort
                }
            } else {
                if (abs(ratio) !in .01..8.0) return AimStep.Abort
                val old=gain
                gain=if (old==null || old*ratio<=0) ratio else .35*old+.65*ratio
                stalled=0
                attempted.clear()
            }
        }
        if (moves>=28) return AimStep.Abort
        val sensitivity=gain ?: 1.0
        // Start with a probe. On a slow table a 24° command can yield
        // only 3–7°. Use a longer chord while far from the target, then
        // taper back to small feedback corrections near the final angle.
        val limit=when {
            gain==null || stalled!=0 -> 24.0
            abs(diff)>22 && abs(sensitivity)<.55 -> 56.0
            abs(sensitivity)<.4 -> 42.0
            else -> 24.0
        }
        val request=(diff*.85/sensitivity).coerceIn(-limit,limit)
        // A fine first correction can be shorter than the input dead zone.
        // Escalate only after a settled, unchanged reading.
        val retry=if (d.positionsOnly) stalled else 0
        val turn=when {
            retry>0 && abs(diff)<2.0 -> max(abs(request),min(6.0,2.0*retry)).withSign(request)
            retry>0 -> max(abs(request),min(24.0,6.0*retry)).withSign(request)
            stalled==1 && abs(request)<6 -> 6.0.withSign(request)
            else -> request
        }
        val b=d.table
        fun inside(p:V)=minOf(p.x,2-p.x,p.y,1-p.y)>.09
        // A completed Android gesture need not move the in-game cue.
        // Try a different clear patch and lever after a silent response.
        val radii=when (retry) {
            1 -> listOf(.51,.35,.72,.23)
            3 -> listOf(.35,.51,.72,.23)
            else -> listOf(.72,.51,.35,.23)
        }
        val shifts=if (retry==0) listOf(180,0,90,-90,135,-135,45,-45)
            else listOf(180,0,135,-135,45,-45,90,-90)
        for (radius in radii) for (shift in shifts) {
            val from=cue.center+V.direction(actual+shift)*radius
            val to=cue.center+V.direction(actual+shift+turn)*radius
            // Keep the projected stroke under the accessibility service's
            // 40% screen-height bound, even for a long, slow correction.
            if (!inside(from) || !inside(to)) continue
            if (retry>0 && attempted.any { (from-it).length()<.16 }) continue
            val drag=LabDrag(GuideInk.pixel(b,from),GuideInk.pixel(b,to),retry)
            if ((drag.to-drag.from).length() !in .5..b.b*.38) continue
            // Check the entire chord, including the space between samples.
            val chord=to-from
            if (d.balls.any {
                val offset=it.center-from
                val fraction=((offset dot chord)/(chord dot chord)).coerceIn(0.0,1.0)
                (offset-chord*fraction).length()<it.radius*2
            }) continue
            attempted+=from
            moves++
            pending=actual to turn
            prior=null
            return AimStep.Turn(drag)
        }
        if (retry>0) unresponsive=true
        return AimStep.Abort
    }
}
