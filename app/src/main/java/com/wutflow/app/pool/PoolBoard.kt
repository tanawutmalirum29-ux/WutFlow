package com.wutflow.app.pool

/** A centre hit on the recessed cloth has a known, nonlinear release
 * curve. Keep this display prior separate from measured intervals. */
private fun PoolMouths.previewRelease(shot:Shot,model:Model):Double? =
    if (recessed && model.practice==null && shot.spin==V.ZERO && shot.power in .10..1.0)
        PoolReleaseCurve.nominal(shot.power,model.dynamics) else null

/** The visible force preview and user-nominated direct aim must use the
 * same power-to-speed curve, guide, spin, friction and collision solver.
 * Keep lab-only expert overrides out of both paths; do not silently change
 * the displayed prediction when a player invokes direct aim. */
internal object PoolPreviewPhysics {
    data class Launch(val speed:Double?,val release:Double?)
    fun launch(mouths:PoolMouths,shot:Shot,model:Model,history:PullHistory?,percent:Int):Launch {
        val prior=mouths.previewRelease(shot,model)
        val speed=if(model.practice==null)
            history?.previewSpeed(percent,model.k.speed,extrapolate=prior==null) else null
        return Launch(speed,prior.takeIf{speed==null})
    }
    fun play(balls:List<Ball>,shot:Shot,model:Model,holes:List<V>,white:FirstWhiteContact?,
             launch:Launch,packed:Boolean=false,recordPath:Boolean=true,fixedStep:Boolean=false,
             rejectEvent:((Int,Event)->Boolean)?=null)=
        PoolPhysics.play(balls,shot,model,holes=holes,white=white,previewSpeed=launch.speed,
            firstContactOnly=packed,practice=model.practice,releaseSpeed=launch.release,recordPath=recordPath,
            fixedStep=fixedStep,rejectEvent=rejectEvent)
}

/** Display coordinates are attached to this frame's list indices, never
 * painted numbers. No calculated endpoint enters an observation or a label. */
internal data class BoardLine(val index:Int,val cue:Boolean,val radius:Double,
    val points:List<V>,val potted:Boolean,val pocket:V?=null)
internal data class BoardContact(val ms:Int,val surface:V)
internal data class BoardPlan(val lines:List<BoardLine>,val target:Int?,val calibrated:Boolean,
    val contacts:List<BoardContact>,val previewPct:Int?=null,val fromHistory:Boolean=false,
    val contactOnly:Boolean=false) {
    companion object {
        fun fromTrace(balls:List<Ball>,trace:Trace,calibrated:Boolean,showShortCue:Boolean=false,
                      pockets:List<V> = emptyList()):BoardPlan {
            val hit=trace.events.firstOrNull { it.kind==Impact.BALL && (it.id==0 || it.other==0) }
            val target=hit?.let { e ->
                balls.indexOfFirst { it.id==if (e.id==0) e.other else e.id }.takeIf { it>=0 }
            }
            val paths=balls.mapIndexedNotNull { index,b ->
                val events=trace.events.filter { it.id==b.id || it.kind==Impact.BALL && it.other==b.id }
                val end=trace.end.single { it.id==b.id }.p
                if (events.isEmpty() && b.id!=0 && end==b.p) return@mapIndexedNotNull null
                val stamps=events.mapTo(mutableSetOf()) { it.ms }
                val points=mutableListOf(b.p)
                var last=0
                for (s in trace.path) {
                    if (s.id!=b.id) continue
                    // Retain exact collisions, rail changes, spin curvature
                    // and the true solver endpoint, without retaining a Trace.
                    if (s.ms !in stamps && !(b.id==0 && s.ms-last>=100)) continue
                    if ((s.p-points.last()).length()>.002) {
                        points+=s.p
                        last=s.ms
                    }
                }
                // A disk already on the lip can drop on the next tick.
                // Keep the pocket marker even with no visible travel.
                if ((end-points.last()).length()>.002 ||
                    points.size==1 && (b.id in trace.potted || showShortCue && b.id==0))
                    points+=end
                else if (points.size>1) points[points.lastIndex]=end
                // Resolve the solver's pocket index before a later frame
                // reorders the wells or hides one behind a disk.
                val pocket=events.firstOrNull { it.kind==Impact.POCKET }?.let { pockets.getOrNull(it.other) }
                if (points.size<2) null else BoardLine(index,b.id==0,b.radius,points,b.id in trace.potted,pocket)
            }
            // Surface points differ from both ball centres. Preserve every
            // secondary contact, even if one ball barely moves afterwards.
            val contacts=trace.events.filter { it.kind==Impact.BALL }.map { BoardContact(it.ms,it.contact) }
            return BoardPlan(paths,target,calibrated,contacts)
        }

        /** A pulled but not yet locally calibrated cue can still be previewed
         * using the installed model. This never creates a calibrated forecast. */
        fun estimate(d:Detection,model:Model,previousPocket:V?=null,soloFormula:Boolean=false):BoardPlan? {
            val pull=d.ui.pull?.takeIf { it in .035..1.0 } ?: return null
            val angle=d.ui.aimAngle ?: d.ui.cueAngle ?: return null
            val holes=d.pockets+listOfNotNull(previousPocket)
            val mouths=PoolMouths.read(holes) ?: return null
            if (d.packed || d.missingBlockers || d.balls.size !in 1..16) return null
            val cue=d.balls.indexOfFirst { it.number==0 && it.confidence>=.74 }
            if (cue<0) return null
            var next=1
            val balls=d.balls.mapIndexed { index,b ->
                Ball(if (index==cue) 0 else next++,b.center,b.radius)
            }
            val white=d.ui.guide?.let { g->balls.getOrNull(g.target)?.let { FirstWhiteContact(it.id,g.centre,g.cueExit,g.objectExit) } }
            // Only simultaneous optical tip + colour evidence can override
            // raw shaft travel. A button request or pointer is never force.
            val force=d.ui.verifiedPower ?: if(soloFormula && d.positionsOnly && balls.size==1)
                (pull/GaugeSample.ACTIVE_FRACTION).coerceIn(0.0,1.0) else pull
            val shot=Shot(angle,force,d.ui.spin ?: V.ZERO)
            val release=if (d.ui.verifiedPower!=null) mouths.previewRelease(shot,model) else null
            val trial=soloFormula && d.positionsOnly && white==null && PoolSoloFormula.applicable(balls,shot,model,holes)
            val trace=if(trial)PoolSoloFormula.playOrNull(balls,shot,model,holes) ?: return null
                else PoolPhysics.play(balls,shot,model,holes=holes,white=white,releaseSpeed=release)
            return if (trace.stopped) fromTrace(balls,trace,false,pockets=holes) else null
        }
    }
}


