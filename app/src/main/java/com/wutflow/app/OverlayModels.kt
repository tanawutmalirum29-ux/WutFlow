package com.wutflow.app

import kotlin.math.roundToInt

/** Position is independent of pixels, screen rotation, and panel/bubble size. */
data class OverlayPosition(val x: Float = .92f, val y: Float = .42f) {
    fun safe() = OverlayPosition(unit(x, .92f), unit(y, .42f))
    private fun unit(value: Float, fallback: Float) =
        if (value.isFinite()) value.coerceIn(0f, 1f) else fallback
}

data class OverlayPoint(val x: Int, val y: Int)

class OverlayBounds(val screenWidth: Int, val screenHeight: Int, windowWidth: Int, windowHeight: Int) {
    val orientationKey get() = if (screenWidth > screenHeight) "landscape" else "portrait"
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

/** Conservative screen-space collision check. Each finger has its own path. */
internal object ControlPaths {
    fun intersects(bounds: ScanBox, paths: List<List<OverlayPoint>>): Boolean {
        val pad = 4
        return paths.any { path ->
            path.indices.any { i ->
                val a = path[i]
                val b = path[maxOf(0,i-1)]
                bounds.overlaps(ScanBox(minOf(a.x,b.x)-pad,minOf(a.y,b.y)-pad,
                    kotlin.math.abs(a.x-b.x)+2*pad+1,kotlin.math.abs(a.y-b.y)+2*pad+1))
            }
        }
    }
}
