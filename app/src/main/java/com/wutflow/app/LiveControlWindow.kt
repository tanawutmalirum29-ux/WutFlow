package com.wutflow.app

import android.content.Context
import android.graphics.Canvas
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
        // Wait for this transparent buffer to be submitted before asking
        // MediaProjection for a fresh frame. Ignore late callbacks after Stop.
        postOnAnimation {
            postDelayed({
                if (sampling && serial == current && isAttachedToWindow) afterDraw()
            }, 16L)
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
