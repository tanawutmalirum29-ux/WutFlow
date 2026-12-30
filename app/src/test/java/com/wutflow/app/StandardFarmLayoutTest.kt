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
        assertTrue(t.points.single{it.slot=="field-07"}.w<t.points.single{it.slot=="field-08"}.w)
        val visual=listOf("coop-1","coop-2","coop-3","bakery").map(::hit)
        val hints=StandardFarmLayout.proposals(t,visual,1400,900)
        assertTrue(hints.filter { it.expectedId=="crop.*" }.all { it.strongLayout })
        assertTrue(hints.count { it.expectedId=="crop.*" }>=4)
        assertTrue(hints.all { it.fits(1400,900) })
    }
    private fun field(slot:String,ox:Double,oy:Double,s:Double,score:Double=.88,kind:String="crop.field_empty"):ScanMatch {
        val p=t.points.single{it.slot==slot}
        val bw=(p.w*s).roundToInt();val bh=(p.h*s).roundToInt()
        val name=if(kind=="crop.wheat")"ข้าวสาลี" else "แปลงว่าง"
        val label=Identity(kind,name,"Field","crop",Place.SOIL)
        return ScanMatch(ScanBox((ox+p.x*s-bw*.5).roundToInt(),(oy+p.y*s-bh*.5).roundToInt(),bw,bh,ScanHint.FIELD),label,score)
    }
    @Test fun multipleFieldPatternIdentifiesPermanentSlotsAtDifferentZooms() {
        val slots=(1..6).map{"field-%02d".format(it)}
        val first=slots.map{field(it,355.0,18.0,80.0)}
        val fit=StandardFarmLayout.fit(t,first,640,360)
        assertNotNull(fit);assertTrue(fit!!.stable)
        assertEquals(slots,StandardFarmLayout.assign(t,first,640,360,fit).map{it.layoutPoint?.slot})
        val scaled=slots.map{field(it,260.0,30.0,60.0)}
        val zoom=StandardFarmLayout.fit(t,scaled,640,360)
        assertTrue(zoom?.stable==true)
        assertEquals(slots,StandardFarmLayout.assign(t,scaled,640,360,zoom).map{it.layoutPoint?.slot})
        assertNull(StandardFarmLayout.fit(t,first.take(2),640,360))
        val changed=field("field-04",287.0,-14.0,80.0,kind="crop.wheat")
        val prior=fit.moved(-68,-32)
        val carried=StandardFarmLayout.fit(t,listOf(changed),640,360,prior)
        assertTrue(carried?.stable==true)
        val identified=StandardFarmLayout.assign(t,listOf(changed),640,360,carried).single()
        assertEquals("field-04",identified.layoutPoint?.slot)
        assertEquals("crop.wheat",identified.label.id)
        assertTrue(identified.title(true).contains("แปลง 4"))
    }
    @Test fun journalWritesStableSlotIdAndNeverNumbersAmbiguousPair() {
        val sample=(1..6).map{field("field-%02d".format(it),355.0,18.0,80.0)}
        val fit=StandardFarmLayout.fit(t,sample,640,360)!!
        val identified=StandardFarmLayout.assign(t,sample,640,360,fit)
        val key=ModelKey("mobilenetv3-small","1.0.0","a".repeat(64),PREPROCESS,DIM)
        ScanLayoutJournal.begin()
        try {
            ScanLayoutJournal.record(identified,640,360,"1.4.0",key,t,registration=fit)
            val obs=JSONObject(ScanLayoutJournal.export()).getJSONArray("frames").getJSONObject(0).getJSONArray("observations")
            val ids=(0 until obs.length()).map{obs.getJSONObject(it).getString("slot_id")}
            assertEquals((1..6).map{"field-%02d".format(it)}.toSet(),ids.toSet())
            assertTrue(StandardFarmLayout.assign(t,sample.take(2),640,360,null).all{it.layoutPoint==null})
        } finally {ScanLayoutJournal.begin()}
    }
    @Test fun resetSessionSealsOldFramesAndNewScanStartsEmpty() {
        val one=field("field-04",355.0,18.0,80.0)
        val key=ModelKey("mobilenetv3-small","1.0.0","a".repeat(64),PREPROCESS,DIM)
        val first=ScanLayoutJournal.begin()
        try {
            ScanLayoutJournal.record(listOf(one),640,360,"1.5.0",key,t,session=first)
            assertNull(ScanLayoutJournal.snapshot())
            ScanLayoutJournal.seal(first)
            assertNotNull(ScanLayoutJournal.snapshot())
            ScanLayoutJournal.record(listOf(one.copy(box=one.box.copy(x=one.box.x+20))),640,360,"1.5.0",key,t,session=first)
            assertEquals(1,ScanLayoutJournal.count())
            val second=ScanLayoutJournal.begin()
            assertNotEquals(first,second)
            assertEquals(0,ScanLayoutJournal.count())
            ScanLayoutJournal.record(listOf(one),640,360,"1.5.0",key,t,session=first)
            assertEquals(0,ScanLayoutJournal.count())
            ScanLayoutJournal.clear()
            assertFalse(ScanLayoutJournal.isScanning())
            assertNull(ScanLayoutJournal.snapshot())
        } finally { ScanLayoutJournal.clear() }
    }
    @Test fun separatorMachinesAreDistinctLandmarksInNewTemplate() {
        assertTrue(t.points.any{it.id=="machine.sugar_mill"})
        assertTrue(t.points.any{it.id=="machine.popcorn_pot"})
        val scale=70.0;val ox=270.0;val oy=30.0
        val machines=t.points.filter{it.id in setOf("machine.sugar_mill","machine.popcorn_pot")}.map { p ->
            val w=(p.w*scale).roundToInt();val h=(p.h*scale).roundToInt()
            ScanMatch(ScanBox((ox+p.x*scale-w*.5).roundToInt(),(oy+p.y*scale-h*.5).roundToInt(),w,h),
                Identity(p.id,p.name,p.slot,"machine",Place.MACHINE),.91)
        }
        val beds=(1..5).map{field("field-%02d".format(it),ox,oy,scale)}
        val fit=StandardFarmLayout.fit(t,machines+beds,640,360)
        assertTrue(fit?.stable==true)
        assertEquals((1..5).map{"field-%02d".format(it)},StandardFarmLayout.assign(t,beds,640,360,fit).map{it.layoutPoint?.slot})
    }
    @Test fun registeredFarmRejectsFalseSingletonButRetainsUnknownAndUncertainViews() {
        val anchors=listOf("coop-1","coop-2","coop-3","silo").map(::hit)
        val oven=hit("bakery")
        // User report: red machine beside silo was called bakery, actual bakery farther down.
        val falseOven=oven.copy(box=oven.box.copy(x=680,y=40))
        val unknown=oven.copy(label=Identity("machine.unknown_fixture","Unknown","Unknown","machine",Place.MACHINE),box=oven.box.copy(x=780,y=240))
        val visual=anchors+listOf(oven,falseOven,unknown)
        val fit=StandardFarmLayout.fit(t,visual,w,h)!!
        assertTrue(fit.stable)
        val resolved=StandardFarmLayout.assign(t,visual,w,h,fit)
        assertEquals(1,resolved.count{it.label.id=="machine.bakery"})
        assertTrue(resolved.any{it.layoutPoint?.slot=="bakery" && it.box==oven.box})
        assertTrue(resolved.any{it.label.id=="machine.unknown_fixture"})
        // Not enough independent anchors: do not use an uncertain map to erase a visual hit.
        assertEquals(2,StandardFarmLayout.assign(t,listOf(oven,falseOven),w,h,null).size)
        val onlyOven=StandardFarmLayout.assign(t,listOf(falseOven),w,h,fit)
        assertEquals(1,onlyOven.size)
        val hints=StandardFarmLayout.proposals(t,anchors+falseOven,w,h,fit)
        assertTrue(hints.any{it.expectedId=="machine.bakery" && it.strongLayout})
    }

    @Test fun userReportedSiloAndCoopsLocateRealBakeryNotRedMachine() {
        fun observed(slot:String,x:Int,y:Int,w:Int,h:Int)=
            hit(slot).copy(box=ScanBox(x,y,w,h),score=.93)
        // Measured bounding rectangles from the reported overview, without image data.
        val anchors=listOf(observed("coop-1",98,449,184,155),
            observed("coop-2",203,502,183,157),observed("coop-3",300,554,194,164),
            observed("silo",573,313,97,161))
        val actual=observed("bakery",372,440,134,113)
        val falseBakery=observed("bakery",658,287,110,107)
        val all=anchors+listOf(actual,falseBakery)
        val fit=StandardFarmLayout.fit(t,all,1280,720)!!
        assertTrue(fit.stable)
        val visible=StandardFarmLayout.assign(t,all,1280,720,fit)
        assertEquals(listOf(actual.box),visible.filter{it.label.id=="machine.bakery"}.map{it.box})
        assertEquals("bakery",visible.single{it.label.id=="machine.bakery"}.layoutPoint?.slot)
    }

    @Test fun previewMatchesExportAndNeverInventsUnseenSlots() {
        val beds=(1..6).map{field("field-%02d".format(it),355.0,18.0,80.0)}
        val fit=StandardFarmLayout.fit(t,beds,640,360)!!
        val key=ModelKey("mobilenetv3-small","1.0.0","a".repeat(64),PREPROCESS,DIM)
        val token=ScanLayoutJournal.begin()
        try{
            ScanLayoutJournal.record(beds,640,360,"1.5.0",key,t,session=token,registration=fit)
            ScanLayoutJournal.seal(token)
            val review=ScanLayoutJournal.review()
            assertEquals(6,review.count)
            assertEquals(6,review.aligned.size)
            assertEquals((1..6).map{"field-%02d".format(it)}.toSet(),review.aligned.map{it.slot}.toSet())
            assertEquals(review,ScanReview.from(ScanLayoutJournal.snapshot()!!.payload))
            assertFalse(ScanLayoutJournal.export().contains("machine.bakery"))
            val next=ScanLayoutJournal.begin()
            ScanLayoutJournal.record(listOf(beds.first()),640,360,"1.5.0",key,t,session=next)
            assertEquals(1,ScanLayoutJournal.review().count)
            assertTrue(ScanLayoutJournal.review().aligned.isEmpty())
        }finally{ScanLayoutJournal.clear()}
    }

    @Test fun coopAndSiloLocateBakeryWithTwoIndependentAnchors() {
        val anchors=listOf(hit("coop-1"),hit("silo"))
        val fit=StandardFarmLayout.fit(t,anchors,w,h)!!
        assertTrue(fit.stable)
        val hints=StandardFarmLayout.proposals(t,anchors,w,h,fit).filter{it.expectedId=="machine.bakery"}
        assertTrue(hints.size>=2 && hints.all{it.strongLayout})
        val falseOven=hit("bakery").let{it.copy(box=it.box.copy(x=680,y=40))}
        assertFalse(StandardFarmLayout.assign(t,anchors+falseOven,w,h,fit).any{it.label.id=="machine.bakery"})
    }

    @Test fun tallCornCanopyRetainsNumberedBedWithoutChangingPermanentFootprint(){
        val fit=LayoutFit(355.0,18.0,80.0,6,.08,true)
        val corn=Identity("crop.corn","ข้าวโพด","Corn","crop",Place.PLOT,listOf("ripe"),"ripe")
        val bw=(2.4961*fit.scale).roundToInt();val bh=(1.4219*fit.scale).roundToInt()
        val cx=fit.ox-.3299*fit.scale;val cy=fit.oy+1.9241*fit.scale
        val hit=ScanMatch(ScanBox((cx-bw*.5).roundToInt(),(cy-bh*.5).roundToInt(),bw,bh,ScanHint.FIELD),corn,.9192)
        assertEquals("field-03",StandardFarmLayout.assign(t,listOf(hit),640,360,fit).single().layoutPoint?.slot)
    }

    @Test fun siloVetoesHumanFalseSugarBeforeMultiAnchorFit(){
        val silo=hit("silo").copy(box=ScanBox(525,167,89,152,ScanHint.SILO),score=.9106)
        val falseSugar=hit("sugar-mill").copy(box=ScanBox(191,273,27,35,ScanHint.SUGAR),score=.8782)
        val clean=StandardFarmLayout.rejectContradictions(t,listOf(silo,falseSugar),640,360)
        assertEquals(listOf(silo),clean)
        val one=StandardFarmLayout.fit(t,clean,640,360)!!
        assertEquals(1,one.anchors)
        assertFalse(one.stable)
        assertTrue(StandardFarmLayout.proposals(t,clean,640,360,one).any{it.expectedId=="animal.chicken"})
        // One strong anchor proposes nearby objects, but never fabricates a label.
        assertEquals(listOf(silo),StandardFarmLayout.assign(t,listOf(silo,falseSugar),640,360,one))
    }

    @Test fun verifiedMachineLocationRejectsFalseEmptyField(){
        val anchors=listOf(hit("coop-1"),hit("coop-2"),hit("coop-3"),hit("silo"))
        val dairy=hit("dairy")
        val soil=Identity("crop.field_empty","แปลงว่าง","Empty field","crop",Place.SOIL,listOf("empty"),"empty")
        val falseBed=dairy.copy(label=soil,score=.94)
        val fit=StandardFarmLayout.fit(t,anchors,w,h)!!
        assertTrue(fit.stable)
        assertFalse(StandardFarmLayout.assign(t,anchors+falseBed,w,h,fit).any{it.label.id=="crop.field_empty"})
        assertTrue(StandardFarmLayout.proposals(t,anchors+falseBed,w,h,fit).any{it.expectedId=="machine.dairy"})
    }

    @Test fun fourthCoopFalsePositiveCannotSurviveThreeConfirmedSlots() {
        val anchors=listOf("coop-1","coop-2","coop-3","bakery").map(::hit)
        val extra=hit("coop-1").let{m->m.copy(box=m.box.copy(x=m.box.x-40,y=m.box.y-36,w=m.box.w/2,h=m.box.h/2),score=.95)}
        val fit=requireNotNull(StandardFarmLayout.fit(t,anchors+extra,w,h))
        assertTrue(fit.stable)
        val hits=StandardFarmLayout.assign(t,anchors+extra,w,h,fit)
        assertEquals(3,hits.count{it.label.id=="animal.chicken"})
        assertEquals(setOf("coop-1","coop-2","coop-3"),hits.filter{it.label.id=="animal.chicken"}.map{it.layoutPoint?.slot}.toSet())
    }

    @Test fun realClipPopcornAndFullFieldResolveWithoutEdgeFragments(){
        // 0.13.0 trace t=2.04s: the visible tomato plot was called carrot.
        // Type correction is a separate recognition improvement; identity
        // depends on observed geometry, not which crop is growing.
        val pop=hit("popcorn-pot").copy(box=ScanBox(388,9,138,123,ScanHint.POPCORN),score=.965)
        val tomato=field("field-06",0.0,0.0,100.0,score=.95,kind="crop.tomato")
            .copy(box=ScanBox(221,118,251,126,ScanHint.FIELD))
        val edge=field("field-07",0.0,0.0,100.0,score=.854)
            .copy(box=ScanBox(532,139,108,68,ScanHint.FIELD))
        val observed=listOf(pop,tomato,edge)
        val fit=StandardFarmLayout.fit(t,observed,640,352)
        assertTrue(fit?.stable==true)
        assertEquals("field-06",StandardFarmLayout.assign(t,observed,640,352,fit)[1].layoutPoint?.slot)
        // No number or action authority from the sole machine, a clipped
        // neighbor, low confidence, or a map-generated candidate.
        for(bad in listOf(edge,tomato.copy(score=.89),tomato.copy(box=tomato.box.copy(hint=ScanHint.LAYOUT)),
            tomato.copy(box=tomato.box.copy(x=0)),tomato.copy(box=tomato.box.copy(y=5,w=120,h=40)))) {
            val uncertain=StandardFarmLayout.fit(t,listOf(pop,bad),640,352)
            assertFalse(uncertain?.stable==true)
        }
        assertFalse(StandardFarmLayout.fit(t,listOf(pop),640,352)?.stable==true)
    }

    @Test fun realClipSugarClippedAtTopAndFullFieldResolveFromVisiblePortion(){
        // 0.13.0 scan trace t=17.91s after moving the farm.
        val sugar=hit("sugar-mill").copy(box=ScanBox(308,0,90,77,ScanHint.SUGAR),score=.942)
        val bed=field("field-03",0.0,0.0,100.0,score=.925)
            .copy(box=ScanBox(100,59,243,118,ScanHint.FIELD))
        val fit=StandardFarmLayout.fit(t,listOf(sugar,bed),640,352)
        assertTrue(fit?.stable==true)
        assertEquals("field-03",StandardFarmLayout.assign(t,listOf(sugar,bed),640,352,fit)[1].layoutPoint?.slot)
        for(bad in listOf(sugar.copy(score=.91),sugar.copy(box=sugar.box.copy(x=50)),
            sugar.copy(box=sugar.box.copy(hint=ScanHint.OBJECT)),sugar.copy(box=sugar.box.copy(h=30)))) {
            assertFalse(StandardFarmLayout.fit(t,listOf(bad,bed),640,352)?.stable==true)
        }
    }
}
