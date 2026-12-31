package com.wutflow.app.pool

import kotlin.math.roundToInt

/** A flash is evidence about a position for this turn only. Sampling the
 * outside of the disk avoids its stripe, printed number and specular spot. */
internal class PoolTurnRings {
    private var previous=emptyList<Reading>()
    private var table:Bounds?=null
    private val confirmed=mutableListOf<Reading>()
    val targets:List<Reading> get()=confirmed

    fun reset() {
        previous=emptyList()
        confirmed.clear()
        table=null
    }

    // Observe before the ordinary stability gate. The flash can already be
    // over when the post-shot result is committed or the bar is confirmed.
    fun observe(image:Pixels,d:Detection):Boolean {
        val old=table
        if (old!=null && !sameTable(old,d.table)) reset()
        table=d.table
        if (!d.positionsOnly || d.packed || d.ui.placing || d.ui.aimAngle==null) {
            previous=emptyList()
            return false
        }
        val hits=d.balls.filter { b ->
            b.number!=0 && !b.remembered && b.radius in .014.. .04 &&
                confirmed.none { near(it,b) } && outline(image,d.table,b)
        }
        var changed=false
        for (b in hits) if (previous.any { near(it,b) } && confirmed.none { near(it,b) }) {
            confirmed.add(b)
            changed=true
        }
        previous=hits
        return changed
    }

    private fun near(a:Reading,b:Reading)=(a.center-b.center).length()<a.radius*.65

    private fun outline(image:Pixels,table:Bounds,b:Reading):Boolean {
        val center=GuideInk.pixel(table,b.center)
        val radius=b.radius*table.h
        if (radius<5) return false
        fun white(axis:V,scale:Double):Boolean {
            val x=(center.x+axis.x*scale*radius).roundToInt()
            val y=(center.y+axis.y*scale*radius).roundToInt()
            if (x !in 0 until image.w || y !in 0 until image.h) return false
            val rgb=image[x,y]
            val r=rgb shr 16
            val g=rgb shr 8 and 255
            val blue=rgb and 255
            val low=minOf(r,g,blue)
            return low>=190 && maxOf(r,g,blue)-low<=52
        }
        var misses=0
        for (axis in directions) {
            // A thin, nearly complete annulus. Reject text, broad white
            // patches, adjacent rings and the game's line through a disk.
            val rim=white(axis,1.25) || white(axis,1.16) || white(axis,1.34)
            if ((!rim || white(axis,1.60)) && ++misses>6) return false
        }
        return true
    }

    companion object {
        private val directions=Array(24) { V.direction(it*15.0) }
        private fun sameTable(a:Bounds,b:Bounds)=kotlin.math.abs(a.l-b.l)<=3 &&
            kotlin.math.abs(a.t-b.t)<=3 && kotlin.math.abs(a.r-b.r)<=3 && kotlin.math.abs(a.b-b.b)<=3
    }
}
