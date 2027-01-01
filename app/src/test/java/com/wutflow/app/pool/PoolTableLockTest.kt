package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

/** Isolate the optical gates. End-to-end measurements use the private WP replay. */
class PoolTableLockTest {
    private val box=Bounds(122,136,901,525)
    private val wells=listOf(V(-.02026,-.01378),V(.99872,-.04627),V(2.01972,-.01327),
        V(-.02008,1.02171),V(.9994,1.03775),V(2.0077,1.01542))
    private val table=PoolVision.TableEvidence(box,wells,PoolVision.Cloth(),false,true)
    private val lock=PoolTableLock()
    private val cloth=0x268baa
    private fun pixels(hidden:Set<Int> = emptySet(),dx:Int=0,width:Int=1024):Pixels {
        val f=Pixels(width,576,IntArray(width*576) { 0x8f3016 })
        for (y in box.t..box.b) for (x in box.l..box.r)
            f.rgb[y*width+x+dx]=cloth
        for (x in box.l..box.r) {
            f.rgb[(box.t-1)*width+x+dx]=0x53c6f2
            f.rgb[(box.b+1)*width+x+dx]=0x53c6f2
        }
        for (y in box.t..box.b) {
            f.rgb[y*width+box.l-1+dx]=0x53c6f2
            f.rgb[y*width+box.r+1+dx]=0x53c6f2
        }
        for ((i,p) in wells.withIndex()) {
            if (i in hidden) continue
            val c=box.onScreen(p)
            for (y in -14..14) for (x in -14..14) if (x*x+y*y<=196)
                f.rgb[(c.y.roundToInt()+y)*width+c.x.roundToInt()+x+dx]=0x14120f
        }
        return f
    }

    @Test fun oneCoveredWellDoesNotChangePhysicsOrManufactureAVote() {
        val clear=pixels()
        lock.observe(clear,table)
        assertNull(lock.current(clear,FrameAudit()))
        lock.observe(pixels(),table)
        for (i in wells.indices) {
            val f=pixels(setOf(i))
            repeat(20) {
                val audit=FrameAudit()
                val current=requireNotNull(lock.current(f,audit))
                assertEquals(wells,current.holes)
                assertTrue(requireNotNull(PoolMouths.read(current.holes)).recessed)
                assertTrue(audit.lockedTable)
                assertEquals(63 xor (1 shl i),audit.mask)
            }
        }
        lock.reset()
        assertNull(lock.current(clear,FrameAudit()))
    }

    @Test fun shiftResizeBlackoutLostSeamsAndTwoLostWellsInvalidateBeforeUse() {
        val clear=pixels()
        val lostRail=pixels()
        for (x in box.l..box.r) lostRail.rgb[(box.t-1)*lostRail.w+x]=cloth
        for (invalid in listOf(pixels(dx=5),pixels(width=1040),pixels(setOf(0,2)),lostRail,
                Pixels(1024,576,IntArray(1024*576)))) {
            repeat(2) { lock.observe(clear,table) }
            assertNotNull(lock.current(clear,FrameAudit()))
            assertNull(lock.current(invalid,FrameAudit()))
            assertNull(lock.current(clear,FrameAudit()))
        }
    }

    @Test fun splitMouthFlushLayoutAndIncompleteMeasurementsCannotSeedALock() {
        val clear=pixels()
        val split=wells.toMutableList().apply { this[0]=V(.01466,-.03781) }
        for (bad in listOf(table.copy(holes=split),table.copy(holes=wells.drop(1)),
                table.copy(holes=PoolPhysics.pockets),table.copy(holes=wells.reversed()),
                table.copy(glossySeam=false),table.copy(pale=true),null)) {
            lock.reset()
            lock.observe(clear,table)
            lock.observe(clear,bad)
            assertNull(lock.current(clear,FrameAudit()))
            lock.observe(clear,table)
            assertNull(lock.current(clear,FrameAudit()))
        }
    }

    @Test fun freshBandScanFindsAnAddedBlockerBeforeItCanBeUsedForAim() {
        val f=Pixels(1024,576,IntArray(1024*576){cloth})
        val bands=PoolVision.StillBands()
        bands.measure(f,box,table.surface)
        assertTrue(bands.left.indices.all { bands.left[it]>=bands.right[it] })
        for (y in -10..10) for (x in -10..10) if (x*x+y*y<=100)
            f.rgb[(333+y)*f.w+506+x]=0xff6600
        bands.measure(f,box,table.surface)
        for (y in 323..343) {
            assertTrue(bands.left[y-box.t]<=496-box.l)
            assertTrue(bands.right[y-box.t]>516-box.l)
        }
        assertTrue(bands.left.count { it==box.w }>box.h/2)
    }
}
