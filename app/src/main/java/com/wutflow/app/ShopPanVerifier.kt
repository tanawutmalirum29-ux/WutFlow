package com.wutflow.app

import kotlin.math.abs

/** Camera evidence only. A success callback is not proof of a changed view.
 * Does not dispatch input or authorize any shop transaction. */
internal class ShopPanVerifier {
    sealed interface Result {
        data object Waiting : Result
        data object Stationary : Result
        data object Unverified : Result
        data class Confirmed(val motion: ScreenPan, val extended:Boolean) : Result
    }
    private var checks = 0
    private var sawMotion = false
    private var priorView: HarvestFrame? = null
    private var priorMotion: ScreenPan? = null
    private var priorExtended = false

    fun reset() {
        checks=0; sawMotion=false; priorView=null; priorMotion=null; priorExtended=false
    }

    fun observe(before:HarvestFrame,view:HarvestFrame,mask:ScanBox?,drag:OverlayPoint):Result {
        if (view === priorView) return Result.Waiting
        val normal=ScreenCameraMotion.estimate(before,view,mask,drag)
        val stationary=ScreenCameraMotion.stationary(before,view,mask)
        val extended=normal==null && !stationary ||
            normal!=null && !WheatSearch.aligned(drag,normal) && WheatSearch.aligned(drag,normal,true)
        val candidate=if(extended) {
            val glide=CameraGlide.measure(before,view,mask,drag) ?:
                CameraGlide.confirmSettled(priorMotion.takeIf{priorExtended},priorView,normal,view,mask)
            glide?.takeIf{ normal==null || abs(normal.dx-it.dx)+abs(normal.dy-it.dy)<=maxOf(6,view.h/60) }
        } else normal
        val valid=candidate?.takeIf{WheatSearch.aligned(drag,it,extended)}
        val previous=priorMotion
        val settled=priorView?.let{ScreenCameraMotion.stationary(it,view,mask)}==true
        if(valid!=null && previous!=null && settled && extended==priorExtended &&
            abs(valid.dx-previous.dx)+abs(valid.dy-previous.dy)<=maxOf(4,view.h/80)) {
            return Result.Confirmed(valid,extended)
        }
        if (valid!=null) sawMotion=true
        if (++checks>=5) {
            // Only a genuinely unchanged, textured view may be used for the
            // existing stationary-recovery path. Ambiguous movement stops.
            return if(stationary && !sawMotion && settled) Result.Stationary else Result.Unverified
        }
        priorMotion=valid
        priorView=view
        priorExtended=extended && valid!=null
        return Result.Waiting
    }
}
