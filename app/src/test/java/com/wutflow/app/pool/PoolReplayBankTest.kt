package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

/** Reduced layouts from WP screen recordings. Coordinates and tolerances
 * are in table heights. Keep the pre-shot geometry separate from the
 * observed stops, and check the intervening contacts as well. */
class PoolReplayBankTest {
    private val model=Coefficients(2.24,.64,.82,.95,.12001)
    private val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
        V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
    private val fast=MeasuredLaunch(2.56362,5)
    private val full=MeasuredLaunch(4.95313,18)
    private fun ball(id:Int,x:Double,y:Double)=Ball(id,V(x,y),.0295)
    private fun Trace.stop()=end.single { it.id==0 }.p
    private fun Trace.rails()=events.filter { it.kind==Impact.CUSHION && it.id==0 }.map { it.other }

    @Test fun diagonalBankCanReachTheOppositeRailWithoutHittingTheNearbyDisk() {
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val blocker=Ball(1,point(1.79974,.61183),.0295)
            val side=if (mirror) 0 else 1
            fun run(x:Double,y:Double,deg:Double):Trace {
                val shot=Shot(if (mirror) 180-deg else deg,.75)
                val balls=listOf(blocker,Ball(0,point(x,y),.0295))
                val trace=PoolPhysics.play(balls,shot,model,hz,holes,fast)
                assertEquals(trace,PoolPhysics.play(balls,shot,model,hz,holes,previewSpeed=fast.speed))
                assertEquals(blocker,trace.end.first())
                assertTrue(trace.stopped && trace.potted.isEmpty())
                assertTrue(trace.events.all { it.kind==Impact.CUSHION && it.outgoing.length()<=it.incoming.length() })
                return trace
            }
            val adjacent=run(.99872,.50129,53.27369)
            assertEquals(listOf(3,side,2,3),adjacent.rails())
            assertTrue((adjacent.stop()-point(.329,.671)).length()<.06)
            val opposite=run(.32862,.67095,53.53207)
            assertEquals(listOf(3,2,side,3),opposite.rails())
            assertTrue((opposite.stop()-point(1.135,.635)).length()<.04)
        }
    }

    @Test fun fourthRailCanBeAnActualSideScratch() {
        for (hz in listOf(240,360,1200)) {
            val shot=Shot(53.35998,.74)
            val t=PoolPhysics.play(listOf(ball(0,1.11424,.61183)),shot,model,hz,holes,fast)
            assertEquals(listOf(3,1,2),t.rails())
            assertEquals(setOf(0),t.potted)
            assertEquals(4,t.events.last().other)
        }
    }

    @Test fun oppositeRotationOnAnEarlyRailAfterACutBrakesTheGlide() {
        val balls=listOf(ball(0,1.34018,.12596),ball(1,.66496,.81234),ball(2,.33632,.10026))
        val guide=FirstWhiteContact(1,V(.72504,.79586),V(.24928,.96843),V(-.96742,.25317))
        for (hz in listOf(240,360,1200)) {
            val t=PoolPhysics.play(balls,Shot(132.55989,.75),model,hz,holes,fast,guide)
            assertEquals(listOf(3,2),t.rails())
            assertEquals(balls.last(),t.end.last())
            assertTrue((t.stop()-V(.485,.134)).length()<.05)
        }
    }

    @Test fun fullDriveCatchesTheNearSideLipAndMissesTheYellow() {
        for (hz in listOf(240,360,1200)) for (top in listOf(false,true)) {
            fun at(id:Int,x:Double,y:Double)=ball(id,x,if (top) 1-y else y)
            val target=at(1,.09242,.70951)
            val shot=Shot(if (top) -121.56911 else 121.56911,1.0)
            val t=PoolPhysics.play(listOf(at(0,1.30166,.57069),target),shot,model,hz,holes.reversed(),full)
            assertTrue(t.stopped && t.potted.isEmpty())
            assertEquals(target,t.end.last())
            assertEquals(if (top) listOf(2,0,3) else listOf(3,0,2),t.rails().take(3))
            val first=t.events.first()
            assertTrue(first.contact.x in 1.058..1.064)
            assertTrue(first.outgoing.x < -kotlin.math.abs(first.outgoing.y))
            assertTrue(t.path.all { it.p.y in .0..1.0 })
        }
    }

    @Test fun grazingTheNearBevelDoesNotHitTheSameCushionTwiceInOneDiameter() {
        for (hz in listOf(240,360,720)) for (angle in listOf(48.0,54.0,126.0,132.0)) {
            val lip=V(if (angle<90) .952 else 1.048,.9705)
            val cue=Ball(0,lip-V.direction(angle)*.455,.0295)
            val t=PoolPhysics.play(listOf(cue),Shot(angle,1.0),model,hz,holes,full)
            assertTrue(t.stopped && t.path.all { it.p.y in .0..1.0 })
            assertFalse(t.events.zipWithNext().any { (a,b) ->
                a.kind==Impact.CUSHION && b.kind==Impact.CUSHION && a.other==b.other && b.ms-a.ms<10
            })
        }
    }

    @Test fun quickFullDriveBanksResolveContactAndClearanceAcrossTickRates() {
        for (hz in listOf(240,360,720,1200)) {
            fun run(cue:Ball,target:Ball,angle:Double)=
                PoolPhysics.play(listOf(cue,target),Shot(angle,1.0),model,hz,holes,full)
            val skim=run(ball(0,.93966,.11825),ball(1,.9448,.29049),350.560207)
            assertEquals(listOf(2,1),skim.rails().take(2))
            assertTrue(0 !in skim.potted && (skim.stop()-V(.832,.077)).length()<.12)
            val hit=run(ball(0,.2593,.69409),ball(1,.09242,.70951),121.516348)
            assertEquals(Impact.BALL,hit.events[2].kind)
            assertTrue((hit.stop()-V(.051,.607)).length()<.14)
            val clear=run(ball(0,.35174,.38046),ball(1,.60078,.94859),110.973916)
            assertEquals(listOf(3,0,2,3),clear.rails().take(4))
            assertTrue(clear.events.none { it.kind==Impact.BALL })
            assertTrue((clear.stop()-V(.852,.494)).length()<.18)
        }
    }

    @Test fun returningObjectCanMeetTheCueAgainDuringLaunch() {
        val balls=listOf(ball(0,1.00128,.49614),ball(1,1.24262,.59383))
        val guide=FirstWhiteContact(1,V(1.17942,.59753),V(.08368,.99649),V(.99598,-.08962))
        for (hz in listOf(240,360,1200)) {
            val t=PoolPhysics.play(balls,Shot(29.646302,1.0),model,hz,holes,full,guide)
            assertEquals(listOf(Impact.BALL,Impact.CUSHION,Impact.CUSHION,Impact.BALL),
                t.events.take(4).map { it.kind })
            assertTrue(t.stopped && (t.stop()-V(.167,.661)).length()<.35)
        }
    }
}
