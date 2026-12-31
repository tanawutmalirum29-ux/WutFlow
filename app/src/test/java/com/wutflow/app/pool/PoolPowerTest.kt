package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Numerical control tests only. No test image or commanded percentage
 * is used as evidence of game power. */
class PoolPowerTest {
    private val rest=Bounds(39,195,43,474)
    private val idle=GaugeSample(rest,195,true,null)
    private val frame=Detection(Bounds(122,136,901,525),PoolPhysics.pockets,
        listOf(Reading(0,V(.4,.4),.025,.95),Reading(8,V(1.0,.4),.025,.95)),
        Indicators(aimAngle=0.0,meter=rest,pull=0.0))
    private val history=PowerHistory()
    private fun plan(target:Int,scale:Int=1,dt:Long=80):PowerPlan {
        val gate=PowerGate(target)
        fun read(i:Int)=gate.check(frame,idle,i*dt,i*dt,1024,576,1024*scale,576*scale,history)
        repeat(3) { assertNull(read(it)) }
        return requireNotNull(read(3))
    }

    @Test fun presetsCustomAndFrameBucketsProduceBoundedVerticalDrags() {
        for (target in listOf(1,25,41,50,75,100)) {
            val a=plan(target)
            assertEquals(41,a.x)
            assertEquals(195,a.y)
            assertEquals(263*target/100.0,(a.endY-a.y).toDouble(),.51)
            assertEquals(a,plan(target))
            val b=plan(target,2)
            assertEquals(2*a.x,b.x)
            assertEquals(2*a.y,b.y)
            assertEquals(2*a.endY.toDouble(),b.endY.toDouble(),1.0)
            assertEquals(a.dragMs,b.dragMs)
            assertTrue(plan(target,dt=160).holdMs>a.holdMs)
            assertTrue(a.endY<=rest.b)
        }
        for (bad in listOf(0,101)) assertTrue(runCatching { PowerGate(bad) }.isFailure)
    }

    @Test fun automaticCeilingLeavesRoomForTheMeasuredTipOffset() {
        val gate=PowerGate(75,75)
        val plan=(1..4).map { i ->
            gate.check(frame,idle,i*145L,i*145L,1024,576,1280,720,PowerHistory())
        }.last()!!
        assertEquals(75,plan.target)
        assertEquals(328.75,plan.spanPx,.01)
        assertEquals(239,plan.endY-plan.y)
        assertTrue(plan.adjusted)
        assertTrue((plan.endY-plan.y)/plan.spanPx*100+2.1<=75)
    }

    @Test fun movingMissingAmbiguousOrRepositionedControlCannotArm() {
        val gate=PowerGate(50)
        var time=0L
        fun read(d:Detection?=frame,g:GaugeSample?=idle,dt:Long=80,sw:Int=1024):PowerPlan? {
            time+=dt
            return gate.check(d,g,time,time,1024,576,sw,576,history)
        }
        repeat(4) { read() }
        assertNotNull(read())
        assertNull(read(g=null))
        assertNull(read(g=idle.copy(idle=false)))
        assertNull(read(frame.copy(ui=frame.ui.copy(aimAngle=null))))
        assertNull(read(frame.copy(balls=frame.balls+frame.balls[0])))
        assertNull(read(frame.copy(ui=frame.ui.copy(pull=.1))))
        assertNull(read(sw=1200))
        repeat(4) { read() }
        assertNull(read(dt=201))
        repeat(4) { read() }
        assertNull(read(frame.copy(ui=frame.ui.copy(aimAngle=5.0))))
        assertNull(read())
        repeat(4) { read() }
        val other=rest.copy(l=55,r=59)
        assertNull(read(frame.copy(ui=frame.ui.copy(meter=other)),idle.copy(rest=other)))
    }

    private fun base(p:PowerPlan)=PoolData.base("0.14.11",PoolCourse.baseline,"observation",p.frameW,p.frameH,1000)
    private fun PowerPractice.sample(now:Long,g:GaugeSample?=idle,moving:Boolean=false,
                                     shot:JSONObject?=null,decision:JSONObject?=null)=
        frame(this@PoolPowerTest.frame,g,true,moving,now,now,1024,576,1024,576,history,decision,shot,::base)
    private fun arm():PowerPractice=PowerPractice(50).apply {
        repeat(4) { sample(1000L+it*80) }
        assertTrue(available())
    }

