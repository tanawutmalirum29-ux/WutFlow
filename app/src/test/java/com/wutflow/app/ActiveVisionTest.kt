package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class ActiveVisionTest {
    private val frame=HarvestFrame(640,360,IntArray(640*360){0x5ca835})
    private val field=VisibleWheatField(List(12){i->OverlayPoint(310+(i%4-i/4)*30,150+(i%4+i/4)*15)},4,3,60,30)
    @Test fun obstructedTargetUsesSmallSafePanNotDiamondTap(){
        val panel=ScanBox(225,235,220,40)
        val move=ActiveVision.Session().choose(frame,null,
            ActiveVision.Observation(field.bounds(),.75,panel,complete=false),emptyList(),1000)!!
        assertEquals(ActiveVision.Method.PAN,move.method)
        assertEquals(2,move.path.size)
        assertTrue(move.path.none{it.x in panel.x until panel.right && it.y in panel.y until panel.bottom})
        assertTrue(move.path.none{it.x in field.bounds().x until field.bounds().right && it.y in field.bounds().y until field.bounds().bottom})
    }
    @Test fun reasonsSelectDifferentRecovery(){
        val centered=ScanBox(260,130,120,80)
        fun action(o:ActiveVision.Observation)=ActiveVision.Session().choose(frame,null,o,emptyList(),1000)!!.method
        assertEquals(ActiveVision.Method.WAIT,action(ActiveVision.Observation(centered,.2,steady=false)))
        assertEquals(ActiveVision.Method.ZOOM_IN,action(ActiveVision.Observation(centered,.2,detail=false)))
        assertEquals(ActiveVision.Method.ZOOM_OUT,action(ActiveVision.Observation(ScanBox(-10,130,90,80),.2,complete=false)))
        assertEquals(ActiveVision.Method.ZOOM_OUT,action(ActiveVision.Observation(centered,.2,complete=false)))
        assertEquals(ActiveVision.Method.ZOOM_IN,action(ActiveVision.Observation(centered,.2,conflict=true)))
    }
    @Test fun failedMethodsChangeAndBudgetStops(){
        val results=mutableListOf<ActiveVision.Outcome>()
        val s=ActiveVision.Session(trace={results+=it})
        val o=ActiveVision.Observation(field.bounds(),.5,ScanBox(210,240,210,48))
        val a=s.choose(frame,null,o,emptyList(),0)!!
        s.observe(1000,.5,false)
        val b=s.choose(frame,null,o,emptyList(),1000)!!
        assertNotEquals(a.method,b.method)
        s.observe(2000,.9,false)
        assertFalse(results.last().success)
        assertNull(s.choose(frame,null,o,emptyList(),13_000))
    }
    @Test fun onlyIndependentlyVerifiedImprovementChangesHistory(){
        var changed=0
        val h=ActiveVision.History(persist={_,_->changed++})
        val s=ActiveVision.Session(h)
        val o=ActiveVision.Observation(field.bounds(),.5,steady=false)
        s.choose(frame,null,o,emptyList(),100)
        s.observe(200,1.0,false)
        assertTrue(h.preference(ActiveVision.Problem.MOVING,ActiveVision.Method.WAIT)<.5)
        val second=ActiveVision.Session(h)
        second.choose(frame,null,o,emptyList(),100)
        second.observe(200,1.0,true)
        assertEquals(2,changed)
    }
    @Test fun allCellsRequireTwoFreshFramesAndCameraChangesResetVotes(){
        val c=SowResultEvidence.Consensus()
        val all=(0..11).toSet()
        val partial=SowResultEvidence.Cells(all-11,emptySet(),12)
        assertNull(c.observe(partial,field))
        assertFalse(c.observe(partial,field)!!.full)
        val full=SowResultEvidence.Cells(all,emptySet(),12)
        assertNull(c.observe(full,field.translated(30,20)))
        assertTrue(c.observe(full,field.translated(30,20))!!.full)
        // A stale old frame cannot complete a newly positioned field.
        assertNull(c.observe(full,field))
    }
    @Test fun onlyFreshVacanciesCanBeRouted(){
        val c=SowResultEvidence.Consensus()
        val bare=setOf(0,1,2,11)
        val planted=(0..11).toSet()-bare
        val current=SowResultEvidence.Cells(planted,bare,12)
        assertNull(c.observe(current,field))
        val stable=c.observe(current,field)!!
        assertTrue(stable.complete);assertFalse(stable.full)
        val path=ActiveVision.vacancyRoute(field,stable.bare,0)
        assertEquals(listOf(0,1,2).map{field.points[it]},path)
        assertEquals(listOf(field.points[11]),ActiveVision.vacancyRoute(field,stable.bare,11))
        assertTrue(ActiveVision.vacancyRoute(field,stable.bare,4).isEmpty())
    }
    @Test fun pendingSowNeverAdvancesRotationOrBecomesSuccess(){
        val p=PlotPlan("field-01","g",Rotation(listOf(Crop.CORN,Crop.WHEAT)),enabled=true)
            .copy(phase=PlotPhase.SOWING)
        val pending=p.awaitSowCheck(20_000,10_000)
        assertTrue(pending.active)
        assertEquals(PlotPhase.SOWING,pending.phase)
        assertNull(pending.current)
        assertEquals(Crop.CORN,pending.crop)
        assertEquals(0L,pending.completed)
    }
}
