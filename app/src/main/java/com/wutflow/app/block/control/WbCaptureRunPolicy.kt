package com.wutflow.app.block.control

/** Recording and read-only Assist share the existing capture session.
 * A video session must never acquire the non-recording projection-recovery
 * path or an automatic gesture permit. */
internal data class WbCaptureRunPolicy(val recording:Boolean,val assist:Boolean,val closed:Boolean=false) {
    val displayAssist get()=assist&&!closed
    val recoverProjection get()=displayAssist&&!recording
    val canStartAuto get()=!recording&&!closed
    /** Retry only analyzer failures while the same positively verified
     * authorized game and existing encoder are still active. */
    fun recoverRecordingAnalysis(sameMovieTarget:Boolean,encoderActive:Boolean,blocked:Boolean,retries:Int):Boolean=
        displayAssist&&recording&&sameMovieTarget&&encoderActive&&!blocked&&retries in 0..2
}
