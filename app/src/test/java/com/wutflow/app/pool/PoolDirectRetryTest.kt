package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

/** Reduced geometry from WP 1.4.0. The resting positions and the game
 * guide come from separate frames. The device's pull history is unknown. */
class PoolDirectRetryTest {
    private val model=Model("1.0.2",Coefficients(2.24,.64,.82,.95,.12001))
    private val history=PullHistory()
    private val expert=PoolExpertModel()
    private val holes=listOf(V(-.02026,-.01378),V(.99872,-.04627),V(2.01972,-.01327),
        V(-.02008,1.02171),V(.9994,1.03775),V(2.0077,1.01542))
    private val radius=.0295
    private fun table(cue:V,objectBall:V)=Detection(Bounds(122,136,901,525),holes,
        listOf(Reading(0,cue,radius,.98),Reading(null,objectBall,radius,.35)),
        Indicators(meter=Bounds(39,195,43,474),pull=.0),positionsOnly=true)
    private fun Detection.aligned(angle:Double,shaft:Double,ring:V,exit:Double?,stub:Double?=null)=
        copy(ui=ui.copy(aimAngle=angle,cueAngle=shaft,contact=ring,guide=WhiteContact(1,ring,
            stub?.let { V.direction(it) },exit?.let { V.direction(it) })))
    private fun lock(d:Detection,heading:Double=requireNotNull(d.ui.aimAngle)):AimStep {
        val motor=PoolAutoAim()
        fun read()=motor.read(d,heading,1,shortCut=true,practice=true,sharedAssist=true)
        repeat(3) { assertNotEquals(AimStep.Locked,read()) }
        return read()
    }
    private fun DirectShot.result():DirectShot.Solution? {
        solve(model,history,expert)
        return solution
    }
    private fun retry(d:Detection,pocket:Int):DirectShot.Solution {
        val angle=requireNotNull(d.ui.aimAngle)
        val failed=DirectShot(d,1,pocket,40,verify=true,autoPower=true,allowIndirect=false)
        assertNull(failed.result())
        val job=DirectShot(d,1,pocket,40,autoPower=true,rejectedAngles=listOf(angle),
            excludedShots=listOf(angle to 40))
        val chosen=requireNotNull(job.result())
        assertFalse(chosen.route.indirect)
        assertEquals(1,chosen.route.ball)
        assertEquals(pocket,chosen.route.pocket)
        assertTrue(abs(PoolAutoAim.error(chosen.angle,angle))>PoolAutoAim.TOLERANCE)
        // The rejected optical frame can never verify a proposed correction.
        assertNull(DirectShot(d,1,pocket,chosen.percent,verify=true,chosen=chosen.route,
            autoPower=true,rejectedAngles=listOf(angle)).result())
        return chosen
    }

    @Test fun separatingTheTwoRimFitsByOnePixelDoesNotRejectAnOtherwiseConfirmedShot() {
        val d=table(V(1.10142,.13882),V(.49294,.15938))
            .aligned(176.3033,176.7287,V(.55246,.17171),192.0176)
        assertEquals(AimStep.Locked,lock(d))
        val checked=requireNotNull(DirectShot(d,1,0,40,verify=true,autoPower=true).result())
        assertFalse(checked.route.indirect)
        assertEquals(176.3033,checked.angle,1e-8)
        val bad=requireNotNull(d.ui.guide).copy(objectExit=V.direction(45.0))
        assertNotEquals(AimStep.Locked,lock(d.copy(ui=d.ui.copy(guide=bad))))
        assertNotEquals(AimStep.Locked,lock(d.copy(ui=d.ui.copy(cueAngle=null))))
        assertNotEquals(AimStep.Locked,lock(d.copy(ui=d.ui.copy(guide=bad.copy(target=0)))))
        assertNotEquals(AimStep.Locked,lock(d.copy(balls=d.balls.map { it.copy(remembered=true) })))
        assertNotEquals(AimStep.Locked,lock(d,176.6))
    }

