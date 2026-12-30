package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

/** T geometry is independent of crop class, map projection, and screen coordinates. */
class TFieldVisionTest {
    private val map=FarmLayoutTemplate.starter
    private val target=map.points.single{it.number==7}
    private val origin=OverlayPoint(332,178)
    private val unit=25
    private fun scene(cells:List<WheatCell>,missing:Int?=null,extra:WheatCell?=null):Pair<HarvestFrame,ScanBox>{
        val w=640;val h=360;val pixels=IntArray(w*h){0x74AA32}
        val visible=cells.filterIndexed{i,_->i!=missing}+listOfNotNull(extra)
        for(y in 0 until h)for(x in 0 until w){
            val u=(x-origin.x).toDouble()/unit;val v=(y-origin.y).toDouble()*2/unit
            val r=(v-u)*.5;val c=(v+u)*.5
            if(visible.any{abs(r-it.row)<=.5 && abs(c-it.col)<=.5})
                pixels[y*w+x]=if(x/3%2==0)0xB55124 else 0x8A5124
        }
        val points=cells.map{OverlayPoint(origin.x+(it.col-it.row)*unit,origin.y+((it.col+it.row)*unit*.5).roundToInt())}
        val field=VisibleWheatField(points,cells.maxOf{it.col}+1,cells.maxOf{it.row}+1,unit*2,unit,cells)
        return HarvestFrame(w,h,pixels) to field.bounds()
    }
    @Test fun allRotationsKeepExactlyFourCellsAndOnlyAdjacentRoutes(){
        for(cells in WheatFieldShape.tOrientations+WheatFieldShape.lOrientations){
            val (f,region)=scene(cells)
            val actual=requireNotNull(MappedWheatVision.locate(f,null,region,target.wheatShape)){"cells=$cells"}
            assertEquals(cells,actual.cells)
            assertEquals(4,actual.tileCount)
            for(i in actual.points.indices){
                val route=actual.sowRoute(i)
                assertEquals(actual.points.toSet(),route.toSet())
                assertTrue(route.zipWithNext().all{(a,b)->
                    val u=cells[actual.points.indexOf(a)];val v=cells[actual.points.indexOf(b)]
                    abs(u.row-v.row)+abs(u.col-v.col)==1
                })
                if(actual.shape==WheatFieldShape.T4){
                    assertTrue(actual.route(i).isEmpty())
                    val h=actual.harvestRoute(i)
                    assertEquals(actual.points.toSet(),h.toSet())
                    val repeated=h.groupingBy{it}.eachCount().filterValues{it>1}
                    assertEquals(1,repeated.size)
                    val central=actual.points[cells.indices.single{j->cells.count{k->abs(k.row-cells[j].row)+abs(k.col-cells[j].col)==1}==3}]
                    assertEquals(central,repeated.keys.single())
                }
            }
        }
    }
    @Test fun tNeedsPositiveMissingCornersAndMayNotFitARegularPlot(){
        val cells=WheatFieldShape.tCells
        val(f,region)=scene(cells)
        // Old signed L projection is ~25% wider than the actual new T.
        val old=region.copy(x=region.x-region.w/8,w=region.w+region.w/4)
        val actual=requireNotNull(MappedWheatVision.locate(f,null,old,target.wheatShape))
        assertEquals(WheatFieldShape.T4,actual.shape)
        val fit=LayoutFit(old.x+old.w*.5-target.x*(old.w/target.w),old.y+old.h*.5-target.y*(old.w/target.w),
            old.w/target.w,4,.01,true)
        val observed=WheatObservation(actual,List(4){WheatTile.EMPTY},WheatBedChoice(actual,true))
        assertSame(observed,WheatMapNavigator.targetBed(listOf(observed),target,fit))
        assertFalse(map.points.single{it.number==8}.acceptsShape(actual.shape))
        assertNull(MappedWheatVision.locate(scene(cells,missing=1).first,null,old,target.wheatShape))
        val extra=WheatCell(0,1)
        assertNull(MappedWheatVision.locate(scene(cells,extra=extra).first,null,old,target.wheatShape))
        assertNull(MappedWheatVision.locate(scene(cells,extra=WheatCell(3,0)).first,null,old,target.wheatShape))
        val blocked=ScanBox(actual.points[0].x-8,actual.points[0].y-8,17,17)
        assertNull(MappedWheatVision.locate(f,blocked,old,target.wheatShape))
        assertNull(MappedWheatVision.locate(f,null,region,WheatFieldShape.RECTANGLE))
    }
    @Test fun tReferenceNeverSilentlyChangesIntoAnL(){
        val(f,region)=scene(WheatFieldShape.tCells)
        val actual=requireNotNull(MappedWheatVision.locate(f,null,region,target.wheatShape))
        assertTrue(actual.stable(requireNotNull(MappedWheatVision.locate(f,null,region,actual.shape,actual))))
        val(l,_)=scene(WheatFieldShape.lCells)
        assertNull(MappedWheatVision.locate(l,null,region,actual.shape,actual))
    }
}
