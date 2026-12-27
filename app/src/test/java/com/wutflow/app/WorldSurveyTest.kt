package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class WorldSurveyTest {
    private val cell = FarmCell(0,0)
    private val grid = FieldGrid(CalibrationQuad(listOf(
        CalibrationPoint(500000,440000),CalibrationPoint(562500,500000),
        CalibrationPoint(500000,560000),CalibrationPoint(437500,500000))))
    private val plan = FarmPlan(grid,16.0/9)
    private val steady = FarmReading(FarmPose(),null,null,true,24,false)
    private fun texture(color: (Int,Int)->Int) = HarvestFrame(640,360,
        IntArray(640*360) { color(it%640,it/640) })
    private val gold = texture { x,y -> if ((x+y)%5<2) 0xfcc832 else 0xd89a26 }
    private val dirt = texture { x,_ -> if ((x/4)%2==0) 0xd07936 else 0x943e15 }
    private val leaves = texture { x,y -> if ((x+y)%5<2) 0x44c238 else 0x943e15 }
    private val blank = texture { _,_ -> 0x91b642 }
    private fun WorldSurvey.read(now: Long,frame: HarvestFrame=gold,reading: FarmReading=steady,
                                 mask: FrameMask?=null, map: FarmPlan=plan) =
        requireNotNull(observe(map,reading,frame,mask,now,emptyList()))

    @Test fun requiresRepeatedDirectEvidenceAndNeverPromotesOnClock() {
        val s=WorldSurvey(SurveySnapshot())
        assertEquals(1,s.read(1,dirt).unknown)
        assertEquals(WheatVisualState.EMPTY,s.read(2,dirt).current[cell]?.state)
        assertEquals(1,s.read(3,leaves).unknown)
        val crop=s.read(4,leaves).current.getValue(cell)
        assertEquals(WheatVisualState.GROWING,crop.state)
        assertEquals(120004L,crop.expectedAt)
        val expired=s.read(130000,blank)
        assertEquals(1,expired.unknown)
        assertEquals(crop,expired.memory.crops[cell])
        assertEquals(1,s.read(130001).unknown)
        val ripe=s.read(130002)
        assertEquals(1,ripe.count(WheatVisualState.READY))
        assertNull(ripe.current[cell]?.expectedAt)
        assertTrue(ripe.summary(true).contains("สุก 1"))
        assertEquals(1,s.read(150000).unknown)
    }

    @Test fun onePassAcrossMixedCellsAtDifferentZooms() {
        val farm=plan.copy(field=grid.copy(left=-2,right=1))
        val expected=mapOf(-2 to WheatVisualState.READY,-1 to WheatVisualState.EMPTY,0 to WheatVisualState.GROWING)
        for (scale in listOf(.9,1.0,1.1)) {
            val pose=FarmPose(.5-.5*scale,.5-.5*scale,scale)
            val frame=texture { x,y ->
                val col=farm.cellAt(CalibrationPoint(x*1000000/640,y*1000000/360),pose).col
                val source=when(col) { -2->gold; -1->dirt; 0->leaves; else->blank }
                source.rgb[y*640+x]
            }
            val s=WorldSurvey(SurveySnapshot())
            s.read(1,frame,steady.copy(pose=pose,anchors=2),map=farm)
            val obs=s.read(2,frame,steady.copy(pose=pose,anchors=2),map=farm)
            assertEquals(expected,obs.current.entries.associate { it.key.col to it.value.state })
            assertEquals(1,obs.unknown)
            assertEquals(4,obs.unknown+obs.current.size+obs.outside.size+obs.obscured.size)
        }
    }

    @Test fun lostMaskedAndOutsideViewsDoNotEraseOrPublishHistoryAsLive() {
        val s=WorldSurvey(SurveySnapshot())
        s.read(1)
        val before=s.read(2).memory
        val covered=s.read(3,mask=FrameMask(290,146,309,181))
        assertTrue(cell in covered.obscured)
        assertTrue(covered.current.isEmpty())
        val away=s.read(4,reading=steady.copy(pose=FarmPose(x=1.0)))
        assertTrue(cell in away.outside)
        assertTrue(away.current.isEmpty())
        assertEquals(before.crops,away.memory.crops)
        assertTrue(away.memory.explored.containsAll(before.explored))
        for (bad in listOf(steady.copy(stable=false),steady.copy(blocked=true),steady.copy(pose=null),
            steady.copy(level=CalibrationLevel.PENDING),steady.copy(frozen=true),steady.copy(fitCells=.101),
            steady.copy(level=CalibrationLevel.CONFLICT),steady.copy(pose=FarmPose(scale=1.04)))) {
            assertNull(s.observe(plan,bad,dirt,null,5,emptyList()))
        }
        assertTrue(s.read(6).current.isEmpty())
        assertEquals(1,s.read(7).memory.crops.size)
        val restarted=WorldSurvey(SurveyCodec.decode(SurveyCodec.encode(before)))
        assertEquals(1,restarted.read(8).unknown)
    }

    @Test fun idsOrientationCoverageAndSparseKeysSurviveRoundTrip() {
        val board=FarmObject(Place.HOUSE,rotation=3)
        val farm=requireNotNull(plan.put(cell,board))
        val loaded=requireNotNull(FarmPlan.decode(farm.encode()))
        assertEquals(board,loaded.places[cell])
        assertFalse(cell in loaded.wheatCells)
        val moved=requireNotNull(loaded.put(cell,null)?.put(FarmCell(2,1),board.copy(rotation=1)))
        assertEquals(board.uid,moved.places.values.single().uid)
        val withPlot=requireNotNull(moved.put(FarmCell(10,-2),FarmObject(Place.PLOT,2,2)))
        assertEquals(5,withPlot.wheatCells.size)
        val points=List(30) { n -> Feature(n+30,n+50,IntArray(25) { it+5 }) }
        val key=SceneKey(FarmPose(-.1,.2,1.1),Scene(640,360,points))
        val snap=SurveySnapshot(setOf(cell),mapOf(cell to CropRecord(WheatVisualState.GROWING,101,95,120101)),
            mapOf(board.uid to ObjectVisit(88,94,true)),listOf(key))
        val bytes=SurveyCodec.encode(snap)
        val stored=SurveyCodec.decode(bytes)
        assertEquals(snap.copy(keys=emptyList()),stored.copy(keys=emptyList()))
        assertArrayEquals(key.bytes(),stored.keys.single().bytes())
        assertTrue(SurveyCodec.restrict(farm,stored).crops.isEmpty())
        assertTrue(SurveyCodec.restrict(plan,stored).visits.isEmpty())
        assertTrue(runCatching { SurveyCodec.decode(bytes.copyOf(bytes.size-1)) }.isFailure)
    }

    @Test fun boardSampleKeepsOnlyTheRailsAndBase() {
        val board=BoardFrame(.5,.4,.12,.29)
        val state=steady.copy(reference=board,visible=board,boardMatched=true)
        val sample=requireNotNull(RailSample.capture(plan,state,gold,null))
        val copy=SurveyCodec.decode(SurveyCodec.encode(SurveySnapshot(rails=sample)))
        assertEquals(sample,copy.rails)
        assertEquals(4*RailSample.LENGTH,sample.rgb.size)
        assertNull(RailSample.capture(plan,state,gold,FrameMask(0,0,640,360)))
        assertNull(RailSample.capture(plan,state.copy(boardMatched=false),gold,null))
    }

    @Test fun rejectLoadingScreenAndMeasureIndependentZoomAndPosition() {
        assertTrue(FarmScreen.obscured(blank,null))
        assertTrue(FarmScreen.obscured(texture { _,_ -> 0x130808 },null))
        assertTrue(FarmScreen.obscured(texture { _,_ -> 0xfff8e1 },null))
        assertFalse(FarmScreen.obscured(leaves,null))
        assertTrue(MapCheck.agrees(plan,FarmPose(),FarmPose(x=.0001)))
        assertFalse(MapCheck.agrees(plan,FarmPose(),FarmPose(x=.01)))
        assertFalse(MapCheck.agrees(plan,FarmPose(),FarmPose(scale=1.03)))
        assertFalse(steady.copy(pose=FarmPose(scale=1.021)).zoomOK)
        assertTrue(steady.copy(pose=FarmPose(scale=1.021),anchors=2).scaleSafe)
        val times=FrameTimes()
        times.record(1000,20,false)
        times.record(1100,10,true)
        times.record(1300,15,false)
        times.record(2000,16,true)
        assertEquals(120L,times.firstFix)
        assertEquals(700L,times.recovered)
        assertTrue(times.report().contains("p95 20"))
    }
}
