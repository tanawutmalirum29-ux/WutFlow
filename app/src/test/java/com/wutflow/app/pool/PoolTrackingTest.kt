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
}
