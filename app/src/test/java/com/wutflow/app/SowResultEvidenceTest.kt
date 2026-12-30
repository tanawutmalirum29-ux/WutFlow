package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class SowResultEvidenceTest {
    private val width=640
    private val height=360
    private val field=VisibleWheatField(List(12){i->
        val row=i/3;val col=i%3
        OverlayPoint(300+(col-row)*32,180+(col+row)*16)
    },3,4,64,32)
    private fun scene(planted:Set<Int> = emptySet(),yellow:Boolean=false, timer:Boolean=false):HarvestFrame {
        val rgb=IntArray(width*height){i->
            val x=i%width;val y=i/width
            if((x/7+y/9)%3==0)0x488c25 else 0x6baa3c
        }
        for((i,p) in field.points.withIndex())for(y in p.y-15..p.y+15)for(x in p.x-31..p.x+31){
            if(kotlin.math.abs(x-p.x)*16+kotlin.math.abs(y-p.y)*32>32*16)continue
            val bare=if((x+y)%9<4)0xb76120 else 0x9c4d1b
            val leaf=if(yellow)0xb79831 else 0x78b232
            rgb[y*width+x]=if(i in planted && (x/2+y)%4==0)leaf else bare
        }
        if(timer){
            for(y in 275..317)for(x in 220..535)rgb[y*width+x]=0xffffff
            for(y in 287..302)for(x in 235..434)rgb[y*width+x]=0x146acd
        }
        return HarvestFrame(width,height,rgb)
    }
    @Test fun realBeforeAfterWheatAndGoldCornNeedActualChanges(){
        val empty=scene()
        val baseline=WheatBedLock(field,empty)
        assertTrue(SowResultEvidence.changed(baseline,empty,field,null,null).isEmpty())
        val all=field.points.indices.toSet()
        assertEquals(all,SowResultEvidence.changed(baseline,scene(all),field,null,null))
        assertEquals(all,SowResultEvidence.changed(baseline,scene(all,yellow=true),field,null,null))
        val partial=setOf(1,4,8)
        assertEquals(partial,SowResultEvidence.changed(baseline,scene(partial,yellow=true),field,null,null))
    }
    @Test fun nativeProgressPanelIsOnlyAnOcclusionMask(){
        assertNull(SowResultEvidence.growthPanel(scene()))
        val raw=scene(timer=true)
        val panel=SowResultEvidence.growthPanel(raw)
        assertNotNull(panel)
        assertTrue(SowResultEvidence.changed(WheatBedLock(field,scene()),raw,field,null,panel).isEmpty())
        val mask=ScanBox(0,0,width,height)
        assertTrue(SowResultEvidence.changed(WheatBedLock(field,scene()),scene(field.points.indices.toSet()),field,mask,null).isEmpty())
    }
    @Test fun timerOccludesCellsThenFreshMovedViewProvesEveryCell(){
        val initial=scene()
        val baseline=WheatBedLock(field,initial)
        val all=field.points.indices.toSet()
        val obstructed=scene(all,timer=true)
        val panel=assertNotNullAndGet(SowResultEvidence.growthPanel(obstructed))
        val first=SowResultEvidence.cells(baseline,obstructed,field,null,panel)
        assertTrue(first.planted.isNotEmpty())
        assertFalse(first.full)
        val consensus=SowResultEvidence.Consensus()
        assertNull(consensus.observe(first,field))
        assertFalse(consensus.observe(first,field)!!.full)
        val move=ActiveVision.Session().choose(obstructed,null,ActiveVision.Observation(field.bounds(),
            first.confidence,panel,complete=false),emptyList(),1000)!!
        // The simulator applies a small camera shift and dismisses the native
        // panel. Reproject the physical bed and require two NEW observations.
        val clear=scene(all)
        val dx=0;val dy=-32
        val shifted=HarvestFrame(width,height,IntArray(width*height){i->
            val x=i%width;val y=i/width-dy
            if(y in 0 until height)clear.rgb[y*width+x]else 0x6baa3c
        })
        val moved=field.translated(dx,dy)
        val after=SowResultEvidence.cells(baseline,shifted,moved,null,null)
        assertEquals(all,after.planted)
        assertNull(consensus.observe(after,moved))
        assertTrue(consensus.observe(after,moved)!!.full)
        assertTrue(move.method==ActiveVision.Method.PAN || move.method==ActiveVision.Method.RELOCALIZE)
    }
    @Test fun partiallyPlantedCellsAreNeverPromotedByTwoPositiveCells(){
        val baseline=WheatBedLock(field,scene())
        val partial=scene(setOf(1,4,8))
        val first=SowResultEvidence.cells(baseline,partial,field,null,null)
        assertEquals(setOf(1,4,8),first.planted)
        assertFalse(first.full)
        val c=SowResultEvidence.Consensus()
        assertNull(c.observe(first,field))
        val evidence=c.observe(first,field)!!
        assertFalse(evidence.full)
        assertTrue(evidence.bare.intersect(evidence.planted).isEmpty())
    }
    @Test fun movingOcclusionsNeedTwoVotesPerCellAndNeverAuthorizeBareTopUp(){
        val all=field.points.indices.toSet()
        val c=SowResultEvidence.Consensus()
        assertNull(c.observe(SowResultEvidence.Cells(all-setOf(1),emptySet(),12),field))
        assertFalse(c.observe(SowResultEvidence.Cells(all-setOf(2),emptySet(),12),field)!!.full)
        val third=c.observe(SowResultEvidence.Cells(all-setOf(3),emptySet(),12),field)!!
        assertTrue(third.full)
        assertTrue(third.bare.isEmpty())
        val contradiction=c.observe(SowResultEvidence.Cells(all-setOf(5),setOf(5),12),field)!!
        assertFalse(5 in contradiction.planted)
        assertFalse(5 in contradiction.bare) // no current consecutive empty proof
        assertNull(c.observe(SowResultEvidence.Cells(all,emptySet(),12),field.translated(80,0)))
    }
    @Test fun brownOliveFurrowsCannotCountTheSamePixelAsPlantAndSoil(){
        val f=scene()
        for(p in field.points)for(y in p.y-14..p.y+14)for(x in p.x-30..p.x+30){
            if(kotlin.math.abs(x-p.x)*16+kotlin.math.abs(y-p.y)*32>32*16)continue
            f.rgb[y*width+x]=if((x+y)%4==0)0x9a6520 else 0xb76120
        }
        val cells=SowResultEvidence.cells(WheatBedLock(field,f),f,field,null,null)
        assertTrue(cells.planted.isEmpty())
    }
    private fun <T:Any> assertNotNullAndGet(value:T?):T {assertNotNull(value);return value!!}
    @Test fun completedButUnclearSowKeepsSlotActiveWithoutInventingCrop(){
        val p=PlotPlan("field-01","geometry",Rotation(listOf(Crop.WHEAT)),true,phase=PlotPhase.SOWING)
        val next=p.awaitSowCheck(10_000,9_000)
        assertEquals(PlotPhase.SOWING,next.phase)
        assertTrue(next.active);assertNull(next.current)
        assertEquals(40_000L,next.wake)
        assertEquals(9_000+Crop.WHEAT.growthMs,next.due)
        assertEquals(0,next.failures)
    }
}
