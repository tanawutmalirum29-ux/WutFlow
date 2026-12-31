package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class PoolStrokeTest {
    // Draw the left control outside the cloth. The white tip travels down
    // while the lower endpoint remains fixed. No power metadata is supplied.
    private fun scene(x:Double,pull:Double?,h:Int=320,duplicate:Boolean=false):Pixels {
        val balls=mutableListOf(Ball(0,V(x,.45)),Ball(2,V(1.8,.76)))
        if (duplicate) balls.add(Ball(2,V(1.6,.72)))
        val board=PracticeTable.render(balls,h)
        val extra=h/2
        val w=board.w+extra
        val rgb=IntArray(w*board.h){0x1c273e}
        repeat(board.h) { y -> board.rgb.copyInto(rgb,y*w+extra,y*board.w,(y+1)*board.w) }
        if (pull!=null) {
            val tip=(h*(.25+.75*pull)).roundToInt()
            for (y in tip-4..h) for (i in h/3..h/3+h/50) {
                rgb[y*w+i]=when {
                    y<=tip -> 0xffffff
                    y<tip+h/35 -> 0x070503
                    else -> 0xe9a853
                }
            }
        }
        return Pixels(w,board.h,rgb)
    }

    @Test fun widerStuddedRailCannotHideTheShaftOrReplaceAMissingGauge() {
        for (height in listOf(224,320,432)) for (pull in listOf(null,0.0,.48,.75)) {
            val image=scene(.45,pull,height)
            val board=requireNotNull(PoolVision.detect(image))
            val expected=board.ui.meter
            if (pull==null) assertNull(expected) else assertNotNull(expected)
            val b=board.table
            // White studs over gold along the rim and at the bottom of
            // the scan. Both groups are wider than the control itself.
            fun trim(offset:Double,top:Double,end:Double) {
                val x=b.l-(b.h*offset).roundToInt()
                val y=b.t+(b.h*top).roundToInt()
                for (v in y..b.t+(b.h*end).roundToInt()) for (u in x..x+b.h/32)
                    image.rgb[v*image.w+u]=if (v<y+3) 0xffffff else 0xf1b52a
            }
            trim(.16,.90,1.0)
            trim(.095,.47,.80)
            val d=requireNotNull(PoolVision.detect(image))
            assertEquals(expected,d.ui.meter)
            assertNull(PoolGauge().read(image,d,100))
        }
    }

    @Test fun diagonalCueBelowTheGaugeCannotExtendItsShaft() {
        for (h in listOf(224,320,432)) {
            val f=scene(.45,0.0,h)
            val rest=requireNotNull(PoolVision.detect(f)?.ui?.meter)
            for (x in 0 until h/2) for (dy in 0..3) {
                val y=rest.b+h/12+(h/3-x)/5+dy
                if (y<f.h) f.rgb[y*f.w+x]=0xe9a853
            }
            assertEquals(rest,PoolVision.detect(f)?.ui?.meter)
        }
    }

    @Test fun oppositePullsUseIndependentEvidenceAndLegacyRowsStillWork() {
        val history=PullHistory()
        fun sample(p:Double,v:Double)=JSONObject().put("pull",p).put("travel",.7).put("speed",v)
        repeat(3) { history.accept(sample(.45878,1.45)) }
        assertNull(history.launch(.54514))
        val legacy=JSONObject(history.data.toString())
        legacy.getJSONObject("5").remove("fine")
        assertEquals(1.45,requireNotNull(PullHistory(legacy).launch(.46)).speed,1e-8)
        repeat(2) { history.accept(sample(.54514,1.75)) }
        assertNull(history.launch(.54514))
        history.accept(sample(.54514,1.75))
        val saved=PullHistory(JSONObject(history.data.toString()))
        assertEquals(MeasuredLaunch(1.45,3),saved.launch(.46))
        assertEquals(MeasuredLaunch(1.75,3),saved.launch(.54))
    }

    @Test fun readMovingTipInFullFramesAndLinkItToPostReleaseSpeed() {
        for (size in listOf(224,320,432)) for (pull in listOf(.18,.42,.75)) {
            val tracker=PoolTracker("0.14.0",PoolCourse.baseline)
            var pos=.4
            var time=500L
            fun feed(p:Double?,distance:Double=0.0):JSONObject? {
                pos+=distance
                time+=80
                return tracker.feed(scene(pos,p,size),time,5000+time)
            }
            repeat(3) { feed(0.0) }
            feed(pull/2)
            feed(pull)
            val d=requireNotNull(tracker.latest)
            assertEquals(pull,requireNotNull(d.ui.pull),.025)
            assertNull(d.ui.power)
            feed(null,.04)
            feed(null,.08)
            feed(null,.06)
            repeat(2) { feed(null) }
            val shot=requireNotNull(feed(null))
            val stroke=shot.getJSONObject("stroke")
            assertEquals(pull,stroke.getDouble("pull"),.025)
            assertEquals(1.0,stroke.getDouble("speed"),.07)
            assertEquals(.18,stroke.getDouble("travel"),.012)
            assertFalse(shot.getBoolean("usable"))
            assertFalse(shot.has("screenshots"))
        }
    }

    @Test fun unlabelledDistantBallDoesNotInvalidateTheCueOrConfirmAPot() {
        val tracker=PoolTracker("0.14.0",PoolCourse.baseline)
        var ms=100L
        fun feed(x:Double,pull:Double?=null):JSONObject? {
            ms+=80
            return tracker.feed(scene(x,pull,duplicate=true),ms,ms+5000)
        }
        repeat(3) { feed(.4,0.0) }
        feed(.4,.51)
        feed(.44)
        feed(.52)
        feed(.58)
        repeat(2) { feed(.58) }
        val shot=requireNotNull(feed(.58))
        val stroke=shot.getJSONObject("stroke")
        assertTrue(stroke.getBoolean("cue_continuous"))
        assertEquals(.51,stroke.getDouble("pull"),.02)
        assertEquals(1.0,stroke.getDouble("speed"),.07)
        assertEquals("uncertain",shot.getString("failed_cases"))
        assertEquals(0,shot.getJSONArray("potted").length())
        assertFalse(shot.getBoolean("usable"))
    }

    @Test fun twoVisibleSlotEdgesAllowAnAlreadyDrawnTip() {
        val f=scene(.4,.34,320)
        for (j in 80..320) for (i in 101..118) {
            if (i !in 106..112) f.rgb[j*f.w+i]=if (j<190) 0xc49814 else 0xbe4b11
        }
        val ui=requireNotNull(PoolVision.detect(f)).ui
        assertEquals(.34,requireNotNull(ui.pull),.02)
        assertNull(ui.power)
    }

    @Test fun singlePoseOcclusionStaleAndDiscontinuousTracksAreNotCalibration() {
        val meter=PullMeter()
        fun read(p:Double?,ms:Long)=meter.measure(requireNotNull(PoolVision.detect(scene(.45,p))),ms)
        repeat(4) { assertNull(read(.35,100L*it).ui.pull) }
        read(0.0,400)
        read(0.0,500)
        assertNull(read(null,600).ui.pull)
        assertNotNull(read(.48,700).ui.pull)
        assertNull(meter.release(1500,V(.45,.45),V(.51,.45)))
        val motion=CueMotion(.4,V(.2,.3))
        motion.point(80,V(.25,.3),true)
        motion.point(160,V(.35,.3),true)
        motion.point(240,null,true)
        motion.point(320,V(.45,.3),true)
        assertFalse(motion.result(true).has("speed"))
        assertFalse(motion.result(false).has("travel"))
    }

    @Test fun screenPredictionUsesOnlyEarlierShotsAndKeepsMeasuredResultsSeparate() {
        val stats=PullHistory()
        val previous=JSONObject().put("pull",.51).put("speed",.8).put("travel",.67).put("drag",.5)
        val tracker=PoolTracker("0.14.0",PoolCourse.baseline) { stats }
        var time=0L
        fun feed(x:Double,pull:Double?=null):JSONObject? {
            time+=80
            val f=scene(x,pull)
            if (pull!=null) {
                val cx=200+(320*x).roundToInt()
                for (i in cx+12..cx+90) f.rgb[184*f.w+i]=0xffffff
            }
            return tracker.feed(f,time,5000+time)
        }
        repeat(2) { stats.accept(previous) }
        repeat(3) { feed(.4,0.0) }
        feed(.4,.51)
        assertTrue(tracker.status,tracker.status.contains("รอสอบเทียบ"))
        stats.accept(previous)
        feed(.4,.51)
        assertTrue(tracker.status,tracker.status.contains("คำทาย"))
        // Inject a conflicting speed *after* the stationary prediction.
        stats.accept(JSONObject(previous.toString()).put("speed",4.0))
        assertNull(stats.launch(.51))
        feed(.44)
        feed(.52)
        feed(.58)
        repeat(2) { feed(.58) }
        val item=requireNotNull(feed(.58))
        val forecast=item.getJSONObject("forecast")
        assertEquals(80,forecast.getInt("lead_ms"))
        assertEquals(3,forecast.getInt("samples"))
        assertEquals(.8,forecast.getDouble("speed"),.0001)
        assertEquals(.5,forecast.getDouble("drag"),.0001)
        val cue=forecast.getJSONArray("end").let { rows ->
            (0 until rows.length()).map { rows.getJSONArray(it) }.single { it.getInt(0)==0 }
        }
        assertEquals(1.04,cue.getDouble(1)*2,.02)
        assertEquals(1.0,item.getJSONObject("stroke").getDouble("speed"),.07)
        assertTrue(PoolForecast.describe(item).contains("ห่าง"))
        assertFalse(item.getBoolean("usable"))
    }

    @Test fun changingDirectionAndEarlyContactCannotCalibrateLaunch() {
        for (clear in listOf(true,false)) {
            val motion=CueMotion(.51,V(.1,.3))
            motion.point(80,V(.16,.3),true)
            motion.point(160,if (clear) V(.16,.34) else V(.22,.3),clear)
            motion.point(240,V(.25,.34),true)
            assertFalse(motion.result(true).has("speed"))
        }
    }

    @Test fun onlyRepeatedConsistentSpeedsGetAnEstimate() {
        val history=PullHistory()
        fun sample(s:Double)=JSONObject().put("pull",.4).put("travel",.7).put("speed",s)
        repeat(2) { history.accept(sample(.9)) }
        assertNull(history.estimate(.4))
        history.accept(sample(1.0))
        assertNotNull(PullHistory(JSONObject(history.data.toString())).estimate(.42))
        assertNull(history.estimate(.7))
        history.accept(sample(4.0))
        assertNull(history.estimate(.4))
    }
}
