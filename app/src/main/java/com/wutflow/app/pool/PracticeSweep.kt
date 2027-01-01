package com.wutflow.app.pool

import kotlin.math.*

/** One optically checked part of a single held rotation. Only the polar
 * angle about the observed cue matters. The lever may grow and shrink
 * within the part and the next part begins at this exact final pixel. */
internal class PracticeSweep private constructor(
    private val board:Detection,val cue:V,val goal:Double,val before:Double,
    val turn:Double,private val heading:Double,private val radius:Double,
    val index:Int,val points:List<V>,private val expected:Double?,private val feedbackGain:Double?,
    private val fineDrill:Boolean,private val microGain:Double?,private val wideGain:Double?
) {
    val pivot=GuideInk.pixel(board.table,cue)
    val hold get()=index<11
    fun drag(retry:Int=0,hold:Int=retry)=LabDrag(points.first(),points.last(),retry,hold,this)

    /** Validate the same editor board before using optical feedback. */
    fun angleOnBoard(d:Detection):Double? {
        if (d.ui.placing || d.ui.aimOnly || d.ui.prohibited!=null || !d.positionsOnly ||
            d.balls.size!=board.balls.size || d.balls.any { it.remembered } ||
            abs(d.table.l-board.table.l)>2 || abs(d.table.t-board.table.t)>2 ||
            abs(d.table.r-board.table.r)>2 || abs(d.table.b-board.table.b)>2 ||
            d.balls.singleOrNull { it.number==0 }?.confidence?.let { it>=.74 }!=true ||
            if(fineDrill) board.balls.map { matchingDisk(d,it,turningFrom=board,recheckOnly=true) }.let {
                it.any{index->index==null} || it.distinct().size!=board.balls.size
            } else board.balls.any { old -> d.balls.count {
                (old.number==0)==(it.number==0) && (it.center-old.center).length()<=.010
            }!=1 }) return null
        val angle=d.ui.aimAngle?.takeIf { it in .0..360.0 } ?: return null
        if (d.ui.cueAngle?.let { abs(PoolAutoAim.error(it,angle))>2.0 }==true) return null
        return angle
    }

    /** Follow only a measured response. In held feedback mode a small
     * overshoot reverses direction on the same pointer, never a new DOWN. */
    fun follow(d:Detection,continueUntilAligned:Boolean=false):PracticeSweep? {
        if (!hold || !continueUntilAligned && abs(PoolAutoAim.error(goal,before))<=1.2) return null
        val angle=angleOnBoard(d) ?: return null
        val moved=PoolAutoAim.error(angle,before)
        val prior=PoolAutoAim.error(goal,before)
        val left=PoolAutoAim.error(goal,angle)
        val measured=moved/turn
        // A delayed frame can look like the game reversed its sensitivity
        // mid-drag. A real overshoot changes the sign of the remaining angle,
        // not the sign of the measured response per degree commanded.
        val plausible=abs(moved)>=.12 && abs(measured) in .01..2.0 &&
            (feedbackGain==null || measured*feedbackGain>0)
        if (abs(left)<=PoolAutoAim.TOLERANCE) return null
        if (!continueUntilAligned && (!plausible || left*prior<=0 || abs(left)>=abs(prior))) return null
        // Do not learn from a delayed/outlier delta. If we already measured
        // a plausible sensitivity during this hold, use it for a bounded
        // correction rather than divide by the anomalous segment ratio.
        // On the real drill the 0.285° minimum arc moved the cue 1.148°:
        // the coarse-gain filter discarded it, bounced between the very
        // same two angles, and repeated until the held gesture timed out.
        // Trust a settled same-sign micro response locally only, never as
        // a device/profile training sample.
        val fine=fineDrill && continueUntilAligned && abs(left)<=1.5 &&
            abs(turn)<=2.0 && abs(moved)<=4.0
        val fineMeasured=measured.takeIf { fine && abs(moved)>=.06 && abs(it) in .01..12.0 &&
            (feedbackGain==null || it*feedbackGain>0) }
        val localFine=if(fine) fineMeasured ?: microGain else null
        val gain=localFine ?: if (plausible) measured else feedbackGain ?: expected ?: return null
        // One large sweep at a time while far away. Taper even on devices
        // with very low sensitivity. Never chase an optical wobble.
        val wide=wideGain!=null && plausible && measured*wideGain>0 && abs(measured/wideGain-1)<=.15
        val limit=when {
            continueUntilAligned && !plausible -> 3.0
            continueUntilAligned && left*prior<=0 -> if (abs(left)>4) 12.0 else 3.0
            wide && abs(left)>max(32.0,56.0*abs(gain)) -> 72.0
            abs(left)>12 -> 56.0
            abs(left)>4 -> 24.0
            abs(left)>1 -> 8.0
            else -> 3.0
        }
        val confirmed=expected?.takeIf { plausible && abs(gain/it-1)<=.015 }
        val fraction=when {
            confirmed!=null -> .997
            wide && abs(left)>32 -> .96
            abs(left)>4 -> .93
            else -> .8
        }
        val requested=(left*fraction/gain).coerceIn(-limit,limit)
        // Keep the same held pointer but let near-target corrections use
        // subpixel motion instead of forcing another full quantized step.
        val minPixels=if(localFine!=null) .14 else .60
        val minStep=Math.toDegrees(minPixels/(radius*board.table.h))
        val step=if (continueUntilAligned && abs(requested)<minStep)
            minStep.coerceAtMost(limit).withSign(requested) else requested
        val nextGain=if(wide)wideGain else null
        val currentGain=if(plausible)measured else feedbackGain
        return make(board,cue,goal,angle,step,heading,radius,index+1,points.last(),confirmed,
            feedbackGain=currentGain,fineDrill=fineDrill,microGain=localFine,wideGain=nextGain)
            ?: if(abs(step)>56.0)make(board,cue,goal,angle,step.coerceIn(-56.0,56.0),heading,radius,index+1,
                points.last(),confirmed,feedbackGain=currentGain,fineDrill=fineDrill,microGain=localFine) else null
    }

    companion object {
        fun make(board:Detection,cue:V,goal:Double,before:Double,turn:Double,heading:Double,
                 radius:Double,index:Int=0,first:V?=null,expected:Double?=null,feedbackGain:Double?=null,
                 fineDrill:Boolean=false,microGain:Double?=null,wideGain:Double?=null):PracticeSweep? {
            val edgeMargin=if(fineDrill) .025 else .06
            val minRadius=if(fineDrill) .04 else .08
            val wide=wideGain?.takeIf{fineDrill && it in .40..1.20}
            val turnLimit=if(wide!=null)72.0 else 56.0
            if (abs(turn) !in .02..turnLimit || radius<=minRadius) return null
            val b=board.table
            val steps=ceil(abs(turn)/3).toInt()
            val points=ArrayList<V>(steps+1)
            var r=radius
            var length=.0
            for (i in 0..steps) {
                val direction=V.direction(heading+turn*i/steps)
                if (i>0) {
                    fun reach(x:Double,dx:Double,side:Double)=when {
                        dx>1e-8 -> (side-edgeMargin-x)/dx
                        dx< -1e-8 -> (edgeMargin-x)/dx
                        else -> Double.POSITIVE_INFINITY
                    }
                    // Bend in near a rail and recover leverage on open cloth.
                    // Do not force radial motion during very fine corrections.
                    val room=min(reach(cue.x,direction.x,2.0),reach(cue.y,direction.y,1.0))
                    val change=if (abs(turn)<5) .0 else .008*abs(turn)/steps
                    r=min(room,r+(.31-r).coerceIn(-change,change))
                    if (r<minRadius) return null
                }
                val at=cue+direction*r
                if (minOf(at.x,2-at.x,at.y,1-at.y)<edgeMargin-.005) return null
                val pixel=if (i==0 && first!=null) first else GuideInk.pixel(b,at)
                if (i>0) length+=(pixel-points.last()).length()
                points+=pixel
            }
            val minimum=if(fineDrill && abs(turn)<=1.5) .12 else .5
            if (length !in minimum..b.b*.38) return null
            return PracticeSweep(board,cue,goal,before,turn,heading+turn,r,index,points,expected,feedbackGain,fineDrill,microGain,wide)
        }
    }
}


