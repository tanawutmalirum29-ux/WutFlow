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
    /** Same-position texture from all four regions must corroborate a failed
     * pan before choosing another starting point. Uncertain scene change is
     * not permission to retry a gesture. */
    fun stationary(old:HarvestFrame,now:HarvestFrame,mask:ScanBox?):Boolean {
        if(old.w!=now.w || old.h!=now.h)return false
        val a=reduced(old);val b=reduced(now)
        val n=IntArray(4);val equal=IntArray(4)
        for(y in 12 until 78 step 4)for(x in 18 until 142 step 4){
            val px=x*now.w/W;val py=y*now.h/H
            if(mask!=null && px in mask.x until mask.right && py in mask.y until mask.bottom)continue
            val i=y*W+x
            if(difference(a[i],a[i+1])+difference(a[i],a[i+W])<35)continue
            val q=(if(x>=W/2)1 else 0)+(if(y>=H/2)2 else 0)
            n[q]++;if(difference(a[i],b[i])<=45)equal[q]++
        }
        return n.indices.count{n[it]>=15 && equal[it]>=n[it]*.72}>=3
    }
    /** A verified native tool temporarily covers one part of the farm. Check
     * independent texture outside its fan and W, tolerating only sub-tile
     * compositor jitter. Do not accept a generic screen change as a lock. */
    fun stationaryOutsideTool(old:HarvestFrame,now:HarvestFrame,mask:ScanBox?,tool:ScanBox,maxShift:Int,
                              minimumQuadrants:Int=3):Boolean {
        return stationaryOutsideRegions(old,now,listOfNotNull(mask,tool),maxShift,minimumQuadrants)
    }
    /** Separate native controls and the cultivated area; their bounding union
     * would incorrectly discard all the independent surrounding landmarks. */
    fun stationaryOutsideRegions(old:HarvestFrame,now:HarvestFrame,regions:List<ScanBox>,maxShift:Int,
                                 minimumQuadrants:Int=3):Boolean {
        if(old.w!=now.w || old.h!=now.h || maxShift<0 || minimumQuadrants !in 2..3)return false
        val a=reduced(old)
        fun blocked(x:Int,y:Int)=regions.any{x in it.x until it.right && y in it.y until it.bottom}
        val pts=ArrayList<Int>()
        for(y in 12 until 78 step 3)for(x in 18 until 142 step 3){
            val p=y*W+x
            val px=x*now.w/W;val py=y*now.h/H
            if(!blocked(px,py) && difference(a[p],a[p+1])+difference(a[p],a[p+W])>=35)pts+=p
        }
        val shifts=(listOf(0)+(-maxShift..maxShift step 2)).distinct()
        for(dy in shifts)for(dx in shifts){
            val n=IntArray(4);val good=IntArray(4)
            for(p in pts){
                val ox=p%W;val oy=p/W;val px=ox*now.w/W;val py=oy*now.h/H
                val x=px+dx;val y=py+dy
                if(x !in 0 until now.w || y !in 0 until now.h || blocked(x,y))continue
                val q=(if(ox>=W/2)1 else 0)+(if(oy>=H/2)2 else 0)
                n[q]++
                if(difference(old.rgb[py*old.w+px],now.rgb[y*now.w+x])<=65)good[q]++
            }
            // A seed fan may occupy the whole left side. The selected
            // soil outline and paired pager are additional independent proof;
            // require stronger pixel support in the two remaining quadrants.
            val minSamples=if(minimumQuadrants==2)35 else 20
            val ratio=if(minimumQuadrants==2).75 else .65
            if(n.indices.count{n[it]>=minSamples && good[it]>=n[it]*ratio}>=minimumQuadrants)return true
        }
        return false
    }

    /** Opening a native picker can recenter the farm by more than a tile.
     * Verify the already measured translation AGAIN using raw texture outside
     * the newly opened fan. The mask is fixed screen UI; the fan exists only
     * in the destination frame, so do not mask its old world coordinates. */
    fun translatedOutsideTool(old:HarvestFrame,now:HarvestFrame,mask:ScanBox?,tool:ScanBox,
                              shift:ScreenPan,jitter:Int):Boolean {
        if(old.w!=now.w || old.h!=now.h || jitter<0 || shift.score<.48)return false
        val a=reduced(old)
        fun contains(b:ScanBox?,x:Int,y:Int)=b!=null && x in b.x until b.right && y in b.y until b.bottom
        val points=ArrayList<Int>()
        for(y in 12 until 78 step 3)for(x in 18 until 142 step 3){
            val p=y*W+x;val px=x*old.w/W;val py=y*old.h/H
            if(!contains(mask,px,py) && difference(a[p],a[p+1])+difference(a[p],a[p+W])>=35)points+=p
        }
        val offsets=(listOf(0)+(-jitter..jitter step 2)).distinct()
        for(oy in offsets)for(ox in offsets){
            val n=IntArray(4);val good=IntArray(4)
            for(p in points){
                val px=(p%W)*old.w/W;val py=(p/W)*old.h/H
                val x=px+shift.dx+ox;val y=py+shift.dy+oy
                if(x !in now.w/12 until now.w*11/12 || y !in now.h/12 until now.h*11/12 ||
                    contains(mask,x,y) || contains(tool,x,y))continue
                val q=(if(x>=now.w/2)1 else 0)+(if(y>=now.h/2)2 else 0)
                n[q]++
                if(difference(old.rgb[py*old.w+px],now.rgb[y*now.w+x])<=65)good[q]++
            }
            if(n.indices.count{n[it]>=35 && good[it]>=n[it]*.75}>=2)return true
        }
        return false
    }

    /** Prove an action-induced recenter using independent textured farm
     * pixels in at least two quadrants. The old tool fan, changed plants,
     * result panel and rewards are unrelated to the camera transform and
     * are excluded in their respective coordinate systems. */
    fun registeredOutsideRegions(old:HarvestFrame,now:HarvestFrame,oldRegions:List<ScanBox>,
                                 newRegions:List<ScanBox>,shift:ScreenPan,jitter:Int=4):Boolean {
        if(old.w!=now.w || old.h!=now.h || jitter<0)return false
        if((shift.dx!=0 || shift.dy!=0) && shift.score<.45)return false
        fun blocked(regions:List<ScanBox>,x:Int,y:Int)=regions.any{x in it.x until it.right && y in it.y until it.bottom}
        val a=reduced(old)
        val points=ArrayList<Int>()
        for(y in 12 until 78 step 3)for(x in 18 until 142 step 3){
            val i=y*W+x;val px=x*old.w/W;val py=y*old.h/H
            if(!blocked(oldRegions,px,py) && difference(a[i],a[i+1])+difference(a[i],a[i+W])>=35)points+=i
        }
        val offsets=(listOf(0)+(-jitter..jitter step 2)).distinct()
        for(oy in offsets)for(ox in offsets){
            val n=IntArray(4);val good=IntArray(4)
            for(i in points){
                val px=(i%W)*old.w/W;val py=(i/W)*old.h/H
                val x=px+shift.dx+ox;val y=py+shift.dy+oy
                if(x !in now.w/12 until now.w*11/12 || y !in now.h/12 until now.h*11/12 ||
                    blocked(newRegions,x,y))continue
                val q=(if(x>=now.w/2)1 else 0)+(if(y>=now.h/2)2 else 0)
                n[q]++;if(difference(old.rgb[py*old.w+px],now.rgb[y*now.w+x])<=65)good[q]++
            }
            if(n.indices.count{n[it]>=28 && good[it]>=n[it]*.72}>=2)return true
            // A wide native fan plus the new result panel can leave one
            // large region and two small separated regions. Require stronger
            // consensus in ALL three and enough total texture; do not accept
            // a single moving truck or a result-overlay match as camera motion.
            if(n.indices.any{n[it]>=40 && good[it]>=n[it]*.72} &&
                n.indices.count{n[it]>=12 && good[it]>=n[it]*.82}>=2 &&
                n.indices.count{n[it]>=12 && good[it]>=n[it]*.72}>=3 &&
                good.sum()>=80)return true
        }
        return false
    }
    /** A recovery pinch can start without a recognized landmark. Verify a
     * coherent reduction in photographed texture, not a gesture callback or
     * generic change in pixels. The expected pinch center bounds the search. */
    fun zoomedOut(old:HarvestFrame,now:HarvestFrame,mask:ScanBox?,pinch:Pinch):Boolean {
        if(old.w!=now.w || old.h!=now.h || now.w<240 || now.h<135)return false
        val a=reduced(old)
        val cx=(pinch.first[0].x+pinch.second[0].x)*.5
        val cy=(pinch.first[0].y+pinch.second[0].y)*.5
        fun masked(x:Int,y:Int)=mask?.let{x*now.w/W in it.x until it.right && y*now.h/H in it.y until it.bottom}==true
        val pts=ArrayList<Int>()
        for(y in 14 until 76 step 3)for(x in 24 until 136 step 3){
            val p=y*W+x
            if(!masked(x,y) && difference(a[p],a[p+1])+difference(a[p],a[p+W])>=35)pts+=p
        }
        if(pts.size<100)return false
        fun score(scale:Double,dx:Int,dy:Int):Double {
            val totals=IntArray(4);val good=IntArray(4);var sum=0.0;var count=0
            for(p in pts){
                val ox=p%W;val oy=p/W
                val px=ox*old.w/W;val py=oy*old.h/H
                val x=(cx+(px-cx)*scale+dx*now.w.toDouble()/W).roundToInt()
                val y=(cy+(py-cy)*scale+dy*now.h.toDouble()/H).roundToInt()
                if(x !in now.w/16 until now.w*15/16 || y !in now.h/10 until now.h*9/10 || masked(x*W/now.w,y*H/now.h))continue
                val q=(if(ox>=W/2)1 else 0)+(if(oy>=H/2)2 else 0)
                // Sample original-resolution pixels at the projected point;
                // downsampled edge pixels alias differently after a pinch.
                val diff=difference(old.rgb[py*old.w+px],now.rgb[y*now.w+x]);totals[q]++;if(diff<=95)good[q]++
                sum+=(1-diff/150.0).coerceAtLeast(0.0);count++
            }
            if(count<pts.size*.65 || totals.indices.count{totals[it]>=15 && good[it]>=totals[it]*.55}<3)return 0.0
            return sum/count
        }
        var stationaryBest=0.0;var shrunkBest=0.0
        for(dy in -4..4 step 2)for(dx in -6..6 step 2){
            stationaryBest=maxOf(stationaryBest,score(1.0,dx,dy))
            for(i in 22..36)shrunkBest=maxOf(shrunkBest,score(i*.025,dx,dy))
        }
        return shrunkBest>=.57 && shrunkBest-stationaryBest>=.10
    }
    /** Geometric upper bound on the evidence that can survive a proposed
     * pan. This is NOT proof of motion: the fresh frame still has to satisfy
     * exactly the same pixel and quadrant tests in refineDrag. */
    internal class PanOverlap(private val w:Int,private val h:Int,
                              private val mask:ScanBox?,private val sources:List<OverlayPoint>) {
        fun supports(dx:Int,dy:Int):Boolean {
            if(sources.size<80)return false
            val counts=IntArray(4)
            for(p in sources) {
                val x=p.x+dx;val y=p.y+dy
                if(x !in 6*w/W until 154*w/W || y !in 5*h/H until 85*h/H ||
                    mask!=null && x in mask.x until mask.right && y in mask.y until mask.bottom)continue
                val q=(if(p.x>=w/2)1 else 0)+(if(p.y>=h/2)2 else 0)
                counts[q]++
            }
            return counts.sum()>=sources.size*.55 && counts.count{it>=15}>=3
        }
    }

    private fun motionPoints(f:HarvestFrame,a:IntArray,mask:ScanBox?):List<Int> {
        val points=ArrayList<Int>(600)
        for(y in 10 until 80 step 4)for(x in 16 until 145 step 4) {
            val p=y*W+x
            val fx=x*f.w/W;val fy=y*f.h/H
            if(mask!=null && fx in mask.x until mask.right && fy in mask.y until mask.bottom)continue
            if(difference(a[p],a[p+1])+difference(a[p],a[p+W])>=35)points+=p
        }
        return points
    }

    fun panOverlap(f:HarvestFrame,mask:ScanBox?):PanOverlap =
        PanOverlap(f.w,f.h,mask,motionPoints(f,reduced(f),mask)
            .map{OverlayPoint(it%W*f.w/W,it/W*f.h/H)})

    fun estimate(old:HarvestFrame,now:HarvestFrame,mask:ScanBox?,drag:OverlayPoint?=null):ScreenPan? {
        if(old.w!=now.w || old.h!=now.h || now.w<240 || now.h<135)return null
        val a=reduced(old);val b=reduced(now)
        val points=motionPoints(old,a,mask)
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
        if(drag!=null){
            val coarse=OverlayPoint((bx.toDouble()*now.w/W).roundToInt(),(by.toDouble()*now.h/H).roundToInt())
            return refineDrag(old,now,mask,points,coarse,drag)
        }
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

    /** Downsampling can align a different row of identical furrows. Test raw
     * pixels around the unconstrained peak and along both directions of the
     * stroke. The requested direction never counts as visual evidence. */
    private fun refineDrag(old:HarvestFrame,now:HarvestFrame,mask:ScanBox?,points:List<Int>,
                           coarse:OverlayPoint,drag:OverlayPoint):ScreenPan? {
        val w=now.w;val h=now.h
        val xs=IntArray(points.size){points[it]%W*w/W}
        val ys=IntArray(points.size){points[it]/W*h/H}
        val totals=IntArray(4);val matches=IntArray(4)
        fun score(dx:Int,dy:Int):Double {
            totals.fill(0);matches.fill(0)
            var sum=0.0;var count=0
            for(i in xs.indices){
                val x=xs[i]+dx;val y=ys[i]+dy
                if(x !in 6*w/W until 154*w/W || y !in 5*h/H until 85*h/H)continue
                if(mask!=null && x in mask.x until mask.right && y in mask.y until mask.bottom)continue
                val diff=difference(old.rgb[ys[i]*w+xs[i]],now.rgb[y*w+x])
                val q=(if(xs[i]>=w/2)1 else 0)+(if(ys[i]>=h/2)2 else 0)
                totals[q]++
                if(diff<=95)matches[q]++
                sum+=(1-diff/150.0).coerceAtLeast(0.0)
                count++
            }
            if(count<points.size*.55 || totals.indices.count{totals[it]>=15 && matches[it]>=totals[it]*.45}<3)return 0.0
            return sum/count
        }
        val zero=score(0,0)
        var best=zero;var mx=0;var my=0
        fun check(x:Int,y:Int){
            val s=score(x,y)
            if(s>best){best=s;mx=x;my=y}
        }
        val radius=maxOf(2,w/W,h/H)
        for(y in -radius..radius)for(x in -radius..radius)check(coarse.x+x,coarse.y+y)
        val length=maxOf(abs(drag.x),abs(drag.y))
        if(length==0)return null
        for(i in length/5..length*3/2){
            val dx=(drag.x*i.toDouble()/length).roundToInt()
            val dy=(drag.y*i.toDouble()/length).roundToInt()
            // Rounding the two display axes independently can shift the
            // shorter axis by a pixel when the game scales the gesture.
            for(offset in -1..1){
                val x=if(abs(drag.x)<length)dx+offset else dx
                val y=if(abs(drag.x)<length)dy else dy+offset
                check(x,y);check(-x,-y)
            }
        }
        if(best<.48 || best-zero<.12 || mx==0 && my==0)return null
        return ScreenPan(mx,my,best)
    }
}
