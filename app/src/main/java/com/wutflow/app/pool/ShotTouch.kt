package com.wutflow.app.pool

/** Once a finger has moved, returning to its starting point cannot fire. */
internal class ShotTouch(private val slop:Int) {
    private var held=false
    private var x=0f
    private var y=0f
    var dragging=false
        private set
    var dx=0f
        private set
    var dy=0f
        private set
    fun down(px:Float,py:Float) {
        held=true
        dragging=false
        x=px
        y=py
        dx=0f
        dy=0f
    }
    fun move(px:Float,py:Float) {
        if (!held) return
        dx=px-x
        dy=py-y
        if (dx*dx+dy*dy>slop*slop) dragging=true
    }
    fun up():Boolean {
        val tapped=held && !dragging
        cancel()
        return tapped
    }
    fun cancel() { held=false; dragging=false }
}
