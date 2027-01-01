package com.wutflow.app.pool

import kotlin.math.*

/** The same optical evidence must support a wider ring fit and a retry.
 * A remembered rim, a shaft alone or an inconsistent branch cannot do so. */
internal fun Detection.measuredNormal(target:Int):V? {
    if (!positionsOnly || ui.aimOnly || ui.placing || ui.prohibited!=null) return null
    val guide=ui.guide ?: return null
    val angle=ui.aimAngle?.takeIf { it in .0..360.0 } ?: return null
    val shaft=ui.cueAngle ?: return null
    if (guide.target!=target || ui.contact!=guide.centre || abs(PoolAutoAim.error(shaft,angle))>2.0) return null
    val cue=balls.singleOrNull { it.number==0 && it.confidence>=.74 && !it.remembered } ?: return null
    val ball=balls.getOrNull(target)?.takeUnless { it.remembered || it.number==0 } ?: return null
    val white=FirstWhiteContact(target,guide.centre,guide.cueExit,guide.objectExit)
    return with(PoolPhysics) { white.normal(ball.center,ball.radius+cue.radius,V.direction(angle)) }
}

internal data class LabDrag(val from:V,val to:V,val retry:Int=0,val hold:Int=retry,val sweep:PracticeSweep?=null) {
    fun duration(screen:LabScreen):Long {
        val travel=sweep?.points?.zipWithNext()?.sumOf { (a,b) -> (screen.project(b)-screen.project(a)).length() }
            ?: (screen.project(to)-screen.project(from)).length()
        return when {
            from==to -> 65L
            hold>0 -> 160L+40L*hold
            else -> (90+190*travel/screen.sh).toLong().coerceAtMost(160L)
        }
    }
}
/** A touch-down in the practice editor can pick up a disk. A clear
 * geometric path is insufficient if a disk was missed by vision. */
internal class AimPatch(private val pixels:Pixels,private val felt:(Int)->Boolean) {
    fun clear(from:V,table:Bounds):Boolean {
        val x=from.x.roundToInt()
        val y=from.y.roundToInt()
        val r=max(3,(table.h*.012).roundToInt())
        if (x-r<0 || y-r<0 || x+r>=pixels.w || y+r>=pixels.h || !felt(pixels[x,y])) return false
        val step=max(1,r/6)
        var count=0
        var other=0
        for (dy in -r..r step step) for (dx in -r..r step step) {
            if (dx*dx+dy*dy>r*r) continue
            count++
            if (!felt(pixels[x+dx,y+dy])) other++
        }
        return other*20<=count
    }
}
internal sealed interface AimStep {
    data object Wait:AimStep
    data object Locked:AimStep
    data object Abort:AimStep
    data class Turn(val path:LabDrag):AimStep
}

/** The command is a bounded arc on the visible cloth. Infer both the sign
 * and gain of the device's response from the next settled reading. */
