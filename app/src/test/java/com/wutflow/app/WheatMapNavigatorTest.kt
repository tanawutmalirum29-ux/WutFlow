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
}
