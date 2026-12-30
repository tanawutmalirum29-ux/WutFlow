package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class CameraGestureTimingTest {
    @Test fun recordedCameraSwipesUseShortIndependentDuration() {
        val paths=listOf(
            listOf(OverlayPoint(640,354),OverlayPoint(763,145)),
            listOf(OverlayPoint(640,354),OverlayPoint(754,181)),
            listOf(OverlayPoint(640,354),OverlayPoint(735,203)),
            listOf(OverlayPoint(445,354),OverlayPoint(373,426)),
            listOf(OverlayPoint(640,354),OverlayPoint(674,304)))
        val times=paths.map{CameraGestureTiming.panMs(it,720)}
        assertEquals(listOf(152L,129L,111L,90L,90L),times)
        assertTrue(times.all{it<200L})
        assertEquals(72L,CameraGestureTiming.pinchTiming(35,60f).durationMs)
        assertEquals(120L,CameraGestureTiming.pinchTiming(28,60f).durationMs)
        assertEquals(times.first(),CameraGestureTiming.panMs(paths.first().map{OverlayPoint(it.x*2,it.y*2)},1440))
    }

    @Test fun pinchMovesAsSoonAsPlatformCanSampleWithoutExtendingModernHold(){
        val modern=CameraGestureTiming.pinchTiming(35,60f)
        assertEquals(16,modern.sampleMs)
        assertEquals(72L,modern.durationMs)
        assertEquals(74L,CameraGestureTiming.pinchTiming(30,30f).durationMs)
        assertEquals(72L,CameraGestureTiming.pinchTiming(35,120f).durationMs)
        assertEquals(100,CameraGestureTiming.pinchTiming(28,120f).sampleMs)
        assertNull(CameraGestureTiming.pinchTiming(35,null).sampleMs)
    }

    @Test fun preferAwayFromCropButAllWorldSurfacesRemainEligible() {
        val f=HarvestFrame(1024,576,IntArray(1024*576){0xB55124})
        val crop=ScanBox(310,242,180,100)
        val first=FarmCamera.pinch(f,null,emptyList(),false)!!
        fun touches(p:Pinch,area:ScanBox):Boolean=listOf(p.first,p.second).any{(a,b)->
            val sweep=ScanBox(minOf(a.x,b.x)-12,minOf(a.y,b.y)-12,
                kotlin.math.abs(a.x-b.x)+25,kotlin.math.abs(a.y-b.y)+25)
            area.overlaps(sweep)
        }
        assertTrue(touches(first,crop))
        val preferred=FarmCamera.pinch(f,null,emptyList(),false,preferAway=listOf(crop))!!
        assertFalse(touches(preferred,crop))
        val fallback=FarmCamera.pinch(f,null,emptyList(),false,preferAway=listOf(ScanBox(0,0,f.w,f.h)))
        assertEquals(first,fallback)
        assertNull(FarmCamera.pinch(f,ScanBox(0,0,f.w,f.h),emptyList(),false,preferAway=listOf(crop)))
    }
}