    @Test fun manualTapUsesTheFirstVerifiedSlotWithoutWaitingForTrackingOrAim() {
        val s=PowerPractice(50)
        val d=frame.copy(pockets=emptyList(),balls=emptyList(),ui=Indicators(meter=rest))
        fun feed(t:Long,input:Detection=d,g:GaugeSample?=idle) {
            s.frame(input,g,false,true,t,t,1024,576,1280,720,history,null,null,::base)
        }
        feed(1000)
        assertTrue(s.canTap())
        val p=requireNotNull(s.tap(1001))
        assertEquals(50,p.target)
        assertEquals(51,p.x)
        assertNull(p.angle)
        assertNull(s.tap(1002))
        feed(1200)
        assertNotNull(s.tap(1480))
        feed(1550)
        feed(1560,d.copy(ui=d.ui.copy(prohibited=V(.8,.5))))
        assertFalse(s.canTap())
        assertNull(s.tap(1570))
        feed(1580)
        feed(1590,d.copy(ui=d.ui.copy(aimOnly=true)))
        assertFalse(s.canTap())
        assertNull(s.tap(1591))
        feed(1600,g=null)
        assertNull(s.tap(1601))
        feed(1800)
        assertNull(s.tap(2301))
        feed(2500)
        s.interrupt(null,::base)
        assertNull(s.tap(2501))
        val auto=PowerPractice(50,75)
        auto.sample(3000)
        assertFalse(auto.canTap())
        assertNull(auto.tap(3010))
    }

    @Test fun staleOrCancelledDispatchNeverRetriesOrInventsAReading() {
        assertNull(arm().begin(1500))
        val s=arm()
        val p=requireNotNull(s.begin(1250))
        assertNull(s.begin(1260))
        s.released(p,1330,false)
        val failed=requireNotNull(s.sample(1370))
        val a=failed.getJSONObject("power_action")
        assertEquals("CANCELLED",a.getString("status"))
        assertFalse(a.has("measured_pct"))
        assertFalse(failed.getBoolean("usable"))
        assertFalse(s.available())
        assertNull(s.begin(1380))
        val paused=arm()
        paused.begin(1320)
        assertEquals("INTERRUPTED",paused.interrupt(null,::base)!!.getJSONObject("power_action").getString("status"))
        assertNull(paused.interrupt(null,::base))
        val missing=arm()
        missing.begin(1260)
        assertEquals("MISSED",missing.sample(3500)!!.getJSONObject("power_action").getString("status"))
    }

    @Test fun aLostMotionRecordReleasesTheAttemptButDoesNotArmTheNextOne() {
        val session=arm()
        val plan=requireNotNull(session.begin(1250))
        session.held(plan,1850)
        session.released(plan,2150,true)
        session.sample(2210,null,true)
        assertTrue(session.label().contains("รอลูกหยุด"))
        assertFalse(session.available())
        val result=requireNotNull(session.sample(2450,null,false))
        assertEquals("MISSED",result.getJSONObject("power_action").getString("status"))
        assertFalse(result.getBoolean("usable"))
        repeat(3) {
            session.sample(2530L+it*80)
            assertFalse(session.available())
        }
        session.sample(2770)
        assertTrue(session.available())
    }

    private fun trial(first:Double?,second:Double?,gap:Long=80):JSONObject {
        val s=arm()
        val p=requireNotNull(s.begin(1250))
        val decision=JSONObject()
        s.sample(1350,decision=decision)
        s.held(p,1850)
        s.sample(1900,GaugeSample(rest,315,false,first))
        s.sample(1900+gap,GaugeSample(rest,315,false,second))
        s.released(p,2150,true)
        s.sample(2210,null,true)
        val shot=base(p).put("actual_results",JSONObject()).put("failed_cases","none").put("usable",false)
            .put("stroke",JSONObject().put("pull",120.0/279))
        s.sample(2400,null,false,shot)
        val action=shot.getJSONObject("power_action")
        assertEquals(decision.getJSONObject("power_action").getString("id"),action.getString("id"))
        assertEquals(50,action.getInt("target_pct"))
        assertFalse(shot.getBoolean("usable"))
        assertFalse(s.available())
        return shot
    }

    @Test fun plateauIsIndependentOfTheCommandAndRequiresFreshFrames() {
        val a=trial(.46,.47).getJSONObject("power_action")
        assertEquals(46.5,a.getDouble("measured_pct"),.001)
        assertEquals(-3.5,a.getDouble("error_pct"),.001)
        for (r in listOf(trial(null,null),trial(.46,null),trial(.46,.55),trial(.46,.46,210))) {
            assertFalse(r.getJSONObject("power_action").has("measured_pct"))
            history.accept(r)
        }
        assertEquals(0,history.data.length())
    }

