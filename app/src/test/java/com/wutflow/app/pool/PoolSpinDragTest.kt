package com.wutflow.app.pool

import kotlin.math.hypot
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PoolSpinDragTest {
    private val image=Pixels(1024,576,IntArray(1024*576))
    private val settings=LabSettings(cap=75,spin=true,fixed=true)
    private val plan=PowerPractice(75,75)
    private val lab=PoolAutoPlay(settings,object:PoolAutoDataset {
        override fun memory()=PoolExperiment()
        override fun begin(trial:LabTrial,pixels:Pixels)=error("positional play")
        override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment)=Unit
    },plan)
    private val screen=LabScreen(1024,576,1024,576)
    private val table=Detection(Bounds(122,136,902,526),PoolPhysics.pockets,listOf(
        Reading(0,V(1.0,.84),.03,.97),Reading(null,V(.82,.16),.03,.35)),
        Indicators(270.0,270.0,V(1.0,.31),spin=V.ZERO,meter=Bounds(39,195,43,474),
            pull=0.0,spinButton=V(980.0,40.0)),positionsOnly=true)
    private val clock=PoolTestClock()
    private var now=1000L

    private fun selector(filled:Boolean=false,markerY:Double=281.0) {
        for (y in 108..468) for (x in 332..692) {
            val marker=hypot(x-511.0,y-markerY)
            image.rgb[y*1024+x]=when {
                marker<=25 && (filled || marker>=18) -> 0xf32924
                hypot(x-512.0,y-288.0)<=174 -> 0xf1ede3
                else -> 0x143342
            }
        }
    }

    private fun frame(d:Detection?):LabAction? {
        now+=150
        clock.draw(image)
        return lab.frame(image,screen,now,d,d!=null,d!=null,false,PoolCourse.baseline,
            PullHistory(),PoolExpertModel())
    }
    private fun drag():LabAction.Spin {
        val tap=(1..50).firstNotNullOfOrNull { frame(table) } as LabAction.Spin
        assertEquals(table.ui.spinButton,tap.path.from)
        assertEquals(tap.path.from,tap.path.to)
        assertNull(tap.selection)
        assertTrue(lab.claim(tap,now))
        lab.delivered(true,now)
        assertNull(lab.selectedSpin)
        selector()
        assertNull(frame(null))
        val drag=frame(null) as LabAction.Spin
        assertEquals(V(.0,-.25),drag.selection)
        assertTrue((V(511.0,281.0)-drag.path.from).length()<1.5)
        assertEquals(512.0,drag.path.to.x,.1)
        assertEquals(331.5,drag.path.to.y,1.0)
        assertTrue(lab.claim(drag,now))
        assertNull(lab.selectedSpin)
        return drag
    }

    @Test fun selectorRejectsSolidRedAndProjectsUpAndRightFromTheRing() {
        selector(true)
        assertNull(PoolAutoStroke.selector(image,V(.25,.0)))
        selector()
        val path=requireNotNull(PoolAutoStroke.selector(image,V(.25,.25)))
        assertTrue(path.to.x>path.from.x && path.to.y<path.from.y)
        assertNull(PoolAutoStroke.selector(image,V(1.0,1.0)))
    }

    @Test fun dragBackToCentreStartsOnTheRedHandleEvenAtTheLowerRim() {
        selector(markerY=435.0)
        val path=requireNotNull(PoolAutoStroke.selector(image,V.ZERO))
        assertTrue((path.from-V(511.0,435.0)).length()<2.0)
        assertEquals(V(512.0,288.0),path.to)
        assertTrue((path.from-path.to).length()>140.0)
    }

    @Test fun releaseRemembersTheChosenSpinWhenTheSmallBadgeIsHidden() {
        val drag=drag()
        lab.delivered(true,now)
        assertEquals(drag.selection,lab.selectedSpin)
        val hidden=table.copy(ui=table.ui.copy(spin=null,spinButton=null))
        assertNull(frame(hidden))
        assertEquals("AIM",lab.stageName)
        assertTrue(frame(hidden) is LabAction.Rotate)
        val decision=JSONObject()
        lab.report(decision,hidden)
        assertFalse(decision.has("lab_spin_basis"))
        assertEquals(-.25,decision.getJSONArray("lab_spin_selected").getDouble(1),.001)
    }

    @Test fun failedAndroidDispatchDoesNotClaimAKnownReleasePoint() {
        drag()
        lab.delivered(false,now)
        assertNull(lab.selectedSpin)
        assertFalse(lab.running)
        assertNull(frame(table))
    }

    @Test fun aContradictoryMeasuredBadgeCannotAuthorizeAStroke() {
        drag()
        lab.delivered(true,now)
        repeat(4) { assertNull(frame(table)) }
        assertEquals("SPIN_VERIFY",lab.stageName)
    }
}
