package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class CameraPanCalibrationTest {
    @Test fun learnFromMeasuredFrameMotionNotCallbackOrWrongDirection(){
        val c=CameraPanCalibration()
        val initial=c.gain
        c.observe(OverlayPoint(100,0),ScreenPan(-90,0,.95))
        c.observe(OverlayPoint(100,0),ScreenPan(100,0,.30))
        assertEquals(initial,c.gain,0.0)
        // Recorded drag: 86/-144 display pixels -> 69/-115 analysis,
        // verified camera movement 78/-127 analysis pixels.
        c.observe(OverlayPoint(69,-115),ScreenPan(78,-127,.9))
        assertEquals(1.11,c.gain,.03)
        // Different device response can supersede initial empirical gain.
        repeat(11){c.observe(OverlayPoint(80,0),ScreenPan(72,0,.90))}
        assertEquals(.90,c.gain,.001)
    }
    @Test fun replayFirstThreeRecordedLegsAsTwoBoundedCommands(){
        // Aggregate independently observed movement from 3 consecutive pans.
        // This tests distance mathematics only, not Android gesture safety or
        // live localization. Endpoints still go through cameraDrag's checks.
        var dx=78.0+81+78
        var dy=-127.0-139-132
        repeat(2){
            val p=CameraPanCalibration.command(dx,dy,1024,576,1.12,.34)
            assertTrue(abs(p.x)<=349 && abs(p.y)<=196)
            assertTrue(p.x*dx+p.y*dy>0)
            dx-=p.x*1.12
            dy-=p.y*1.12
        }
        assertTrue(hypot(dx,dy)<2)
        val near=CameraPanCalibration.command(35.0,-20.0,1024,576,1.12,.34)
        assertTrue(abs(near.x)<35 && abs(near.y)<20)
    }
    @Test fun diagonalKeepsVerifierOverlapButCardinalCanRemainLong(){
        // Coordinate lattice only: this is a coverage proof, not a rendered
        // image, inference/training example, or assertion of camera motion.
        val w=1024;val h=576
        val points=(10 until 80 step 4).flatMap{y->
            (16 until 145 step 4).map{x->OverlayPoint(x*w/160,y*h/90)}
        }
        val overlap=ScreenCameraMotion.PanOverlap(w,h,null,points)
        assertFalse(overlap.supports(390,219))
        assertTrue(overlap.supports(390,0))
        val long=OverlayPoint(348,196)
        val safe=CameraPanCalibration.evidenceBounded(long,OverlayPoint(205,115),1.24,overlap)
        assertTrue(hypot(safe.x.toDouble(),safe.y.toDouble())<hypot(long.x.toDouble(),long.y.toDouble()))
        assertTrue(overlap.supports((safe.x*1.24).toInt(),(safe.y*1.24).toInt()))
        val cardinal=OverlayPoint(310,0)
        assertEquals(cardinal,CameraPanCalibration.evidenceBounded(cardinal,OverlayPoint(205,0),1.24,overlap))
    }
}
