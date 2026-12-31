package com.wutflow.app.pool

import kotlin.math.*

/** Positions are in table heights (2 x 1) so distances and angles are isotropic.
 * The wire format normalizes x by 2. Angles increase clockwise, +y down. */
internal data class V(val x: Double, val y: Double) {
    operator fun plus(b: V) = V(x+b.x, y+b.y)
    operator fun minus(b: V) = V(x-b.x, y-b.y)
    operator fun times(k: Double) = V(x*k, y*k)
    infix fun dot(b: V) = x*b.x + y*b.y
    fun length() = hypot(x,y)
    fun unit(magnitude:Double=length()) = if (magnitude < 1e-10) ZERO else this * (1/magnitude)
    fun normal() = V(-y,x)
    fun degrees() = Math.toDegrees(atan2(y,x))
    companion object {
        val ZERO = V(0.0,0.0)
        fun direction(degrees: Double) = Math.toRadians(degrees).let { V(cos(it),sin(it)) }
    }
}

internal data class Ball(val id: Int, val p: V, val radius: Double = .025)
/** A display-only constraint from the actual game guide at the first
 * verified cue collision. Never changes power, input, or later impacts. */
internal data class FirstWhiteContact(val target:Int,val ghost:V,val cueExit:V?,val objectExit:V?)
internal data class Shot(val angle: Double, val power: Double, val spin: V = V.ZERO)
internal data class Coefficients(
    val speed: Double = 2.1, val drag: Double = .59, val cushion: Double = .78,
    val restitution: Double = .91, val spin: Double = .095
) {
    fun values() = listOf(speed,drag,cushion,restitution,spin)
    init {
        require(speed in 1.0..3.0 && drag in .25..1.2 && cushion in .5..1.0 &&
            restitution in .65..1.0 && spin in .0..0.25)
    }
}
/** Per-shot measurements, deliberately outside the signed model. */
internal data class MeasuredLaunch(val speed:Double,val samples:Int,val drag:Double?=null) {
    init {
        require(speed>0 && speed<=10 && samples>=3)
        require(drag==null || drag>0 && drag<=10)
    }
}
internal data class Sample(val ms: Int, val id: Int, val p: V, val v: V)
internal enum class Impact { BALL, CUSHION, POCKET }
internal data class Event(
    val ms: Int, val kind: Impact, val id: Int, val other: Int, val contact: V,
    val incoming: V, val outgoing: V
)
internal data class Trace(
    val path: List<Sample>, val events: List<Event>, val end: List<Ball>,
    val potted: Set<Int>, val duration: Int, val stopped: Boolean
)

internal object PoolPhysics {
    // Already rolling disks on the reviewed WP cloth only. This drag
    // does not describe an initial slide, collision or rebound.
    const val ROLL_DRAG=.086
    // A 7 Hz capture can have a late frame. The displacement, cadence
    // and full trajectory residual checks still apply independently.
    const val ROLL_GAP_MS=240
    // WP recessed cloth only. At speed 1.45 the 2/7 slip transition
    // takes ~0.20 s. The old, shorter slide overestimated follow on
    // close cuts. Keep the signed model and measured roll drag separate.
    private const val SLIDE_DRAG=2.1
    // On the recessed table the recorded speed is an interval average.
    // Straight runs around the 50% calibration reached pure roll near 1.07
    // table heights/s, versus 1.016 from the uncorrected average. The
    // shorter cuts also show less rotation built up before first contact.
    private const val CENTRE_SLIDE_DRAG=1.65
    private const val RELEASE_OFFSET=.078
    // On the full gauge the first two clear frames measure an interval
    // (~4.67 heights/s), not the initial speed (~5.26). Limit the added
    // speed and never reduce a faster reading. Both the live preview and
    // the frozen forecast use the same pre-existing calibration.
    private const val FULL_RELEASE=5.26
    private const val FULL_CORRECTION=.59
    private const val FULL_SLIDE_DRAG=1.67
    private const val FULL_RAIL_NORMAL=.88
    private const val FULL_RAIL_TANGENT=.85
    // Even a cut during launch leaves a visible tangent segment before
    // follow resumes. The launch fit would erase most of this segment.
    private const val CONTACT_SLIDE_DRAG=1.1
    // Ratios of settled velocities across isolated rail contacts. These
    // include the slip after the bounce, so apply them only once.
    const val RAIL_NORMAL=.46
    const val RAIL_TANGENT=.94
    // Three resolved cue-ball rail rebounds in the real 0.14.13 development
    // recording: normal ratios .539/.482/.483; tangential .861/.654.
    // Keep these separate from signed launch physics and other ball classes.
    const val CUE_ROLL_RAIL_NORMAL=.49
    const val CUE_ROLL_RAIL_TANGENT=.76
    const val SLOW_CUE_LIMIT=.46
    // Direct cue banks on the recessed cloth in WP 0.15.14. Tracking
    // between rails gave a tangential ratio of ~.99 at grazing incidence
    // and a normal ratio of ~.65 near the end of the launch slide.
    private const val FAST_TANGENT=.98
    private const val EARLY_NORMAL=.65
    // On an oblique direct bank the first 100–150 ms follow a steeper
    // path than the settled roll. These are impact ratios, not the
    // settled ratios applied to the rest of the path.
    private const val IMPACT_NORMAL=.90
    private const val IMPACT_TANGENT=.80

    private fun ramp(x:Double):Double {
        val t=x.coerceIn(0.0,1.0)
        return t*t*(3-2*t)
    }

    // The first sliding bank retains the most tangent on a diagonal.
    // At shallow entry the stored rotation carries more of the glide as
    // launch slip wears off. Fade back to the earlier fit off full gauge.
    private fun driveTangent(incidence:Double,ms:Int,weight:Double):Double {
        val span=RAIL_TANGENT-FULL_RAIL_TANGENT
        val nominal=FULL_RAIL_TANGENT+ramp((.8-incidence)/.3)*span
        val diagonal=FULL_RAIL_TANGENT+ramp((.80-incidence)/.18)*span
        val skim=FULL_RAIL_TANGENT+.03*ramp((250.0-ms)/160)
        val direct=diagonal+ramp((.62-incidence)/.12)*(skim-diagonal)
        // A very early impact still carries launch slip along the rail.
        return nominal+weight*(direct-nominal+.04*ramp((100.0-ms)/30))
    }

    // In isolated slow cue rebounds the measured tangential ratio was
    // .928–.953 at normal fractions .54–.66. Blend toward the cloth
    // ratio for glancing rolls. Keep square, quick and higher learned
    // responses intact. Evaluate at impact, not at the start of a run.
    private fun cueTangent(base:Double,speed:Double,incidence:Double):Double {
        val blend=ramp((.90-incidence)/.20)*ramp((SLOW_CUE_LIMIT-speed)/.08)
        return base+max(0.0,RAIL_TANGENT-base)*blend
    }

    private data class Bank(val velocity:V,val weight:Double,val slide:Double=0.0)

