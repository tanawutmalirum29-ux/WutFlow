package com.wutflow.app.pool

import kotlin.math.*

/** The game paints a red slashed circle in place of the white contact
 * ring. Check the current aiming ray first. The two open windows
 * beside the slash distinguish the symbol from a solid or striped ball. */
internal object PoolProhibition {
    private val rim=List(24) { V.direction(15.0*it) }

    fun find(f:Pixels,b:Bounds,cue:Reading?,angle:Double?,near:List<Reading>,redFelt:Boolean=false):V? {
        val r=((cue?.radius ?: .0295)*b.h).roundToInt()
        if (r<6) return null
        fun red(x:Int,y:Int):Boolean {
            if (x !in 0 until f.w || y !in 0 until f.h) return false
            val c=f[x,y]
            val value=c shr 16
            // A red surface can fill the two windows on either side of
            // the slash. Only count bright red ink in that case.
            if (redFelt && (value<205 || (c shr 8 and 255)>46 || (c and 255)>48)) return false
            return value>110 && value>(c shr 8 and 255)+55 && value>(c and 255)+50
        }
        fun score(x:Int,y:Int):Int {
            if (!red(x,y)) return 0
            val half=max(1,r/9)
            var slash=0
            var filled=0
            val window=max(2,(r*.37).roundToInt())
            for (i in -3..3) {
                val dx=(i*r*.17).roundToInt()
                if ((-half..half).any { red(x+dx,y-dx+it) }) slash++
                val offset=(i*r*.085).roundToInt()
                if (red(x+window+offset,y+window-offset)) filled++
                if (red(x-window+offset,y-window-offset)) filled++
            }
            if (slash<5 || filled>4) return 0
            var ring=0
            for (v in rim) {
                if ((r-max(2,r/5)..r+max(2,r/5)).any {
                    red(x+(v.x*it).roundToInt(),y+(v.y*it).roundToInt())
                }) ring++
            }
            return if (ring>=17) 2*ring+slash-filled else 0
        }
        var best=0
        var point:V?=null
        fun consider(i:Int,j:Int) {
            val match=score(i,j)
            if (match>best) { best=match;point=b.point(i.toDouble(),j.toDouble()) }
        }
        if (cue!=null && angle!=null && angle.isFinite()) {
            val origin=V(b.l+cue.center.x*b.w/2,b.t+cue.center.y*b.h)
            val unit=V.direction(angle)
            val side=unit.normal()
            val width=max(3,(r*.38).roundToInt())
            for (distance in r/2..(2.25*b.h).toInt()) {
                val x=origin.x+distance*unit.x
                val y=origin.y+distance*unit.y
                if (x<b.l-r || x>b.r+r || y<b.t-r || y>b.b+r) break
                for (off in -width..width) consider((x+side.x*off).roundToInt(),(y+side.y*off).roundToInt())
            }
        }
        // A close mark can hide the shaft or even the cue. Check for the
        // same symbol around the disks on a visible, unconfirmed aim only.
        // This fallback supplies a veto, never a direction for a stroke.
        if (point==null) for (ball in near) {
            val x=(b.l+ball.center.x*b.w/2).roundToInt()
            val y=(b.t+ball.center.y*b.h).roundToInt()
            val step=max(1,r/7)
            for (j in -3*r..3*r step step) for (i in -3*r..3*r step step) {
                if (i*i+j*j in r*r..8*r*r) consider(x+i,y+j)
            }
        }
        return point
    }

    /** Associate by contact geometry on this frame. Never turn the mark
     * into a ball number or infer the opponent's group from its colour. */
    fun target(d:Detection):Reading? {
        val point=d.ui.prohibited ?: return null
        val cue=d.balls.singleOrNull { it.number==0 } ?: return null
        val ray=(point-cue.center).unit()
        return d.balls.singleOrNull { b ->
            val delta=b.center-point
            b.number!=0 && (delta dot ray)>0 &&
                abs(delta.length()-cue.radius-b.radius)<cue.radius*.45
        }
    }
}
