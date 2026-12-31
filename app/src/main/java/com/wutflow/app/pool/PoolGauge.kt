package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.roundToInt

/** WP's left control has two independent signals: the moving ivory tip and
 * the brightness of the yellow/red scale. Neither is the injected pointer.
 * The colour fit and its limits are documented in pool-vision/power-v1.md. */
internal data class GaugeSample(val rest:Bounds,val tip:Int,val idle:Boolean,val power:Double?) {
    val center get()=(rest.l+rest.r)/2
    val span get()=rest.h*ACTIVE_FRACTION
    // Only the current image's two verified rails and resting tip count.
    // A shaft detection alone can survive a release or a partially drawn cue.
    fun confirmsRest(ui:Indicators)=idle && tip==rest.t && rest==ui.meter &&
        !ui.placing && (ui.pull ?: 0.0) in 0.0.. .015
    companion object {
        const val ACTIVE_FRACTION=263.0/279.0
    }
}

internal fun powerBarHint(ui:Indicators,idle:Boolean):String? = when {
    (ui.pull ?: 0.0)>.015 -> "ปล่อยไม้กลับด้านบน"
    ui.meter==null -> "ไม่เห็นแถบแรงซ้าย"
    !idle -> "แถบแรงซ้าย • อ่านสีข้างไม้ไม่ชัด"
    ui.pull==null -> "รอแถบแรงซ้ายนิ่ง"
    else -> null
}

internal class PoolGauge {
    private var origin:Bounds?=null
    private var last=0L
    private var table:Bounds?=null

    fun read(f:Pixels,d:Detection?,ms:Long):GaugeSample? {
        val previous=table
        val b=d?.table
        if (ms-last !in 1..250 || b==null || previous==null ||
            abs(previous.l-b.l)>3 || abs(previous.t-b.t)>3 ||
            abs(previous.r-b.r)>3 || abs(previous.b-b.b)>3) origin=null
        last=ms
        table=b
        if (d==null || b==null) return null

        // A near-full shaft alone is not an idle bar. Check both rails,
        // top to bottom, and distinguish the dim rest state from a short pull.
        // The two narrow strips need not round in the same direction.
        // Match a whole column per side, never a patchwork across the cue.
        // Require yellow above and red below even with compression dropout.
        fun rails(m:Bounds,idle:Boolean):Boolean {
            val x=(m.l+m.r)/2
            val offset=(m.h*.025).roundToInt()
            if (offset<3 || m.t<0 || m.b>=f.h) return false
            for (sign in -1..1 step 2) {
                var matched=false
                for (dx in maxOf(3,offset-1)..offset+1) {
                    val side=x+sign*dx
                    if (side !in 0 until b.l || side in m.l..m.r) continue
                    var dim=0
                    var bright=0
                    for (i in 1..9) {
                        val c=f[side,m.t+m.h*i/10]
                        val red=c shr 16
                        val green=c shr 8 and 255
                        if (red<28 || (c and 255)>=red*.52 ||
                            i<=2 && green<=red*.52 || i>=8 && green>=red*.35) continue
                        if (red<84) dim=dim or (1 shl i) else bright=bright or (1 shl i)
                    }
                    // A bright scale on either side vetoes a false rest,
                    // even if a neighbouring column still looks dim.
                    if (idle && bright.countOneBits()>=7) return false
                    val votes=if (idle) dim else bright
                    if (votes.countOneBits()>=(if (dx==offset) 7 else 8) &&
                        votes and 0b110!=0 && votes and (3 shl 8)!=0) matched=true
                }
                if (!matched) return false
            }
            return true
        }
        val shaft=d.ui.meter
        if (shaft!=null && shaft.h in (b.h*.62).toInt()..(b.h*.86).toInt() &&
            shaft.t-b.t in 0..(b.h*.21).toInt() && rails(shaft,true)) {
            // The tip can already be moving while both rails still look
            // dim. Never re-zero partway down the same fixed slot.
            val ref=origin
            if (ref!=null && abs(ref.b-shaft.b)<=2 && abs(ref.l+ref.r-shaft.l-shaft.r)<=4 &&
                shaft.t>ref.t+2) return null
            origin=shaft
            return GaugeSample(shaft,shaft.t,true,null)
        }
        if (d.balls.count { it.number==0 && it.confidence>=.74 }!=1) return null
        val m=origin ?: return null
        if (!rails(m,false)) return null

        // Near maximum the wood disappears. Search the measured slot for
        // one white tip even when the ordinary shaft detector has no result.
        val x=(m.l+m.r)/2
        val half=maxOf(1,(m.h*.0072).roundToInt())
        var start=-1
        var tip=-1
        for (y in maxOf(0,m.t-m.h/25)..m.b) {
            var votes=0
            for (i in x-half..x+half) {
                val c=f[i,y]
                val r=c shr 16
                val g=c shr 8 and 255
                val blue=c and 255
                val low=minOf(r,g,blue)
                if (low>157 && maxOf(r,g,blue)-low<60) votes++
            }
            if (votes>half) {
                if (start<0) start=y
                if (tip>=0 && y-tip>maxOf(2,m.h/60)) return null
                tip=y
            }
        }
        if (start<0 || tip-start+1 !in maxOf(2,m.h/100)..maxOf(4,m.h/25) || tip<=m.t) return null
        val sample=GaugeSample(m,tip,false,null)
        val position=(tip-m.t)/sample.span
        if (position>1.025) return null
        // Sample the exposed yellow field, never the shaft or a painted
        // trajectory. Reject a skin or exposure inconsistent with the tip.
        val fullPatch=start>m.t+m.h*.112
        val y0=if (fullPatch) m.t+(.054*m.h).roundToInt() else m.t-(.018*m.h).roundToInt()
        val y1=if (fullPatch) m.t+(.10*m.h).roundToInt() else m.t+(.014*m.h).roundToInt()
        if (y0<0 || start<=y1+1) return sample
        val red=IntArray((y1-y0+1)*(2*half+1))
        var count=0
        for (y in y0..y1) for (i in x-half..x+half) {
            val c=f[i,y]
            val r=c shr 16
            if ((c and 255)<45 && (c shr 8 and 255)>r*.65) red[count++]=r
        }
        if (count<red.size*.8) return sample
        red.sort(0,count)
        val value=if (fullPatch) (red[count/2]-118.66)/134.29 else (red[count/2]-117.67)/135.70
        return sample.copy(power=value.takeIf { it in .0..1.025 && abs(position-it)<=.045 }?.coerceAtMost(1.0))
    }
}
