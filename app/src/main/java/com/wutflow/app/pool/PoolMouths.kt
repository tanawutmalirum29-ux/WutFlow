package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.sqrt

/** The camera measures dark centres behind the cushions. Map the six
 * supported openings to their actual indices (a recovered one can be last).
 * All distances, including the ball radius, are in table heights. */
internal class PoolMouths private constructor(private val holes:List<V>,private val slots:IntArray) {
    companion object {
        const val CORNER_WIDTH=.074
        const val SIDE_WIDTH=.058
        private fun nearClearance(r:Double)=SIDE_WIDTH-.8*r
        private fun farClearance(r:Double)=.055-.35*r
        fun slot(p:V)=PoolPhysics.pockets.indexOfFirst { abs(it.x-p.x)<.085 && abs(it.y-p.y)<.085 }
        fun read(holes:List<V>):PoolMouths? {
            if (holes.size!=6) return null
            val slots=IntArray(6){ -1 }
            for ((i,p) in holes.withIndex()) {
                val slot=slot(p)
                if (slot<0 || slots[slot]>=0) return null
                slots[slot]=i
            }
            return PoolMouths(holes,slots)
        }
    }

    // Only the measured WP layout with recessed centres uses screen
    // dynamics. Practice tables and older flush pockets keep their model.
    var obscuredCorner:Int?=null
        private set
    val recessed = run {
        slots.indices.all { i ->
            val delta=holes[slots[i]]-PoolPhysics.pockets[i]
            val depth=if (i<3) -delta.y else delta.y
            val side=if (i%3==0) -delta.x else delta.x
            when {
                i%3==1 -> depth in .018.. .065 && abs(delta.x)<.03
                depth !in .003.. .055 -> false
                side in .003.. .055 -> true
                // A disk or shaft can mask the outside arc. The fit can
                // move ~2 pixels onto the cloth at 390 px table height.
                // Require substantial depth for a fit past the seam and
                // five other unambiguous openings.
                obscuredCorner==null && (side>=-.003 && side<.003 ||
                    side in -.006..-.003 && depth>=.012) -> {
                    obscuredCorner=i
                    true
                }
                else -> false
            }
        }
    }

    /** The measured dark centre is behind the rail. Aim between the two
     * limiting rays for the ball centre, especially along a cushion. This
     * proposes a line only. entry() still decides every actual pot. */
    fun approach(index:Int,from:V,r:Double):V? {
        if (!recessed) return null
        val slot=slots.indexOf(index)
        if (slot<0) return null
        val top=slot<3
        val depth=if (top) from.y else 1-from.y
        if (slot%3==1) {
            if (depth<=r+1e-8) return null
            // Intersect the allowed slopes at both lips of the side pocket.
            val dx=holes[index].x-from.x
            val near=nearClearance(r)
            val far=farClearance(r)
            val lo=maxOf((dx-near)/(depth-r),(dx-far)/depth)
            val hi=minOf((dx+near)/(depth-r),(dx+far)/depth)
            if (lo>=hi) return null
            return V(from.x+(lo+hi)*.5*(depth-r),if (top) r else 1-r)
        }
        val left=slot%3==0
        val x=if (left) from.x else 2-from.x
        if (x<=r+1e-8 || depth<=r+1e-8) return null
        // Work in coordinates measured inward from the chosen corner.
        val bisector=V(x-r,depth-CORNER_WIDTH).unit()+V(x-CORNER_WIDTH,depth-r).unit()
        if (bisector.x<=0 || bisector.y<=0) return null
        val distance=minOf((x-r)/bisector.x,(depth-r)/bisector.y)
        return from+V(if (left) -bisector.x else bisector.x,if (top) -bisector.y else bisector.y)*distance
    }

    /** Projection has no speed evidence. Continue to the lip of a
     * supported opening, retaining LIMIT and never claiming a pot. */
    fun limit(p:V,v:V,r:Double,rail:Double):Double {
        if (!recessed || !rail.isFinite() || rail<=0 || entry(p+v*rail,v,r)<0) return rail
        fun edge(x:Double,dx:Double,limit:Double)=when {
            dx>1e-8 -> (limit-x)/dx
            dx< -1e-8 -> -x/dx
            else -> Double.POSITIVE_INFINITY
        }
        return minOf(edge(p.x,v.x,2.0),edge(p.y,v.y,1.0))
    }

