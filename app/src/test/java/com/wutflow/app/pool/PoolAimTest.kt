package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

/** Controlled stroke samples test the display filter, not recognition accuracy. */
class PoolAimTest {
    private val table=Bounds(0,0,800,400)
    private val cue=Reading(0,V(.80,.5),.0295,.98)
    private val target=Reading(2,V(1.35,.5),.0295,.98)
    private val other=Reading(null,V(1.55,.5),.0295,.35)
    private fun frame(angle:Double=0.0)=Detection(table,PoolPhysics.pockets,
        listOf(cue,target,other),Indicators(aimAngle=angle))
    private fun strokes(wood:Boolean=true,white:Boolean=true,shift:Int=0):Pixels {
        val rgb=IntArray(800*400) { 0x3388bb }
        if (wood) for (x in 30..295) for (y in 198..202)
            rgb[(y-shift)*800+x]=0xd99645
        if (white) for (x in 340..500) for (y in 197..203)
            rgb[(y+shift)*800+x]=if (y in 199..201) 0xffffff else 0x101010
        return Pixels(800,400,rgb)
    }

    @Test fun holdsChainAcrossWrapRadiusNoiseAndReorderingButKeepsCurrentIndices() {
        val preview=PoolPreview(PoolCourse.baseline)
        val image=strokes()
        fun plan(d:Detection)=requireNotNull(preview.update(d,85,null,null,image)?.board)
        val first=plan(frame(359.96))
        assertTrue(first.contacts.size>=2)
        val noisy=frame(.08).copy(balls=listOf(
            other.copy(center=V(1.56,.50),radius=.026),
            cue.copy(center=V(.8,.5025)),
            target.copy(number=null,center=V(1.35,.5175))
        ),pockets=PoolPhysics.pockets.reversed())
        val held=plan(noisy)
        assertEquals(2,held.target)
        assertEquals(1,held.lines.single { it.cue }.index)
        assertEquals(first.lines.map { it.points },held.lines.map { it.points })
        assertEquals(first.contacts,held.contacts)
        // Motion is measured from the original reference, not the previous image.
        assertNotEquals(first.contacts,plan(noisy.copy(balls=noisy.balls.dropLast(1)+
            target.copy(center=V(1.35,.53)))).contacts)
    }

    @Test fun shortContactCanUseWoodAloneButNeverInventMissingEvidence() {
        val preview=PoolPreview(PoolCourse.baseline)
        val image=strokes(white=false)
        val close=target.copy(center=V(.93,.5))
        val ghost=V(.871,.5)
        fun contact(angle:Double,at:V,exit:V?)=frame().copy(balls=listOf(cue,close),
            ui=Indicators(aimAngle=angle,contact=at,guide=WhiteContact(1,at,null,exit)))
        val d=contact(0.0,ghost,V(1.0,0.0))
        val first=requireNotNull(preview.update(d,50,null,null,image))
        val noisy=contact(2.2,ghost+V(.005,.006),null)
        assertSame(first,preview.update(noisy,50,null,null,image))
        assertNotSame(first,preview.update(noisy,50,null,null,strokes(wood=false,white=false)))
        assertNull(preview.update(d.copy(ui=Indicators()),50,null,null,image))
        assertNull(preview.update(d.copy(pockets=d.pockets.dropLast(1)),50,null,null,image)?.board)
        assertNull(preview.update(d.copy(surround=PoolSurround(tray=10)),50,null,null,image)?.board)
    }

    @Test fun opticalRotationAndExplicitInputsUpdateImmediately() {
        for (wood in listOf(true,false)) {
            val preview=PoolPreview(PoolCourse.baseline)
            val image=strokes(wood,!wood)
            val first=requireNotNull(preview.update(frame(),50,null,null,image))
            assertSame(first,preview.update(frame(.2),50,null,null,image))
            val turn=strokes(wood,!wood,1)
            val next=requireNotNull(preview.update(frame(.2),50,null,null,turn))
            assertNotEquals(first.board,next.board)
            assertNotSame(next,preview.update(frame(4.0),50,null,null,turn))
            val low=requireNotNull(preview.update(frame(),15,null,null,turn))
            assertNull(low.board?.target)
            assertEquals(15,low.board?.previewPct)
            assertNotSame(low,preview.update(frame().copy(ui=Indicators(aimAngle=0.0,spin=V(0.0,.3))),15,null,null,turn))
        }
    }

    @Test fun noReuseAcrossGapOrLostTrackEvenWhenLayoutReturns() {
        val t=PoolTracker("0.15.16",PoolCourse.baseline)
        fun step(ms:Long,d:Detection):PoolFocus? {
            t.observe(d,ms,ms,800,400)
            return t.preview(50)
        }
        val first=requireNotNull(step(10,frame()))
        assertSame(first,step(100,frame()))
        val resumed=requireNotNull(step(510,frame()))
        assertNotSame(first,resumed)
        assertNull(step(610,frame().copy(balls=listOf(target,other))))
        assertNotSame(resumed,step(710,frame()))
    }

    @Test fun whiteIncomingLineIsNotOverdrawnEvenWithoutWhiteExitRays() {
        val d=frame()
        val preview=PoolPreview(PoolCourse.baseline)
        val focus=requireNotNull(preview.update(d,80,null,null,strokes()))
        assertEquals("BALL",focus.end)
        val view=requireNotNull(RouteHistory().update(d,800,400,100,focus,listOf(0,1,2),false))
        var cyan=0
        GuideInk.segments(view) { a,b,ink ->
            if (ink==GuideInk.CUE) {
                cyan++
                assertTrue(minOf(a.x,b.x)>400)
            }
        }
        assertTrue(cyan>0)
    }
}
