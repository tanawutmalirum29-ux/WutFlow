package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class PoolRouteTest {
    private val box=Bounds(0,0,800,400)
    private fun ball(x:Double,y:Double,id:Int?)=Reading(id,V(x,y),.03,if (id==null) .35 else .98)
    private val cue=ball(.2,.5,0)
    private val target=ball(.8,.5,5)
    private fun table(angle:Double,vararg balls:Reading)=Detection(box,PoolPhysics.pockets,
        listOf(cue)+balls,Indicators(aimAngle=angle))
    private fun focus(d:Detection)=requireNotNull(PoolFocus.direction(d))

    @Test fun aimChangesObjectLineAndNeverProjectsThroughAnObstruction() {
        val blocker=ball(1.4,.5,null)
        val f=focus(table(0.0,target,blocker))
        val r=requireNotNull(f.route)
        assertEquals(target.center,r.points.first())
        assertEquals(1.34,r.points.last().x,.0001)
        assertEquals("BALL",r.end)
        assertFalse(r.calibrated)
        assertTrue(requireNotNull(focus(table(2.0,target)).route).points.last().y<.5)
        assertTrue(requireNotNull(focus(table(358.0,target)).route).points.last().y>.5)
        assertNull(focus(table(12.0,target)).route)
        assertNull(focus(table(0.0,target.copy(center=V(.8,.56)))).route)
        assertNull(focus(table(0.0,target).copy(ui=Indicators(aimAngle=0.0,contact=V(.52,.5)))).route)
        assertNull(focus(table(0.0,target,ball(.86,.5,4))).route)
    }

    @Test fun launchRetainsObjectReboundAndDoesNotInventDistanceWhenStoppedEarly() {
        val d=table(0.0,target).copy(ui=Indicators(aimAngle=0.0,pull=.73))
        fun route(speed:Double)=requireNotNull(PoolForecast.make(d,PoolCourse.baseline,MeasuredLaunch(speed,4))).focus.route
        assertNull(route(.3))
        val r=requireNotNull(route(1.7))
        assertTrue(r.calibrated)
        assertEquals("STOP",r.end)
        assertEquals(target.center,r.points.first())
        assertTrue(r.points.any { it.x>=1.969 })
        assertTrue(r.points.last().x<1.96)
        val intoMiddle=table(90.0,ball(.2,.8,7)).copy(balls=listOf(ball(1.0,.2,0),ball(1.0,.5,7)),
            ui=Indicators(aimAngle=90.0,pull=.7))
        val pocket=PoolForecast.make(intoMiddle,PoolCourse.baseline,MeasuredLaunch(1.6,4))
        assertEquals("POCKET",pocket?.focus?.route?.end)
    }

    @Test fun measuredTrackRequiresSameTableContinuousKeyAndPreReleasePrediction() {
        val h=RouteHistory()
        val d=table(0.0,target)
        val f=focus(d)
        val keys=listOf(1,2)
        fun step(at:Long,frame:Detection=d,ids:List<Int> = keys,aim:PoolFocus?=null,running:Boolean=true)=
            h.update(frame,800,400,at,aim,ids,running)
        val before=step(10,aim=f,running=false)
        assertNull(step(85,frame=d.copy(ui=Indicators()),running=false))
        val changed=d.copy(balls=listOf(target.copy(center=V(.92,.5)),cue))
        val live=requireNotNull(step(165,changed,keys.reversed()))
        assertEquals(before?.route,live.route)
        assertEquals(listOf(target.center,V(.92,.5)),live.measured)
        assertNull(step(240,ids=listOf(1,3)))
        assertNull(step(300))
        step(400,aim=f,running=false)
        assertNull(step(820))
        step(900,aim=f,running=false)
        assertNull(step(960,d.copy(table=Bounds(21,0,821,400))))
        step(1040,aim=f,running=false)
        h.reset()
        assertNull(step(1100))
    }

    @Test fun rememberedPathIsTiedToTheExactReleaseAndReusesTheOriginalImage() {
        val h=RouteHistory()
        val review=FocusHistory()
        val d=table(0.0,target)
        val f=focus(d)
        val pixels=Pixels(800,400,IntArray(800*400))
        fun step(ms:Long,t:Reading,moving:Boolean) {
            val current=d.copy(balls=listOf(cue,t))
            val aim=if (moving) null else f
            val guide=h.update(current,800,400,ms,aim,listOf(0,1),moving)
            review.update(FocusFrame(pixels,current,aim,ms,ms,guide),moving)
        }
        step(0,target,false)
        step(80,target.copy(number=13),true)
        step(160,ball(.92,.5,null),true)
        step(240,ball(1.1,.5,7),true)
        step(320,ball(1.1,.5,13),false)
        val stored=requireNotNull(review.before)
        assertSame(pixels,stored.pixels)
        assertSame(f.route,stored.guide?.route)
        assertEquals(listOf(target.center,V(.92,.5),V(1.1,.5)),stored.guide?.measured)
        review.reset()
        assertNull(review.before)
    }

    @Test fun anonymousAndMisnumberedObjectsKeepTheSamePhysicalPath() {
        fun sequence(ids:List<Int?>):Pair<PoolRoute?,List<Int>> {
            val tracker=PoolTracker("0.14.8",PoolCourse.baseline)
            for (i in 0..3) {
                val d=table(0.0,ball(.8,.5,ids[i]),ball(1.0,.5,ids[3-i]))
                tracker.observe(d,i*80L,1000+i*80L,800,400)
            }
            assertFalse(tracker.moving)
            val route=tracker.focus()?.route
            val keys=tracker.trackKeys
            tracker.observe(table(0.0,ball(.98,.5,ids[0]),ball(.83,.5,ids[1])),320,1320,800,400)
            assertEquals(listOf(keys[0],keys[2],keys[1]),tracker.trackKeys)
            return route to tracker.trackKeys
        }
        val anonymous=sequence(listOf(null,null,null,null))
        assertNotNull(anonymous.first)
        assertEquals(anonymous,sequence(listOf(3,4,9,12)))
    }

    @Test fun pullAddsAllMovingDestinationsWithoutNeedingAnyObjectNumbers() {
        val d=table(0.0,ball(.65,.5,null),ball(1.0,.5,null),ball(.4,.85,null))
        assertNull(BoardPlan.estimate(d,PoolCourse.baseline))
        fun shot(force:Double)=d.copy(ui=Indicators(aimAngle=0.0,pull=force))
        val weak=requireNotNull(BoardPlan.estimate(shot(.1),PoolCourse.baseline))
        assertNull(weak.target)
        assertTrue(weak.lines.single().cue)
        val strong=requireNotNull(BoardPlan.estimate(shot(.7),PoolCourse.baseline))
        assertFalse(strong.calibrated)
        assertEquals(1,strong.target)
        assertEquals(setOf(0,1,2),strong.lines.map { it.index }.toSet())
        assertEquals(1,strong.lines.count { it.cue })
        val simulation=PoolPhysics.play(d.balls.mapIndexed { i,b -> Ball(i,b.center,b.radius) },
            Shot(0.0,.7),PoolCourse.baseline.k)
        assertTrue(strong.contacts.size>=2)
        assertEquals(.62,strong.contacts[0].surface.x,.004)
        assertEquals(.97,strong.contacts[1].surface.x,.004)
        assertTrue(strong.contacts[1].ms>strong.contacts[0].ms)
        for (line in strong.lines) {
            assertEquals(simulation.end[line.index].p,line.points.last())
            assertEquals(line.index in simulation.potted,line.potted)
        }
        val tracker=PoolTracker("0.14.8",PoolCourse.baseline)
        repeat(3) { tracker.observe(d,it*80L,it*80L,800,400) }
        assertNull(requireNotNull(tracker.focus()).board)
        tracker.observe(shot(.7),240,240,800,400)
        val current=requireNotNull(tracker.focus())
        assertEquals(strong,current.board)
        assertFalse(tracker.decision(10,null).has("plan"))
        val drawing=requireNotNull(RouteHistory().update(shot(.7),800,400,240,current,tracker.trackKeys,false))
        val ink=mutableSetOf<Int>()
        GuideInk.segments(drawing) { _,_,color -> ink+=color }
        assertEquals(setOf(GuideInk.CUE,GuideInk.PREDICTED,GuideInk.SECONDARY),ink)
    }

    @Test fun guideSuppressionPreservesOriginalForReplayAndLeavesOtherPixelsAlone() {
        val route=requireNotNull(focus(table(0.0,target)).route)
        val d=RouteDrawing(box,800,400,route)
        val bg=0xff4288c2.toInt()
        val data=IntArray(800*400){bg}
        for (x in 380..445) data[200*800+x]=0xffbc44d5.toInt()
        data[200*800+468]=0xffffffff.toInt()
        data[222*800+400]=data[200*800+400]
        val original=data.copyOf()
        val image=Pixels(800,400,data)
        val mask=GuideMask()
        mask.clean(image,listOf(d))
        assertEquals(bg,data[200*800+400])
        assertEquals(-1,data[200*800+468])
        assertEquals(original[222*800+400],data[222*800+400])
        mask.restore(image)
        assertArrayEquals(original,data)
    }

    @Test fun colourModeUsesMatchingColoursButGapsForStripesAsIn109() {
        val path=listOf(V(.3,.5),V(1.3,.5))
        val plan=BoardPlan(listOf(BoardLine(0,false,.03,path,false)),0,true,emptyList())
        val d=RouteDrawing(box,800,400,PoolRoute(path,"STOP"),board=plan)
        fun strokes(number:Int?,board:BoardPlan?,enabled:Boolean=true):List<Triple<V,V,Int>> {
            val lines=mutableListOf<Triple<V,V,Int>>()
            val view=d.copy(board=board,numbers=listOf(number),primaryNumber=number,byBall=enabled)
            GuideInk.segments(view) { a,b,ink ->
                assertEquals(if (enabled) GuideInk.colour(number,GuideInk.PREDICTED) else GuideInk.PREDICTED,ink)
                lines+=Triple(a,b,ink)
            }
            assertSame(board,view.board)
            return lines
        }
        assertEquals(0xff13eeff.toInt(),GuideInk.colour(0,0))
        for (board in listOf(null,plan)) {
            assertEquals(strokes(null,board),strokes(10,board,false))
            for (number in 1..7) {
                val lines=strokes(number,board)
                assertEquals(GuideInk.pixel(box,path.last()),lines.first().second)
                val stripe=strokes(number+8,board)
                assertTrue(stripe.size>lines.size)
                assertEquals(lines.first().third,stripe.first().third)
                assertEquals(lines.first().first,stripe.first().first)
                assertTrue(stripe[1].first.x>stripe[0].second.x)
            }
        }
    }
}
