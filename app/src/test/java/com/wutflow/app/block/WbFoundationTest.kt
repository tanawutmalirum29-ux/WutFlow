package com.wutflow.app.block

import org.junit.Assert.*
import org.junit.Test

class WbFoundationTest {
    private val viewport=WbRect(0.0,0.0,1.0,1.0)
    private val g=WbGeometry("example.block.test",800,1200,0,viewport)
    private val board=WbRect(.05,.10,.95,.70)
    private val tray=WbRect(.03,.72,.97,.92)
    private val regions=mapOf(WbRegion.BOARD to board,WbRegion.TRAY to tray,
        WbRegion.SLOT_1 to WbRect(.05,.75,.30,.90),WbRegion.SLOT_2 to WbRect(.35,.75,.60,.90),
        WbRegion.SLOT_3 to WbRect(.65,.75,.90,.90))
    private fun frame(t:Long,geo:WbGeometry=g,epoch:Long=1)=WbFrameCapture(geo,800,1200,t,epoch)
    private val gray=WbGray(8,8,IntArray(64){if(it%2==0)90 else 160})
    @Test fun calibrationRequiresCoreAndValidPhysicalSquare() {
        assertNull(WbCalibration(g,1,regions).issue())
        assertEquals("core_regions_missing",WbCalibration(g,1,mapOf(WbRegion.BOARD to board)).issue())
        assertEquals("board_not_square",WbCalibration(g,1,regions+ (WbRegion.BOARD to WbRect(.05,.1,.5,.7))).issue())
        assertEquals("outside_game",WbCalibration(g,1,regions+(WbRegion.SCORE to WbRect(-.1,0.0,.1,.2))).issue())
    }
    @Test fun calibrationRejectsOverlapAndOutsideTray() {
        assertEquals("overlay_overlap",WbCalibration(g,1,regions).issue(WbRect(.4,.3,.5,.4)))
        assertEquals("slot_overlap",WbCalibration(g,1,regions+(WbRegion.SLOT_2 to regions.getValue(WbRegion.SLOT_1))).issue())
        assertEquals("slot_outside_tray",WbCalibration(g,1,regions+(WbRegion.SLOT_3 to WbRect(.05,.01,.1,.09))).issue())
        assertEquals("invalid_profile",WbCalibration(g,1,regions,schemaVersion=2).issue())
        assertFalse(WbRect(Double.NaN,.1,.9,.9).valid)
    }
    @Test fun viewportTransformAndOrientationAreSeparate() {
        val r=WbRect(.2,.3,.8,.9).within(WbRect(.0,.0,.5,.5))
        assertEquals(.2,r.left,.00001);assertEquals(.6,r.bottom,.00001)
        val landscape=g.copy(screenWidth=1200,screenHeight=800,rotation=1)
        assertNotEquals(g,landscape)
        assertNull(WbCalibration(landscape,1,mapOf(WbRegion.BOARD to WbRect(.1,.05,.7,.95)),1).issue(requireCore=false))
    }
    @Test fun onlyExplicitOtherPackagesAreEligible() {
        assertTrue(WbGeometry.packageAllowed("example.block.test"))
        for(id in listOf("","bad","../../x","com.wutflow.app","com.miniclip.eightballpool","com.supercell.hayday","com.playrix.gardenscapes","com.android.systemui"))
            assertFalse(id,WbGeometry.packageAllowed(id))
    }
    @Test fun stableRequiresThreeOrderedFramesAndResetsOnWindowOrRotation() {
        val s=WbStability()
        assertEquals(WbFrameState.CHANGING,s.assess(frame(100),gray,50).state)
        assertEquals(WbFrameState.CHANGING,s.assess(frame(400),gray,50).state)
        assertEquals(WbFrameState.STABLE,s.assess(frame(700),gray,50).state)
        assertEquals(WbFrameState.CHANGING,s.assess(frame(900,epoch=2),gray,50).state)
        assertEquals(WbFrameState.CHANGING,s.assess(frame(1200,g.copy(rotation=1),2),gray,50).state)
        assertEquals(WbFrameState.STALE,s.assess(frame(1200),gray,50).state)
        assertEquals(WbFrameState.STALE,s.assess(frame(1500),gray,1601).state)
    }
    @Test fun blackChangedAndLongIdenticalSamplesAreNotStableEvidence() {
        val s=WbStability()
        assertEquals(WbFrameState.BLACK_OR_FLAT,s.assess(frame(10),WbGray(8,8,IntArray(64)),20).state)
        s.assess(frame(100),gray,20);s.assess(frame(400),gray,20)
        val changed=WbGray(8,8,IntArray(64){if(it%2==0)180 else 50})
        assertEquals(WbFrameState.CHANGING,s.assess(frame(700),changed,20).state)
        var state=WbFrameState.CHANGING
        for(i in 1..28)state=s.assess(frame(700+i*500L),changed,20).state
        assertEquals(WbFrameState.UNCHANGED_TOO_LONG,state)
    }
    @Test fun grayscaleLatticeProposalOnSyntheticFixtureNotARealGame() {
        val w=112;val h=128
        val image=WbGray(w,h,IntArray(w*h){i->
            val x=i%w;val y=i/w
            if(x in 16..96 && y in 24..104 && ((x-16)%10==0 || (y-24)%10==0))240 else 30
        })
        val candidate=requireNotNull(WbBoardProposal.find(image))
        assertEquals(16.0/w,candidate.relative.left,.025)
        assertEquals(24.0/h,candidate.relative.top,.025)
        assertEquals(80.0/w,candidate.relative.width,.025)
        assertNull(WbBoardProposal.find(WbGray(w,h,IntArray(w*h){45})))
    }
}
