package com.wutflow.app

import kotlin.math.roundToInt

/** Position is independent of pixels, screen rotation, and panel/bubble size. */
data class OverlayPosition(val x: Float = .92f, val y: Float = .42f) {
    fun safe() = OverlayPosition(unit(x, .92f), unit(y, .42f))
    private fun unit(value: Float, fallback: Float) =
        if (value.isFinite()) value.coerceIn(0f, 1f) else fallback
}

data class OverlayPoint(val x: Int, val y: Int)

class OverlayBounds(screenWidth: Int, screenHeight: Int, windowWidth: Int, windowHeight: Int) {
    private val maxX = (screenWidth - windowWidth).coerceAtLeast(0)
    private val maxY = (screenHeight - windowHeight).coerceAtLeast(0)
    fun clamp(x: Int, y: Int) = OverlayPoint(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    fun project(position: OverlayPosition): OverlayPoint {
        val p = position.safe()
        return clamp((p.x * maxX).roundToInt(), (p.y * maxY).roundToInt())
    }
    fun normalize(point: OverlayPoint, fallback: OverlayPosition = OverlayPosition()): OverlayPosition {
        val p = clamp(point.x, point.y)
        val old = fallback.safe()
        return OverlayPosition(if (maxX == 0) old.x else p.x.toFloat() / maxX,
            if (maxY == 0) old.y else p.y.toFloat() / maxY)
    }
    fun dock(position: OverlayPosition): OverlayPosition {
        val p = position.safe()
        return p.copy(x = if (p.x < .5f) 0f else 1f)
    }
}

/**
 * Process-wide capture gate, independent of whether the W service is alive.
 * Only a real consent/capture owner suspends/releases it. A launch request
 * alone has a revocable token, so a silently denied Activity launch can recover.
 */
class OverlayCaptureGate {
    private val random = java.security.SecureRandom()
    private var previousToken = 0L
    private var consentToken = 0L
    private var suspended = false

    @Synchronized
    fun requestConsent(): Long? {
        if (suspended || consentToken != 0L) return null
        // Avoid reusing an old Android consent intent's token after process restart.
        var token: Long
        do { token = random.nextLong() and Long.MAX_VALUE } while (token == 0L || token == previousToken)
        previousToken = token
        consentToken = token
        return token
    }

    @Synchronized
    fun isConsentValid(token: Long): Boolean = token != 0L && consentToken == token

    @Synchronized
    fun abandonConsent(token: Long): Boolean {
        if (suspended || !isConsentValid(token)) return false
        consentToken = 0L
        return true
    }

    @Synchronized
    fun invalidateConsent() { consentToken = 0L }

    @Synchronized
    fun hold() { suspended = true }

    @Synchronized
    fun isSuspended(): Boolean = suspended

    @Synchronized
    fun release(): Boolean {
        if (!suspended) return false
        suspended = false
        consentToken = 0L
        return true
    }
}

enum class OverlayRunStatus { IDLE, RUNNING, PAUSED, STOPPED, COMPLETE, FAILED }

/** One bounded sandbox run. No Android input injection, network, or game state. */
class OverlaySandboxRun {
    var status = OverlayRunStatus.IDLE
        private set
    var plan = WorkflowPlan()
        private set
    var farm = FarmState()
        private set
    var completed = 0
        private set
    var failure: FarmMessage? = null
        private set

    fun start(newPlan: WorkflowPlan): Boolean {
        if (status == OverlayRunStatus.RUNNING || status == OverlayRunStatus.PAUSED ||
            newPlan.actions.isEmpty()) return false
        plan = newPlan
        farm = FarmState()
        completed = 0
        failure = null
        status = OverlayRunStatus.RUNNING
        return true
    }

    fun pause() {
        if (status == OverlayRunStatus.RUNNING) status = OverlayRunStatus.PAUSED
    }

    fun resume(): Boolean {
        if (status != OverlayRunStatus.PAUSED) return false
        status = OverlayRunStatus.RUNNING
        return true
    }

    fun stop() {
        if (status == OverlayRunStatus.RUNNING || status == OverlayRunStatus.PAUSED)
            status = OverlayRunStatus.STOPPED
    }

    /** A different selected profile must not display the last run's progress. */
    fun clearFinished(): Boolean {
        if (status == OverlayRunStatus.RUNNING || status == OverlayRunStatus.PAUSED) return false
        status = OverlayRunStatus.IDLE
        plan = WorkflowPlan()
        farm = FarmState()
        completed = 0
        failure = null
        return true
    }

    fun tick() {
        if (status != OverlayRunStatus.RUNNING) return
        val action = plan.actions.getOrNull(completed)
        if (action == null) { status = OverlayRunStatus.COMPLETE; return }
        val result = FarmEngine.act(farm, action)
        if (!result.success) {
            failure = result.message
            status = OverlayRunStatus.FAILED
            return
        }
        farm = result.state
        completed++
        if (completed == plan.actions.size) status = OverlayRunStatus.COMPLETE
    }
}
