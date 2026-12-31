package com.wutflow.app

import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * W stays mounted, with identical input bounds, scroll position and stop action.
 * Only its drawing is omitted during a vision sample. Never set NOT_TOUCHABLE
 * here: a finger pressing Stop must not reach the game underneath it.
 */
internal class LiveControlWindow(context: Context) : FrameLayout(context) {
    private var fingerDown = false
    private var settledAt = 0L
    val busy: Boolean get() = fingerDown || SystemClock.uptimeMillis() < settledAt
    private var waiting: (() -> Unit)? = null
    private var sampling = false
    private var visibleSample = false
    private var restoring = false
    private var serial = 0L

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> fingerDown = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                fingerDown = false
                settledAt = SystemClock.uptimeMillis() + 280L
            }
        }
        return super.dispatchTouchEvent(event)
    }

    /** A click confined to a stationary child doesn't move or expand the strip. */
    fun resumeAfterTap() {
        if (!fingerDown) settledAt=0L
    }

    fun sample(ready: () -> Unit): Boolean {
        if (!isAttachedToWindow || sampling || restoring || busy || width == 0 || height == 0) return false
        serial++
        sampling = true
        visibleSample = false
        waiting = ready
        invalidate()
        return true
    }

    /** Active AI uses the small visible bubble as a vision exclusion mask.
     * Its compositor pixels and input bounds stay unchanged across samples. */
    fun sampleVisible(ready: () -> Unit): Boolean {
        if (!isAttachedToWindow || sampling || restoring || busy || width == 0 || height == 0) return false
        serial++
        val current = serial
        sampling = true
        visibleSample = true
        postOnAnimation {
            if (sampling && visibleSample && serial == current && isAttachedToWindow) ready()
        }
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!sampling || visibleSample) {
            super.dispatchDraw(canvas)
            // Always submit the real panel at least once between two samples.
            restoring = false
            return
        }
        val afterDraw = waiting ?: return
        waiting = null
        val current = serial
        // Draw completion on the UI thread does not imply that the compositor
        // has latched the transparent buffer. On hardware rendering, wait for a
        // committed frame before allowing the caller to sample the display.
        // The following animation tick allows SurfaceFlinger to present it.
        val presented = Runnable {
            postOnAnimation {
                postDelayed({
                    if (sampling && serial == current && isAttachedToWindow) afterDraw()
                }, 32L)
            }
        }
        if (Build.VERSION.SDK_INT >= 29 && isHardwareAccelerated && viewTreeObserver.isAlive) {
            // Register while recording this transparent draw and force a
            // following transparent frame in case the current one is submitted
            // before the observer can register its callback.
            viewTreeObserver.registerFrameCommitCallback(presented)
            postInvalidateOnAnimation()
        } else {
            // Software rendering has no frame-commit callback.
            postOnAnimation { presented.run() }
        }
    }

    fun restore() {
        if (!sampling) return
        sampling = false
        if (visibleSample) {
            visibleSample = false
            waiting = null
            serial++
            return
        }
        restoring = true
        waiting = null
        serial++
        invalidate()
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        restore()
        restoring = false
        fingerDown = false
        super.onDetachedFromWindow()
    }
}
