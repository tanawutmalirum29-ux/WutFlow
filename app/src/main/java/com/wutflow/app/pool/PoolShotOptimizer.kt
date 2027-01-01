package com.wutflow.app.pool

import kotlin.math.*

internal data class LabChoice(val route:LabRoute,val percent:Int,val spin:V,val score:Double,
    val key:String,val exploring:Boolean,val stablePots:Int=0,val depth:Int=1) {
    fun shot(angle:Double=route.angle,offset:Int=0)=Shot(angle,(percent+offset)*.01,spin)
}

/** Match the disks one-to-one by position, even when scan order changes.
 * The cue cannot trade places with an object. No predicted positions enter
 * the match. The reference is discarded as soon as the shot is released. */
internal fun matchingDisk(frame:Detection,base:Reading,turningFrom:Detection?=null,
                          recheckOnly:Boolean=false):Int? {
    // The shaft can cover a disk just behind the white. Its fitted centre
    // can shift a few pixels as the shaft turns. Only tolerate this during
    // rotation. Both the target check and the final forecast stay strict.
    fun underStick(d:Detection):Boolean {
        val stick=d.ui.cueAngle ?: return false
        val aim=d.ui.aimAngle ?: return false
        if (abs(PoolAutoAim.error(stick,aim))>2.0) return false
        val cue=d.balls.singleOrNull { it.number==0 } ?: return false
        val offset=base.center-cue.center
        val axis=V.direction(stick)
        return -(offset dot axis) in 2*base.radius..6*base.radius &&
            abs(offset dot axis.normal())<base.radius
    }
    // The painted exit through the contacted ball can also cross its
    // neighbour. Use the observed short branch, never a simulated route.
    fun underGuide(d:Detection):Boolean {
        val guide=d.ui.guide ?: return false
        val axis=guide.objectExit ?: return false
        val target=d.balls.getOrNull(guide.target) ?: return false
        if (target.number==0 || axis.length() !in .99..1.01 ||
            (target.center-guide.centre-axis*(2*base.radius)).length()>base.radius*.6) return false
        val offset=base.center-guide.centre
        return (offset dot axis) in base.radius..6*base.radius &&
            abs(offset dot axis.normal())<base.radius
    }
    fun nearRing(d:Detection)=recheckOnly && d.ui.contact?.let {
        (it-base.center).length()<=6*base.radius
    }==true
    // The slash can overlap the black disk while turning away from
    // it. Only tolerate jitter between two independently dark outlines.
    // No such allowance applies to the target or final release.
    fun nearMark(d:Detection)=d.ui.prohibited?.let { (it-base.center).length()<3*base.radius }==true
    val darkOverlap=turningFrom!=null && frame.positionsOnly && base.darkDisk &&
        (nearMark(frame) || nearMark(turningFrom))
    val covered=turningFrom!=null && frame.positionsOnly && base.number==null &&
        (underStick(turningFrom) || underStick(frame) || underGuide(turningFrom) || underGuide(frame) ||
            nearRing(turningFrom) || nearRing(frame))
    return frame.balls.indices.singleOrNull { i ->
        val seen=frame.balls[i]
        val tolerance=base.radius*(if (covered || darkOverlap && seen.darkDisk) .55 else .34)
        (seen.number==0)==(base.number==0) && abs(seen.radius-base.radius)<base.radius*.25 &&
            (seen.center-base.center).length()<tolerance
    }
}

// Display tint 8 and a dark anonymous disk both warrant protection.
// A numbered cue can also look dark under a hand or guide.
internal val Reading.blackCandidate get()=number!=0 && (darkDisk || number==8 || tint==8)

internal fun Detection.positionBodies():List<Ball> {
    var slot=0
    return balls.map { Ball(if (it.number==0) 0 else ++slot,it.center,it.radius) }
}

/** Speculative work belongs to one ball selection, never to a gesture.
 * The single solver thread publishes only completed candidates. A pocket
 * tap preempts the remaining work and runs a fresh simulation either way. */
internal class AimPreparation(private val d:Detection,private val target:Int,private val power:Int) {
    private val bodies=d.positionBodies()
    private val candidates=java.util.concurrent.atomic.AtomicReferenceArray<DirectShot.Solution?>(d.pockets.size)

    fun prepare(model:Model,history:PullHistory,expert:PoolExpertModel,atlas:AtlasLibrary?=null,
                cancelled:()->Boolean) {
        val ordered=d.pockets.indices.sortedBy {
            PoolShotPlanner.direct(bodies,d.pockets,target,it)?.difficulty ?: Double.MAX_VALUE
        }
        for (i in ordered) {
            if (cancelled()) return
            val job=DirectShot(d,target,i,power,autoPower=true)
            job.solve(model,history,expert,atlas,cancelled) ?: continue
            if (cancelled()) return
            candidates.set(i,job.solution)
        }
    }

