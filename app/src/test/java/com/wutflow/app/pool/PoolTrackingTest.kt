package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

/** Numerical invariants. These tests are not camera accuracy measurements. */
class PoolTrackingTest {
    private fun read(x:Double,id:Int?=null)=Reading(id,V(x,.45),.025,if (id==null) .35 else .95)
    private fun table(vararg balls:Reading,ui:Indicators=Indicators())=
        Detection(Bounds(80,100,880,500),PoolPhysics.pockets,balls.toList(),ui)

    @Test fun ambiguousNumbersCannotBeInheritedOrCreateDuplicateTracks() {
        val tracks=PoolTracks()
        tracks.update(table(read(.4,4),read(.6,9)),0)
        val keys=tracks.keys
        val current=tracks.update(table(read(.56),read(.43)),80)
        assertEquals(keys.reversed(),tracks.keys)
        assertTrue(tracks.moved)
        assertTrue(current.known.isEmpty())
        val split=tracks.update(table(read(.45),read(.48),read(.54)),160)
        assertEquals(3,tracks.keys.distinct().size)
        assertTrue(tracks.incomplete)
        assertTrue(split.known.isEmpty())
        tracks.update(table(read(.45)),700)
        assertFalse(tracks.keys.single() in keys)
        tracks.update(table(read(.45,3)),770)
        assertNull(tracks.update(table(read(.45,11)),850).balls.single().number)
        val weak=read(.45,3).copy(confidence=.69)
        assertNull(tracks.update(table(weak),930).balls.single().number)
    }

    @Test fun oneMissingFrameKeepsMotionButBreaksScoringAndVelocity() {
        val tracker=PoolTracker("0.14.4",PoolCourse.baseline)
        var ms=0L
        fun feed(x:Double?):JSONObject? {
            ms+=80
            return tracker.observe(x?.let { table(read(it,0),read(1.4,8)) },ms,ms+1000,1000,600)
        }
        repeat(3) { feed(.4) }
        feed(.45)
        feed(null)
        assertTrue(tracker.moving)
        assertNull(tracker.latest)
        feed(.55)
        repeat(2) { feed(.55) }
        val record=requireNotNull(feed(.55))
        assertEquals("uncertain",record.getString("failed_cases"))
        assertFalse(record.has("endpoint_errors"))
        val path=record.getJSONArray("trajectories")
        assertFalse((0 until path.length()).any { path.getJSONArray(it).getInt(0)==240 })
    }

    @Test fun emptyTableKeepsShortLivedMatchesWithoutInventingNumbersOrBoxes() {
        val tracker=PoolTracker("0.14.4",PoolCourse.baseline)
        var ms=0L
        fun feed(vararg balls:Reading):List<Int> {
            ms+=80
            assertNull(tracker.observe(table(*balls),ms,ms+1000,1000,600))
            val frame=tracker.decision(20,null)
            assertFalse(frame.has("shot_id"))
            val keys=frame.getJSONArray("tracks")
            return (0 until keys.length()).map { keys.getInt(it) }
        }
        val key=feed(read(.4))
        repeat(2) { assertEquals(key,feed(read(.4))) }
        assertEquals(key,feed(read(.44)))
        assertTrue(tracker.moving)
        assertTrue(feed().isEmpty())
        assertTrue(requireNotNull(tracker.latest).balls.isEmpty())
        assertEquals(key,feed(read(.52)))
        assertTrue(tracker.moving)
        assertTrue(requireNotNull(tracker.latest).known.isEmpty())
        repeat(3) { feed(read(.52)) }
        assertFalse(tracker.moving)
    }

    @Test fun unknownMovingOutlineDoesNotCountAsAStop() {
        val tracker=PoolTracker("0.14.4",PoolCourse.baseline)
        var ms=100L
        fun feed(x:Double):JSONObject? {
            ms+=90
            return tracker.observe(table(read(.1,0),read(x)),ms,ms+1000,1000,600)
        }
        repeat(3) { feed(.3) }
        repeat(6) { assertNull(feed(.35+.04*it)) }
        assertTrue(tracker.moving)
        repeat(2) { feed(.55) }
        val shot=requireNotNull(feed(.55))
        assertEquals("uncertain",shot.getString("failed_cases"))
        assertEquals(0,shot.getJSONArray("potted").length())
    }

