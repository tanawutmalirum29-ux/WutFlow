package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class MappedWheatVisionTest {
    private val map = FarmLayoutTemplate.starter
    private val one = map.points.single { it.number == 1 }
    private val four = map.points.single { it.number == 4 }

    // Approximate geometry of the two reported viewports, excluding the
    // browser chrome. Synthetic textures only. Each box is an independent hit.
    private fun hit(w:Int, slot:String, x:Int,y:Int,r:Int,b:Int):ScanMatch {
        val p=map.points.single{it.slot==slot}
        val coop=slot.startsWith("coop")
        val label=Identity(p.id,p.name,p.slot,if(coop)"animal" else "machine",
            if(coop) Place.CHICKEN_PEN else Place.MACHINE)
        fun scaled(n:Int)=(w*n/1678.0).roundToInt()
        return ScanMatch(ScanBox(scaled(x-74),scaled(y-292),scaled(r-x),scaled(b-y),
            if(coop)ScanHint.COOP else ScanHint.SUGAR),label,.96)
    }
    private fun anchors(w:Int)=listOf(hit(w,"coop-1",1006,345,1408,683),
        hit(w,"coop-2",1226,449,1616,778),hit(w,"sugar-mill",1226,687,1415,982))

    private fun scene(w:Int, pattern:String="RREERREEERER", fourth:Boolean=false, flat:Boolean=false,
                      columns:Int=4):HarvestFrame {
        val height=w*9/16
        val size=if(fourth)128.0 else 142.0
        val ax=if(fourth)1097.0 else 953.0
        val ay=if(fourth)916.0 else 578.0
        val pixels=IntArray(w*height){0x74AA32}
        for(y in 0 until height)for(x in 0 until w){
            val a=(x*1678.0/w+74-ax)/size
            val b=(y*1678.0/w+292-ay)/size
            val u=a+2*b
            val v=2*b-a
            val i=y*w+x
            if(!fourth && u in -2.0..-.25)pixels[i]=0xCA702E  // road touches the canopy
            if(fourth && y>height*.855 && x>w*.52){pixels[i]=0xECF0D7;continue}
            if(u !in -.6..columns.toDouble() || v !in -.6..12.0/columns)continue
            val dirt=if(flat)0xB15420 else if(((v+2)*9).toInt()%2==0)0xB95B21 else 0x903E16
            for(dy in 0..24){
                val m=u+dy*.02
                val n=v+dy*.02
                if(m !in 0.0..<columns.toDouble() || n !in 0.0..<(12.0/columns))continue
                val tile=pattern[m.toInt()+columns*n.toInt()]
                if(dy>0 && tile!='R')continue
                pixels[i]=when(tile){
                    'R'->if((x+3*y)%5<2)0xFFC518 else 0xFFEA37
                    'S'->if((x/2+y/3)%3==0)0x79AC2A else dirt
                    '?'->0x646679
                    else->dirt
                }
            }
        }
        return HarvestFrame(w,height,pixels)
    }

    @Test fun focusNeedsARealCompletePlotAndIndependentLandmarks() {
        val w=800
        val f=scene(w,pattern="EEEEEEEEEEEE")
        val hits=anchors(w)
        val focused=requireNotNull(WheatMapNavigator.focus(map,one,hits,f,null,null))
        val field=focused.bed.field
        assertEquals(12,field.tileCount)
        assertFalse(WheatTile.UNKNOWN in focused.bed.tiles)
        assertNotNull(WheatMapNavigator.focus(map,one,hits,f,null,field))
        assertNull(WheatMapNavigator.focus(map,one,hits.take(2),f,null,null))
        val fromMap=hits.map { it.copy(box=it.box.copy(hint=ScanHint.LAYOUT)) }
        assertNull(WheatMapNavigator.focus(map,one,fromMap,f,null,null))
        val lawn=HarvestFrame(w,f.h,IntArray(w*f.h){0x6CAA39})
        assertNull(WheatMapNavigator.focus(map,one,hits,lawn,null,null))
        assertNull(WheatMapNavigator.focus(map,one,hits,f,field.bounds(),null))
        assertNull(WheatMapNavigator.focus(map,one,hits,f,null,field.translated(45,0)))
    }

    @Test fun twoWheatPatchesTouchingRoadAreOneHarvestableBedAtThreeZoomLevels(){
        for(w in listOf(640,800,1024)){
            val f=scene(w)
            val marks=anchors(w)
            val before=WheatSurvey.read(f,null)
            val cycle=WheatProductionCycle()
            val search=WheatSearch(map,one)
            fun read()=search.observe(f,null,marks,before){cycle.choices(f,null,it)}
            val r=read()
            val msg="width=$w status=${r.status} hits=${r.anchors} before=${before.map{it.summary(false)}} now=${r.beds.map{it.tiles}}"
            assertEquals(msg,WheatSearch.Status.VERIFY_BED,r.status)
            val plot=requireNotNull(r.selected)
            assertEquals(msg,6,plot.tiles.count{it==WheatTile.RIPE})
            assertEquals(msg,6,plot.tiles.count{it==WheatTile.EMPTY})
            val choice=(r.step as WheatMapNavigator.Step.Found).choice
            assertFalse(choice.sowing)
            assertTrue(msg,choice.local)
            val relock=WheatSurvey.local(f,null,choice.field.bounds())
            assertTrue("local $w box=${choice.field.bounds()} reread=${relock?.summary(false)} other=${relock?.box}",relock?.choice?.sowing==false)
            assertEquals(3,r.anchors)
            assertTrue(choice.field.stable((read().step as WheatMapNavigator.Step.Found).choice.field))
            cycle.select(choice,f)
            assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(f,null,0))
            val tap=cycle.inspect(f,null,500) as WheatProductionCycle.Step.Action
            assertTrue(VisibleRipeWheatVision.ripeTile(f,tap.points.single(),choice.field.tileW,choice.field.tileH))
            repeat(9){assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(f,null,1000L+it*500))}
            assertEquals(WheatProductionCycle.Step.Stop("tool"),cycle.inspect(f,null,7000))
        }
    }

    @Test fun incompleteOverlappingBedCannotBlockFreshLocalVerification(){
        val w=800
        val f=scene(w)
        val marks=anchors(w)
        val fit=requireNotNull(WheatMapNavigator.readyFit(map,marks,f))
        val real=requireNotNull(WheatSurvey.local(f,null,requireNotNull(MappedWheatVision.projection(one,fit,f))))
        val incomplete=real.copy(tiles=List(12){if(it<5)WheatTile.RIPE else WheatTile.UNKNOWN},choice=null)
        val cycle=WheatProductionCycle()
        val r=WheatSearch(map,one).observe(f,null,marks,listOf(incomplete)){cycle.choices(f,null,it)}
        assertEquals(WheatSearch.Status.VERIFY_BED,r.status)
        assertEquals(12,r.selected?.tiles?.count{it!=WheatTile.UNKNOWN})
        assertEquals(1,r.beds.count{it.box.sameObject(real.box)})
        val blank=HarvestFrame(w,f.h,IntArray(w*f.h){0x77AD3A})
        assertFalse(WheatSearch(map,one).observe(blank,null,marks,listOf(incomplete)){cycle.choices(blank,null,it)}.step is WheatMapNavigator.Step.Found)
    }

    @Test fun separatedPatchesRequireTheCorrectSickleAndOneDragOnTheSameBed(){
        val w=800
        val f=scene(w)
        val cycle=WheatProductionCycle(true,false)
        val r=WheatSearch(map,one).observe(f,null,anchors(w),emptyList()){cycle.choices(f,null,it)}
        val choice=(r.step as WheatMapNavigator.Step.Found).choice
        cycle.select(choice,f)
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(f,null,0))
        val tap=cycle.inspect(f,null,400) as WheatProductionCycle.Step.Action
        val pick=withTestSickle(f,tap.points.single())
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(pick,null,800))
        val drag=cycle.inspect(pick,null,1200) as WheatProductionCycle.Step.Action
        assertFalse(drag.sowing)
        assertEquals(13,drag.points.size)
        assertEquals(12,drag.points.drop(1).distinct().size)
        assertTrue(drag.points.drop(1).all{p->choice.field.points.any{q->
            kotlin.math.abs(p.x-q.x)+kotlin.math.abs(p.y-q.y)<5
        }})
        val empty=scene(w,"EEEEEEEEEEEE")
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(empty,null,3200))
        assertEquals(WheatProductionCycle.Step.Stop("harvested",12),cycle.inspect(empty,null,3600))
    }

    @Test fun mapAloneCannotTriggerAndMixedPlotUsesPositiveVacancies(){
        val w=800
        val hits=anchors(w)
        fun search(f:HarvestFrame,mask:ScanBox?=null,anchors:List<ScanMatch> = hits) =
            WheatSearch(map,one).observe(f,mask,anchors,emptyList()){it.mapNotNull{b->b.choice}}
        val blank=HarvestFrame(w,450,IntArray(w*450){0x77AD3A})
        val noBed=search(blank)
        assertNotNull(noBed.projected)
        assertNull(noBed.selected)
        assertEquals(WheatSearch.Status.UNREADABLE,noBed.status)
        assertNull(search(scene(w),noBed.projected).selected)
        assertNull(search(scene(w),anchors=hits.take(1)).selected)
        val sprouting=search(scene(w,"RREERRSEERER"))
        assertTrue(sprouting.selected?.tiles?.contains(WheatTile.SHOOT)==true)
        // Mixed beds may sow only where bare furrows are independently visible.
        assertTrue(sprouting.selected?.choice?.sowing==true)
        val uncertain=search(scene(w,"RREERR?EERER"))
        uncertain.selected?.choice?.let{choice->
            assertTrue(choice.sowing)
            assertTrue(VisibleWheatVision.vacancies(scene(w,"RREERR?EERER"),choice.field,null).isNotEmpty())
        }
        val rotated=scene(w,"RREERREEERER",columns=3)
        val roi=ScanBox(260,115,240,120)
        assertEquals(3,MappedWheatVision.locate(rotated,null,roi)?.columns)
    }

    @Test fun fourthPlotUnderHudNeedsRealFurrowsAndTwoFramesAndNeverBecomesAnAction(){
        for(w in listOf(640,800,1024)){
            val f=scene(w,"EEEEEEEEEEEE",fourth=true)
            val hits=listOf(hit(w,"coop-1",512,383,855,672),hit(w,"coop-2",715,490,1036,763),
                hit(w,"coop-3",892,576,1246,876),hit(w,"sugar-mill",709,743,866,921))
            val fit=requireNotNull(WheatMapNavigator.readyFit(map,hits,f))
            val scan=MappedPlotScan()
            fun frame(src:HarvestFrame=f,mask:ScanBox?=null,commit:Boolean=true)=scan.annotate(src,mask,map,fit,hits,commit)
                .filter{it.layoutPoint==four}
            assertTrue(frame(commit=false).isEmpty())
            assertTrue(frame().isEmpty())
            val fourth=frame().single()
            assertTrue(fourth.title(true).startsWith("แปลง 4"))
            assertTrue(fourth.box.bottom<=f.h*.90)
            assertTrue(WheatMapNavigator.landmarks(map,listOf(fourth),emptyList()).isEmpty())
            assertTrue(frame(mask=fourth.box).isEmpty())
            assertTrue(frame().isEmpty())
            assertTrue(frame(scene(w,"EEEEEEEEEEEE",fourth=true,flat=true)).isEmpty())
            assertTrue(MappedPlotScan.fragments(f,null,map,fit.copy(stable=false),hits).isEmpty())
            val step=WheatMapNavigator.decide(f,null,four,fit,emptyList(),hits)
            assertTrue(step is WheatMapNavigator.Step.Pan)
        }
    }
    @Test fun confirmedMixedOutlineReplacesRatherThanDuplicatesPartialWheatBox(){
        val w=800;val f=scene(w);val marks=anchors(w)
        val fit=requireNotNull(WheatMapNavigator.readyFit(map,marks,f))
        val roi=requireNotNull(MappedWheatVision.projection(one,fit,f))
        val crop=Identity("crop.wheat","ข้าวสาลี","Wheat","crop",Place.PLOT)
        val part=ScanMatch(roi.copy(w=roi.w/2,h=roi.h/2,hint=ScanHint.FIELD),crop,.92,layoutPoint=one)
        val scan=MappedPlotScan()
        val first=scan.annotate(f,null,map,fit,marks+part,true).filter{it.layoutPoint==one}
        assertEquals(listOf(part),first)
        val second=scan.annotate(f,null,map,fit,marks+part,true).filter{it.layoutPoint==one}
        assertEquals(1,second.size)
        assertEquals("plot.field",second.single().label.id)
        assertTrue(second.single().box.w>part.box.w)
    }

    @Test fun verifiedOtherCropCannotBeOverwrittenByGoldenColorOrHarvestedAsWheat(){
        val width=800;val f=scene(width,"RRRRRRRRRRRR")
        val marks=anchors(width);val fit=requireNotNull(WheatMapNavigator.readyFit(map,marks,f))
        val roi=requireNotNull(MappedWheatVision.projection(one,fit,f))
        val corn=Identity("crop.corn","ข้าวโพด","Corn","crop",Place.PLOT,listOf("ripe"),"ripe")
        val hit=ScanMatch(roi.copy(hint=ScanHint.LAYOUT),corn,.96,layoutPoint=one)
        val scan=MappedPlotScan()
        repeat(3){
            val result=scan.annotate(f,null,map,fit,marks+hit,true).filter{it.layoutPoint==one}
            assertEquals(listOf(hit),result)
        }
        val search=WheatSearch(map,one)
        val read=search.observe(f,null,marks+hit,WheatSurvey.read(f,null)){it.mapNotNull{b->b.choice}}
        assertFalse(read.step is WheatMapNavigator.Step.Found && !(read.step as WheatMapNavigator.Step.Found).choice.sowing)
    }

    @Test fun fullyRipeCanopyDoesNotBecomeMixedBecauseOfRoadPixels(){
        val w=800;val f=scene(w,"RRRRRRRRRRRR");val hits=anchors(w)
        val fit=requireNotNull(WheatMapNavigator.readyFit(map,hits,f))
        assertTrue(VisibleRipeWheatVision.fields(f,allowPartial=false).any{
            VisibleRipeWheatVision.ripe(f,it,null)==it.tileCount
        })
        val scan=MappedPlotScan()
        scan.annotate(f,null,map,fit,hits,true)
        val result=scan.annotate(f,null,map,fit,hits,true)
        assertFalse(result.any{it.layoutPoint==one && it.label.th.contains("สุกบางส่วน")})
    }

    @Test fun occupiedPlotOneIsDisplayedOnlyAfterTwoFramesAndNoSpeciesGuess() {
        val width=800
        val f=scene(width)
        val marks=anchors(width)
        val fit=requireNotNull(WheatMapNavigator.readyFit(map,marks,f))
        val scan=MappedPlotScan()
        fun observe(frame:HarvestFrame)=scan.annotate(frame,null,map,fit,marks,true)
            .filter{it.layoutPoint==one}
        assertTrue(observe(f).isEmpty())
        val mixed=observe(f).single()
        assertEquals("plot.field",mixed.label.id)
        assertTrue(mixed.label.th.startsWith("ปลูกแล้ว"))
        assertFalse(mixed.label.th.contains("สุก"))
        assertTrue(WheatMapNavigator.landmarks(map,listOf(mixed),emptyList()).isEmpty())
        val blank=HarvestFrame(width,f.h,IntArray(width*f.h){0x77AD3A})
        assertTrue(observe(blank).isEmpty())
    }
}
