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
}