    fun candidate(current:Detection,index:Int,pocket:Int):DirectShot.Solution? {
        if (index!=target || pocket !in d.pockets.indices || d.table!=current.table ||
            d.ui.spin!=current.ui.spin || current.balls.any { it.remembered } ||
            d.balls.any { it.remembered } || d.balls.size!=current.balls.size ||
            d.pockets.size!=current.pockets.size) return null
        val hint=candidates.get(pocket) ?: return null
        if (d.pockets==current.pockets && bodies==current.positionBodies()) return hint
        // A stationary disk or rim can quantize one pixel differently.
        // A direct shot may reuse a force and a cut offset only. Rebuild
        // its geometry on the solver thread; rail routes require exact fits.
        if (hint.route.indirect || d.pockets.indices.any { (d.pockets[it]-current.pockets[it]).length()>.004 } ||
            d.balls.indices.any {
                val before=d.balls[it]
                val now=current.balls[it]
                before.number!=now.number || (before.center-now.center).length()>.003 || abs(before.radius-now.radius)>.0005
            }) return null
        return hint
    }
}

/** A user-nominated ball/pocket. Automatic aim chooses the force
 * and direct or one-rail trajectory, never a different ball/pocket or shot.
 * Both selection and final confirmation use the visible preview physics. */
internal class DirectShot(val frame:Detection,val target:Int,val pocket:Int,val percent:Int,
                          val verify:Boolean=false,val excludedShots:List<Pair<Double,Int>> = emptyList(),
                          val autoPower:Boolean=false,val chosen:LabRoute?=null,val allowIndirect:Boolean=autoPower,
                          private val rejectedAngles:List<Double> = emptyList(),private val prepared:Solution?=null) {
    data class Solution(val route:LabRoute,val angle:Double,val percent:Int,val atlasSeed:Boolean=false)
    @Volatile var solution:Solution?=null
        private set
    var simulations=0
        private set
    var usedAtlas=false
        private set
    var verifiedRails=0
        private set
    private var verifiedModel:Model?=null
    fun confirmedWith(model:Model)=verifiedModel==model && solution!=null
    var usedPreparation=false
        private set

    /** On a rejected direct lock the new painted exit tells us which
     * side of the target we actually hit. Project the cue onto that
     * incoming line, allowing only the transverse error of the two rims.
     * Use the fit for a new direct search only. No measurement, rail shot
     * or verification inherits the correction. */
    private fun refitDirect(balls:List<Ball>,selected:Ball):List<Ball> {
        val ui=frame.ui
        if (verify || rejectedAngles.isEmpty()) return balls
        val heading=ui.aimAngle ?: return balls
        val guide=ui.guide ?: return balls
        if (abs(PoolAutoAim.error(rejectedAngles.last(),heading))>PoolAutoAim.TOLERANCE) return balls
        val normal=frame.measuredNormal(target) ?: return balls
        if (PoolFocus.direction(frame)?.target!=target) return balls
        val cue=balls.singleOrNull { it.id==0 } ?: return balls
        val axis=V.direction(heading)
        val radii=selected.radius+cue.radius
        val contact=selected.p-normal*radii
        val side=axis.normal()
        val delta=(contact-cue.p) dot side
        val h=frame.table.h
        if (((contact-cue.p) dot axis)*h<2 || abs(delta)*h>1.5 ||
            (contact-guide.centre).length()*h>1.5 || abs((guide.centre-cue.p) dot side)*h>1.5) return balls
        val start=cue.p+side*delta
        if (minOf(start.x,2-start.x,start.y,1-start.y)<cue.radius ||
            balls.any { it!==cue && (it.p-start).length()<it.radius+cue.radius }) return balls
        return balls.map { if (it===cue) it.copy(p=start) else it }
    }

    fun solve(model:Model,history:PullHistory,expert:PoolExpertModel,cancelled:()->Boolean={false}):Double? =
        solve(model,history,expert,null,cancelled)

    @Suppress("UNUSED_PARAMETER")
    fun solve(model:Model,history:PullHistory,expert:PoolExpertModel,atlas:AtlasLibrary?,
              cancelled:()->Boolean={false}):Double? {
        solution=null
        verifiedModel=null
        simulations=0
        usedAtlas=false
        usedPreparation=false
        if(cancelled() || frame.packed || frame.missingBlockers)return null
        val mouths=PoolMouths.read(frame.pockets) ?: return null
        val balls=frame.positionBodies()
        val selected=balls.getOrNull(target)?.takeUnless{it.id==0} ?: return null
        val spin=frame.ui.spin ?: V.ZERO
        if(pocket !in frame.pockets.indices)return null
        val ratio=PoolNomination.ratio(mouths,model)
        // Most nominated pockets are direct. Do not enumerate banks/kicks
        // across other pockets before testing the nominated direct path.
        val directBalls=if (mouths.recessed) refitDirect(balls,selected) else balls
        val direct=PoolShotPlanner.direct(directBalls,frame.pockets,target,pocket)
        val entrance=PoolShotPlanner.direct(directBalls,frame.pockets,target,pocket,mouths)
        // Do not turn a precision estimate into a claim that no path
        // exists. Short legs need corroboration after rotating, when the
        // corresponding guide actually becomes visible.
        fun readable(route:LabRoute)=frame.table.h>=260 && route.approach*frame.table.h>=2
        val paths by lazy(LazyThreadSafetyMode.NONE) { PoolCombinations(balls,frame.pockets,ratio) }
        val indirectRoutes by lazy(LazyThreadSafetyMode.NONE) {
            paths.indirect(selected,pocket).distinctBy{Triple(it.angle,it.kick,it.bankRail)}
        }
        val routes=sequence {
            if(verify && chosen!=null) yield(chosen.copy(ball=selected.id,pocket=pocket))
            else {
                // Preserve a working centre line. On retry the old line
                // has already failed with the live guide, so try the
                // physical opening first. Both precede every rail shot.
                val lines=if (rejectedAngles.isEmpty()) listOfNotNull(direct,entrance)
                    else listOfNotNull(entrance,direct)
                yieldAll(lines.distinctBy { it.angle })
                if(allowIndirect && !cancelled())yieldAll(indirectRoutes)
            }
        }.filter(::readable)
        // These are invariant for a force on this snapshot (spin, measured
        // history and model fixed). Do not rescan the same history per angle.
        val launches=HashMap<Int,PoolPreviewPhysics.Launch>()
        fun prediction(route:LabRoute,angle:Double,force:Int):Trace? {
            if(cancelled())return null
            val white=if(verify && route.kick==null)frame.ui.guide?.let { g ->
                val hit=balls.getOrNull(g.target) ?: return null
                if(g.target!=target || hit.id==0)return null
                FirstWhiteContact(hit.id,g.centre,g.cueExit,g.objectExit)
            } else null
            if(verify && route.kick!=null && frame.ui.guide!=null)return null
            val shot=Shot(angle,force/100.0,spin)
            val launch=launches.getOrPut(force){PoolPreviewPhysics.launch(mouths,shot,model,history,force)}
            val reject:(Int,Event)->Boolean={ i,e -> PoolNomination.rejects(route,i,e) }
            simulations++
            // Fail at the first irreversible mismatch, even in verification.
            // Only search may batch empty ticks. A viable verification
            // still runs to rest at the same fixed step as the preview.
            val bodies=if (route.indirect) balls else directBalls
            val trace=PoolPreviewPhysics.play(bodies,shot,model,frame.pockets,white,launch,
                recordPath=false,fixedStep=verify,rejectEvent=reject)
            return trace.takeIf { PoolNomination.made(it,route,checkedEvents=true) }
        }
        fun makes(route:LabRoute,angle:Double,force:Int)=prediction(route,angle,force)!=null
        fun accept(route:LabRoute,angle:Double,force:Int):Double {
            solution=Solution(route,angle,force,usedAtlas)
            return angle
        }
        fun rejected(angle:Double,force:Int)=excludedShots.any {
            it.second==force && abs(PoolAutoAim.error(angle,it.first))<=PoolAutoAim.TOLERANCE
        }
        fun exhausted(angle:Double)=rejectedAngles.any {
            abs(PoolAutoAim.error(angle,it))<=PoolAutoAim.TOLERANCE
        }
        if(verify){
            val angle=frame.ui.aimAngle ?: return null
            if (exhausted(angle)) return null
            val route=routes.firstOrNull() ?: return null
            // Once aligned, keep the observed white-line direction.
            // A small change of power may repair the forecast without another
            // turn. Only a successful simulation can authorize that power.
            val powers=if(autoPower) (listOf(percent)+(5..100 step 5).sortedBy{abs(it-percent)}).distinct()
                else listOf(percent)
            for(force in powers) {
                if(cancelled())return null
                if (rejected(angle,force)) continue
                val result=prediction(route,angle,force) ?: continue
                if (cancelled()) return null
                verifiedRails=result.events.count { it.kind==Impact.CUSHION }
                verifiedModel=model
                return accept(route,angle,force)
            }
            return null
        }
        if(prepared!=null && autoPower && excludedShots.isEmpty() && rejectedAngles.isEmpty() &&
            prepared.route.ball==selected.id && prepared.route.pocket==pocket) {
            val route=if (prepared.route.indirect)
                prepared.route.takeIf { allowIndirect && entrance==null && direct==null }
            else listOfNotNull(entrance,direct).minByOrNull { abs(PoolAutoAim.error(it.angle,prepared.route.angle)) }
            if (route!=null && readable(route)) {
                val angle=(route.angle+PoolAutoAim.error(prepared.angle,prepared.route.angle)+360)%360
                if (makes(route,angle,prepared.percent)) {
                    usedPreparation=true
                    usedAtlas=prepared.atlasSeed
                    return accept(route,angle,prepared.percent)
                }
            }
        }
        // A new nomination may borrow a seed. A rejected angle, a manual
        // force and an optical verification must stand on their own.
        val search=if (atlas!=null && atlas.model==model && mouths.recessed && autoPower &&
            excludedShots.isEmpty() && rejectedAngles.isEmpty() && frame.balls.none { it.remembered }) {
            val cue=balls.singleOrNull { it.id==0 } ?: return null
            val hints=atlas.nearest(balls,selected,PoolMouths.slot(frame.pockets[pocket]),spin)
            if (hints.isEmpty()) null else AtlasSearch(hints,cue.radius+selected.radius,cancelled,::prediction)
        } else null
        fun fromAtlas(s:Solution):Double? {
            if (cancelled()) return null
            usedAtlas=true
            return accept(s.route,s.angle,s.percent)
        }
        if (search!=null) {
            search.direct(direct?.takeIf(::readable),entrance?.takeIf(::readable))?.let { return fromAtlas(it) }
        }
        var triedBanks=false
        fun lookUpBanks():Solution? {
            if (triedBanks || search==null || !allowIndirect || cancelled()) return null
            triedBanks=true
            val caroms=if (search.hasCarom && balls.size>2)
                paths.caroms(selected,pocket).filter { r ->
                    r.relayRail==null && balls.indexOfFirst { it.id==r.second }
                        .let { it>=0 && !frame.balls[it].blackCandidate }
                } else emptyList()
            return search.indirect((indirectRoutes+caroms).filter(::readable))
        }
        // Lower powers first for direct/short routes. If a rail path needs
        // more energy, continue up to full force. Refine only real forecasts
        // that could pot; the selected power is never inferred from distance alone.
        val powers=if(autoPower)(10..100 step 10).toList()+ (5..95 step 10).toList() else listOf(percent)
        var fallback:Solution?=null
        var bestCost=Int.MAX_VALUE
        for(route in routes){
            // Do not skip the ordinary direct search for a cached bank.
            if (route.indirect && fallback==null) lookUpBanks()?.let { return fromAtlas(it) }
            val offsets=if(route.indirect) doubleArrayOf(0.0,.003,-.003,.006,-.006,.012,-.012,.020,-.020)
                else doubleArrayOf(0.0,.0015,-.0015,.003,-.003,.005,-.005)
            val angles=offsets.map { Math.toDegrees(atan2(it,route.approach)) }.toMutableList()
            // The gap between coarse samples can span an entire bank. Try
            // a few nearby headings before settling for extra rebounds.
            if (route.bank && route.kick==null)
                angles.addAll(1,listOf(.03,-.03,.07,-.07,.13,-.13))
            for(delta in angles){
                val angle=(route.angle+delta+360)%360
                if(exhausted(angle))continue
                for(force in powers){
                    if(cancelled())return null
                    if(rejected(angle,force))continue
                    val trace=prediction(route,angle,force) ?: continue
                    val tolerance=PoolAutoAim.TOLERANCE
                    fun holds(error:Double)=makes(route,(angle-error+360)%360,force) &&
                        makes(route,(angle+error+360)%360,force)
                    if(holds(tolerance))return accept(route,angle,force)
                    val extra=if (!route.bank) 0 else trace.events.count {
                        it.kind==Impact.CUSHION && it.id==selected.id ||
                            it.kind==Impact.BALL && (it.id==selected.id || it.other==selected.id)
                    }-2 // first contact and the requested bank
                    val cost=if (route.bank && holds(.03)) extra*2 else extra*2+1
                    if(cost<bestCost) {
                        bestCost=cost
                        fallback=Solution(route,angle,force)
                    }
                }
            }
            // If the nominal direct result can pot, prefer it to a long bank;
            // the actual observed heading still has to pass a new forecast.
            if(fallback!=null && (bestCost<=1 || route.kick!=null))break
        }
        if (cancelled()) return null
        if (fallback==null) lookUpBanks()?.let { return fromAtlas(it) }
        return fallback?.let{accept(it.route,it.angle,it.percent)}
    }
}

