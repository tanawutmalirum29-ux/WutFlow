package com.wutflow.app

/**
 * One consent or capture at a time. A stale Activity/service callback cannot
 * release a later session's lease. The lease is process-local; a process
 * restart always requires new consent.
 */
class CaptureLease {
    // Different process instances must not accidentally reuse a token saved
    // in an Activity's Android state bundle after process death.
    private var sequence = java.util.concurrent.ThreadLocalRandom.current().nextLong(1,Long.MAX_VALUE / 2)
    private var pending = 0L
    private var running = 0L
    val active: Boolean @Synchronized get() = running != 0L
    val inProgress: Boolean @Synchronized get() = pending != 0L || running != 0L
    @Synchronized fun reserve(): Long? {
        if (pending != 0L || running != 0L) return null
        return (++sequence).also { pending = it }
    }
    @Synchronized fun isPending(token: Long): Boolean = token != 0L && pending == token
    @Synchronized fun claim(token: Long): Boolean {
        if (token == 0L || pending != token || running != 0L) return false
        pending = 0L
        running = token
        return true
    }
    @Synchronized fun releasePending(token: Long): Boolean {
        if (token == 0L || pending != token) return false
        pending = 0L
        return true
    }
    @Synchronized fun cancelPending(): Boolean {
        if (pending == 0L) return false
        pending = 0L
        return true
    }
    @Synchronized fun releaseActive(token: Long): Boolean {
        if (token == 0L || running != token) return false
        running = 0L
        return true
    }
}
