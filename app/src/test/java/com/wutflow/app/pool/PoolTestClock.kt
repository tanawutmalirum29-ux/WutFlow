package com.wutflow.app.pool

/** Draw a practice HUD separately from the table and spin selector. */
internal class PoolTestClock {
    private var tick=0
    var left=true
    var visible=true
    var moving=true
    fun draw(p:Pixels) {
        for (y in 10..85) p.rgb.fill(0,y*p.w+377,y*p.w+646)
        if (!visible) return
        if (moving) tick++
        val remaining=228-minOf(6,tick)-tick/2
        val x=if (left) 421 else 603
        var n=0
        fun dot(i:Int,j:Int) {
            if (n++<remaining) for (dx in -1..1) for (dy in -1..1)
                p.rgb[(j+dy)*p.w+x+i+dx]=0x16ec1e
        }
        for (i in 0 downTo -29) dot(i,18)
        for (j in 18..78) dot(-30,j)
        for (i in -30..30) dot(i,78)
        for (j in 78 downTo 18) dot(30,j)
        for (i in 30 downTo 1) dot(i,18)
    }
}