/** One preview per observer. Compare to the last SOLVED geometry, not
 * the preceding frame. Subpixel noise cannot accumulate into aim lag.
 * Reordering detections remaps the result back to current frame indices. */
internal class PoolPreview(private val model:Model,private val soloFormula:()->Boolean={false}) {
    private data class Input(val balls:List<Ball>,val shot:Shot,val holes:List<V>,val white:FirstWhiteContact?,
                             val percent:Int,val speed:Double?,val packed:Boolean,val table:Bounds,
                             val target:Int?,val recessed:Boolean,val trial:Boolean)
    private var last:Input?=null
    private var cached:PoolFocus?=null
    private var aim:PoolAim?=null
    fun reset() { last=null; cached=null; aim=null }

    private fun reuse(input:Input,pixels:Pixels?):PoolFocus? {
        val old=last ?: return null
        val f=cached ?: return null
        if (input==old) return f
        if (input.trial!=old.trial || input.shot.power!=old.shot.power || input.table!=old.table || input.percent!=old.percent || input.speed!=old.speed ||
            input.packed!=old.packed || input.recessed!=old.recessed || input.shot.spin!=old.shot.spin ||
            input.balls.size!=old.balls.size || (input.white==null)!=(old.white==null)) return null
        val delta=kotlin.math.abs(Math.IEEEremainder(input.shot.angle-old.shot.angle,360.0))
        val cue=old.balls.single { it.id==0 }
        // A ring overlapping the cue amplifies a one-pixel error in either
        // centre. Only independent shaft pixels can justify a wider window.
        val close=old.white?.let { (it.ghost-cue.p).length()<4*cue.radius }==true
        if (delta>(if (close) 3.0 else .65)) return null
        val still=pixels?.let { aim?.stationary(it) }==true
        if (!still && delta>.045) return null
        val tolerance=minOf(.0025,.9/input.table.h)
        // A verified obscured pocket can be appended in a different order.
        val pocketNoise=if (still) .018 else tolerance
        if (old.holes.any { p -> input.holes.none { (it-p).length()<=pocketNoise } }) return null
        val mapping=IntArray(old.balls.size)
        var changed=false
        var used=0
        for ((i,b) in old.balls.withIndex()) {
            // The same outline must remain within a fraction of its radius
            // of the SOLVED position, even over a long sequence of frames.
            val drift=when {
                !still -> tolerance
                b.id==0 -> b.radius*.25
                else -> b.radius*.75
            }
            val radiusNoise=if (still) b.radius*.24 else tolerance*.65
            val j=input.balls.indexOfFirst { next ->
                (b.id==0)==(next.id==0) && (next.p-b.p).length()<=drift &&
                    kotlin.math.abs(next.radius-b.radius)<=radiusNoise
            }
            if (j<0 || used and (1 shl j)!=0) return null
            used=used or (1 shl j)
            mapping[i]=j
            if (i!=j) changed=true
        }
        if (old.target?.let { mapping[it] }!=input.target) return null
        if (old.white!=null && input.white!=null) {
            fun sameRay(a:V?,b:V?)=if (a==null || b==null) a==b else (a-b).length()<.003
            val limit=if (still) cue.radius*(if (close) .38 else .18) else tolerance
            if ((old.white.ghost-input.white.ghost).length()>limit) return null
            if (!still && (!sameRay(old.white.objectExit,input.white.objectExit) ||
                !sameRay(old.white.cueExit,input.white.cueExit))) return null
        }
        if (!changed) return f
        val board=f.board ?: return null
        return f.copy(target=f.target?.let { mapping[it] },board=board.copy(
            target=board.target?.let { mapping[it] },lines=board.lines.map { it.copy(index=mapping[it.index]) }))
    }

