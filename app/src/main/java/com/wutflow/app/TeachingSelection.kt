package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Screen-space selection. Only PAN releases touch input to the app beneath W. */
internal enum class TeachingTool { DRAW, ADJUST, PAN }

internal class TeachingSelection {
    var tool = TeachingTool.DRAW
        private set
    var box: CropRegion? = null
        private set
    private var previous: CropRegion? = null
    private var original: CropRegion? = null
    private var startX = 0
    private var startY = 0
    private var cornerX: Int? = null
    private var cornerY: Int? = null
    private var dragging = false
    val canUndo get() = previous != null
    val panning get() = tool == TeachingTool.PAN

    fun choose(next: TeachingTool) {
        cancel()
        if (next == TeachingTool.PAN) reset()
        tool = if (next == TeachingTool.ADJUST && box == null) TeachingTool.DRAW else next
    }

    fun reset() {
        tool = TeachingTool.DRAW
        dragging = false
        original = null
        previous = null
        box = null
    }

    fun select(region: CropRegion?) {
        if (panning) return
        dragging = false
        original = null
        if (region != box) {
            previous = box
            box = region
        }
        tool = if (region == null) TeachingTool.DRAW else TeachingTool.ADJUST
    }

    fun undo() {
        val old = previous ?: return
        select(old)
        previous = null
    }

    fun begin(x: Int, y: Int, radius: Int) {
        if (panning) return
        original = box
        startX = x
        startY = y
        cornerX = null
        cornerY = null
        dragging = true
        val b = box ?: return
        if (tool != TeachingTool.ADJUST) return
        val right = b.x + b.width
        val bottom = b.y + b.height
        val dx = minOf(abs(x-b.x), abs(x-right))
        val dy = minOf(abs(y-b.y), abs(y-bottom))
        if (dx <= minOf(radius,b.width/3) && dy <= minOf(radius,b.height/3)) {
            cornerX = if (abs(x-b.x) == dx) right else b.x
            cornerY = if (abs(y-b.y) == dy) bottom else b.y
        } else if (x !in b.x..right || y !in b.y..bottom) dragging = false
    }

    fun move(x: Int, y: Int, width: Int, height: Int) {
        if (!dragging || panning) return
        val b = original
        if (tool == TeachingTool.ADJUST && b != null && cornerX == null) {
            box = b.copy(x = (b.x+x-startX).coerceIn(0, (width-b.width).coerceAtLeast(0)),
                y = (b.y+y-startY).coerceIn(0, (height-b.height).coerceAtLeast(0)))
        } else {
            val left = cornerX ?: startX
            val top = cornerY ?: startY
            val endX = x.coerceIn(0,width)
            val endY = y.coerceIn(0,height)
            box = CropRegion(minOf(left,endX),minOf(top,endY),abs(left-endX),abs(top-endY))
        }
    }

    fun finish(minSize: Int): Boolean {
        if (!dragging) return false
        val next = box
        if (next == null || next.width < minSize || next.height < minSize || next == original) {
            cancel()
            return false
        }
        box = original
        select(next)
        return true
    }

    fun cancel() {
        if (dragging) box = original
        original = null
        dragging = false
    }
}

/** The Android consent frame includes system bars, unlike our safe overlay area. */
internal data class TeachingViewport(val screen: CropRegion, val displayWidth: Int, val displayHeight: Int,
                                     val frameWidth: Int, val frameHeight: Int) {
    init {
        require(displayWidth > 0 && displayHeight > 0 && frameWidth > 0 && frameHeight > 0)
        require(screen.x >= 0 && screen.y >= 0 && screen.width > 0 && screen.height > 0)
        require(screen.x + screen.width <= displayWidth && screen.y + screen.height <= displayHeight)
    }

    private fun fx(x: Int) = ((x+screen.x).toDouble()*frameWidth/displayWidth).roundToInt()
    private fun fy(y: Int) = ((y+screen.y).toDouble()*frameHeight/displayHeight).roundToInt()

    fun source(box: CropRegion?): CropRegion {
        val b = box ?: CropRegion(0,0,screen.width,screen.height)
        require(b.x >= 0 && b.y >= 0 && b.width > 0 && b.height > 0)
        require(b.x+b.width <= screen.width && b.y+b.height <= screen.height)
        if (box != null) require(b.width.toLong()*b.height < screen.width.toLong()*screen.height*.85)
        val data = CropRegion(fx(b.x), fy(b.y), fx(b.x+b.width)-fx(b.x), fy(b.y+b.height)-fy(b.y))
        require(data.width >= 12 && data.height >= 12)
        return data
    }

    fun fromScan(box: ScanBox): CropRegion {
        val bounds = source(null)
        fun x(px: Int) = (px.toDouble()*screen.width/bounds.width).roundToInt().coerceIn(0,screen.width)
        fun y(px: Int) = (px.toDouble()*screen.height/bounds.height).roundToInt().coerceIn(0,screen.height)
        return CropRegion(x(box.x),y(box.y),x(box.right)-x(box.x),y(box.bottom)-y(box.y))
    }
}
