package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** Analytic checks only. These traces never enter local calibration. */
class PoolContactTest {
    private val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
        V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
    private val k=Coefficients(restitution=.95)
    private val r=.03
    private val cue=Ball(0,V(.3,.5),r)
    private val ring=V(.85,.5)
    private val normal=V.direction(65.0)
    private val hint=FirstWhiteContact(4,ring,normal.normal()*-1.0,normal)
    // The scanned target misses the horizontal line by .001 table heights.
    private val thin=Ball(4,ring+V(.025,.061),r)
    private fun play(guide:FirstWhiteContact?,speed:Double=1.2,balls:List<Ball> = listOf(cue,thin),
                     hz:Int=360,drag:Double?=null)=PoolPhysics.play(balls,Shot(0.0,.5),k,
        hz,holes,MeasuredLaunch(speed,6,drag),guide)

    @Test fun observedGrazingCutTransfersNormalVelocityOnceAtTheRingInEitherOrder() {
        for (hz in listOf(240,360,1200)) for (balls in listOf(listOf(cue,thin),listOf(thin,cue))) {
            val trace=play(hint,balls=balls,hz=hz)
            val hit=trace.events.first()
            assertEquals(Impact.BALL,hit.kind)
            val out=trace.path.first { it.id==4 && it.ms==hit.ms && it.v!=V.ZERO }
            val white=trace.path.first { it.id==0 && it.ms==hit.ms && it.v.y<0 }
            assertEquals(ring.x,white.p.x,.005)
            assertEquals(1.0,out.v.unit() dot normal,1e-8)
            val incoming=out.v+white.v
            assertEquals(0.0,incoming.y,1e-9)
            assertEquals((incoming dot normal)*(1+k.restitution)/2,out.v.length(),1e-8)
            assertTrue((out.v dot out.v)+(white.v dot white.v)<=(incoming dot incoming))
            assertEquals(1,trace.events.count { it.kind==Impact.BALL && it.ms<hit.ms+100 })
        }
    }

    @Test fun partialOrContradictoryEvidenceCannotManufactureAHit() {
        val bare=play(null)
        assertEquals(Impact.CUSHION,bare.events.first().kind)
        for (bad in listOf(hint.copy(target=8),hint.copy(ghost=ring+V(.0,.012)),
            hint.copy(objectExit=null,cueExit=null),hint.copy(cueExit=normal),
            hint.copy(objectExit=V.direction(-50.0)),hint.copy(objectExit=V.ZERO))) {
            assertEquals(bare,play(bad))
        }
        assertEquals(play(null,.2),play(hint,.2))
        assertEquals(play(null,drag=.5),play(hint,drag=.5))
        val blocked=listOf(cue,thin,Ball(7,V(.55,.5),r))
        assertEquals(play(null,balls=blocked),play(hint,balls=blocked))
        val far=listOf(cue,thin.copy(p=thin.p+V(.0,.020)))
        assertEquals(play(null,balls=far),play(hint,balls=far))
    }

    @Test fun tangentAloneAndBothBranchesAgreeAndCentreNoiseDoesNotChangeEnergySplit() {
        val target=thin.copy(p=ring+normal*(2*r)+V(.0,-.003))
        val balls=listOf(cue,target)
        val a=play(hint,balls=balls)
        val b=play(hint.copy(objectExit=null),balls=balls)
        assertEquals(a,b)
        val first=a.events.first()
        val out=a.path.first { it.id==4 && it.ms==first.ms && it.v!=V.ZERO }
        assertEquals((first.incoming dot normal)*.975,out.v.length(),1e-8)
    }

    @Test fun obliqueRollingRailDampsTheTwoComponentsOnce() {
        val ball=cue.copy(p=V(1.58,.3))
        val path=PoolPhysics.play(listOf(ball),Shot(20.0,.5),k,holes=holes,launch=MeasuredLaunch(1.1,4))
        val rail=path.events.first()
        assertEquals(Impact.CUSHION,rail.kind)
        assertEquals(1,rail.other)
        assertEquals(-rail.incoming.x*.46,rail.outgoing.x,1e-8)
        assertEquals(rail.incoming.y*.94,rail.outgoing.y,1e-8)
        val next=path.path.first { it.ms>rail.ms }
        assertEquals(rail.outgoing.length()-(next.ms-rail.ms)*PoolPhysics.ROLL_DRAG/1000,next.v.length(),.0001)
    }

    @Test fun shallowCornerApproachRequiresClearanceAtTheOuterLipInAllOrientations() {
        for (vertical in listOf(false,true)) for (i in listOf(0,2,3,5)) {
            val corner=PoolPhysics.pockets[i]
            fun mirror(x:Double,y:Double)=V((if(corner.x>0)-1 else 1)*(if(vertical)y else x),
                (if(corner.y>0)-1 else 1)*(if(vertical)x else y))
            val mouths=requireNotNull(PoolMouths.read(holes))
            fun entry(distance:Double,angle:Double):Int {
                val a=Math.toRadians(angle)
                return mouths.entry(corner+mirror(r,distance),mirror(-cos(a),sin(a)),r)
            }
            assertEquals(i,entry(.049,8.0))
            assertEquals(-1,entry(.049,18.0))
            assertEquals(-1,entry(.065,8.0))
            assertEquals(i,entry(.076,-65.0))
            assertEquals(-1,entry(.081,-65.0))
            assertEquals(-1,entry(.076,-5.0))
        }
    }

    @Test fun onlyAnIndependentlySupportedBranchCanResolveANeighbourAtTheRing() {
        val objectBall=Ball(4,ring+V(2*r,0.0),r)
        val neighbour=Ball(7,ring+V(.002,-.057),r)
        val painted=FirstWhiteContact(4,ring,null,V(1.0,0.0))
        fun first(guide:FirstWhiteContact?,other:Ball,reverse:Boolean=false):Int {
            val balls=listOf(cue,other,objectBall)
            val hit=play(guide,balls=if (reverse) balls.reversed() else balls).events.first()
            assertEquals(Impact.BALL,hit.kind)
            return if (hit.id==0) hit.other else hit.id
        }
        for (reverse in listOf(false,true)) {
            assertEquals(4,first(painted,neighbour,reverse))
            assertEquals(7,first(null,neighbour,reverse))
            assertEquals(7,first(painted.copy(objectExit=null),neighbour,reverse))
            assertEquals(7,first(painted.copy(objectExit=V(0.0,1.0)),neighbour,reverse))
            assertEquals(7,first(painted,neighbour.copy(p=V(.7,.5)),reverse))
            assertEquals(7,first(painted,neighbour.copy(p=ring+V(.0,-.048)),reverse))
        }
    }
}