    @Test fun movingMeterAndUnexpectedDirectionDoNotSelectOrReplaceForecast() {
        val history=PullHistory()
        repeat(3) { history.accept(JSONObject().put("pull",.5).put("speed",.8).put("travel",.7)) }
        val tracker=PoolTracker("0.14.4",PoolCourse.baseline) { history }
        var ms=0L
        fun feed(x:Double,tip:Int):JSONObject? {
            ms+=80
            val ui=Indicators(aimAngle=0.0,meter=Bounds(10,tip,15,450))
            return tracker.observe(table(read(x,0),ui=ui),ms,ms+1000,1000,600)
        }
        repeat(3) { feed(.6,150) }
        feed(.6,300)
        feed(.55,380)
        feed(.49,380)
        repeat(2) { feed(.49,380) }
        val shot=requireNotNull(feed(.49,380))
        assertEquals(.5,shot.getJSONObject("stroke").getDouble("pull"),.0001)
        assertEquals(80,shot.getJSONObject("forecast").getInt("lead_ms"))
        assertTrue(shot.getJSONArray("endpoint_errors").getJSONArray(0).getDouble(1)>.4)
    }

    @Test fun contactsNeedThreeContinuousSamplesAndMotionTransfer() {
        fun evidence(samples:List<Pair<Double,Double>>,gap:Boolean=false):String {
            val contacts=PoolContacts()
            samples.forEachIndexed { i,(x,y) ->
                if (gap && i==2) contacts.gap()
                val balls=table(read(x,0),read(y,8)).known.associateBy { it.id }
                contacts.observe(i*80,balls,PoolPhysics.pockets,400)
            }
            return contacts.result().toString()
        }
        val impact=listOf(.35 to .5,.45 to .5,.45 to .56)
        assertEquals("[[80,0,0,8]]",evidence(impact))
        assertEquals("[]",evidence(impact,true))
        assertEquals("[]",evidence(impact.dropLast(1)+(.45 to .5)))
        assertEquals("[[80,1,0,0]]",evidence(listOf(.1 to .5,.03 to .5,.09 to .5)))
        assertEquals("[]",evidence(listOf(.2 to .5,.13 to .5,.19 to .5)))
    }

    @Test fun focusStopsAtFirstOutlineAndNeverAssignsAnUnknownNumber() {
        val ui=Indicators(aimAngle=0.0,cueAngle=90.0)
        val d=table(read(.2,0),read(1.6,11),read(.8),ui=ui)
        val f=requireNotNull(PoolFocus.direction(d))
        assertEquals("AIM",f.basis)
        assertEquals(2,f.target)
        assertEquals(.75,f.path.last().x,.0001)
        assertEquals(.775,requireNotNull(f.touch).x,.0001)
        assertTrue(d.balls[f.json().getInt("target_index")].number==null)
        assertNull(PoolFocus.direction(table(read(.5,0))))
        assertNull(PoolFocus.direction(table(read(.4,1),ui=ui)))
        val graze=table(read(.2,0),read(.8,4).copy(center=V(.8,.5)),ui=ui)
        assertEquals("UNCERTAIN",PoolFocus.direction(graze)?.end)
        assertNull(PoolFocus.direction(graze)?.target)
        val rail=requireNotNull(PoolFocus.direction(table(read(.2,0),ui=Indicators(cueAngle=270.0))))
        assertEquals("CUE",rail.basis)
        assertEquals("LIMIT",rail.end)
        assertEquals(.025,rail.path.last().y,.0001)
    }

    @Test fun focusUsesOnlyStationaryFramesAndTheActualFrozenTrajectory() {
        val tracker=PoolTracker("0.14.4",PoolCourse.baseline)
        var ms=0L
        fun next(x:Double) {
            ms+=80
            tracker.observe(table(read(x,0),read(.8,2),ui=Indicators(aimAngle=0.0)),ms,ms,1000,600)
        }
        repeat(2) { next(.3); assertNull(tracker.focus()) }
        next(.3)
        assertEquals("AIM",tracker.focus()?.basis)
        assertEquals(1,tracker.decision(1,null).getJSONObject("focus").getInt("target_index"))
        next(.4)
        assertNull(tracker.focus())
        assertFalse(tracker.decision(1,null).has("focus"))
        val d=table(read(.4,0),read(.8,3),ui=Indicators(aimAngle=0.0,pull=.5))
        fun plan(speed:Double)=requireNotNull(PoolForecast.make(d,PoolCourse.baseline,MeasuredLaunch(speed,3))).focus
        val slow=plan(.1)
        assertEquals("PLAN",slow.basis)
        assertEquals("STOP",slow.end)
        assertTrue(slow.path.last().x<.45)
        assertNull(slow.target)
        val fast=plan(1.0)
        assertEquals("BALL",fast.end)
        assertEquals(1,fast.target)
        assertEquals(.75,fast.path.last().x,.003)
        assertTrue(fast.path.size in 2..9)
    }