    /** In the repeated three-quarter power runs the diagonal fell
     * steeply at impact, then flattened during slip. The following bank
     * shed more normal speed across opposite rails than across adjacent
     * rails. Carry that fit only through uninterrupted, rolling returns. */
    private fun diagonalBank(v:V,n:V,edge:Int,events:List<Event>,ms:Int,
                             phase:Double,fast:Double,previous:Double):Bank? {
        val across=-(v dot n)
        val tangent=n.normal()
        val along=v dot tangent
        if (events.isEmpty()) {
            val incidence=across/v.length()
            val weight=fast*ramp((incidence-.68)/.10)*ramp((.96-incidence)/.12)*
                ramp((phase-.12)/.22)*ramp((.90-phase)/.20)
            if (weight<=0) return null
            return Bank(n*(across*.87)+tangent*(along*.78),weight)
        }
        val weight=previous*ramp((v.length()-SLOW_CUE_LIMIT)/.25)
        if (weight<=0) return null
        val second=events.size==1
        val adjacent=(events.last().other<2)!=(edge<2)
        val normal=when {
            !second -> CUE_ROLL_RAIL_NORMAL
            adjacent -> .53
            else -> RAIL_NORMAL
        }
        val parallel=if (second) .86 else RAIL_TANGENT
        // A close third bank also shows a brief, steeper departure.
        val slide=if (second) weight else weight*ramp((550.0-(ms-events.last().ms))/200)
        return Bank(n*(across*normal)+tangent*(along*parallel),weight,slide)
    }

    /** Direct centre banks only, through at most one adjacent cushion.
     * The light, medium and fast weights select measured release bands. */
    private fun cueBank(v:V,n:V,edge:Int,events:List<Event>,release:Double,
                        travel:Double,radius:Double,rolling:Boolean,
                        medium:Double,light:Double,fast:Double,ms:Int):Bank? {
        val normal=-(v dot n)
        val tangent=n.normal()
        val along=v dot tangent
        if (events.isNotEmpty()) {
            val first=events.singleOrNull() ?: return null
            if (!rolling || first.kind!=Impact.CUSHION || first.id!=0 || (first.other<2)==(edge<2)) return null
            // On the adjacent rail the measured ratios (~.48, .72)
            // agree with the cue-specific roll fit. Fade in with the
            // incoming normal component, up to the observed .82.
            // Closely spaced contacts (170–550 ms at half power)
            // retain more motion along the second rail. Keep the cloth
            // tangent here, fading back to the isolated response. At
            // three-quarter power only the closest pair still shows it.
            val gap=ms-first.ms
            val quick=medium*ramp((900.0-gap)/350)+fast*ramp((550.0-gap)/550)
            val weight=(1-quick)*ramp((normal-SLOW_CUE_LIMIT)/(.82-SLOW_CUE_LIMIT))
            return Bank(n*(normal*CUE_ROLL_RAIL_NORMAL)+tangent*(along*CUE_ROLL_RAIL_TANGENT),weight)
        }
        // Launch slide ends after 2v/(7a) at speed 5v/7. Smooth each
        // side of that transition over two ball diameters. A single
        // tick crossing the transition must not flip the entire path.
        val slide=release*release*(12.0/49)/SLIDE_DRAG
        val offset=(travel-slide)/(4*radius)
        val early=(1-light)*ramp(1-offset)*ramp((normal-SLOW_CUE_LIMIT)/.5)
        // The bank-to-ball run also resolves the initial, steeper
        // rebound around 0.52 heights/s normal speed. Blend earlier
        // without changing the final rolling ratio or grazing banks.
        val oblique=if (rolling)
            medium*ramp((normal-SLOW_CUE_LIMIT)/.095)*ramp(abs(along)/SLOW_CUE_LIMIT) else .0
        val grazing=ramp((abs(along)-SLOW_CUE_LIMIT)/.5)*(1-oblique)
        // Square returns at 30% retain ~.49 of the normal velocity.
        // At 50% the square and oblique runs resolve different normal
        // ratios (~.475 and .53). Leave grazing contacts unchanged.
        val incidence=normal/v.length()
        val across=light*(CUE_ROLL_RAIL_NORMAL-RAIL_NORMAL)+medium*(
            .015*ramp((incidence-.94)/.05)+.07*ramp((incidence-.38)/.10)*ramp((.66-incidence)/.16))
        val rebound=n*(normal*(RAIL_NORMAL+across+early*(EARLY_NORMAL-RAIL_NORMAL-across)))+
            tangent*(along*(RAIL_TANGENT+grazing*(FAST_TANGENT-RAIL_TANGENT)))
        val weight=ramp(1+offset)*max(light,ramp((release*5/7-SLOW_CUE_LIMIT)/.5))
        return Bank(rebound,weight,oblique*weight)
    }

    data class Position(val ms:Int,val p:V)
    data class Roll(val velocity:V,val drag:Double=ROLL_DRAG) {
        val speed=velocity.length()
        val distance=speed*speed/(2*drag)
        val displacement=velocity.unit()*distance
    }

    /** Fit p(t) = p(0) + axis * (v*t - a*t²/2) over real frame times,
     * with t=0 at the newest position. Neither aim nor future endpoint
     * participates in the estimate. */
    fun freeRoll(points:List<Position>,radius:Double,height:Int,drag:Double=ROLL_DRAG):Roll? {
        if(drag !in ExpertKind.DRAG.low..ExpertKind.DRAG.high)return null
        if (points.size<8 || points.last().ms-points.first().ms !in 560..1100) return null
        if ((points.last().p-points.first().p).length()<2*radius) return null
        val t=DoubleArray(points.size) { (points[it].ms-points.last().ms)/1000.0 }
        val mean=t.average()
        var sum=V.ZERO
        var covariance=V.ZERO
        var variance=0.0
        var correction=0.0
        for (i in points.indices) {
            if (i>0 && points[i].ms-points[i-1].ms !in 10..ROLL_GAP_MS) return null
            val dt=t[i]-mean
            sum+=points[i].p
            covariance+=points[i].p*dt
            variance+=dt*dt
            correction+=dt*t[i]*t[i]*drag*.5
        }
        val axis=covariance.unit()
        val speed=(covariance.length()+correction)/variance
        if (speed<.08 || speed-t.first()*drag>SLOW_CUE_LIMIT || axis==V.ZERO) return null
        fun shift(i:Int)=t[i]*(speed-.5*drag*t[i])
        val origin=(sum-axis*t.indices.sumOf(::shift))*(1.0/points.size)
        if (points.indices.any { (points[it].p-origin-axis*shift(it)).length()>max(.006,3.5/height) }) return null
        return Roll(axis*speed,drag)
    }

    /** Continue an already observed rolling ball. The caller supplies
     * normal and tangential rebound ratios. Slow-roll drag is separate,
     * never substituted for the initial sliding/launch model. Reject paths
     * near pockets, corners or another disk rather than invent a stop. */
    data class RollPath(val points:List<V>,val rails:List<Int>,val distance:Double,
                        val tangents:List<Double> = emptyList())
    fun rollPath(from:V,radius:Double,roll:Roll,cushion:Double,holes:List<V>,
                 others:List<Ball>,margin:Double,tangent:Double=1.0,recessedCue:Boolean=false):RollPath? {
        if (holes.size!=6 || cushion !in .25..1.0 || tangent !in .25..1.0 || radius<=0 || roll.speed<=0) return null
        var p=from
        var v=roll.velocity
        var total=0.0
        val points=mutableListOf(p)
        val rails=mutableListOf<Int>()
        val tangents=mutableListOf<Double>()
        fun clear(a:V,b:V):Boolean {
            val delta=b-a
            val axis=delta.unit()
            fun distance(q:V)=(q-a-axis*((q-a) dot axis).coerceIn(0.0,delta.length())).length()
            return holes.none { distance(it)<radius*2.6+margin } &&
                others.none { distance(it.p)<radius+it.radius+margin }
        }
        repeat(4) {
            val speed=v.length()
            val dir=v.unit()
            if (speed<1e-8) return RollPath(points,rails,total,tangents)
            val remaining=speed*speed/(2*roll.drag)
            val candidates=listOf(
                if(dir.x< -1e-8) (radius-p.x)/dir.x else Double.POSITIVE_INFINITY,
                if(dir.x>1e-8) (2-radius-p.x)/dir.x else Double.POSITIVE_INFINITY,
                if(dir.y< -1e-8) (radius-p.y)/dir.y else Double.POSITIVE_INFINITY,
                if(dir.y>1e-8) (1-radius-p.y)/dir.y else Double.POSITIVE_INFINITY)
            val edge=candidates.indices.minBy { candidates[it] }
            val hit=candidates[edge]
            if (hit<0) return null
            val dist=min(remaining,hit)
            val q=p+dir*dist
            if (!clear(p,q)) return null
            points+=q
            total+=dist
            if (remaining<=hit) return RollPath(points,rails,total,tangents)
            if (rails.size>=3 || candidates.indices.any { it!=edge && abs(candidates[it]-hit)<margin }) return null
            val speedAtRail=sqrt(max(0.0,speed*speed-2*roll.drag*hit))
            val incoming=dir*speedAtRail
            val incidence=abs(if(edge<2) dir.x else dir.y)
            val along=if(recessedCue) cueTangent(tangent,speedAtRail,incidence) else tangent
            tangents+=along
            v=if(edge<2) V(-incoming.x*cushion,incoming.y*along) else V(incoming.x*along,-incoming.y*cushion)
            rails+=edge
            p=q
        }
        return null
    }

