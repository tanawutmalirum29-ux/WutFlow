package com.wutflow.app

import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only the user's real screen capture is used here. No raw frames are
 * committed, no synthetic image is used as training data. Optional private
 * replay: WF_DEC31_REPLAY_DIR points to the verified decoded frames. */
class WfDec31ReplayTest {
    private fun shot(t:Number):HarvestFrame {
        val dir=System.getenv("WF_DEC31_REPLAY_DIR")
        assumeTrue(!dir.isNullOrBlank())
        val im=ImageIO.read(File(dir,"f$t.png"))
        return HarvestFrame(im.width,im.height,im.getRGB(0,0,im.width,im.height,null,0,im.width))
    }
    private val bubble=ScanBox(0,0,132,132)
    private val corn=VisibleWheatField(List(12){i->OverlayPoint(552+(i%4-i/4)*46,300+(i%4+i/4)*23)},4,3,92,46)
    private val soy=VisibleWheatField(List(12){i->OverlayPoint(533+(i%4-i/4)*37,302+(i%4+i/4)*18)},4,3,74,37)
    @Test fun realPageOneSurvivesAWeakLastEmptyRing(){
        for(t in listOf(54,56,61)){
            val f=shot(t)
            val p=SeedMenuPager.controls(f,OverlayPoint(480,350),70,bubble)
            assertEquals("frame $t",1,p?.page)
        }
        for((t,y) in listOf(56 to 305,61 to 316)){
            val f=shot(t)
            val field=VisibleWheatField(List(12){i->OverlayPoint(535+(i%4-i/4)*37,y+(i%4+i/4)*19)},4,3,74,38)
            assertEquals(1,SeedMenuPager.onBed(f,field,field.points.indices.minBy{field.points[it].x},bubble)?.page)
        }
    }
    @Test fun realShortSwipeCoastsButRegisteredCornRemainsFull(){
        val old=shot(32);val next=shot(34)
        val panel=SowResultEvidence.growthPanel(old)
        assertNotNull(panel)
        val reg=PostActionView.register(WheatBedLock(corn,old),next,bubble,panel,null,OverlayPoint(-43,0))
        assertNotNull(reg)
        val field=reg!!.field
        assertTrue(kotlin.math.abs(field.points.first().x-(corn.points.first().x-117))<=4)
        assertNull(PostActionView.register(WheatBedLock(corn,old),next,bubble,panel,null,OverlayPoint(43,0)))
        val c=SowResultEvidence.Consensus()
        for(t in listOf(34.2,34.5)){
            val f=shot(t);val cells=SowResultEvidence.cells(null,f,field,bubble,SowResultEvidence.growthPanel(f))
            assertEquals(12,cells.planted.size)
            val result=c.observe(cells,field)
            if(t==34.5)assertTrue(result!!.full)
        }
    }
    @Test fun soybeanAndBareFieldsAreNotConfused(){
        for(t in listOf(80,82,84)){
            val f=shot(t);val field=if(t==84)soy.translated(-48,-93) else soy
            assertEquals("frame $t",12,SowResultEvidence.cells(null,f,field,bubble,SowResultEvidence.growthPanel(f)).planted.size)
        }
        for((t,y) in listOf(56 to 305,61 to 316)){
            val f=shot(t)
            val field=VisibleWheatField(List(12){i->OverlayPoint(535+(i%4-i/4)*37,y+(i%4+i/4)*19)},4,3,74,38)
            val cells=SowResultEvidence.cells(null,f,field,bubble,null)
            assertEquals(0,cells.planted.size);assertEquals(12,cells.bare.size)
        }
    }
}
