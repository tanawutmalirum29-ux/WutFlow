package com.wutflow.app.pool

import kotlin.math.*

/**
 * In Lucky Shot the goal is a stopping point, not one of the pockets.
 * Keep these measurements outside the normal pot planner, even when
 * the white guide is visible. All three points are in table coordinates.
 */
internal data class PoolPrize(val centre:V,val cue:V?,val gold:V?) {
    companion object {
        private val rim=List(24) { V.direction(it*15.0) }
        private fun yellow(c:Int)=(c shr 16)>200 && (c shr 8 and 255)>164 && (c and 255)<100

        fun read(f:Pixels,b:Bounds):PoolPrize? {
            // The solid yellow centre is wider than a ball. Measure its
            // horizontal chord and vertical diameter before looking for
            // the red and blue annuli. Neither colour alone is a target.
            val step=max(1,b.h/100)
            for (y in b.t until b.b step step) {
                var start=-1
                for (x in b.l..b.r) {
                    if (yellow(f[x,y])) {
                        if (start<0) start=x
                        continue
                    }
                    if (start<0) continue
                    val width=x-start
                    val u=(x+start-1)/2
                    start=-1
                    if (width/b.h.toDouble() !in .105.. .145) continue
                    var t=y
                    var bottom=y
                    while (t>b.t && yellow(f[u,t-1])) t--
                    while (bottom<b.b && yellow(f[u,bottom+1])) bottom++
                    if ((bottom-t+1)/b.h.toDouble() !in .114.. .145) continue
                    val v=(t+bottom)/2
                    val radius=(bottom-t+1)*.5
                    val support=rim.count { dir ->
                        fun sample(scale:Double):Int {
                            val i=(u+dir.x*scale*radius).roundToInt()
                            val j=(v+dir.y*scale*radius).roundToInt()
                            return if (i in b.l..b.r && j in b.t..b.b) f[i,j] else 0
                        }
                        val red=sample(1.55)
                        val blue=sample(2.52)
                        yellow(sample(.74)) && (red shr 16)>(red and 255)+35 &&
                            (blue and 255)>(blue shr 16)+26
                    }
                    if (support<16) continue
                    val centre=b.point(u.toDouble(),v.toDouble())
                    return PoolPrize(centre,face(f,b,centre,true),face(f,b,centre,false))
                }
            }
            return null
        }

        // A close contact ring cuts across the cue and the exit line
        // crosses the gold ball. Fit only exposed arcs with a filled
        // inner face and a separate outer edge. Reject competing disks.
        private fun face(f:Pixels,b:Bounds,centre:V,ivory:Boolean):V? {
            val r=b.h*.0295
            val margin=ceil(r*1.25).toInt()
            val step=max(1,(r/6).toInt())
            val offset=(r*.6).roundToInt()
            fun paint(c:Int):Boolean {
                val red=c shr 16
                val green=c shr 8 and 255
                val blue=c and 255
                return if (ivory) blue>=140 && red-blue in 9..65 && red-green in -6..32
                    else red>=154 && green>=85 && red-green in 12..110 && green-blue>45
            }
            fun score(x:Int,y:Int):Int {
                var filled=0
                var edges=0
                for (dir in rim) {
                    fun at(k:Double)=f[x+(dir.x*r*k).roundToInt(),y+(dir.y*r*k).roundToInt()]
                    if (paint(at(.58))) filled++
                    val outside=at(1.13)
                    if (paint(at(.86)) && !paint(outside) && (outside shr 16)<108) edges++
                }
                return if (filled>=10 && edges>=10) 2*edges+filled else 0
            }
            var best=0
            var px=0
            var py=0
            for (y in b.t+margin..b.b-margin step step) for (x in b.l+margin..b.r-margin step step) {
                // A black guide outline may cover every centre pixel.
                if (!paint(f[x+offset,y]) && !paint(f[x-offset,y]) &&
                    !paint(f[x,y+offset]) && !paint(f[x,y-offset])) continue
                if ((b.point(x.toDouble(),y.toDouble())-centre).length()<.115) continue
                val n=score(x,y)
                if (n==0) continue
                if (best>0 && hypot((x-px).toDouble(),(y-py).toDouble())>r) return null
                if (n>best) { best=n; px=x; py=y }
            }
            if (best==0) return null
            val xs=max(b.l+margin,px-step)..min(b.r-margin,px+step)
            val ys=max(b.t+margin,py-step)..min(b.b-margin,py+step)
            for (y in ys) for (x in xs) {
                val n=score(x,y)
                if (n>best) { best=n; px=x; py=y }
            }
            return b.point(px.toDouble(),py.toDouble())
        }
    }
}
