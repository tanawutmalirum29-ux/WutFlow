package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

/** Pixel geometry fixtures only. Never use synthetic frames as recordings. */
class PoolOcclusionTest {
    private val table=Bounds(40,40,840,440)
    private val frame=Pixels(880,480,IntArray(880*480) { 0x228abe })
    private val ivory=0xf9ecd0
    private fun disk(x:Int,y:Int,r:Int,c:Int) {
        for (i in -r..r) for (j in -r..r) {
            if (hypot(i.toDouble(),j.toDouble())<=r) frame.rgb[(y+j)*frame.w+x+i]=c
        }
    }

    @Test fun nearlyFullOverlapNeedsAnAlignedObjectRayForRotationOnly() {
        val cue=Reading(0,table.point(440.0,240.0),.0295,.8)
        val target=Reading(null,table.point(472.0,236.0),.0295,.35)
        val ring=table.point(450.0,240.0)
        val g=WhiteContact(1,ring,null,V.direction(-9.0))
        fun match(guide:WhiteContact)=PoolVision.singleExitAligned(cue,target,guide,V.direction(0.0))
        assertTrue(match(g))
        assertFalse(match(g.copy(objectExit=null)))
        assertFalse(match(g.copy(objectExit=V.direction(26.0))))
        assertFalse(match(g.copy(centre=ring+V(.0,.014))))
        assertFalse(match(g.copy(centre=cue.center)))
    }

    @Test fun hangingCueIsDistinctFromColourWhiteRimAndEmptyPocket() {
        val x=840; val y=429
        fun cue()=PoolVision.lipDisk(frame,table,emptyList(),true)
        disk(x,y,19,0x13151c)
        assertNull(cue())
        disk(x,y,12,ivory)
        disk(x,y,9,0x101020)
        assertNull(cue())
        disk(x,y,12,0xe5842e)
        assertNull(cue())
        val objectBall=requireNotNull(PoolVision.lipDisk(frame,table,emptyList(),false))
        assertNull(objectBall.number)
        assertNull(PoolVision.lipDisk(frame,table,listOf(objectBall),false))
        disk(x,y,12,ivory)
        val white=requireNotNull(cue())
        assertEquals(0,white.number)
        assertTrue((white.center-table.point(x.toDouble(),y.toDouble())).length()<.007)
        assertNull(PoolVision.lipDisk(frame,table,listOf(white),true))
        disk(440,42,12,ivory)
        assertNull(cue())
        disk(x,y,12,0x101020)
        assertEquals(0,requireNotNull(cue()).number)
    }

    @Test fun coveredCueRequiresAnIvoryFaceRingAndNearbyObjectTogether() {
        val unknown=Reading(null,V(1.0,.5),.0295,.35)
        val other=Reading(4,V(1.06,.5),.0295,.98)
        val balls=listOf(unknown,other)
        fun read()=PoolVision.coveredCue(frame,table,balls)
        disk(440,240,15,0x151718)
        disk(440,240,13,0xffffff)
        disk(440,240,10,0x141414)
        disk(440,240,8,0x228abe)
        assertNull(read())
        disk(440,240,8,0xffffff)
        assertNull(read())
        disk(440,240,8,ivory)
        assertNull(PoolVision.coveredCue(frame,table,listOf(unknown)))
        val cue=requireNotNull(read())
        assertEquals(0,cue.index)
        assertFalse(cue.blocked)
        disk(440,240,15,ivory)
        assertNull(read())
    }

    @Test fun projectedTrailNeedsAThinLineAndIvoryOnBothSides() {
        fun read()=PoolVision.crossedIvory(frame,440,240,12.0)
        val tint=0x88f4bb
        disk(440,240,12,ivory)
        assertFalse(read())
        for (x in 428..452) for (y in 238..242) frame.rgb[y*frame.w+x]=tint
        assertTrue(read())
        disk(440,240,12,ivory)
        disk(440,240,6,tint)
        assertFalse(read())
        disk(440,240,12,0x218742)
        disk(440,240,8,0xffffff)
        assertFalse(read())
        disk(440,240,12,ivory)
        for (x in 428..452) for (y in 244..249) frame.rgb[y*frame.w+x]=tint
        assertFalse(read())
    }

