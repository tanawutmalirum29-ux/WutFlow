package com.wutflow.app.block

/** Pure queue invariants; used by runtime and local JVM tests. */
internal object WbCloudQueuePolicy {
    private val owner=Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    private val payload=Regex("[a-f0-9]{64}\\.json")
    fun canBind(bound:String?,candidate:String)=owner.matches(candidate)&&(bound==null||bound==candidate)
    fun canSend(fileName:String,receiptExists:Boolean,blockedExists:Boolean)=
        payload.matches(fileName)&&!receiptExists&&!blockedExists
}