    @Test fun lineAcrossTheCueNeedsNeutralSupportOnBothSides() {
        val ivory=0xfff5dd
        val halo=0xaad7df
        val line=0x7df2f6
        fun checkRow(vararg values:Int)=PoolVision.overWhite(Pixels(5,1,values),2,1)
        assertTrue(checkRow(0,ivory,line,ivory,0))
        assertTrue(checkRow(ivory,line,line,ivory,0))
        assertFalse(checkRow(0,ivory,line,line,0))
        assertFalse(checkRow(halo,halo,line,halo,halo))
        assertFalse(checkRow(line,line,line,line,line))
    }

    @Test fun adjacentScaleNeedsBothRailsAndCannotOverrideABrightPull() {
        val pixels=Pixels(1024,576,IntArray(1024*576))
        fun scale(x:Int,bright:Boolean=false) {
            for (i in 1..9) pixels.rgb[(rest.t+rest.h*i/10)*1024+x]=
                if (bright) (if (i<=4) 0xeec400 else 0xee1100)
                else (if (i<=4) 0x453900 else 0x450800)
        }
        fun read()=PoolGauge().read(pixels,frame,100)
        scale(33)
        assertNull(read())
        scale(49)
        assertEquals(idle,read())
        scale(34,true)
        scale(48,true)
        assertNull(read())
        assertNull(powerBarHint(frame.ui,true))
        assertTrue(powerBarHint(frame.ui,false)!!.contains("สีข้างไม้"))
        assertTrue(powerBarHint(frame.ui.copy(meter=null),false)!!.contains("ไม่เห็น"))
        assertTrue(powerBarHint(frame.ui.copy(pull=.2),false)!!.contains("ปล่อย"))
    }

    @Test fun onePixelAsymmetryAndCompressionDoNotHideAnIdleScale() {
        val pixels=Pixels(1024,576,IntArray(1024*576))
        fun probe(x:Int,i:Int,value:Int) {
            pixels.rgb[(rest.t+rest.h*i/10)*1024+x]=value
        }
        fun read()=PoolGauge().read(pixels,frame,100)
        for (i in 1..9) {
            val dim=if (i<=4) 0x362a01 else 0x320700
            if (i!=4) probe(33,i,dim)
            if (i!=7) probe(47,i,dim)
        }
        assertEquals(idle,read())
        // Even one bright side must veto two neighbouring dim strips.
        for (i in 1..9) probe(34,i,if (i<=4) 0xb79e00 else 0xad1100)
        assertNull(read())
        // An unrelated red column has no yellow top.
        for (i in 1..9) {
            probe(34,i,0x450800)
            probe(33,i,0)
        }
        assertNull(read())
    }

    @Test fun dimStartOfThePullCannotMoveTheIdleOrigin() {
        // Isolated rail probes for the two dim states. No game image.
        val rgb=IntArray(1024*576)
        val pixels=Pixels(1024,576,rgb)
        val gauge=PoolGauge()
        fun probe(m:Bounds,ms:Long):GaugeSample? {
            rgb.fill(0)
            for (x in listOf(34,48)) for (i in 1..9)
                rgb[1024*(m.t+m.h*i/10)+x]=if (i<=4) 0x453900 else 0x450800
            return gauge.read(pixels,frame.copy(ui=frame.ui.copy(meter=m)),ms)
        }
        assertEquals(idle,probe(rest,100))
        val shifted=rest.copy(t=207)
        assertNull(probe(shifted,180))
        assertNull(probe(shifted,260))
        assertEquals(idle,probe(rest,340))
        // A genuine discontinuity still requires fresh calibration.
        assertEquals(shifted,probe(shifted,800)?.rest)
    }