    /** A near-square drive can just miss the corner opening and roll
     * off the rounded end of the short cushion. Use the same bevel
     * allowance as entry(), evaluated at the crossing, before overshoot.
     * The centre stays on the cushion line for this small deflection. */
    fun endNormal(p:V,dir:V,r:Double):V? {
        if (!recessed) return null
        val left=p.x<1
        val top=p.y<.5
        val dx=if (left) -dir.x else dir.x
        val dy=if (top) -dir.y else dir.y
        if (dx<=0 || dy<=0 || dy>.30) return null
        val depth=if (left) p.x else 2-p.x
        val offset=(if (top) p.y else 1-p.y)+dy*(r-depth)/dx
        val width=CORNER_WIDTH+.15*r
        if (offset !in CORNER_WIDTH..width) return null
        val tip=V(if (left) .0 else 2.0,if (top) width else 1-width)
        val side=((p-tip) dot dir.normal())/r
        if (abs(side)>=1) return null
        return dir.normal()*side-dir*sqrt(1-side*side)
    }

    /** A near-parallel roll departing the long rail can still catch
     * the bevel of the short one. Fade to the flat face over the last
     * part of a radius, using the crossing before tick overshoot. */
    fun returnNormal(p:V,dir:V,r:Double,weight:Double):V? {
        val left=p.x<1
        val top=p.y<.5
        val dx=if (left) -dir.x else dir.x
        val away=if (top) dir.y else -dir.y
        if (!recessed || dx<=0 || away<0 || away>=.20*dx) return null
        val depth=if (left) p.x else 2-p.x
        val offset=(if (top) p.y else 1-p.y)-away*(r-depth)/dx
        val span=CORNER_WIDTH+.15*r-offset
        if (span<=0) return null
        val tilt=.235*weight*PoolPhysics.ramp(span/(.30*r))*PoolPhysics.ramp((.20-away/dx)/.10)
        return V(if (left) 1.0 else -1.0,if (top) -tilt else tilt).unit()
    }

    /** After a missed side pocket, the ball can reach the round
     * end of the cushion. Only allow travel
     * inside that gap when the swept disk actually intersects the lip
     * before its centre can leave the cloth. */
    fun sideJaw(p:V,dir:V,r:Double,nearLip:Boolean=false,farLip:Boolean=false):V? {
        val top=p.y<.5
        val outward=if (top) -dir.y else dir.y
        if (!recessed) return null
        val middle=holes[slots[if (top) 1 else 4]].x
        // A steep drive can catch the near bevel when cutting into the
        // opening or the far lip when moving away from the centre after
        // a cut or bank. Test the actual crossing, before tick overshoot.
        val depth=if (top) p.y else 1-p.y
        if ((nearLip || farLip) && outward>0 && outward>=abs(dir.x)) {
            val offset=p.x-middle-dir.x*(r-depth)/outward
            val width=when {
                nearLip && offset*dir.x<0 -> SIDE_WIDTH+.10*r
                farLip && offset*dir.x>0 -> SIDE_WIDTH+r/30
                else -> .0
            }
            if (abs(offset)<width) {
                val tip=V(middle+if (offset<0) -width else width,if (top) .0 else 1.0)
                val side=((p-tip) dot dir.normal())/r
                if (abs(side)<1) {
                    // The curved lip fit describes returns to the cloth.
                    // A glancing deflection into the well would otherwise
                    // hit a phantom straight rail inside the gap next tick.
                    val approach=sqrt(1-side*side)
                    val normal=dir.normal()*side-dir*approach
                    val reflected=dir+normal*(2*approach)
                    if (if (top) reflected.y>0 else reflected.y<0) return tip
                }
            }
        }
        if (abs(p.x-middle)>=SIDE_WIDTH) return null
        // Keep the same curved boundary on the way back out of the gap.
        val left=if (outward>0) dir.x<0 else p.x<middle
        val tip=V(middle+if (left) -SIDE_WIDTH else SIDE_WIDTH,if (top) 0.0 else 1.0)
        if (outward<=0.0) return tip
        if (abs(dir.x)<=outward) return null
        // A near-parallel roll can brush the lip without entering the
        // opening. If even the full gap allows less than 1/6 radius of
        // penetration, use the straight cushion normal. A tiny error in
        // the fitted centre must not turn a graze into a cross-table bank.
        if (depth>=r*5/6 && 2*SIDE_WIDTH*outward<abs(dir.x)*r/6) return null
        val offset=tip-p
        // The first intersection lies on the cloth side of this lip.
        if (abs(offset.x)*outward>abs(offset.y)*abs(dir.x) ||
            abs(offset dot dir.normal())>=r) return null
        return tip
    }

