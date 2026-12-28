package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Subpixel alignment after the discrete corner vote. A slow pinch can move each corner
 * by less than a pixel, so rounding those offsets before composing poses accumulates drift.
 * This short-lived helper reads only the current frame during FarmTracker.read.
 */
internal class PatchRefiner(private val frame: HarvestFrame, private val mask: FrameMask?,
                            private val overlay: BooleanArray?) {
    private val w = frame.w
    private val h = frame.h

    private fun luma(i: Int): Int {
        val rgb = frame.rgb[i]
        return ((rgb shr 16 and 255)+2*(rgb shr 8 and 255)+(rgb and 255))/4
    }

    // Same five-pixel filter as Scene.from.
    private fun sample(i: Int) = (2*luma(i)+luma(i-1)+luma(i+1)+luma(i-w)+luma(i+w))/6

    fun refine(motion: Motion, points: List<Feature>): FarmPose {
        val initial = motion.pose
        val cx = motion.centerX*w
        val cy = motion.centerY*h
        var x = initial.x*w+cx*initial.scale
        var y = initial.y*h+cy*initial.scale
        var scale = initial.scale
        val n = minOf(points.size,64)
        repeat(4) {
            // Solve a weighted least-squares step for horizontal motion, vertical motion and
            // a single scale about the inlier centroid. Downweight transient overlay pixels.
            var xx=0.0; var xy=0.0; var yy=0.0
            var xs=0.0; var ys=0.0; var ss=0.0
            var xr=0.0; var yr=0.0; var sr=0.0
            for (i in 0 until n) {
                val p = points[i*points.size/n]
                for (k in p.samples.indices) {
                    val u = p.x-cx+(k%5-2)*4
                    val v = p.y-cy+(k/5-2)*4
                    val px = x+u*scale
                    val py = y+v*scale
                    val ix = px.toInt()
                    val iy = py.toInt()
                    if (ix !in 1 until w-2 || iy !in 1 until h-2 || mask?.contains(ix,iy)==true) continue
                    val j = iy*w+ix
                    if (overlay?.get(j)==true) continue
                    val fx = px-ix
                    val fy = py-iy
                    val a = sample(j)
                    val b = sample(j+1)
                    val c = sample(j+w)
                    val d = sample(j+w+1)
                    val cross = a-b-c+d
                    val dx = b-a+fy*cross
                    val dy = c-a+fx*cross
                    val ds = dx*u+dy*v
                    val residual = p.samples[k]-(a+fx*dx+fy*(c-a))
                    val weight = 1/(1+residual*residual/400)
                    xx+=weight*dx*dx; xy+=weight*dx*dy; yy+=weight*dy*dy
                    xs+=weight*dx*ds; ys+=weight*dy*ds; ss+=weight*ds*ds
                    xr+=weight*dx*residual; yr+=weight*dy*residual; sr+=weight*ds*residual
                }
            }
            val det = xx*yy-xy*xy
            if (det<1.0) return initial
            val tx = (yy*xr-xy*yr)/det
            val ty = (xx*yr-xy*xr)/det
            val ux = (yy*xs-xy*ys)/det
            val uy = (xx*ys-xy*xs)/det
            val spread = ss-xs*ux-ys*uy
            if (spread<1.0) return initial
            val ds = (sr-xs*tx-ys*ty)/spread
            x += tx-ds*ux
            y += ty-ds*uy
            scale += ds
        }
        // This is only a refinement. It may never invent or replace the voted transform.
        if (abs(scale-initial.scale)>.012 ||
            hypot(x-initial.x*w-cx*initial.scale,y-initial.y*h-cy*initial.scale)>2) return initial
        return FarmPose((x-cx*scale)/w,(y-cy*scale)/h,scale)
    }
}
