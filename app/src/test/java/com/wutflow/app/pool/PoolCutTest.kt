package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Regression geometry in isotropic table units. These numbers are test
 * inputs only. The solver must not use a known final position. */
class PoolCutTest {
    private val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
        V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
    private val model=Coefficients(2.24,.64,.82,.95,.12)
    private val launch=MeasuredLaunch(1.422,10)

    @Test fun fullGaugeCutKeepsFollowThroughTheNearCushion() {
        for (hz in listOf(360,720,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            fun angle(deg:Double)=if (mirror) 180-deg else deg
            val cue=Ball(0,point(1.5122,.10283),.0295)
            val target=Ball(1,point(.77792,.03856),.0295)
            val balls=if (mirror) listOf(cue,target) else listOf(target,cue)
            val guide=FirstWhiteContact(1,point(.83748,.04152),null,V.direction(angle(179.264)))
            val shot=Shot(angle(185.192),1.0)
            val trace=PoolPhysics.play(balls,shot,model,hz,holes,MeasuredLaunch(4.67144,7),guide)
            assertEquals(trace,PoolPhysics.play(balls,shot,model,hz,holes,white=guide,previewSpeed=4.67144))
            val first=trace.events.first()
            assertEquals(Impact.BALL,first.kind)
            assertTrue(first.ms in 125..143)
            val rail=trace.events.first { it.id==0 && it.kind==Impact.CUSHION }
            assertEquals(2,rail.other)
            assertTrue(rail.outgoing.length()<=rail.incoming.length())
            assertTrue(trace.stopped && 0 !in trace.potted)
            assertTrue((trace.end.single { it.id==0 }.p-point(.529,.751)).length()<.10)
        }
    }

    @Test fun fullGaugeCorrectionIsBoundedAndRequiresScreenEvidence() {
        fun speed(power:Double=1.0,spin:V=V.ZERO,measured:Double?=4.67,
                  drag:Double?=null,pockets:List<V> = holes):Double {
            val trace=PoolPhysics.play(listOf(Ball(0,V(.5,.5))),Shot(0.0,power,spin),model,
                holes=pockets,launch=measured?.let { MeasuredLaunch(it,7,drag) })
            return trace.path.first().v.length()
        }
        assertEquals(5.26,speed(),1e-8)
        assertEquals(5.4,speed(measured=5.4),1e-8)
        assertEquals(4.67,speed(power=.75),1e-8)
        assertEquals(4.67,speed(spin=V(.15,.0)),1e-8)
        assertEquals(4.67,speed(drag=.4),1e-8)
        assertEquals(4.67,speed(pockets=PoolPhysics.pockets),1e-8)
        assertEquals(model.speed,speed(measured=null),1e-8)
        val curve=(39..61).map { speed(measured=it*.1) }
        assertTrue(curve.zipWithNext().all { (a,b) -> a<=b+1e-9 })
    }

    @Test fun mediumSpeedThickCutAndSquareHitKeepDifferentFollow() {
        val speed=MeasuredLaunch(1.3108,5)
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            fun direction(x:Double,y:Double)=V(if (mirror) -x else x,y).unit()
            fun run(cue:Ball,objectBall:Ball,angle:Double,guide:FirstWhiteContact):Trace {
                val balls=if (mirror) listOf(cue,objectBall) else listOf(objectBall,cue)
                val shot=Shot(if (mirror) 180-angle else angle,.45878)
                val trace=PoolPhysics.play(balls,shot,model,hz,holes,speed,guide)
                assertEquals(trace,PoolPhysics.play(balls,shot,model,hz,holes,white=guide,previewSpeed=speed.speed))
                assertTrue(trace.stopped && 0 !in trace.potted)
                assertEquals(Impact.BALL,trace.events.first().kind)
                return trace
            }
            val cut=run(Ball(0,point(1.707317,.951157),.0295),Ball(1,point(1.365854,.946015),.0295),
                186.843,FirstWhiteContact(1,point(1.417185,.91634),
                    direction(-.48795,-.87287),direction(-.87298,.48775)))
            val rail=cut.events.first { it.kind==Impact.CUSHION && it.id==0 }
            assertEquals(2,rail.other)
            assertTrue((rail.contact-point(.66,.0)).length()<.05)
            assertTrue((cut.end.single { it.id==0 }.p-point(.098,.383)).length()<.08)
            val square=run(Ball(0,point(1.168164,.92545),.0295),Ball(5,point(.72914,.93316),.028278),
                179.492,FirstWhiteContact(5,point(.78922,.92881),null,direction(-.9952,.09782)))
            assertTrue((square.end.single { it.id==0 }.p-point(.1823,.7892)).length()<.025)
        }
    }

