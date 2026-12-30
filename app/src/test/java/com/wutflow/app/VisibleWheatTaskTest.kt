package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class VisibleWheatTaskTest {
    /** Programmatically drawn field, never the user's screenshot. */
    private fun farm(growing:Boolean=false):HarvestFrame {
        val w=640;val h=360
        val pixels=IntArray(w*h){i->
            val x=i%w;val y=i/w;val u=x+2*y;val v=x-2*y
            when {
                u in 520..840 && v in -120..120 -> {
                    if(growing && (x/3+y/3)%2==0)0x79B22E else if((x/4)%2==0)0xB55124 else 0x8A5124
                }
                else -> 0x6CAA39
            }
        }
        return HarvestFrame(w,h,pixels)
    }
    @Test fun fullFieldDetectedFromGeometryWithoutUserGrid(){
        val f=farm();val field=VisibleWheatVision.fields(f).single()
        assertEquals(4,field.columns);assertEquals(3,field.rows);assertEquals(12,VisibleWheatVision.empty(f,field,null))
        assertNull(VisibleWheatVision.inspect(f).selection) // no open picker => never plant
        assertTrue(VisibleWheatVision.fields(farm(true)).isEmpty())
        assertEquals(12,VisibleWheatVision.sprouts(farm(true),field,null))
        assertTrue(VisibleWheatVision.fields(f,ScanBox(300,110,60,80)).isEmpty())
    }
    @Test fun routeStartsAtSelectedTileAndNeverCrossesToAnotherField(){
        for(c in listOf(3,4)){
            val r=12/c;val f=VisibleWheatField(List(12){i->OverlayPoint(i%c,i/c)},c,r,50,25)
            for(i in 0..11){val route=f.route(i);assertEquals(12,route.size);assertEquals(f.points[i],route.first());assertEquals(12,route.distinct().size)
                assertTrue(route.zipWithNext().all{(a,b)->abs(a.x-b.x)+abs(a.y-b.y)==1})}
        }
    }
    @Test fun fingerprintRequiresNativeWheatShapeNotAUniformGoldIcon(){
        val pattern="002002110000111110002111211002111111021111112021121111111111111012112112000121122"
        val img=IntArray(120*120){0x885522}
        for(j in 0..8)for(i in 0..8){val c=when(pattern[j*9+i]){'2'->0xFFEE91;'1'->0xF6CB22;else->0x885522};val x=60+(i-4)*5;val y=60+(j-4)*5;img[y*120+x]=c}
        val f=HarvestFrame(120,120,img)
        assertTrue(WheatSeedFingerprint.matches(f,60,60,20));assertEquals(1.0,WheatSeedFingerprint.score(f,60,60,20),.0001)
        assertFalse(WheatSeedFingerprint.matches(HarvestFrame(120,120,IntArray(14400){0xEFC61A}),60,60,20))
        assertFalse(WheatSeedFingerprint.matches(HarvestFrame(120,120,IntArray(14400){0x76BC39}),60,60,20))
    }
    private fun picker():HarvestFrame {
        val f=farm();val field=VisibleWheatVision.fields(f).single();val p=field.points[8]
        val w=(field.tileW*1.08).toInt();val h=(field.tileH*1.12).toInt()
        for(dx in -w/2..w/2)for(dy in -h/2..h/2){
            val radius=abs(dx)/(w/2.0)+abs(dy)/(h/2.0)
            if(radius in .94..1.07)f.rgb[(p.y+dy)*f.w+p.x+dx]=0xFFFFFA
        }
        val u=18;val sx=p.x-2*u;val sy=p.y-4*u
        fun dot(a:Int,b:Int,c:Int){val x=sx+a*u/4;val y=sy+b*u/4;for(dy in -1..1)for(dx in -1..1)f.rgb[(y+dy)*f.w+x+dx]=c}
        for(a in -10..-4)for(b in -4..0)dot(a,b,if(a==-8)0x171717 else 0xFFFCE2)
        for(a in 3..6)for(b in 2..5)dot(a,b,0xFFCF77)
        val pattern="002002110000111110002111211002111111021111112021121111111111111012112112000121122"
        for(b in -4..4)for(a in -4..4)dot(a,b,when(pattern[(b+4)*9+a+4]){'2'->0xFFEE91;'1'->0xF6CB22;else->0x885522})
        return f
    }
    @Test fun cameraPickerGuardRequiresActualSeedAndOutline(){
        val f=picker()
        assertNotNull(CameraPanSafety.picker(f,null))
        assertNull(CameraPanSafety.picker(farm(),null))
        assertNull(CameraPanSafety.picker(farm(true),null))
        assertNull(CameraPanSafety.picker(f,ScanBox(0,0,f.w,f.h)))
    }
    @Test fun positivePickerRequiresTwoFramesThenOneCompleteDragAndPositiveSprouts(){
        val f=picker();val r=VisibleWheatVision.inspect(f);assertNotNull("native picker and outline",r.selection)
        val cycle=VisibleWheatCycle();assertEquals(VisibleWheatCycle.Step.Wait,cycle.inspect(f));val drag=cycle.inspect(f) as VisibleWheatCycle.Step.Drag
        assertEquals(13,drag.points.size);assertEquals(12,drag.points.drop(1).distinct().size)
        assertEquals(VisibleWheatCycle.Step.Wait,cycle.inspect(farm(true)))
        assertEquals(VisibleWheatCycle.Step.Stop("planted",12),cycle.inspect(farm(true)))
        assertEquals(VisibleWheatCycle.Step.Stop("planted",12),cycle.inspect(f))
    }
    @Test fun verifiedPickerCanReadSoilShouldersUnderACloudWithoutGuessing(){
        val base=farm();val field=VisibleWheatVision.fields(base).single()
        val clouded=picker()
        val p=field.points[0]
        for(y in p.y-field.tileH/2..p.y+field.tileH/2)
            for(x in p.x+maxOf(3,field.tileW/10)..p.x+field.tileW/2)
                clouded.rgb[y*clouded.w+x]=0xE9E1CB
        assertFalse(PlantVision.isSoil(clouded,p,field.tileW,field.tileH))
        assertTrue(VisibleWheatVision.pickerSoil(clouded,p,field.tileW,field.tileH))
        assertNotNull(VisibleWheatVision.inspect(clouded,null,field).selection)
        assertNotNull(VisibleWheatVision.inspect(clouded,null,field,openedBed=true).selection)
        val grown=farm(true)
        assertFalse(VisibleWheatVision.pickerSoil(grown,p,field.tileW,field.tileH))
        val solid=HarvestFrame(clouded.w,clouded.h,IntArray(clouded.w*clouded.h){0xE9E1CB})
        assertFalse(VisibleWheatVision.pickerSoil(solid,p,field.tileW,field.tileH))
    }

    private fun ripeFarm(corn:Boolean=false):HarvestFrame {
        val w=640;val h=360
        return HarvestFrame(w,h,IntArray(w*h){i->
            val x=i%w;val y=i/w;val inside=(0..10).any{dy->x+2*(y+dy) in 520..840 && x-2*(y+dy) in -120..120}
            if(!inside)0x6CAA39 else if(corn && (x/3)%3==0)0x719F2C else if(x%2==0)0xFFDE28 else 0xF7B928
        })
    }
    @Test fun denseRipeCanopyRequiresFullFieldAndNeverMistakesGreenCorn(){
        val f=ripeFarm();val field=VisibleRipeWheatVision.fields(f).single()
        assertEquals(12,VisibleRipeWheatVision.ripe(f,field,null))
        assertNull(VisibleRipeWheatVision.inspect(f).selection)
        assertTrue(VisibleRipeWheatVision.fields(ripeFarm(corn=true)).isEmpty())
        val cycle=VisibleWheatCycle(harvesting=true)
        assertEquals(VisibleWheatCycle.Step.Wait,cycle.inspect(f))
        assertTrue(cycle.inspect(f) is VisibleWheatCycle.Step.Tap)
        repeat(9){assertEquals(VisibleWheatCycle.Step.Wait,cycle.inspect(f))}
        assertEquals(VisibleWheatCycle.Step.Stop("tool"),cycle.inspect(f))
        val moved=HarvestFrame(f.w,f.h,IntArray(f.w*f.h){i->val x=i%f.w+210; if(x<f.w)f.rgb[i/f.w*f.w+x] else 0x6CAA39})
        assertTrue(VisibleRipeWheatVision.fields(moved).isEmpty())
    }
    private fun sicklePicker():HarvestFrame {
        val f=ripeFarm();val field=VisibleRipeWheatVision.fields(f).single();val p=field.points.minBy{it.x}
        return withTestSickle(f,p)
    }
    @Test fun sickleRouteIsOnePassAndRequiresConfirmedBareSoilAfterward(){
        val f=sicklePicker();val read=VisibleRipeWheatVision.inspect(f);assertNotNull("selected ripe field and sickle",read.selection)
        val cycle=VisibleWheatCycle(harvesting=true);assertEquals(VisibleWheatCycle.Step.Wait,cycle.inspect(f));val drag=cycle.inspect(f) as VisibleWheatCycle.Step.Drag
        assertEquals(13,drag.points.size);assertEquals(12,drag.points.drop(1).distinct().size)
        assertEquals(VisibleWheatCycle.Step.Wait,cycle.inspect(farm()))
        assertEquals(VisibleWheatCycle.Step.Stop("harvested",12),cycle.inspect(farm()))
        assertEquals(VisibleWheatCycle.Step.Stop("harvested",12),cycle.inspect(f))
    }
    @Test fun sickleUsesActualSelectedTileEdgeWhenUiGapChanges(){
        val f=ripeFarm();val field=VisibleRipeWheatVision.fields(f).single()
        val p=field.points.minBy{it.x}
        val toolOnly=withTestSickle(f,p,offsetX=-12,drawOutline=false)
        assertNull(WheatSickleFingerprint.find(toolOnly,field))
        val selected=withTestSickle(f,p,offsetX=-12,drawOutline=false)
        for(i in 0..12){
            val frac=i/12.0
            val x=(p.x-field.tileW*.5+frac*field.tileW*.5).toInt()
            val y=(p.y+frac*field.tileH*.5).toInt()
            for(dx in -1..1)for(dy in -1..1)selected.rgb[(y+dy)*selected.w+x+dx]=0xFFFDF5
        }
        assertNotNull(WheatSickleFingerprint.find(selected,field))
        val noTool=f.copy(rgb=f.rgb.copyOf())
        for(i in 0..12){
            val frac=i/12.0
            val x=(p.x-field.tileW*.5+frac*field.tileW*.5).toInt()
            val y=(p.y+frac*field.tileH*.5).toInt()
            noTool.rgb[y*noTool.w+x]=0xFFFDF5
        }
        assertNull(WheatSickleFingerprint.find(noTool,field))
    }

    @Test fun postSowVotesConfirmAlternatingCloudCoverButClearSoilAndMovementReset(){
        val field=VisibleWheatVision.fields(farm(),null).single()
        val evidence=PostPlantEvidence()
        val first=(0..8).toSet()
        val second=(3..11).toSet()
        assertEquals(0,evidence.observe(field,first,emptySet()))
        assertEquals(9,evidence.observe(field,first,emptySet()))
        assertEquals(9,evidence.observe(field,second,emptySet()))
        assertEquals(12,evidence.observe(field,second,emptySet()))
        assertEquals(11,evidence.observe(field,second-11,setOf(11)))
        assertEquals(0,evidence.observe(field.translated(60,0),second,emptySet()))
        val unknown=PostPlantEvidence()
        repeat(30){unknown.observe(field,first,emptySet())}
        assertEquals(9,unknown.observe(field,first,emptySet()))
    }

    @Test fun unknownPickerAndAlreadyPlantedFieldNeverDispatchGesture(){
        val cycle=VisibleWheatCycle()
        val frame=farm(true);repeat(5){assertEquals(VisibleWheatCycle.Step.Wait,cycle.inspect(frame))}
        assertEquals(VisibleWheatCycle.Step.Stop("field"),cycle.inspect(frame))
        val empty=VisibleWheatCycle();assertEquals(VisibleWheatCycle.Step.Wait,empty.inspect(farm()))
        assertTrue(empty.inspect(farm()) is VisibleWheatCycle.Step.Tap)
        repeat(9){assertEquals(VisibleWheatCycle.Step.Wait,empty.inspect(farm()))}
        assertEquals(VisibleWheatCycle.Step.Stop("seed"),empty.inspect(farm()))
    }

    /** Use the same rendered tools for both paths. Inject only landmark and
     * classifier outputs. Geometry, tool, route and result checks run for real. */
    private fun visit(ripe: Boolean = false, screen: () -> List<ScanMatch> = { emptyList() },
                      setup: (PlotPlan) -> PlotPlan = { it }): PlantingVisit {
        val bed = VisibleWheatVision.fields(farm()).single().bounds()
        val target = LayoutPoint("field-01", "plot.field", "Plot", 0.0, 0.0, bed.w / 140.0, bed.h / 140.0)
        val bakery = LayoutPoint("bakery", "machine.bakery", "Bakery", -1.6, -.65, .8, .8)
        val silo = LayoutPoint("silo", "building.silo", "Silo", 1.45, .55, .6, 1.0)
        val anchors = listOf(bakery, silo).map { p ->
            val w = (140 * p.w).toInt()
            val h = (140 * p.h).toInt()
            val box = ScanBox(bed.x + bed.w / 2 + (140 * p.x).toInt() - w / 2,
                bed.y + bed.h / 2 + (140 * p.y).toInt() - h / 2, w, h)
            ScanMatch(box, Identity(p.id, p.name, p.name, "machine", Place.MACHINE), .99)
        }
        val plan = PlotPlan.from(target).copy(enabled = true, rotation = Rotation(listOf(Crop.WHEAT, Crop.CORN)))
        return PlantingVisit(FarmLayoutTemplate("1.7.1", listOf(target, bakery, silo)), target, setup(plan),
            scan = { _, _, _, _ -> anchors + screen() },
            classify = { _, boxes ->
                if (ripe) listOf(boxes.first() to Candidate(Identity("crop.wheat", "ข้าวสาลี", "Wheat", "crop",
                    Place.PLOT, listOf("ripe"), "ripe"), .97)) else emptyList()
            })
    }

    @Test fun conflictBreaksConsecutiveBedEvidenceAndCannotOpenEitherTool() {
        val field = VisibleWheatVision.fields(farm()).single()
        val corn = Identity("crop.corn", "ข้าวโพด", "Corn", "crop", Place.PLOT, listOf("ripe"), "ripe")
        for (ripe in listOf(false, true)) {
            var extra = emptyList<ScanMatch>()
            val work = visit(ripe, screen = { extra })
            val frame = if (ripe) ripeFarm() else farm()
            fun check() = work.inspect(frame, null, 100_000, 9000, 0)
            assertTrue(check() is PlantingVisit.Step.Navigate)
            assertTrue(work.confirming)
            extra = listOf(ScanMatch(field.bounds(), corn, .99))
            assertTrue(check() is PlantingVisit.Step.Navigate)
            assertFalse(work.confirming)
            extra = emptyList()
            assertTrue(check() is PlantingVisit.Step.Navigate)
            assertEquals(!ripe, (check() as PlantingVisit.Step.Open).sow)
        }
    }

    @Test fun temporaryFadeDiscardsToolAndResultVotesWithoutSendingAnotherGesture() {
        val work = visit()
        val dim = HarvestFrame(640,360,IntArray(640*360) { 0x323232 })
        fun check(f: HarvestFrame, completed: Long = 0) = work.inspect(f, null, 100_000, 9000, completed)
        check(farm())
        assertTrue(check(farm()) is PlantingVisit.Step.Open)
        assertEquals(PlantingVisit.Step.Again, check(countedPicker()))
        assertTrue(work.confirming)
        assertEquals(PlantingVisit.Step.Dim, check(dim))
        assertFalse(work.confirming)
        assertEquals(PlantingVisit.Step.Again, check(countedPicker()))
        assertTrue(check(countedPicker()) is PlantingVisit.Step.Drag)
        assertEquals(PlantingVisit.Step.Again, check(farm(true), 99_000))
        assertTrue(work.confirming)
        assertEquals(PlantingVisit.Step.Dim, check(dim, 99_000))
        assertFalse(work.confirming)
        assertEquals(PlantingVisit.Step.Again, check(farm(true), 99_000))
        val done = check(farm(true), 99_000) as PlantingVisit.Step.End
        assertEquals(PlotPhase.GROWING, done.plan.phase)
        assertEquals(99_000L, done.plan.plantedAt)
    }

    @Test fun persistentDarknessAndPaperDialogsHaltWithoutActing() {
        for (dark in listOf(false, true)) {
            val work = visit()
            val cover = HarvestFrame(640,360,IntArray(640*360) { if (dark) 0x222222 else 0xffecd3 })
            fun check() = work.inspect(cover, null, 100_000, 9000, 0)
            if (dark) repeat(2) { assertEquals(PlantingVisit.Step.Dim, check()) }
            val result = check() as PlantingVisit.Step.End
            assertTrue(result.halt)
            assertEquals(0L, result.plan.completed)
        }
    }

    @Test fun alreadyGrowingOnReturn() {
        for (kind in listOf("saved", "unknown", "afterDrag", "overdue")) {
            val work = visit { plan ->
                val state = when (kind) {
                    "saved" -> plan.growing(12000, 10000)
                    "afterDrag" -> plan.copy(phase = PlotPhase.SOWING)
                    "overdue" -> plan.growing(2100, 2000)
                    else -> plan
                }
                if (kind == "unknown" || kind == "noHistory") PlotCodec.decode(PlotCodec.encode(state)) else state
            }
            fun check() = work.inspect(farm(true), null, 124000, 9000, 0)
            assertTrue(check() is PlantingVisit.Step.Navigate)
            val result = check()
            if(kind=="overdue"){
                assertTrue(result is PlantingVisit.Step.Open)
                assertFalse((result as PlantingVisit.Step.Open).sow)
                continue
            }
            assertTrue("$kind $result", result is PlantingVisit.Step.End)
            val p = (result as PlantingVisit.Step.End).plan
            assertEquals(PlotPhase.GROWING, p.phase)
            assertEquals(0, p.index)
            assertEquals(0L, p.completed)
            when (kind) {
                "saved" -> { assertEquals(Crop.WHEAT.inField, p.current); assertEquals(130000L, p.wake) }
                "overdue" -> { assertEquals(Crop.WHEAT.inField, p.current); assertEquals(134000L, p.wake) }
                else -> { assertNull(p.current); assertEquals(154000L, p.wake) }
            }
        }
    }

    @Test fun alreadyMatureOnReturnOverridesTheTimerAndThePlannedSeed() {
        for (kind in listOf("early", "noHistory", "other", "interrupted")) {
            val work = visit(ripe = true) { plan ->
                val state = when (kind) {
                    "early" -> plan.growing(118_000, 117_000)
                    "other" -> plan.copy(index = 1)
                    "interrupted" -> plan.mature(110_000, .99).copy(phase = PlotPhase.HARVESTING)
                    else -> plan
                }
                if (kind == "unknown" || kind == "noHistory") PlotCodec.decode(PlotCodec.encode(state)) else state
            }
            fun check(f: HarvestFrame) = work.inspect(f, null, 120_000, 9000, 119_000)
            assertTrue(check(ripeFarm()) is PlantingVisit.Step.Navigate)
            val opened = check(ripeFarm()) as PlantingVisit.Step.Open
            assertFalse(opened.sow)
            assertEquals(Crop.WHEAT.inField, opened.plan.current)
            assertEquals(PlantingVisit.Step.Again, check(sicklePicker()))
            val drag = check(sicklePicker()) as PlantingVisit.Step.Drag
            assertFalse(drag.sow)
            assertEquals(0L, drag.checkpoint.completed)
            val done = (check(farm()) as PlantingVisit.Step.Open).plan
            assertEquals(Crop.CORN, done.crop)
            assertEquals(1, done.index)
            assertEquals(1L, done.completed)
        }
    }

    @Test fun manuallyHarvestedDuringSameSession() {
        val work = visit { plan ->
            plan.growing(12000, 10000)
        }
        fun check() = work.inspect(farm(), null, 248000, 9000, 0)
        assertTrue(check() is PlantingVisit.Step.Navigate)
        val result = (check() as PlantingVisit.Step.End).plan
        assertEquals(1, result.index)
        assertEquals(Crop.CORN, result.crop)
        assertEquals(1L, result.completed)
        assertNull(result.current)
    }

    private fun countedPicker(count: String = "22"): HarvestFrame {
        val f = picker()
        val p = VisibleWheatVision.fields(farm()).single().points[8]
        val x = p.x - 36 - 45
        val y = p.y - 72 - 18
        for (j in 0..18) for (i in 0..29) f.rgb[(y + j) * f.w + x + i] = 0xfffce2
        for ((n, value) in count.withIndex()) {
            val pattern = if (value == '2') "111001111100111" else "111101101101111"
            for (j in 0..14) for (i in 0..8) if (pattern[j / 3 * 3 + i / 3] == '1')
                f.rgb[(y + 2 + j) * f.w + x + 4 + n * 12 + i] = 0x191919
        }
        return f
    }

    @Test fun verifiedSeedNeverRequiresReadableStockButStillRequiresTool(){
        for (f in listOf(countedPicker("02"),picker())) {
            val work=visit()
            fun check(frame:HarvestFrame)=work.inspect(frame,null,100_000,9000,0)
            check(farm())
            assertTrue(check(farm()) is PlantingVisit.Step.Open)
            assertEquals(PlantingVisit.Step.Again,check(f))
            val drag=check(f)
            assertTrue(drag.toString(),drag is PlantingVisit.Step.Drag)
            assertEquals(13,(drag as PlantingVisit.Step.Drag).route.size)
        }
        val work=visit()
        fun check(frame:HarvestFrame)=work.inspect(frame,null,100_000,9000,0)
        check(farm());assertTrue(check(farm()) is PlantingVisit.Step.Open)
        repeat(7){assertEquals(PlantingVisit.Step.Again,check(farm()))}
        assertEquals(PlotPhase.UNCLEAR,(check(farm()) as PlantingVisit.Step.End).plan.phase)
    }

    @Test fun ambiguousFirstPageCannotFallBackToARecognizableWheatFingerprint() {
        val field = VisibleWheatVision.fields(farm()).single()
        val frame = countedPicker()
        val page = SeedMenuPager.Page(OverlayPoint(100,260), 1, ScanBox(0,0,480,310), 36)
        val wheat = Candidate(Identity("review.seed_wheat", "ข้าวสาลี", "Wheat", "picker", Place.MENU), .98)
        val corn = Candidate(Identity("review.seed_corn", "ข้าวโพด", "Corn", "picker", Place.MENU), .98)
        val selected = field.points[8]
        val sameBadge = PlantingVision.pageIconProbes(frame, selected, page, null).entries
            .groupBy { it.value }.values.first { it.size >= 2 }
        assertNotNull(PlantingVision.seed(frame,field,8,null,Crop.WHEAT,page) { _, _ -> emptyList() })
        assertNull(PlantingVision.seed(frame,field,8,null,Crop.WHEAT,page) { _, _ ->
            listOf(sameBadge[0].key to wheat, sameBadge[1].key to corn)
        })
    }

    @Test fun seedRecenterNeedsTheSameHighlightedCellAndIndependentBackground() {
        fun textured(f: HarvestFrame): HarvestFrame {
            for(i in f.rgb.indices) if(f.rgb[i]==0x6CAA39) {
                val n=(i/f.w/4)*160+i%f.w/4
                f.rgb[i]=((n*1103515245+12345) xor (n*7919)) ushr 8
            }
            return f
        }
        val field=VisibleWheatVision.fields(farm()).single()
        val origin=WheatBedLock(field,textured(farm()))
        val src=textured(picker())
        val dx=48;val dy=12
        val shifted=HarvestFrame(src.w,src.h,IntArray(src.rgb.size){i->
            val x=i%src.w-dx;val y=i/src.w-dy
            if(x>=0 && y>=0)src.rgb[y*src.w+x] else 0x6CAA39
        })
        SeedPageFixture.draw(shifted,100,260,64,page=1)
        val result=requireNotNull(SeedMenuPager.reacquire(origin,shifted,8,null))
        assertTrue(field.translated(dx,dy).stable(result.first))
        assertEquals(1,result.second.page)
        assertNull(SeedMenuPager.reacquire(origin,shifted,9,null))
        assertNull(SeedMenuPager.reacquire(origin,shifted,8,result.first.bounds()))
        assertNull(SeedMenuPager.reacquire(WheatBedLock(field,farm()),shifted,8,null))
    }

    @Test fun visiblePagerWithoutSelectionBlocksAllNavigationAndTimesOut() {
        val work=visit(screen={ error("do not scan through a picker") })
        val view=farm()
        SeedPageFixture.draw(view,100,260,64,page=1)
        fun check()=work.inspect(view,null,100_000,9000,0)
        repeat(2){assertEquals(PlantingVisit.Step.Again,check())}
        assertTrue((check() as PlantingVisit.Step.End).halt)
    }

    @Test fun alternatingPageNumbersCannotHoldTheScreenForever() {
        val work = visit()
        fun check(f: HarvestFrame) = work.inspect(f, null, 100_000, 9000, 0)
        check(farm())
        assertTrue(check(farm()) is PlantingVisit.Step.Open)
        val pages = listOf(2,3).map { number ->
            val f = picker()
            SeedPageFixture.draw(f, 100, 260, 64, page = number)
            f
        }
        repeat(7) { assertEquals(PlantingVisit.Step.Again, check(pages[it%2])) }
        val result = check(pages[1]) as PlantingVisit.Step.End
        assertEquals(PlotPhase.UNCLEAR, result.plan.phase)
        assertEquals(0L, result.plan.completed)
    }

    @Test fun plantingRewindsSecondPageAndWaitsForFreshSeedEvidence(){
        val work=visit()
        fun check(f:HarvestFrame)=work.inspect(f,null,100_000,9000,0)
        assertTrue(check(farm()) is PlantingVisit.Step.Navigate)
        assertTrue(check(farm()) is PlantingVisit.Step.Open)
        val otherPage=farm()
        val original=picker()
        val field=VisibleWheatVision.fields(otherPage).single()
        val selected=field.points[8]
        for(y in selected.y-field.tileH..selected.y+field.tileH)
            for(x in selected.x-field.tileW/2-4..selected.x+field.tileW/2+4)
                otherPage.rgb[y*otherPage.w+x]=original.rgb[y*otherPage.w+x]
        SeedPageFixture.draw(otherPage,100,260,(field.tileW*.8).toInt(),page=2)
        assertEquals(2,SeedMenuPager.onBed(otherPage,field,8,null)?.page)
        assertEquals(PlantingVisit.Step.Again,check(otherPage))
        val back=check(otherPage)
        assertTrue(back.toString(),back is PlantingVisit.Step.ChangeSeedPage)
        assertEquals(2,(back as PlantingVisit.Step.ChangeSeedPage).from)
        // A successful tap callback is not evidence that the menu changed.
        assertEquals(PlantingVisit.Step.Again,check(otherPage))
        assertEquals(PlantingVisit.Step.Again,check(countedPicker()))
        val drag=check(countedPicker())
        assertTrue(drag.toString(),drag is PlantingVisit.Step.Drag)
        assertEquals(13,(drag as PlantingVisit.Step.Drag).route.size)
    }

    @Test fun newQueueOpensOnePickerAndReleasesScreenAfterVerifiedSowing() {
        val work = visit()
        fun check(f: HarvestFrame, completion: Long = 0) = work.inspect(f, null, 100_000, 9000, completion)
        assertTrue(check(farm()) is PlantingVisit.Step.Navigate)
        val opened = check(farm())
        assertTrue(opened.toString(), opened is PlantingVisit.Step.Open)
        assertEquals(PlantingVisit.Step.Again, check(countedPicker()))
        val drag = check(countedPicker())
        assertTrue(drag.toString(), drag is PlantingVisit.Step.Drag)
        assertEquals(13, (drag as PlantingVisit.Step.Drag).route.size)
        assertEquals(PlotPhase.SOWING, drag.checkpoint.phase)
        assertEquals(PlantingVisit.Step.Again, check(farm(true), 99_000))
        val done = check(farm(true), 99_000) as PlantingVisit.Step.End
        assertEquals(219_000L, done.plan.due)
        assertEquals(Crop.WHEAT.inField, done.plan.current)
        assertEquals(0, done.plan.index)
    }

    @Test fun completedHarvestImmediatelyOpensNextSeedWithoutTwoSoilFrames() {
        val work=visit(ripe=true)
        fun check(f:HarvestFrame,completed:Long=0)=work.inspect(f,null,120_000,9000,completed)
        check(ripeFarm());assertTrue(check(ripeFarm()) is PlantingVisit.Step.Open)
        check(sicklePicker())
        val dragged=check(sicklePicker()) as PlantingVisit.Step.Drag
        assertFalse(dragged.sow)
        assertEquals(12,dragged.route.drop(1).distinct().size)
        val next=check(farm(),119_000) as PlantingVisit.Step.Open
        assertTrue(next.sow)
        assertEquals(Crop.CORN,next.plan.crop)
        assertEquals(1,next.plan.index)
        assertEquals(1L,next.plan.completed)
        // No native seed fan means no sow drag even though the route closed.
        assertEquals(PlantingVisit.Step.Again,check(farm()))
    }

    @Test fun postHarvestRetryChecksRealFurrowsOnTheObscuredTileAndNeverUsesItForTheTap() {
        val field=VisibleWheatVision.fields(farm()).single()
        val f=farm()
        fun cloud(index: Int, bottom: Int) {
            val p=field.points[index]
            for(y in p.y-field.tileH/4..p.y+bottom)for(x in p.x-field.tileW/5..p.x+field.tileW/5)
                f.rgb[y*f.w+x]=0xdfe5e0
        }
        cloud(0,0)
        assertEquals(11,VisibleWheatVision.empty(f,field,null))
        assertTrue(PlantingVision.canReopen(f,field,8,null))
        assertFalse(PlantingVision.canReopen(f,field,0,null))
        assertFalse(PlantingVision.canReopen(f,field,8,field.bounds()))
        assertEquals(PlantingVision.State.UNCLEAR,PlantingVision.inspect(f,field,null).state)
        cloud(0,field.tileH/3)
        assertFalse(PlantingVision.canReopen(f,field,8,null))
        cloud(1,0)
        assertFalse(PlantingVision.canReopen(f,field,8,null))
        assertFalse(PlantingVision.canReopen(farm(true),field,8,null))
    }

    @Test fun missedOpenCanRetryOnlyOnceAfterTwoClearViewsAndCannotSowWithoutASeed() {
        val work=visit(ripe=true)
        fun check(f:HarvestFrame,completed:Long=0)=work.inspect(f,null,120_000,9000,completed)
        check(ripeFarm());check(ripeFarm())
        check(sicklePicker());assertTrue(check(sicklePicker()) is PlantingVisit.Step.Drag)
        val first=check(farm(),119_000) as PlantingVisit.Step.Open
        // Simulate reward sprites hiding the soil, even past the old timeout.
        val reward=farm()
        val field=VisibleWheatVision.fields(reward).single()
        for(p in field.points)for(y in p.y-9..p.y+9)for(x in p.x-14..p.x+14)
            reward.rgb[y*reward.w+x]=0x3198e9
        repeat(8){assertEquals(PlantingVisit.Step.Again,check(reward))}
        assertEquals(PlantingVisit.Step.Again,check(farm()))
        val retry=check(farm()) as PlantingVisit.Step.Open
        assertTrue(retry.sow)
        assertEquals(first.point,retry.point)
        assertEquals(first.plan,retry.plan)
        repeat(7){assertEquals(PlantingVisit.Step.Again,check(farm()))}
        val end=check(farm()) as PlantingVisit.Step.End
        assertEquals(1L,end.plan.completed)
    }

    @Test fun rewardOcclusionDoesNotBlockNextSeedWhenCameraIsRegistered(){
        fun textured(f:HarvestFrame):HarvestFrame{
            for(i in f.rgb.indices)if(f.rgb[i]==0x6CAA39 && ((i%f.w)/4+(i/f.w)/5)%2==0)
                f.rgb[i]=0x427f23
            return f
        }
        val work=visit(ripe=true)
        fun check(f:HarvestFrame,completed:Long=0)=work.inspect(textured(f),null,120_000,9000,completed)
        check(ripeFarm());assertTrue(check(ripeFarm()) is PlantingVisit.Step.Open)
        check(sicklePicker());assertTrue(check(sicklePicker()) is PlantingVisit.Step.Drag)
        val reward=farm()
        val field=VisibleWheatVision.fields(reward).single()
        for(p in field.points)for(y in p.y-9..p.y+9)for(x in p.x-14..p.x+14)
            reward.rgb[y*reward.w+x]=0x3198e9
        assertTrue(VisibleWheatVision.empty(reward,field,null)<field.tileCount)
        val next=check(reward,119_000) as PlantingVisit.Step.Open
        assertTrue(next.sow)
        assertEquals(1L,next.plan.completed)
    }

    @Test fun absentCompletionDoesNotAdvanceOrPlant() {
        val work=visit(ripe=true)
        fun check(f:HarvestFrame)=work.inspect(f,null,120_000,9000,0)
        check(ripeFarm());assertTrue(check(ripeFarm()) is PlantingVisit.Step.Open)
        check(sicklePicker());assertTrue(check(sicklePicker()) is PlantingVisit.Step.Drag)
        repeat(2){assertEquals(PlantingVisit.Step.Again,check(farm()))}
        val blocked=check(farm()) as PlantingVisit.Step.End
        assertEquals(PlotPhase.HARVESTING,blocked.plan.phase)
        assertEquals(0,blocked.plan.index)
        assertEquals(0L,blocked.plan.completed)
    }

    @Test fun completedFinalNonRepeatingHarvestDoesNotSowAgain() {
        val work=visit(ripe=true){it.copy(rotation=Rotation(listOf(Crop.WHEAT),false))}
        fun check(f:HarvestFrame,completed:Long=0)=work.inspect(f,null,120_000,9000,completed)
        check(ripeFarm());check(ripeFarm());check(sicklePicker());assertTrue(check(sicklePicker()) is PlantingVisit.Step.Drag)
        val end=check(ripeFarm(),119_000) as PlantingVisit.Step.End
        assertEquals(PlotPhase.FINISHED,end.plan.phase)
        assertEquals(1L,end.plan.completed)
    }

    @Test fun uncertainMatureCropUsesNativeSickleProbeWithoutInventingSpecies(){
        // The image classifier returns no crop identity, while the
        // established bed is occupied and shows actual ripe-looking pixels.
        val work=visit(ripe=false)
        fun check(f:HarvestFrame,completed:Long=0L)=work.inspect(f,null,120_000,9000,completed)
        assertTrue(check(ripeFarm()) is PlantingVisit.Step.Navigate)
        val open=check(ripeFarm()) as PlantingVisit.Step.Open
        assertFalse(open.sow)
        assertNull(open.plan.current) // no guessed species or rotation advance
        assertEquals(PlantingVisit.Step.Again,check(sicklePicker()))
        val drag=check(sicklePicker()) as PlantingVisit.Step.Drag
        assertFalse(drag.sow)
        assertEquals(13,drag.route.size)
        val done=check(farm(),119_000) as PlantingVisit.Step.Open
        assertTrue(done.sow)
        assertEquals(PlotPhase.EMPTY,done.plan.phase)
        assertEquals(0,done.plan.index)
    }

    @Test fun maturityProbeWithNewGrowthTimerOnlyWaits(){
        val work=visit{plan->plan.growing(1000,1000)}
        fun check(f:HarvestFrame)=work.inspect(f,null,150_000,9000,0)
        assertTrue(check(farm(true)) is PlantingVisit.Step.Navigate)
        assertFalse((check(farm(true)) as PlantingVisit.Step.Open).sow)
        val withTimer=farm(true)
        for(y in 255..313)for(x in 180..480)withTimer.rgb[y*withTimer.w+x]=0xffffff
        for(y in 271..287)for(x in 195..385)withTimer.rgb[y*withTimer.w+x]=0x146acd
        assertNotNull(SowResultEvidence.growthPanel(withTimer))
        assertEquals(PlantingVisit.Step.Again,check(withTimer))
        val done=check(withTimer) as PlantingVisit.Step.End
        assertEquals(PlotPhase.GROWING,done.plan.phase)
        assertTrue(done.plan.active)
        assertEquals(0L,done.plan.completed)
    }

    @Test fun overdueGrowingBedProbeWithoutSickleNeverDrags(){
        val work=visit{plan->plan.growing(1000,1000)}
        fun check(f:HarvestFrame)=work.inspect(f,null,150_000,9000,0)
        assertTrue(check(farm(true)) is PlantingVisit.Step.Navigate)
        val open=check(farm(true)) as PlantingVisit.Step.Open
        assertFalse(open.sow)
        repeat(7){assertEquals(PlantingVisit.Step.Again,check(farm(true)))}
        val end=check(farm(true)) as PlantingVisit.Step.End
        assertTrue(end.plan.active)
        assertEquals(0,end.plan.index)
        assertEquals(0L,end.plan.completed)
    }

    @Test fun growthPanelDoesNotCompleteSowFromOnlySomeVisibleCells(){
        // Realistic fixed grass texture makes independent camera registration
        // possible without exposing any saved user pixels.
        fun textured(f:HarvestFrame):HarvestFrame{
            for(i in f.rgb.indices) if(f.rgb[i]==0x6CAA39){
                val x=i%f.w;val y=i/f.w
                if((x/4+y/5)%2==0)f.rgb[i]=0x427f23
            }
            return f
        }
        val work=visit()
        fun check(f:HarvestFrame,elapsed:Long=9000,completed:Long=0)=
            work.inspect(f,null,100_000,elapsed,completed)
        check(textured(farm()))
        assertTrue(check(textured(farm())) is PlantingVisit.Step.Open)
        check(textured(countedPicker()))
        assertTrue(check(textured(countedPicker())) is PlantingVisit.Step.Drag)
        val grown=textured(farm(true))
        // Cover the bottom portion of the field with a native-style time
        // panel, including its right-side premium control area.
        for(y in 225..270)for(x in 180..480)grown.rgb[y*grown.w+x]=0xffffff
        for(y in 237..252)for(x in 195..385)grown.rgb[y*grown.w+x]=0x146acd
        assertNotNull(SowResultEvidence.growthPanel(grown))
        val a=check(grown,9300,99_000)
        assertFalse(a is PlantingVisit.Step.End)
        val b=check(grown,9700,99_000)
        assertFalse(b is PlantingVisit.Step.Drag)
        assertFalse(b is PlantingVisit.Step.End && b.plan.phase==PlotPhase.GROWING)
        assertTrue("Expected adaptive recovery, got $b",b is PlantingVisit.Step.Recover)
    }

    @Test fun lateSowingEvidenceGetsOneMoreCaptureWithoutRepeatingTheDrag() {
        val work = visit()
        fun check(f: HarvestFrame) = work.inspect(f, null, 100_000, 9000, 99_000)
        check(farm())
        assertTrue(check(farm()) is PlantingVisit.Step.Open)
        check(countedPicker())
        assertTrue(check(countedPicker()) is PlantingVisit.Step.Drag)
        repeat(9) { assertEquals(PlantingVisit.Step.Again, check(farm())) }
        assertEquals(PlantingVisit.Step.Again, check(farm(true)))
        val done = check(farm(true)) as PlantingVisit.Step.End
        assertEquals(PlotPhase.GROWING, done.plan.phase)
        assertEquals(Crop.WHEAT.inField, done.plan.current)
    }

    @Test fun lastClearReadingStillNeedsAnIndependentConfirmation() {
        val field = VisibleWheatVision.fields(farm()).single()
        val corn = Identity("crop.corn", "ข้าวโพด", "Corn", "crop", Place.PLOT, listOf("ripe"), "ripe")
        var extra = listOf(ScanMatch(field.bounds(), corn, .99))
        val work = visit(screen = { extra })
        fun check(f: HarvestFrame) = work.inspect(f, null, 100_000, 9000, 0)
        repeat(5) { assertTrue(check(farm()) is PlantingVisit.Step.Navigate) }
        extra = emptyList()
        assertTrue(check(farm()) is PlantingVisit.Step.Navigate)
        assertTrue(check(farm()) is PlantingVisit.Step.Open)
        repeat(7) { assertEquals(PlantingVisit.Step.Again, check(farm())) }
        assertEquals(PlantingVisit.Step.Again, check(countedPicker()))
        assertTrue(check(countedPicker()) is PlantingVisit.Step.Drag)
    }

    @Test fun productionSelectsOneBedHarvestsSowsAndWaitsFromLastSeed(){
        val ripe=ripeFarm();val empty=farm();val cycle=WheatProductionCycle()
        val choice=cycle.choices(ripe,null).single();assertFalse(choice.sowing);cycle.select(choice,ripe)
        var now=1000L
        fun run(frame:HarvestFrame)=cycle.inspect(frame,null,now.also{now+=100})
        assertEquals(WheatProductionCycle.Step.InspectAgain,run(ripe))
        val tap=run(ripe) as WheatProductionCycle.Step.Action;assertEquals(1,tap.points.size);assertFalse(tap.sowing)
        assertEquals(WheatProductionCycle.Step.InspectAgain,run(sicklePicker()))
        val reap=run(sicklePicker()) as WheatProductionCycle.Step.Action;assertEquals(13,reap.points.size);assertFalse(reap.sowing)
        cycle.gestureCompleted(13,false,now)
        assertEquals(WheatProductionCycle.Step.InspectAgain,run(empty))
        assertEquals(WheatProductionCycle.Step.InspectAgain,run(empty))
        assertEquals(WheatProductionCycle.Step.InspectAgain,run(empty))
        val sowTap=run(empty) as WheatProductionCycle.Step.Action;assertEquals(1,sowTap.points.size);assertTrue(sowTap.sowing)
        assertEquals(WheatProductionCycle.Step.InspectAgain,run(picker()))
        val plant=run(picker()) as WheatProductionCycle.Step.Action;assertEquals(13,plant.points.size);assertTrue(plant.sowing)
        val last=5000L;cycle.gestureCompleted(13,true,last);now=last+500
        assertEquals(WheatProductionCycle.Step.InspectAgain,run(farm(true)))
        assertTrue(run(farm(true)) is WheatProductionCycle.Step.Growing)
        assertEquals(WheatProductionCycle.Step.Growing(1),cycle.inspect(ripe,null,last+119999))
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(ripe,null,last+120000))
        val again=cycle.inspect(ripe,null,last+120100) as WheatProductionCycle.Step.Action
        assertFalse(again.sowing);assertEquals(1,again.points.size)
    }

    @Test fun unsuccessfulSowingStillWaitsAndReturnsToSameBed(){
        val empty=farm();val cycle=WheatProductionCycle()
        cycle.select(cycle.choices(empty,null).single(),empty)
        var now=1000L
        fun run(frame:HarvestFrame)=cycle.inspect(frame,null,now.also{now+=100})
        assertEquals(WheatProductionCycle.Step.InspectAgain,run(empty))
        assertTrue(run(empty) is WheatProductionCycle.Step.Action)
        var next:WheatProductionCycle.Step=WheatProductionCycle.Step.InspectAgain
        repeat(10){next=run(empty)}
        assertTrue(next is WheatProductionCycle.Step.Growing)
        val due=now-100+120000
        assertEquals(WheatProductionCycle.Step.Growing(1),cycle.inspect(empty,null,due-1))
        val choice=cycle.choices(empty,null).single()
        cycle.returnToBed(choice,empty,due)
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(empty,null,due))
    }

    @Test fun partialPlantingTriesOneTopUpThenKeepsHarvestClock(){
        val empty=farm();val cycle=WheatProductionCycle()
        cycle.select(cycle.choices(empty,null).single(),empty)
        var now=1000L
        fun run(frame:HarvestFrame)=cycle.inspect(frame,null,now.also{now+=100})
        run(empty);assertTrue(run(empty) is WheatProductionCycle.Step.Action)
        run(picker());assertEquals(13,(run(picker()) as WheatProductionCycle.Step.Action).points.size)
        val last=2000L;cycle.gestureCompleted(13,true,last)
        // The first sow failed: all bare furrows remain. Retry once.
        repeat(6){run(empty)}
        assertEquals(WheatProductionCycle.Step.InspectAgain,run(empty))
        val tap=run(empty) as WheatProductionCycle.Step.Action;assertEquals(1,tap.points.size)
        repeat(9){assertEquals(WheatProductionCycle.Step.InspectAgain,run(empty))}
        val wait=run(empty) as WheatProductionCycle.Step.Growing
        assertTrue(wait.remainingMs>0)
        assertEquals(WheatProductionCycle.Step.Growing(1),cycle.inspect(empty,null,last+119999))
    }

    @Test fun harvestAndPlantSwitchesChooseOnlyEligibleBeds(){
        assertTrue(WheatProductionCycle(autoHarvest=true,autoPlant=false).choices(farm(),null).isEmpty())
        assertTrue(WheatProductionCycle(autoHarvest=false,autoPlant=true).choices(ripeFarm(),null).isEmpty())
        assertTrue(WheatProductionCycle(false,false).choices(ripeFarm(),null).isEmpty())
    }
}

