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
        if (!isAttachedToWindow || sampling || busy || width == 0 || height == 0) return false
        serial++
        sampling = true
        waiting = ready
        invalidate()
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!sampling) {
            super.dispatchDraw(canvas)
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
        waiting = null
        serial++
        invalidate()
    }

    override fun onDetachedFromWindow() {
        restore()
        fingerDown = false
        super.onDetachedFromWindow()
    }
}
