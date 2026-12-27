package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot

/** Reopen a draft from a displaced viewpoint without the live tracker's pose or keyframes. */
internal class MapCheck {
    private var verifier: FarmTracker? = null
    private var previous: FarmPlan? = null
    private var reference: BoardFrame? = null
    fun pause() { verifier = null }

    fun verify(plan: FarmPlan, live: FarmReading, frame: HarvestFrame, mask: FrameMask?): Boolean {
        val now = live.pose
        if (now==null || !live.ready || (live.reference==null && !plan.restorable) ||
            hypot(now.x+(now.scale-1)/2,now.y+(now.scale-1)/2)<.035) {
            pause()
            return false
        }
        if (previous !== plan || reference!=live.reference || verifier==null) {
            previous = plan
            reference = live.reference
            verifier = FarmTracker(live.reference,restoring=true)
        }
        val cold = requireNotNull(verifier).read(frame,mask,registry=plan)
        val pose = cold.pose ?: return false
        return cold.ready && (cold.boardMatched || cold.anchors>=2 || cold.recentAnchor) && agrees(plan,now,pose)
    }

    companion object {
        fun agrees(plan: FarmPlan,a: FarmPose,b: FarmPose): Boolean {
            if (abs(a.scale/b.scale-1)>.02) return false
            for (x in 0..1_000_000 step 500_000) for (y in 0..1_000_000 step 500_000) {
                val p = CalibrationPoint(x,y)
                val (u,v) = plan.coordinates(p,a)
                val (r,s) = plan.coordinates(p,b)
                if (hypot(u-r,v-s)>.1) return false
            }
            return true
        }
    }
}

internal class FrameTimes {
    private var cursor = 0
    private val recent = LongArray(120)
    var frames = 0
        private set
    private var started = 0L
    private var lost = 0L
    var firstFix: Long? = null
        private set
    var recovered: Long? = null
        private set

    fun record(now: Long,elapsed: Long,ready: Boolean) {
        if (frames==0) started=now-elapsed
        recent[cursor] = elapsed
        cursor=(cursor+1)%recent.size
        frames++
        if (ready) {
            if (firstFix==null) firstFix=now-started
            if (lost>0) recovered=now-lost
            lost=0
        } else if (firstFix!=null && lost==0L) lost=now
    }
    fun report(): String {
        if (frames==0) return "—"
        val sorted=recent.copyOf(minOf(frames,recent.size)).sorted()
        fun percentile(p: Int)=sorted[(p*sorted.size+99)/100-1]
        return "p50 " + percentile(50) + " · p95 " + percentile(95) + " ms · n " + frames
    }
}