internal fun withTestSickle(frame:HarvestFrame,p:OverlayPoint):HarvestFrame=withTestSickle(frame,p,0,true)

internal fun withTestSickle(frame:HarvestFrame,p:OverlayPoint,offsetX:Int,drawOutline:Boolean):HarvestFrame {
    val f=frame.copy(rgb=frame.rgb.copyOf())
    val rad=18;val sx=p.x-(rad*2.7).toInt()+offsetX;val sy=p.y-(rad*1.7).toInt()
    fun dots(points:IntArray,color:Int){
        for(i in points.indices step 2){
            val x=sx+kotlin.math.round(points[i]*rad/32.0).toInt()
            val y=sy+kotlin.math.round(points[i+1]*rad/32.0).toInt()
            for(dx in -1..1)for(dy in -1..1)f.rgb[(y+dy)*f.w+x+dx]=color
        }
    }
    dots(intArrayOf(-13,-16,-17,-8,-16,0,-12,8,-4,16,-5,-20,4,-23,16,-23,27,-20),0xDFE4F1)
    dots(intArrayOf(-20,44,-14,41,-8,36),0xAC8C32)
    dots(intArrayOf(13,25,20,32,30,41,40,47,46,53,50,58,17,45),0xFFDA7A)
    if(drawOutline)dots(intArrayOf(56,42,58,48,61,56,63,60,67,66),0xFFFDF5)
    return f
}
