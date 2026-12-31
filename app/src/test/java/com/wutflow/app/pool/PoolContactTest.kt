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

    @Test fun measuredFullPowerLimitsFollowOnlyOnAnEarlySquareHit() {
        fun run(gap:Double,preview:Boolean,hz:Int):Trace {
            val balls=listOf(cue,Ball(4,cue.p+V(gap+2*r,0.0),r))
            return PoolPhysics.play(balls,Shot(.0,1.0),k,hz,holes,
                launch=if (preview) null else MeasuredLaunch(5.09,5),
                previewSpeed=if (preview) 5.09 else null)
        }
        for (hz in listOf(360,720)) {
            val close=run(.22,false,hz)
            val middle=run(.65,false,hz)
            val far=run(1.1,false,hz)
            fun follow(t:Trace):Double {
                val hit=t.events.first()
                assertEquals(Impact.BALL,hit.kind)
                return t.path.first { it.id==0 && it.ms>=hit.ms+150 }.v.length()
            }
            assertTrue(follow(close)<.11)
            assertTrue(follow(middle)<.15)
            assertTrue(follow(far)>.20)
            assertEquals(middle,run(.65,true,hz))
            assertEquals(close,run(.22,true,hz))
        }
    }

    @Test fun fastSlidingContactConservesMomentumAndNeverAddsEnergy() {
        val target=Ball(4,cue.p+V(.28,0.0),r)
        for (hz in listOf(360,720)) {
            val trace=play(null,5.09,listOf(cue,target),hz)
            val hit=trace.events.first()
            val sent=trace.path.first { it.id==4 && it.ms==hit.ms }.v
            assertEquals(0.0,(hit.incoming-hit.outgoing-sent).length(),1e-8)
            assertTrue((sent dot sent)+(hit.outgoing dot hit.outgoing)<(hit.incoming dot hit.incoming))
            assertEquals(.975,(sent.x-hit.outgoing.x)/hit.incoming.x,1e-6)
        }
    }

    @Test fun fullPowerGrazePreservesTheTangentOnTheAdjacentSlidingRail() {
        val start=Ball(0,V(1.32,.89),r)
        val ghost=start.p+V.direction(333.0)*.455
        val axis=V.direction(55.0)
        val target=Ball(4,ghost+axis*(2*r),r)
        val guide=FirstWhiteContact(4,ghost,null,axis)
        for (hz in listOf(360,720,1200)) {
            val trace=PoolPhysics.play(listOf(start,target),Shot(333.0,1.0),k.copy(cushion=.82),
                hz,holes,MeasuredLaunch(5.09,5),guide)
            val rails=trace.events.filter { it.kind==Impact.CUSHION && it.id==0 }
            assertEquals(listOf(1,2,0),rails.take(3).map { it.other })
            val adjacent=rails[1]
            assertEquals(.98,adjacent.outgoing.x/adjacent.incoming.x,.001)
            assertEquals(-.78,adjacent.outgoing.y/adjacent.incoming.y,.001)
            assertTrue(rails.all { it.outgoing.length()<=it.incoming.length()+1e-8 })
        }
    }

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

    @Test fun tightRingCanResolveAFastGrazeBeforeTheRailButCannotSkipABlocker() {
        for (hz in listOf(240,360,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val white=Ball(0,point(1.43,.27),.0295)
            val edge=Ball(4,point(.0462,.5913),.0295)
            val contact=FirstWhiteContact(4,point(.0426,.5314),null,null)
            val shot=Shot(if (mirror) 10.67 else 169.33,.70)
            fun run(guide:FirstWhiteContact?,extra:List<Ball> = emptyList())=
                PoolPhysics.play(listOf(white,edge)+extra,shot,k,hz,holes,MeasuredLaunch(2.59,4),guide)
            val trace=run(contact)
            assertEquals(Impact.BALL,trace.events.first().kind)
            assertEquals(4,trace.events.first().other)
            val rail=trace.events.first { it.kind==Impact.CUSHION && it.id==0 }
            assertEquals(if (mirror) 1 else 0,rail.other)
            assertTrue(rail.ms-trace.events.first().ms in 1..20)
            assertTrue(rail.outgoing.y>0 && rail.outgoing.length()<rail.incoming.length())
            assertEquals(Impact.CUSHION,run(null).events.first().kind)
            assertEquals(Impact.CUSHION,run(contact.copy(ghost=point(.0426,.522))).events.first().kind)
            assertEquals(9,run(contact,listOf(Ball(9,point(.69,.409),.0295))).events.first().other)
        }
    }

    @Test fun fastFullContactLeavesAShortFollowAfterTheTargetDrops() {
        // The side pocket removes the target so its return from a rail
        // cannot masquerade as part of the cue's initial follow.
        val bodies=listOf(Ball(0,V(1.0,.79),r),Ball(1,V(1.0,.37),r))
        val shot=Shot(270.0,.71)
        val launch=MeasuredLaunch(2.59,4)
        for (hz in listOf(240,360,1200)) {
            val result=PoolPhysics.play(bodies,shot,k,hz,holes,launch)
            assertTrue(result.stopped)
            assertEquals(Impact.BALL,result.events.first().kind)
            assertEquals(setOf(1),result.potted)
            assertTrue(result.end.single { it.id==0 }.p.y in .20.. .33)
            assertEquals(result,PoolPhysics.play(bodies,shot,k,hz,holes,previewSpeed=launch.speed))
        }
    }

    @Test fun truncatedCueStubAtARailKeepsTheSameNormalAcrossOpticalJitter() {
        val ghost=V(.076,.7194)
        val radial=V(-.347,.938).unit()
        val target=Ball(4,ghost+radial*.0634,.0295)
        val start=Ball(0,ghost-V.direction(165.18)*1.765,.0295)
        val bodies=listOf(start,target)
        fun trace(delta:Double)=PoolPhysics.play(bodies,Shot(165.18,.70),k,holes=holes,
            launch=MeasuredLaunch(2.59,4),white=FirstWhiteContact(4,ghost,
                V.direction(radial.normal().degrees()+delta),null))
        val left=trace(-.4)
        val right=trace(.4)
        assertEquals(Impact.BALL,left.events.first().kind)
        assertEquals(0,left.events.first { it.kind==Impact.CUSHION && it.id==0 }.other)
        assertEquals(left,right)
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