    val pockets = listOf(V(0.0,0.0), V(1.0,0.0), V(2.0,0.0), V(0.0,1.0), V(1.0,1.0), V(2.0,1.0))

    fun ghost(cue: Ball, target: Ball, destination: V): V {
        require((destination-target.p).length() > 0)
        return target.p - (destination-target.p).unit() * (cue.radius+target.radius)
    }

    private const val CONTACT_TOLERANCE=.20

    /** Use a painted branch as evidence of the collision normal only if
     * the ring, target centre and incoming direction agree within the
     * optical error of the two rims. A cue stub is tangent to the impact. */
    private fun FirstWhiteContact.normal(target:Ball,radii:Double,incoming:V,allowRing:Boolean=false):V? {
        val radial=target.p-ghost
        val tangentNormal=cueExit?.normal()?.let { if ((it dot radial)<0) it*-1.0 else it }
        val axis=objectExit ?: tangentNormal ?: run {
            // A short exit can run under the cushion. Only the observed
            // ring at a grazing contact can resolve ball-before-rail here.
            // Never use it as evidence for skipping another obstacle.
            if (!allowRing || minOf(ghost.x,2-ghost.x,ghost.y,1-ghost.y)>radii ||
                abs(radial.length()-radii)>radii*.05) return null
            return radial.unit().takeIf { (it dot incoming) in .06.. .30 }
        }
        if (axis.length() !in .99..1.01 || (axis dot incoming)<=.12 ||
            (radial-axis*radii).length()>radii*CONTACT_TOLERANCE) return null
        if (tangentNormal!=null && (axis dot tangentNormal)<.98) return null
        // The visible cue stub can end at a nearby cushion in only a
        // few pixels. When its normal agrees to within a fraction of a
        // pixel with the two centres, favour the longer radius vector.
        if (allowRing && objectExit==null && minOf(ghost.x,2-ghost.x,ghost.y,1-ghost.y)<=1.5*radii) {
            val centres=radial.unit()
            val trust=1-ramp(((centres-axis.unit()).length()-.01)/.025)
            return (centres*trust+axis.unit()*(1-trust)).unit()
        }
        return axis.unit()
    }

    private class Body(val start: Ball) {
        var p = start.p
        var v = V.ZERO
        var spin = V.ZERO
        // Velocity corresponding to the ball's rotation at pure roll.
        // A collision changes translation immediately, rotation survives.
        var rolling = V.ZERO
        var fromRollingCut = false
        var driveSlide = .0
        var down = false
    }

