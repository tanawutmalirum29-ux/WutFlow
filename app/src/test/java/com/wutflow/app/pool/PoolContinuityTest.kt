package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class PoolContinuityTest {
    private val cue=Reading(0,V(.5,.5),.0295,.94)
    private val disk=Reading(null,V(1.3,.45),.0295,.35,tint=11)
    private val frame=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,
        listOf(cue,disk),Indicators(aimAngle=0.0,meter=Bounds(39,195,43,474)),positionsOnly=true)

    @Test fun hiddenOutlineNeverAppearsInFrameAndColourExpiresFromItsLastRealSample() {
        val tracks=PoolTracks()
        tracks.update(frame,100)
        val keys=tracks.keys
        val gap=tracks.update(frame.copy(balls=listOf(cue)),180)
        assertTrue(tracks.incomplete)
        assertEquals(listOf(cue),gap.balls)
        assertEquals(listOf(keys.first()),tracks.keys)
        val back=frame.copy(balls=listOf(disk.copy(tint=null),cue))
        val found=tracks.update(back,260)
        assertTrue(tracks.incomplete)
        assertEquals(keys.reversed(),tracks.keys)
        assertEquals(11,found.balls.first().displayNumber)
        assertNull(found.balls.first().number)
        assertEquals(11,tracks.update(back,420).balls.first().displayNumber)
        assertNull(tracks.update(back,451).balls.first().displayNumber)
    }

    @Test fun noMatchingAcrossMotionPlacementOrAnUnrelatedOutline() {
        for (case in 0..3) {
            val tracks=PoolTracks()
            tracks.update(frame,100)
            val old=tracks.keys.last()
            val gap=frame.copy(balls=listOf(cue),ui=frame.ui.copy(placing=case==1))
            tracks.update(gap,180,moving=case==0)
            val new=if (case==2) disk.center+V(.045,0.0) else disk.center
            val d=tracks.update(frame.copy(balls=listOf(cue,disk.copy(center=new,tint=null))),
                if (case==3) 460 else 260)
            assertNotEquals(old,tracks.keys.last())
            assertNull(d.balls.last().displayNumber)
        }
    }

    @Test fun liveTrajectoryUsesItsOwnColourAndKeepsTheCueSeparate() {
        val path=listOf(V(.5,.5),V(.99,.3))
        val roll=RollGuide(-1,.0295,path,42,11)
        val drawing=RouteDrawing(frame.table,1024,576,PoolRoute(path,"ROLL"),rolls=listOf(roll),byBall=true)
        fun colors(line:RollGuide):List<Int> {
            val result=mutableListOf<Int>()
            GuideInk.segments(drawing.copy(rolls=listOf(line))) { _,_,c -> result+=c }
            return result
        }
        assertEquals(setOf(GuideInk.colour(3,0)),colors(roll).toSet())
        assertTrue(colors(roll).size>colors(roll.copy(tint=3)).size)
        assertEquals(setOf(GuideInk.CUE),colors(roll.copy(ball=0)).toSet())
        assertEquals(setOf(GuideInk.PREDICTED),colors(roll.copy(tint=null)).toSet())
    }

    @Test fun playChoosesAnObjectBankAndRechecksTheActualPocket() {
        val holes=PoolPhysics.pockets.map { V(it.x+(it.x-1)*.024,it.y+(it.y-.5)*.055) }
        val d=frame.copy(pockets=holes,balls=listOf(
            cue.copy(center=V(.6,.1)),disk.copy(center=V(.7,.8))),ui=frame.ui.copy(spin=V.ZERO,aimAngle=30.0))
        val solver=PoolShotOptimizer(d,LabSettings(cap=100,depth=1,fixed=true),
            PoolCourse.baseline,PullHistory(),PoolExpertModel(),PoolExperiment())
        repeat(40) { solver.step() }
        assertTrue(solver.done)
        val c=requireNotNull(solver.winner)
        assertTrue(c.route.bank)
        assertEquals(1,c.route.pocket)
        assertEquals(100,c.percent)
        assertTrue(c.stablePots>=2)
        val aimed=d.copy(pockets=holes.reversed(),ui=d.ui.copy(aimAngle=c.route.angle))
        val shot=requireNotNull(solver.freeze(aimed,c))
        assertTrue(solver.safe(shot,c))
        assertTrue(shot.path.isNotEmpty())
        val noBank=shot.copy(events=shot.events.filterNot { it.id==1 && it.kind==Impact.CUSHION })
        assertFalse(solver.safe(noBank,c))
        assertFalse(solver.safe(shot,c.copy(route=c.route.copy(pocket=4))))
        assertFalse(solver.safe(shot.copy(potted=setOf(0,1)),c))
        assertNull(solver.freeze(aimed.copy(ui=aimed.ui.copy(prohibited=V(1.0,.5))),c))
        assertNull(solver.freeze(aimed.copy(pockets=holes.dropLast(1)),c))
    }

    @Test fun searchWithoutSamplesKeepsEveryCollisionAndFinalPosition() {
        val rack=(1..15).map { Ball(it,V(.87+((it-1)%5)*.183,.239+(it-1)/5*.257),.0295) }
        val holes=PoolPhysics.pockets.map { V(it.x+(it.x-1)*.024,it.y+(it.y-.5)*.055) }
        val balls=rack+Ball(0,cue.center,cue.radius)
        for (angle in listOf(0.0,13.0,326.0)) {
            val shot=Shot(angle,.75)
            val full=PoolPhysics.play(balls,shot,Coefficients(),holes=holes)
            val search=PoolPhysics.play(balls,shot,Coefficients(),holes=holes,recordPath=false)
            assertTrue(full.path.isNotEmpty())
            assertEquals(full.copy(path=emptyList()),search)
        }
    }
}
