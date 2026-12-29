package com.wutflow.app

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class WheatMapNavigatorTest {
    private val t=FarmLayoutTemplate.starter
    private val f=HarvestFrame(1024,576,IntArray(1024*576){0x6CAA39})
    private fun hit(slot:String,fit:LayoutFit):ScanMatch {
        val p=t.points.single{it.slot==slot}
        val w=(p.w*fit.scale).roundToInt();val h=(p.h*fit.scale).roundToInt()
        val label=Identity(p.id,p.name,p.slot,if(p.id.startsWith("animal."))"animal" else "machine",
            if(p.id=="animal.chicken")Place.CHICKEN_PEN else Place.BAKERY)
        return ScanMatch(ScanBox((fit.x(p)-w/2.0).roundToInt(),(fit.y(p)-h/2.0).roundToInt(),w,h),label,.98)
    }
    private fun choice(p:LayoutPoint,fit:LayoutFit):WheatBedChoice{
        val x=fit.x(p);val y=fit.y(p);val tw=(p.w*fit.scale/3.5).roundToInt();val th=tw/2
        return WheatBedChoice(VisibleWheatField(List(12){i->
            OverlayPoint((x+(i%4-1.5)*tw/2-(i/4-1)*tw/2).roundToInt(),(y+(i%4-1.5)*th/2+(i/4-1)*th/2).roundToInt())
        },4,3,tw,th),false)
    }
    @Test fun requiresTwoOrMoreIndependentVisualAnchors(){
        val fit=LayoutFit(360.0,230.0,108.0,3,.0,true)
        val anchors=listOf("coop-1","coop-2","bakery").map{hit(it,fit)}
        assertNull(WheatMapNavigator.readyFit(t,anchors.take(1),f))
        val observed=WheatMapNavigator.readyFit(t,anchors,f)
        assertNotNull(observed);assertTrue(observed!!.stable);assertEquals(108.0,observed.scale,2.0)
    }
    @Test fun mapCannotAuthorizeWrongOrMissingBed(){
        val fit=LayoutFit(500.0,220.0,100.0,3,.0,true)
        val p=t.points.single{it.slot=="field-01"}
        val wrong=t.points.single{it.slot=="field-02"}
        val exact=choice(p,fit)
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.decide(f,null,p,null,listOf(exact),emptyList()))
        assertEquals(WheatMapNavigator.Step.WaitForCrop,WheatMapNavigator.decide(f,null,p,fit,listOf(choice(wrong,fit)),emptyList()))
        assertEquals(WheatMapNavigator.Step.Found(exact),WheatMapNavigator.decide(f,null,p,fit,listOf(exact,choice(wrong,fit)),emptyList()))
    }
    @Test fun offscreenPlotMovesCameraTowardTargetButNeverFromUnknownGround(){
        val fit=LayoutFit(60.0,220.0,150.0,3,.0,true)
        val p=t.points.single{it.slot=="field-02"}
        val nav=WheatMapNavigator.decide(f,null,p,fit,emptyList(),emptyList()) as WheatMapNavigator.Step.Pan
        assertEquals(2,nav.points.size)
        assertTrue(nav.points.last().x>nav.points.first().x)
        assertTrue(nav.points.last().x-nav.points.first().x<=f.w*.28+1)
        val road=HarvestFrame(f.w,f.h,IntArray(f.w*f.h){0xB55124})
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.decide(road,null,p,fit,emptyList(),emptyList()))
    }

    @Test fun twoCoopsAndARealMixedBedDisambiguateTheMapWithoutMakingItHarvestable(){
        val fit=LayoutFit(610.0,192.0,145.0,3,0.0,true)
        val p=t.points.single{it.number==1}
        val coops=listOf("coop-1","coop-2").map{hit(it,fit)}
        val field=choice(p,fit).field
        val mixed=WheatObservation(field,List(12){if(it==11)WheatTile.RIPE else WheatTile.SHOOT})
        val other=choice(t.points.single{it.number==2},fit)
        assertNull(WheatMapNavigator.readyFit(t,coops,f))
        val report=WheatSearch(t,p).observe(f,null,coops,listOf(mixed)){listOf(other)}
        assertSame(mixed,report.selected)
        assertEquals(3,report.anchors)
        assertEquals(WheatSearch.Status.NOT_READY,report.status)
        assertEquals(WheatMapNavigator.Step.WaitForCrop,report.step)
        val crop=ScanMatch(mixed.box,Identity("crop.wheat","ข้าว","Wheat","crop",Place.PLOT),.97)
        assertEquals(1,WheatMapNavigator.landmarks(t,listOf(crop),listOf(mixed)).size)
    }

    @Test fun oneAnchorCanOnlyStartACameraSearchAndStillNeedsClearGrass(){
        val fit=LayoutFit(550.0,180.0,120.0,3,0.0,true)
        val p=t.points.single{it.number==6}
        val matches=listOf(hit("sugar-mill",fit))
        val search=WheatSearch(t,p)
        fun read()=search.observe(f,null,matches,emptyList()){ emptyList() }
        repeat(3){assertEquals(WheatMapNavigator.Step.Inspect,read().step)}
        val pan=read()
        assertEquals(WheatSearch.Status.SEARCH_PAN,pan.status)
        assertTrue((pan.step as WheatMapNavigator.Step.Pan).searching)
        assertNull(pan.selected)
        repeat(4){assertEquals(WheatSearch.Status.CHECK_PAN,read().status)}
        assertEquals(WheatSearch.Status.NO_MOTION,read().status)
        val all=ScanBox(0,0,f.w,f.h)
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.explore(f,all,t,p,matches,emptyList(),0))
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.explore(f,null,t,p,emptyList(),emptyList(),0))
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.explore(f,null,t,p,matches,emptyList(),4))
    }

    @Test fun denseSearchReachesSmallLawnBetweenOldFixedSamples(){
        val frame=HarvestFrame(f.w,f.h,IntArray(f.w*f.h){i->
            if(i%f.w in 285..330 && i/f.w in 260..312)0x6CAA39 else 0xB55124
        })
        val p=t.points.single{it.number==6}
        val fit=LayoutFit(610.0,192.0,145.0,3,0.0,true)
        val pan=WheatMapNavigator.decide(frame,null,p,fit,emptyList(),emptyList()) as WheatMapNavigator.Step.Pan
        assertTrue(pan.points.first().x in 285..330)
        assertTrue(pan.points.last().x<pan.points.first().x && pan.points.last().y<pan.points.first().y)
        val blocked=ScanBox(264,255,80,80)
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.decide(frame,blocked,p,fit,emptyList(),emptyList()))
    }

    // Coherent background texture and a lawn, with the camera physically translated
    // in the next frame. The model hits are supplied independently of the pan estimate.
    private fun scene(dx:Int=0,dy:Int=0):HarvestFrame {
        val w=480;val h=270
        return HarvestFrame(w,h,IntArray(w*h){i->
            val x=i%w-dx;val y=i/w-dy
            val index=(y/3)*160+x/3
            if(x in 75..198 && y in 55..126)0x6CAA39
            else ((index*1103515245+12345) xor (index*7919)) ushr 8
        })
    }

    @Test fun stationaryPanRetriesOnlyFromDifferentVerifiedGrass(){
        val fit=LayoutFit(285.0,90.0,69.0,3,0.0,true)
        val p=t.points.single{it.number==2}
        val hits=listOf("coop-1","coop-2","sugar-mill").map{hit(it,fit)}
        val search=WheatSearch(t,p)
        val frame=scene()
        fun read()=search.observe(frame,null,hits,emptyList()){emptyList()}
        val first=read().step as WheatMapNavigator.Step.Pan
        repeat(4){assertEquals(WheatSearch.Status.CHECK_PAN,read().status)}
        val retry=read().step as WheatMapNavigator.Step.Pan
        val exclusion=CameraPanSafety.failedStart(frame,first.points.first())
        val a=retry.points.first()
        assertFalse(a.x in exclusion.x until exclusion.right && a.y in exclusion.y until exclusion.bottom)
        assertTrue(CameraPanSafety.grass(frame,null,CameraPanSafety.mappedObstacles(t,WheatMapNavigator.readyFit(t,hits,frame),frame)+exclusion,a.x,a.y))
        assertTrue(ScreenCameraMotion.stationary(frame,frame,null))
        assertFalse(ScreenCameraMotion.stationary(frame,scene(60,40),null))
    }

    @Test fun confirmedPickerClosesOnGrassAndWaitsForFreshClearFrames(){
        val fit=LayoutFit(285.0,90.0,69.0,3,0.0,true)
        val p=t.points.single{it.number==2}
        val hits=listOf("coop-1","coop-2","sugar-mill").map{hit(it,fit)}
        val search=WheatSearch(t,p)
        val frame=scene()
        val picker=ScanBox(215,60,160,135)
        val first=search.observe(frame,null,hits,emptyList(),picker){emptyList()}
        assertEquals(WheatSearch.Status.DISMISS_PICKER,first.status)
        val a=(first.step as WheatMapNavigator.Step.Dismiss).point
        assertTrue(CameraPanSafety.grass(frame,null,listOf(picker),a.x,a.y))
        assertEquals(WheatSearch.Status.CHECK_PICKER,search.observe(frame,null,hits,emptyList(),picker){emptyList()}.status)
        assertEquals(WheatSearch.Status.CHECK_PICKER,search.observe(frame,null,hits,emptyList(),null){emptyList()}.status)
        val clear=search.observe(frame,null,hits,emptyList(),null){emptyList()}
        assertTrue(clear.step is WheatMapNavigator.Step.Pan)
    }

    @Test fun projectedUnrecognizedFieldIsNotAValidDragOrigin(){
        val fit=LayoutFit(360.0,230.0,108.0,3,.0,true)
        val p=t.points.single{it.number==1}
        val x=fit.x(p).roundToInt();val y=fit.y(p).roundToInt()
        val avoid=CameraPanSafety.mappedObstacles(t,fit,f)
        assertFalse(CameraPanSafety.grass(f,null,avoid,x,y))
        assertTrue(CameraPanSafety.grass(f,null,emptyList(),x,y))
    }

    @Test fun cameraPanMustMoveInTheRightDirectionAndReacquireTheRequestedBed(){
        val fit=LayoutFit(285.0,90.0,69.0,3,0.0,true)
        val p=t.points.single{it.number==2}
        val hits=listOf("coop-1","coop-2","sugar-mill").map{hit(it,fit)}
        fun start(search:WheatSearch):OverlayPoint {
            val nav=search.observe(scene(),null,hits,emptyList()){ emptyList() }
            assertEquals(WheatSearch.Status.TARGET_PAN,nav.status)
            val (a,b)=(nav.step as WheatMapNavigator.Step.Pan).points
            return OverlayPoint(b.x-a.x,b.y-a.y)
        }
        val search=WheatSearch(t,p)
        val delta=start(search)
        assertTrue(WheatSearch.aligned(delta,ScreenPan(90,-54,.92)))
        assertFalse(WheatSearch.aligned(delta,ScreenPan(3,-3,.95)))
        assertFalse(WheatSearch.aligned(delta,ScreenPan(0,-54,.95)))
        val moved=fit.moved(90,-54)
        val anchors=listOf("coop-1","sugar-mill").map{hit(it,moved)}
        val exact=choice(p,moved)
        val bed=WheatObservation(exact.field,List(12){WheatTile.RIPE},exact)
        val next=search.observe(scene(90,-54),null,anchors,listOf(bed)){listOf(exact)}
        assertNotNull(next.motion)
        assertEquals(WheatMapNavigator.Step.Found(exact),next.step)
        val wrong=WheatSearch(t,p)
        start(wrong)
        assertEquals(WheatSearch.Status.WRONG_WAY,wrong.observe(scene(-90,54),null,anchors,listOf(bed)){listOf(exact)}.status)
        val lost=WheatSearch(t,p)
        start(lost)
        assertEquals(WheatMapNavigator.Step.Inspect,lost.observe(scene(90,-54),null,emptyList(),listOf(bed)){listOf(exact)}.step)
    }
}
