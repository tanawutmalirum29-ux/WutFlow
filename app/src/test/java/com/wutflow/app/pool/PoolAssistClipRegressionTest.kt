package com.wutflow.app.pool

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

/** Rounded positions from the closest retained WP 1.3.7 samples.
 * Geometry is from the same table before occlusion. No device history,
 * reconstructed gestures or claims about the outcome of a real stroke. */
class PoolAssistClipRegressionTest {
    private val model=Model("1.0.2",Coefficients(2.24,.64,.82,.95,.12001))
    private val history=PullHistory()
    private val expert=PoolExpertModel()
    private val holes=listOf(V(-.02026,-.01378),V(.99872,-.04627),V(2.01972,-.01327),
        V(-.02008,1.02171),V(.9994,1.03775),V(2.0077,1.01542))

    private fun checkPair(cue:V,objectBall:V,pocket:Int,avoid:List<Double> = emptyList()):Trace {
        val board=Detection(Bounds(122,136,901,525),holes,
            listOf(Reading(0,cue,.0295,.98),Reading(null,objectBall,.0295,.35)),
            Indicators(spin=V.ZERO),positionsOnly=true)
        val job=DirectShot(board,1,pocket,70,autoPower=true,rejectedAngles=avoid)
        val angle=requireNotNull(job.solve(model,history,expert)) { "cue=$cue target=$objectBall slot=$pocket" }
        assertTrue(avoid.none { abs(PoolAutoAim.error(it,angle))<=PoolAutoAim.TOLERANCE })
        val choice=requireNotNull(job.solution)
        assertEquals(1,choice.route.ball)
        assertEquals(pocket,choice.route.pocket)
        val shot=Shot(angle,choice.percent/100.0)
        val launch=PoolPreviewPhysics.launch(requireNotNull(PoolMouths.read(holes)),shot,model,history,choice.percent)
        val trace=PoolPreviewPhysics.play(board.positionBodies(),shot,model,holes,null,launch,
            recordPath=false,fixedStep=true)
        assertTrue(trace.stopped)
        assertTrue(PoolUncertainty.pot(trace,choice.route))
        assertFalse(0 in trace.potted)
        assertTrue(trace.events.any { it.kind==Impact.POCKET && it.id==1 && it.other==pocket })
        return trace
    }

    @Test fun sevenNominationsCanReachTheirOwnPocketOnTheMeasuredLayout() {
        for (pocket in listOf(1,2,5)) checkPair(V(.2208,.20566),V(.96278,.16967),pocket)
        val nearRail=checkPair(V(1.59692,.11054),V(.63672,.95630),0)
        assertEquals(listOf(3),nearRail.events.filter { it.id==1 && it.kind==Impact.CUSHION }.map { it.other })
        checkPair(V(.12066,.19794),V(.63414,.38560),0)
        checkPair(V(.12066,.19794),V(.62388,.24936),1)
        checkPair(V(1.79974,.53985),V(.95764,.51157),0)
    }

    @Test fun exhaustedBankHeadingDoesNotRepeatTheFailedPreview() {
        val trace=checkPair(V(1.90758,.35733),V(1.44544,.52956),5,listOf(157.3664,157.3727))
        assertEquals(listOf(0),trace.events.filter { it.id==1 && it.kind==Impact.CUSHION }.map { it.other })
    }
}