internal class PoolAutoAim(private val profile:PoolSwipeMemory?=null) {
    companion object {
        const val TOLERANCE=.2
        const val FINE_STEP=.05
        // The editor's finger pickup hit area is not the visible disk.
        // Real practice clip: starts 3.2, 3.9 and 4.2 ball radii away
        // still picked up the nearest blue, yellow and red balls.
        // Reserve 5.5 radii plus capture-pixel uncertainty for every
        // known/uncertain disk; scale with table height on any device.
        private const val EDITOR_PICKUP_RADII=5.5
        private fun pickupClearance(ball:Reading,table:Bounds)=
            max(ball.radius,.0295)*EDITOR_PICKUP_RADII+3.0/table.h

        // One short chord on exposed cloth. No held pointer, learned
        // response or follow-up gesture without a fresh visible line.
        fun reveal(d:Detection,patch:AimPatch):LabDrag? {
            val cue=d.balls.singleOrNull { it.number==0 && !it.remembered && it.confidence>=.74 } ?: return null
            val shaft=d.ui.cueAngle ?: return null
            val meter=d.ui.meter ?: return null
            val inward=(V(1.0,.5)-cue.center).degrees()
            val gap=error(inward,shaft)
            val step=abs(gap).coerceIn(14.0,55.0).withSign(gap)
            val table=d.table
            for (radius in listOf(.24,.31,.21)) for (offset in listOf(0,45,-45,90,-90,135,-135,180)) {
                fun point(turn:Double)=GuideInk.pixel(table,cue.center+V.direction(inward+offset+turn)*radius)
                val drag=LabDrag(point(-step/2),point(step/2))
                if (!listOf(drag.from,drag.to).all { p ->
                    p.x>max(table.l,meter.r)+.07*table.h && p.x<table.r-.07*table.h &&
                        p.y>table.t+.07*table.h && p.y<table.b-.07*table.h
                }) continue
                if (clearTurn(d,drag,patch,practice=true) && clearTurn(d,drag,practice=false) &&
                    patch.clear((drag.from+drag.to)*.5,table) && patch.clear(drag.to,table)) return drag
            }
            return null
        }

        fun clearTurn(d:Detection,drag:LabDrag,patch:AimPatch?=null,practice:Boolean=d.positionsOnly,unrestrictedDrill:Boolean=false):Boolean {
            val b=d.table
            if (b.h<=0 || b.w<=0 || d.ui.placing || d.balls.isEmpty()) return false
            val from=b.point(drag.from.x,drag.from.y)
            val to=b.point(drag.to.x,drag.to.y)
            val chord=to-from
            val square=chord dot chord
            if (square<=0) return false
            // User-controlled rotation training: a touch can start on a ball.
            // Still keep gestures on the table and outside control windows.
            if (unrestrictedDrill) return true
            // Reserve an extra pickup margin at pointer-down, including
            // unnumbered, uncertain and briefly occluded balls.
            for (ball in d.balls) {
                val offset=ball.center-from
                if (practice) {
                    // The editor picks a ball only on pointer-down. Crossing
                    // one later, or lifting over it, does not change the drag.
                    if (offset.length()<=pickupClearance(ball,b)) return false
                    continue
                }
                val fraction=((offset dot chord)/square).coerceIn(.0,1.0)
                if ((offset-chord*fraction).length()<=2*ball.radius) return false
            }
            return patch?.clear(drag.from,b)!=false
        }
        fun error(target:Double,actual:Double)=Math.IEEEremainder(target-actual,360.0)
        fun resolved(range:Double,height:Int)=height>=260 && range*height*tan(Math.toRadians(TOLERANCE))>=.5
        // A half-pixel error is larger on short cuts. Require an
        // independently observed contact and test the wider angle in play.
        fun shortRange(range:Double,height:Int)=height>=260 && range*height>=60
        fun uncertainty(range:Double,height:Int,pixels:Double=.5)=max(TOLERANCE,Math.toDegrees(atan2(pixels,range*height)))
    }
    private data class Swipe(val before:Double,val turn:Double,val lane:Int,val hold:Int,val supported:Boolean,
                             val at:Long,val gap:Double,val parts:Int=1,val commanded:Double=.0,val observed:Double=.0,
                             val firstGain:Double?=null) {
        fun consistent(ratio:Double)=firstGain==null || firstGain*ratio>=0
    }
    private var gain=profile?.gain() ?: profile?.initialDrillGain()
    @Volatile private var pending:Swipe?=null
    val sensitivity get()=gain
    var fromMemory=gain!=null
        private set
    private var quiet=0
    private var stalled=0
    private val attempted=mutableListOf<V>()
    val retries get()=stalled
    var moves=0
        private set
    val command get()=pending?.turn
    var unresponsive=false
        private set
    private var prior:Double?=null

