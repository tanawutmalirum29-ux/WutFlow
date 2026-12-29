package com.wutflow.app
import org.junit.Assert.*
import org.junit.Test

class PostActionViewTest {
    private val field=VisibleWheatField(List(12){i->OverlayPoint(310+(i%4-i/4)*30,150+(i%4+i/4)*15)},4,3,60,30)
    @Test fun matchingBackgroundOutsideToolAndChangedBedRegistersShift(){
        val w=640;val h=360;val dx=-36;val dy=18
        val random=java.util.Random(6129)
        val orig=IntArray(w*h){random.nextInt(0xffffff)}
        val old=HarvestFrame(w,h,orig)
        val oldTool=ScanBox(145,65,120,130)
        val panel=ScanBox(220,240,280,55)
        val now=HarvestFrame(w,h,IntArray(w*h){i->
            val x=i%w-dx;val y=i/w-dy
            if(x in 0 until w && y in 0 until h)orig[y*w+x] else 0x6baa39
        })
        for(y in oldTool.y until oldTool.bottom)for(x in oldTool.x until oldTool.right)old.rgb[y*w+x]=0xffee77
        for(y in panel.y until panel.bottom)for(x in panel.x until panel.right)now.rgb[y*w+x]=0x146acd
        val shifted=field.translated(dx,dy).bounds()
        for(y in shifted.y until shifted.bottom)for(x in shifted.x until shifted.right)now.rgb[y*w+x]=0xaa571c
        assertTrue(ScreenCameraMotion.registeredOutsideRegions(old,now,listOf(oldTool,field.bounds()),
            listOf(panel,shifted),ScreenPan(dx,dy,.9),0))
        assertFalse(ScreenCameraMotion.registeredOutsideRegions(old,now,listOf(oldTool,field.bounds()),
            listOf(panel,shifted),ScreenPan(dx+56,dy,.9),0))
    }
    @Test fun unclearHarvestRemainsPendingAndDoesNotAdvance(){
        val p=PlotPlan("field-01","g",Rotation(listOf(Crop.WHEAT,Crop.CORN)),enabled=true)
            .growing(2000,1000).copy(phase=PlotPhase.HARVESTING)
        val next=p.awaitHarvestCheck(5000)
        assertEquals(PlotPhase.HARVESTING,next.phase)
        assertEquals(Crop.WHEAT.inField,next.current)
        assertEquals(0,next.index)
        assertTrue(next.active)
        assertEquals(10_000L,next.wake)
    }
}
