package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class CameraLawnTest {
    private val green = 0x72b61d
    private val road = 0xc56b2c
    private fun frame(color: Int = green) = HarvestFrame(1024,576,IntArray(1024*576){color})
    private fun paint(f: HarvestFrame, b: ScanBox, color: Int) {
        for (y in b.y until b.bottom) f.rgb.fill(color, y*f.w+b.x, y*f.w+b.right)
    }
    private val old = Pinch(listOf(OverlayPoint(368,276),OverlayPoint(414,276)),
        listOf(OverlayPoint(656,276),OverlayPoint(610,276)),false)

    @Test fun narrowLawnBesidePensWorksInBothDirectionsWithoutTouchingEitherPen() {
        val f=frame(road)
        val pens=listOf(ScanBox(460,124,380,311),ScanBox(660,210,363,322))
        val w=ScanBox(0,0,130,130)
        paint(f,ScanBox(188,108,180,32),green)
        val guard=FarmMoveGuard()
        assertFalse(guard.stillClear(f,w,old))
        for (enlarge in listOf(true,false)) {
            val g=FarmCamera.pinch(f,w,pens,enlarge)!!
            assertTrue(guard.stillClear(f,w,g))
            for ((a,b) in listOf(g.first,g.second)) {
                assertTrue(a.y in 120..127 && b.y in 120..127)
                assertTrue(a.x in 200..355 && b.x in 200..355)
                assertNotEquals(a,b)
            }
            assertEquals(enlarge,g.second.last().x>g.second.first().x)
        }
    }

    @Test fun noBridgeRequiredButBothEntireSweepsAndMarginsMustBeGrass() {
        val f=frame(road)
        val left=ScanBox(350,258,84,38)
        val right=ScanBox(592,258,84,38)
        paint(f,left,green)
        assertNull(FarmCamera.pinch(f,null,emptyList(),false))
        paint(f,right,green)
        val middle=ScanBox(442,221,130,110)
        assertEquals(old,FarmCamera.pinch(f,null,listOf(middle),false))
        val guard=FarmMoveGuard()
        assertFalse(guard.stillClear(f,ScanBox(390,260,10,20),old))
        assertNull(FarmCamera.pinch(f,null,listOf(left),false))
        for (p in listOf(OverlayPoint(390,276),OverlayPoint(631,287))) {
            val i=p.y*f.w+p.x
            f.rgb[i]=road
            assertFalse(guard.stillClear(f,null,old))
            f.rgb[i]=green
        }
    }

    @Test fun projectedHintIsRecheckedAfterCameraShiftAndReplacedWhenBlocked() {
        val f=frame()
        val memory=CameraLawn.Memory()
        val pose=LayoutFit(400.0,100.0,100.0,3,.02,true)
        val a=FarmCamera.pinch(f,null,emptyList(),false,fit=pose,memory=memory)!!
        val next=pose.moved(110,42)
        val b=FarmCamera.pinch(f,null,emptyList(),false,fit=next,memory=memory)!!
        assertEquals(a.first.first().x+110,b.first.first().x)
        assertEquals(a.second.first().y+42,b.second.first().y)
        val blocked=ScanBox(436,260,380,106)
        paint(f,blocked,road)
        val c=FarmCamera.pinch(f,null,listOf(blocked),false,fit=next,memory=memory)!!
        assertTrue(CameraLawn(f,listOf(blocked)).clear(c))
        assertFalse(CameraLawn(f,emptyList()).clear(b))
        assertNotEquals(b,c)
        assertNull(FarmCamera.pinch(frame(road),null,emptyList(),false,fit=next,memory=memory))
    }

    @Test fun greenPlantTextureIsNotLawnAndNoSafePairDoesNotRepeat() {
        val f=HarvestFrame(1024,576,IntArray(1024*576){if(it%2==0)0x60932a else 0x85d92d})
        assertNull(FarmCamera.pinch(f,null,emptyList(),true))
        val t=FarmLayoutTemplate.starter
        val search=WheatSearch(t,t.points.single { it.number==1 })
        val farm=HarvestFrame(1024,576,IntArray(1024*576){i ->
            if ((i%1024/21 + i/1024/19)%2==0) 0x8e5a25 else 0xe7c264
        })
        fun read()=search.observe(farm,null,emptyList(),emptyList(),null){emptyList()}
        repeat(2) { assertEquals(WheatMapNavigator.Step.Inspect,read().step) }
        val done=read()
        assertEquals("NO_SAFE_PINCH",done.recoveryReason)
        assertEquals(WheatSearch.Status.LIMIT,done.status)
    }

    @Test fun texturedRoadAllowsRecoveryWithoutMistakingSolidColorForFarm() {
        // Unit fixture: an explicitly textured road with no lawn. Real
        // decoded frames from the reported clip are replayed separately.
        val f=frame(road)
        for(y in 110 until 450) for(x in 140 until 890) {
            val shift=(x*3+y*7)%17-8
            f.rgb[y*f.w+x]=((197+shift) shl 16) or ((109+shift/2) shl 8) or 44
        }
        val guard=FarmMoveGuard()
        assertNull(FarmCamera.pinch(frame(road),null,emptyList(),false))
        for(enlarge in listOf(false,true)){
            val g=FarmCamera.pinch(f,null,emptyList(),enlarge)!!
            assertTrue(g.terrain)
            assertTrue(guard.stillClear(f,null,g))
            val a=g.first.first()
            assertFalse(guard.stillClear(f,ScanBox(a.x-10,a.y-10,21,21),g))
            assertFalse(guard.stillClear(frame(road),null,g))
            assertEquals(enlarge,g.second.last().x>g.second.first().x)
        }
        val fullMask=ScanBox(130,80,780,420)
        assertNull(FarmCamera.pinch(f,fullMask,emptyList(),false))
        val drag=WheatMapNavigator.cameraDrag(f,null,emptyList(),emptyList(),emptyList(),emptyList(),120.0,-90.0)
        assertNotNull(drag)
        assertTrue(CameraLawn(f,emptyList()).clearTerrain(drag!![0].x,drag[0].y))
        assertNull(WheatMapNavigator.cameraDrag(f,fullMask,emptyList(),emptyList(),emptyList(),emptyList(),120.0,-90.0))
    }

    @Test fun liftedObjectIsDetectedBeforeFollowUpAndRedPlacementEvenAtStartup() {
        val guard=FarmMoveGuard()
        val coop=ScanBox(507,219,220,148)
        val normal=frame()
        paint(normal,coop,0xb38a3a)
        val glowing=frame()
        paint(glowing,coop,0xdbac52)
        val red=frame()
        paint(red,coop,0xa50400)
        assertNull(guard.observe(normal,null))
        guard.afterZoom()
        assertNull(guard.observe(glowing,null))
        assertEquals(FarmMoveGuard.Stop.PULSING_OBJECT,guard.observe(normal,null))
        assertEquals(FarmMoveGuard.Stop.RED_PLACEMENT,FarmMoveGuard().observe(red,null))
        assertNull(FarmMoveGuard().observe(red,coop))
        guard.afterZoom()
        assertNull(guard.observe(frame(),null))
        assertNull(guard.observe(frame(0x98d438),null))
        val badge=frame()
        paint(badge,ScanBox(550,304,46,32),0xd70600)
        assertNull(guard.observe(badge,null))
    }
}
