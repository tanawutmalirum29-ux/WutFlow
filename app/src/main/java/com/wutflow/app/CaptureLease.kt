package com.wutflow.app

/** Debug frames intentionally contain calibration UI and are not analysis input. */
enum class CaptureMode(val suffix: String) {
    NORMAL(""), DEBUG("-debug"), HARVEST("-live"), TEACH("-teach"), POOL("-pool"), GARDENS("-wg"), BLOCK("-wb"), RESEARCH("-research");
    companion object {
        fun isDebugFilename(name: String): Boolean = name.endsWith("-debug.png") ||
            name.endsWith("-debug.png.pending")
        fun analysisEligible(name: String): Boolean = name.endsWith(".png") && !isDebugFilename(name)
    }
}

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
    private var pendingMode = CaptureMode.NORMAL
    private var running = 0L
    val active: Boolean @Synchronized get() = running != 0L
    val inProgress: Boolean @Synchronized get() = pending != 0L || running != 0L
    @Synchronized fun reserve(mode: CaptureMode = CaptureMode.NORMAL): Long? {
        if (pending != 0L || running != 0L) return null
        pendingMode = mode
        return (++sequence).also { pending = it }
    }
    @Synchronized fun isPending(token: Long): Boolean = token != 0L && pending == token
    // The mode is committed when consent is requested, not accepted from
    // extras on the later service start (which could be stale/incorrect).
    @Synchronized fun claimMode(token: Long): CaptureMode? {
        if (token == 0L || pending != token || running != 0L) return null
        val mode = pendingMode
        pending = 0L
        pendingMode = CaptureMode.NORMAL
        running = token
        return mode
    }
    fun claim(token: Long): Boolean = claimMode(token) != null
    @Synchronized fun releasePending(token: Long): Boolean {
        if (token == 0L || pending != token) return false
        pending = 0L
        pendingMode = CaptureMode.NORMAL
        return true
    }
    @Synchronized fun cancelPending(): Boolean {
        if (pending == 0L) return false
        pending = 0L
        pendingMode = CaptureMode.NORMAL
        return true
    }
    @Synchronized fun releaseActive(token: Long): Boolean {
        if (token == 0L || running != token) return false
        running = 0L
        return true
    }
}
