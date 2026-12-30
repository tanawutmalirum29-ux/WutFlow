package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

/** State-machine fixtures are NOT captured images, model examples or accuracy
 * evidence. Inject classifier responses to test reporting and safety only. */
class LayoutAuditTest {
    private val template=FarmLayoutTemplate("1.0.0",listOf(
        LayoutPoint("house","building.farmhouse","House",0.0,0.0,1.0,.8),
        LayoutPoint("barn","building.barn","Barn",-1.3,-.6,1.0,.8),
        LayoutPoint("shop","building.shop","Shop",1.3,-.6,1.0,.8),
        LayoutPoint("silo","building.silo","Silo",0.0,1.2,.8,1.0)
    ))
    private fun fresh()=HarvestFrame(1024,576,IntArray(1024*576){0x63ab37})
    private fun hits()=template.points.map{p->
        val w=(p.w*100).roundToInt();val h=(p.h*100).roundToInt()
        val box=ScanBox((512+p.x*100-w/2).roundToInt(),(276+p.y*100-h/2).roundToInt(),w,h,ScanHint.OBJECT,p.id)
        ScanMatch(box,Identity(p.id,p.name,p.name,"building",Place.OTHER),.96)
    }
    private fun report(session:LayoutAudit)=session.finish(10_000,"USER_STOPPED")
    @Test fun observationsRequireTwoFreshIndependentReadingsAndDontInventOtherSlots(){
        val audit=LayoutAudit(template,"0.15.14","1.7.13",CameraPanCalibration(),
            {_,_->hits()},{_,boxes->boxes.map{b->LayoutAudit.Prediction(b,b.expectedId,.95,b.expectedId,.95)}})
        val one=fresh()
        assertTrue(audit.inspect(one,null,1000) is LayoutAudit.Step.Again)
        assertEquals(0,audit.found)
        audit.inspect(one,null,1100);assertEquals(0,audit.found)
        assertTrue(audit.inspect(fresh(),null,1200) is LayoutAudit.Step.Again)
        assertEquals(1,audit.found)
        val report=report(audit)
        assertEquals(1,report.getInt("found_slots"))
        val slots=report.getJSONArray("slots")
        assertEquals(template.points.size,slots.length())
        val house=slots.getJSONObject(0);assertTrue(house.getBoolean("found"))
        assertEquals(1,house.getInt("distinct_confirmed_views"))
        assertEquals("FOUND",house.getJSONArray("views").getJSONObject(0).getString("status"))
        assertFalse(slots.getJSONObject(1).getBoolean("found"))
        assertEquals("NOT_CHECKED",slots.getJSONObject(1).getJSONArray("views").getJSONObject(0).getString("status"))
    }
    @Test fun permanentLayoutAloneCannotCountAFoundObject(){
        var called=0
        val audit=LayoutAudit(template,"0.15.14",null,CameraPanCalibration(),
            {_,_->emptyList()},{_,_->called++;emptyList()})
        audit.inspect(fresh(),null,1000)
        val report=report(audit)
        assertEquals(0,called);assertEquals(0,report.getInt("found_slots"))
        assertTrue(report.getBoolean("camera_only"))
        assertTrue(report.getBoolean("review_required"))
    }
    @Test fun wrongTopPredictionIsReportedButNeverMarkedFound(){
        val audit=LayoutAudit(template,"0.15.14","1.7.13",CameraPanCalibration(),
            {_,_->hits()},{_,boxes->boxes.map{b->LayoutAudit.Prediction(b,"machine.dairy",.97,null,null)}})
        repeat(3){audit.inspect(fresh(),null,1000L+it*400)}
        val report=report(audit)
        assertEquals(0,report.getInt("found_slots"))
        val view=report.getJSONArray("slots").getJSONObject(0).getJSONArray("views").getJSONObject(0)
        assertEquals("VISIBLE_NOT_RECOGNIZED",view.getString("status"))
        assertEquals("machine.dairy",view.getString("model_top_id"))
        assertTrue(view.isNull("observed_id"));assertTrue(view.isNull("model_accepted_id"))
    }
    @Test fun rejectedPreflightNeverClaimsAGestureOrAFoundSlot(){
        val audit=LayoutAudit(template,"0.15.15","1.7.13",CameraPanCalibration(),
            {_,_->emptyList()},{_,_->emptyList()})
        val f=fresh()
        val pinch=Pinch(listOf(OverlayPoint(200,250),OverlayPoint(240,250)),
            listOf(OverlayPoint(700,250),OverlayPoint(660,250)),false)
        audit.preflightRejected(LayoutAudit.Step.Zoom(pinch,f,null),"CORRIDOR_BLOCKED")
        val result=report(audit)
        assertEquals(0,result.getInt("zooms"));assertEquals(0,result.getInt("verified_zooms"))
        assertEquals(1,result.getInt("rejected_zoom_preflights"))
        assertEquals(0,result.getInt("found_slots"))
    }
    @Test fun outlineRejectsUniformLawnRoadAndMaskedArea(){
        val box=ScanBox(340,200,198,100)
        for(color in listOf(0x63ab37,0xb55124,0xe9eacb)){
            val f=HarvestFrame(1024,576,IntArray(1024*576){color})
            assertNull(AuditPlotOutline.find(f,box,null))
            assertNull(AuditPlotOutline.find(f,box,box))
        }
    }
    @Test fun viewsMustReallyChangeNotJustJitter(){
        val a=LayoutAudit.Pose(100.0,400.0,250.0,3,1024,576)
        assertTrue(a.stable(a.copy(x=403.0)))
        assertFalse(a.different(a.copy(scale=103.0),576))
        assertTrue(a.different(a.copy(scale=130.0),576))
        assertTrue(a.different(a.copy(x=500.0),576))
    }
}
