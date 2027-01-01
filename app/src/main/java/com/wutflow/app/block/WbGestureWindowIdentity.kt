package com.wutflow.app.block

/** Separate strict WB game-window epoch. A harmless *identified* own overlay
 * update is not a changed game window. Every event is still revalidated by
 * HarvestAccess (actual game root, active application ID, geometry and
 * no higher foreign overlapping window). Explicit foreign foreground or
 * unknown/foreign window changes revoke the lease even if transient.
 * No gesture permission is created here; dispatch independently checks
 * the foreground, path, all higher windows, and one-use controller lease.
 */
internal class WbGestureWindowIdentity {
    private data class Key(val windowId:Int,val geometry:WbGeometry,val ownWindows:Set<Int>)
    private var key:Key?=null
    private var generation=0L
    @Synchronized fun observe(windowId:Int,geometry:WbGeometry,ownWindows:Set<Int>):Long{
        val old=key
        if(old==null||old.windowId!=windowId||old.geometry!=geometry)generation++
        key=Key(windowId,geometry,ownWindows.toSet())
        return generation
    }
    @Synchronized fun invalidate(){key=null}
    val active:Boolean @Synchronized get()=key!=null
    @Synchronized fun knownWindow(windowId:Int):Boolean=key?.let{windowId==it.windowId||windowId in it.ownWindows}==true
}