/** One bounded search per stationary table. Expand in small batches so
 * fresh frames can veto the entire search before any device action. */
internal class PoolShotOptimizer(private val d:Detection,private val settings:LabSettings,
    val model:Model,private val history:PullHistory,private val expert:PoolExpertModel,
    private val memory:PoolExperiment,prohibited:List<Reading> = emptyList(),
    highlighted:List<Reading> = emptyList(),private val layout:StudyLayout?=null) {
    // The solver needs distinct keys for contacts. In position mode each
    // object gets a temporary slot, unrelated to its printed number. Do
    // not export those slots as labels or pass them to the learner.
    val byPosition=d.positionsOnly || !d.ready
    private val bodies=if (byPosition) d.positionBodies() else d.known
    private val play=settings.mode==LabMode.PLAY && d.positionsOnly
    // Reserve legal first contacts and continuations by observed location.
    // Unlit bodies still block paths and participate in every collision.
    private val lit=if (play && !settings.untimed && highlighted.isNotEmpty()) bodies.filter { b ->
        b.id!=0 && highlighted.any { (it.center-b.p).length()<it.radius*.75 }
    }.mapTo(mutableSetOf()) { it.id } else null
    // A temporary slot is not a ball number. If the practice table
    // has no confirmed black, protect unresolved colours until the next
    // clear observation. The last remaining object is always eligible.
    private val unresolvedBlack=settings.untimed && d.balls.none { it.blackCandidate }
    private val black=if (byPosition) bodies.indices.filter { i ->
        val b=d.balls[i]
        b.darkDisk || b.number==8 || settings.untimed &&
            (b.blackCandidate || unresolvedBlack && b.number==null && b.tint==null)
    }.mapTo(mutableSetOf()) { bodies[it].id } else setOf(8)
    private val obstacles=if (byPosition) bodies.indices.filter { i ->
        val b=d.balls[i]
        if (lit!=null && bodies[i].id!=0 && bodies[i].id !in lit) true
        else if (bodies[i].id in black) d.balls.any { it!==b && it.number!=0 }
        else settings.group!=LabGroup.OPEN && b.number?.let { settings.group.accepts(it) }!=true
    }.mapTo(mutableSetOf()) { bodies[it].id } else null

    // A prohibition concerns the first hit only. Do not remove these
    // bodies, or make a later collision with one invalidate the shot.
    private val denied=bodies.indices.filter { i ->
        bodies[i].id!=0 && prohibited.any { (it.center-bodies[i].p).length()<it.radius*.75 }
    }.mapTo(mutableSetOf()) { bodies[it].id }
    fun excludes(b:Reading)=bodies.any {
        (it.id in denied || obstacles?.contains(it.id)==true) && (it.p-b.center).length()<b.radius*.75
    }
    fun shortCut(r:LabRoute):Boolean {
        if (r.indirect || r.pocket==null || PoolAutoAim.resolved(r.approach,d.table.h)) return false
        val practice=play && settings.untimed && !settings.learning && layout==null
        if (!practice && lit?.contains(r.ball)!=true) return false
        if (PoolAutoAim.shortRange(r.approach,d.table.h)) return true
        // Sub-60 px practice cuts need positive evidence even to enter
        // the shortlist. Re-test at the larger angular spread and require
        // another painted exit at the final lock.
        val guide=d.ui.guide ?: return false
        return practice && d.table.h>=260 && r.approach*d.table.h>=2 &&
            guide.objectExit!=null && bodies.getOrNull(guide.target)?.id==r.ball
    }
    private fun allowed(r:LabRoute)=r.ball !in denied && layout?.accepts(r)!=false &&
        (PoolAutoAim.resolved(r.approach,d.table.h) || shortCut(r))

    fun target(frame:Detection,c:LabChoice):Int? {
        if (c.route.ball in denied || obstacles?.contains(c.route.ball)==true) return null
        val base=bodies.indexOfFirst { it.id==c.route.ball }
        if (base<0) return null
        return matchingDisk(frame,d.balls[base])?.takeIf { i ->
            val seen=frame.balls[i]
            (!seen.darkDisk && !(settings.untimed && seen.blackCandidate)) ||
                frame.balls.none { it!==seen && it.number!=0 }
        }
    }
    private val railOnly=layout?.cueOnly==true
    private fun legal(trace:Trace,c:LabChoice):Boolean {
        if (railOnly) {
            // Solo practice measures the first rail without nominating a pot.
            if (!trace.stopped || trace.potted.isNotEmpty() || trace.end.singleOrNull()?.id!=0) return false
            val first=trace.events.firstOrNull() ?: return layout?.soloPower!=null
            return first.kind==Impact.CUSHION && first.id==0 && first.other==c.route.kick
        }
        return c.route.ball !in denied && PoolUncertainty.safe(trace,c.route,settings.group,obstacles,black)
    }

    fun safe(trace:Trace,c:LabChoice)=legal(trace,c) &&
        (railOnly || !(c.route.indirect || shortCut(c.route)) || PoolUncertainty.pot(trace,c.route))

    private val exploring=if (settings.learning) memory.state.has("curriculum") else memory.explore(settings)
    private val candidates=ArrayDeque<LabChoice>()
    private data class Evaluated(val choice:LabChoice,val trace:Trace)
    private val ranked=mutableListOf<Evaluated>()
    private val finalists=ArrayDeque<Evaluated>()
    private var searchedChains=false
    private val recessed=PoolMouths.read(d.pockets)?.recessed==true
    private val ratio=if (recessed) PoolPhysics.RAIL_TANGENT/PoolPhysics.RAIL_NORMAL else 1.0/model.k.cushion
    private val speeds=mutableMapOf<Int,Double?>()
    private var refining=false
    private var contactOnly=false
    private var directPot=false
    private var winnerMade=false
    var simulations=0
        private set
    var steps=0
        private set
    var expedited=false
        private set
    var winner:LabChoice?=null
        private set
    var done=false
        private set

    fun speed(pct:Int):Double? {
        // A measured-history override would mask the approved launch
        // curve and give the two sides of a comparison different inputs.
        if (model.practice!=null) return null
        if (pct !in speeds) speeds[pct]=memory.curve.at(pct.toDouble())?.speed ?: history.previewSpeed(pct,model.k.speed)
        return speeds[pct]
    }

    init {
        require(model.practice==null || settings.untimed)
        require(layout==null || settings.learning && settings.untimed && layout.matches(d))
        require(!d.packed && (if (railOnly) bodies.size==1 else bodies.size in 2..16) && bodies.count { it.id==0 }==1)
        val routes=if (railOnly) listOf(requireNotNull(layout).railRoute(d)).filter(::allowed)
            else PoolShotPlanner.routes(bodies,d.pockets,settings.group,obstacles,
            bankRatio=ratio,includeBanks=!play || settings.learning).filter(::allowed)
        // Cover distinct targets before taking alternate routes.
        val shortlist=(routes.distinctBy { it.ball }+routes.take(4)+routes.filter { it.bank }.take(2)).distinct()
        enqueue(shortlist)
    }

    private fun canStart(id:Int)=id !in denied && (obstacles?.let { id !in it } ?: settings.group.accepts(id))

    private fun combinations():List<LabRoute> {
        // Only the first target has to belong to us. A later disk can
        // serve as a deflector or a receiver, even if it was marked red.
        val targets=bodies.filter { it.id!=0 && it.id !in black }
        val options=PoolCombinations(bodies,d.pockets,ratio).routes(targets,::canStart)
            .filter(::allowed).sortedBy { !canStart(it.finisher) }
        // Reserve slots for different types before filling by difficulty.
        return (options.distinctBy { it.kind }.take(8)+options).distinct().take(14)
    }

    private fun enqueue(shortlist:List<LabRoute>) {
        val spin=requireNotNull(d.ui.spin)
        val spins=if (!contactOnly && settings.spin && d.ui.spinButton!=null) buildList {
            add(spin)
            add(V.ZERO)
            add(V(-.25,0.0))
            add(V(.25,0.0))
            add(V(0.0,-.25))
            add(V(0.0,.25))
            if (settings.learning) for (x in listOf(-.22,.22)) for (y in listOf(-.22,.22)) add(V(x,y))
            if (recessed) {
                add(V(0.0,-.55))
                add(V(0.0,.55))
            }
        }.distinct() else listOf(spin)
        // Reserve full spin comparisons for a small set of distinct
        // routes. A blocked table cannot multiply every leg by every tip.
        val vary=if (play && spins.size>1) {
            (shortlist.distinctBy { it.kind }+shortlist).distinct().take(6).toSet()
        } else null
        val variants=mutableListOf<LabChoice>()
        val current=d.ui.aimAngle
        val ordered=if (play && current!=null) shortlist.sortedBy {
            abs(PoolAutoAim.error(it.angle,current))
        } else shortlist
        for (r in ordered) {
            // Fixed power restricts the actual candidates. Perturbations in
            // refine() are simulations only and can never replace a candidate.
            val levels=layout?.soloPower?.let {
                require(settings.allowsPower(it))
                listOf(it)
            } ?: if (settings.fixed) listOf(settings.target) else if (layout!=null) {
                listOf(100,85,70,95).map { it*settings.cap/100 }.filter { it>=10 }.distinct()
            } else {
                val desired=(.55+.42*r.distance+.2*r.cut).coerceAtMost(2.5)
                val mid=(memory.curve.at(desired,true)?.percent?.roundToInt()
                    ?: (100*desired/model.k.speed).roundToInt()).coerceAtLeast(15).coerceAtMost(settings.cap)
                if (contactOnly || r.indirect) listOf(mid,(mid+settings.cap)/2,settings.cap).distinct()
                else listOf((mid*.7).roundToInt(),mid,settings.cap).distinct()
            }
            // Compare spin at the working speed, then sample alternative
            // powers without multiplying the entire search by seven.
            val working=if (levels.size==1 || r.indirect) levels.first() else levels[1]
            for (power in levels) for (s in if ((layout!=null || power==working) && (vary==null || r in vary)) spins else listOf(spin)) {
                if (layout!=null && (layout.spin-s).length()>.10) continue
                val key=memory.key(r,power,s)
                val choice=LabChoice(r,power,s,0.0,key,exploring)
                if (play && (power!=working || s!=spin)) variants+=choice else candidates+=choice
            }
        }
        // First compare each route at its working power and current tip.
        // Spin and alternative powers can never starve later targets.
        candidates.addAll(variants)
    }

    private fun simulate(c:LabChoice,offset:Int=0,delta:Double=0.0):Trace {
        simulations++
        val pct=(c.percent+offset).coerceIn(1,settings.cap)
        return PoolForecast.lab(d,bodies,model,c.shot(c.route.angle+delta,pct-c.percent),speed(pct),expert,false)
    }

    private fun assess(c:LabChoice) {
        val trace=simulate(c)
        if (!safe(trace,c)) return
        val made=PoolUncertainty.pot(trace,c.route)
        val novelty=memory.uncertainty(c.key)
        val turn=if (play) abs(PoolAutoAim.error(c.route.angle,d.ui.aimAngle ?: c.route.angle)) else 0.0
        // At stream latency a long turn costs several feedback cycles.
        // Prefer a short rotation between otherwise comparable pot lines.
        val turnCost=.10*turn+.08*max(0.0,turn-45)
        val potScore=when {
            exploring -> if (made) 18.0 else 0.0
            made && (c.route.finisher==c.route.ball || canStart(c.route.finisher)) -> 70.0
            trace.potted.any(::canStart) -> 40.0
            made -> 4.0
            else -> 0.0
        }
        val priority=if (settings.learning && exploring)
            StudyPlan.priority(memory.state.getJSONObject("curriculum"),c) else .0
        val powerReview=if (layout!=null && layout.soloPower==null && c.percent==listOf(100,85,70,95)[layout.level]*settings.cap/100) 8.0 else 0.0
        val score=potScore+priority+powerReview+
            PoolUncertainty.next(trace,d.pockets,settings.group,obstacles)-c.route.difficulty-c.percent*.035-turnCost-
            (if (play) memory.cuePenalty(c.key) else 0.0)+
            if (exploring) 45*novelty+min(6,trace.events.size) else -3*novelty
        // Only five finalists survive. Keep those simulations without
        // retaining full paths or replaying the nominal shot in refine().
        val at=ranked.indexOfFirst { it.choice.score<score }.let { if (it<0) ranked.size else it }
        if (at<5) {
            ranked.add(at,Evaluated(c.copy(score=score),trace))
            if (ranked.size>5) ranked.removeAt(5)
        }
    }

    // Greedy continuations are planning estimates only. Every actual next
    // stroke starts a new search using the observed positions.
    private fun refine(entry:Evaluated) {
        val c=entry.choice
        var trace=entry.trace
        val made=PoolUncertainty.pot(trace,c.route)
        val indirect=c.route.indirect
        var pots=if (made) 1 else 0
        val spread=PoolAutoAim.uncertainty(c.route.approach,d.table.h)
        for (sign in listOf(-1,1)) {
            val test=simulate(c,sign*2,sign*spread)
            if (!legal(test,c)) return
            if (PoolUncertainty.pot(test,c.route)) pots++
        }
        // Keep an indirect route only when the exact sequence pots on
        // the nominal shot and at least one side. Both sides must be legal.
        if (!railOnly && (indirect || shortCut(c.route)) && pots<2) return
        if (!indirect && made) directPot=true
        var depth=1
        while (depth<settings.depth && trace.potted.any(::canStart)) {
            val balls=trace.end.filterNot { it.id in trace.potted }
            val r=PoolShotPlanner.routes(balls,d.pockets,settings.group,obstacles).firstOrNull() ?: break
            val shot=Shot(r.angle,c.percent*.01)
            simulations++
            val next=PoolPhysics.play(balls,shot,model.k,holes=d.pockets,previewSpeed=speed(c.percent),expert=expert,recordPath=false,practice=model.practice)
            if (!PoolUncertainty.safe(next,r,settings.group,obstacles,black) || !PoolUncertainty.pot(next,r)) break
            depth++
            trace=next
        }
        val result=c.copy(score=c.score+pots*(if (exploring) 1.0 else 8.0)+3*(depth-1),
            stablePots=pots,depth=depth)
        if (result.score>(winner?.score ?: Double.NEGATIVE_INFINITY)) {
            winner=result
            winnerMade=made
        }
    }
    fun step(elapsedMs:Long=0,lowTime:Boolean=false) {
        if (done) return
        steps++
        val start=System.nanoTime()
        fun yieldFrame()=play && System.nanoTime()-start>=35_000_000L
        // On a slow capture stream refine a promising pot now. Keep the
        // untested alternatives queued if either perturbation is unsafe.
        val hurry=play && (lowTime || elapsedMs>=600)
        if (!refining && candidates.isNotEmpty()) {
            for (i in 0 until min(if (play) 16 else 4,candidates.size)) {
                assess(candidates.removeFirst())
                if (hurry && (i>=2 || candidates.isEmpty()) && ranked.firstOrNull()?.let { e ->
                        PoolUncertainty.pot(e.trace,e.choice.route)
                    }==true) {
                    expedited=true
                    refining=true
                    if (yieldFrame()) return
                    break
                }
                if (i>=1 && yieldFrame()) return
            }
            if (!refining && (candidates.isNotEmpty() || lit==null && steps==1 || !play)) return
        }
        if (finalists.isEmpty()) {
            refining=true
            finalists.addAll(ranked)
            ranked.clear()
        }
        while (finalists.isNotEmpty()) {
            val entry=finalists.removeFirst()
            // No remaining finalist can beat the incumbent even with all
            // three pots and every configured continuation.
            val ceiling=entry.choice.score+24+3*(settings.depth-1)
            if (play && ceiling<=(winner?.score ?: Double.NEGATIVE_INFINITY)) {
                finalists.clear()
                break
            }
            refine(entry)
            // First prefer a pot surviving both offsets. A short clock
            // alone must not force a weaker line on the very first pass.
            val requiredPots=if (elapsedMs>=1_200) 2 else 3
            if (hurry && winnerMade && (winner?.stablePots ?: 0)>=requiredPots) {
                expedited=true
                done=true
                return
            }
            if (finalists.isNotEmpty() && (!play || yieldFrame())) return
        }
        if (candidates.isNotEmpty()) {
            refining=false
            return
        }
        // Defer indirect routes until the direct shortlist fails or
        // the user chose to explore in the physics lab.
        if (layout==null && !searchedChains && (!directPot || exploring) && (play || !byPosition)) {
            searchedChains=true
            refining=false
            val banks=if (play) PoolShotPlanner.routes(bodies,d.pockets,settings.group,obstacles,bankRatio=ratio)
                .asSequence().filter { it.bank && allowed(it) }.take(8).toList() else emptyList()
            enqueue(banks+combinations())
            if (candidates.isNotEmpty()) return
        }
        if (layout==null && play && winner==null && !contactOnly) {
            // Try a bounded set of direct hits only after the pocket search
            // fails. Use the same power, perturbation and final shot gates.
            contactOnly=true
            refining=false
            ranked.clear()
            val hits=PoolShotPlanner.routes(bodies,d.pockets,settings.group,obstacles,contactOnly=true)
                .filter(::allowed)
            enqueue((hits.distinctBy { it.ball }.take(4)+hits).distinct().take(8))
            if (candidates.isNotEmpty()) return
        }
        done=true
    }

    // Draw the selected route during rotation. Its nominal simulation has
    // no measured white guide and must never stand in for freeze().
    private var planned:PoolFocus?=null
    fun preview(frame:Detection):PoolFocus? {
        val c=winner ?: return null
        if (!done || !play || frame.ui.placing || frame.balls.size!=bodies.size) return null
        val map=IntArray(bodies.size) { i -> matchingDisk(frame,d.balls[i],d) ?: return null }
        if (map.toSet().size!=bodies.size) return null
        val focus=planned ?: run {
            val speed=speed(c.percent)
            val trace=PoolPhysics.play(bodies,c.shot(),model.k,holes=d.pockets,previewSpeed=speed,expert=expert,practice=model.practice)
            PoolFocus.fromTrace(bodies,trace,c.percent,speed!=null,d.pockets).copy(basis="AUTO").also { planned=it }
        }
        val board=focus.board ?: return null
        val target=focus.target?.let { map[it] }
        return focus.copy(target=target,board=board.copy(target=target,
            lines=board.lines.map { it.copy(index=map[it.index]) }))
    }

    fun freeze(frame:Detection,c:LabChoice,other:Model?=null):Trace? {
        if (frame.ui.placing || frame.ui.aimOnly || frame.ui.prohibited!=null || c.route.ball in denied) return null
        val shot=Shot(requireNotNull(frame.ui.aimAngle),c.percent*.01,requireNotNull(frame.ui.spin))
        val aligned=arrayOfNulls<Ball>(frame.balls.size)
        for (i in bodies.indices) {
            val j=matchingDisk(frame,d.balls[i]) ?: return null
            val b=frame.balls[j]
            if (aligned[j]!=null || !byPosition && b.number!=bodies[i].id) return null
            aligned[j]=Ball(bodies[i].id,b.center,b.radius)
        }
        if (aligned.any { it==null }) return null
        // Bank nominations use the original pocket order, even if a
        // re-detected well now appears last. Use fresh coordinates only.
        val current=if (c.route.indirect) frame.copy(pockets=d.pockets.map { hole ->
            frame.pockets.singleOrNull { (it-hole).length()<.018 } ?: return null
        }) else frame
        return PoolForecast.lab(current,aligned.requireNoNulls().toList(),other ?: model,shot,
            if (other==null) speed(c.percent) else null,expert,true)
    }
}
