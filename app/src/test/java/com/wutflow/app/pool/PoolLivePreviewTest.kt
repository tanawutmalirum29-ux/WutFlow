package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class PoolLivePreviewTest {
    private val model=PoolCourse.baseline
    private fun newLab()=PoolLiveLab(172,model,model,PoolExpertModel(),PullHistory(),null)
    private val d=Detection(Bounds(0,0,800,400),PoolPhysics.pockets,
        listOf(Reading(0,V(.23,.46),.0295,.95)),Indicators(aimAngle=0.0,meter=Bounds(0,0,10,100),pull=0.0))
    private fun frame(d:Detection=this.d,index:Long=1)=FocusFrame(Pixels(800,400,IntArray(800*400)),d,null,index,100)
    @Test fun profilesChangeTheSameFrameAndReturnToBaseline() {
        val edits=PoolLiveEdits(newLab())
        val input=LivePreviewInput(frame(),20)
        val runner=PoolLivePreview()
        val a=runner.calculate(input,edits.base,edits.snapshot())
        assertTrue(a.complete)
        assertEquals(a.original,a.experimental)
        edits.set("drag",.90)
        val b=runner.calculate(input,edits.base,edits.snapshot())
        assertSame(a.original,b.original)
        assertNotEquals(b.original,b.experimental)
        assertSame(input,b.input)
        edits.undo()
        val c=runner.calculate(input,edits.base,edits.snapshot())
        assertEquals(a.original,c.experimental)
        edits.redo()
        assertEquals(b.experimental,runner.calculate(input,edits.base,edits.snapshot()).experimental)
        assertEquals(.59,edits.base.model.k.drag,0.0)
    }
    @Test fun invalidOrUnobservedInputsDoNotClaimACompleteForecast() {
        assertTrue(LivePreviewInput.readable(d))
        assertFalse(LivePreviewInput.readable(d.copy(ui=d.ui.copy(meter=null))))
        assertFalse(LivePreviewInput.readable(d.copy(ui=d.ui.copy(pull=.5))))
        assertFalse(LivePreviewInput.readable(d.copy(balls=listOf(d.balls.single().copy(remembered=true)))))
        assertFalse(LivePreviewInput.readable(d.copy(pockets=d.pockets.dropLast(1))))
        val edits=PoolLiveEdits(newLab())
        val runner=PoolLivePreview()
        assertThrows(IllegalArgumentException::class.java) {
            runner.calculate(LivePreviewInput(frame(d.copy(ui=d.ui.copy(meter=null))),50),edits.base,edits.snapshot())
        }
    }
    @Test fun savedAndUndoHistoryAreIndependentAndInvalidEditsDoNotAdvance() {
        val edits=PoolLiveEdits(newLab())
        edits.set("drag",.74)
        val p=edits.snapshot().profile
        edits.saved(p)
        assertThrows(IllegalArgumentException::class.java) { edits.set("rail_normal",.7) }
        assertSame(p,edits.snapshot().profile)
        edits.set("speed",2.4)
        edits.resumeSaved()
        assertEquals(.74,edits.snapshot().model.k.drag,0.0)
        assertEquals(2.1,edits.snapshot().model.k.speed,0.0)
        assertTrue(edits.snapshot().profile.revision>p.revision)
        edits.undo()
        assertEquals(2.4,edits.snapshot().model.k.speed,0.0)
        edits.reset()
        assertEquals(model,edits.snapshot().model)
    }
    @Test fun movedGeometryOrDifferentPowerDoesNotReuseOldBaseline() {
        val edits=PoolLiveEdits(newLab())
        val runner=PoolLivePreview()
        val i=LivePreviewInput(frame(),20)
        val first=runner.calculate(i,edits.base,edits.snapshot())
        val changed=runner.calculate(LivePreviewInput(frame(d.copy(balls=listOf(d.balls.single().copy(center=V(.35,.46)))),2),25),
            edits.base,edits.snapshot())
        assertNotEquals(first.original,changed.original)
        assertEquals(2L,changed.input.id)
    }
    @Test fun liveSnapshotExpiresAndFrozenSnapshotRemainsExplicit() {
        var now=1000L
        val freshness=PoolLabFreshness({now})
        assertFalse(freshness.current(false))
        freshness.observe()
        now+=1500
        assertTrue(freshness.current(false))
        now++
        assertFalse(freshness.current(false))
        assertTrue(freshness.current(true))
        freshness.observe()
        assertTrue(freshness.current(false))
        freshness.invalidate()
        assertFalse(freshness.current(false))
    }
    @Test fun resetClearsExperimentOriginEvenWhenAllValuesAlreadyEqualBase() {
        val edits=PoolLiveEdits(newLab())
        edits.set("drag",.75)
        edits.set("drag",.59)
        assertEquals(PhysicsOrigin.EXPERIMENT,edits.snapshot().profile.origin)
        edits.reset()
        assertEquals(PhysicsOrigin.ACTIVE_OFFICIAL,edits.snapshot().profile.origin)
        assertEquals(model,edits.snapshot().model)
    }

}
