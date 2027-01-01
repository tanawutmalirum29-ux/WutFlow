package com.wutflow.app.block.control

/** Recording and read-only Assist share the existing capture session.
 * A video session never acquires non-recording projection recovery or the
 * signed field-test Auto permit. Explicit research Auto may share the
 * standard full-game legacy recording (strict foreground lease unchanged). */
internal data class WbCaptureRunPolicy(val recording:Boolean,val assist:Boolean,val closed:Boolean=false) {
    val displayAssist get()=assist&&!closed
    val recoverProjection get()=displayAssist&&!recording
    val canStartAuto get()=!recording&&!closed
    val canStartResearchAuto get()=!closed
    /** Retry only analyzer failures while the same positively verified
     * authorized game and existing encoder are still active. */
    fun recoverRecordingAnalysis(sameMovieTarget:Boolean,encoderActive:Boolean,blocked:Boolean,retries:Int):Boolean=
        displayAssist&&recording&&sameMovieTarget&&encoderActive&&!blocked&&retries in 0..2
}
