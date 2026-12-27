package com.wutflow.app

import java.nio.ByteBuffer

/** Cheap central-frame check before allocating a screenshot Bitmap. A wholly
 * transparent/near-black frame can be an uninitialized or protected display;
 * we do not try to bypass protection and cannot infer the exact reason.
 */
object FrameSample {
    fun visibleRgba(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): Boolean {
        require(width > 0 && height > 0 && pixelStride == 4 &&
            rowStride.toLong() >= width.toLong()*pixelStride)
        val last = (height-1).toLong()*rowStride + (width-1).toLong()*pixelStride + 3
        require(last < buffer.limit()) { "Incomplete RGBA frame" }
        // Ignore navigation/status bar edges, which may remain visible even
        // when the entire actual app surface is protected or not yet ready.
        for (y in 0 until 15) for (x in 0 until 15) {
            val px = ((width-1)*(.10 + .80*x/14)).toInt()
            val py = ((height-1)*(.10 + .80*y/14)).toInt()
            val i = py*rowStride+px*pixelStride
            if ((buffer.get(i+3).toInt() and 255) > 16 &&
                maxOf(buffer.get(i).toInt() and 255, buffer.get(i+1).toInt() and 255,
                    buffer.get(i+2).toInt() and 255) > 8) return true
        }
        return false
    }
}