    /** A step travels less than half a radius even on a full-power break.
     * Projection of overlaps prevents repeated impulses on separating pairs. */
    fun play(initial: List<Ball>, shot: Shot, model: Coefficients,
             hz: Int = 360, holes: List<V> = pockets, launch:MeasuredLaunch?=null, white:FirstWhiteContact?=null,
             previewSpeed:Double?=null, firstContactOnly:Boolean=false, expert:PoolExpertModel?=null,
             recordPath:Boolean=true, practice:PracticeTune?=null,releaseSpeed:Double?=null): Trace {
        require(previewSpeed==null || launch==null && previewSpeed>0 && previewSpeed<=10)
        require(initial.size in 1..16 && initial.map { it.id }.distinct().size == initial.size)
        require(initial.all { it.id in 0..15 && it.p.x in 0.0..2.0 && it.p.y in 0.0..1.0 && it.radius in .014..0.04 })
        require(shot.angle.isFinite() && shot.power in 0.0..1.0 && shot.spin.length() <= 1.00001)
        require(hz in 240..1200 && holes.size == 6)
        val mouths=PoolMouths.read(holes)?.takeIf { it.recessed }
        val screenRoll=mouths!=null && launch?.drag==null
        val rollingLoss=ROLL_DRAG*(practice?.friction ?: 1.0)
        val bodies = initial.map { Body(it) }
        // Lab-only, held-out measurements. Match the expert's rolling
        // regime, never substitute a rolling fit for launch or slide.
        val dragFits=if (expert==null) emptySet() else bodies.filter { expert.has(ExpertKind.DRAG,it.start.id) }.toSet()
        val cue = bodies.single { it.start.id == 0 }
        val measured=launch?.speed ?: previewSpeed
        // A release speed is already at the tip. Never apply the
        // post-release interval correction to it, or mix the two sources.
        require(releaseSpeed==null || screenRoll && measured==null &&
            shot.spin==V.ZERO && releaseSpeed in .01..10.0)
        val calibrated=screenRoll && (measured!=null || releaseSpeed!=null) && shot.spin==V.ZERO
        val solo=calibrated && bodies.size==1 && white==null &&
            expert?.has(ExpertKind.NORMAL,0)!=true && expert?.has(ExpertKind.TANGENT,0)!=true
        // CueMotion measures the interval between two post-release
        // frames. In the lower part of the calibrated centre-strike band
        // a late interval misses up to ~60 ms of slide deceleration.
        // Taper towards the existing 1.42 anchor without reversing the
        // speed curve. Keep simulator, spin and explicit drag unchanged.
        val interval=if (screenRoll && measured!=null && shot.spin==V.ZERO) {
            // Free approaches to a cushion at 75% gave initial speeds
            // near 2.7. Stop compensating once the interval reaches that
            // range. A painted ball contact keeps its own launch fit.
            val direct=if (white==null) ramp((shot.power-.65)/.08)*ramp((.85-shot.power)/.10)*
                ramp((measured-2.4)/.18) else .0
            fun missedSlide(anchor:Double)=((anchor-measured)*.8).coerceIn(.0,.060*CENTRE_SLIDE_DRAG)
            // Near 75% small interval variation can put the first bank
            // on the wrong side of the slide transition. Shrink the high
            // side toward the same free-roll anchor, with bounded influence.
            val excess=if (solo) .4*(measured-2.7).coerceIn(.0,.2)*ramp((3.3-measured)/.4) else .0
            val missed=missedSlide(1.42)+direct*(missedSlide(2.7)-excess)
            // On a softer pull the first measured interval can already
            // be rolling. Undo at most the sphere's 5/7 slide loss before
            // integrating it. Blend back into the 1.10 anchor monotonically.
            val rolling=min(measured*2/5,max(.0,1.10-measured)*.8)
            measured+rolling*ramp((measured-.50)/.22)+missed*ramp((measured-1.1)/.2)
        } else releaseSpeed ?: measured ?: practice?.launch(shot.power,model.speed) ?: (shot.power * model.speed)
        val axis=V.direction(shot.angle)
        // The early bank fit already includes launch slip. Fade in the
        // correction only where there is room to roll before a cushion.
        val room=if (calibrated) {
            val radius=cue.start.radius
            fun clearance(p:Double,v:Double,limit:Double)=when {
                v>1e-9 -> (limit-radius-p)/v
                v< -1e-9 -> (radius-p)/v
                else -> Double.POSITIVE_INFINITY
            }
            val rail=min(clearance(cue.p.x,axis.x,2.0),clearance(cue.p.y,axis.y,1.0))
            val slide=interval*interval*(12.0/49)/CENTRE_SLIDE_DRAG
            ramp((rail-slide)/slide)
        } else 0.0
        // At half gauge a 1.22 interval reached the same free roll
        // (~1.07) as a 1.31 interval. Approach the 1.42 anchor plus
        // RELEASE_OFFSET (1.07 * 7/5), allowing at most 90 ms more slip.
        val half=if (releaseSpeed!=null) .0 else room*ramp((shot.power-.46)/.025)*ramp((.54-shot.power)/.025)*ramp((interval-1.1)/.15)
        val speed=interval+half*((1.42-interval)*.8).coerceIn(.0,.090*CENTRE_SLIDE_DRAG)
        val fit=room*ramp((speed-1.1)/.3)*ramp((1.8-speed)/.3)
        // Restrict the correction to calibrated, centre-hit power near
        // the end of the active gauge. Explicit drag keeps its own model.
        val drive=if (calibrated)
            ramp((shot.power-.90)/.10)*ramp((speed-4.0)/.6)*ramp((6.0-speed)/.6) else .0
        // The first interval can miss the entire slide on soft pulls.
        // Straight centre runs at 10/15/20/25% covered .23/.53/.99/1.57
        // table heights. For a solid sphere the distance per v² is
        // 12/(49*a_slide) + 25/(98*a_roll). The resulting release/power
        // ratios are about 2.76–2.84. Keep the history bound and blend back
        // into the existing bank calibration at 30%.
        val light=when {
            // A square return blends the soft .49 ratio into the .475
            // half-power band. No interval correction on a release prior.
            releaseSpeed!=null -> ramp((.50-shot.power)/.10)
            calibrated -> ramp((shot.power-.065)/.035)*ramp((.34-shot.power)/.035)*ramp((1.1-speed)/.06)
            else -> .0
        }
        val softBand=ramp((.30-shot.power)/.05)
        val ratio=2.70+.56*shot.power
        val soft=shot.power*(2.83+softBand*(ratio-2.83))
        val speedAtRelease=releaseSpeed ?: (speed+RELEASE_OFFSET*fit+drive*(FULL_RELEASE-speed).coerceIn(.0,FULL_CORRECTION)+
            light*(.96+.04*softBand)*(soft-speed).coerceIn(-.20,.35))
        val fitBanks=calibrated &&
            expert?.has(ExpertKind.NORMAL,0)!=true && expert?.has(ExpertKind.TANGENT,0)!=true
        val bankFit=if (fitBanks)
            ramp((speedAtRelease-1.1)/.3)*ramp((1.8-speedAtRelease)/.3)*
                (if (releaseSpeed!=null) 1-light else 1.0) else .0
        val launchDrag=SLIDE_DRAG+(CENTRE_SLIDE_DRAG-SLIDE_DRAG)*fit+(FULL_SLIDE_DRAG-SLIDE_DRAG)*drive
        // Separate high-speed centre strikes from the lower-speed launch
        // fit. The reviewed 75% interval measured 2.59 table heights/s.
        val fast=if (calibrated)
            ramp((speedAtRelease-1.8)/.6)*ramp((3.3-speedAtRelease)/.55) else 0.0
        // The recessed table has a separate measured full-power band.
        // Restrict its follow and sliding-rail fits to centre strikes.
        val full=if (calibrated)
            ramp((speedAtRelease-4.0)/.8)*ramp((6.0-speedAtRelease)/.6) else 0.0
        if (speedAtRelease>0) cue.v = axis * speedAtRelease
        // On the WP cloth, give the ball angular velocity at release.
        // A level impulse J at height y*R gives R*omega = 5*y*J/(2*m).
        // The existing slip integrator then consumes draw/follow over
        // distance, including across the first hit. Do not add it again.
        val vertical=screenRoll && shot.spin.y!=0.0
        if (vertical) cue.rolling=axis*(2.5*shot.spin.y*speedAtRelease*(practice?.follow ?: 1.0))
        cue.spin = shot.spin
        val rate = max(hz, ceil(max(model.speed,speedAtRelease) * 2 / initial.minOf { it.radius }).toInt())
        val dt = 1.0 / rate
        val spinDecay = exp(-1.25*dt)
        val all = (1 shl bodies.size)-1
        val path = mutableListOf<Sample>()
        val events = mutableListOf<Event>()
        var time = 0
        fun sample(b: Body) { if (recordPath) path += Sample(time,b.start.id,b.p,b.v) }
        bodies.forEach(::sample)
        var moving = bodies.any { it.v != V.ZERO }
        var nextSample = 50
        var tick = 0
        // Only carry the full-power rail fit through unobstructed banks.
        // A jaw or a ball contact ends this sequence, even after a miss.
        var freeDrive=if (fitBanks) drive else .0
        var diagonal=.0
        var firstWhite=white
        var cueAfterCut=false
        var drivenCut=.0
        var cutRail:Int?=null
        var railDrag=SLIDE_DRAG
        val guidedTarget=if (screenRoll && white!=null) bodies.singleOrNull {
            it.start.id==white.target && it!==cue
        } else null
        while (moving && tick < rate*15) {
            if (tick % 64 == 0 && Thread.currentThread().isInterrupted) throw InterruptedException()
            time = (++tick * 1000.0/rate).roundToInt()
            val cueStart=cue.p
            var active=0
            for ((index,b) in bodies.withIndex()) {
                if (b.down) continue
                // A square, elastic impact can stop translation for one
                // tick while the cue still carries angular momentum.
                val driven=vertical && b===cue && b.rolling.length()>1e-8
                if (b.v==V.ZERO && !driven) continue
                val v = b.v
                val speed = v.length()
                if (speed < 1e-9 && !driven) { b.v = V.ZERO; sample(b); continue }
                val r = b.start.radius
                val start=b.p
                if (screenRoll && v===b.rolling && b.spin==V.ZERO && b !in dragFits) {
                    // Once rolling is synchronized there is no slip or
                    // swerve. Integrate the same trapezoid without solving
                    // a zero-length friction vector on every solver tick.
                    val next=if (speed<=dt*rollingLoss) V.ZERO else v.unit(speed)*(speed-dt*rollingLoss)
                    b.p+=(v+next)*(.5*min(dt,speed/rollingLoss))
                    b.v=next
                    b.rolling=next
                } else if (screenRoll) {
                    // A solid sphere has I=2mr²/5. Friction removes 2/7 of
                    // relative slip before pure rolling, including follow
                    // after impact. Bound the change at the rolling point.
                    val slip=v-b.rolling
                    val slipSpeed=slip.length()
                    val change=slipSpeed*2/7
                    val drag=when {
                        b===cue && cueAfterCut -> CONTACT_SLIDE_DRAG+drivenCut*(FULL_SLIDE_DRAG-CONTACT_SLIDE_DRAG)
                        b.fromRollingCut -> CONTACT_SLIDE_DRAG
                        b===cue && events.isEmpty() -> launchDrag
                        b===cue -> railDrag
                        else -> SLIDE_DRAG+b.driveSlide*(FULL_SLIDE_DRAG-SLIDE_DRAG)
                    }
                    val slide=min(dt,change/drag)
                    val dv=slip.unit(slipSpeed)*min(change,drag*dt)
                    val sliding=v-dv
                    val remaining=dt-slide
                    val slideSpeed=sliding.length()
                    val loss=if (remaining>0 && b in dragFits)
                        requireNotNull(expert).predict(ExpertKind.DRAG,b.start.id,slideSpeed,0.0,model.cushion)
                        else rollingLoss
                    val rollTime=min(remaining,slideSpeed/loss)
                    val next=sliding.unit(slideSpeed)*max(0.0,slideSpeed-remaining*loss)
                    b.p+=(v+sliding)*(.5*slide)+(sliding+next)*(.5*rollTime)
                    // A level side strike spins about the vertical axis.
                    // It changes the rebound, not the heading on flat felt.
                    b.v=next
                    if (remaining>0) b.driveSlide=.0
                    b.rolling=if (remaining>0) b.v else b.rolling+dv*2.5
                } else {
                    val loss = (launch?.drag ?: model.drag) * (1 - .16*b.spin.y) * dt
                    val next = max(0.0,speed-loss)
                    b.p += v * (dt * (speed+next)/(2*speed))
                    b.v = if (next == 0.0) V.ZERO else
                        (v + v.normal() * (model.spin*b.spin.x*dt)).unit() * next
                }
                if (b.spin!=V.ZERO) b.spin *= spinDecay
                val hole = if (mouths==null) holes.indexOfFirst {
                    val d = b.p-it
                    (d dot d) <= (r*1.92).pow(2)
                } else if (b.p.x<=r || b.p.x>=2-r || b.p.y<=r || b.p.y>=1-r) {
                    // Use the crossing, not the overshoot of this time step.
                    val step=b.p-start
                    fun fraction(x:Double,dx:Double,limit:Double)=when {
                        dx>1e-12 -> (limit-r-x)/dx
                        dx< -1e-12 -> (r-x)/dx
                        else -> Double.POSITIVE_INFINITY
                    }
                    val t=min(fraction(start.x,step.x,2.0),fraction(start.y,step.y,1.0)).coerceIn(0.0,1.0)
                    val point=start+step*t
                    mouths.entry(point,step.unit(),r).also { if(it>=0)b.p=point }
                } else -1
                if (hole >= 0) {
                    b.down = true
                    b.v = V.ZERO
                    events += Event(time,Impact.POCKET,b.start.id,hole,b.p,v,b.v)
                    sample(b)
                    continue
                }
                fun bounce(n: V, depth: Double, edge: Int, jaw:V?=null) {
                    if (depth <= 0) return
                    val before = b.v
                    val vn = before dot n
                    // A hanging cue can start beyond the ordinary cushion
                    // line. Let it come back onto the cloth at its own speed.
                    if (screenRoll && vn>0 && (start-b.start.p).length()<r &&
                        holes.any { (it-b.start.p).length()<3*r }) return
                    b.p=if (jaw!=null) jaw+n*r else b.p+n*depth
                    if (vn >= 0) return
                    if (jaw!=null) {
                        if (b===cue) freeDrive=.0
                        b.driveSlide=.0
                    }
                    val tangent = n.normal()
                    val follow=b===cue && b.fromRollingCut
                    val rollingRail=screenRoll && (follow || (b.rolling-before).length()<1e-6)
                    val slowCue=screenRoll && b===cue && before.length()<=SLOW_CUE_LIMIT &&
                        (rollingRail || drivenCut==0.0)
                    // A cut beside a rail leaves rotation that can still
                    // drive the cue ALONG the rail. Only translation into
                    // the cushion can supply its normal impulse.
                    val centreCut=follow && shot.spin==V.ZERO
                    val settled=if (follow) before+(b.rolling-before)*(2.0/7) else before
                    // A fast cut against a rail can reach it before the
                    // cue has settled. Ignore other balls' rail events, but
                    // never carry this adjustment across a second cue hit.
                    val fastCut=fitBanks && fast>0 && b===cue && cueAfterCut && jaw==null &&
                        events.firstOrNull()?.kind==Impact.BALL && time-events.first().ms<220 &&
                        events.count { it.id==0 || it.kind==Impact.BALL && it.other==0 }==1
                    val cutGap=if (fastCut) time-events.first().ms else Int.MAX_VALUE
                    val earlyCut=if (fastCut)
                        fast*ramp((180.0-cutGap)/90)*ramp((before.length()-SLOW_CUE_LIMIT)/.20)
                        else 0.0
                    // A fast white can reach the adjacent cushion while
                    // still sliding after a cut. The first normal has now
                    // become the tangent. Preserve its speed, and integrate
                    // the remaining slip until the white actually rolls.
                    val adjacent=if (b===cue && full>0 && !rollingRail && jaw==null &&
                        cutRail?.let { (it<2)!=(edge<2) }==true &&
                        expert?.has(ExpertKind.NORMAL,0)!=true && expert?.has(ExpertKind.TANGENT,0)!=true)
                        full*ramp((before.length()-2.75)/.55) else 0.0
                    // During a rapid pair of sliding banks the second
                    // cushion sees the first rail's tangent as its normal.
                    // A skim followed by a square hit loses more of the
                    // remaining (small) transverse component.
                    val earlyDrive=if (b===cue && !rollingRail && white==null && freeDrive>0)
                        freeDrive*ramp((180.0-(events.firstOrNull()?.ms ?: time))/50) else .0
                    val pair=if (earlyDrive>0 && events.size==1 && (events[0].other<2)!=(edge<2))
                        earlyDrive*ramp((150.0-(time-events[0].ms))/30) else .0
                    val base=when {
                        rollingRail -> {
                            val approach=if (centreCut) (-(settled dot n)).coerceIn(0.0,-vn) else -(settled dot n)
                            // Slow, square rebounds after a cut shed more
                            // tangential speed. Keep grazing rolls intact.
                            val loss=if (b===cue && cueAfterCut) {
                                val speed=settled.length()
                                ramp((SLOW_CUE_LIMIT-speed)/.08)*ramp((approach/max(speed,1e-9)-.45)/.35)
                            } else 0.0
                            val along=RAIL_TANGENT+(CUE_ROLL_RAIL_TANGENT-RAIL_TANGENT)*loss+
                                (FAST_TANGENT-RAIL_TANGENT)*earlyCut*ramp(abs(before dot tangent)/.40)
                            // On the return between opposite cushions the
                            // first rolling rebound retained ~.36 of the
                            // normal speed around 1.6–1.8 table heights/s.
                            // A glancing touch on the end rail may intervene.
                            val returning=if (b===cue && freeDrive>0 && events.size>=2 &&
                                events[0].other==edge && events[1].other==(edge xor 1))
                                freeDrive*ramp((approach-1.1)/.45)*ramp((2.1-approach)/.30)*
                                    ramp((approach/settled.length()-.80)/.15) else .0
                            // When follow is still driving the white
                            // into the cushion, the first visible rebound
                            // is steeper than its subsequent rolling path.
                            // Opposing rotation instead brakes the glide.
                            val alignment=if (centreCut && fastCut)
                                (b.rolling dot tangent)*(before dot tangent) else .0
                            val carry=if (alignment>0) earlyCut*ramp(alignment/.18)*
                                ramp((abs(b.rolling dot tangent)-.8)/.50) else .0
                            val reverse=if (alignment<0)
                                fast*ramp(-alignment/.02)*ramp((220.0-cutGap)/45) else .0
                            n*(approach*(RAIL_NORMAL-.10*returning-.40*carry)) +
                                tangent*((settled dot tangent)*(along-.14*carry-.38*reverse))
                        }
                        slowCue -> n*(-vn*CUE_ROLL_RAIL_NORMAL) +
                            tangent*((before dot tangent)*CUE_ROLL_RAIL_TANGENT)
                        else -> {
                            // After a fast cut the sliding white retains more
                            // speed along its first rail than across it. A
                            // near-miss that kept almost all launch speed is
                            // outside the fit. Keep the old bank law there.
                            val slip=if (full>0 && b===cue && cueAfterCut && jaw==null &&
                                events.firstOrNull()?.kind==Impact.BALL &&
                                events.count { it.id==0 || it.kind==Impact.BALL && it.other==0 }==1 &&
                                expert?.has(ExpertKind.TANGENT,0)!=true &&
                                // The fit needs a free exit. A nearby second
                                // contact can interrupt it within one diameter.
                                bodies.none { other ->
                                    if (other===b || other.down) false else {
                                        val delta=other.p-b.p
                                        delta.length()<3*r+other.start.radius &&
                                            (delta dot (before-n*(2*vn)-other.v))>0
                                    }
                                })
                                full*ramp((before.length()-1.5)/.6)*
                                    ramp((.94-before.length()/speedAtRelease)/.08) else 0.0
                            // A ball still sliding into a glancing bank
                            // loses less speed along the rail than across it.
                            val glide=if (b===cue && events.isNotEmpty()) freeDrive else b.driveSlide
                            val shallow=if (glide>0) ramp((.8+vn/before.length())/.3) else .0
                            val retain=if (b===cue) .93 else .92
                            val along=if (screenRoll) model.cushion+
                                glide*shallow*max(.0,retain-model.cushion)+
                                slip*(RAIL_TANGENT-model.cushion).coerceIn(.0,.07)+
                                adjacent*max(.0,FAST_TANGENT-model.cushion) else 1.0
                            // The cue can still be sliding at the next rail.
                            // Resolve the two components before integrating
                            // the remaining slip, not as a settled rebound.
                            val weight=when {
                                b!==cue || jaw!=null -> .0
                                events.isEmpty() -> drive
                                else -> drivenCut
                            }
                            // The first object can return to the white
                            // during launch after a quick, square bank.
                            val quickReturn=if (b.driveSlide>0 && events.firstOrNull()?.kind==Impact.BALL)
                                ramp((-vn/before.length()-.94)/.05)*ramp((260.0-time)/35) else .0
                            val across=model.cushion-.04*adjacent+
                                b.driveSlide*max(.0,.84+.02*quickReturn-model.cushion)
                            // A shallow first bank during launch still has
                            // slip to dissipate after the impact. Use the
                            // impact response, not a settled roll ratio.
                            val glancing=if (bankFit>0 && b===cue && events.isEmpty() && jaw==null)
                                bankFit*ramp((.7+vn/before.length())/.2) else .0
                            val normal=across+max(weight,pair)*(FULL_RAIL_NORMAL-across)+glancing*(IMPACT_NORMAL-across)
                            // On a direct full-speed bank the white keeps
                            // more of its tangent at shallow incidence.
                            // Carry launch slip through the rail sequence
                            // only while there is motion along the rail.
                            val impactTangent=if (weight>0 && events.isEmpty()) {
                                val movingAlong=ramp(abs(before dot tangent)/SLOW_CUE_LIMIT)
                                railDrag=SLIDE_DRAG+weight*movingAlong*(FULL_SLIDE_DRAG-SLIDE_DRAG)
                                driveTangent(-vn/before.length(),time,freeDrive)
                            } else IMPACT_TANGENT
                            val squareLoss=if (pair>0) .10*pair*ramp((-vn/before.length()-.90)/.07) else .0
                            val parallel=along+weight*(impactTangent-along)+glancing*(FAST_TANGENT-along)-squareLoss
                            n*(-vn*normal) +
                                tangent*((before dot tangent)*parallel + if (screenRoll) 0.0 else b.spin.x*model.spin*abs(vn))
                        }
                    }
                    // The inward normal points away from the cushion.
                    // Right english at the top rail adds speed to the right.
                    val side=if (screenRoll && b===cue && jaw==null && b.spin.x!=0.0)
                        tangent*(-b.spin.x*model.spin*abs(vn)) else V.ZERO
                    val bank=if (jaw==null && screenRoll && b===cue && shot.spin==V.ZERO && !slowCue && events.size<=1)
                        cueBank(before,n,edge,events,speedAtRelease,(b.p-b.start.p).length(),r,rollingRail,
                            bankFit,light,if (fitBanks) fast else .0,time) else null
                    var rebound=if (bank==null) base+side else base+(bank.velocity-base)*bank.weight
                    var bankSlide=bank?.slide ?: .0
                    if (b===cue && fitBanks && fast>0 && events.size<3) {
                        val direct=if (jaw==null && (events.isEmpty() || rollingRail && diagonal>0))
                            diagonalBank(before,n,edge,events,time,tick*dt*7*launchDrag/(2*speedAtRelease),
                                fast,diagonal) else null
                        diagonal=direct?.weight ?: .0
                        if (direct!=null) {
                            rebound+=(direct.velocity-rebound)*direct.weight
                            bankSlide=direct.slide
                        }
                    }
                    if ((solo || freeDrive>0) && jaw==null && b===cue) {
                        // A near-square first bank at three-quarter power
                        // carries ~.80 of the tangent into the next rail.
                        val square=ramp((-vn/before.length()-.94)/.035)
                        if (solo && events.isEmpty() && fast>0) {
                            val parallel=(before dot tangent)*IMPACT_TANGENT
                            rebound+=tangent*((parallel-(rebound dot tangent))*fast*square)
                        }
                        // Full, still sliding: end rail, adjacent skim, then
                        // the opposite end. The two observed returns reach
                        // the fourth rail with a steeper slope. Transfer part
                        // of the normal speed to the tangent only here. The
                        // speed cap below still applies before integration.
                        if (freeDrive>0 && !rollingRail && events.size==2 && events[0].other==(edge xor 1) &&
                            (events[1].other<2)!=(edge<2)) {
                            val skim=events[1].ms-events[0].ms
                            val steep=ramp((-vn/before.length()-.88)/.06)
                            val weight=freeDrive*steep*ramp((450.0-skim)/200)*ramp((before.length()-2.3)/.5)
                            val returned=n*(-vn*(.82-.10*square))+tangent*((before dot tangent)*1.15)
                            rebound+=(returned-rebound)*weight
                        }
                    }
                    if (expert!=null && jaw==null && rollingRail && shot.spin==V.ZERO &&
                        (b.rolling-before).length()<1e-6) {
                        val speed=before.length()
                        fun component(kind:ExpertKind,axis:V):Double =
                            if (expert.has(kind,b.start.id)) expert.predict(kind,b.start.id,speed,
                                -vn/speed,model.cushion)*(if (kind==ExpertKind.NORMAL) -vn else before dot axis)
                            else rebound dot axis
                        rebound=n*component(ExpertKind.NORMAL,n)+tangent*component(ExpertKind.TANGENT,tangent)
                    }
                    // Use the same angular correction as the live roll guide,
                    // only after slip ends. Preserve the normal component.
                    if (slowCue && jaw==null && shot.spin==V.ZERO && (b.rolling-before).length()<1e-6) {
                        val along=before dot tangent
                        if (abs(along)>1e-9) {
                            val speed=before.length()
                            val ratio=(rebound dot tangent)/along
                            rebound+=tangent*(along*(cueTangent(ratio,speed,-vn/speed)-ratio))
                        }
                    }
                    // The settled speed already accounts for the loss of
                    // rotational energy. A second cap at the translation
                    // speed would erase follow on an almost immediate bank.
                    val cap=if (centreCut) settled.length() else before.length()
                    b.v = rebound.unit() * min(rebound.length(),cap)
                    b.fromRollingCut=false
                    if (screenRoll) {
                        // Blend rotation by the same amount so the slide
                        // solver never applies the settled loss twice.
                        // In a sliding cut the rail sheds some stored
                        // rotation, most when there is strong lateral slip.
                        val rollingAlong=b.rolling dot tangent
                        val retained=if (earlyCut>0 && !rollingRail) {
                            val along=before dot tangent
                            val slip=abs(rollingAlong-along)
                            // A strong rotation already aligned with the
                            // glide along the rail still carries through.
                            val aligned=ramp(rollingAlong*along/(SLOW_CUE_LIMIT*SLOW_CUE_LIMIT))
                            1-earlyCut*(1-aligned)*(.5+.2*ramp((slip-SLOW_CUE_LIMIT)/.5))
                        } else 1.0
                        val rotation=tangent*(rollingAlong*retained)
                        b.rolling=when {
                            slowCue || rollingRail -> b.v
                            bank==null -> rotation
                            else -> rotation+(bank.velocity-rotation)*bank.weight
                        }
                        val slide=if (centreCut) earlyCut else bankSlide
                        if (slide>0) {
                            // Integrate the slip, rather than teleporting the
                            // centre away from the rail. The 2/7 solver above
                            // converges back to the same settled velocity.
                            val impact=if (centreCut) (before-n*(2*vn))*model.cushion
                                else n*(-vn*IMPACT_NORMAL)+tangent*((before dot tangent)*IMPACT_TANGENT)
                            val change=(impact-b.v)*slide
                            b.rolling=b.v-change*2.5
                            b.v+=change
                        }
                    }
                    b.spin *= .65
                    if (b===cue) {
                        if (rollingRail || jaw!=null) drivenCut=.0
                        cutRail=if (full>0 && cueAfterCut && !rollingRail && jaw==null) edge else null
                        railDrag=if (rollingRail || jaw!=null) SLIDE_DRAG
                            else min(railDrag,SLIDE_DRAG+(CONTACT_SLIDE_DRAG-SLIDE_DRAG)*adjacent)
                        firstWhite=null
                        cueAfterCut=false
                    }
                    // At full speed a tick can span half a radius.
                    // Return the unused part of the tick to the outgoing
                    // path, including the change in tangential speed.
                    val residual=if (earlyDrive>0 && depth<= -vn*dt*1.02)
                        min(dt,-depth/vn)*earlyDrive else .0
                    if (residual>0) b.p-=tangent*((before dot tangent)*residual)
                    events += Event(time,Impact.CUSHION,b.start.id,edge,b.p-n*r,before,b.v)
                    sample(b)
                    if (residual>0) b.p+=b.v*residual
                }
                if (b.p.x < r) bounce(V(1.0,0.0),r-b.p.x,0)
                if (b.p.x > 2-r) bounce(V(-1.0,0.0),b.p.x+r-2,1)
                if (b.p.y<r || b.p.y>1-r) {
                    val top=b.p.y<r
                    val tip=if (screenRoll) mouths.sideJaw(b.p,b.v.unit(),r,
                        nearLip=freeDrive>0 && b===cue && events.isEmpty() && white==null) else null
                    if (tip!=null) {
                        val delta=b.p-tip
                        // Recover the first point of contact within this
                        // step. The tip normal rotates quickly over one pixel.
                        val travel=b.p-start
                        val dir=travel.unit()
                        val side=delta dot dir.normal()
                        val back=(delta dot dir)+sqrt(max(0.0,r*r-side*side))
                        // The disk may sweep the entire chord in one
                        // tick and already be clear of the tip at its end.
                        val crossed=abs(side)<r && back>0 && back<=travel.length()+1e-6
                        val normal=if (crossed) (delta-dir*back).unit() else delta.unit()
                        bounce(normal,if (crossed) back else r-delta.length(),if (top) 2 else 3,tip)
                    } else if (top) bounce(V(0.0,1.0),r-b.p.y,2)
                    else bounce(V(0.0,-1.0),b.p.y+r-1,3)
                }
                if (b.v == V.ZERO) sample(b) else active=active or (1 shl index)
            }
            for (i in bodies.indices) {
                val a = bodies[i]
                if (a.down) continue
                // At most 16 disks. Skip stationary pairs, retaining the
                // original ascending pair order even for a same-tick chain.
                var remaining=all and (-2 shl i)
                while (remaining!=0) {
                    val eligible=if (a.v==V.ZERO) remaining and active else remaining
                    if (eligible==0) break
                    val j=eligible.countTrailingZeroBits()
                    remaining=remaining and (-2 shl j)
                    val b = bodies[j]
                    if (b.down || (a.v == V.ZERO && b.v == V.ZERO)) continue
                    val radii = a.start.radius + b.start.radius
                    val observed=if (a===cue || b===cue) firstWhite else null
                    // The pair filter must admit every contact permitted
                    // by the optical check, including a partly hidden rim.
                    val limit=if (screenRoll && observed!=null) radii*(1+CONTACT_TOLERANCE) else radii
                    if (abs(a.p.x-b.p.x) > limit || abs(a.p.y-b.p.y) > limit) continue
                    val d = b.p-a.p
                    val dist = d.length()
                    if (dist > limit || dist < 1e-10) continue
                    val target=if(a===cue)b else a
                    // Two outlines can both graze a painted ring. Ignore
                    // only a rim-sized uncertainty at that ring, with an
                    // independent exit branch and a clear incoming ray.
                    // A solid blocker, a moving disk or an earlier rail wins.
                    if (observed!=null && guidedTarget!=null && target!==guidedTarget &&
                        dist<=radii && target.v==V.ZERO && guidedTarget.v==V.ZERO &&
                        guidedTarget.p==guidedTarget.start.p && cue.v!=V.ZERO) {
                        val incoming=cue.v.unit()
                        val offset=observed.ghost-cue.p
                        val side=abs((target.p-cue.p) dot incoming.normal())
                        if (side>=radii*.90 && (offset dot incoming) in -cue.start.radius*.2..cue.start.radius &&
                            abs(offset dot incoming.normal())<=radii*.08 &&
                            (target.p-observed.ghost).length()<=radii*1.15 &&
                            observed.normal(guidedTarget.start,cue.start.radius+guidedTarget.start.radius,incoming)!=null)
                            continue
                    }
                    val direction=if (screenRoll && observed!=null && target.start.id==observed.target &&
                        target.v==V.ZERO && target.p==target.start.p &&
                        (cue.p-observed.ghost).length()<cue.start.radius*.85)
                        observed.normal(target.start,radii,cue.v.unit(),allowRing=fast>0) else null
                    if (dist>radii) {
                        // A marginal cut can miss the digital outline by a
                        // pixel. The cue must actually cross the observed
                        // ring on this step, with no earlier hit or rail.
                        if (direction==null || observed==null) continue
                        val travel=cue.p-cueStart
                        val toward=travel.unit()
                        val offset=observed.ghost-cueStart
                        if ((offset dot toward) !in 0.0..travel.length() ||
                            abs(offset dot toward.normal())>radii*.08) continue
                    }
                    val relative=a.v-b.v
                    val axis=relative.unit()
                    val side=d dot axis.normal()
                    // At a cut, a full tick of penetration rotates the normal.
                    // Back up only within this tick, never through a prior hit.
                    val rewind=sqrt(max(0.0,radii*radii-side*side))-(d dot axis)
                    val geometric=if (mouths!=null && rewind>0 && rewind<=relative.length()*dt+1e-6)
                        (d+axis*rewind).unit() else d*(1/dist)
                    if (dist<=radii) {
                        val separate = (geometric*radii-d)*.5
                        a.p -= separate
                        b.p += separate
                    }
                    val n=if (direction!=null) direction*(if(a===cue)1.0 else -1.0) else geometric
                    val closing = (a.v-b.v) dot n
                    if (closing <= 1e-7) continue
                    val before = a.v
                    val rollingHit=screenRoll && (a===cue || b===cue) && target.v==V.ZERO &&
                        (cue.rolling-cue.v).length()<1e-6
                    // Transfer the launch slide only to the first resting
                    // object, never through another collision or into roll.
                    a.driveSlide=.0
                    b.driveSlide=.0
                    if (a===cue || b===cue) {
                        drivenCut=.0
                        cutRail=null
                        railDrag=SLIDE_DRAG
                        cueAfterCut=screenRoll && shot.spin==V.ZERO && target.v==V.ZERO
                        if (freeDrive>0 && !rollingHit && target.v==V.ZERO &&
                            expert?.has(ExpertKind.NORMAL,target.start.id)!=true &&
                            expert?.has(ExpertKind.TANGENT,target.start.id)!=true)
                            target.driveSlide=freeDrive
                        freeDrive=.0
                        diagonal=.0
                    }
                    a.fromRollingCut=rollingHit
                    b.fromRollingCut=rollingHit
                    // Short, nearly full hits during a fast launch showed
                    // much less follow than an intact rolling sphere. Fade
                    // out through thinner cuts and the end of the slide.
                    // Mid-speed centre strikes. Around the slide-to-roll
                    // transition a thick cut carries less follow along the
                    // collision normal. Keep the tangential rotation and
                    // both linear momenta intact. A nearly square strike
                    // retains a smaller loss briefly into the rolling run.
                    if (cueAfterCut && fit>0 && events.isEmpty()) {
                        val incidence=closing/cue.v.length()
                        val straight=ramp((incidence-.94)/.05)
                        val slideEnd=2*speedAtRelease/(7*launchDrag)
                        val elapsed=tick*dt
                        val phase=elapsed/slideEnd
                        val cut=.5*ramp((incidence-.45)/.30)*
                            ramp((phase-.42)/.32)*ramp((1-phase)/.16)
                        val square=.055*ramp(phase)*ramp((slideEnd+.26-elapsed)/.20)
                        val loss=fit*(cut+(square-cut)*straight)
                        cue.rolling-=n*((cue.rolling dot n)*loss)
                    }
                    // In the same fast exchange the disks transfer almost
                    // all of the closing component before they start to roll.
                    val slidingImpact=if (drive>0 && events.isNotEmpty() &&
                        ((a.v-a.rolling).length()>1e-6 || (b.v-b.rolling).length()>1e-6))
                        drive*ramp((closing-.5)/.5) else .0
                    var restitution=model.restitution+slidingImpact*(1-model.restitution)
                    if (cueAfterCut && (fast>0 || full>0) && events.isEmpty() && !rollingHit) {
                        val incoming=cue.v.length()
                        // A resolved first exit gives the collision normal.
                        // The observed full-speed cut leaves the cue on its
                        // tangent, then retained rotation bends its path.
                        // Keep the previous fit for unresolved or grazing hits.
                        if (direction!=null) drivenCut=drive*ramp((closing/incoming-.14)/.06)
                        val aligned=ramp((closing/incoming-.92)/.06)
                        val fraction=cue.rolling.length()/incoming
                        // At ~5.1 heights/s the cue still slides on square
                        // hits 0.6–0.7 heights away (120–145 ms). Taper the
                        // loss of follow to zero by 200 ms.
                        val reduction=.5*fast+(1-drivenCut)*full*ramp((200-time)/85.0)
                        cue.rolling*=1.0-reduction*aligned*ramp((1-fraction)/.4)
                        // Unresolved square hits retain the earlier fit.
                        // With a verified normal, approach elastic transfer
                        // using one equal and opposite impulse.
                        restitution+=min(.025,(1-restitution)*.5)*full*
                            ramp((closing/incoming-.90)/.05)*ramp((100.0-time)/30.0)
                        restitution+=drivenCut*(1-restitution)
                    }
                    val impulse = n * ((1+restitution)*closing*.5)
                    a.v -= impulse
                    b.v += impulse
                    active=active or (1 shl i) or (1 shl j)
                    // Follow/draw consumes remaining spin at object contact.
                    if (a === cue || b === cue) {
                        if (!screenRoll) cue.v += n * (if (a === cue) 1.0 else -1.0) * (model.spin*cue.spin.y*closing)
                        cue.spin *= .35
                        firstWhite=null
                        if ((!screenRoll || direction!=null && !rollingHit) && observed!=null && target.start.id==observed.target &&
                            (cue.p-observed.ghost).length()<=cue.start.radius*.85) {
                            fun lock(body:Body,axis:V?) {
                                // Direction evidence is independent of launch speed.
                                // Never add energy, fabricate a stopped ball's motion
                                // or allow an unrelated/contradictory guide to redirect it.
                                if(axis!=null && body.v.length()>1e-8 && axis.length()>.99 &&
                                    (body.v.unit() dot axis.unit())>=.80)body.v=axis.unit()*body.v.length()
                            }
                            // A short cue stub may already include the
                            // onset of follow. Do not apply that deflection
                            // twice when the object branch is also visible.
                            if (!screenRoll || observed.objectExit==null ||
                                observed.cueExit?.let { abs(it dot n)<.10 }==true) {
                                // Fade out the second heading correction as
                                // the optical normal takes over the impulse.
                                val velocity=cue.v
                                lock(cue,observed.cueExit)
                                if (drivenCut>0) cue.v=velocity+(cue.v-velocity)*(1-drivenCut)
                            }
                            lock(target,observed.objectExit)
                        }
                    }
                    events += Event(time,Impact.BALL,a.start.id,b.start.id,a.p+n*a.start.radius,before,a.v)
                    sample(a)
                    sample(b)
                    // A tight rack admits an incoming path and first touch.
                    // Do not fabricate a spread or treat contact as a stop.
                    if (firstContactOnly) return Trace(path,events,bodies.map { it.start.copy(p=it.p) },
                        bodies.filter { it.down }.mapTo(mutableSetOf()) { it.start.id },time,false)
                }
            }
            moving = bodies.any { it.v != V.ZERO } || vertical && !cue.down && cue.rolling.length()>1e-8
            if (recordPath && time >= nextSample) {
                for (b in bodies) if (!b.down && b.v != V.ZERO) sample(b)
                nextSample += 50
            }
        }
        return Trace(path,events,bodies.map { it.start.copy(p=it.p) },
            bodies.filter { it.down }.mapTo(mutableSetOf()) { it.start.id },time,!moving)
    }
}
