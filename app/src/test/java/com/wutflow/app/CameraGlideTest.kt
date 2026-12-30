package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class CameraGlideTest {
    private val w = 1024
    private val h = 576
    private fun scene(dx: Int = 0, dy: Int = 0, repeat: Boolean = false): HarvestFrame {
        return HarvestFrame(w,h,IntArray(w*h) { i ->
            val x = Math.floorMod(i%w-dx, if (repeat) 24 else 4096)
            val y = i/w-dy
            val n = (y*4096+x)*0x632be5ab
            val mixed = (n xor (n ushr 16))*0x45d9f3b
            (mixed xor (mixed ushr 16)) and 0xffffff
        })
    }

    @Test fun fourOvershootsIncludeANarrowStripAndBothAxes() {
        val old = scene()
        val mask = ScanBox(0,0,130,130)
        for ((drag,dx,dy) in listOf(Triple(OverlayPoint(54,-167),159,-494),
            Triple(OverlayPoint(144,-146),284,-290), Triple(OverlayPoint(-188,-35),-506,-95),
            Triple(OverlayPoint(-164,0),-351,0))) {
            val pan = requireNotNull(CameraGlide.measure(old,scene(dx,dy),mask,drag)) { "drag=$drag" }
            assertEquals(dx,pan.dx)
            assertEquals(dy,pan.dy)
            assertFalse(WheatSearch.aligned(drag,pan))
            assertTrue(WheatSearch.aligned(drag,pan,glide=true))
        }
    }

    @Test fun noVoteForStaticBlankMaskedPeriodicOrUnrelatedViews() {
        val drag = OverlayPoint(-160,0)
        val old = scene()
        assertNull(CameraGlide.measure(old,old,null,drag))
        val blank = HarvestFrame(w,h,IntArray(w*h){0x70aa35})
        assertNull(CameraGlide.measure(blank,blank,null,drag))
        assertNull(CameraGlide.measure(old,scene(-350),ScanBox(0,0,w,h),drag))
        assertNull(CameraGlide.measure(scene(repeat=true),scene(-350,repeat=true),null,drag))
        assertNull(CameraGlide.measure(old,scene(-350,60),null,drag))
        assertNull(CameraGlide.measure(old,scene(-350),null,OverlayPoint(0,0)))
    }

    @Test fun directionIsMeasuredAndUnverifiedDisplacementsNeverChangeGain() {
        val drag = OverlayPoint(160,0)
        val pan = requireNotNull(CameraGlide.measure(scene(),scene(-351),null,drag))
        assertFalse(WheatSearch.aligned(drag,pan,glide=true))
        val cal = CameraPanCalibration()
        val forward = OverlayPoint(-160,0)
        cal.observe(drag,pan,glide=true)
        cal.observe(forward,pan)
        cal.observe(forward,pan.copy(score=.51),glide=true)
        assertEquals(CameraPanCalibration.FIRST_GAIN,cal.gain,0.0)
        cal.observe(forward,pan,glide=true)
        assertEquals(351.0/160,cal.gain,.001)
        val next = CameraPanCalibration.command(-1000.0,0.0,w,h,cal.gain,.34)
        assertTrue(abs(next.x)*cal.gain <= w*.34*1.24+2)
    }

    @Test fun settledStrongNormalReadMayCorroborateAnIndependentGlideAbstention() {
        // The owner's short clip measured (60,-105) independently, then
        // the independent tracker abstained despite a fresh (58,-106) read.
        val first=scene(58,-106)
        val second=scene(58,-106)
        val prior=ScreenPan(60,-105,.61)
        val normal=ScreenPan(58,-106,.76)
        val confirmed=CameraGlide.confirmSettled(prior,first,normal,second,null)
        assertEquals(ScreenPan(58,-106,.61),confirmed)
        assertNull(CameraGlide.confirmSettled(null,first,normal,second,null))
        assertNull(CameraGlide.confirmSettled(prior,first,normal.copy(score=.54),second,null))
        assertNull(CameraGlide.confirmSettled(prior,first,normal.copy(dx=-58),second,null))
        assertNull(CameraGlide.confirmSettled(prior,first,normal,scene(58,-130),null))
        assertNull(CameraGlide.confirmSettled(prior,first,normal,second,ScanBox(0,0,w,h)))
    }
}
