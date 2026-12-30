package com.wutflow.app

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class RecoveryZoomTest {
    private val t=FarmLayoutTemplate.starter
    private val p=t.points.single { it.number==1 }
    private val w=1024
    private val h=576
    // Synthetic stationary textured structures with unobstructed lawn between them.
    private fun scene()=HarvestFrame(w,h,IntArray(w*h){i ->
        val x=i%w;val y=i/w
        val block=x in 180..360 || x in 680..850
        if(block && y in 95..460) {
            val tile=(x/21)*37+y/19
            ((tile*1103515245+12345) ushr 8) and 0xffffff
        } else 0x6CAA39
    })
    private fun transform(f:HarvestFrame,pinch:Pinch,s:Double):HarvestFrame {
        val cx=(pinch.first[0].x+pinch.second[0].x)*.5
        val cy=(pinch.first[0].y+pinch.second[0].y)*.5
        return HarvestFrame(w,h,IntArray(w*h){i ->
            val x=(cx+(i%w-cx)/s).roundToInt();val y=(cy+(i/w-cy)/s).roundToInt()
            if(x in 0 until w && y in 0 until h)f.rgb[y*w+x] else 0x6CAA39
        })
    }
    @Test fun noAnchorsCanExploreAnOverviewButNotTouchCrops() {
        val search=WheatSearch(t,p)
        val initial=scene()
        fun read(f:HarvestFrame)=search.observe(f,null,emptyList(),emptyList(),null){emptyList()}
        repeat(2){assertEquals(WheatMapNavigator.Step.Inspect,read(initial).step)}
        val result=read(initial)
        assertEquals(WheatSearch.Status.ZOOM_OUT,result.status)
        val zoom=(result.step as WheatMapNavigator.Step.Zoom).pinch
        assertFalse(zoom.enlarge)
        assertNull(result.selected);assertNull(result.goal)
        assertFalse(ScreenCameraMotion.zoomedOut(initial,initial,null,zoom))
        assertFalse(ScreenCameraMotion.zoomedOut(initial,transform(initial,zoom,1.22),null,zoom))
        val wider=transform(initial,zoom,.70)
        assertTrue(ScreenCameraMotion.zoomedOut(initial,wider,null,zoom))
        assertEquals(WheatSearch.Status.RELOCALIZE,read(wider).status)
        assertEquals(WheatMapNavigator.Step.Inspect,read(wider).step)
    }
    @Test fun vetoedUnsentZoomReplansDifferentCorridorWithoutFakingMotion() {
        val search=WheatSearch(t,p)
        val f=scene()
        fun read()=search.observe(f,null,emptyList(),emptyList(),null){emptyList()}
        repeat(2){read()}
        val first=(read().step as WheatMapNavigator.Step.Zoom).pinch
        assertTrue(search.preflightRejected(first,"CORRIDOR_BLOCKED"))
        assertNull(search.checkRecovery(f,null))
        assertFalse(search.preflightRejected(first,"CORRIDOR_BLOCKED"))
        repeat(2){assertEquals(WheatMapNavigator.Step.Inspect,read().step)}
        val second=(read().step as WheatMapNavigator.Step.Zoom).pinch
        assertNotEquals(first,second)
        assertTrue(search.preflightRejected(second,"PLAN_EXPIRED"))
        assertNull(search.checkRecovery(f,null))
        repeat(2){read()}
        val third=(read().step as WheatMapNavigator.Step.Zoom).pinch
        assertTrue(search.preflightRejected(third,"FRESH_CAPTURE_EXPIRED"))
        val bounded=read()
        assertEquals(WheatSearch.Status.LIMIT,bounded.status)
        assertEquals("ZOOM_PREFLIGHT_LIMIT",bounded.recoveryReason)
        assertEquals(WheatMapNavigator.Step.Inspect,bounded.step)
    }
    @Test fun unchangedCameraAfterRecoveryPinchStopsWithoutRepeatedPinch() {
        val search=WheatSearch(t,p)
        val f=scene()
        fun read()=search.observe(f,null,emptyList(),emptyList(),null){emptyList()}
        repeat(2){assertEquals(WheatMapNavigator.Step.Inspect,read().step)}
        assertTrue(read().step is WheatMapNavigator.Step.Zoom)
        assertEquals(WheatSearch.Status.RELOCALIZE,read().status)
        assertEquals(WheatSearch.Status.LIMIT,read().status)
    }
    @Test fun failedZoomAtLimitIsNotRepeatedForTheNextPlot() {
        val calibration=CameraPanCalibration()
        val f=scene()
        val first=WheatSearch(t,p,calibration)
        fun read(s:WheatSearch)=s.observe(f,null,emptyList(),emptyList(),null){emptyList()}
        repeat(2){read(first)}
        assertTrue(read(first).step is WheatMapNavigator.Step.Zoom)
        assertEquals(WheatSearch.Status.RELOCALIZE,first.checkRecovery(f,null)?.status)
        assertEquals("ZOOM_UNVERIFIED",first.checkRecovery(f,null)?.recoveryReason)
        val other=WheatSearch(t,t.points.single{it.number==2},calibration)
        repeat(2){read(other)}
        assertEquals(WheatSearch.Status.LIMIT,read(other).status)
        assertTrue(calibration.lawn.rejected(f,null,false))
        assertFalse(calibration.lawn.rejected(f,null,true))
        val shifted=HarvestFrame(w,h,IntArray(w*h){ i -> f.rgb[(i+95)%(w*h)] })
        assertFalse(calibration.lawn.rejected(shifted,null,false))
    }
    @Test fun verifiedToolFanDoesNotInvalidateUnchangedFarmButCameraPanDoes() {
        val old=scene()
        val fan=ScanBox(100,200,300,220)
        fun moved(dx:Int):HarvestFrame=HarvestFrame(w,h,IntArray(w*h){i->
            val x=i%w;val y=i/w
            if(x in fan.x until fan.right && y in fan.y until fan.bottom)0xffdfab
            else if(x-dx in 0 until w)old.rgb[y*w+x-dx] else 0x6CAA39
        })
        assertTrue(ScreenCameraMotion.stationaryOutsideTool(old,moved(4),null,fan,6))
        assertFalse(ScreenCameraMotion.stationaryOutsideTool(old,moved(110),null,fan,6))
        assertFalse(ScreenCameraMotion.stationaryOutsideTool(old,HarvestFrame(w,h,IntArray(w*h)),null,fan,6))
    }
    @Test fun uniformLoadingOrBlockedControlsCannotAuthorizeRecoveryPinch() {
        val flat=HarvestFrame(w,h,IntArray(w*h){0x6CAA39})
        val search=WheatSearch(t,p)
        repeat(8){assertEquals(WheatMapNavigator.Step.Inspect,search.observe(flat,null,emptyList(),emptyList(),null){emptyList()}.step)}
        val blocked=WheatSearch(t,p)
        repeat(8){assertEquals(WheatMapNavigator.Step.Inspect,blocked.observe(scene(),null,emptyList(),emptyList(),null,ScanBox(0,0,w,h)){emptyList()}.step)}
    }
}
