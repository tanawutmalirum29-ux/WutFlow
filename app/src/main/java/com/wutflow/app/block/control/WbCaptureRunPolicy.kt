package com.wutflow.app.block.control

/** Recording and read-only Assist share the existing capture session.
 * A video session must never acquire the non-recording projection-recovery
 * path or an automatic gesture permit. */
internal data class WbCaptureRunPolicy(val recording:Boolean,val assist:Boolean,val closed:Boolean=false) {
    val displayAssist get()=assist&&!closed
    val recoverProjection get()=displayAssist&&!recording
    val canStartAuto get()=!recording&&!closed
}
