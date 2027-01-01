package com.wutflow.app.pool

/** Consent attempts are independent of the saved prediction preference.
 * A denied/revoked grant is never silently retried. A transient loss after a
 * working capture may request one new grant through the ordinary consent UI. */
internal class PoolPredictionLifecycle {
    private var attempted=false
    private var recovered=false
    fun canStart()=!attempted
    fun starting(){attempted=true}
    fun explicitEnable(){attempted=false;recovered=false}
    fun trainingEnded(){attempted=false;recovered=false}
    fun captureEnded(reason:String, predictionEnabled:Boolean) {
        if(predictionEnabled && !recovered && recoverable(reason)){
            attempted=false
            recovered=true
        }
    }
    companion object {
        fun visionPaused(hidden:Boolean,busy:Boolean,expanded:Boolean,passivePrediction:Boolean)=
            hidden || busy || (expanded && !passivePrediction)
    }
    private fun recoverable(reason:String)=reason.startsWith("ไม่พบเฟรมใหม่") ||
        reason.startsWith("เชื่อมภาพ WP ไม่สำเร็จ") ||
        reason.startsWith("บันทึกภาพ WP ไม่สำเร็จ") ||
        reason.startsWith("อ่านหรือบันทึกภาพไม่ได้") ||
        reason.startsWith("หยุดอัดวิดีโอ • ตรวจพื้นที่ว่าง") ||
        reason.startsWith("อัดวิดีโอไม่ได้")
}

/** When the compositor fails to deliver a frame, retry the existing display.
 * Do not turn a temporary still screen into a stop or a new consent request. */
internal class PoolFrameRecovery {
    private var misses=0
    fun recovered(){misses=0}
    fun retryDelay():Long {
        misses=(misses+1).coerceAtMost(8)
        return (200L*misses).coerceAtMost(1600L)
    }
}
