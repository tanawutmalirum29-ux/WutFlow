package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.roundToInt

/** Current aiming pixels only. These checks cannot authorize a shot. */
internal class AimDrillVision(private val image:Pixels,private val felt:(Int)->Boolean) {
    // The white contact ring and the target highlight can enclose a small
    // crescent. Reject just that duplicate before it enters turn memory.
    fun read(d:Detection):Detection {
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
        if (guide.centre!=ring || guide.objectExit==null || abs(PoolAutoAim.error(stick,angle))>2) return false
        val r=d.balls.singleOrNull { it.number==0 && it.confidence>=.74 }?.radius ?: return false
        if (disk.radius>=.82*r || (disk.center-ring).length()>=.45*r) return false
        val target=d.balls.getOrNull(guide.target) ?: return false
        return target.number!=0 && abs((target.center-ring).length()-target.radius-r)<=.45*r &&
            cloth(d.table,ring,.70*r,.10)
    }

    // A fragment may already be in memory if the ring was unreadable
    // during rotation. A full-sized spot still needs clear, exposed cloth.
    fun vacant(d:Detection,disk:Reading)=d.positionsOnly && !d.ui.placing &&
        d.ui.aimAngle!=null && d.ui.cueAngle!=null &&
        (cloth(d.table,disk.center,.85*disk.radius,.95) || ringFragment(d,disk))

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
