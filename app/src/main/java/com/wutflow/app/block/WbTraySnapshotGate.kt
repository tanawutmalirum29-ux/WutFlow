package com.wutflow.app.block

/** Image-only discovery: one new visible tray signature, never a frame stream.
 * An uncertain/partial read or canceled drag is not proof of a refill. This
 * intentionally deduplicates identical ordered triples within a session; it is not
 * a distribution/continuity measurement. Commit only after durable storage. */
internal class WbTraySnapshotGate {
    private val seen=mutableSetOf<String>()
    private var pending:String?=null
    var saved=0;private set
    fun reserve(key:String):Boolean {
        if(key.isBlank()||pending!=null||key in seen||seen.size>=4096)return false
        pending=key;return true
    }
    fun finish(key:String,success:Boolean){
        if(pending!=key)return
        if(success){seen+=key;saved++}
        pending=null
    }
}
