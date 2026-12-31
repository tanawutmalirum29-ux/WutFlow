package com.wutflow.app.pool

import kotlin.math.abs

/** A short loss of the outline near rest may still leave two independent
 * observations of the same stop. This is never evidence of a continuous
 * trajectory, a bounce, a successful shot or a passing model. */
internal class SoloEndpoint(private val origin:Detection) {
    private var valid=true
    private var last:V?=null
    private var lastAt=0L
    private var missing=false
    private var returned=false
    private var still=0
    private var stillSince=0L
    private var readings=0

    fun observe(d:Detection?,at:Long,dt:Long,motion:Boolean) {
        if (!valid) return
        val table=d?.table
        val ref=origin.table
        if (d==null || table==null || d.ui.placing || !d.positionsOnly || d.pockets.size!=6 ||
            dt !in 1..350 || abs(table.l-ref.l)>3 || abs(table.r-ref.r)>3 ||
            abs(table.t-ref.t)>3 || abs(table.b-ref.b)>3 || d.balls.size>1) {
            valid=false
            return
        }
        val b=d.balls.singleOrNull()
        if (b!=null && (b.remembered || b.darkDisk || b.tint!=null || b.number!=null && b.number!=0)) {
            valid=false
            return
        }
        if (!motion) return
        val previous=last
        if (b==null || b.number!=0 || b.confidence<.74) {
            if (returned || readings<3 || previous==null || at-lastAt>650 ||
                origin.pockets.any { (it-previous).length()<.18 } ||
                b!=null && (b.center-previous).length()>.012) valid=false
            missing=true
            still=0
            return
        }
        if (missing) {
            if (previous==null || at-lastAt>650 || (b.center-previous).length()>.012) valid=false
            missing=false
            returned=true
        }
        if (returned) {
            if (still==0) stillSince=at
            if (previous==null || (b.center-previous).length()>.012) valid=false
            still++
        }
        readings++
        lastAt=at
        last=b.center
    }

    fun confirmed(stop:V)=valid && returned && !missing && still>=2 && lastAt-stillSince>=100 &&
        last?.let { (it-stop).length()<.001 }==true
}
