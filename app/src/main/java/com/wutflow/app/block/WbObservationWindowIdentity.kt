package com.wutflow.app.block

/** Read-only ownership epoch. A harmless change to WutFlow's own advisory
 * overlay is not a new game window. A different actual window, geometry,
 * lost/foreign foreground or service disconnect is a new epoch.
 * Namespace is separate from the strict Accessibility gesture epoch.
 * This class never grants input permission. */
internal class WbObservationWindowIdentity {
    private data class Key(val windowId:Int,val geometry:WbGeometry)
    private var key:Key?=null
    private var generation=Long.MAX_VALUE/2
    @Synchronized fun observe(windowId:Int,geometry:WbGeometry):Long{
        val next=Key(windowId,geometry)
        if(key!=next){
            generation++
            key=next
        }
        return generation
    }
    @Synchronized fun invalidate(){key=null}
    val active:Boolean @Synchronized get()=key!=null
}
