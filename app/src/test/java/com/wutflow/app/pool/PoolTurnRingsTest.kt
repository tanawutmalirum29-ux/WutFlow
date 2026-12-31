package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

class PoolTurnRingsTest {
    private val image=Pixels(1024,576,IntArray(1024*576))
    private val cue=Reading(0,V(1.0,.84),.03,.99)
    private val lit=Reading(null,V(1.0,.25),.03,.35,tint=3)
    private val unlit=Reading(null,V(.39,.34),.03,.35,tint=11)
    private val d=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,listOf(cue,lit,unlit),
        Indicators(270.0,270.0,V(1.0,.31),spin=V.ZERO),positionsOnly=true)
    private fun paint(b:Reading,inner:Double,outer:Double,color:Int=0xf5f5f5,half:Boolean=false) {
        val p=GuideInk.pixel(d.table,b.center)
        for (x in p.x.toInt()-25..p.x.toInt()+25) for (y in p.y.toInt()-25..p.y.toInt()+25) {
            val distance=hypot(x-p.x,y-p.y)/(b.radius*d.table.h)
            if (distance in inner..outer && (!half || x>p.x)) image.rgb[y*image.w+x]=color
        }
    }

    @Test fun rimSurvivesFadeTintChangesAndScanOrderButExpiresOnReleaseOrTableChange() {
        val rings=PoolTurnRings()
        paint(lit,1.10,1.38)
        paint(cue,1.10,1.38)
        paint(unlit,.0,1.0)
        assertFalse(rings.observe(image,d))
        assertTrue(rings.targets.isEmpty())
        assertTrue(rings.observe(image,d.copy(balls=d.balls.reversed())))
        image.rgb.fill(0)
        repeat(25) {
            assertFalse(rings.observe(image,d.copy(balls=listOf(cue,unlit,lit.copy(tint=11,remembered=true)))))
        }
        assertEquals(listOf(lit),rings.targets)
        rings.observe(image,d.copy(table=d.table.copy(l=150)))
        assertTrue(rings.targets.isEmpty())
        paint(lit,1.10,1.38)
        rings.observe(image,d)
        rings.reset()
        assertFalse(rings.observe(image,d))
        assertTrue(rings.targets.isEmpty())
    }

    @Test fun broadWhiteTextPartialArcsPaintAndRememberedDisksCannotNominate() {
        val rings=PoolTurnRings()
        paint(lit,.0,2.0)
        paint(unlit,1.10,1.38,half=true)
        repeat(3) { assertFalse(rings.observe(image,d)) }
        image.rgb.fill(0)
        paint(lit,1.10,1.38,GuideInk.CUE)
        paint(unlit,1.10,1.38)
        repeat(3) { assertFalse(rings.observe(image,d.copy(balls=listOf(cue,lit,unlit.copy(remembered=true))))) }
        assertTrue(rings.targets.isEmpty())
    }

    private fun search(input:Detection=d,blocked:List<Reading> = emptyList()):PoolShotOptimizer {
        val solver=PoolShotOptimizer(input,LabSettings(),PoolCourse.baseline,PullHistory(),
            PoolExpertModel(),PoolExperiment(),blocked,listOf(lit))
        repeat(60) { solver.step() }
        assertTrue(solver.done)
        return solver
    }

    @Test fun onlyTheLitLocationMayBeHitFirstAndAProhibitionStillWins() {
        val solver=search()
        val c=requireNotNull(solver.winner)
        assertEquals(1,c.route.ball)
        assertTrue(solver.excludes(unlit))
        assertNull(search(blocked=listOf(lit)).winner)
        val blocker=unlit.copy(center=V(1.0,.55))
        assertNull(search(d.copy(balls=listOf(cue,lit,blocker))).winner)
    }

    @Test fun plannedColourRoutesUseCurrentIndicesAndCannotSupplyShotEvidence() {
        val solver=search()
        val rotated=d.copy(ui=d.ui.copy(aimAngle=230.0,cueAngle=230.0,contact=null),
            balls=listOf(unlit,cue,lit.copy(tint=11)))
        val focus=requireNotNull(solver.preview(rotated))
        val board=requireNotNull(focus.board)
        assertEquals("AUTO",focus.basis)
        assertEquals(2,board.target)
        assertEquals(1,board.lines.single { it.cue }.index)
        assertEquals(2,board.lines.single { !it.cue }.index)
        val drawing=requireNotNull(RouteHistory().update(rotated,1024,576,40,focus,listOf(2,0,1),false))
        assertEquals(11,drawing.primaryNumber)
        assertNull(drawing.guideCentre)
        val colors=mutableSetOf<Int>()
        GuideInk.segments(drawing.copy(byBall=true)) { _,_,color -> colors.add(color) }
        assertTrue(GuideInk.CUE in colors)
        assertTrue(GuideInk.colour(11,0) in colors)
        val bad=rotated.copy(ui=rotated.ui.copy(prohibited=V(1.0,.31)))
        assertNull(solver.freeze(bad,requireNotNull(solver.winner)))
        assertNull(solver.preview(d.copy(balls=listOf(cue,unlit))))
        assertNull(solver.preview(d.copy(ui=d.ui.copy(placing=true))))
    }

    @Test fun consecutiveStrokeRechecksUnmovedHighlightsUntilANewFlash() {
        val rings=PoolTurnRings()
        paint(lit,1.10,1.38)
        paint(unlit,1.10,1.38)
        repeat(2) { rings.observe(image,d) }
        assertEquals(2,rings.targets.size)
        rings.release(d,lit)
        image.rgb.fill(0)
        assertTrue(rings.targets.isEmpty())
        val still=unlit.copy(center=unlit.center+V(.002,.002),tint=null)
        val next=d.copy(balls=listOf(still,lit,cue))
        rings.observe(image,next)
        assertEquals(listOf(still),rings.eligible(next))
        for (other in listOf(still.copy(remembered=true),still.copy(darkDisk=true),
                still.copy(center=V(.49,.34)))) {
            assertTrue(rings.eligible(next.copy(balls=listOf(cue,other))).isEmpty())
        }
        paint(lit,1.10,1.38)
        repeat(2) { rings.observe(image,next) }
        assertEquals(listOf(lit),rings.eligible(next))
        rings.release(next,still)
        rings.observe(image,next.copy(table=next.table.copy(l=150)))
        assertTrue(rings.eligible(next).isEmpty())
    }

    @Test fun shortLineNeedsAConfirmedHighlightLargerPerturbationAndLiveGuide() {
        val white=cue.copy(center=V(1.0,.49))
        val board=d.copy(balls=listOf(white,lit))
        val solver=search(board)
        val choice=requireNotNull(solver.winner)
        assertTrue(solver.shortCut(choice.route))
        assertTrue(PoolAutoAim.uncertainty(choice.route.approach,d.table.h) in .39.. .43)
        assertFalse(PoolAutoAim.shortRange(.08,d.table.h))
        assertNull(search(board,listOf(lit)).winner)
        val regular=PoolShotOptimizer(board,LabSettings(),PoolCourse.baseline,PullHistory(),
            PoolExpertModel(),PoolExperiment())
        assertFalse(regular.shortCut(choice.route))
        val guide=WhiteContact(1,V(1.0,.31),null,V(0.0,-1.0))
        val aligned=board.copy(ui=board.ui.copy(guide=guide))
        fun result(d:Detection,short:Boolean=true):AimStep {
            val aim=PoolAutoAim()
            return (1..4).map { aim.read(d,270.0,1,shortCut=short) }.last()
        }
        assertEquals(AimStep.Locked,result(aligned))
        assertEquals(AimStep.Abort,result(aligned,short=false))
        assertEquals(AimStep.Abort,result(board))
        assertEquals(AimStep.Abort,result(aligned.copy(ui=aligned.ui.copy(guide=guide.copy(target=0)))))
        assertNotEquals(AimStep.Locked,result(aligned.copy(ui=aligned.ui.copy(prohibited=guide.centre))))
    }
}