/** A completed Android stroke segment can precede the rendered game response.
 * Only distinct, settled observations from after the callback may advance
 * the held pointer. A near kick may end the hold for a separate optical
 * and physics check. It never counts as an aligned reading. */
internal class HeldAimFeedback(private val ended:Long,private val checkKick:Boolean=false) {
    companion object { const val KICK_RECHECK=.45 }
    sealed interface Decision {
        data object Wait:Decision
        data object Aligned:Decision
        data class Recheck(val angle:Double):Decision
        data class Move(val next:PracticeSweep):Decision
    }
    private var at=Long.MIN_VALUE
    private var angle:Double?=null
    private var stable=0
    private var aligned=0
    private var near=0
    fun gap():Decision {
        angle=null
        stable=0
        aligned=0
        near=0
        return Decision.Wait
    }

    fun observe(part:PracticeSweep,sample:Long,d:Detection?):Decision {
        if (sample<ended+100 || sample<=at) return Decision.Wait
        at=sample
        val current=d?.let(part::angleOnBoard)
        if (current==null) return gap()
        val agrees=angle?.let { abs(PoolAutoAim.error(current,it))<=.12 }==true
        stable=if (agrees) stable+1 else 1
        angle=current
        val error=abs(PoolAutoAim.error(part.goal,current))
        val stick=d.ui.cueAngle
        if (checkKick && error>PoolAutoAim.TOLERANCE && error<=KICK_RECHECK &&
            stick!=null && d.ui.guide==null && abs(PoolAutoAim.error(current,part.before))>=.12) {
            near=if (agrees) near+1 else 1
            aligned=0
            return if (near>=3) Decision.Recheck(current) else Decision.Wait
        }
        near=0
        if (error<=PoolAutoAim.TOLERANCE && stick!=null && abs(PoolAutoAim.error(stick,current))<=2.0) {
            aligned=if (agrees) aligned+1 else 1
            if (aligned>=3) return Decision.Aligned
            return Decision.Wait
        }
        aligned=0
        if (error<=PoolAutoAim.TOLERANCE || stable<2) return Decision.Wait
        return part.follow(d,continueUntilAligned=true)?.let { Decision.Move(it) } ?: Decision.Wait
    }
}
