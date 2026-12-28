package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Coherent camera translation from many textured points across the viewport.
 * HUD, uniform pixels and a lone moving object cannot establish a camera pan.
 * All state is frame-local/RAM-only; zoom/scene cuts deliberately fail closed. */
internal data class ScreenPan(val dx:Int,val dy:Int,val score:Double)
internal object ScreenCameraMotion {
    private const val W=160
    private const val H=90
    private fun difference(a:Int,b:Int)=abs((a shr 16 and 255)-(b shr 16 and 255))+
        abs((a shr 8 and 255)-(b shr 8 and 255))+abs((a and 255)-(b and 255))
    private fun reduced(f:HarvestFrame):IntArray=IntArray(W*H) { i ->
        val x=(i%W)*f.w/W;val y=(i/W)*f.h/H
        val x2=minOf(f.w-1,x+maxOf(1,f.w/W/2))
        val y2=minOf(f.h-1,y+maxOf(1,f.h/H/2))
        val a=f.rgb[y*f.w+x];val b=f.rgb[y*f.w+x2];val c=f.rgb[y2*f.w+x];val d=f.rgb[y2*f.w+x2]
        var p=0
        for(s in 0..16 step 8) p=p or ((((a shr s and 255)+(b shr s and 255)+(c shr s and 255)+(d shr s and 255))/4) shl s)
        p
    }
    fun estimate(old:HarvestFrame,now:HarvestFrame,mask:ScanBox?):ScreenPan? {
        if(old.w!=now.w || old.h!=now.h || now.w<240 || now.h<135)return null
        val a=reduced(old);val b=reduced(now)
        val points=ArrayList<Int>(600)
        for(y in 10 until 80 step 4)for(x in 16 until 145 step 4) {
            val p=y*W+x
            val fx=x*now.w/W;val fy=y*now.h/H
            if(mask!=null && fx in mask.x until mask.right && fy in mask.y until mask.bottom)continue
            if(difference(a[p],a[p+1])+difference(a[p],a[p+W])>=35)points+=p
        }
        if(points.size<80)return null
        fun score(dx:Int,dy:Int):Double {
            var total=0.0;var count=0
            for(p in points) {
                val x=p%W+dx;val y=p/W+dy
                if(x !in 6 until 154 || y !in 5 until 85)continue
                total+=(1-difference(a[p],b[y*W+x])/150.0).coerceAtLeast(0.0);count++
            }
            return if(count>=points.size*.55)total/count else 0.0
        }
        val zero=score(0,0)
        if(zero>=.70)return null // static scene; local object tracker handles small motion.
        var bx=0;var by=0;var best=zero
        fun attempt(dx:Int,dy:Int){val s=score(dx,dy);if(s>best){best=s;bx=dx;by=dy}}
        for(dy in -30..30 step 3)for(dx in -51..51 step 3)attempt(dx,dy)
        val cx=bx;val cy=by
        for(dy in cy-3..cy+3)for(dx in cx-3..cx+3)attempt(dx,dy)
        if(best<.48 || best-zero<.12 || (bx==0 && by==0))return null
        // Require support spread over the image, not just one matching machine.
        val totals=IntArray(4);val matches=IntArray(4)
        for(p in points) {
            val x=p%W+bx;val y=p/W+by
            if(x !in 6 until 154 || y !in 5 until 85)continue
            val q=(if(p%W>=W/2)1 else 0)+(if(p/W>=H/2)2 else 0)
            totals[q]++
            if(difference(a[p],b[y*W+x])<=95)matches[q]++
        }
        if(totals.indices.count { totals[it]>=15 && matches[it]>=totals[it]*.45 }<3)return null
        val dx=(bx.toDouble()*now.w/W).roundToInt();val dy=(by.toDouble()*now.h/H).roundToInt()
        return ScreenPan(dx,dy,best)
    }
}
