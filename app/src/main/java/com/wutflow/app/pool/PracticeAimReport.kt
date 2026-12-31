package com.wutflow.app.pool

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** Bounded, whole-clip counts. Only an accepted first segment starts a
 * drag. Keep partial attempts in the denominator for coverage, outside
 * the time-to-lock statistics. Never credit a pre-aligned cue. */
internal class PracticeAimReport {
    private data class Lock(val drags:Int,val ms:Long,val error:Int)
    private class Totals {
        var n=0
        var one=0
        var drags=0
        var ms=0L
        var worst=0
        fun add(lock:Lock) {
            n++
            if (lock.drags==1) one++
            drags+=lock.drags
            ms+=lock.ms
            worst=maxOf(worst,lock.error)
        }
        fun json()=JSONObject().put("locks",n).put("one_drag",one).put("locked_drags",drags)
            .put("lock_ms",ms).put("max_error_mdeg",worst)
    }
    private val all=Totals()
    private val first=Totals()
    private val recent=ArrayDeque<Lock>()
    var drags=0
        private set
    var parts=0
    var learned=0
    private var pending=0
    private var start:Long?=null
    fun abandon() { pending=0; start=null }
    fun down(at:Long) {
        if (start==null) start=at
        pending++
        drags++
        parts++
    }
    fun lock(at:Long,error:Double) {
        val since=start ?: return
        if (at<since || abs(error)>PoolAutoAim.TOLERANCE) return
        val lock=Lock(pending,at-since,(abs(error)*1000).roundToInt())
        all.add(lock)
        if (first.n<10) first.add(lock)
        if (recent.size==10) recent.removeFirst()
        recent.addLast(lock)
        abandon()
    }
    fun json()=if (drags==0) null else all.json().put("drags",drags).put("parts",parts)
        .put("learned",learned).put("first",first.json()).put("recent",Totals().apply { recent.forEach(::add) }.json())
}
