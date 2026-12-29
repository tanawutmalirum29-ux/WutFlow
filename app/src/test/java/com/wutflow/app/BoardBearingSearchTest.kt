package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class BoardBearingSearchTest {
    private val t = FarmLayoutTemplate.starter.let {
        it.copy(points=it.points+LayoutPoint("order-board",OrderBoardEvidence.ID,"ป้ายคำสั่งซื้อ",-.64,-1.16,.69,.86))
    }
    private val target = t.points.single { it.number==2 }
    private val board = ScanBox(256,88,82,111,ScanHint.BOARD,OrderBoardEvidence.ID)
    private val mark = ScanMatch(board,Identity(OrderBoardEvidence.ID,"ป้ายคำสั่งซื้อ","Order board","building",Place.MACHINE),.909)
    private fun scene(truck:Boolean=false, showBoard:Boolean=true):HarvestFrame {
        val w=640;val h=360;val px=IntArray(w*h){0x72A93A}
        if(showBoard)for(x in 260 until 330){
            val top=128-(x-260)/2
            for(y in top until top+69)px[y*w+x]=when{
                x<264 || x>=326 || y<top+4 || y>=top+65 -> 0xF5AA1A
                (x-267)%20 in 1..11 && (y-top-8)%18 in 1..10 -> 0xF6F0D2
                else -> 0xB89476
            }
        }
        if(truck)for(y in 205 until 264)for(x in 258 until 360)
            px[y*w+x]=if(x<315)0xBE9A68 else 0x086BBA
        return HarvestFrame(w,h,px)
    }
    @Test fun loneVerifiedBoardTakesBearingBeforeZoomAndNeverSelectsABed(){
        for(truck in listOf(false,true)){
            val f=scene(truck)
            assertTrue(OrderBoardEvidence.visible(f,board))
            val search=WheatSearch(t,target)
            fun read()=search.observe(f,null,listOf(mark),emptyList(),null){emptyList()}
            assertEquals(WheatMapNavigator.Step.Inspect,read().step)
            val r=read()
            assertEquals(WheatSearch.Status.SEARCH_PAN,r.status)
            assertEquals(1,r.anchors)
            assertNull(r.selected)
            val nav=r.step as WheatMapNavigator.Step.Pan
            val (a,b)=nav.points
            assertTrue(nav.searching)
            assertTrue("Finger northeast, camera southwest",b.x>a.x && b.y<a.y)
            assertTrue(CameraPanSafety.grass(f,null,listOf(board),a.x,a.y))
            assertTrue(CameraGoal.of(f,target,requireNotNull(FarmCamera.bearing(t,listOf(mark),f))
                .moved(b.x-a.x,b.y-a.y)).remaining < requireNotNull(r.goal).remaining)
            assertNull(WheatMapNavigator.readyFit(t,listOf(mark),f))
            repeat(4){assertEquals(WheatSearch.Status.CHECK_PAN,read().status)}
        }
    }
    @Test fun truckOnlyClippedAmbiguousOrMaskedBoardCannotPrioritizeTravel(){
        val f=scene()
        val goal=CameraGoal.of(f,target,requireNotNull(FarmCamera.bearing(t,listOf(mark),f)))
        fun reliable(hits:List<ScanMatch>,image:HarvestFrame=f,mask:ScanBox?=null) =
            FarmCamera.reliableBoardDirection(t,hits,image,mask,target,goal)
        assertTrue(reliable(listOf(mark)))
        assertFalse(reliable(listOf(mark),scene(true,false)))
        assertFalse(reliable(listOf(mark.copy(score=.899))))
        assertFalse(reliable(listOf(mark.copy(box=board.copy(hint=ScanHint.LAYOUT)))))
        assertFalse(reliable(listOf(mark.copy(box=board.copy(x=0)))))
        assertFalse(reliable(listOf(mark),mask=board))
        assertFalse(reliable(listOf(mark,mark.copy(box=board.copy(x=100)))))
        val center=target.copy(x=-.64+(f.w*.5-(board.x+board.w*.5))/120,
            y=-1.16+(f.h*.48-(board.y+board.h*.5))/120)
        assertFalse(FarmCamera.reliableBoardDirection(t,listOf(mark),f,null,center,
            CameraGoal.of(f,center,requireNotNull(FarmCamera.bearing(t,listOf(mark),f)))))
        val mask=ScanBox(0,0,f.w,f.h)
        val search=WheatSearch(t,target)
        repeat(5){assertEquals(WheatMapNavigator.Step.Inspect,
            search.observe(f,mask,listOf(mark),emptyList(),null){emptyList()}.step)}
    }
    @Test fun boardMustBeSeenOnTwoConsecutiveAgreeingFrames(){
        val f=scene()
        val search=WheatSearch(t,target)
        fun read(m:List<ScanMatch>)=search.observe(f,null,m,emptyList(),null){emptyList()}
        assertEquals(WheatMapNavigator.Step.Inspect,read(listOf(mark)).step)
        assertEquals(WheatMapNavigator.Step.Inspect,read(emptyList()).step)
        assertEquals(WheatMapNavigator.Step.Inspect,read(listOf(mark)).step)
        assertEquals(WheatSearch.Status.SEARCH_PAN,read(listOf(mark)).status)
    }
}
