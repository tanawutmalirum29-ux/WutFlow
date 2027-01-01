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
        return requireNotNull(job.solution)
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
    @Test fun shortAndLongShotsChooseDifferentForcesAndVerifyDisplayedPocket() {
        val near=board(V(1.0,.40),V(1.0,.12))
        val far=board(V(1.0,.92),V(1.0,.62))
        val soft=plan(near);val hard=plan(far)
        assertTrue("short ${soft.percent}, long ${hard.percent}",soft.percent<hard.percent)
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
        assertTrue(adjusted.percent>1)
        assertEquals(1,adjusted.route.pocket)
        verifyPreview(d,adjusted)
        val cancelled=DirectShot(d,1,1,75,autoPower=true)
        assertNull(cancelled.solve(model,history,expert){true})
        assertNull(cancelled.solution)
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
}
