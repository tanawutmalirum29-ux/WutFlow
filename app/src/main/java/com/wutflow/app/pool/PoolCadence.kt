package com.wutflow.app.pool

/** Main-thread scheduling only. Measure receipt through worker completion,
 * including queuing. The MP4 surface needs an interval of its own. */
internal class PoolCadence(val capacity:Int=2) {
    private var cost=35L
    private var active=false
    private var tracking=false

    fun complete(ms:Long,live:Boolean,motion:Boolean=false) {
        tracking=motion
        active=live
        // Back off quickly on a busy worker and ease back when it recovers.
        val elapsed=ms.coerceIn(0L,180L)
        cost=if (elapsed>cost) (elapsed+cost)/2 else (3*cost+elapsed)/4
    }

    fun recordDelay(warm:Boolean,pending:Int):Long=when {
        warm -> 150L
        // A one-slot lab queue already waits for completion. The two-slot
        // recorder must still back off if the worker is falling behind.
        tracking && (capacity==1 || pending<capacity) -> (cost+3).coerceIn(16L,140L)
        pending>=capacity -> maxOf(85L,cost)
        !active -> maxOf(80L,cost)
        else -> (cost+12L).coerceIn(50L,140L)
    }

    // Without recording the service schedules AFTER completion. Subtract
    // the work already done so it is not paid twice on the local path.
    fun localDelay():Long=if(tracking)(17L-cost).coerceIn(2L,16L) else (52L-cost).coerceIn(12L,35L)
}
