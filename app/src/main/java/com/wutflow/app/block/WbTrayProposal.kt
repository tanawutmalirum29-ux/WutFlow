package com.wutflow.app.block

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Candidate geometry only, never a shape identity, occupancy proof or action.
 * Fits three foreground objects on one evenly spaced tray axis, demonstrates a
 * common cell pitch from their observed extents, and abstains on partial or
 * competing triples. The board and all ratios are measured, not pixel constants. */
internal object WbTrayProposal {
    data class Candidate(val tray:WbRect,val slots:List<WbRect>,val pieces:List<WbRect>,val pitchRatio:Double,
                         val shadowRatio:Double,val background:Double,val noise:Double,val fitError:Double,
                         val rotationToUpright:Int) {
        fun regions(board:WbRect)=mapOf(WbRegion.BOARD to board,WbRegion.TRAY to tray,
            WbRegion.SLOT_1 to slots[0],WbRegion.SLOT_2 to slots[1],WbRegion.SLOT_3 to slots[2])
    }
    private data class Box(val x0:Int,val y0:Int,val x1:Int,val y1:Int,val area:Int){
        val width get()=x1-x0
        val height get()=y1-y0
        val cx get()=(x0+x1)*.5
        val cy get()=(y0+y1)*.5
    }
    private data class Fit(val pitch:Double,val error:Double,val shadow:Double)
    private data class Plan(val boxes:List<Box>,val fit:Fit,val cost:Double)
    private fun median(hist:IntArray,n:Int):Double {
        if(n<=0)return 0.0
        val a=(n-1)/2;val b=n/2
        var seen=0;var first=-1
        for(i in hist.indices){
            seen+=hist[i]
            if(first<0 && seen>a)first=i
            if(seen>b)return (first+i)*.5
        }
        return 0.0
    }
    private fun fitPitch(boxes:List<Box>,cell:Double):Fit? {
        val dims=boxes.flatMap{listOf(it.width.toDouble(),it.height.toDouble())}
        val sorted=dims.sorted()
        val median=(sorted[2]+sorted[3])*.5
        if(sorted.last()-sorted.first()<median*.12)return null
        var largest=0.0
        val fits=ArrayList<Fit>()
        for(i in 0..399){
            val p=cell*(.18+.68*i/399)
            for(j in 0..12){
                val shadow=p*.30*j/12
                var minN=9;var maxN=0;var error=0.0;var maxError=0.0
                for(d in dims){
                    val n=((d-shadow)/p).roundToInt()
                    if(n !in 1..8){maxError=1.0;break}
                    minN=min(minN,n);maxN=max(maxN,n)
                    val e=abs(d-n*p-shadow)/p
                    error+=e*e;maxError=max(maxError,e)
                    if(maxError>=.13)break
                }
                if(maxError>=.13 || minN==maxN)continue
                val rms=sqrt(error/dims.size)
                if(rms<.08){largest=max(largest,p);fits+=Fit(p,rms,shadow)}
            }
        }
        return fits.filter{it.pitch>=largest*.93}.minByOrNull{it.error}
    }
    internal fun rectToRotation(r:WbRect,k:Int)=when(k){
        1->WbRect(1-r.bottom,r.left,1-r.top,r.right)
        2->WbRect(1-r.right,1-r.bottom,1-r.left,1-r.top)
        3->WbRect(r.top,1-r.right,r.bottom,1-r.left)
        else->r
    }
    internal fun rotate(w:Int,h:Int,p:IntArray,k:Int):Triple<Int,Int,IntArray>{
        if(k==0)return Triple(w,h,p)
        val rw=if(k%2==1)h else w
        val rh=if(k%2==1)w else h
        val out=IntArray(p.size)
        for(y in 0 until h)for(x in 0 until w){
            val j=when(k){
                1->x*rw+(h-1-y)
                2->(h-1-y)*rw+(w-1-x)
                else->(w-1-x)*rw+y
            }
            out[j]=p[y*w+x]
        }
        return Triple(rw,rh,out)
    }
    fun find(w:Int,h:Int,gray:IntArray,board:WbRect):Candidate? {
        if(w !in 160..768 || h !in 160..768 || gray.size!=w*h || !board.valid ||
            gray.any{it !in 0..255})return null
        val found=ArrayList<Candidate>()
        for(k in 0..3){
            val b=rectToRotation(board,k)
            val rw=if(k%2==1)h else w;val rh=if(k%2==1)w else h
            val cell=(b.width*rw+b.height*rh)/16
            if((1-b.bottom)*rh<cell*1.2)continue
            val (_,_,pixels)=rotate(w,h,gray,k)
            val candidate=below(rw,rh,pixels,b)?:continue
            val undo=(4-k)%4
            fun back(r:WbRect)=rectToRotation(r,undo)
            found+=candidate.copy(tray=back(candidate.tray),slots=candidate.slots.map(::back),
                pieces=candidate.pieces.map(::back),rotationToUpright=k)
        }
        // A top/bottom/side rival is ambiguous, not permission to choose arbitrarily.
        return found.singleOrNull()
    }
    private fun below(w:Int,h:Int,p:IntArray,b:WbRect):Candidate? {
        val bx0=(b.left*w).roundToInt();val bx1=(b.right*w).roundToInt()
        val by0=(b.top*h).roundToInt();val by1=(b.bottom*h).roundToInt()
        val cell=(bx1-bx0+by1-by0)/16.0
        if(cell<12)return null
        val y0=by1+(.06*cell).roundToInt()
        val th=h-y0
        if(y0 !in 0 until h || th<cell)return null
        val size=w*th
        val hist=IntArray(256)
        for(i in 0 until size)hist[p[y0*w+i]]++
        val bg=median(hist,size)
        val noiseHist=IntArray(256)
        for(i in 0 until size)noiseHist[abs(p[y0*w+i]-bg).roundToInt().coerceIn(0,255)]++
        val noise=median(noiseHist,size)
        if(noise>8)return null
        var mask=BooleanArray(size){abs(p[y0*w+it]-bg)>max(7.0,noise*6)}
        // Bridge neighboring bevels on the measured board scale, not a palette.
        val rounds=max(1,(cell*.025).roundToInt())
        repeat(rounds){val src=mask;mask=BooleanArray(size){i->
            val x=i%w;val y=i/w
            src[i] || x>0&&src[i-1] || x+1<w&&src[i+1] || y>0&&src[i-w] || y+1<th&&src[i+w]
        }}
        repeat(rounds){val src=mask;mask=BooleanArray(size){i->
            val x=i%w;val y=i/w
            src[i] && x>0&&src[i-1] && x+1<w&&src[i+1] && y>0&&src[i-w] && y+1<th&&src[i+w]
        }}
        // Fill holes enclosed by a connected foreground group. Used only for its
        // bounds, never to infer occupied shape cells.
        val queue=IntArray(size);val outside=BooleanArray(size)
        var start=0;var end=0
        fun seed(i:Int){if(!mask[i]&&!outside[i]){outside[i]=true;queue[end++]=i}}
        for(x in 0 until w){seed(x);seed((th-1)*w+x)}
        for(y in 0 until th){seed(y*w);seed(y*w+w-1)}
        while(start<end){
            val i=queue[start++];val x=i%w;val y=i/w
            if(x>0)seed(i-1);if(x+1<w)seed(i+1);if(y>0)seed(i-w);if(y+1<th)seed(i+w)
        }
        for(i in mask.indices)if(!outside[i])mask[i]=true
        val seen=BooleanArray(size);val boxes=ArrayList<Box>()
        for(index in mask.indices){
            if(seen[index]||!mask[index])continue
            start=0;end=1;queue[0]=index;seen[index]=true
            var minX=w;var maxX=0;var minY=th;var maxY=0
            fun visit(i:Int){if(mask[i]&&!seen[i]){seen[i]=true;queue[end++]=i}}
            while(start<end){
                val i=queue[start++];val x=i%w;val y=i/w
                minX=min(minX,x);maxX=max(maxX,x);minY=min(minY,y);maxY=max(maxY,y)
                if(x>0)visit(i-1);if(x+1<w)visit(i+1);if(y>0)visit(i-w);if(y+1<th)visit(i+w)
            }
            val r=Box(minX,minY+y0,maxX+1,maxY+1+y0,end)
            if(end<max(10,(cell*cell*.045).toInt()) || min(r.width,r.height)<cell*.16 ||
                max(r.width,r.height)>cell*3.8 || r.area.toDouble()/(r.width*r.height)<.28)continue
            boxes+=r
            if(boxes.size>30)return null
        }
        if(boxes.size<3)return null
        val plans=ArrayList<Plan>()
        for(i in 0 until boxes.size-2)for(j in i+1 until boxes.size-1)for(k in j+1 until boxes.size){
            val trip=listOf(boxes[i],boxes[j],boxes[k]).sortedBy{it.cx}
            val gap1=trip[1].cx-trip[0].cx;val gap2=trip[2].cx-trip[1].cx
            if(min(gap1,gap2)<cell*1.2 || max(gap1,gap2)/min(gap1,gap2)>1.45)continue
            val spread=trip.maxOf{it.cy}-trip.minOf{it.cy}
            if(spread>cell*.35 || trip.any{it.cx<bx0 || it.cx>bx1})continue
            val fit=fitPitch(trip,cell)?:continue
            plans+=Plan(trip,fit,fit.error+spread/cell+abs(gap1-gap2)/cell)
        }
        val best=plans.minByOrNull{it.cost}?:return null
        if(plans.any{it!==best && it.cost<best.cost+.12})return null
        val trip=best.boxes
        // Infer slot boundaries from observed centers, and modest margin around
        // current visible piece extents. Future frames must revalidate the layout.
        val cuts=doubleArrayOf(
            max(0.0,min(trip[0].x0.toDouble(),trip[0].cx-(trip[1].cx-trip[0].cx)*.5)),
            (trip[0].cx+trip[1].cx)*.5,(trip[1].cx+trip[2].cx)*.5,
            min(w.toDouble(),max(trip[2].x1.toDouble(),trip[2].cx+(trip[2].cx-trip[1].cx)*.5)))
        val top=max(by1.toDouble(),trip.minOf{it.y0}.toDouble()-cell*.35)
        val bottom=min(h.toDouble(),trip.maxOf{it.y1}.toDouble()+cell*.35)
        fun normalized(l:Double,t:Double,r:Double,bt:Double)=WbRect(l/w,t/h,r/w,bt/h)
        val slots=(0..2).map{normalized(cuts[it],top,cuts[it+1],bottom)}
        val pieces=trip.map{normalized(it.x0.toDouble(),it.y0.toDouble(),it.x1.toDouble(),it.y1.toDouble())}
        if(slots.indices.any{!slots[it].contains(pieces[it])})return null
        val tray=normalized(cuts[0],top,cuts[3],bottom)
        if(!tray.valid || tray.overlaps(b))return null
        return Candidate(tray,slots,pieces,best.fit.pitch/cell,best.fit.shadow/best.fit.pitch,bg,noise,best.fit.error,0)
    }
}