    // Optical feedback after UP must correspond to the last move only.
    fun continued(part:PracticeSweep) {
        val p=pending ?: return
        val moved=error(part.before,p.before)
        val ratio=moved/p.turn
        pending=p.copy(before=part.before,turn=part.turn,parts=p.parts+1,
            commanded=p.commanded+p.turn,observed=p.observed+moved,
            firstGain=p.firstGain ?: ratio,
            supported=p.supported && part.index==p.parts && abs(ratio) in .01..2.0 && p.consistent(ratio))
    }

    fun resetLock() {
        prior=null
        quiet=0
    }

    fun unchanged(angle:Double)=pending?.let {
        abs(error(angle,it.before))<if (abs(it.turn)>=6) .3 else .06
    }==true

    fun read(d:Detection,route:LabRoute)=read(d,route.angle,d.balls.indexOfFirst { it.number==route.ball },route.kick)

    fun read(d:Detection,angle:Double,target:Int,kick:Int?=null,shortCut:Boolean=false,
             delivered:Boolean=false,patch:AimPatch?=null,practice:Boolean=d.positionsOnly,at:Long=0,resetAngle:Boolean=false,
             recoverOversteer:Boolean=false,ballDrill:Boolean=false,unrestrictedDrill:Boolean=false,centreQueue:Boolean=false,sharedAssist:Boolean=false,
             fineCorrection:Boolean=false,onResponse:((Double,Boolean,Double,Double)->Unit)?=null):AimStep {
        val actual=d.ui.aimAngle?.takeIf { it in 0.0..360.0 } ?: return AimStep.Abort
        val cue=d.balls.singleOrNull { it.number==0 && it.confidence>=.74 } ?: return AimStep.Abort
        val change=prior?.let { abs(error(actual,it)) }
        prior=actual
        if (change==null || change>.12) { quiet=0;return AimStep.Wait }
        val diff=error(angle,actual)
        val supported=d.ui.cueAngle?.let { abs(error(it,actual))<=2.0 }==true
        pending?.let { swipe ->
            pending=null
            val response=error(actual,swipe.before)
            val ratio=response/swipe.turn
            // Even the final correction has a measured response. Learn
            // only after Android success and two agreeing optical frames.
            val silent=abs(response)<(if (abs(swipe.turn)>=6) .3 else .06) ||
                abs(ratio)<.05 && abs(response)<=TOLERANCE
            // All intermediate segments contribute to ONE measurement.
            // Summing signed deltas avoids aliasing when crossing 0 degrees.
            val command=swipe.commanded+swipe.turn
            val observed=swipe.observed+response
            val coherent=swipe.parts==1 || (abs(response)<=.35 ||
                abs(response-swipe.turn*(swipe.observed/swipe.commanded))<=max(.35,abs(response)*.35))
            val plausible=abs(ratio) in .01..8.0
            val learn=delivered && coherent && swipe.consistent(ratio) && (!recoverOversteer || plausible) &&
                (!silent || swipe.parts>1 && abs(diff)<=TOLERANCE) &&
                supported && swipe.supported && !d.ui.aimOnly && !d.ui.placing && d.ui.prohibited==null &&
                profile?.record(swipe.lane,command,observed,swipe.hold,swipe.parts,swipe.gap,diff,at-swipe.at)==true
            onResponse?.invoke(response,learn,command,observed)
            if (silent && abs(diff)>TOLERANCE) {
                if (++stalled>=(if (d.positionsOnly) 4 else 2)) {
                    unresponsive=true
                    return AimStep.Abort
                }
            } else if (!silent && abs(diff)>TOLERANCE) {
                if (!plausible || recoverOversteer && !swipe.consistent(ratio)) {
                    if (!recoverOversteer) return AimStep.Abort
                    // A tiny final segment can receive the delayed response
                    // to an earlier segment. Do not train on that ratio, and
                    // do not terminate a continuous practice session. Discard
                    // the uncertain gain and reacquire the actual angle before
                    // a fresh, bounded probe; the normal move cap still applies.
                    gain=null
                    fromMemory=false
                    stalled=0
                    attempted.clear()
                    resetLock()
                    return AimStep.Wait
                }
                val old=gain
                // A new device setting takes precedence over stored history.
                gain=if (old==null || old*ratio<=0 || fromMemory && abs(ratio/old-1)>.45) ratio
                    else .35*old+.65*ratio
                fromMemory=false
                stalled=0
                attempted.clear()
            }
        }
        // The requested accuracy is a goal. A failed simulation can call
        // for finer corrections while fresh readings keep getting closer.
        val refine=fineCorrection && practice && supported && stalled==0 &&
            d.ui.manualAimRest() && !d.ui.aimOnly && d.ui.prohibited==null &&
            abs(diff) in FINE_STEP..TOLERANCE
        if (abs(diff)<=TOLERANCE && !refine) {
            if (d.ui.aimOnly || d.ui.prohibited!=null && !centreQueue) { resetLock();return AimStep.Wait }
            pending=null
            stalled=0
            attempted.clear()
            if (target !in d.balls.indices || d.ui.cueAngle?.let { abs(error(it,actual))>2.0 }==true)
                return AimStep.Abort
            // The drill can turn away to prepare a new repetition. This
            // lock is only an angle and cannot be used to fire a shot.
            if (resetAngle && practice && supported)
                return if (++quiet>=3) AimStep.Locked else AimStep.Wait
            // Rotation-only queued centre practice may aim towards a
            // visible disk behind another disk. A confirmed independent
            // cue and measured centre heading suffice; no pot is claimed.
            if(centreQueue && ballDrill && practice && supported && d.positionsOnly) {
                val selected=d.balls[target]
                val ray=selected.center-cue.center
                if(!selected.remembered && selected.number!=0 &&
                    ray.length()>=max(2.0/d.table.h,.65*(cue.radius+selected.radius)) &&
                    abs(error(ray.degrees(),actual))<=TOLERANCE)
                    return if(++quiet>=3) AimStep.Locked else AimStep.Wait
            }
            val focus=PoolFocus.direction(d) ?: return AimStep.Abort
            if (kick!=null) {
                // A kick has no painted object exit on its first leg.
                // Require an unobstructed, resolved white shaft to the
                // named rail, plus a matching ring or independent stick.
                val rim=focus.path.last()
                val side=when(kick) { 0->rim.x; 1->2-rim.x; 2->rim.y; 3->1-rim.y; else->return AimStep.Abort }
                val ring=d.ui.contact
                val reach=(rim-cue.center).length()
                val corroborated=sharedAssist && supported && d.positionsOnly && ring!=null &&
                    reach*d.table.h>=2 && (rim-ring).length()<=cue.radius*.35
                if (focus.end!="LIMIT" || d.ui.guide!=null || abs(side-cue.radius)>.003 ||
                    d.pockets.any { (it-rim).length()<.10 } ||
                    !resolved(reach,d.table.h) && !corroborated) return AimStep.Abort
                if (ring==null && d.ui.cueAngle==null) { quiet=0;return AimStep.Wait }
                if (ring!=null && (rim-ring).length()>cue.radius*.7) return AimStep.Abort
            } else {
                val ghost=d.ui.contact
                if(ghost==null) {
                    // Real round 46: target near the cushion, long white
                    // shaft and independent cue visible, ghost ring reading
                    // dropped. For centre-only rotation, not a pocket shot,
                    // confirm by the observed heading and unambiguous ray.
                    val selected=d.balls[target]
                    val delta=selected.center-cue.center
                    val reach=delta.length()-cue.radius-selected.radius
                    fun edge(p:V)=minOf(p.x,2-p.x,p.y,1-p.y)
                    val nearEdge=edge(selected.center)<=2*selected.radius || edge(cue.center)<=2*cue.radius
                    val heading=(delta.degrees()+360)%360
                    if (ballDrill && practice && supported && d.positionsOnly && nearEdge &&
                        !selected.remembered && selected.number!=0 && focus.target==target && focus.end=="BALL" &&
                        resolved(reach,d.table.h) && abs(error(heading,actual))<=.45)
                        return if(++quiet>=3) AimStep.Locked else AimStep.Wait
                    quiet=0
                    return AimStep.Wait
                }
                val ray=ghost-cue.center
                val guide=d.ui.guide
                val inRange=if (ballDrill && practice && supported)
                    AimDrill.ballRange(ray.length(),d.table.h,cue.radius) else shortRange(ray.length(),d.table.h)
                // Below the old 60 px cutoff, require the independently
                // measured shaft, contact and object branch. A short ray
                // can point half a pixel away from the observed heading.
                val shortGuide=(sharedAssist || practice && shortCut) && supported && ray.length()*d.table.h>=2 &&
                    guide?.objectExit!=null && !d.balls[target].remembered
                val confirmedContact=shortCut && d.positionsOnly && (inRange || shortGuide) &&
                    guide?.target==target && (guide.centre-ghost).length()*d.table.h<=1.0 &&
                    (guide.objectExit!=null || d.ui.cueAngle!=null)
                // Touching centres have a real heading, but a co-located
                // ghost is too short for a ray angle. Only a positively
                // identified game-painted target and independent stick can
                // attest a centre-only drill lock, never a pocket shot.
                val selected=d.balls[target]
                val centreRay=selected.center-cue.center
                if(ballDrill && practice && supported && d.positionsOnly && ray.length()*d.table.h<2.0 &&
                    guide?.target==target && !selected.remembered && centreRay.length()>=.65*(cue.radius+selected.radius) &&
                    (guide.centre-ghost).length()*d.table.h<=1.0 &&
                    abs(error(centreRay.degrees(),actual))<=.45)
                    return if(++quiet>=3) AimStep.Locked else AimStep.Wait
                // The resting cue centre and the live ring are fitted on
                // different frames. One pixel of transverse quantisation
                // can exceed .25° even on a 210 px line. This checks the
                // ring only, never the angle-to-goal or the final forecast.
                val rayError=if (shortGuide && confirmedContact) {
                    val pixels=if (sharedAssist && !ballDrill && d.measuredNormal(target)!=null) 1.25 else .5
                    uncertainty(ray.length(),d.table.h,pixels).coerceIn(.25,2.0)
                } else .25
                if (!resolved(ray.length(),d.table.h) && !confirmedContact ||
                    abs(error(ray.degrees(),actual))>rayError || focus.target!=target) return AimStep.Abort
            }
            return if (++quiet>=3) AimStep.Locked else AimStep.Wait
        }
        quiet=0
        if (moves>=28) return AimStep.Abort
        val sensitivity=gain ?: 1.0
        // Start with a probe. On a slow table a 24° command can yield
        // only 3–7°. Use a longer chord while far from the target, then
        // taper back to small feedback corrections near the final angle.
        val limit=when {
            gain==null || stalled!=0 -> 24.0
            practice && abs(diff)>12 -> 56.0
            abs(diff)>22 && abs(sensitivity)<.55 -> 56.0
            abs(diff)>12 && abs(sensitivity) in .1.. .4 -> 56.0
            abs(sensitivity)<.4 -> 42.0
            else -> 24.0
        }
        val precise=practice && fromMemory && stalled==0 && profile?.precise(sensitivity)==true
        val fraction=when {
            precise -> .997
            gain==null || stalled!=0 || abs(diff)<=2.0 -> .85
            profile!=null && !fromMemory && abs(diff)<=6.0 -> .97
            else -> .94
        }
        val request=(diff*fraction/sensitivity).coerceIn(-limit,limit)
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
        fun inside(p:V)=minOf(p.x,2-p.x,p.y,1-p.y)>(if(unrestrictedDrill) .025 else .09)
        // A completed Android gesture need not move the in-game cue.
        // Try a different clear patch and lever after a silent response.
        val radii=if (practice && retry==0 && abs(diff)>8) listOf(.31,.23,.16,.42,.51,.72) else when (retry) {
            1 -> listOf(.51,.35,.72,.23)
            3 -> listOf(.35,.51,.72,.23)
            else -> listOf(.72,.51,.35,.23)
        }
        val availableRadii=if(unrestrictedDrill) radii+listOf(.11,.075) else radii
        val shifts=if (retry==0) listOf(180,0,90,-90,135,-135,45,-45)
            else listOf(180,0,135,-135,45,-45,90,-90)
        // Reuse a successful lever and direction only if the current
        // geometry still permits its touch-down. Retries must move off it.
        fun lane(radius:Double,shift:Int)=(radius*100).roundToInt()*1000+shift+180
        val paths=availableRadii.flatMap { radius -> shifts.map { shift -> radius to shift } }
        val ordered=if (retry==0 && profile!=null) paths.sortedByDescending { (r,s) ->
            profile.rank(lane(r,s),diff)
        } else paths
        val fineSweep=unrestrictedDrill || sharedAssist || refine
        for ((radius,shift) in ordered) {
            val id=lane(radius,shift)
            val laneGain=if((unrestrictedDrill || sharedAssist) && practice && fromMemory && moves==0 && retry==0)
                profile?.drillLaneGain(id,diff) else null
            val normalTurn=if(laneGain!=null) (turn*sensitivity/laneGain).coerceIn(-limit,limit) else turn
            val wideGain=if((ballDrill && unrestrictedDrill || sharedAssist) && practice && fromMemory && moves==0 && retry==0 && abs(diff)>=85)
                profile?.longDrillGain(id) else null
            val candidateTurn=wideGain?.let{(diff*.94/it).coerceIn(-72.0,72.0)} ?: normalTurn
            val from=cue.center+V.direction(actual+shift)*radius
            val to=cue.center+V.direction(actual+shift+candidateTurn)*radius
            // Keep the projected stroke under the accessibility service's
            // 40% screen-height bound, even for a long, slow correction.
            if (!inside(from) || !practice && !inside(to)) continue
            if (retry>0 && attempted.any { (from-it).length()<.16 }) continue
            val hold=if (retry==0) profile?.hold(id) ?: 0 else retry
            val drag=if (practice) {
                val preciseGain=(laneGain ?: sensitivity).takeIf { precise && (laneGain==null || abs(laneGain/sensitivity-1)<=.015) }
                val sweep=PracticeSweep.make(d,cue.center,angle,actual,candidateTurn,actual+shift,radius,
                    expected=preciseGain,fineDrill=fineSweep,wideGain=wideGain)
                    ?: if(wideGain!=null)PracticeSweep.make(d,cue.center,angle,actual,normalTurn,actual+shift,radius,
                        expected=preciseGain,fineDrill=fineSweep) ?: continue else continue
                sweep.drag(retry,hold)
            } else LabDrag(GuideInk.pixel(b,from),GuideInk.pixel(b,to),retry,hold)
            val minimum=if(fineSweep && abs(candidateTurn)<=1.5) .12 else .5
            if ((drag.to-drag.from).length() !in minimum..b.b*.38) continue
            if (!clearTurn(d,drag,patch,practice,unrestrictedDrill)) continue
            attempted+=from
            moves++
            val sentTurn=drag.sweep?.turn ?: candidateTurn
            if(wideGain!=null && abs(sentTurn)>56.0)gain=wideGain else if(laneGain!=null) gain=laneGain
            pending=Swipe(actual,sentTurn,id,hold,supported && !d.ui.aimOnly,at,diff)
            prior=null
            return AimStep.Turn(drag)
        }
        if (retry>0) unresponsive=true
        return AimStep.Abort
    }
}
