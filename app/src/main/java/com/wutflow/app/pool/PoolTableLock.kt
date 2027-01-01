package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Keep one measured play table per scanner, never a ball, UI
 * control, guide, angle or image. Two independent full scans must agree.
 * A stick can split a well for the entire turn, so confidence comes from
 * the current cloth and four seams, not a timeout or the last fitted well.
 */
internal class PoolTableLock {
    private var candidate:PoolVision.TableEvidence?=null
    private var locked:PoolVision.TableEvidence?=null
    private var width=0
    private var height=0

    fun reset() {
        candidate=null
        locked=null
    }

    fun observe(f:Pixels,table:PoolVision.TableEvidence?) {
        val prior=candidate
        reset()
        if (table==null || table.pale || !table.glossySeam || table.box.h<190) return
        val wells=PoolMouths.read(table.holes) ?: return
        if (!wells.recessed || wells.obscuredCorner!=null ||
            table.holes.indices.any { PoolMouths.slot(table.holes[it])!=it } || !sameCloth(f,table) ||
            visibleWells(f,table)!=63) return
        val same=width==f.w && height==f.h && prior!=null && prior.box==table.box &&
            table.holes.indices.all { (table.holes[it]-prior.holes[it]).length()<.006 }
        width=f.w
        height=f.h
        if (same) locked=table else candidate=table
    }

    /** The mask still counts only wells supported in this frame. */
    fun current(f:Pixels,audit:FrameAudit):PoolVision.TableEvidence? {
        val table=locked ?: return null
        if (width==f.w && height==f.h && sameCloth(f,table)) {
            val mask=visibleWells(f,table)
            if (mask.countOneBits()>=5) {
                audit.box=table.box
                audit.mask=mask
                audit.felt=table.surface::matches
                audit.lockedTable=true
                return table
            }
        }
        reset()
        return null
    }

    private fun sameCloth(f:Pixels,table:PoolVision.TableEvidence):Boolean {
        val b=table.box
        val cloth=table.surface
        val stride=if (cloth.neutral) maxOf(1,f.h/480) else 1
        val margin=4*stride
        if (b.l<margin || b.t<margin || b.r+margin>=f.w || b.b+margin>=f.h) return false
        var felt=0
        for (y in 1..9) for (x in 1..17)
            if (cloth.matches(f[b.l+x*b.w/18,b.t+y*b.h/10])) felt++
        if (felt<100) return false
        // Check the contrast across the original seam, independently on
        // each rail. Sampling the blue surround alone also matches felt.
        for (side in 0..3) {
            val horizontal=side<2
            val step=if (side%2==0) stride else -stride
            var votes=0
            for (i in 2..22) {
                val x=if (horizontal) b.l+i*b.w/24 else if (side==2) b.l else b.r
                val y=if (!horizontal) b.t+i*b.h/24 else if (side==0) b.t else b.b
                val dx=if (horizontal) 0 else step
                val dy=if (horizontal) step else 0
                val a=f[x-dx,y-dy]
                val c=f[x+dx,y+dy]
                if (cloth.blue) {
                    if ((a shr 8 and 255)+(a and 255)-(c shr 8 and 255)-(c and 255)>48) votes++
                } else if (cloth.neutral) {
                    if (peak(a)>67 && peak(c)<35 && cloth.matches(f[x+4*dx,y+4*dy])) votes++
                } else if (cloth.matches(f[x-4*dx,y-4*dy]) && abs(peak(a)-peak(c))>16) votes++
            }
            if (votes<11) return false
        }
        return true
    }

    private fun peak(c:Int)=maxOf(c shr 16,c shr 8 and 255,c and 255)

    private fun visibleWells(f:Pixels,table:PoolVision.TableEvidence):Int {
        val r=table.box.h*.025
        // On charcoal cloth a generic dark-pixel vote also matches
        // the playfield. Require the same black core as the full scan.
        val threshold=if (table.surface.neutral) 8 else 66
        var mask=0
        for ((slot,well) in table.holes.withIndex()) {
            val p=table.box.onScreen(well)
            var votes=0
            for (v in rim) {
                val x=(p.x+v.x*r).roundToInt()
                val y=(p.y+v.y*r).roundToInt()
                if (x in 0 until f.w && y in 0 until f.h && peak(f[x,y])<threshold) votes++
            }
            if (votes>=11) mask=mask or (1 shl slot)
        }
        return mask
    }

    private companion object {
        val rim=List(16) { V.direction(it*22.5) }
    }
}
