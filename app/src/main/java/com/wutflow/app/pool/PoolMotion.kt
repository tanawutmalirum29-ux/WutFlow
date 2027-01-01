package com.wutflow.app.pool

import kotlin.math.*

/** Search hints only. Every reported centre must pass the ordinary full-resolution
 * edge, disk and cloth tests. Distant collisions fall back to the full detector. */
internal class MotionRegion(val frame:Detection,proposals:List<V>) {
    val box=frame.table
    val left=IntArray(box.h){box.w}
    val right=IntArray(box.h)
    init {
        for((i,b) in frame.balls.withIndex()) {
            val p=box.onScreen(b.center)
            val q=box.onScreen(proposals[i])
            // Allow extra deflection when a fast ball changes speed. Keep
            // the small stationary window around the other disks.
            val drift=min(.10*box.h,.30*(q-p).length())
            val pad=(box.h*max(.083,2.6*b.radius)+drift).roundToInt()
            val x0=max(1,min(p.x,q.x).toInt()-box.l-pad)
            val x1=min(box.w-1,max(p.x,q.x).toInt()-box.l+pad+1)
            val y0=max(1,min(p.y,q.y).toInt()-box.t-pad)
            val y1=min(box.h-1,max(p.y,q.y).toInt()-box.t+pad+1)
            for(y in y0 until y1) {
                left[y]=min(left[y],x0)
                right[y]=max(right[y],x1)
            }
        }
    }

    // Clipping part of a disk at an artificial search boundary biases the fit.
    fun contains(b:Reading):Boolean {
        val p=box.onScreen(b.center)
        val x=p.x.roundToInt()-box.l
        val y=p.y.roundToInt()-box.t
        val r=(max(b.radius,.03)*box.h*1.45).roundToInt()
        val lo=max(1,x-r)
        val hi=min(box.w-1,x+r+1)
        return (max(1,y-r)..min(box.h-2,y+r)).all { left[it]<=lo && right[it]>=hi }
    }

    companion object {
        fun project(p:V,velocity:V,seconds:Double,r:Double):V {
            val travel=velocity*seconds
            fun fold(x:Double,limit:Double)=when {
                x<r -> r+(r-x)
                x>limit-r -> limit-r-(x-limit+r)
                else -> x
            }.coerceIn(r,limit-r)
            return V(fold(p.x+travel.x,2.0),fold(p.y+travel.y,1.0))
        }
    }
}

/** Same pixels, same timestamps, no transfer of a gauge, cue or aim from an
 * earlier frame. No Android services are required for host replay. */
internal class MotionScanner(rememberTable:Boolean=false) {
    private val scratch=PoolVision.Scratch(if (rememberTable) PoolTableLock() else null)
    fun forgetTable() { scratch.layout?.reset() }
    fun profile(stamps:LongArray) { scratch.profile=stamps }
    private var refresh=0L
    private var expected=0
    var local=false
        private set
    var audit=FrameAudit()
        private set
    fun read(f:Pixels,ms:Long,prior:Detection?,tracks:PoolTracks,positionsOnly:Boolean,
             solo:Boolean,centrePractice:Boolean=false,allowRegion:Boolean=true):Detection? {
        local=false
        // The region for a temporarily lost ball cannot be reconstructed
        // from just the survivors. Re-scan the whole table until it returns.
        expected=if(prior==null)0 else max(expected,prior.balls.size)
        if(allowRegion && prior!=null && prior.balls.size==expected && ms-refresh in 1..650 && prior.table.h>=190 &&
            prior.positionsOnly && prior.balls.size in 1..16 && !prior.balls.any{it.remembered} &&
            PoolMouths.read(prior.pockets)?.recessed==true) {
            val region=tracks.region(prior,ms)
            if(region!=null) {
                audit=FrameAudit()
                val found=PoolVision.detect(f,audit,scratch,true,soloStroke=solo,region=region)
                if(found!=null && found.balls.size==prior.balls.size &&
                    found.balls.count{it.number==0 && it.confidence>=.74}==1 &&
                    found.balls.all(region::contains)) {
                    local=true
                    return found
                }
            }
        }
        audit=FrameAudit()
        refresh=ms
        val measured=PoolVision.detect(f,audit,scratch,positionsOnly,soloStroke=solo,centrePractice=centrePractice)
            ?: return null
        if (prior==null || scratch.layout==null || prior.table!=measured.table ||
            !audit.lockedTable && PoolMouths.read(measured.pockets)?.recessed!=true ||
            measured.ui.meter!=null || measured.ui.placing || measured.ui.aimAngle!=null ||
            measured.balls.any { it.number==0 && it.confidence>=.74 }) return measured
        // A foreground line can split the ivory face on a fast rebound.
        // Refit on these pixels only after both normal reads were unable
        // to supply a cue. Never move a previous position into a detection.
        return PoolVision.recoverMovingCue(f,measured,prior).also(audit::observed)
    }
}
