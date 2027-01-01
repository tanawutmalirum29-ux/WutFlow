package com.wutflow.app.block

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Independent read-only discovery for the owner-tested Block Blast layout.
 * Search each tray slot separately using the measured board as the spatial scale.
 * RGB is used ONLY to distinguish foreground from its local background. Mask
 * identity and orientation are exclusively occupied grid cells, never color.
 * No controller, board occupancy, batch/refill or legal-action claim. */
internal object WbPieceDiscovery {
    data class Candidate(val slot:Int,val piece:WbPieceCandidate)
    private data class Box(val l:Int,val t:Int,val r:Int,val b:Int){
        val w get()=r-l
        val h get()=b-t
    }
    private fun chan(rgb:Int,n:Int)=(rgb shr n) and 255
    private fun med(hist:IntArray,n:Int):Int{var k=0;for(i in hist.indices){k+=hist[i];if(k>n/2)return i};return 0}
    fun find(w:Int,h:Int,rgb:IntArray,board:WbRect):List<Candidate>{
        if(w !in 160..768||h !in 160..768||rgb.size!=w*h||!board.valid)return emptyList()
        val cell=(board.width*w+board.height*h)/16.0
        if(cell<16||abs(board.width*w-board.height*h)>cell*.5)return emptyList()
        // The verified game has a three-slot horizontal tray under the measured
        // board. The ROI and pitch scale with the actual measured grid, not screen
        // pixel coordinates. Outside this layout, abstain.
        val left=(board.left*w).roundToInt();val right=(board.right*w).roundToInt()
        val top=(board.bottom*h+cell*.20).roundToInt()
        val bottom=min(h,(board.bottom*h+cell*4.0).roundToInt())
        if(top<0||bottom-top<cell*2||right-left<cell*7)return emptyList()
        val out=ArrayList<Candidate>()
        for(slot in 0..2){
            val l=(left+(right-left)*slot/3.0).roundToInt()
            val r=(left+(right-left)*(slot+1)/3.0).roundToInt()
            val rw=r-l;val rh=bottom-top
            val hist=Array(3){IntArray(256)};val shifts=intArrayOf(16,8,0)
            for(y in top until bottom)for(x in l until r)for(c in 0..2)hist[c][chan(rgb[y*w+x],shifts[c])]++
            val bg=IntArray(3){med(hist[it],rw*rh)}
            fun distance(x:Int,y:Int)=shifts.indices.maxOf{abs(chan(rgb[y*w+x],shifts[it])-bg[it])}
            val dh=IntArray(256)
            for(y in top until bottom)for(x in l until r)dh[distance(x,y)]++
            val noise=med(dh,rw*rh);if(noise>9)continue
            val threshold=max(15,noise*5+5)
            // Connected components include attached cast shadows. Uniform
            // backgrounds and empty slots produce no candidate.
            val mask=BooleanArray(rw*rh){i->distance(l+i%rw,top+i/rw)>threshold}
            val seen=BooleanArray(mask.size);val queue=IntArray(mask.size)
            val boxes=mutableListOf<Box>()
            for(i in mask.indices){
                if(!mask[i]||seen[i])continue
                var head=0;var tail=1;queue[0]=i;seen[i]=true
                var x0=rw;var x1=0;var y0=rh;var y1=0
                fun visit(j:Int){if(!seen[j]&&mask[j]){seen[j]=true;queue[tail++]=j}}
                while(head<tail){val j=queue[head++];val x=j%rw;val y=j/rw
                    x0=min(x0,x);x1=max(x1,x);y0=min(y0,y);y1=max(y1,y)
                    if(x>0)visit(j-1);if(x+1<rw)visit(j+1);if(y>0)visit(j-rw);if(y+1<rh)visit(j+rw)
                }
                if(tail<cell*cell*.045)continue
                val box=Box(l+x0,top+y0,l+x1+1,top+y1+1)
                if(box.w<cell*.26||box.h<cell*.26)continue
                boxes+=box
            }
            // Touching slot/ROI boundary likely means a dragged piece, unrelated
            // artwork, or partial capture. No width guessing and no new orientation.
            val split=boxes.size>1
            // A true diagonal piece may consist of 2–3 visually separate cell faces.
            // Group only small cell-sized components within this one tray slot, then
            // require a previously observed diagonal mask at the fitted grid below.
            val box=boxes.singleOrNull() ?: if(boxes.size in 2..3 && boxes.all{
                it.w in (cell*.26).toInt()..(cell*.75).toInt() && it.h in (cell*.26).toInt()..(cell*.75).toInt()
            }) Box(boxes.minOf{it.l},boxes.minOf{it.t},boxes.maxOf{it.r},boxes.maxOf{it.b}) else continue
            if(box.l<=l+1||box.r>=r-1||box.t<=top+1||box.b>=bottom-1)continue
            if(box.w>cell*3.8||box.h>cell*3.8)continue
            // Observed 576x1024 game frames: tray pitch about .45 board cell.
            // Fit candidates within a measured scale band and require actual
            // occupied cores plus visible bevel on each occupied cell.
            data class Fit(val cost:Double,val shape:WbShapeMask)
            val fits=mutableListOf<Fit>()
            for(pi in 0..20){
                val pitch=cell*(.40+.10*pi/20)
                if(pitch<10)continue
                for(si in 0..5){
                    val shadow=pitch*.05*si
                    val cols=((box.w-shadow)/pitch).roundToInt();val rows=((box.h-shadow)/pitch).roundToInt()
                    if(cols !in 1..8||rows !in 1..8)continue
                    val ex=abs(box.w-cols*pitch-shadow)/pitch;val ey=abs(box.h-rows*pitch-shadow)/pitch
                    if(ex>.15||ey>.15)continue
                    val ox=box.l+(box.w-cols*pitch)*.5;val oy=box.t+(box.h-rows*pitch)*.5
                    val bits=ArrayList<String>();var ok=true
                    for(y in 0 until rows){
                        val row=StringBuilder()
                        for(x in 0 until cols){
                            val sx=ox+x*pitch;val sy=oy+y*pitch
                            fun patch(a:Double,b:Double,c:Double,d:Double):Pair<Double,IntArray>?{
                                val x0=(sx+a*pitch).roundToInt();val y0=(sy+b*pitch).roundToInt()
                                val x1=(sx+c*pitch).roundToInt();val y1=(sy+d*pitch).roundToInt()
                                if(x0<l||x1>r||y0<top||y1>bottom||x1-x0<2||y1-y0<2)return null
                                val sums=IntArray(3);var fg=0;val n=(x1-x0)*(y1-y0)
                                for(yy in y0 until y1)for(xx in x0 until x1){
                                    val q=rgb[yy*w+xx];if(distance(xx,yy)>threshold)fg++
                                    for(k in 0..2)sums[k]+=chan(q,shifts[k])
                                }
                                return fg.toDouble()/n to IntArray(3){sums[it]/n}
                            }
                            val center=patch(.23,.23,.77,.77)
                            val edges=listOf(patch(.04,.26,.18,.74),patch(.82,.26,.96,.74),patch(.26,.04,.74,.18),patch(.26,.82,.74,.96))
                            if(center==null||edges.any{it==null}){ok=false;break}
                            val contrast=edges.filterNotNull().filter{it.first>=.60}
                                .maxOfOrNull{e->(0..2).maxOf{abs(e.second[it]-center.second[it])}}?:0
                            when{
                                center.first>=.78&&contrast>=14->row.append('1')
                                center.first<=.16->row.append('0')
                                else->{ok=false;break}
                            }
                        }
                        if(!ok)break
                        bits+=row.toString()
                    }
                    if(!ok)continue
                    val shape=WbShapeMask.parse(bits)?:continue
                    if(shape.width!=cols||shape.height!=rows || (split && !wbObservedDiagonal(shape.serial)))continue
                    fits+=Fit(sqrt(ex*ex+ey*ey)+abs(pitch/cell-.45)*.25,shape)
                }
            }
            val best=fits.minByOrNull{it.cost}?:continue
            if(fits.any{it.cost<best.cost+.055 && it.shape.id!=best.shape.id})continue
            val bounds=WbRect(box.l.toDouble()/w,box.t.toDouble()/h,box.r.toDouble()/w,box.b.toDouble()/h)
            out+=Candidate(slot,WbPieceCandidate(best.shape,bounds,0))
        }
        return out
    }
}

/** Per-slot two independent observations. A disappearing or moving slot
 * invalidates its proof, but a moving board/other slot does not. */
internal class WbPieceProof {
    private data class Seen(val candidate:WbPieceDiscovery.Candidate,val stamp:Long)
    private var previous=emptyMap<Int,Seen>()
    fun reset(){previous=emptyMap()}
    fun offer(candidates:List<WbPieceDiscovery.Candidate>,stamp:Long):List<WbPieceCandidate>{
        if(stamp<=0||candidates.map{it.slot}.distinct().size!=candidates.size){reset();return emptyList()}
        val proof=candidates.filter{c->previous[c.slot]?.let{p->
            stamp>p.stamp&&stamp-p.stamp<=2000L&&p.candidate.piece.shape.id==c.piece.shape.id&&
                p.candidate.piece.relative.iou(c.piece.relative)>=.82
        }==true}.map{it.piece}
        previous=candidates.associate{it.slot to Seen(it,stamp)}
        return proof
    }
}
