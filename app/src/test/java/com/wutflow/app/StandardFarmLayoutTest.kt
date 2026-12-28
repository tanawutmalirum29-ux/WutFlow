package com.wutflow.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class StandardFarmLayoutTest {
    private val t=FarmLayoutTemplate.starter
    private val w=960
    private val h=540
    private val scale=105.0
    private val ox=230.0
    private val oy=230.0
    private fun hit(slot:String):ScanMatch {
        val p=t.points.single { it.slot==slot }
        val bw=(p.w*scale).roundToInt();val bh=(p.h*scale).roundToInt()
        val label=Identity(p.id,p.name,p.slot,if(p.id.startsWith("animal."))"animal" else if(p.id.startsWith("machine."))"machine" else "building",
            if(p.id=="animal.chicken")Place.CHICKEN_PEN else if(p.id=="machine.bakery")Place.BAKERY else Place.SILO)
        return ScanMatch(ScanBox((ox+p.x*scale-bw/2.0).roundToInt(),(oy+p.y*scale-bh/2.0).roundToInt(),bw,bh),
            label,.98,FloatArray(DIM){if(it==1)1f else 0f})
    }
    @Test fun distinctAnchorPredictsNeighborsButRepeatedSinglePenDoesNot() {
        val oven=hit("bakery")
        val fit=StandardFarmLayout.fit(t,listOf(oven),w,h)
        assertNotNull(fit)
        assertEquals(1,fit!!.anchors)
        val hints=StandardFarmLayout.proposals(t,listOf(oven),w,h)
        assertEquals(3,hints.count { it.expectedId=="animal.chicken" })
        assertTrue(hints.any { it.expectedId=="crop.*" })
        assertTrue(hints.none { it.expectedId=="machine.bakery" })
        assertNull(StandardFarmLayout.fit(t,listOf(hit("coop-1")),w,h))
        assertNull(StandardFarmLayout.fit(t,listOf(hit("coop-1"),hit("coop-2")),w,h))
    }
    @Test fun registrationSurvivesScalePanAndUsesMultipleInstances() {
        val visual=listOf("coop-1","coop-2","coop-3","bakery").map(::hit)
        val fit=StandardFarmLayout.fit(t,visual,w,h)
        assertNotNull(fit);assertEquals(4,fit!!.anchors)
        assertEquals(scale,fit.scale,2.0)
        assertEquals(ox,fit.ox,2.0)
        assertEquals(oy,fit.oy,2.0)
        val zoomed=visual.map { m -> m.copy(box=m.box.copy(x=(m.box.x*.8+60).roundToInt(),y=(m.box.y*.8+20).roundToInt(),w=(m.box.w*.8).roundToInt(),h=(m.box.h*.8).roundToInt())) }
        val next=StandardFarmLayout.fit(t,zoomed,w,h)
        assertNotNull(next);assertEquals(4,next!!.anchors);assertEquals(scale*.8,next.scale,2.0)
    }
    @Test fun inconsistentLayoutAbstainsAndExportDoesNotFabricateLabels() {
        val oven=hit("bakery")
        val silo=hit("silo").let{it.copy(box=it.box.copy(x=100,y=350))}
        assertNull(StandardFarmLayout.fit(t,listOf(oven,silo),w,h))
        val key=ModelKey("mobilenetv3-small","1.0.0","a".repeat(64),PREPROCESS,DIM)
        ScanLayoutJournal.begin()
        try{
            ScanLayoutJournal.record(listOf(oven),w,h,"1.1.0",key,t)
            ScanLayoutJournal.record(listOf(oven),w,h,"1.1.0",key,t)
            assertEquals(1,ScanLayoutJournal.count())
            val root=JSONObject(ScanLayoutJournal.export())
            val frame=root.getJSONArray("frames").getJSONObject(0)
            val records=frame.getJSONArray("observations")
            assertEquals(1,records.length())
            assertEquals("machine.bakery",records.getJSONObject(0).getString("type_id"))
            assertFalse(records.getJSONObject(0).getBoolean("human_reviewed"))
            assertEquals("single_anchor_estimate",frame.getString("layout_registration"))
            assertFalse(root.toString().contains("screenshot"))
        }finally{ScanLayoutJournal.begin()}
    }
    @Test fun layoutEightBedsAndKnownAnchorsGuideVisibleNeighborsOnly() {
        assertEquals(8,t.points.count { it.field })
        assertTrue(t.points.single{it.slot=="field-g"}.w<t.points.single{it.slot=="field-h"}.w)
        val visual=listOf("coop-1","coop-2","coop-3","bakery").map(::hit)
        val hints=StandardFarmLayout.proposals(t,visual,1400,900)
        assertTrue(hints.filter { it.expectedId=="crop.*" }.all { it.strongLayout })
        assertTrue(hints.count { it.expectedId=="crop.*" }>=4)
        assertTrue(hints.all { it.fits(1400,900) })
    }
}
