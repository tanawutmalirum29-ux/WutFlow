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
    val speed: Double = PoolParameter.SPEED.baseline,
    val drag: Double = PoolParameter.DRAG.baseline,
    val cushion: Double = PoolParameter.CUSHION.baseline,
    val restitution: Double = PoolParameter.RESTITUTION.baseline,
    val spin: Double = PoolParameter.SPIN.baseline
):PhysicsInput {
    override val k get()=this
    fun values() = listOf(speed,drag,cushion,restitution,spin)
    init {
        for (parameter in PoolParameter.coefficients) {
            require(parameter.value(this) in requireNotNull(parameter.range)) { "Invalid ${parameter.id}" }
        }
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
    const val SLIDE_DRAG=2.1
    // On the recessed table the recorded speed is an interval average.
    // Straight runs around the 50% calibration reached pure roll near 1.07
    // table heights/s, versus 1.016 from the uncorrected average. The
    // shorter cuts also show less rotation built up before first contact.
    const val CENTRE_SLIDE_DRAG=1.65
    const val RELEASE_OFFSET=.078
    // On the full gauge the first two clear frames measure an interval
    // (~4.67 heights/s), not the initial speed (~5.26). Limit the added
    // speed and never reduce a faster reading. Both the live preview and
    // the frozen forecast use the same pre-existing calibration.
    const val FULL_RELEASE=5.26
    const val FULL_CORRECTION=.59
    const val FULL_SLIDE_DRAG=1.67
    const val FULL_RAIL_NORMAL=.88
    const val FULL_RAIL_TANGENT=.85
    // The fast diagonal kick kept an outgoing slope near .70 for
    // .741 incoming. Preserve this ratio through the transition to the
    // full drive fit, without increasing normal speed or launch power.
    const val DIAGONAL_TANGENT=.932
    const val QUICK_CUT_TANGENT=.87
    // Even a cut during launch leaves a visible tangent segment before
    // follow resumes. The launch fit would erase most of this segment.
    const val CONTACT_SLIDE_DRAG=1.1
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
    const val FAST_TANGENT=.98
    const val EARLY_NORMAL=.65
    // On an oblique direct bank the first 100–150 ms follow a steeper
    // path than the settled roll. These are impact ratios, not the
    // settled ratios applied to the rest of the path.
    const val IMPACT_NORMAL=.90
    const val IMPACT_TANGENT=.80

    fun ramp(x:Double):Double {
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

    /** Full centre drives on the recessed cloth, before any ball or jaw.
     * Use the local rail axes so an identical run on the other side of
     * the table gets the same response. A "skim" is the shallow member
     * of an adjacent pair. Its tangent is the next rail's normal.
     * All coefficients are velocity ratios in the local frame. The
     * speed cap in bounce() applies to the combined vector. */
    private fun driveBank(v:V,n:V,edge:Int,ms:Int,events:List<Event>,rolling:Boolean):Bank? {
        val last=events.last()
        val gap=ms-last.ms
        val speed=v.length()
        val normal=-(v dot n)
        val incidence=normal/speed
        val tangent=n.normal()
        val along=v dot tangent
        val adjacent=(last.other<2)!=(edge<2)
        fun bank(across:Double,parallel:Double,weight:Double,slide:Double=.0):Bank? =
            if (weight<=0) null else Bank(n*(normal*across)+tangent*(along*parallel),weight,slide)
        if (alternatingLong(events,edge)) {
            // A resting disk cannot affect a clear crossing. During
            // slip the smaller transverse speeds lost about a quarter
            // at each rail. The steeper drives lost about a third.
            val entry=events.first().incoming
            val cross=abs(entry.x)
            val square=ramp((abs(entry.y)/entry.length()-.90)/.05)*ramp((cross-.20)/.25)
            if (events.size<=2 && !rolling)
                return bank(.82,.65+.09*ramp((1.25-cross)/.30),square*ramp((speed-2.1)/.50))
            if (events.size==3 && rolling)
                return bank(.50,.65,square*ramp((speed-1.1)/.40),.5)
            if (events.size==4 && rolling && edge<2)
                return bank(.60,RAIL_TANGENT,square*ramp((speed-.50)/.15)*ramp((.55-incidence)/.15))
            return null
        }
        val diagonal=ramp((incidence-.745)/.065)*ramp((.94-incidence)/.04)
        if (events.size==1 && !rolling && edge<2 && last.other==(edge xor 1)) {
            // On a near-square return some slip remains along the short
            // rail even when the cross-table component is small.
            val square=ramp((incidence-.94)/.04)*ramp((abs(along)-.12)/.11)*ramp((speed-3.0)/.35)
            val parallel=.70-.03*ramp((abs(along)-.31)/.07)
            return bank(.82,parallel,square)
        }
        if (events.size==1 && !rolling && adjacent) {
            val quick=ramp((190.0-gap)/110)
            // A diagonal pair retains more motion along the second
            // cushion. Keep the very close, square corner response.
            val steep=ramp((gap-270.0)/100)*ramp((incidence-.86)/.06)*ramp((.985-incidence)/.04)
            if (incidence>.70) {
                val crossing=if (last.other>=2) diagonal*ramp((270.0-gap)/80)*ramp((gap-130.0)/70) else .0
                val weight=diagonal*quick+steep*(1-quick)
                return bank(.78+.02*quick+.04*crossing,.95-.01*quick-.05*crossing,max(weight,crossing))
            }
            // A shallow second impact after an end cushion loses more
            // normal speed. The tangent is still carrying launch slip.
            val skim=ramp((incidence-.40)/.10)*ramp((.69-incidence)/.08)
            val early=ramp((150.0-last.ms)/80)
            val separated=ramp((gap-110.0)/60)*ramp((500.0-ms)/100)
            val shallow=if (last.other<2) ramp((incidence-.20)/.10)*max(early,separated)*
                ramp((.50-incidence)/.10)*ramp((250.0-gap)/60) else .0
            val weight=(shallow+skim*quick)*ramp((gap-40.0)/45)
            return bank(.80-.04*early*shallow,FAST_TANGENT-(.04-.02*early)*shallow,weight)
        }
        if (events.size==2 && !rolling && adjacent) {
            val first=events.first()
            if (first.other!=(edge xor 1)) return null
            // End, adjacent skim, opposite end. The white leaves the
            // third rail more steeply, even on a diagonal approach.
            val skim=last.ms-first.ms
            val steep=ramp((incidence-.88)/.06)
            val quick=ramp((450.0-skim)/200)*ramp((speed-2.3)/.5)
            // On a longer return slip is almost exhausted. Fade back
            // to the faster cross-table response above 3.6 heights/s.
            val fast=ramp((speed-3.1)/.5)
            val square=ramp((incidence-.92-.02*fast)/(.06-.025*fast))
            val weight=steep*quick
            val transfer=diagonal*(1-weight)
            val total=weight+transfer
            if (total<=0) return null
            val ratio=transfer/total
            val parallel=1.04+.025*ramp((gap-60.0)/100)
            return bank((.82-.10*square)*(1-ratio)+.77*ratio,1.15+(parallel-1.15)*ratio,total)
        }
        if (events.size !in 3..5) return null
        val first=events[0]
        val second=events[1]
        val third=events[2]
        if ((first.other<2)==(second.other<2)) return null
        fun approach(e:Event)=abs(if (e.other<2) e.incoming.x else e.incoming.y)/e.incoming.length()
        val fraction=approach(first)
        val across=events.size==3 && adjacent && first.other==(third.other xor 1)
        val drive=if (across) ramp((fraction-.82)/.10) else .0
        if (drive>0) {
            // The fourth impact can fall either side of the slide-to-roll
            // transition. Match the *settled* speed on both sides and let
            // the cloth resolve the steeper initial exit just once.
            val oblique=ramp((.68-incidence)/.10)*ramp((incidence-.26)/.17)
            val weight=drive*ramp((speed-1.1)/.6)*oblique
            if (weight>0) return bank(.73,.82,weight,.75)
        }
        if (rolling) {
            // In the diagonal runs the first fast rolling rebounds still
            // turn more sharply than a slow, isolated bounce.
            val limit=if (across) .82 else .92
            val oblique=ramp((max(fraction,approach(second))-.75)/.08)*ramp((limit-fraction)/.06)
            val weight=oblique*ramp((incidence-.4)/.15)*ramp((.965-incidence)/.03)*ramp((speed-.95)/.35)
            return bank(.57,.90,weight)
        }
        if (events.size==3 && !adjacent) {
            return bank(.84,.79,ramp((incidence-.65)/.10)*ramp((.865-incidence)/.055))
        }
        return null
    }

    // Include the pending impact when checking a run between long
    // cushions. The fifth impact can be on a short cushion.
    private fun alternatingLong(events:List<Event>,edge:Int):Boolean {
        val first=events.first().other
        if (first<2 || events.size>4) return false
        for (i in 1..min(3,events.size)) {
            val rail=if (i<events.size) events[i].other else edge
            if (rail!=(first xor (i and 1))) return false
        }
        return true
    }

    /** Measured on a bare table. After two opposite short cushions the
     * cue can still be sliding at the long cushion. For a diagonal start
     * the order is reversed and the first pair can be very close. */
    private fun soloBank(v:V,n:V,edge:Int,ms:Int,events:List<Event>,rolling:Boolean,
                         p:V,r:Double,impactTangent:Double):Bank? {
        if (events.size !in 1..6) return null
        val normal=-(v dot n)
        val tangent=n.normal()
        val along=v dot tangent
        val speed=v.length()
        val incidence=normal/speed
        fun bank(across:Double,parallel:Double,weight:Double,slide:Double=.0):Bank? =
            if (weight<=0) null else Bank(n*(normal*across)+tangent*(along*parallel),weight,slide)
        // Include the current impact when checking the sequence. Edges
        // 0/1 are the short cushions, 2/3 the long ones.
        fun rail(i:Int)=if (i==events.size) edge else events[i].other
        val first=rail(0)
        val secondEdge=rail(1)
        val opposite=secondEdge xor 1
        if (first<2) {
            if (events.size==1) return null // shared opposite-rail fit in driveBank
            if (secondEdge!=(first xor 1)) {
                if (secondEdge<2 || rail(2)!=(first xor 1) || !rolling) return null
                val skim=abs(events[1].incoming.y)/events[1].incoming.length()
                // A long run to the first end can finish sliding before
                // reaching the other end. Retain the transverse component
                // across that impact. On the next circuit both contacts
                // are rolling, with a slightly stronger long-rail return.
                // A bevel can increase transverse speed on the first
                // impact. Its next skim is not evidence of a flat bank.
                val end=events.first()
                val cross=if (abs(end.outgoing.y)>abs(end.incoming.y)) .0
                    else ramp((skim-.24)/.08)*ramp((.46-skim)/.08)
                if (events.size==2)
                    return bank(.50,1.04,cross*ramp((normal-2.10)/.30)*ramp((incidence-.85)/.08))
                if (events.size>=4 && rail(3)==opposite && rail(4)==first) {
                    if (events.size==4) return bank(.49,RAIL_TANGENT,cross*ramp((speed-.65)/.25))
                    if (events.size==5 && edge==secondEdge)
                        return bank(.53,RAIL_TANGENT,cross*ramp((speed-.40)/.10))
                }
                // A shallow long-rail touch can also separate the first
                // two ends. The next rolling return then retains slightly
                // more normal speed than a direct return.
                if (events.size!=3 || edge!=first) return null
                return bank(.39,.90,ramp((.30-skim)/.15)*ramp((normal-1.30)/.20)*
                    ramp((2.35-normal)/.30)*ramp((incidence-.80)/.15))
            }
            if (events.size==2 && edge>=2 && !rolling)
                return bank(EARLY_NORMAL,.93,ramp((.30-incidence)/.15))
            if (!rolling || edge!=first || events.size>3) return null
            // Include a single intervening skim. The speed along that
            // rail becomes the normal component here.
            val weight=ramp((abs(events[1].incoming.y)-.31)/.06)*
                ramp((normal-1.1)/.45)*ramp((2.35-normal)/.30)*ramp((incidence-.80)/.15)
            // A long-rail touch after slip has ended already dissipated
            // the transverse motion. Keep that glide on the flat face.
            val skim=events.last()
            val settled=events.size==3 && n.y==.0 &&
                abs(skim.outgoing.y)<=.5*abs(skim.incoming.y)
            return bank(.345+.015*ramp((normal-1.75)/.20),if (settled) .90 else .75,weight)
        }
        val fraction=abs(events.first().incoming.y)/events.first().incoming.length()
        if (secondEdge>=2) return null
        val second=events.getOrNull(1)
        val gap=(second?.ms ?: ms)-events.first().ms
        // For steep diagonals the close pair can occur at the *second*
        // corner. The cue is still sliding on its return across the width.
        if (second!=null && !rolling && rail(2)==(first xor 1)) {
            val pair=(events.getOrNull(2)?.ms ?: ms)-second.ms
            val steep=ramp((fraction-.70)/.08)*ramp((.90-fraction)/.08)*
                ramp((gap-180.0)/50)*ramp((110.0-pair)/50)
            if (steep>0 && events.size==2) return bank(.80,1.0,steep)
            if (steep>0 && events.size==3 && edge==first)
                return bank(FULL_RAIL_NORMAL,FULL_RAIL_NORMAL,steep)
        }
        val diagonal=ramp((fraction-.38)/.07)*ramp((.90-fraction)/.08)*ramp((220.0-gap)/60)
        if (diagonal<=0) return null
        val skim=ramp((.68-fraction)/.07)
        // Distinct contacts in a fast pair, between a simultaneous
        // reversal at the bevel and an open crossing of the table.
        val split=ramp((gap-22.0)/11)*ramp((100.0-gap)/30)*ramp((.58-fraction)/.04)
        val close=ramp((65.0-gap)/35)*ramp((.58-fraction)/.08)*(1-split)
        if (second==null) {
            if (rolling) return null
            // Within a diameter of the adjacent cushion the cue can
            // rattle in the bevel and depart almost along the short rail.
            val x=events.first().contact.x
            val clearance=min(x,2-x)-r
            val lip=close*ramp((2.3*r-clearance)/(.3*r))
            val across=.82-.02*skim+.08*close+.02*split
            val parallel=.91+.07*skim-.18*close-.03*split
            return bank(across+(.01-across)*lip,parallel+(.50-parallel)*lip,diagonal)
        }
        if (rail(2)!=(first xor 1)) return null
        if (events.size==2) return if (rolling) null else bank(.77,1.02,diagonal*skim*(1-close))
        if (!rolling) return null
        val roll=diagonal*ramp((speed-.95)/.35)
        if (events.size==3 && edge==opposite) {
            // When the return just clips the other corner the first
            // visible departure is across the cloth, then the roll runs
            // almost parallel to the long rail. Resolve the slip once.
            val offset=if (first==2) 1-p.y else p.y
            val away=if (first==2) -v.y else v.y
            val lip=close*ramp((.08-offset)/(.5*r))*ramp(away/(.15*speed))*
                ramp((90.0-(ms-events.last().ms))/30)
            if (lip>0) return bank(RAIL_NORMAL,-.05,roll*lip,.65)
            // Two distinct contacts leave more glide along the far end.
            return bank(EARLY_NORMAL-.08*split,.90+.08*split,roll*skim*(1-close))
        }
        if (events.size==4) {
            if (events[3].other==opposite && edge==first)
                return bank(.71-.14*split,.90,roll*skim*(1-close))
            if (events[3].other==first && edge==opposite)
                return bank(.57,impactTangent,roll*(1-skim))
        }
        // One more long-rail return after a complete alternating circuit.
        if (events.size==6 && rail(3)==opposite && rail(4)==first &&
            rail(5)==secondEdge && edge==(first xor 1))
            return bank(.57,.90,diagonal*split*ramp((speed-.40)/.15))
        return null
    }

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
            val quick=max(medium*ramp((900.0-gap)/350),fast*ramp((550.0-gap)/550))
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

    const val CONTACT_TOLERANCE=.20

    /** Use a painted branch as evidence of the collision normal only if
     * the ring, target centre and incoming direction agree within the
     * optical error of the two rims. A cue stub is tangent to the impact. */
    internal fun FirstWhiteContact.normal(target:V,radii:Double,incoming:V,allowRing:Boolean=false):V? {
        val radial=target-ghost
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

    /** Path-free centre-strike search only. Until an impact, friction
     * moves v towards (5*v + 2*rolling)/7 and then towards zero. Neither
     * phase can exceed the larger initial speed. Bound travel against
     * every rail and relative travel against every live disk, including
     * the wider optical contact window. Leave the last tick to the usual
     * collision solver, even at the end of a roll. */
    private fun clearTicks(bodies:List<Body>,speeds:DoubleArray,rate:Int,loss:Double,guide:Boolean):Int {
        var seconds=65.0/rate
        for (i in bodies.indices) {
            val b=bodies[i]
            if (b.down || b.v==V.ZERO) { speeds[i]=.0;continue }
            val speed=b.v.length()
            val rolling=b.v===b.rolling
            val bound=if (rolling) speed else max(speed,b.rolling.length())
            if (speed<1e-9 || b.spin!=V.ZERO) return 1
            speeds[i]=bound
            val edge=min(min(b.p.x,2-b.p.x),min(b.p.y,1-b.p.y))-b.start.radius
            // All centre-strike slide coefficients are at most SLIDE_DRAG.
            val maxLoss=if (rolling) loss else max(loss,SLIDE_DRAG)
            seconds=min(seconds,min(edge/bound,speed/maxLoss))
            if (seconds*rate<3) return 1
        }
        for (i in bodies.indices) {
            val a=bodies[i]
            if (speeds[i]==.0) continue
            for (j in bodies.indices) {
                if (j==i || j<i && speeds[j]>.0) continue
                val b=bodies[j]
                if (b.down) continue
                val approach=speeds[i]+speeds[j]
                val margin=if (guide && (a.start.id==0 || b.start.id==0)) 1+CONTACT_TOLERANCE else 1.0
                val reach=(a.start.radius+b.start.radius)*margin
                val dx=a.p.x-b.p.x
                val dy=a.p.y-b.p.y
                if (max(abs(dx),abs(dy))>reach+approach*seconds) continue
                seconds=min(seconds,(sqrt(dx*dx+dy*dy)-reach)/approach)
                if (seconds*rate<3) return 1
            }
        }
        return max(1,(seconds*rate).toInt()-1)
    }

    // The usual bank fit includes the following slide. A nearby disk
    // interrupts that slide before the cue loses its initial tangent.
    // Fade the correction across both the gap and a grazing clearance.
    private fun interruptedBank(bodies:List<Body>,cue:Body,ray:V,
                                from:V=cue.p,run:Double?=null):Double {
        val side=ray.normal()
        var weight=.0
        for (other in bodies) {
            if (other===cue || other.down) continue
            val delta=other.p-from
            val span=cue.start.radius+other.start.radius
            val distance=delta dot ray
            val limit=if (run==null) 5*span else run+span
            if (distance<=0 || distance>=limit) continue
            val near=ramp((limit-distance)/(2*span))
            weight=max(weight,near*ramp((1.15-abs(delta dot side)/span)/.30))
        }
        return weight
    }

    /** First cue rail only. A ball cutting the rebound short exposes the
     * initial slip and the rotation still present at the cut. The weights
     * fade back to the existing free-bank fits outside the measured bands. */
    private data class Kick(val velocity:V,val follow:Double=.0,val slide:Double=.0,
                            val square:Double=.0,val skim:Double=.0) {
        // Only a full drive can carry this response through a cut to
        // the next rail. The opposite rail sees reversed side rotation.
        fun afterCut(before:V,n:V,first:Int,edge:Int,slip:Double,base:V):V {
            val across=-(before dot n)
            val tangent=n.normal()
            val along=before dot tangent
            if (skim>0 && edge==(first xor 1) && slip*along<0) {
                val weight=skim*ramp((across/before.length()-.88)/.09)
                val parallel=along+slip.coerceIn(-abs(along),abs(along))
                return base+(n*(across*EARLY_NORMAL)+tangent*parallel-base)*weight
            }
            if (square>0 && (first<2)!=(edge<2)) {
                val weight=square*ramp((before.length()-2.0)/.8)
                return base+(n*(across*.75)+tangent*(along*.88)-base)*weight
            }
            return base
        }
    }

    private fun firstKick(bodies:List<Body>,cue:Body,n:V,base:V,rolling:Boolean,overrun:Double,
                          release:Double,middle:Double,drive:Double,diagonal:Double,
                          drag:Double,ms:Int):Kick? {
        val across=-(cue.v dot n)
        val tangent=n.normal()
        val along=cue.v dot tangent
        val incidence=across/cue.v.length()
        // Keep the full-drive diagonal fit separate from square returns.
        val steep=ramp((incidence-.70)/.15)*(1-drive*ramp((.97-incidence)/.07))
        if (rolling) {
            // A steep rolling bank leaves nearly square, then flattens.
            // Bound the excess normal speed while it settles.
            val weight=middle*steep*ramp(abs(along)/.25)*ramp((across-.90)/.20)
            return if (weight>0) Kick(base,slide=weight*min(1.0,1.25/across)) else null
        }
        if (steep==.0 && drive==.0) return null
        // Bound the run by the time to roll under the same 2/7 law as
        // the integrator. Any visible disk may interrupt it.
        val slip=base-tangent*(cue.rolling dot tangent)
        val run=base.length()*slip.length()*2/(7*drag)
        val gap=interruptedBank(bodies,cue,base.unit(),cue.p-tangent*(along*overrun),run)
        if (gap<=0) return null
        val square=steep*gap*ramp((release-1.4)/.8)
        val skim=drive*gap*ramp((.56-incidence)/.12)*ramp((incidence-.20)/.10)
        // The short diagonal return keeps its measured exit angle but
        // loses more speed before reaching the cut than a free drive.
        val early=gap*ramp(diagonal/.65)*ramp((incidence-.60)/.06)*ramp((160.0-ms)/40)
        if (square+skim+early<=0) return null
        val parallel=along*(drive*(FULL_RAIL_TANGENT+.04)+middle*.915)
        val weight=drive+middle
        var v=base+tangent*((parallel-(base dot tangent)*weight)*square)-n*(across*.05*skim)
        if (early>0) {
            val exit=n*(across*EARLY_NORMAL)+tangent*(along*EARLY_NORMAL*DIAGONAL_TANGENT/FULL_RAIL_NORMAL)
            v+=(exit-v)*early
        }
        return Kick(v,follow=across*.30*max(square,early),square=drive*square,skim=skim)
    }

    /** A step travels less than half a radius even on a full-power break.
     * Projection of overlaps prevents repeated impulses on separating pairs. */
    fun play(initial: List<Ball>, shot: Shot, input: PhysicsInput,
             hz: Int = 360, holes: List<V> = pockets, launch:MeasuredLaunch?=null, white:FirstWhiteContact?=null,
             previewSpeed:Double?=null, firstContactOnly:Boolean=false, expert:PoolExpertModel?=null,
             recordPath:Boolean=true, practice:PracticeTune?=null,releaseSpeed:Double?=null,
             fixedStep:Boolean=false,rejectEvent:((Int,Event)->Boolean)?=null): Trace {
        val model=input.k
        val centreSlideDrag=input.dynamics[PoolParameter.CENTRE_SLIDE_DRAG]
        val releaseOffset=input.dynamics[PoolParameter.RELEASE_OFFSET]
        val impactNormal=input.dynamics[PoolParameter.IMPACT_NORMAL]
        val impactAlong=input.dynamics[PoolParameter.IMPACT_TANGENT]
        val rollDrag=input.dynamics[PoolParameter.ROLL_DRAG]
        require(rejectEvent==null || !recordPath)
        require(previewSpeed==null || launch==null && previewSpeed>0 && previewSpeed<=10)
        require(initial.size in 1..16 && initial.map { it.id }.distinct().size == initial.size)
        require(initial.all { it.id in 0..15 && it.p.x in 0.0..2.0 && it.p.y in 0.0..1.0 && it.radius in .014..0.04 })
        require(shot.angle.isFinite() && shot.power in 0.0..1.0 && shot.spin.length() <= 1.00001)
        require(hz in 240..1200 && holes.size == 6)
        val mouths=PoolMouths.read(holes)?.takeIf { it.recessed }
        val screenRoll=mouths!=null && launch?.drag==null
        val rollingLoss=rollDrag*(practice?.friction ?: 1.0)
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
            fun missedSlide(anchor:Double)=((anchor-measured)*.8).coerceIn(.0,.060*centreSlideDrag)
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
        val fitBanks=calibrated &&
            expert?.has(ExpertKind.NORMAL,0)!=true && expert?.has(ExpertKind.TANGENT,0)!=true
        val freeKick=fitBanks && white==null && practice==null && bodies.size>1
        var closeKick=.0
        val room=if (calibrated) {
            val radius=cue.start.radius
            fun clearance(p:Double,v:Double,limit:Double)=when {
                v>1e-9 -> (limit-radius-p)/v
                v< -1e-9 -> (radius-p)/v
                else -> Double.POSITIVE_INFINITY
            }
            val x=clearance(cue.p.x,axis.x,2.0)
            val y=clearance(cue.p.y,axis.y,1.0)
            val rail=min(x,y)
            val slide=interval*interval*(12.0/49)/centreSlideDrag
            if (freeKick && measured!=null && shot.power in .50.. .75 && rail in .0..2*slide) {
                val bounce=if (x<y) V(-axis.x,axis.y) else V(axis.x,-axis.y)
                val incidence=if (x<y) abs(axis.x) else abs(axis.y)
                val clear=bodies.none { other ->
                    val delta=other.p-cue.p
                    other!==cue && (delta dot axis) in .0..rail &&
                        abs(delta dot axis.normal())<radius+other.start.radius
                }
                if (clear) closeKick=interruptedBank(bodies,cue,bounce,cue.p+axis*rail,slide)*
                    ramp((incidence-.75)/.10)*ramp((2*slide-rail)/slide)
            }
            ramp((rail-slide)/slide)
        } else 0.0
        // At half gauge a 1.22 interval reached the same free roll
        // (~1.07) as a 1.31 interval. Approach the 1.42 anchor plus
        // releaseOffset (1.07 * 7/5), allowing at most 90 ms more slip.
        val half=if (releaseSpeed!=null) .0 else room*ramp((shot.power-.46)/.025)*ramp((.54-shot.power)/.025)*ramp((interval-1.1)/.15)
        val speed=interval+half*((1.42-interval)*.8).coerceIn(.0,.090*centreSlideDrag)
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
        val estimate=releaseSpeed ?: (speed+releaseOffset*fit+drive*(FULL_RELEASE-speed).coerceIn(.0,FULL_CORRECTION)+
            light*(.96+.04*softBand)*(soft-speed).coerceIn(-.20,.35))
        // The measured interval starts after the tip leaves the ball.
        // Between the half and three-quarter anchors, recover at most
        // 120 ms of missed slide towards the existing centre-hit curve.
        // A close kick can finish the first leg before either speed
        // sample. Bound a late interval by the same 5/7 rolling limit
        // used for softer shots. Never correct a release prior twice.
        val middle=if (calibrated && practice==null)
            ramp((shot.power-.50)/.075)*ramp((.75-shot.power)/.075)*ramp((estimate-1.35)/.25) else .0
        val fittedRelease=if (middle>0 && measured!=null) {
            val missed=max(.0,(PoolReleaseCurve.nominal(shot.power,input.dynamics)-estimate)*.8)
            estimate+middle*max(room*min(missed,.12*SLIDE_DRAG),closeKick*min(missed,measured*2/5))
        } else estimate
        // Eight reviewed single-ball centre strikes near 25% had prior
        // intervals .52348–.54464 H/s. Restore the calibrated release
        // anchor only in that measured band, taper into the existing
        // solver outside it, and never change explicit release priors.
        // The signed/local release_25 value remains the single source.
        val soft25=if (solo && practice==null && releaseSpeed==null && measured!=null)
            ramp((shot.power-.21)/.015)*ramp((.28-shot.power)/.02)*
                ramp((measured-.48)/.03)*ramp((.59-measured)/.035) else .0
        val corrected=fittedRelease+soft25*(input.dynamics[PoolParameter.RELEASE_25]-fittedRelease)
        // The reviewed centre strokes started against a cushion. Limit the
        // fit by clearance in radii on any rail, not by a table coordinate.
        // Leave open-table, spin, expert, practice and release-only paths alone.
        val railStart=if (solo && practice==null && measured!=null &&
            expert?.has(ExpertKind.DRAG,0)!=true && shot.power in .71.. .79) {
            val p=cue.p
            val distance=min(min(p.x,2-p.x),min(p.y,1-p.y))
            ramp((2-distance/cue.start.radius)/.75)*
                ramp((shot.power-.71)/.02)*ramp((.79-shot.power)/.02)*
                ramp((measured-2.25)/.25)*ramp((3.35-measured)/.25)
        } else .0
        // The measured history is an interval average. At this gauge the
        // early straight legs support ~3 H/s at the tip. Allow 210 ms of
        // missed slide relative to the 75% prior, retaining interval evidence.
        val speedAtRelease=if (railStart>0) {
            val target=input.dynamics[PoolParameter.RELEASE_75]+.21*centreSlideDrag
            corrected+.90*railStart*(target-corrected)
        } else corrected
        val bankFit=if (fitBanks)
            ramp((speedAtRelease-1.1)/.3)*ramp((1.8-speedAtRelease)/.3)*
                (if (releaseSpeed!=null) 1-light else 1.0) else .0
        // On a diagonal centre strike between half and three-quarter
        // power, the ball can be rolling well before the first rail.
        // Keep the observed short, steep departure and adjacent-rail
        // response through this gap between the two launch fits.
        val rollBankFit=if (fitBanks && white==null) {
            val incidence=min(abs(axis.x),abs(axis.y))
            val diagonal=ramp((incidence-.50)/.15)
            max(bankFit,diagonal*middle*ramp((speedAtRelease-1.4)/.2)*ramp((2.5-speedAtRelease)/.3))
        } else bankFit
        val launchDrag=SLIDE_DRAG+(centreSlideDrag-SLIDE_DRAG)*max(fit,railStart)+(FULL_SLIDE_DRAG-SLIDE_DRAG)*drive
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
        val stepTime = 1.0 / rate
        val spinDecay = exp(-1.25*stepTime)
        val bounds=if (!fixedStep && rejectEvent!=null && screenRoll && shot.spin==V.ZERO && expert==null)
            DoubleArray(bodies.size) else null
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
        // A rolling return after a skim can brush the end bevel
        // even while moving slightly away from the corner.
        fun returningEnd()=solo && freeDrive>0 && events.size==3 && events[0].other<2 &&
            events[1].other==(events[0].other xor 1) && events[2].other>=2
        var diagonal=.0
        var firstWhite=white
        var cueAfterCut=false
        var drivenCut=.0
        var bankCut=.0
        var bankSlip=.0
        var kickCarry:Kick?=null
        var cutRail:Int?=null
        // Signed surface speed from tangential cushion impulses. It is
        // independent of the user's selected spin and survives rapid pairs.
        var railSpin=.0
        val returnDrag=SLIDE_DRAG+railStart*(centreSlideDrag-SLIDE_DRAG)
        var railDrag=returnDrag
        val guidedTarget=if (screenRoll && white!=null) bodies.singleOrNull {
            it.start.id==white.target && it!==cue
        } else null
        while (moving && tick < rate*15) {
            val priorEvents=events.size
            if ((bounds!=null || tick % 64 == 0) && Thread.currentThread().isInterrupted) throw InterruptedException()
            val steps=if (bounds==null) 1 else min(rate*15-tick,
                clearTicks(bodies,bounds,rate,rollingLoss,firstWhite!=null))
            val dt=steps*stepTime
            tick+=steps
            time = (tick * 1000.0/rate).roundToInt()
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
                if (railSpin!=.0) railSpin*=if (steps==1) spinDecay else exp(-1.25*dt)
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
                    val last=events.lastOrNull()
                    val skim=if (railStart>0 && last!=null && last.other>=2)
                        railStart*ramp((160.0-(time-last.ms))/60) else .0
                    mouths.entry(point,step.unit(),r,if (returningEnd()) freeDrive else .0,skim)
                        .also { if(it>=0)b.p=point }
                } else -1
                if (hole >= 0) {
                    b.down = true
                    b.v = V.ZERO
                    events += Event(time,Impact.POCKET,b.start.id,hole,b.p,v,b.v)
                    sample(b)
                    continue
                }
                fun bounce(n: V, depth: Double, edge: Int, jaw:V?=null, bevel:Boolean=false) {
                    if (depth <= 0) return
                    val before = b.v
                    val priorRotation=b.rolling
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
                    // On the first sliding bank the direction settles
                    // sooner than the speed. Keep the calibrated skim,
                    // square, full-gauge and post-contact fits intact.
                    val slidingDiagonal=if (b===cue && freeDrive>0 && freeDrive<1 && events.isEmpty() &&
                        white==null && jaw==null && !rollingRail) {
                        val incidence=-vn/before.length()
                        ramp(freeDrive/.50)*ramp((1-freeDrive)/.25)*ramp((before.length()-4.0)/.6)*
                            ramp((incidence-.40)/.14)*ramp((.78-incidence)/.14)
                    } else .0
                    // A thin cut can put the still-sliding cue into a
                    // rail almost immediately. Its initial exit keeps
                    // nearly the incident angle.
                    val quickCut=if (b===cue && drivenCut>0 && cutRail==null && fitBanks && jaw==null)
                        ramp(before.length()-3.5)*ramp((-vn/before.length()-.75)/.15)*
                            ramp((100.0-(time-events.first().ms))/60) else .0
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
                            // normal and ~.87 of the tangential speed
                            // around 1.6–2.0 table heights/s.
                            // A glancing touch on the end rail may intervene.
                            val returning=if (b===cue && freeDrive>0 && events.size>=2 &&
                                events[0].other==edge && events[1].other==(edge xor 1))
                                freeDrive*ramp((approach-1.1)/.45)*ramp((2.35-approach)/.30)*
                                    ramp((approach/settled.length()-.80)/.15) else .0
                            // The additional tangent loss was only seen
                            // across two uninterrupted opposite banks.
                            val directReturn=if (events.size==2) returning else .0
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
                                tangent*((settled dot tangent)*(along-.07*directReturn-.14*carry-.38*reverse))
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
                            val normal=across+max(weight,pair)*(FULL_RAIL_NORMAL-across)+glancing*(impactNormal-across)
                            // On a direct full-speed bank the white keeps
                            // more of its tangent at shallow incidence.
                            // Carry launch slip through the rail sequence
                            // only while there is motion along the rail.
                            val impactTangent=if (weight>0 && events.isEmpty()) {
                                val movingAlong=ramp(abs(before dot tangent)/SLOW_CUE_LIMIT)
                                railDrag=SLIDE_DRAG+weight*movingAlong*(FULL_SLIDE_DRAG-SLIDE_DRAG)
                                val incidence=-vn/before.length()
                                // A long first run builds up more rotation
                                // along a near-square short cushion.
                                val extra=if (solo && edge<2 && n.y==.0)
                                    .025*ramp((incidence-.95)/.03)*ramp((time-260.0)/100)*
                                        ramp((abs(before dot tangent)-.33)/.12) else .0
                                var parallel=driveTangent(incidence,time,freeDrive)+extra
                                if (freeDrive>0 && white==null && incidence in .62.. .96) {
                                    val blocked=interruptedBank(bodies,cue,(before-n*(2*vn)).unit())
                                    val atImpact=FULL_RAIL_TANGENT+
                                        ramp((.96-incidence)/.20)*(RAIL_TANGENT-FULL_RAIL_TANGENT)
                                    parallel+=blocked*max(.0,atImpact-parallel)
                                }
                                // A square drive released close to a long rail
                                // has not yet built up the usual rotation.
                                val earlySquare=if (edge>=2 && white==null) freeDrive*
                                    ramp((incidence-.94)/.04)*ramp((90.0-time)/30) else .0
                                parallel+(.70-parallel)*earlySquare
                            } else impactAlong+quickCut*(QUICK_CUT_TANGENT-impactAlong)
                            val squareLoss=if (pair>0) .10*pair*ramp((-vn/before.length()-.90)/.07) else .0
                            val fitted=along+weight*(impactTangent-along)+glancing*(FAST_TANGENT-along)-squareLoss
                            val parallel=fitted+slidingDiagonal*max(.0,normal*DIAGONAL_TANGENT/FULL_RAIL_NORMAL-fitted)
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
                            if (rollingRail) rollBankFit else bankFit,light,if (fitBanks) fast else .0,time) else null
                    var rebound=if (bank==null) base+side else base+(bank.velocity-base)*bank.weight
                    var bankSlide=bank?.slide ?: .0
                    val kick=if (freeKick && b===cue && events.isEmpty() && jaw==null && !slowCue)
                        firstKick(bodies,cue,n,rebound,rollingRail,min(dt,-depth/vn),speedAtRelease,middle,freeDrive,
                            slidingDiagonal,railDrag,time) else null
                    if (kick!=null) {
                        rebound=kick.velocity
                        bankSlide=max(bankSlide,kick.slide)
                        kickCarry=kick.takeIf { it.skim>0 || it.square>0 }
                    }
                    if (b===cue && fitBanks && fast>0 && events.size<3) {
                        val direct=if (jaw==null && (events.isEmpty() || rollingRail && diagonal>0))
                            diagonalBank(before,n,edge,events,time,tick*stepTime*7*launchDrag/(2*speedAtRelease),
                                fast,diagonal) else null
                        diagonal=direct?.weight ?: .0
                        if (direct!=null) {
                            rebound+=(direct.velocity-rebound)*direct.weight
                            bankSlide=direct.slide
                        }
                    }
                    if (solo && b===cue && jaw==null && events.isEmpty() && fast>0) {
                        // A near-square first bank at three-quarter power
                        // carries ~.80 of the tangent into the next rail.
                        val square=ramp((-vn/before.length()-.94)/.035)
                        val parallel=(before dot tangent)*impactAlong
                        rebound+=tangent*((parallel-(rebound dot tangent))*fast*square)
                    }
                    // A settled three-quarter centre shot on the short
                    // rail kept more motion toward the opposite end than
                    // the slow-roll fit. The recorded next (long) rail
                    // departure was ~1.12 H/s across the cloth, versus
                    // ~.72 predicted; the first normal is retained as the
                    // next tangent. Do not extend this fit to other balls,
                    // jaws, early slide, or the full-power drive.
                    if (solo && b===cue && jaw==null && events.isEmpty() && rollingRail && edge<2 && fast>0) {
                        val incidence=-vn/before.length()
                        val settledDirect=fast*ramp((shot.power-.60)/.10)*ramp((.88-shot.power)/.08)*
                            ramp((incidence-.78)/.12)*ramp((.985-incidence)/.04)*
                            ramp((before.length()-1.2)/.35)
                        rebound+=n*((-vn*.70-(rebound dot n))*settledDirect)
                    }
                    // Two real near-square, long half-gauge runs on the
                    // recessed table returned much further than the .475
                    // normal fit. The newer clip's post-bank rolling
                    // observation at x=.87H, v=.294H/s implies ~.524H/s
                    // immediately after the right rail, versus .438H/s
                    // from the stored forecast. Preserve .56 of the
                    // incident normal only for this settled, unobstructed
                    // first short-rail return; leave angled banks, balls,
                    // spin and the global rolling drag untouched.
                    if (solo && b===cue && practice==null && jaw==null && events.isEmpty() &&
                        rollingRail && edge<2) {
                        val incidence=-vn/before.length()
                        val longApproach=(b.p-b.start.p).length()
                        val squareReturn=ramp((shot.power-.43)/.04)*ramp((.56-shot.power)/.04)*
                            ramp((incidence-.965)/.025)*ramp((-vn-.72)/.14)*ramp((1.15+vn)/.17)*
                            ramp((longApproach-.85)/.40)
                        rebound+=n*((-vn*input.dynamics[PoolParameter.SQUARE_RETURN]-(rebound dot n))*squareReturn)
                    }
                    var settle=.0
                    if (freeDrive>0 && b===cue && white==null && events.isNotEmpty()) {
                        val chain=driveBank(before,n,edge,time,events,rollingRail)
                        if (chain!=null) {
                            val weight=freeDrive*chain.weight
                            rebound+=(chain.velocity-rebound)*weight
                            bankSlide=chain.slide*weight
                            if (chain.slide>0) settle=weight
                        }
                        val single=if (solo) soloBank(before,n,edge,time,events,rollingRail,b.p,r,impactAlong) else null
                        if (single!=null) {
                            val weight=freeDrive*single.weight
                            rebound+=(single.velocity-rebound)*weight
                            bankSlide+=(single.slide-bankSlide)*weight
                            if (single.slide>0) settle=weight
                        }
                    }
                    if (b===cue && cueAfterCut && !rollingRail && jaw==null)
                        rebound=kickCarry?.afterCut(before,n,events.first().other,edge,bankSlip,rebound) ?: rebound
                    if (bankSlip!=.0 && b===cue && cueAfterCut && !rollingRail && jaw==null &&
                        (events.first().other<2)!=(edge<2)) {
                        // A sliding bank can impart side rotation through
                        // a cut to an adjacent rail. Bound its contribution
                        // by the tangent lost on the first cushion.
                        val along=before dot tangent
                        val weight=drive*ramp((300.0-(time-events.first().ms))/100)*
                            ramp((before.length()-2.0)/.8)*ramp(bankSlip*along/.10)
                        val target=n*(-vn*EARLY_NORMAL)+tangent*(along*FAST_TANGENT+bankSlip)
                        rebound+=(target-rebound)*weight
                    }
                    // On the first rebound of a sliding cut, rotation
                    // into the cushion can still oppose the motion along
                    // it. Apply the reverse-slip loss only on that rail.
                    if (bankCut>0 && b===cue && cueAfterCut && !rollingRail && jaw==null) {
                        val along=before dot tangent
                        val reverse=ramp(-(b.rolling dot tangent)*along/.25)
                        val carry=ramp(((b.rolling dot n)/vn-.60)/.30)
                        val target=n*(-vn*EARLY_NORMAL)+tangent*(along*(model.cushion-.38))
                        rebound+=(target-rebound)*(bankCut*carry*reverse)
                    }
                    // An oblique object still sliding off its first rail
                    // can meet the returning cue by the opposite cushion.
                    if (b.driveSlide>0 && !rollingRail && events.size==1 && events[0].kind==Impact.BALL) {
                        val incidence=-vn/before.length()
                        val weight=b.driveSlide*ramp((incidence-.85)/.05)*ramp((.99-incidence)/.04)*
                            ramp((-vn-2.1)/.8)*ramp((4.4-before.length())/.4)*ramp((time-events[0].ms-70.0)/40)
                        val target=n*(-vn*impactNormal)+tangent*((before dot tangent)*.88)
                        rebound+=(target-rebound)*weight
                    }
                    // A cut into a nearby cushion can still carry the
                    // white quickly across to the opposite rail.
                    if (b===cue && drive>0 && fitBanks && rollingRail && jaw==null &&
                        events.firstOrNull()?.kind==Impact.BALL && events.size in 2..5) {
                        val previous=events.singleOrNull { it.id==0 && it.kind==Impact.CUSHION }
                        if (previous?.other==(edge xor 1) && events.count { it.kind==Impact.BALL }==1) {
                            val weight=drive*ramp((before.length()-1.7)/.7)*ramp((.88+vn/before.length())/.15)*
                                ramp((150.0-(previous.ms-events.first().ms))/70)
                            val target=n*(-vn*.72)+tangent*((before dot tangent)*.97)
                            rebound+=(target-rebound)*weight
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
                    if (b===cue) {
                        bankSlip=if (freeDrive>0 && events.isEmpty() && white==null && jaw==null && !rollingRail)
                            (before-b.v) dot tangent else .0
                    }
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
                        var rotation=tangent*(rollingAlong*retained)
                        if (kick!=null) rotation+=n*kick.follow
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
                                else n*(-vn*impactNormal)+tangent*((before dot tangent)*impactAlong)
                            val change=(impact-b.v)*slide
                            // A partial settled fit must leave the same
                            // fraction of the original rotation in play.
                            val origin=if (settle>0) b.rolling+(b.v-b.rolling)*settle else b.v
                            b.rolling=origin-change*2.5
                            b.v+=change
                        }
                    }
                    if (railStart>0) {
                        // Resolve impact first. Keep the incoming rotation for
                        // the cloth's existing 2/7 slip solver, so it also sees
                        // a second contact before rolling has resumed.
                        val across= -vn
                        val along=before dot tangent
                        val velocity:V
                        val rotation:V
                        if (bevel) {
                            // A deep side-lip return loses both components.
                            velocity=(n*across+tangent*along)*EARLY_NORMAL
                            rotation=priorRotation*.75
                        } else {
                            val friction=.15*across
                            val slip=(along-railSpin)*(1-impactAlong)
                            val loss=slip.coerceIn(-friction,friction)*(if (jaw==null) 1.0 else .5)
                            val normal=impactNormal-(if (jaw==null) .05 else .15)
                            velocity=n*(across*normal)+tangent*(along-loss)
                            rotation=priorRotation+n*(.39*across)
                            railSpin+=2.5*loss
                        }
                        val speed=velocity.length()
                        val limited=if (speed>cap) velocity*(cap/speed) else velocity
                        b.v+=(limited-b.v)*railStart
                        b.rolling+=(rotation-b.rolling)*railStart
                    }
                    b.spin *= .65
                    if (b===cue) {
                        if (rollingRail || jaw!=null) drivenCut=.0
                        cutRail=if (full>0 && cueAfterCut && !rollingRail && jaw==null) edge else null
                        railDrag=if (railStart>0) returnDrag else if (rollingRail || jaw!=null) SLIDE_DRAG
                            else min(railDrag,SLIDE_DRAG+(CONTACT_SLIDE_DRAG-SLIDE_DRAG)*adjacent)
                        firstWhite=null
                        if (events.isNotEmpty()) kickCarry=null
                        cueAfterCut=false
                        bankCut=.0
                    }
                    // At full speed a tick can span half a radius.
                    // Return the unused part of the tick to the outgoing
                    // path, including the change in tangential speed.
                    val resolve=when {
                        railStart>0 -> railStart
                        kick!=null -> 1.0
                        b===cue && white==null && events.size<=2 -> max(freeDrive,slidingDiagonal)
                        quickCut>0 -> drivenCut*quickCut
                        else -> earlyDrive
                    }
                    val residual=if (resolve>0 && depth<= -vn*dt*1.02)
                        min(dt,-depth/vn)*resolve else .0
                    if (residual>0) b.p-=tangent*((before dot tangent)*residual)
                    events += Event(time,Impact.CUSHION,b.start.id,edge,b.p-n*r,before,b.v)
                    sample(b)
                    if (residual>0) b.p+=b.v*residual
                }
                if (b.p.x<r || b.p.x>2-r) {
                    val left=b.p.x<r
                    val bevel=when {
                        screenRoll && b===cue && freeDrive>0 && events.isEmpty() && white==null ->
                            mouths.endNormal(b.p,b.v.unit(),r)
                        screenRoll && returningEnd() -> mouths.returnNormal(b.p,b.v.unit(),r,freeDrive)
                        else -> null
                    }
                    val normal=bevel ?: if (left) V(1.0,.0) else V(-1.0,.0)
                    val depth=if (left) r-b.p.x else b.p.x+r-2
                    bounce(normal,depth/abs(normal.x),if (left) 0 else 1)
                }
                if (b.p.y<r || b.p.y>1-r) {
                    val top=b.p.y<r
                    val tip=if (screenRoll) mouths.sideJaw(b.p,b.v.unit(),r,
                        nearLip=freeDrive>0 && b===cue && events.isEmpty() && white==null,
                        farLip=b===cue && fitBanks && (drivenCut>0 || freeDrive>0 && events.isNotEmpty())) else null
                    val bevel=if (railStart>0 && mouths!=null)
                        mouths.sideBevel(b.p,b.v.unit(),r,railStart) else null
                    if (bevel!=null) {
                        val depth=if (top) r-b.p.y else b.p.y+r-1
                        bounce(bevel,depth/abs(bevel.y),if (top) 2 else 3,bevel=true)
                    } else if (tip!=null) {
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
                            observed.normal(guidedTarget.start.p,cue.start.radius+guidedTarget.start.radius,incoming)!=null)
                            continue
                    }
                    val direction=if (screenRoll && observed!=null && target.start.id==observed.target &&
                        target.v==V.ZERO && target.p==target.start.p &&
                        (cue.p-observed.ghost).length()<cue.start.radius*.85)
                        observed.normal(target.start.p,radii,cue.v.unit(),allowRing=fast>0) else null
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
                    val relativeSpeed=relative.length()
                    val axis=relative.unit(relativeSpeed)
                    val side=d dot axis.normal()
                    // At a cut, a full tick of penetration rotates the normal.
                    // Back up only within this tick, never through a prior hit.
                    val rewind=sqrt(max(0.0,radii*radii-side*side))-(d dot axis)
                    val inStep=mouths!=null && rewind>0 && rewind<=relativeSpeed*dt+1e-6
                    val geometric=if (inStep)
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
                        if (!cueAfterCut || rollingHit || events.size!=1 || freeDrive==.0) {
                            bankSlip=.0
                            kickCarry=null
                        }
                        bankCut=if (white==null && cueAfterCut && !rollingHit && events.size==2) freeDrive else .0
                        if (bankCut>0 && events[0].other>=2 && events[1].other==(events[0].other xor 1)) {
                            // A thick hit just after two sliding banks has
                            // little follow left along the contact normal.
                            val thick=ramp((closing/cue.v.length()-.93)/.05)
                            cue.rolling-=n*((cue.rolling dot n)*bankCut*thick)
                        }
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
                    // Splitting penetration equally loses the relative
                    // motion after impact. At full speed that can reverse
                    // the order of the next ball and cushion. Restore the
                    // unused fraction for fast cue cuts. Keep secondary
                    // object clusters and the square-hit fit unchanged.
                    if (drive>0 && (a===cue || b===cue) && dist<=radii && inStep && relativeSpeed>1.8) {
                        val cut=ramp((.85-closing/relativeSpeed)/.10)
                        val weight=drive*cut*ramp((relativeSpeed-1.8)/.6)
                        val advance=(impulse*(rewind/relativeSpeed)-(geometric*radii-d)*.5)*weight
                        a.p-=advance
                        b.p+=advance
                    }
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
            // A wrong first contact or a scratch cannot be
            // repaired later in this trajectory. Never return it as a stop.
            if (rejectEvent!=null && events.size!=priorEvents) {
                for (i in priorEvents until events.size) if (rejectEvent(i,events[i]))
                    return Trace(emptyList(),events,emptyList(),emptySet(),time,false)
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