    @Test fun rejectedObjectExitCanSuggestANewDirectLineButCannotCertifyIt() {
        val d=table(V(.26958,.19537),V(.82156,.51671))
            .aligned(31.1171,30.6963,V(.76520,.49301),24.0403)
        val before=d.positionBodies()
        val choice=retry(d,5)
        assertEquals(before,d.positionBodies())
        // Independent geometry check. Continue from the observed contact
        // line to the proposed heading and require a fresh, exact preview.
        val cue=before[0].p
        val ball=before[1].p
        val side=V.direction(31.1171).normal()
        val contact=ball-V.direction(24.0403)*(2*radius)
        val start=cue+side*((contact-cue) dot side)
        val ray=V.direction(choice.angle)
        val offset=ball-start
        val across=offset dot ray.normal()
        val ghost=start+ray*((offset dot ray)-sqrt(4*radius*radius-across*across))
        val fresh=d.aligned(choice.angle,choice.angle,ghost,(ball-ghost).degrees())
        val preview=requireNotNull(PoolPreview(model).update(fresh,choice.percent,null,history,null,exact=true))
        val lines=requireNotNull(preview.board).lines
        assertTrue(lines.none { it.cue && it.potted })
        assertTrue(lines.any { it.index==1 && it.potted && it.pocket==holes[5] })
        assertNotNull(DirectShot(fresh,1,5,choice.percent,verify=true,chosen=choice.route).result())
        // Turning away or losing the object must discard the fitted origin.
        for (bad in listOf(d.ui.copy(guide=null),d.ui.copy(aimOnly=true),
            d.ui.copy(cueAngle=36.0),d.ui.copy(prohibited=ball),
            d.ui.copy(guide=d.ui.guide!!.copy(target=0)))) {
            assertNull(d.copy(ui=bad).measuredNormal(1))
        }
    }

    @Test fun cueStubAndShortObjectGuideBothLeaveRoomForADirectCut() {
        val cut=table(V(.59306,.25707),V(.30808,.29820))
            .aligned(183.2695,183.2767,V(.32507,.24176),null,196.9863)
        assertEquals("cut",retry(cut,3).route.kind)
        val near=table(V(.18486,.90488),V(.21566,.73265))
            .aligned(264.3254,265.0907,V(.17416,.77404),316.0290,226.0233)
        assertEquals(AimStep.Locked,lock(near))
        assertEquals("cut",retry(near,1).route.kind)
    }

    @Test fun editorReplansAnUnverifiedGuideBeforeAllowingAnotherStroke() {
        val d=table(V(.26958,.19537),V(.82156,.51671))
            .aligned(31.1171,30.6963,V(.76520,.49301),24.0403)
        val screen=LabScreen(1024,576,1280,720)
        val assist=PoolAssistAim()
        var now=1000L
        fun frame()=AssistFrame(screen,now,d,true,true,editor=true)
        fun solve():DirectShot {
            val job=requireNotNull(assist.work)
            assist.solved(job,job.solve(model,history,expert),now)
            return job
        }
        assist.start(frame(),40,now)
        for (point in listOf(d.balls[1].center,holes[5]))
            assist.tap(screen.project(GuideInk.pixel(d.table,point)),now)
        assertFalse(requireNotNull(solve().solution).route.indirect)
        repeat(8) {
            if (assist.work==null) {
                now+=100
                assertNull(assist.observe(frame(),PoolTurnGuard.Signal.UNKNOWN,now))
            }
            assertTrue(assist.blocksShot)
        }
        val verify=solve()
        assertTrue(verify.verify)
        assertNull(verify.solution)
        assertEquals(PoolAssistAim.State.CALCULATING,assist.state)
        val next=requireNotNull(solve().solution)
        assertFalse(next.route.indirect)
        assertEquals(5,next.route.pocket)
        assertTrue(abs(PoolAutoAim.error(next.angle,31.1171))>PoolAutoAim.TOLERANCE)
        assertEquals(PoolAssistAim.State.AIMING,assist.state)
        assertTrue(assist.blocksShot)
    }

    @Test fun aCachedKickCannotDisplaceAClearPathThroughTheCornerOpening() {
        val d=table(V(1.61746,.87404),V(.42876,.92802))
        val hint=DirectShot.Solution(LabRoute(1,3,172.395,.0,1.6,.76,false,kick=3),172.395,80)
        val job=DirectShot(d,1,3,80,autoPower=true,prepared=hint)
        val choice=requireNotNull(job.result())
        assertFalse(job.usedPreparation)
        assertFalse(choice.route.indirect)
        assertEquals(177.45,choice.angle,.16)
        val trace=PoolPhysics.play(d.positionBodies(),Shot(choice.angle,choice.percent*.01),model.k,
            holes=holes,releaseSpeed=SoloPractice.nominal(choice.percent*.01))
        assertTrue(PoolUncertainty.pot(trace,choice.route))
        assertEquals(Impact.BALL,trace.events.first().kind)
        assertFalse(0 in trace.potted)
        val blocked=d.copy(balls=d.balls+Reading(null,V(1.0,.902),radius,.35))
        assertNull(DirectShot(blocked,1,3,80,autoPower=true,allowIndirect=false).result())
        val reverse=table(V(1.67138,.65810),V(1.28626,.46787))
        assertNull(DirectShot(reverse,1,4,60,autoPower=true,allowIndirect=false).result())
        assertTrue(requireNotNull(DirectShot(reverse,1,4,60,autoPower=true).result()).route.indirect)
    }
}
