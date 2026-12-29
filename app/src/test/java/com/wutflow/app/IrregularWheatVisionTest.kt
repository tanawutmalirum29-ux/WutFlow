package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class IrregularWheatVisionTest {
    private val map=FarmLayoutTemplate.starter
    private val target=map.points.single{it.number==7}
    private val origin=OverlayPoint(332,178)
    private val unit=24
    private val cells=WheatFieldShape.lCells
    private val roi=ScanBox(origin.x-3*unit,origin.y-unit/2,unit*5,unit*2,ScanHint.LAYOUT)
    /** Synthetic four real tiles on a 2x3 footprint. Two lattice positions
     * contain grass and must never become crop cells. */
    private fun scene(pattern:String="EEEE",extra:Boolean=false,missing:Boolean=false):HarvestFrame {
        val w=640;val h=360;val pixels=IntArray(w*h){0x74AA32}
        for(y in 0 until h)for(x in 0 until w) {
            val dirt=if((x/3)%2==0)0xB55124 else 0x8A5124
            for(dy in 0..4) {
                val u=(x-origin.x).toDouble()/unit
                val v=(y+dy-origin.y).toDouble()*2/unit
                val row=((v-u)*.5+.5).toInt().takeIf{(v-u)*.5+.5>=0} ?: continue
                val col=((v+u)*.5+.5).toInt().takeIf{(v+u)*.5+.5>=0} ?: continue
                val c=WheatCell(row,col);val i=cells.indexOf(c)
                if(extra && c==WheatCell(1,1) && dy==0){pixels[y*w+x]=dirt;continue}
                if(i<0 || missing && i==1 || (dy>0 && pattern[i]!='R'))continue
                pixels[y*w+x]=when(pattern[i]) {
                    'R'->if(x%2==0)0xFFDE28 else 0xF7B928
                    'S'->if((x/3+y/3)%2==0)0x79B22E else dirt
                    '?'->0x646679
                    else->dirt
                }
            }
        }
        return HarvestFrame(w,h,pixels)
    }
    private fun locate(f:HarvestFrame,mask:ScanBox?=null)=MappedWheatVision.locate(f,mask,roi,WheatFieldShape.L4)
    @Test fun realLHasOnlyFourCellsAndRoutesNeverCrossMissingCorners(){
        val f=scene()
        val field=requireNotNull(locate(f))
        assertEquals(4,field.tileCount)
        assertEquals(cells,field.cells)
        val survey=requireNotNull(WheatSurvey.local(f,null,roi,target.wheatShape))
        assertEquals(List(4){WheatTile.EMPTY},survey.tiles)
        assertTrue(survey.choice?.sowing==true)
        assertTrue(survey.choice?.local==true)
        for(i in listOf(1,3)){
            val route=field.route(i)
            assertEquals(4,route.size);assertEquals(field.points[i],route.first())
            assertEquals(field.points.toSet(),route.toSet())
            assertTrue(route.zipWithNext().all{(a,b)->
                val j=field.points.indexOf(a);val k=field.points.indexOf(b)
                abs(cells[j].row-cells[k].row)+abs(cells[j].col-cells[k].col)==1
            })
        }
        assertTrue(field.route(0).isEmpty());assertTrue(field.route(2).isEmpty())
        for(i in 0..3){
            val route=field.sowRoute(i)
            assertEquals(field.points.toSet(),route.toSet())
            assertEquals(field.points[i],route.first())
            assertTrue(route.zipWithNext().all{(a,b)->val j=field.points.indexOf(a);val k=field.points.indexOf(b)
                abs(cells[j].row-cells[k].row)+abs(cells[j].col-cells[k].col)==1})
        }
        val shifted=locate(f)
        assertTrue(field.stable(requireNotNull(shifted)))
        assertFalse(field.stable(field.translated(50,0)))
        assertNull(MappedWheatVision.locate(f,null,roi,WheatFieldShape.RECTANGLE))
    }
    @Test fun wrongShapeMissingLeafGrassAndOcclusionNeverAuthorizeAction(){
        assertNull(locate(scene(extra=true)))
        assertNull(locate(scene(missing=true)))
        val blank=HarvestFrame(640,360,IntArray(640*360){0x74AA32})
        assertNull(locate(blank))
        assertNull(locate(scene(),roi))
        assertNull(WheatSurvey.local(scene("EE?E"),null,roi,WheatFieldShape.L4)?.choice)
        val f=scene()
        val l=requireNotNull(WheatSurvey.local(f,null,roi,target.wheatShape))
        val wrong=map.points.single{it.number==1}
        val fit=LayoutFit(roi.x+roi.w*.5-wrong.x*85,roi.y+roi.h*.5-wrong.y*85,85.0,4,0.01,true)
        assertNull(WheatMapNavigator.targetBed(listOf(l),wrong,fit))
        val regular=VisibleWheatField(List(12){i->OverlayPoint(origin.x+i%4*7,origin.y+i/4*7)},4,3,48,24)
        assertNull(WheatMapNavigator.targetBed(listOf(WheatObservation(regular,List(12){WheatTile.EMPTY})),target,
            LayoutFit(roi.x+roi.w*.5-target.x*85,roi.y+roi.h*.5-target.y*85,85.0,4,.01,true)))
    }
    @Test fun mapProjectionAloneIsNotEvidenceAndFourTileCountDrivesFeedback(){
        val f=scene()
        val scale=roi.w/target.w
        val fit=LayoutFit(roi.x+roi.w*.5-target.x*scale,roi.y+roi.h*.5-target.y*scale,scale,4,.01,true)
        val field=requireNotNull(locate(f))
        val matched=WheatSurvey.local(f,null,requireNotNull(MappedWheatVision.projection(target,fit,f)),target.wheatShape)
        assertNotNull(matched?.choice)
        assertEquals(field.tileCount,WheatMapNavigator.targetBed(listOf(requireNotNull(matched)),target,fit)?.field?.tileCount)
        val annotations=MappedPlotScan()
        assertTrue(annotations.annotate(f,null,map,fit,emptyList(),true).none{it.layoutPoint==target})
        val hit=annotations.annotate(f,null,map,fit,emptyList(),true).single{it.layoutPoint==target}
        assertTrue(hit.title(true).startsWith("แปลง 7"))
        assertTrue(hit.label.th.contains("4"))
        assertTrue(WheatMapNavigator.landmarks(map,listOf(hit),emptyList()).isEmpty())
        val evidence=PostPlantEvidence()
        val a=setOf(0,1,2);val b=setOf(1,2,3)
        assertEquals(0,evidence.observe(field,a,emptySet()))
        assertEquals(3,evidence.observe(field,a,emptySet()))
        assertEquals(3,evidence.observe(field,b,emptySet()))
        assertEquals(4,evidence.observe(field,b,emptySet()))
        assertEquals(3,evidence.observe(field,b-3,setOf(3)))
        assertEquals(0,evidence.observe(field.translated(50,0),b,emptySet()))
    }

    private fun withSeedPicker(frame:HarvestFrame,field:VisibleWheatField):HarvestFrame {
        val f=frame.copy(rgb=frame.rgb.copyOf())
        val p=field.points[3]
        val w=(field.tileW*1.08).roundToInt();val h=(field.tileH*1.12).roundToInt()
        for(dx in -w/2..w/2)for(dy in -h/2..h/2) {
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
    @Test fun sowingRequiresVerifiedPickerAndFourTileRouteAndTwoFrameSproutEvidence(){
        val empty=scene()
        val choice=requireNotNull(WheatSurvey.local(empty,null,roi,target.wheatShape)?.choice)
        val cycle=WheatProductionCycle(autoHarvest=false,autoPlant=true)
        cycle.select(choice,empty)
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(empty,null,0))
        val tap=cycle.inspect(empty,null,220) as WheatProductionCycle.Step.Action
        assertEquals(choice.field.points[3],tap.points.single())
        val picker=withSeedPicker(empty,choice.field)
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(picker,null,440))
        val drag=cycle.inspect(picker,null,660) as WheatProductionCycle.Step.Action
        assertTrue(drag.sowing)
        assertEquals(5,drag.points.size); assertEquals(4,drag.points.drop(1).distinct().size)
        cycle.gestureCompleted(5,true,980)
        val sprouts=scene("SSSS")
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(sprouts,null,1200))
        assertEquals(WheatProductionCycle.Step.Stop("planted",4),cycle.inspect(sprouts,null,1420))
    }
    @Test fun fivePointSowingGestureStartsTheSame120SecondClock(){
        val empty=scene();val sprouts=scene("SSSS");val ripe=scene("RRRR")
        val choice=requireNotNull(WheatSurvey.local(empty,null,roi,target.wheatShape)?.choice)
        val cycle=WheatProductionCycle(autoHarvest=true,autoPlant=true)
        cycle.select(choice,empty)
        assertEquals(4,cycle.tileCount)
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(empty,null,0))
        assertEquals(1,(cycle.inspect(empty,null,220) as WheatProductionCycle.Step.Action).points.size)
        val picker=withSeedPicker(empty,choice.field)
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(picker,null,440))
        val drag=cycle.inspect(picker,null,660) as WheatProductionCycle.Step.Action
        assertEquals(5,drag.points.size)
        cycle.gestureCompleted(5,true,1000)
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(sprouts,null,1200))
        assertEquals(WheatProductionCycle.Step.Growing(119600),cycle.inspect(sprouts,null,1400))
        assertEquals(WheatProductionCycle.Step.Growing(1),cycle.inspect(ripe,null,120999))
        assertEquals(0L,cycle.remaining(121000))
    }
    @Test fun theSameLCanBeMeasuredAtDifferentFrameScales(){
        val original=scene()
        for(scale in listOf(.85,1.25,1.6)) {
            val w=(original.w*scale).roundToInt();val h=(original.h*scale).roundToInt()
            val f=HarvestFrame(w,h,IntArray(w*h){i->
                original.rgb[(i/w*original.h/h)*original.w+i%w*original.w/w]
            })
            val box=ScanBox((roi.x*scale).roundToInt(),(roi.y*scale).roundToInt(),
                (roi.w*scale).roundToInt(),(roi.h*scale).roundToInt())
            val result=WheatSurvey.local(f,null,box,WheatFieldShape.L4)
            assertEquals("scale=$scale",4,result?.field?.tileCount)
            assertTrue("scale=$scale",result?.choice?.sowing==true)
        }
    }
    @Test fun harvestRequiresVerifiedSickleAndFourTileRoute(){
        val ripe=scene("RRRR")
        val choice=requireNotNull(WheatSurvey.local(ripe,null,roi,target.wheatShape)?.choice)
        assertFalse(choice.sowing)
        val cycle=WheatProductionCycle(autoHarvest=true,autoPlant=false)
        cycle.select(choice,ripe)
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(ripe,null,0))
        val tap=cycle.inspect(ripe,null,220) as WheatProductionCycle.Step.Action
        val picker=withTestSickle(ripe,tap.points.single())
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(picker,null,440))
        val drag=cycle.inspect(picker,null,660) as WheatProductionCycle.Step.Action
        assertFalse(drag.sowing)
        assertEquals(5,drag.points.size);assertEquals(4,drag.points.drop(1).distinct().size)
        val empty=scene()
        assertEquals(WheatProductionCycle.Step.InspectAgain,cycle.inspect(empty,null,880))
        assertEquals(WheatProductionCycle.Step.Stop("harvested",4),cycle.inspect(empty,null,1100))
    }
}