    @Test fun offCentreRingNextToStripeNeedsAnAlignedShaft() {
        val cue=Reading(null,table.point(440.0,240.0),.0295,.35)
        val stripe=Reading(10,table.point(443.0,208.0),.0295,.95)
        val balls=listOf(cue,stripe)
        fun observe()=PoolVision.coveredCue(frame,table,balls)
        disk(443,208,12,0x243bac)
        disk(443,208,7,0xffffff)
        fun ring() {
            for (dx in -16..16) for (dy in -16..16) {
                val q=hypot(dx.toDouble(),dy.toDouble())
                if (q in 9.0..15.0) frame.rgb[(230+dy)*frame.w+435+dx]=
                    if (q in 11.0..13.0) 0xffffff else 0x161a20
            }
        }
        disk(440,240,12,ivory)
        ring()
        assertNull(observe())
        for (i in 17..140) disk(440+i/2,240+i,2,0xe9bc78)
        val recovered=requireNotNull(observe())
        assertEquals(0,recovered.index)
        assertTrue((recovered.ring-table.point(435.0,230.0)).length()<.007)
        disk(440,240,12,0x228abe)
        ring()
        assertNull(observe())
        disk(440,240,12,0x2c55ac)
        disk(440,240,8,0xffffff)
        ring()
        assertNull(observe())
    }

    @Test fun overhangCanDropWithoutTravelAndDoesNotAcquireANumber() {
        val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
            V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
        val target=Reading(null,V(.001,.97),.0295,.35)
        val axis=V.direction(155.0)
        val white=Reading(0,target.center-axis*.35,.0295,.98)
        val d=Detection(table,holes,listOf(white,target),Indicators(aimAngle=155.0,pull=.45))
        val result=requireNotNull(PoolForecast.make(d,PoolCourse.baseline,MeasuredLaunch(1.4,4)))
        val line=requireNotNull(result.focus.board).lines.single { !it.cue }
        assertTrue(line.potted)
        assertEquals(1,line.index)
        assertEquals(target.center,line.points.first())
        val down=result.json(120).getJSONArray("potted")
        assertTrue((0 until down.length()).all { down.getInt(it)==0 })
        assertNull(d.balls.last().number)
    }

    @Test fun touchingPackRequiresEveryFaceAndRimOnThisFrame() {
        val disks=buildList {
            for (column in 0..4) for (row in 0..column)
                add((640+21*column) to (240+24*row-12*column))
        }
        assertNull(PoolVision.openingDisks(frame,table))
        for ((index,xy) in disks.withIndex()) {
            disk(xy.first,xy.second,13,0x161525)
            disk(xy.first,xy.second,11,0xe4892a)
            if (index<14) assertNull(PoolVision.openingDisks(frame,table))
        }
        val pack=requireNotNull(PoolVision.openingDisks(frame,table))
        assertEquals(15,pack.size)
        assertTrue(pack.all { it.number==null })
        val d=Detection(table,PoolPhysics.pockets,pack+Reading(0,V(.5,.5),.0295,.95),
            Indicators(aimAngle=0.0,pull=.5),PoolSurround(tray=0))
        assertTrue(d.packed)
        assertNull(BoardPlan.estimate(d,Model("1.0.2",Coefficients())))
        assertNull(PoolForecast.make(d,Model("1.0.2",Coefficients()),MeasuredLaunch(1.2,5)))
        assertEquals("BALL",PoolFocus.direction(d)?.end)
        val preview=PoolPreview(Model("1.0.2",Coefficients()))
        val opening=requireNotNull(preview.update(d,80,null,null,null)?.board)
        assertTrue(opening.contactOnly)
        assertTrue(opening.lines.single().cue)
        assertEquals(1,opening.contacts.size)
        val short=requireNotNull(preview.update(d,5,null,null,null)?.board)
        assertFalse(short.contactOnly)
        assertNull(short.target)
        assertTrue(short.contacts.isEmpty())
        disk(682,240,10,0x228abe)
        assertNull(PoolVision.openingDisks(frame,table))
    }
}