    @Test fun bankThenCutKeepsTheSteepInitialReboundUntilTheFirstObject() {
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(x,if (mirror) 1-y else y)
            val balls=listOf(Ball(4,point(1.899872,.958869),.0295),
                Ball(0,point(.508344,.159383),.027421),Ball(7,point(1.789474,.326478),.025707))
            val trace=PoolPhysics.play(balls,Shot(if (mirror) -33.04 else 33.04,.45878),
                model,hz,holes,MeasuredLaunch(1.3108,5))
            val route=trace.events.filter { it.id==0 || it.kind==Impact.BALL && it.other==0 }
            assertEquals(listOf(Impact.CUSHION,Impact.BALL,Impact.CUSHION,Impact.BALL),route.map { it.kind })
            assertEquals(listOf(if (mirror) 2 else 3,4,1,7),route.map { if (it.id==0) it.other else it.id })
            assertTrue(trace.stopped && 0 !in trace.potted)
            assertTrue((trace.end.single { it.id==0 }.p-point(1.6765,.31105)).length()<.05)
        }
    }

    @Test fun grazingAnOpeningDoesNotFlingTheObjectAcrossTheTable() {
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(x,if (mirror) 1-y else y)
            fun angle(a:Double)=if (mirror) -a else a
            for (offset in listOf(.039,.041)) {
                val balls=listOf(Ball(2,point(1.353,offset),.0295),Ball(0,point(1.805,.098),.0295))
                val guide=FirstWhiteContact(2,point(1.412,.046),null,V.direction(angle(-178.37)))
                val trace=PoolPhysics.play(balls,Shot(angle(187.43),.46),model,hz,holes,
                    MeasuredLaunch(1.3108,3),guide)
                assertEquals(if (mirror) 3 else 0,trace.events.single { it.kind==Impact.POCKET && it.id==2 }.other)
            }
        }
    }

    @Test fun slidingCutClearsTheNeighbourAndReachesBothRails() {
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            fun degrees(angle:Double)=if (mirror) 180-angle else angle
            val cue=Ball(0,point(1.795,.134),.0295)
            val first=Ball(6,point(1.656,.267),.0295)
            val other=Ball(11,point(1.412,.211),.0295)
            val guide=FirstWhiteContact(6,point(1.677,.208),V.direction(degrees(-160.0)),V.direction(degrees(109.5)))
            val shot=Shot(degrees(147.83),.46)
            val balls=if (mirror) listOf(first,cue,other) else listOf(cue,first,other)
            val trace=PoolPhysics.play(balls,shot,model,hz,holes,launch,guide)
            assertEquals(trace,PoolPhysics.play(balls,shot,model,hz,holes,white=guide,previewSpeed=launch.speed))
            assertEquals(1,trace.events.count { it.kind==Impact.BALL })
            assertEquals(other,trace.end.single { it.id==other.id })
            assertEquals(listOf(2,if (mirror) 1 else 0),
                trace.events.filter { it.id==0 && it.kind==Impact.CUSHION }.map { it.other })
            assertTrue(trace.stopped)
            assertTrue((trace.end.single { it.id==0 }.p-point(.234,.164)).length()<.09)
        }
    }

    @Test fun rotationCanCarryTheCueAlongAnImmediateRailButCannotDriveItIntoTheRail() {
        val balls=listOf(Ball(0,V(1.425,.882),.0295),Ball(11,V(1.869,.964),.0295))
        val guide=FirstWhiteContact(11,V(1.808,.969),null,V.direction(-1.1))
        val trace=PoolPhysics.play(balls,Shot(12.8,.46),model,holes=holes,launch=launch,white=guide)
        val hit=trace.events.first()
        val rail=trace.events.first { it.id==0 && it.kind==Impact.CUSHION }
        assertEquals(Impact.BALL,hit.kind)
        assertEquals(3,rail.other)
        assertTrue(rail.ms-hit.ms in 0..30)
        assertTrue(rail.outgoing.x>rail.incoming.x+.15)
        assertTrue(rail.outgoing.y<0 && abs(rail.outgoing.y)<=rail.incoming.y*.46+1e-8)
        assertTrue(rail.outgoing.length()<hit.incoming.length())
        assertTrue(trace.stopped)
    }

    @Test fun softIntervalDoesNotLoseLaunchSlipTwiceOrAffectSpinAndExplicitDrag() {
        val speed=MeasuredLaunch(.73128,3)
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val cue=Ball(0,point(1.229782,.498715),.0295)
            val target=Ball(2,point(.64955,.645244),.0295)
            val shot=Shot(if (mirror) 12.875 else 167.125,.3405)
            val guide=FirstWhiteContact(2,point(.706266,.618372),null,
                V(if (mirror) .89613 else -.89613,.44379).unit())
            val trace=PoolPhysics.play(listOf(cue,target),shot,model,hz,holes,speed,guide)
            assertTrue(trace.stopped && 2 in trace.potted && 0 !in trace.potted)
            assertTrue(trace.events.first().ms in 675..790)
            assertTrue((trace.end.first().p-point(.31066,.51414)).length()<.04)
        }
        val cue=listOf(Ball(0,V(.4,.5),.03))
        fun initial(launch:MeasuredLaunch,spin:V=V.ZERO)=PoolPhysics.play(cue,
            Shot(0.0,.34,spin),model,holes=holes,launch=launch).path.first().v.x
        val curve=(45..115).map { initial(speed.copy(speed=it*.01)) }
        assertTrue(curve.zipWithNext().all { (a,b)->b>a })
        assertEquals(speed.speed,initial(speed,V(.1,.0)),1e-8)
        assertEquals(speed.speed,initial(speed.copy(drag=.52)),1e-8)
    }
}
