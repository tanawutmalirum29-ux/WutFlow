package com.wutflow.app

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class WheatMapNavigatorTest {
    private val t=FarmLayoutTemplate.starter
    private val f=HarvestFrame(1024,576,IntArray(1024*576){0x6CAA39})
    private fun hit(slot:String,fit:LayoutFit):ScanMatch {
        val p=t.points.single{it.slot==slot}
        val w=(p.w*fit.scale).roundToInt();val h=(p.h*fit.scale).roundToInt()
        val label=Identity(p.id,p.name,p.slot,if(p.id.startsWith("animal."))"animal" else "machine",
            if(p.id=="animal.chicken")Place.CHICKEN_PEN else Place.BAKERY)
        return ScanMatch(ScanBox((fit.x(p)-w/2.0).roundToInt(),(fit.y(p)-h/2.0).roundToInt(),w,h),label,.98)
    }
    private fun choice(p:LayoutPoint,fit:LayoutFit):WheatBedChoice{
        val x=fit.x(p);val y=fit.y(p);val tw=(p.w*fit.scale/3.5).roundToInt();val th=tw/2
        return WheatBedChoice(VisibleWheatField(List(12){i->
            OverlayPoint((x+(i%4-1.5)*tw/2-(i/4-1)*tw/2).roundToInt(),(y+(i%4-1.5)*th/2+(i/4-1)*th/2).roundToInt())
        },4,3,tw,th),false)
    }
    @Test fun noBearingRequiresOverviewEvenWithKnownScale() {
        // The real failed clip had an observable pen size but no pose.
        // Size is intentionally absent from this navigation decision.
        assertTrue(WheatSearch.needsOverview(false,false,false))
        assertFalse(WheatSearch.needsOverview(true,false,false))
        assertFalse(WheatSearch.needsOverview(false,true,false))
        assertFalse(WheatSearch.needsOverview(false,false,true))
    }

    @Test fun requiresTwoOrMoreIndependentVisualAnchors(){
        val fit=LayoutFit(360.0,230.0,108.0,3,.0,true)
        val anchors=listOf("coop-1","coop-2","bakery").map{hit(it,fit)}
        assertNull(WheatMapNavigator.readyFit(t,anchors.take(1),f))
        val observed=WheatMapNavigator.readyFit(t,anchors,f)
        assertNotNull(observed);assertTrue(observed!!.stable);assertEquals(108.0,observed.scale,2.0)
    }
    @Test fun mapCannotAuthorizeWrongOrMissingBed(){
        val fit=LayoutFit(500.0,220.0,100.0,3,.0,true)
        val p=t.points.single{it.slot=="field-01"}
        val wrong=t.points.single{it.slot=="field-02"}
        val exact=choice(p,fit)
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.decide(f,null,p,null,listOf(exact),emptyList()))
        assertEquals(WheatMapNavigator.Step.WaitForCrop,WheatMapNavigator.decide(f,null,p,fit,listOf(choice(wrong,fit)),emptyList()))
        assertEquals(WheatMapNavigator.Step.Found(exact),WheatMapNavigator.decide(f,null,p,fit,listOf(exact,choice(wrong,fit)),emptyList()))
    }
    @Test fun unreadableBedCanRecenterEarlierWithoutOpeningIt() {
        val p=t.points.single{it.number==1}
        val scale=120.0
        val fit=LayoutFit(f.w*.62-p.x*scale,f.h*.48-p.y*scale,scale,4,.0,true)
        assertEquals(WheatMapNavigator.Step.WaitForCrop,WheatMapNavigator.decide(f,null,p,fit,emptyList(),emptyList()))
        val n=WheatMapNavigator.recenterUnreadable(f,null,p,fit,emptyList(),emptyList(),emptyList(),emptyList())
        assertNotNull(n)
        val (a,b)=n!!.points
        assertTrue(b.x<a.x)
        val before=CameraGoal.of(f,p,fit)
        assertTrue(CameraGoal.of(f,p,fit.moved(b.x-a.x,b.y-a.y)).remaining < before.remaining)
        assertNull(WheatMapNavigator.recenterUnreadable(f,ScanBox(0,0,f.w,f.h),p,fit,emptyList(),emptyList(),emptyList(),emptyList()))
        assertNull(WheatMapNavigator.recenterUnreadable(f,null,p,fit.copy(anchors=1),emptyList(),emptyList(),emptyList(),emptyList()))
        val centered=fit.moved((-f.w*.12).toInt(),0)
        assertNull(WheatMapNavigator.recenterUnreadable(f,null,p,centered,emptyList(),emptyList(),emptyList(),emptyList()))
    }

    @Test fun offscreenPlotMovesCameraFromGrassOnly(){
        val fit=LayoutFit(60.0,220.0,150.0,3,.0,true)
        val p=t.points.single{it.slot=="field-02"}
        val nav=WheatMapNavigator.decide(f,null,p,fit,emptyList(),emptyList()) as WheatMapNavigator.Step.Pan
        assertEquals(2,nav.points.size)
        assertTrue(nav.points.last().x>nav.points.first().x)
        assertTrue(nav.points.last().x-nav.points.first().x<=f.w*.28+1)
        val road=HarvestFrame(f.w,f.h,IntArray(f.w*f.h){0xB55124})
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.decide(road,null,p,fit,emptyList(),emptyList()))
    }

    @Test fun twoCoopsAndARealMixedBedDisambiguateTheMapWithoutMakingItHarvestable(){
        val fit=LayoutFit(610.0,192.0,145.0,3,0.0,true)
        val p=t.points.single{it.number==1}
        val coops=listOf("coop-1","coop-2").map{hit(it,fit)}
        val field=choice(p,fit).field
        val mixed=WheatObservation(field,List(12){if(it==11)WheatTile.RIPE else WheatTile.SHOOT})
        val other=choice(t.points.single{it.number==2},fit)
        assertNull(WheatMapNavigator.readyFit(t,coops,f))
        val report=WheatSearch(t,p).observe(f,null,coops,listOf(mixed)){listOf(other)}
        assertSame(mixed,report.selected)
        assertEquals(3,report.anchors)
        assertEquals(WheatSearch.Status.NOT_READY,report.status)
        assertEquals(WheatMapNavigator.Step.WaitForCrop,report.step)
        val crop=ScanMatch(mixed.box,Identity("crop.wheat","ข้าว","Wheat","crop",Place.PLOT),.97)
        assertEquals(1,WheatMapNavigator.landmarks(t,listOf(crop),listOf(mixed)).size)
    }

    @Test fun oneAnchorCanOnlyStartACameraSearchOutsideControls(){
        val fit=LayoutFit(550.0,180.0,120.0,3,0.0,true)
        val p=t.points.single{it.number==6}
        val matches=listOf(hit("sugar-mill",fit))
        val search=WheatSearch(t,p)
        fun read()=search.observe(f,null,matches,emptyList()){ emptyList() }
        repeat(3){assertEquals(WheatMapNavigator.Step.Inspect,read().step)}
        val pan=read()
        assertEquals(WheatSearch.Status.SEARCH_PAN,pan.status)
        assertTrue((pan.step as WheatMapNavigator.Step.Pan).searching)
        assertNull(pan.selected)
        repeat(4){assertEquals(WheatSearch.Status.CHECK_PAN,read().status)}
        assertEquals(WheatSearch.Status.NO_MOTION,read().status)
        val all=ScanBox(0,0,f.w,f.h)
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.explore(f,all,t,p,matches,emptyList(),0))
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.explore(f,null,t,p,emptyList(),emptyList(),0))
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.explore(f,null,t,p,matches,emptyList(),4))
    }

    @Test fun cameraSearchUsesSmallLawnAndAvoidsControls(){
        val frame=HarvestFrame(f.w,f.h,IntArray(f.w*f.h){i->
            if((i%f.w in 285..330 || i%f.w in 570..615) && i/f.w in 260..312)0x6CAA39 else 0xB55124
        })
        val p=t.points.single{it.number==6}
        val fit=LayoutFit(610.0,192.0,145.0,3,0.0,true)
        val pan=WheatMapNavigator.decide(frame,null,p,fit,emptyList(),emptyList()) as WheatMapNavigator.Step.Pan
        assertTrue(pan.points.last().x<pan.points.first().x && pan.points.last().y<pan.points.first().y)
        val blocked=ScanBox(264,255,80,80)
        val safe=WheatMapNavigator.decide(frame,blocked,p,fit,emptyList(),emptyList()) as WheatMapNavigator.Step.Pan
        val (a,b)=safe.points
        val sweep=ScanBox(minOf(a.x,b.x)-5,minOf(a.y,b.y)-5,kotlin.math.abs(a.x-b.x)+11,kotlin.math.abs(a.y-b.y)+11)
        assertFalse(blocked.overlaps(sweep))
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.decide(frame,ScanBox(0,0,f.w,f.h),p,fit,emptyList(),emptyList()))
    }

    // Coherent background texture and a lawn, with the camera physically translated
    // in the next frame. The model hits are supplied independently of the pan estimate.
    private fun scene(dx:Int=0,dy:Int=0):HarvestFrame {
        val w=480;val h=270
        return HarvestFrame(w,h,IntArray(w*h){i->
            val x=i%w-dx;val y=i/w-dy
            val index=(y/3)*160+x/3
            if(x in 75..198 && y in 55..126)0x6CAA39
            else ((index*1103515245+12345) xor (index*7919)) ushr 8
        })
    }

    @Test fun inertiaNeedsTwoUninterruptedVotesAndNeverCarriesTheOldPose() {
        val fit=LayoutFit(285.0,90.0,69.0,3,0.0,true)
        val p=t.points.single{it.number==2}
        val hits=listOf("coop-1","coop-2","sugar-mill").map{hit(it,fit)}
        val calibration=CameraPanCalibration()
        val search=WheatSearch(t,p,calibration)
        val pan=search.observe(scene(),null,hits,emptyList()){emptyList()}.step as WheatMapNavigator.Step.Pan
        val (a,b)=pan.points
        val dx=2*(b.x-a.x);val dy=2*(b.y-a.y)
        fun read()=search.observe(scene(dx,dy),null,emptyList(),emptyList()){emptyList()}
        assertEquals(WheatSearch.Status.CHECK_PAN,read().status)
        search.interruptView()
        assertEquals(WheatSearch.Status.CHECK_PAN,read().status)
        assertEquals(CameraPanCalibration.FIRST_GAIN,calibration.gain,.001)
        val fresh=read()
        assertEquals(dx,fresh.motion?.dx)
        assertEquals(dy,fresh.motion?.dy)
        assertEquals(2.0,calibration.gain,.01)
        assertEquals(WheatMapNavigator.Step.Inspect,fresh.step)
        assertNull(fresh.projected)
        assertNull(fresh.selected)
    }

    @Test fun stationaryPanSwitchesToZoomNearSameLocation(){
        val fit=LayoutFit(285.0,90.0,69.0,3,0.0,true)
        val p=t.points.single{it.number==2}
        val hits=listOf("coop-1","coop-2","sugar-mill").map{hit(it,fit)}
        val search=WheatSearch(t,p)
        val frame=scene()
        fun read()=search.observe(frame,null,hits,emptyList()){emptyList()}
        val first=read().step as WheatMapNavigator.Step.Pan
        repeat(4){assertEquals(WheatSearch.Status.CHECK_PAN,read().status)}
        val retry=read()
        assertEquals("PAN_STATIONARY",retry.recoveryReason)
        val pinch=(retry.step as WheatMapNavigator.Step.Zoom).pinch
        assertFalse(pinch.enlarge)
        val center=OverlayPoint((pinch.first[0].x+pinch.second[0].x)/2,(pinch.first[0].y+pinch.second[0].y)/2)
        val origin=first.points.first()
        assertTrue(kotlin.math.hypot((center.x-origin.x).toDouble(),(center.y-origin.y).toDouble())<=frame.h*.17+1)
        assertEquals(WheatSearch.Status.RELOCALIZE,read().status)
        assertTrue(ScreenCameraMotion.stationary(frame,frame,null))
        assertFalse(ScreenCameraMotion.stationary(frame,scene(60,40),null))
    }

    @Test fun confirmedPickerClosesOnGrassAndWaitsForFreshClearFrames(){
        val fit=LayoutFit(285.0,90.0,69.0,3,0.0,true)
        val p=t.points.single{it.number==2}
        val hits=listOf("coop-1","coop-2","sugar-mill").map{hit(it,fit)}
        val search=WheatSearch(t,p)
        val frame=scene()
        val picker=ScanBox(215,60,160,135)
        val first=search.observe(frame,null,hits,emptyList(),picker){emptyList()}
        assertEquals(WheatSearch.Status.DISMISS_PICKER,first.status)
        val a=(first.step as WheatMapNavigator.Step.Dismiss).point
        assertTrue(CameraPanSafety.grass(frame,null,listOf(picker),a.x,a.y))
        assertEquals(WheatSearch.Status.CHECK_PICKER,search.observe(frame,null,hits,emptyList(),picker){emptyList()}.status)
        assertEquals(WheatSearch.Status.CHECK_PICKER,search.observe(frame,null,hits,emptyList(),null){emptyList()}.status)
        val clear=search.observe(frame,null,hits,emptyList(),null){emptyList()}
        assertTrue(clear.step is WheatMapNavigator.Step.Pan)
    }

    @Test fun projectedUnrecognizedFieldIsNotAValidDismissTap(){
        val fit=LayoutFit(360.0,230.0,108.0,3,.0,true)
        val p=t.points.single{it.number==1}
        val x=fit.x(p).roundToInt();val y=fit.y(p).roundToInt()
        val avoid=CameraPanSafety.mappedObstacles(t,fit,f)
        assertFalse(CameraPanSafety.grass(f,null,avoid,x,y))
        assertTrue(CameraPanSafety.grass(f,null,emptyList(),x,y))
    }

    @Test fun cameraPanMustMoveInTheRightDirectionAndReacquireTheRequestedBed(){
        val fit=LayoutFit(285.0,90.0,69.0,3,0.0,true)
        val p=t.points.single{it.number==2}
        val hits=listOf("coop-1","coop-2","sugar-mill").map{hit(it,fit)}
        fun start(search:WheatSearch):OverlayPoint {
            val nav=search.observe(scene(),null,hits,emptyList()){ emptyList() }
            assertEquals(WheatSearch.Status.TARGET_PAN,nav.status)
            val (a,b)=(nav.step as WheatMapNavigator.Step.Pan).points
            return OverlayPoint(b.x-a.x,b.y-a.y)
        }
        val search=WheatSearch(t,p)
        val delta=start(search)
        assertTrue(WheatSearch.aligned(delta,ScreenPan(30,-18,.92)))
        assertFalse(WheatSearch.aligned(delta,ScreenPan(3,-3,.95)))
        assertFalse(WheatSearch.aligned(delta,ScreenPan(0,-54,.95)))
        val moved=fit.moved(30,-18)
        val anchors=listOf("coop-1","sugar-mill").map{hit(it,moved)}
        val exact=choice(p,moved)
        val bed=WheatObservation(exact.field,List(12){WheatTile.RIPE},exact)
        val next=search.observe(scene(30,-18),null,anchors,listOf(bed)){listOf(exact)}
        assertNotNull(next.motion)
        assertEquals(WheatMapNavigator.Step.Found(exact),next.step)
        val wrong=WheatSearch(t,p)
        start(wrong)
        assertEquals(WheatSearch.Status.WRONG_WAY,wrong.observe(scene(-30,18),null,anchors,listOf(bed)){listOf(exact)}.status)
        val lost=WheatSearch(t,p)
        start(lost)
        assertEquals(WheatMapNavigator.Step.Inspect,lost.observe(scene(30,-18),null,emptyList(),listOf(bed)){listOf(exact)}.step)
    }
    @Test fun glideNearTargetNeedsMotionAndFreshLandmarksBeforeFound(){
        val fit=LayoutFit(285.0,90.0,69.0,3,0.0,true)
        val p=t.points.single{it.number==2}
        val hits=listOf("coop-1","coop-2","sugar-mill").map{hit(it,fit)}
        val search=WheatSearch(t,p)
        val nav=search.observe(scene(),null,hits,emptyList()){ emptyList() }
        assertEquals(WheatSearch.Status.TARGET_PAN,nav.status)
        val moved=fit.moved(40,-24)
        val anchors=listOf("coop-1","sugar-mill").map{hit(it,moved)}
        val exact=choice(p,moved)
        val bed=WheatObservation(exact.field,List(12){WheatTile.RIPE},exact)
        fun step()=search.observe(scene(40,-24),null,anchors,listOf(bed)){listOf(exact)}
        val settling=step()
        assertEquals(WheatSearch.Status.CHECK_PAN,settling.status)
        assertEquals(WheatMapNavigator.Step.Inspect,settling.step)
        assertEquals(WheatSearch.Status.RELOCALIZE,step().status)
        assertEquals(WheatMapNavigator.Step.Found(exact),step().step)
    }
    @Test fun fromPopcornPotToFieldOneKeepsLookingUpperLeftEvenOnLaterProbes() {
        val fit=LayoutFit(232.0, 33.0, 94.0,1,0.0)
        val p=t.points.single { it.number==1 }
        val pot=hit("popcorn-pot",fit)
        val hint=requireNotNull(FarmCamera.bearing(t,listOf(pot),f))
        val goal=CameraGoal.of(f,p,hint)
        assertEquals("↖",goal.arrow())
        assertEquals("↘",goal.arrow(true))
        for(attempt in 0..3) {
            val step=WheatMapNavigator.explore(f,null,t,p,listOf(pot),emptyList(),attempt)
            val (a,b)=(step as WheatMapNavigator.Step.Pan).points
            assertTrue(b.x>a.x && b.y>a.y)
            assertTrue(CameraGoal.of(f,p,hint.moved(b.x-a.x,b.y-a.y)).remaining < goal.remaining)
        }
        assertNull(WheatMapNavigator.readyFit(t,listOf(pot),f))
        val second=pot.copy(box=pot.box.copy(x=100))
        assertNull(FarmCamera.bearing(t,listOf(pot,second),f))
        assertNull(FarmCamera.bearing(t,listOf(pot.copy(box=pot.box.copy(hint=ScanHint.LAYOUT))),f))
        assertEquals(WheatMapNavigator.Step.Inspect,
            WheatMapNavigator.explore(f,null,t,p,listOf(hit("coop-1",fit)),emptyList(),1))
    }

    @Test fun independentMachineAndMeasuredBedRecoverMapButMachineAloneIsNeverAPlot() {
        val fit=LayoutFit(490.0,120.0,105.0,2,.0,true)
        val p=t.points.single { it.number==1 }
        val pot=hit("popcorn-pot",fit)
        val bed=choice(p,fit)
        val measured=WheatObservation(bed.field,List(12){WheatTile.RIPE},bed)
        val pose=WheatMapNavigator.readyFit(t,listOf(pot),f,listOf(measured))
        assertNotNull(pose)
        assertSame(measured,WheatMapNavigator.targetBed(listOf(measured),p,pose))
        assertNull(FarmCamera.corroborate(t,listOf(pot),listOf(measured.copy(tiles=List(12){WheatTile.UNKNOWN})),f))
        val overPot=fit.copy(ox=fit.x(t.points.single { it.slot=="popcorn-pot" })-p.x*fit.scale,
            oy=fit.y(t.points.single { it.slot=="popcorn-pot" })-p.y*fit.scale)
        val wrong=WheatObservation(choice(p,overPot).field,List(12){WheatTile.EMPTY})
        assertNull(FarmCamera.corroborate(t,listOf(pot),listOf(wrong),f))
    }

    @Test fun scaleIsReacquiredAfterPinchAndNoBlindZoomIsRepeated() {
        val p=t.points.single { it.number==1 }
        val close=LayoutFit(-130.0,-285.0,215.0,1,0.0)
        val hits=listOf(hit("popcorn-pot",close))
        val search=WheatSearch(t,p)
        fun read(list:List<ScanMatch>)=search.observe(f,null,list,emptyList()){emptyList()}
        assertEquals(WheatMapNavigator.Step.Inspect,read(hits).step)
        val zoom=read(hits)
        assertEquals(WheatSearch.Status.ZOOM_OUT,zoom.status)
        val gesture=(zoom.step as WheatMapNavigator.Step.Zoom).pinch
        assertFalse(gesture.enlarge)
        fun gap(i: Int) = kotlin.math.hypot((gesture.first[i].x-gesture.second[i].x).toDouble(),
            (gesture.first[i].y-gesture.second[i].y).toDouble())
        assertTrue(gap(1)<gap(0))
        for (finger in listOf(gesture.first,gesture.second))
            assertTrue(finger.all{it.x in 0 until f.w && it.y in 0 until f.h})
        assertEquals(WheatSearch.Status.RELOCALIZE,read(hits).status)
        val normal=LayoutFit(92.0,-77.0,138.0,1,0.0)
        val seen=listOf(hit("popcorn-pot",normal))
        assertEquals(WheatSearch.Status.RELOCALIZE,read(seen).status)
        repeat(3){ assertTrue(read(seen).step is WheatMapNavigator.Step.Inspect) }
        assertEquals(WheatSearch.Status.SEARCH_PAN,read(seen).status)
        val tiny=LayoutFit(565.0,225.0,55.0,3,.0,true)
        val wide=listOf("popcorn-pot","sugar-mill","bakery").map { hit(it,tiny) }
        val near=WheatSearch(t,p)
        fun readWide()=near.observe(f,null,wide,emptyList()){emptyList()}
        assertEquals(WheatSearch.Status.RELOCALIZE,readWide().status)
        assertTrue((readWide().step as WheatMapNavigator.Step.Zoom).pinch.enlarge)
        repeat(6) { assertEquals(WheatSearch.Status.RELOCALIZE,readWide().status) }
        assertEquals(WheatSearch.Status.LIMIT,readWide().status)
        assertNull(FarmCamera.pinch(f,ScanBox(0,0,f.w,f.h),emptyList(),true))
        val nonGrass=HarvestFrame(f.w,f.h,IntArray(f.w*f.h){0xB55124})
        assertNull(FarmCamera.pinch(nonGrass,null,emptyList(),false))
        assertNull(FarmCamera.pinch(nonGrass,null,emptyList(),true))
        assertNull(WheatMapNavigator.cameraDrag(nonGrass,null,listOf(ScanBox(0,0,f.w,f.h)),
            emptyList(),emptyList(),emptyList(),100.0,0.0))
        assertNull(FarmCamera.pinch(nonGrass,null,listOf(ScanBox(0,0,f.w,f.h)),false))
        assertNull(WheatMapNavigator.cameraDrag(nonGrass,ScanBox(0,0,f.w,f.h),emptyList(),
            emptyList(),emptyList(),emptyList(),100.0,0.0))
    }

    @Test fun agreeingLandmarksVerifyTravelAndContradictoryPositionDoesNotSendReverseDrag() {
        val p=t.points.single { it.number==1 }
        val fit=LayoutFit(310.0,100.0,91.0,2,0.0,true)
        fun hits(pose:LayoutFit)=listOf("popcorn-pot","sugar-mill").map{hit(it,pose)}
        assertNull(FarmCamera.translation(t,hits(fit),listOf(hits(fit.moved(110,60))[0]),f.h))
        val search=WheatSearch(t,p)
        fun read(pose:LayoutFit)=search.observe(f,null,hits(pose),emptyList()){emptyList()}
        val first=read(fit).step as WheatMapNavigator.Step.Pan
        val (a,b)=first.points
        val translated=fit.moved(b.x-a.x,b.y-a.y)
        val next=read(translated)
        assertNotNull(next.motion)
        assertTrue(next.step !is WheatMapNavigator.Step.Pan ||
            next.step.points[1].x>next.step.points[0].x)
    }
    @Test fun measuredBedWithoutCoordinatesCanOnlySuggestZoomOut() {
        val p = t.points.single { it.number == 1 }
        val pose = LayoutFit(710.0,98.0,205.0,1,.0)
        val bed = WheatObservation(choice(p,pose).field, List(12){WheatTile.EMPTY})
        val seen = WheatMapNavigator.landmarks(t, emptyList(), listOf(bed))
        assertNull(FarmCamera.bearing(t,seen,f))
        assertNotNull(FarmCamera.sceneScale(t,seen,f))
        val search = WheatSearch(t,p)
        fun read()=search.observe(f,null,emptyList(),listOf(bed)) { emptyList() }
        assertEquals(WheatSearch.Status.RELOCALIZE, read().status)
        val result = read()
        assertEquals(WheatSearch.Status.ZOOM_OUT, result.status)
        assertNull(result.goal)
        assertNull(result.selected)
        val noFarm = WheatSearch(t,p)
        repeat(10) {
            assertEquals(WheatMapNavigator.Step.Inspect,noFarm.observe(f,null,emptyList(),emptyList()){emptyList()}.step)
        }
    }

    @Test fun searchScaleVariantsOnlyUseVisibleShapes() {
        val pot = ScanBox(240,160,105,86,ScanHint.POPCORN)
        val boxes = ScreenObjectScan.refine(listOf(pot,pot.copy(hint=ScanHint.LAYOUT),
            pot.copy(hint=ScanHint.PRODUCT), pot.copy(hint=ScanHint.NONE)),f.w,f.h)
        assertEquals(2,boxes.size)
        assertTrue(boxes.all { it.hint==ScanHint.POPCORN && it.fits(f.w,f.h) })
        assertTrue(boxes[0].w<pot.w && boxes[1].w>pot.w)
    }
    @Test fun panExcludesMachinesUnknownGroundUiAndFailedStarts(){
        val fit=LayoutFit(60.0,220.0,150.0,3,.0,true)
        val p=t.points.single{it.slot=="field-02"}
        val lawn=f
        val step=WheatMapNavigator.decide(lawn,null,p,fit,emptyList(),emptyList()) as WheatMapNavigator.Step.Pan
        assertEquals(2,step.points.size)
        assertTrue(step.points.last().x>step.points.first().x)
        val failed=CameraPanSafety.failedStart(lawn,step.points.first())
        val retry=WheatMapNavigator.decide(lawn,null,p,fit,emptyList(),emptyList(),avoid=listOf(failed)) as WheatMapNavigator.Step.Pan
        assertFalse(retry.points.first().x in failed.x..failed.right && retry.points.first().y in failed.y..failed.bottom)
        val ui=Identity("menu.seed","seed","seed","product",Place.MENU)
        val uiMatch=ScanMatch(ScanBox(0,0,f.w,f.h),ui,.99)
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.decide(lawn,null,p,fit,emptyList(),listOf(uiMatch)))
        val normal=Identity("machine.bakery","oven","oven","machine",Place.BAKERY)
        val box=ScanBox(400,220,200,140)
        val unknown=HarvestFrame(f.w,f.h,IntArray(f.w*f.h){0x9278A1})
        for (score in listOf(.97,.50)) {
            val hit=listOf(ScanMatch(box,normal,score))
            assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.decide(unknown,null,p,fit,emptyList(),hit))
            val safe=WheatMapNavigator.decide(lawn,null,p,fit,emptyList(),hit) as WheatMapNavigator.Step.Pan
            val start=safe.points.first()
            assertFalse(box.overlaps(ScanBox(start.x-12,start.y-12,25,25)))
        }
        assertEquals(WheatMapNavigator.Step.Inspect,WheatMapNavigator.decide(lawn,ScanBox(0,0,f.w,f.h),p,fit,emptyList(),emptyList()))
    }
}
