package com.wutflow.app

import kotlin.math.abs

/** Re-register the exact bed after the game closes a native tool, changes
 * crop pixels or recenters. This is not an action-success vote; only the
 * registered fresh bed may be inspected for actual per-cell evidence. */
internal object PostActionView {
    data class Registration(val field:VisibleWheatField,val shifted:Boolean)
    private fun dynamic(field:VisibleWheatField):ScanBox {
        val b=field.bounds()
        // Floating crop rewards and stars often rise above the field.
        return ScanBox(b.x-field.tileW/4,b.y-field.tileH*2,b.w+field.tileW/2,b.h+field.tileH*2)
    }
    fun register(bed:WheatBedLock,now:HarvestFrame,mask:ScanBox?,oldTool:ScanBox?,panel:ScanBox?,
                 expectedDrag:OverlayPoint?=null):Registration? {
        val field=bed.field
        val oldRegions=listOfNotNull(mask,oldTool,dynamic(field))
        fun compare(delta:ScreenPan,jitter:Int):Registration? {
            val projected=field.translated(delta.dx,delta.dy)
            val currentRegions=listOfNotNull(mask,panel,dynamic(projected))
            if(!ScreenCameraMotion.registeredOutsideRegions(bed.frame,now,oldRegions,currentRegions,delta,
                    jitter))return null
            return Registration(projected,abs(delta.dx)+abs(delta.dy)>0)
        }
        // Prefer exact static pixels (clear path), else estimate the actual
        // translation independently before projecting any previous geometry.
        if(expectedDrag==null)compare(ScreenPan(0,0,1.0),0)?.let{return it}
        val shift=ScreenCameraMotion.estimate(bed.frame,now,mask,expectedDrag)
        if(expectedDrag!=null){
            // A short swipe can coast more than 1.8x. The old code lost
            // the known bed even when the entire crop was still in view.
            // Accept independently registered textured background only;
            // a requested motion or Android callback never proves location.
            val candidates=listOfNotNull(shift).filter{WheatSearch.aligned(expectedDrag,it) ||
                WheatSearch.aligned(expectedDrag,it,true)}
            for(candidate in candidates)compare(candidate,(field.tileW/12).coerceIn(2,6))?.let{return it}
            val glide=CameraGlide.measure(bed.frame,now,mask,expectedDrag)
            if(glide!=null && WheatSearch.aligned(expectedDrag,glide,true))
                compare(glide,(field.tileW/12).coerceIn(2,6))?.let{return it}
            return null
        }
        return if(shift!=null)compare(shift,(field.tileW/9).coerceIn(2,8))
            else compare(ScreenPan(0,0,1.0),4)
    }
}
