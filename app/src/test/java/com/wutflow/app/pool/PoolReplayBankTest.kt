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

    @Test fun nearFullDiagonalKickReturnsTheTargetFromTheTopRail() {
        // The live frame before release had no painted object contact.
        // The target went up, hit the top and right rails and stayed out.
        val launch=MeasuredLaunch(4.76669,24)
        val pull=.90323/GaugeSample.ACTIVE_FRACTION
        for (hz in listOf(360,720,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val balls=listOf(Ball(1,point(1.67650,.37018),.0295),Ball(0,point(.24904,.52185),.0295))
            val angle=36.55318642684716
            for (power in listOf(.95,pull,.96)) {
                val shot=Shot(if (mirror) 180-angle else angle,power)
                val run=PoolPhysics.play(balls,shot,model,hz,holes,launch)
                assertTrue(run.stopped)
                assertTrue(run.potted.isEmpty())
                assertEquals(3,run.rails().first())
                assertEquals(Impact.BALL,run.events[1].kind)
                val returns=run.events.filter { it.kind==Impact.CUSHION && it.id==1 }
                assertEquals(listOf(2,if (mirror) 0 else 1),returns.take(2).map { it.other })
                if (power==pull) {
                    assertTrue((run.stop()-point(.5905,.03085)).length()<.36)
                    val preview=PoolPhysics.play(balls,shot,model,hz,holes,previewSpeed=launch.speed)
                    assertEquals(run.events,preview.events)
                    assertEquals(run.end,preview.end)
                }
            }
        }
    }

    @Test fun anAnonymousBlueBlockerDeflectsTheWhiteAfterTheFirstCut() {
        val balls=listOf(Reading(0,V(.15168,.89203),.0295,.98),
            Reading(null,V(.77378,.41131),.02913,.35),
            Reading(null,V(.86778,.49871),.0295,.35,tint=2))
        val guide=WhiteContact(1,V(.7452,.46566),V.direction(29.848),V.direction(-59.817))
        val frame=Detection(Bounds(122,136,900,525),holes,balls,
            Indicators(aimAngle=324.30818,pull=.45878,guide=guide),positionsOnly=true)
        val forecast=requireNotNull(PoolForecast.make(frame,Model("match",model),MeasuredLaunch(1.272,24)))
        val prediction=forecast.json(130)
        val end=prediction.getJSONArray("end")
        assertEquals(1,end.length())
        val cue=end.getJSONArray(0)
        assertEquals(0,cue.getInt(0))
        assertTrue((V(cue.getDouble(1)*2,cue.getDouble(2))-V(1.0617,.31362)).length()<.08)
        assertFalse(prediction.has("first_hit"))
        assertTrue(forecast.focus.board!!.lines.any { it.index==2 && !it.potted })
    }

    @Test fun aQuickCutAfterTheFirstBankCarriesSlipToTheAdjacentCushion() {
        for (hz in listOf(360,720,1200)) for (mirror in listOf(false,true)) {
            fun at(id:Int,x:Double,y:Double)=ball(id,if (mirror) 2-x else x,y)
            val cue=at(0,.96402,.26221)
            val target=at(1,1.51156,.80977)
            val input=if (mirror) listOf(target,cue) else listOf(cue,target)
            val shot=Shot(if (mirror) 180-55.324605 else 55.324605,1.0)
            val run=PoolPhysics.play(input,shot,model,hz,holes,MeasuredLaunch(4.814,24))
            assertEquals(listOf(Impact.CUSHION,Impact.BALL,Impact.CUSHION,Impact.CUSHION),
                run.events.filter { it.id==0 || it.kind==Impact.BALL && it.other==0 }.take(4).map { it.kind })
            assertEquals(listOf(3,if (mirror) 0 else 1,2),run.rails().take(3))
            val banks=run.events.filter { it.id==0 && it.kind==Impact.CUSHION }
            assertEquals(.73,banks[1].contact.y,.04)
            assertEquals(if (mirror) 1.10 else .90,banks[2].contact.x,.10)
            assertTrue(banks.all { it.outgoing.length()<=it.incoming.length()+1e-8 })
        }
    }

    @Test fun aLateObjectClusterDoesNotSendTheWhiteBackAcrossTheTable() {
        val balls=listOf(ball(1,1.49422,.75321),ball(2,1.92554,.85604),ball(3,1.85110,.93830),
            Ball(4,V(1.31964,.94087),.02913),Ball(5,V(.85238,.09512),.02742),
            Ball(0,V(1.66368,.82776),.02742),ball(7,1.84338,.24422))
        val mouths=listOf(V(-.01390,-.01499),V(1.00002,-.03802),V(2.02310,-.03085),
            V(-.01896,1.01820),V(1.00004,1.03952),V(2.01234,1.02060))
        val guide=FirstWhiteContact(1,V(1.54544,.78514),null,V.direction(-152.89910))
        val run=PoolPhysics.play(balls,Shot(199.82462,1.0),model,360,mouths,MeasuredLaunch(4.81416,21),guide)
        assertEquals(listOf(3),run.rails())
        assertTrue((run.stop()-V(1.2545,.7455)).length()<.08)
    }

    @Test fun theWhiteMeetsTheSecondDiskBeforeTheOppositeCushion() {
        for (hz in listOf(360,720,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            fun degrees(a:Double)=if (mirror) 180-a else a
            val balls=listOf(Ball(0,point(1.25192,.74293),.02913),Ball(1,point(1.30848,.94344),.0295),
                Ball(2,point(.85090,.09512),.0295))
            val guide=FirstWhiteContact(1,point(1.26040,.92121),V.direction(degrees(111.66924)),null)
            val input=if (mirror) balls.reversed() else balls
            val shot=Shot(degrees(87.28171),1.0)
            val run=PoolPhysics.play(input,shot,model,hz,holes,MeasuredLaunch(4.814,24),guide)
            assertEquals(run,PoolPhysics.play(input,shot,model,hz,holes,white=guide,previewSpeed=4.814))
            val route=run.events.filter { it.id==0 || it.kind==Impact.BALL && it.other==0 }
            assertEquals(listOf(Impact.BALL,Impact.CUSHION,Impact.BALL,Impact.CUSHION),route.take(4).map { it.kind })
            assertEquals(listOf(1,3,2,2),route.take(4).map { if (it.id==0) it.other else it.id })
            assertTrue(run.stopped && 0 !in run.potted)
        }
    }

    @Test fun distantObjectPreservesUninterruptedLongRailCrossings() {
        val launch=MeasuredLaunch(4.8,10)
        for (hz in listOf(240,360,720,1200)) for (right in listOf(true,false)) {
            val cue=ball(0,if (right) 1.2 else .8,.19)
            val distant=ball(1,if (right) .2 else 1.8,.5)
            for (degrees in listOf(4.0,7.0,10.0)) {
                val shot=Shot(270+(if (right) degrees else -degrees),1.0)
                val solo=PoolPhysics.play(listOf(cue),shot,model,hz,holes,launch)
                val both=PoolPhysics.play(listOf(distant,cue),shot,model,hz,holes,launch)
                assertEquals(solo.events,both.events)
                assertEquals(solo.stop(),both.stop())
                assertEquals(distant,both.end.first())
                assertEquals(both,PoolPhysics.play(listOf(distant,cue),shot,model,hz,holes,previewSpeed=launch.speed))
                assertTrue(both.events.all { it.kind!=Impact.BALL && it.outgoing.length()<=it.incoming.length()+1e-9 })
            }
        }
    }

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

    @Test fun fullDriveClearsStationaryDiskAfterFourthRailOnEitherSideOfSlideTransition() {
        for (hz in listOf(240,360,720,1200)) for (mirror in listOf(false,true)) {
            fun point(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            val right=if (mirror) 0 else 1
            fun run(x:Double,y:Double,deg:Double,blocker:V):Trace {
                val objectBall=Ball(1,blocker,.0295)
                val balls=listOf(objectBall,Ball(0,point(x,y),.0295))
                val shot=Shot(if (mirror) 180-deg else deg,1.0)
                val t=PoolPhysics.play(balls,shot,model,hz,holes,full)
                assertEquals(t,PoolPhysics.play(balls,shot,model,hz,holes,previewSpeed=full.speed))
                assertEquals(objectBall,t.end.first())
                assertTrue(t.stopped && t.potted.isEmpty())
                assertTrue(t.events.all { it.kind==Impact.CUSHION && it.outgoing.length()<=it.incoming.length() })
                assertEquals(listOf(right,3,right xor 1,2,right,3),t.rails().take(6))
                return t
            }
            val rolling=run(.99872,.50129,19.782811,point(1.04236,.59897))
            assertTrue(rolling.events[4].contact.y in .48.. .61)
            assertTrue((rolling.stop()-point(.049,.147)).length()<.10)
            val sliding=run(.94736,.40874,22.470364,point(1.10912,.19023))
            assertTrue(sliding.events[4].contact.y in .67.. .80)
            assertTrue((sliding.stop()-point(.044,.087)).length()<.08)
        }
    }

    @Test fun nearlyStraightReturnKeepsTheRealCornerScratchAndTheShortRollSeparate() {
        for (hz in listOf(240,360,720,1200)) {
            fun run(x:Double,y:Double,deg:Double)=
                PoolPhysics.play(listOf(ball(0,x,y)),Shot(deg,1.0),model,hz,holes,full)
            val clear=run(.99872,.49614,4.001785)
            assertEquals(listOf(1,0,1,3,0),clear.rails())
            // One ball diameter on the recorded table.
            assertTrue((clear.stop()-V(.213,.810)).length()<2*clear.end.single().radius)
            val graze=run(.57252,.47301,354.894450)
            assertTrue(graze.stopped && graze.potted.isEmpty())
            assertEquals(listOf(1,0,2,1),graze.rails().take(4))
            val scratch=run(1.00128,.49871,5.024186)
            assertEquals(listOf(1,0),scratch.rails())
            assertEquals(setOf(0),scratch.potted)
            assertEquals(5,scratch.events.last().other)
        }
    }

    @Test fun anEndBevelDeflectsTheDriveIntoTheAdjacentCushion() {
        for (hz in listOf(240,360,1200)) for (top in listOf(false,true)) {
            val cue=ball(0,.1335,if (top) .19794 else .80206)
            val shot=Shot(if (top) -3.847062 else 3.847062,1.0)
            val t=PoolPhysics.play(listOf(cue),shot,model,hz,holes,full)
            val near=if (top) 2 else 3
            assertEquals(listOf(1,near,0,near xor 1,1,near),t.rails())
            assertTrue(t.events[1].contact.x in 1.75..1.88)
            assertTrue(t.stopped && t.potted.isEmpty())
            assertTrue((t.stop()-V(.531,if (top) .524 else .476)).length()<.20)
        }
    }

    @Test fun diagonalReturnsMissTheRedOnBothSidesOfTheTable() {
        for (hz in listOf(240,360,720,1200)) for (mirror in listOf(false,true)) {
            fun at(id:Int,x:Double,y:Double)=ball(id,if (mirror) 2-x else x,y)
            fun run(cue:Ball,target:Ball,angle:Double):Trace {
                val shot=Shot(if (mirror) 180-angle else angle,1.0)
                val t=PoolPhysics.play(listOf(cue,target),shot,model,hz,holes,full)
                assertEquals(target,t.end.last())
                assertTrue(t.stopped && t.potted.isEmpty() && t.events.none { it.kind==Impact.BALL })
                return t
            }
            val quick=run(at(0,1.59692,.27249),at(1,.29526,.70951),58.194092)
            assertTrue((quick.stop()-at(0,1.682,.902).p).length()<.15)
            val across=run(at(0,.98074,.20051),at(1,.29782,.71208),58.331823)
            assertTrue((across.stop()-at(0,1.255,.568).p).length()<.12)
        }
    }

    @Test fun aCutCanSendTheWhiteOffTheFarSideLipInsteadOfTheStraightRail() {
        for (hz in listOf(240,360,720,1200)) for (mirror in listOf(false,true)) {
            fun at(x:Double,y:Double)=V(if (mirror) 2-x else x,y)
            fun axis(x:Double,y:Double)=V(if (mirror) -x else x,y)
            val balls=listOf(Ball(0,at(.52888,.65553),.0295),Ball(1,at(.89602,.59897),.0295))
            val guide=FirstWhiteContact(1,at(.84356,.62691),axis(.45733,.8893),axis(.88587,-.46394))
            val shot=Shot(if (mirror) 180-354.803865 else 354.803865,1.0)
            val t=PoolPhysics.play(balls,shot,model,hz,holes,full,guide)
            val rail=t.events.first { it.id==0 && it.kind==Impact.CUSHION }
            assertEquals(3,rail.other)
            assertEquals(at(1.059,1.0).x,rail.contact.x,.001)
            assertTrue(rail.incoming.x*rail.outgoing.x<0 && rail.outgoing.y<0)
            assertEquals(if (mirror) 1 else 0,t.rails()[1])
            assertTrue(t.stopped && 0 !in t.potted)
        }
    }

    @Test fun fastOppositeBankAfterACutAndReturnOfTheObjectAreDifferentPaths() {
        val quick=listOf(ball(0,.13094,.16452),ball(1,.45186,.18509))
        val near=FirstWhiteContact(1,V(.41178,.13886),V(.75014,-.66127),V(.65899,.75215))
        val crossing=listOf(ball(0,.04364,.14653),ball(1,1.04750,.59640))
        val guide=FirstWhiteContact(1,V(1.01766,.54162),V(.90137,-.43306),V(.43241,.90168))
        for (hz in listOf(240,360,720,1200)) {
            val t=PoolPhysics.play(quick,Shot(354.778147,1.0),model,hz,holes,full,near)
            assertEquals(listOf(2,3,1),t.rails().take(3))
            assertTrue((t.stop()-V(.529,.656)).length()<.10)
            val run=PoolPhysics.play(crossing,Shot(22.079212,1.0),model,hz,holes,full,guide)
            val hits=run.events.filter { it.kind==Impact.BALL }
            assertTrue(hits.size>=2 && hits[1].ms in 630..780)
            assertTrue(hits[1].outgoing.x>0)
            assertTrue(run.stopped && run.stop().x<1)
        }
    }

    @Test fun repeatedCentreDrivesReachTheFarCornerAfterDifferentRailSequences() {
        for (hz in listOf(240,360,720,1200)) for (mirror in listOf(false,true)) {
            val cue=ball(0,if (mirror) .99872 else 1.00128,.50129)
            val right=if (mirror) 0 else 1
            fun check(deg:Double,rails:List<Int>) {
                val shot=Shot(if (mirror) 180-deg else deg,1.0)
                val t=PoolPhysics.play(listOf(cue),shot,model,hz,holes,previewSpeed=4.90953)
                assertEquals(t,PoolPhysics.play(listOf(cue),shot,model,hz,holes,full))
                assertEquals(rails,t.rails())
                assertEquals(setOf(0),t.potted)
                assertEquals(if (mirror) 3 else 5,t.events.last().other)
                assertTrue(t.events.all { it.outgoing.length()<=it.incoming.length() })
                assertTrue(t.path.all { it.p.x in .0..2.0 && it.p.y in .0..1.0 })
            }
            check(332.348465,listOf(2,right,3,right xor 1))
            for (delta in listOf(-.05,.0,.05))
                check(323.931871+delta,listOf(2,right,3,right xor 1,2))
        }
    }

    @Test fun aSlidingReturnAndARollingSkimStayOnTheCloth() {
        for (hz in listOf(240,360,720,1200)) {
            fun check(x:Double,y:Double,angle:Double,stop:V):Trace {
                val t=PoolPhysics.play(listOf(ball(0,x,y)),Shot(angle,1.0),model,hz,holes,full)
                assertTrue(t.stopped && t.potted.isEmpty())
                assertTrue((t.stop()-stop).length()<.06)
                return t
            }
            val direct=check(1.4448,.8509,350.125809,V(.254,.447))
            assertEquals(listOf(1,0,1,2,0),direct.rails())
            val bevel=check(.99872,.50129,353.73579,V(.110,.607))
            assertEquals(listOf(1,0,2,1,2),bevel.rails().take(5))
            check(.1104,.60668,353.72447,V(.049,.545))
            check(.04878,.54499,353.77178,V(.033,.517))
        }
    }

    @Test fun squareDrivesReachTheEndOnlyAfterFourLongRails() {
        for (hz in listOf(240,360,720,1200)) for (mirror in listOf(false,true)) {
            fun check(cue:Ball,angle:Double,side:Int,stop:V) {
                val start=if (mirror) cue.copy(p=V(2-cue.p.x,cue.p.y)) else cue
                val shot=Shot(if (mirror) 180-angle else angle,1.0)
                val t=PoolPhysics.play(listOf(start),shot,model,hz,holes,previewSpeed=4.81416)
                assertEquals(listOf(2,3,2,3,if (mirror) side xor 1 else side,2),t.rails())
                assertTrue(t.stopped && t.potted.isEmpty())
                assertTrue((t.stop()-(if (mirror) V(2-stop.x,stop.y) else stop)).length()<.065)
                assertEquals(t,PoolPhysics.play(listOf(start),shot,model,hz,holes,MeasuredLaunch(4.81416,21)))
            }
            check(ball(0,.99872,.49871),284.963614,1,V(1.58408,.61440))
            check(ball(0,1.00128,.50129),253.336113,0,V(.46214,.56298))
        }
    }

    @Test fun pairedBanksDistinguishACornerRattleASideScratchAndAFullCircuit() {
        for (hz in listOf(240,360,720,1200)) {
            fun check(cue:Ball,angle:Double,rails:List<Int>,pocket:Int?):Trace {
                val t=PoolPhysics.play(listOf(cue),Shot(angle,1.0),model,hz,holes,full)
                assertEquals(rails,t.rails())
                assertEquals(pocket,t.events.singleOrNull { it.kind==Impact.POCKET }?.other)
                assertTrue(t.stopped && t.events.all { it.outgoing.length()<=it.incoming.length()+1e-10 })
                return t
            }
            val centre=ball(0,1.00128,.50129)
            val rattle=check(centre,332.727099,listOf(2,1),5)
            assertTrue(rattle.path.filter { it.ms>300 }.all { it.p.x>1.90 })
            check(ball(0,.99872,.49871),150.613197,listOf(3,0,2,1),4)
            check(ball(0,1.00128,.49871),232.651225,listOf(2,0,3,2),5)
            val circuit=check(ball(0,.99872,.50129),212.563580,listOf(2,0,3,1,2,0,3),null)
            assertTrue((circuit.stop()-V(1.35044,.3419)).length()<.065)
        }
    }

    @Test fun rollingReturnSeparatesCornerEntryFromAStopOnTheLip() {
        for (hz in listOf(240,360,720,1200)) {
            val cue=ball(0,1.00128,.50129)
            fun run(b:Ball,deg:Double)=PoolPhysics.play(listOf(b),Shot(deg,1.0),model,hz,holes,full)
            val scratch=run(cue,159.575864)
            assertEquals(listOf(0,3,1,2,0,3),scratch.rails())
            assertEquals(2,scratch.events.single { it.kind==Impact.POCKET }.other)
            val lip=run(cue,200.829207)
            assertTrue(lip.stopped && lip.potted.isEmpty())
            assertTrue((lip.stop()-V(1.97176,.94859)).length()<.065)
            val next=run(Ball(0,V(1.97432,.95630),.02314),200.995587)
            assertEquals(listOf(0,2,1,3,0,2),next.rails())
            assertTrue(next.stopped && next.potted.isEmpty())
            assertTrue((next.stop()-V(1.37612,.55784)).length()<.075)
        }
    }
}