internal fun WbRect.iou(other:WbRect):Double {
    if(!valid || !other.valid)return 0.0
    val area=max(0.0,min(right,other.right)-max(left,other.left))*max(0.0,min(bottom,other.bottom)-max(top,other.top))
    return area/(width*height+other.width*other.height-area).coerceAtLeast(1e-12)
}

/** Temporal confirmation for calibration only. Two distinct compatible stable
 * frame proposals; no inference of a transition or shape registry approval. */
internal class WbAutoCalibration {
    private var prior:WbCalibration?=null
    private var stamp=0L
    fun reset(){prior=null;stamp=0L}
    fun offer(geometry:WbGeometry,regions:Map<WbRegion,WbRect>,bubble:WbRect?,at:Long):WbCalibration? {
        val candidate=WbCalibration(geometry,1,regions.toMap())
        if(at<=0L || candidate.issue(bubble)!=null){reset();return null}
        val last=prior
        if(last!=null && at<=stamp)return null
        val confirmed=last!=null && at-stamp<=6000L && compatible(last,candidate)
        prior=candidate;stamp=at
        return candidate.takeIf{confirmed}
    }
    companion object {
        fun compatible(a:WbCalibration,b:WbCalibration):Boolean {
            if(a.geometry!=b.geometry)return false
            val regions=listOf(WbRegion.BOARD,WbRegion.TRAY,WbRegion.SLOT_1,WbRegion.SLOT_2,WbRegion.SLOT_3)
            return regions.all{region->
                val x=a.regions[region]?:return@all false
                val y=b.regions[region]?:return@all false
                x.iou(y)>=(if(region==WbRegion.BOARD).93 else .75)
            }
        }
    }
}
