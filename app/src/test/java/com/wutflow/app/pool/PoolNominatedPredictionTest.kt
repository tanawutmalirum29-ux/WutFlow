package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class PoolNominatedPredictionTest {
    private val model=PoolCourse.baseline
    private val history=PullHistory()
    private val expert=PoolExpertModel()
    private fun board(cue:V,target:V,vararg other:V):Detection {
        val balls=listOf(Reading(0,cue,.03,.97),Reading(null,target,.03,.35))+
            other.map{Reading(null,it,.03,.35)}
        return Detection(Bounds(122,136,902,526),PoolPhysics.pockets,balls,
            Indicators(270.0,270.0,null,spin=V.ZERO,meter=Bounds(39,195,43,474),pull=0.0),positionsOnly=true)
    }
    private fun plan(d:Detection,pocket:Int=1):DirectShot.Solution {
        val job=DirectShot(d,1,pocket,75,autoPower=true)
        assertNotNull(job.solve(model,history,expert))
        return requireNotNull(job.solution).also { assertTrue(it.percent in WP_QUICK_POWER_LEVELS) }
    }
    private fun observed(d:Detection,plan:DirectShot.Solution):Detection {
        val aligned=d.copy(ui=d.ui.copy(aimAngle=plan.angle,cueAngle=plan.angle,contact=null))
        val focus=requireNotNull(PoolFocus.direction(aligned))
        return aligned.copy(ui=aligned.ui.copy(contact=focus.path.last()))
    }
    private fun verifyPreview(d:Detection,plan:DirectShot.Solution) {
        val view=observed(d,plan)
        val preview=requireNotNull(PoolPreview(model).update(view,plan.percent,null,history,null,exact=true))
        val board=requireNotNull(preview.board)
        val line=requireNotNull(board.lines.firstOrNull{it.index==1})
        assertTrue(line.potted)
        assertEquals(d.pockets[requireNotNull(plan.route.pocket)],line.pocket)
        val verified=DirectShot(view,1,requireNotNull(plan.route.pocket),plan.percent,verify=true,chosen=plan.route)
        assertNotNull(verified.solve(model,history,expert))
    }
    @Test fun bestPocketUsesObservedSlotsAndRejectsConcealedBlockers() {
        val d=board(V(1.0,.84),V(1.0,.25),V(.25,.4))
        for (view in listOf(d,d.copy(pockets=d.pockets.reversed()))) {
            val solution=plan(view,DirectShot.BEST_POCKET)
            assertEquals(1,solution.route.ball)
            assertEquals(d.pockets[1],view.pockets[requireNotNull(solution.route.pocket)])
            verifyPreview(view,solution)
        }
        val hidden=d.copy(balls=d.balls.dropLast(1)+d.balls.last().copy(remembered=true))
        for (view in listOf(hidden,d.copy(pockets=d.pockets.dropLast(1)))) {
            val job=DirectShot(view,1,DirectShot.BEST_POCKET,75,autoPower=true)
            assertNull(job.solve(model,history,expert))
            assertNull(job.solution)
        }
        val stopped=DirectShot(d,1,DirectShot.BEST_POCKET,75,autoPower=true)
        var polls=0
        assertNull(stopped.solve(model,history,expert) { ++polls>5 })
        assertNull(stopped.solution)
    }

    @Test fun preparationCanOnlySeedAFreshSolveForTheOriginalSelection() {
        val d=board(V(1.0,.84),V(1.0,.25))
        val cache=AimPreparation(d,1,75)
        cache.prepare(model,history,expert) { cache.candidate(d,1,1)!=null }
        val hint=requireNotNull(cache.candidate(d,1,1))
        val moved=d.copy(balls=d.balls.map { it.copy(center=it.center+V(.01,.0)) })
        assertNull(cache.candidate(moved,1,1))
        assertNull(cache.candidate(d.copy(pockets=d.pockets.reversed()),1,1))
        assertNull(cache.candidate(d.copy(ui=d.ui.copy(spin=V(.1,.0))),1,1))
        assertNull(cache.candidate(d.copy(balls=d.balls.reversed()),1,1))
        assertNull(cache.candidate(d,0,1))
        val job=DirectShot(d,1,1,75,autoPower=true,prepared=hint)
        assertNull(job.solution)
        assertNotNull(job.solve(model,history,expert))
        assertTrue(job.usedPreparation)
        verifyPreview(d,requireNotNull(job.solution))
        val jitter=board(V(1.0,.84),V(1.002,.25))
        val recheck=DirectShot(jitter,1,1,75,autoPower=true,prepared=requireNotNull(cache.candidate(jitter,1,1)))
        assertNotNull(recheck.solve(model,history,expert))
        assertNotEquals(hint.angle,requireNotNull(recheck.solution).angle,1e-6)
        verifyPreview(jitter,requireNotNull(recheck.solution))
        val stopped=AimPreparation(d,1,75)
        stopped.prepare(model,history,expert) { true }
        assertNull(stopped.candidate(d,1,1))
    }

    @Test fun exhaustedMeasuredHeadingCannotBeRetriedAtAnotherPowerOrFromCache() {
        val d=board(V(1.0,.84),V(1.0,.25))
        val previous=plan(d)
        val next=DirectShot(d,1,1,75,autoPower=true,allowIndirect=false,
            rejectedAngles=listOf(previous.angle),prepared=previous)
        val nextAngle=next.solve(model,history,expert)
        assertFalse(next.usedPreparation)
        assertTrue(nextAngle==null || kotlin.math.abs(PoolAutoAim.error(nextAngle,previous.angle))>PoolAutoAim.TOLERANCE)
    }

    @Test fun rejectsAForceThatPotsBothTheNominatedBallAndWhite() {
        val holes=listOf(V(-.02,-.02),V(1.0,-.04),V(2.02,-.02),V(-.02,1.02),V(1.0,1.04),V(2.02,1.02))
        val base=board(V(.483,.902),V(1.032,.249))
        val d=base.copy(pockets=holes,balls=base.balls.map { it.copy(radius=.0295) })
        val choice=plan(d,2)
        fun simulate(force:Int):Trace {
            val shot=Shot(choice.angle,force/100.0,V.ZERO)
            val launch=PoolPreviewPhysics.launch(requireNotNull(PoolMouths.read(holes)),shot,model,history,force)
            return PoolPreviewPhysics.play(d.positionBodies(),shot,model,holes,null,launch,recordPath=false)
        }
        val scratch=simulate(40)
        assertTrue(PoolUncertainty.pot(scratch,choice.route))
        assertTrue(0 in scratch.potted)
        val safe=simulate(choice.percent)
        assertTrue(PoolUncertainty.pot(safe,choice.route))
        assertFalse(0 in safe.potted)
    }

    @Test fun rejectedImpactsAreNeverReportedAsFinalPositions() {
        val d=board(V(1.0,.84),V(1.0,.25))
        val shot=Shot(270.0,.4,V.ZERO)
        val cancelled=PoolPhysics.play(d.positionBodies(),shot,model.k,recordPath=false,rejectEvent={ _,_->true })
        assertFalse(cancelled.stopped)
        assertTrue(cancelled.end.isEmpty())
        assertTrue(cancelled.potted.isEmpty())
        assertTrue(cancelled.events.isNotEmpty())
        val actual=PoolPhysics.play(d.positionBodies(),shot,model.k,recordPath=false)
        assertTrue(actual.stopped)
        assertEquals(actual.events.first(),cancelled.events.first())
    }

    @Test fun clearTableBatchesPreserveFixedStepContactsStopsAndPockets() {
        val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
            V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
        val balls=board(V(.56,.35),V(.24,.59),V(.9,.62),V(1.24,.45),V(1.4,.4)).positionBodies()
        val outcomes=mutableSetOf<Impact>()
        for (angle in listOf(0.0,8.0,38.0,103.6,144.0,147.0,249.0,321.0)) {
            for (power in listOf(.15,.30,.60,.75,.95,1.0)) {
                val shot=Shot(angle,power)
                val speed=SoloPractice.nominal(power)
                val fixed=PoolPhysics.play(balls,shot,model.k,holes=holes,releaseSpeed=speed)
                val verified=PoolPhysics.play(balls,shot,model.k,holes=holes,releaseSpeed=speed,
                    recordPath=false,fixedStep=true,rejectEvent={ _,_->false })
                assertEquals(fixed.copy(path=emptyList()),verified)
                if (fixed.events.size>1) {
                    val failed=PoolPhysics.play(balls,shot,model.k,holes=holes,releaseSpeed=speed,
                        recordPath=false,fixedStep=true,rejectEvent={ i,_->i==0 })
                    assertEquals(fixed.events.first(),failed.events.first())
                    assertTrue(failed.duration<fixed.duration)
                    assertFalse(failed.stopped)
                    assertTrue(failed.end.isEmpty() && failed.potted.isEmpty())
                }
                val search=PoolPhysics.play(balls,shot,model.k,holes=holes,releaseSpeed=speed,
                    recordPath=false,rejectEvent={ _,_->false })
                assertEquals(fixed.stopped,search.stopped)
                assertEquals(fixed.duration,search.duration)
                assertEquals(fixed.potted,search.potted)
                assertEquals(fixed.events.size,search.events.size)
                for ((a,b) in fixed.events.zip(search.events)) {
                    outcomes+=a.kind
                    assertEquals(a.kind,b.kind)
                    assertEquals(a.ms,b.ms)
                    assertEquals(a.id,b.id)
                    assertEquals(a.other,b.other)
                    assertTrue((a.contact-b.contact).length()<1e-7)
                }
                for ((a,b) in fixed.end.zip(search.end)) assertTrue((a.p-b.p).length()<1e-7)
            }
        }
        assertEquals(Impact.entries.toSet(),outcomes)
    }

    @Test fun shortAndLongShotsChooseDifferentForcesAndVerifyDisplayedPocket() {
        // The coarser presets may round two distances into the same safe tier.
        val near=board(V(1.0,.22),V(1.0,.12))
        val far=board(V(1.0,.92),V(1.0,.62))
        val soft=plan(near);val hard=plan(far)
        assertEquals(25,soft.percent);assertEquals(50,hard.percent)
        verifyPreview(near,soft);verifyPreview(far,hard)
        val power=PowerPractice(75)
        assertTrue(power.selectAimPower(soft.percent));assertEquals(soft.percent,power.target)
    }
    @Test fun blockedDirectCanChooseABankOrKickButNeverAnotherPocket() {
        val holes=PoolPhysics.pockets.map{V(it.x+(it.x-1)*.024,it.y+(it.y-.5)*.055)}
        val d=board(V(.6,.1),V(.7,.8)).copy(pockets=holes)
        assertNull(PoolShotPlanner.direct(d.positionBodies(),d.pockets,1,1))
        val chosen=plan(d)
        assertTrue(chosen.route.indirect)
        assertEquals(1,chosen.route.pocket)
        verifyPreview(d,chosen)
    }
    @Test fun cueKickSelectsItsOwnForceAndVerifiesTheSameNominatedPocket() {
        val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
        val d=board(V(.55,.85),V(.75,.25),V(.5,.65),V(.4,.35)).copy(pockets=holes)
        val kick=plan(d,0)
        assertNotNull(kick.route.kick)
        assertEquals(0,kick.route.pocket)
        verifyPreview(d,kick)
    }
    @Test fun alignedPredictionRepairsPowerWithoutRotatingAndHonorsManualForce() {
        val d=board(V(1.0,.92),V(1.0,.62))
        val p=plan(d)
        val view=observed(d,p)
        val fixed=DirectShot(view,1,1,1,verify=true,chosen=p.route)
        assertNull(fixed.solve(model,history,expert))
        val adaptive=DirectShot(view,1,1,1,verify=true,chosen=p.route,autoPower=true)
        assertEquals(p.angle,requireNotNull(adaptive.solve(model,history,expert)),1e-8)
        val adjusted=requireNotNull(adaptive.solution)
        assertTrue(adjusted.percent in WP_QUICK_POWER_LEVELS)
        assertEquals(1,adjusted.route.pocket)
        verifyPreview(d,adjusted)
        val cancelled=DirectShot(d,1,1,75,autoPower=true)
        assertNull(cancelled.solve(model,history,expert){true})
        assertNull(cancelled.solution)
    }

    @Test fun automaticAimNeverUsesAnUnlistedStartingForceOrCachedCandidate() {
        val d=board(V(1.0,.84),V(1.0,.25))
        val p=plan(d)
        val hint=p.copy(percent=37)
        val result=DirectShot(d,1,1,37,autoPower=true,prepared=hint)
        assertNotNull(result.solve(model,history,expert))
        assertFalse(result.usedPreparation)
        assertTrue(requireNotNull(result.solution).percent in WP_QUICK_POWER_LEVELS)
        val power=PowerPractice(50)
        assertFalse(power.selectAimPower(37))
        assertEquals(50,power.target)
        for(preset in WP_QUICK_POWER_LEVELS) {
            assertTrue(power.selectAimPower(preset))
            assertEquals(preset,power.target)
        }
    }

    @Test fun exactPreviewNeverReusesPriorDifferentAngle() {
        val d=board(V(1.0,.84),V(1.0,.25))
        val selected=plan(d)
        val view=observed(d,selected)
        val preview=PoolPreview(model)
        val first=requireNotNull(preview.update(view,selected.percent,null,history,null,exact=true))
        val turned=view.copy(ui=view.ui.copy(aimAngle=selected.angle+.15,cueAngle=selected.angle+.15,contact=null))
        val second=requireNotNull(preview.update(turned,selected.percent,null,history,null,exact=true))
        assertNotSame(first,second)
    }

    @Test fun finalPowerRepairCannotReintroduceARejectedPreviewOrAnExhaustedAngle() {
        val d=board(V(1.0,.84),V(1.0,.25))
        val p=plan(d)
        val view=observed(d,p)
        fun verify(auto:Boolean,exhausted:Boolean=false):DirectShot.Solution? {
            val job=DirectShot(view,1,1,p.percent,verify=true,chosen=p.route,autoPower=auto,
                excludedShots=listOf((p.angle+.06) to p.percent),
                rejectedAngles=if (exhausted) listOf(p.angle) else emptyList())
            job.solve(model,history,expert)
            return job.solution
        }
        assertNull(verify(auto=false))
        assertNull(verify(auto=true,exhausted=true))
        val other=requireNotNull(verify(auto=true))
        assertNotEquals(p.percent,other.percent)
        assertTrue(other.percent in WP_QUICK_POWER_LEVELS)
        assertEquals(p.angle,other.angle,.0)
        verifyPreview(d,other)
    }
}
