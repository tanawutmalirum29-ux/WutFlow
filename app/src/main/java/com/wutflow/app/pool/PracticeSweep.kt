package com.wutflow.app.pool

import kotlin.math.*

/** One optically checked part of a single held rotation. Only the polar
 * angle about the observed cue matters. The lever may grow and shrink
 * within the part and the next part begins at this exact final pixel. */
internal class PracticeSweep private constructor(
    private val board:Detection,val cue:V,val goal:Double,val before:Double,
    val turn:Double,private val heading:Double,private val radius:Double,
    val index:Int,val points:List<V>,private val expected:Double?
) {
    val pivot=GuideInk.pixel(board.table,cue)
    val hold get()=index<11 && abs(PoolAutoAim.error(goal,before))>1.2
    fun drag(retry:Int=0,hold:Int=retry)=LabDrag(points.first(),points.last(),retry,hold,this)

    /** Read a fresh image after completion, never extrapolate an unseen
     * response. End the hold on a changed board, silence or overshoot. */
    fun follow(d:Detection,releaseNearGoal:Boolean=false):PracticeSweep? {
        if (!hold || d.ui.placing || d.ui.aimOnly || d.ui.prohibited!=null || !d.positionsOnly ||
            d.balls.size!=board.balls.size || d.balls.any { it.remembered } ||
            abs(d.table.l-board.table.l)>2 || abs(d.table.t-board.table.t)>2 ||
            abs(d.table.r-board.table.r)>2 || abs(d.table.b-board.table.b)>2 ||
            d.balls.singleOrNull { it.number==0 }?.confidence?.let { it>=.74 }!=true ||
            board.balls.any { old -> d.balls.count {
                (old.number==0)==(it.number==0) && (it.center-old.center).length()<=.010
            }!=1 }) return null
        val angle=d.ui.aimAngle?.takeIf { it in .0..360.0 } ?: return null
        if (d.ui.cueAngle?.let { abs(PoolAutoAim.error(it,angle))>2.0 }==true) return null
        val moved=PoolAutoAim.error(angle,before)
        val prior=PoolAutoAim.error(goal,before)
        val left=PoolAutoAim.error(goal,angle)
        val gain=moved/turn
        // Continuous play releases before the last tiny correction. A fresh
        // optical read after UP is more trustworthy than a near-target sample
        // from a still-held finger.
        if (releaseNearGoal && abs(left)<=1.2) return null
        if (abs(moved)<.12 || abs(gain) !in .01..2.0 || abs(left)<=PoolAutoAim.TOLERANCE ||
            left*prior<=0 || abs(left)>=abs(prior)) return null
        // One large sweep at a time while far away. Taper even on devices
        // with very low sensitivity. Never chase an optical wobble.
        val limit=when {
            abs(left)>12 -> 56.0
            abs(left)>4 -> 24.0
            abs(left)>1 -> 8.0
            else -> 3.0
        }
        val confirmed=expected?.takeIf { abs(gain/it-1)<=.015 }
        val fraction=when {
            confirmed!=null -> .997
            abs(left)>4 -> .93
            else -> .8
        }
        val step=(left*fraction/gain).coerceIn(-limit,limit)
        return make(board,cue,goal,angle,step,heading,radius,index+1,points.last(),confirmed)
    }

    companion object {
        fun make(board:Detection,cue:V,goal:Double,before:Double,turn:Double,heading:Double,
                 radius:Double,index:Int=0,first:V?=null,expected:Double?=null):PracticeSweep? {
            if (abs(turn) !in .02..56.0 || radius<=.08) return null
            val b=board.table
            val steps=ceil(abs(turn)/3).toInt()
            val points=ArrayList<V>(steps+1)
            var r=radius
            var length=.0
            for (i in 0..steps) {
                val direction=V.direction(heading+turn*i/steps)
                if (i>0) {
                    fun reach(x:Double,dx:Double,side:Double)=when {
                        dx>1e-8 -> (side-.06-x)/dx
                        dx< -1e-8 -> (.06-x)/dx
                        else -> Double.POSITIVE_INFINITY
                    }
                    // Bend in near a rail and recover leverage on open cloth.
                    // Do not force radial motion during very fine corrections.
                    val room=min(reach(cue.x,direction.x,2.0),reach(cue.y,direction.y,1.0))
                    val change=if (abs(turn)<5) .0 else .008*abs(turn)/steps
                    r=min(room,r+(.31-r).coerceIn(-change,change))
                    if (r<.08) return null
                }
                val at=cue+direction*r
                if (minOf(at.x,2-at.x,at.y,1-at.y)<.055) return null
                val pixel=if (i==0 && first!=null) first else GuideInk.pixel(b,at)
                if (i>0) length+=(pixel-points.last()).length()
                points+=pixel
            }
            if (length !in .5..b.b*.38) return null
            return PracticeSweep(board,cue,goal,before,turn,heading+turn,r,index,points,expected)
        }
    }
}
