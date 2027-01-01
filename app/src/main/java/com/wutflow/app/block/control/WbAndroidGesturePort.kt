package com.wutflow.app.block.control

import android.os.SystemClock
import com.wutflow.app.HarvestAccess

/** Local-only WB-specific port. No permission or accessibility service is
 * created here; reuse the already-authorized WutFlow service. */
internal class WbAndroidGesturePort(private val confirmedPackage:String,private val observation:()->Boolean={false},
    private val gestureEnabled:()->Boolean={!observation()},private val diagnostic:(WbDragRequest,String)->Unit={_,_->}):WbGesturePort {
    override fun currentTarget():WbLiveTarget?=HarvestAccess.wbTarget(confirmedPackage,observation())?.let{WbLiveTarget(it.geometry,it.generation)}
    override fun dispatch(request:WbDragRequest,finished:(Boolean)->Unit):Boolean {
        if(!gestureEnabled()||observation()){diagnostic(request,"mode_not_auto");return false}
        return HarvestAccess.wbPerform(request,finished){diagnostic(request,it)}
    }
}
internal object WbAndroidControlClock:WbControlClock{
    override fun elapsedMs()=SystemClock.elapsedRealtime()
    override fun epochMs()=System.currentTimeMillis()
    /** Normalize the existing MediaProjection stamp to elapsedRealtime while
     * preserving actual measured age; never replace a stale stamp with now.
     */
    fun captureElapsedMs(stamp:Long):Long?{
        if(stamp<=0)return null
        val elapsed=SystemClock.elapsedRealtime()
        val age=minOf(kotlin.math.abs(elapsed-stamp),kotlin.math.abs(System.nanoTime()/1_000_000L-stamp))
        return (elapsed-age).takeIf{age<=1600 && it>0}
    }
}
