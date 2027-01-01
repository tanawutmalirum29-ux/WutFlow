package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.roundToInt

/** Current aiming pixels only. These checks cannot authorize a shot. */
internal class AimDrillVision(private val image:Pixels,private val felt:(Int)->Boolean) {
    private companion object {
        val rim=List(32) { V.direction(it*11.25) }
    }

    fun read(d:Detection):Detection {
        val measured=withoutFragment(d)
        val u=measured.ui
        if (!measured.positionsOnly || u.placing || u.aimOnly || u.prohibited!=null ||
            u.meter==null || u.aimAngle==null || u.cueAngle==null ||
            abs(PoolAutoAim.error(u.cueAngle,u.aimAngle))>2.0) return measured
        val cue=measured.balls.singleOrNull { it.number==0 && !it.remembered && it.confidence>=.74 }
            ?: return measured
        var changed:MutableList<Reading>?=null
        for ((i,disk) in measured.balls.withIndex()) {
            if (disk.number!=null || disk.remembered || disk.blackCandidate || disk.radius !in .025.. .033 ||
                u.contact!=null && u.guide?.target!=i) continue
            val guide=u.guide
            if (guide!=null && (guide.centre!=u.contact || guide.objectExit==null)) continue
            if (measured.balls.any { it!==disk && (it.center-disk.center).length()<3*disk.radius }) continue
            val centre=outline(measured.table,disk,guide!=null) ?: continue
            if (guide!=null) {
                val exit=guide.objectExit ?: continue
                if ((centre-guide.centre-exit*(disk.radius+cue.radius)).length()>.22*disk.radius) continue
            }
            if (changed==null) changed=measured.balls.toMutableList()
            changed[i]=disk.copy(center=centre)
        }
        return if (changed==null) measured else measured.copy(balls=changed)
    }

    // A line through a disk biases the distance peak. Refit only a weak
    // peak from opposing transitions to actual cloth. The painted exit can
    // veto a fit, but cannot supply a centre without the surrounding rim.
    private fun outline(b:Bounds,disk:Reading,contact:Boolean):V? {
        val p=GuideInk.pixel(b,disk.center)
        val x=p.x.roundToInt()
        val y=p.y.roundToInt()
        val r=disk.radius*b.h
        val pad=(1.8*r).roundToInt()
        if (r<7 || minOf(x-b.l,b.r-x,y-b.t,b.b-y)<pad ||
            minOf(x,image.w-1-x,y,image.h-1-y)<pad) return null
        fun votes(cx:Int,cy:Int):Int {
            var mask=0
            var hits=0
            for ((i,v) in rim.withIndex()) {
                if (felt(image[cx+(v.x*r*.93).roundToInt(),cy+(v.y*r*.93).roundToInt()]) ||
                    !felt(image[cx+(v.x*r*1.20).roundToInt(),cy+(v.y*r*1.20).roundToInt()])) continue
                mask=mask or (1 shl i)
                hits++
            }
            return if ((mask and (mask ushr 16)).countOneBits()>=7) hits else 0
        }
        val initial=votes(x,y)
        if (initial>=25) return null
        val range=minOf(7,(.5*r).roundToInt())
        var best=maxOf(if (contact) 20 else 26,initial+3)
        var centre:V?=null
        for (dy in -range..range) for (dx in -range..range) {
            if (dx*dx+dy*dy>.25*r*r) continue
            val score=votes(x+dx,y+dy)
            if (score>best) {
                centre=b.point((x+dx).toDouble(),(y+dy).toDouble())
                best=score
            }
        }
        return centre
    }

    // The white contact ring and the target highlight can enclose a small
    // crescent. Reject just that duplicate before it enters turn memory.
    private fun withoutFragment(d:Detection):Detection {
        val guide=d.ui.guide ?: return d
        val duplicate=d.balls.indices.singleOrNull { i ->
            i!=guide.target && ringFragment(d,d.balls[i])
        } ?: return d
        val index=if (duplicate<guide.target) guide.target-1 else guide.target
        return d.copy(balls=d.balls.filterIndexed { i,_ -> i!=duplicate },
            ui=d.ui.copy(guide=guide.copy(target=index)))
    }

    private fun ringFragment(d:Detection,disk:Reading):Boolean {
        val ui=d.ui
        if (!d.positionsOnly || disk.number!=null || ui.placing || ui.aimOnly || ui.prohibited!=null) return false
        val ring=ui.contact ?: return false
        val guide=ui.guide ?: return false
        val stick=ui.cueAngle ?: return false
        val angle=ui.aimAngle ?: return false
        if (guide.centre!=ring || abs(PoolAutoAim.error(stick,angle))>2) return false
        val r=d.balls.singleOrNull { it.number==0 && !it.remembered && it.confidence>=.74 }?.radius ?: return false
        if ((disk.center-ring).length()>=.45*r) return false
        val target=d.balls.getOrNull(guide.target) ?: return false
        val normal=target.center-ring
        if (target.number==0 || target.remembered || abs(normal.length()-target.radius-r)>.45*r) return false
        if (disk.radius<.82*r && guide.objectExit!=null) return cloth(d.table,ring,.70*r,.10)

        // The selection halo can close the crescent into a nearly full
        // disk and obscure the object stub. Require both dark borders of
        // the white ring, exposed felt inside, and a measured exit that
        // agrees with the independently observed target.
        if (disk.radius>r+1.0/d.table.h || ui.meter==null ||
            abs(normal.length()-target.radius-r)>.28*r) return false
        val axis=normal.unit()
        val aligned=guide.objectExit?.let { (it dot axis)>.96 }
            ?: guide.cueExit?.let { abs(it dot axis)<.20 } ?: false
        return aligned && cloth(d.table,ring,.70*r,.16) &&
            PoolVision.outlinedRing(image,GuideInk.pixel(d.table,ring),(r*d.table.h).roundToInt())
    }

    // A fragment may already be in memory if the ring was unreadable
    // during rotation. At the cushion a concentric ring may hide both
    // angles. An old spot still needs three independent clear rest frames.
    fun vacant(d:Detection,disk:Reading):Boolean {
        val u=d.ui
        if (!d.positionsOnly || u.placing) return false
        if (u.aimAngle!=null && u.cueAngle!=null)
            return cloth(d.table,disk.center,.85*disk.radius,.95) || ringFragment(d,disk)
        if (u.meter==null || u.prohibited!=null || u.aimOnly || (u.pull ?: .0) !in .0.. .015) return false
        val cue=d.balls.singleOrNull { it.number==0 && !it.remembered && it.confidence>=.80 } ?: return false
        val p=cue.center
        return minOf(p.x,2-p.x,p.y,1-p.y)<=1.5*cue.radius &&
            cloth(d.table,disk.center,.85*disk.radius,.95)
    }

    private fun cloth(table:Bounds,point:V,radius:Double,fraction:Double):Boolean {
        val p=GuideInk.pixel(table,point)
        val x=p.x.roundToInt()
        val y=p.y.roundToInt()
        val r=(radius*table.h).roundToInt()
        if (r<4 || x-r<0 || x+r>=image.w || y-r<0 || y+r>=image.h) return false
        var total=0
        var matches=0
        for (j in -r..r) for (i in -r..r) {
            if (i*i+j*j>r*r) continue
            total++
            if (felt(image[x+i,y+j])) matches++
        }
        return matches>=total*fraction
    }
}