    @Test fun lastAimCannotCrossAGapOrBeReplacedByAMovingImage() {
        val keep=FocusHistory()
        val d=table(read(.3,0),ui=Indicators(aimAngle=0.0))
        fun sample(ms:Long)=FocusFrame(Pixels(1,1,intArrayOf(0)),d,PoolFocus.direction(d),ms,ms)
        val still=sample(100)
        keep.update(still,false)
        keep.update(sample(200).copy(focus=null),true)
        assertSame(still,keep.before)
        assertNull(keep.current?.focus)
        keep.update(sample(300),false)
        keep.update(null,false)
        keep.update(sample(400),true)
        assertNull(keep.before)
        keep.update(sample(500),false)
        keep.update(sample(900),true)
        assertNull(keep.before)
        keep.update(sample(1000),false)
        keep.pause()
        keep.update(sample(1100),true)
        assertNull(keep.before)
        keep.reset()
        assertNull(keep.current)
    }

    @Test fun frozenPlanIncludesSecondaryAnonymousMotionWithoutInventingLabels() {
        val d=table(read(.3,0),read(.7),read(1.1),ui=Indicators(aimAngle=0.0,pull=.5))
        val prediction=requireNotNull(PoolForecast.make(d,Model("1.0.2",Coefficients()),MeasuredLaunch(1.4,8)))
        val result=prediction.json(90)
        val plan=result.getJSONObject("motion")
        assertEquals(1,plan.getInt("target_index"))
        val paths=plan.getJSONArray("paths")
        val starts=(0 until paths.length()).map { paths.getJSONArray(it) }.associateBy { it.getInt(0) }
        assertEquals(setOf(0,1,2),starts.keys)
        assertEquals(.55,starts.getValue(2).getJSONArray(1).getDouble(0),1e-6)
        assertFalse(result.has("first_hit"))
        assertEquals(1,result.getJSONArray("end").length())
        assertFalse(prediction.json(0).has("motion"))
        val item=JSONObject().put("forecast",result).put("observations",PoolData.detection(d,960,600))
            .put("potted",org.json.JSONArray())
        assertTrue(PoolForecast.describe(item).contains("ลูกจาก 55%, 45%"))
    }

    @Test fun partialBoardCanDescribeOneContinuousCueWithoutWritingTrainingLabels() {
        val before=table(read(.3,0),read(1.7),ui=Indicators(aimAngle=0.0,pull=.5))
        val f=requireNotNull(PoolForecast.make(before,Model("1.0.2",Coefficients()),MeasuredLaunch(.5,4))).json(90)
        val at=f.getJSONArray("end").getJSONArray(0).getDouble(1)*2
        val stroke=JSONObject().put("cue_continuous",true).put("samples",5)
        val item=JSONObject().put("forecast",f).put("observations",PoolData.detection(before,960,600))
            .put("potted",org.json.JSONArray()).put("stroke",stroke).put("usable",false)
        fun describe(vararg readings:Reading):String {
            item.put("actual_results",PoolData.detection(table(*readings),960,600))
            val saved=item.toString()
            return PoolForecast.describe(item).also { assertEquals(saved,item.toString()) }
        }
        val cue=read(at+.12,0)
        val report=describe(cue,read(1.7))
        assertTrue(report.contains("เทียบเฉพาะลูกขาว"))
        assertTrue(report.contains("ห่าง %.3f".format(.12)))
        assertFalse(describe(read(1.7)).contains("ห่าง"))
        assertFalse(describe(cue.copy(confidence=.5)).contains("ห่าง"))
        assertFalse(describe(cue,cue).contains("ห่าง"))
        f.put("potted",org.json.JSONArray(listOf(0)))
        assertFalse(describe(cue).contains("ห่าง"))
        f.put("potted",org.json.JSONArray())
        stroke.remove("cue_continuous")
        assertFalse(describe(cue).contains("ห่าง"))
    }
}