    @Test fun requireSettledTipAndReportItsDistanceFromThePlannedOrigin() {
        fun action(vararg held:GaugeSample):JSONObject {
            val session=arm()
            val plan=requireNotNull(session.begin(1250))
            session.held(plan,1850)
            held.forEachIndexed { i,g -> session.sample(1900L+i*75,g) }
            session.released(plan,2150,true)
            session.sample(2200,null,true)
            val shot=base(plan).put("actual_results",JSONObject())
                .put("stroke",JSONObject().put("pull",132.0/279))
            session.sample(2500,shot=shot)
            return shot.getJSONObject("power_action")
        }
        val end=GaugeSample(rest,327,false,.516)
        val early=end.copy(tip=325,power=.509)
        val drift=end.copy(rest=rest.copy(t=207))
        for (r in listOf(action(early,end),action(end,drift,drift),action(early,end.copy(tip=326),end),
            action(end.copy(power=.49),end.copy(power=.506),end))) {
            assertEquals("UNREADABLE",r.getString("status"))
            assertFalse(r.has("measured_pct"))
        }
        val result=action(early,end,end.copy(rest=rest.copy(t=196)))
        assertEquals(2,result.getInt("samples"))
        assertEquals(132.0,result.getDouble("tip_px"),.001)
        assertEquals(51.6,result.getDouble("measured_pct"),.001)
        assertEquals(50,result.getInt("target_pct"))
    }

    @Test fun fiveIndependentReadingsFreezeCorrectionAndSeparateVarianceByDisplayAndRate() {
        for (pct in listOf(.44,.46,.45,.47,.48)) history.accept(trial(pct,pct))
        val adjusted=plan(50)
        assertTrue(adjusted.adjusted)
        assertEquals(.54*263,(adjusted.endY-adjusted.y).toDouble(),.51)
        assertFalse(plan(50,2).adjusted)
        assertFalse(plan(50,dt=150).adjusted)
        assertFalse(plan(51).adjusted)
        repeat(5) { history.accept(trial(.50,.50)) }
        assertTrue(history.summary().contains("SD 1.58"))
        assertTrue(history.summary().contains("SD 0.00"))
        assertEquals(adjusted,plan(50))
        val other=PowerHistory()
        other.accept(trial(.5,.5).put("source","simulator"))
        assertEquals(0,other.data.length())
    }

    @Test fun contactSurfaceAndObjectSpeedNeedConsecutivePostImpactSamples() {
        val evidence=PoolContacts()
        fun feed(ms:Int,x:Double,y:Double) {
            evidence.observe(ms,mapOf(0 to Ball(0,V(x,.4)),8 to Ball(8,V(y,.4))),PoolPhysics.pockets,400)
        }
        feed(0,.35,.5)
        feed(80,.45,.5)
        feed(160,.45,.56)
        val first=requireNotNull(evidence.firstImpact)
        assertEquals(.475/2,first.getJSONArray("point").getDouble(0),.00001)
        assertFalse(first.has("post_speed"))
        feed(240,.45,.64)
        assertEquals(1.0,first.getDouble("post_speed"),.00001)
    }

    @Test fun tapFiresOnceWhileDragReturnCancellationAndStrayUpNeverFire() {
        val touch=ShotTouch(8)
        assertFalse(touch.up())
        touch.down(90f,20f)
        touch.move(93f,24f)
        assertTrue(touch.up())
        assertFalse(touch.up())
        touch.down(90f,20f)
        touch.move(96f,26f)
        assertTrue(touch.dragging)
        touch.move(90f,20f)
        assertFalse(touch.up())
        touch.down(90f,20f)
        touch.cancel()
        touch.move(90f,22f)
        assertFalse(touch.up())
    }

    @Test fun quickManualPresetsInvalidateOldPowerAndNeverChangeAnActiveShot() {
        val s=arm()
        assertEquals(listOf(25,50,75,100),WP_QUICK_POWER_LEVELS)
        assertTrue(s.selectManualPreset(100))
        assertEquals(100,s.target)
        assertFalse(s.canTap())
        assertNull(s.tap(1250))
        repeat(4) { s.sample(1400L+80*it) }
        val shot=requireNotNull(s.begin(1640))
        assertEquals(100,shot.target)
        assertFalse(s.selectManualPreset(25))
        assertEquals(100,s.target)
        assertFalse(PowerPractice(50,75).selectManualPreset(75))
        assertFalse(PowerPractice(50).selectManualPreset(67))
    }

    @Test fun changingPowerOnPauseKeepsSessionButNeedsFreshFrames() {
        val s=arm()
        s.interrupt(null,::base)
        s.select(75)
        assertFalse(s.available())
        assertNull(s.begin(1250))
        s.sample(1260,null)
        assertTrue(s.hint().contains("แถบแรง"))
        s.sample(1340,null,true)
        assertTrue(s.hint().contains("ลูกหยุด"))
        repeat(4) { s.sample(1420L+80*it) }
        assertTrue(s.label().startsWith("พร้อม"))
        assertTrue(s.label().contains("เป้า 75%"))
        assertEquals(75,s.begin(1700)?.target)
        assertNull(s.begin(1701))
    }
}