    fun update(d:Detection,percent:Int,previousPocket:V?,history:PullHistory?,pixels:Pixels?,exact:Boolean=false):PoolFocus? {
        val result=solve(d,percent,previousPocket,history,pixels,exact)
        if (result?.board==null) reset()
        return result
    }

    private fun solve(d:Detection,percent:Int,previousPocket:V?,history:PullHistory?,pixels:Pixels?,exact:Boolean):PoolFocus? {
        val angle=PoolFocus.previewHeading(d) ?: return null
        if (!angle.isFinite() || d.ui.placing || percent !in 1..100 || d.balls.size !in 1..16) return null
        val cue=d.balls.indices.singleOrNull { d.balls[it].number==0 && d.balls[it].confidence>=.74 } ?: return null
        val direction=PoolFocus.direction(d,pixels) ?: return null
        val holes=d.pockets+listOfNotNull(previousPocket)
        // A geometrically identified first blocker may already touch a
        // second ball, making its zero-length ray unavailable. The full
        // physics trace can resolve that contact rather than hide preview.
        val touching=direction.target?.let { index ->
            val hit=d.balls[index]
            d.balls.indices.any { it!=index && it!=cue &&
                (d.balls[it].center-hit.center).length()<=hit.radius+d.balls[it].radius+.006 }
        }==true
        val marked=d.ui.prohibited!=null && direction.target!=null &&
            PoolProhibition.target(d)==d.balls[direction.target]
        val mouths=PoolMouths.read(holes) ?: return direction
        if (d.missingBlockers || direction.end=="UNCERTAIN" ||
            direction.end=="BALL" && direction.route==null && !d.packed && d.ui.guide?.target!=direction.target &&
            !touching && !marked)
            return direction
        var next=1
        val balls=d.balls.mapIndexed { i,b -> Ball(if (i==cue) 0 else next++,b.center,b.radius) }
        val white=d.ui.guide?.let { g ->
            val target=balls.getOrNull(g.target) ?: return direction
            if (target.id==0 || direction.target!=g.target) return direction
            FirstWhiteContact(target.id,g.centre,g.cueExit,g.objectExit)
        }
        val spin=d.ui.spin ?: V.ZERO
        if (spin.length()>1.00001 || balls.any { it.radius !in .014.. .04 ||
            it.p.x !in 0.0..2.0 || it.p.y !in 0.0..1.0 }) return direction
        val nominal=Shot(angle,percent/100.0,spin)
        val trial=soloFormula() && d.positionsOnly && white==null && !d.packed && PoolSoloFormula.applicable(balls,nominal,model,holes)
        // An actual pulled gauge is more reliable than the preset. At
        // rest, keep the selected force; never infer from the next shot.
        val shot=if(trial)nominal.copy(power=d.ui.verifiedPower?.takeIf{it in .035..1.0} ?: nominal.power) else nominal
        val launch=PoolPreviewPhysics.launch(mouths,shot,model,history,percent)
        val speed=launch.speed
        val input=Input(balls,shot,holes,white,percent,speed,d.packed,d.table,direction.target,mouths.recessed,trial)
        // During final assist verification never show a visually similar but
        // previously solved heading as if it were the current forecast.
        if(!exact || input==last)reuse(input,pixels)?.let { return it }
        val trace=if(trial)PoolSoloFormula.playOrNull(balls,shot,model,holes) ?: return direction
            else PoolPreviewPhysics.play(balls,shot,model,holes,white,launch,input.packed)
        val opening=input.packed && trace.events.lastOrNull()?.kind==Impact.BALL
        if (!trace.stopped && !opening) return direction
        val result=PoolFocus.fromTrace(balls,trace,percent,!trial && speed!=null,holes)
        aim=pixels?.let { PoolAim(it,d.table,balls[cue],angle,direction.path.last()) }
        last=input
        cached=result
        return result
    }
}
