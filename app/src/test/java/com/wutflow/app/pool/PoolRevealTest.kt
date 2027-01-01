package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class PoolRevealTest {
    private val b=Bounds(50,60,850,460)
    private val screen=LabScreen(900,520,900,520)
    private val cue=Reading(0,V(1.0,.97),.03,.9)
    private val target=Reading(null,V(.4,.5),.03,.35)
    private val ui=Indicators(cueAngle=90.0,meter=Bounds(8,100,14,400))
    private val d=Detection(b,PoolPhysics.pockets,listOf(cue,target),ui,positionsOnly=true)
    private fun frame(at:Long,board:Detection=d)=AssistFrame(screen,at,board,true,true,true)
    private val patch=AimPatch(Pixels(900,520,IntArray(900*520))) { true }
    private val signal=PoolTurnGuard.Signal.UNKNOWN

    @Test fun oneProbeRequiresNewConfirmedLineAndCannotLoopOrShoot() {
        val a=PoolAssistAim()
        val turns=mutableListOf<AssistTurn>()
        fun read(t:Long,board:Detection=d)=a.acquire(frame(t,board),signal,t,patch) { turns.add(it) }
        a.requestManual(1000)
        assertFalse(read(1100))
        assertFalse(read(1200))
        val command=turns.single()
        assertNull(command.drag.sweep)
        assertTrue(PoolAutoAim.clearTurn(d,command.drag,patch))
        assertTrue(a.blocksShot)
        assertFalse(read(1300))
        a.delivered(command,true,1350)
        assertFalse(read(1400))
        assertFalse(read(1500))
        val clear=d.copy(ui=ui.copy(aimAngle=320.0,cueAngle=320.0))
        assertFalse(read(1600,clear))
        assertTrue(read(1700,clear))
        assertEquals(1,turns.size)
        assertNull(a.work)
        assertFalse(a.active)
    }

    @Test fun noProbeIfUnsafeOrOutsideEditor() {
        val a=PoolAssistAim()
        val covered=AimPatch(Pixels(900,520,IntArray(900*520))) { false }
        for (v in listOf(frame(100).copy(editor=false),frame(100).copy(idle=false),
            frame(100,d.copy(ui=ui.copy(placing=true))),frame(100,d.copy(ui=ui.copy(cueAngle=null))),
            frame(100,d.copy(balls=listOf(cue.copy(remembered=true),target))),frame(100))) {
            a.requestManual(0)
            for (t in 100L..400L step 100L) assertFalse(a.acquire(v.copy(at=t),signal,t,
                if (v==frame(100)) covered else patch) { error("unsafe probe") })
            a.checkTime(2000)
            assertFalse(a.active)
        }
    }

    @Test fun onlyOneUnselectedRimBehindTheMeasuredShaftMayDrift() {
        val board=d.copy(ui=ui.copy(aimAngle=270.0,cueAngle=270.0),
            balls=listOf(cue.copy(center=V(1.0,.8)),target))
        val base=frame(100,board)
        fun shifted(vararg ids:Int)=frame(200,board.copy(pockets=board.pockets.mapIndexed { i,p ->
            if (i in ids) p+V(.017,.0) else p
        }))
        val pocket=board.pockets[0]
        assertTrue(base.sameBoard(shifted(4),turnPocket=pocket))
        assertFalse(base.sameBoard(shifted(4)))
        assertFalse(base.sameBoard(shifted(4),turnPocket=board.pockets[4]))
        assertFalse(base.sameBoard(shifted(1),turnPocket=pocket))
        assertFalse(base.sameBoard(shifted(1,4),turnPocket=pocket))
        assertFalse(base.sameBoard(shifted(4).copy(editor=false),turnPocket=pocket))
    }

    @Test fun recordedLongShaftCanShiftOneUnselectedCornerWithoutMovingBalls() {
        // WP 1.2.15 actual clip 8074d24e4ff11cece0d3c0a65a44efbf,
        // 58.874s -> 60.856s. Coordinates from its paired trace, in table units.
        val holes=listOf(V(-.0202,-.02147),V(.99946,-.03805),V(2.01944,-.02066),
            V(-.02008,1.02171),V(.9994,1.03775),V(2.0077,1.01542))
        val before=d.copy(table=Bounds(122,136,901,525),pockets=holes,
            balls=listOf(cue.copy(center=V(1.0475,.18509),radius=.0295),
                target.copy(center=V(.30296,.29049),radius=.0295)),
            ui=ui.copy(aimAngle=180.78743,cueAngle=181.04623,pull=0.0))
        val after=before.copy(pockets=holes.mapIndexed{i,p->if(i==2)V(2.0077,-.01542)else p},
            balls=listOf(before.balls[0].copy(center=V(1.0475,.18766)),
                before.balls[1].copy(center=V(.30038,.28792))),
            ui=before.ui.copy(aimAngle=171.33692,cueAngle=171.38223))
        val a=frame(100,before);val b=frame(220,after)
        assertFalse(a.positiveBoardChange(b))
        assertFalse(a.sameBoard(b))
        assertTrue(a.sameBoard(b,turnPocket=holes[0]))
        assertFalse(a.sameBoard(b,turnPocket=holes[2]))
        assertFalse(a.sameBoard(b.copy(editor=false),turnPocket=holes[0]))
        assertFalse(a.sameBoard(b.copy(d=after.copy(balls=listOf(after.balls[0],
            after.balls[1].copy(center=V(.4,.4))))),turnPocket=holes[0]))
    }

    @Test fun concentricRingRequiresIvoryBothOutlinesAndANarrowShaft() {
        val raw=d.copy(ui=ui.copy(cueAngle=null),balls=listOf(cue.copy(number=null,confidence=.35,center=V(.75,.97)),target))
        fun read(face:Int=0xffedcb,width:Int=2,ring:Boolean=true,board:Detection=raw):Detection? {
            val image=Pixels(900,520,IntArray(900*520) { i ->
                val x=i%900-350
                val y=i/900-448
                val dist=x*x+y*y
                when {
                    kotlin.math.abs(x)<=width && y in -230..-25 -> 0xca8933
                    dist<=16 -> 0x151515
                    dist<=64 -> face
                    ring && dist in 120..175 -> 0xffffff
                    dist<=256 -> 0x101010
                    else -> 0x128eb5
                }
            })
            return PoolVision.editorRail(image,board)
        }
        val result=requireNotNull(read())
        assertEquals(0,result.balls.first().number)
        assertNull(result.ui.aimAngle)
        assertNull(raw.balls.first().number)
        assertNull(read(face=0xffffff))
        assertNull(read(width=14))
        assertNull(read(ring=false))
        // The ivory can already be recognized, with the centre pushed
        // three pixels away from the rim by the shaft.
        val known=d.copy(balls=listOf(cue.copy(center=V(.75,.9625)),target))
        val recovered=requireNotNull(read(board=known))
        assertEquals(known.balls,recovered.balls)
        assertEquals(90.0,requireNotNull(recovered.ui.cueAngle),.25)
        assertNull(recovered.ui.aimAngle)
        assertNull(recovered.ui.contact)
        assertNull(read(board=known.copy(ui=ui.copy(cueAngle=83.0))))
        assertNull(read(board=known.copy(balls=known.balls+cue)))
        assertNull(read(board=known.copy(balls=known.balls+target.copy(remembered=true))))
        assertNull(read(board=known,ring=false))
        assertNull(read(board=known,width=14))
    }
}