    /** A shallow approach crossing the middle of the opening can miss
     * the far lip. Use the bevel only after entry() has rejected the pot.
     * Both offsets refer to the ray before the solver tick overshoots. */
    fun sideBevel(p:V,dir:V,r:Double,weight:Double):V? {
        val top=p.y<.5
        val outward=if (top) -dir.y else dir.y
        if (outward<=1e-8 || abs(dir.x)<=outward) return null
        val middle=holes[slots[if (top) 1 else 4]].x
        val depth=if (top) p.y else 1-p.y
        val near=p.x-middle-dir.x*(r-depth)/outward
        val far=near+dir.x*r/outward
        if (near*dir.x>=0 || abs(near)>=nearClearance(r) ||
            far*dir.x<=0 || abs(far)<farClearance(r) || abs(far)>SIDE_WIDTH) return null
        val tilt=if (dir.x>0) -.5*weight else .5*weight
        val vertical=sqrt(1-tilt*tilt)
        return V(tilt,if (top) vertical else -vertical)
    }

    /** Test at first contact of the ball centre with a cushion (one radius
     * inside the cloth). A side shot must clear both lips from there to
     * the rail. A corner has a diagonal opening joining adjacent rails. */
    fun entry(p:V,dir:V,r:Double,returnWeight:Double=.0,skim:Double=.0):Int {
        val top=p.y<.5
        val row=if (top) 0 else 3
        val dy=if (top) -dir.y else dir.y
        val y=if (top) p.y else 1-p.y
        if (y<=r+1e-8 && dy>1e-8) {
            val i=slots[row+1]
            val offset=p.x-holes[i].x
            // Measured half width ~.058. Keep a ball-radius clearance
            // at the inner lip, accounting for the bevel towards the well.
            val crossing=offset+dir.x*y/dy
            if (abs(offset)<nearClearance(r) && abs(crossing)<farClearance(r)) return i
            // A cut back towards the centre can clear the bevel even if
            // the near rim overhangs slightly. Require the *whole* ball to
            // clear the far lip. A parallel graze cannot use this margin.
            if (offset*dir.x<0 && abs(offset)<SIDE_WIDTH-.65*r && abs(crossing)<.055-.72*r) return i
        }
        val left=p.x<1
        val dx=if (left) -dir.x else dir.x
        val x=if (left) p.x else 2-p.x
        // At an oblique entry the contact is on the bevel. Allow a
        // fraction of the rim only when travelling into BOTH cushions.
        // Parallel, shallow and outward grazes retain the strict lip.
        val bevel=if (minOf(dx,dy)>.30) r*.15 else 0.0
        if (dx+dy<=0 || maxOf(x,y)>CORNER_WIDTH+bevel) return -1
        // A ball running along the cushion can clip the bevel even when
        // drifting slightly away. Check clearance at the cloth edge too.
        // Allow at most a sixth of a radius of outward travel to that edge.
        val clearance=(.25+.35*returnWeight)*r
        // On a quick long-to-short pair the outgoing normal is still
        // decaying under slip. Retain both geometric clearance checks.
        val drift=dy*(1-.25*skim)
        if (dy<0 && (-drift*x>dx*r/6 || y-drift*x/dx>CORNER_WIDTH-clearance)) return -1
        if (dx<0 && (-dx*y>dy*r/6 || x-dx*y/dy>CORNER_WIDTH-.25*r)) return -1
        // A stationary ball can already overhang the jaw. Only an
        // inward impact through the opening takes it into the well.
        if (minOf(x,y)<.25*r && x+y<=1.5*r && dx>0 && dy>0)
            return slots[row+if(left) 0 else 2]
        if ((x<=r+1e-8 && dx>0) || (y<=r+1e-8 && dy>0)) {
            val travel=maxOf(0.0,x+y-CORNER_WIDTH)/(dx+dy)
            if (minOf(x-dx*travel,y-dy*travel)>.25*r) return slots[row+if(left) 0 else 2]
        }
        return -1
    }
}
