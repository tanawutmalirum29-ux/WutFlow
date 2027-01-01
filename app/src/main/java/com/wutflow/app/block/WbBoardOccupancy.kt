package com.wutflow.app.block

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Independent offline-style grayscale board occupancy. Caller must provide a
 * current coherent grid proposal from the same accepted stable frame. Unknown
 * cells abstain the entire board, never become zero. The low-texture reference
 * requires at least four mutually consistent cell surfaces; near-full,
 * different-theme or occluded boards are not assumed readable. */
internal object WbBoardOccupancy {
    private data class Cell(val center:Double,val bevel:Double,val range:Double,val edges:List<Double>)
    fun find(w:Int,h:Int,pixels:IntArray,board:WbRect):Long? {
        if(w !in 160..768 || h !in 160..768 || pixels.size!=w*h || pixels.any{it !in 0..255} || !board.valid)return null
        val bw=board.width*w;val bh=board.height*h
        if(bw<96||bh<96||abs(bw/bh-1.0)>.09)return null
        val cw=bw/8;val ch=bh/8
        val cells=ArrayList<Cell>()
        for(y in 0..7)for(x in 0..7){
            val ox=board.left*w+x*cw;val oy=board.top*h+y*ch
            fun sample(l:Double,t:Double,r:Double,b:Double):Double?{
                val x0=(ox+l*cw).roundToInt();val x1=(ox+r*cw).roundToInt()
                val y0=(oy+t*ch).roundToInt();val y1=(oy+b*ch).roundToInt()
                if(x0<0||y0<0||x1>w||y1>h||x1-x0<2||y1-y0<2)return null
                val values=IntArray((x1-x0)*(y1-y0));var k=0
                for(yy in y0 until y1)for(xx in x0 until x1)values[k++]=pixels[yy*w+xx]
                values.sort();return values[values.size/2].toDouble()
            }
            val center=sample(.28,.28,.72,.72)?:return null
            val edge=listOf(sample(.05,.28,.18,.72),sample(.82,.28,.95,.72),
                sample(.28,.05,.72,.18),sample(.28,.82,.72,.95)).map{it?:return null}
            cells+=Cell(center,edge.maxOf{abs(center-it)},edge.maxOrNull()!!-edge.minOrNull()!!,edge)
        }
        val lows=cells.filter{it.range<6.0}.map{it.center}.sorted()
        if(lows.size<4)return null
        val bg=lows[lows.size/2];val noise=lows.map{abs(it-bg)}.sorted()[lows.size/2]
        if(noise>4.0)return null
        fun strong(c:Cell)=abs(c.center-bg)>=max(12.0,noise*8)&&c.range>=12&&c.bevel>=8
        val emptyMargin=max(5.0,noise*5)
        var bits=0L
        for((i,c) in cells.withIndex()){
            val delta=abs(c.center-bg)
            val outliers=c.edges.indices.filter{abs(c.edges[it]-bg)>emptyMargin}
            val x=i%8;val y=i/8
            // An isolated edge can include the grid border or an adjacent
            // raised tile due to the measured rectangle's edge uncertainty.
            // Only accept it as background when its direction is explained
            // by the outer board edge or a strongly observed neighbor.
            val boundaryOrNeighbor=outliers.singleOrNull()?.let{side->
                when(side){
                    0->x==0||strong(cells[i-1])
                    1->x==7||strong(cells[i+1])
                    2->y==0||strong(cells[i-8])
                    else->y==7||strong(cells[i+8])
                }
            }==true
            when {
                delta<=emptyMargin && c.bevel<7&&c.range<8 -> Unit
                delta<=emptyMargin && outliers.size==1 && boundaryOrNeighbor -> Unit
                strong(c) -> bits=bits or (1L shl i)
                c.range>=25&&c.bevel>=15&&outliers.size>=2 -> bits=bits or (1L shl i)
                else -> return null
            }
        }
        return bits
    }
    fun upright(w:Int,h:Int,gray:IntArray,board:WbRect,rotationToUpright:Int):Long? {
        if(rotationToUpright !in 0..3 || w !in 160..768 || h !in 160..768 || gray.size!=w*h)return null
        val (rw,rh,p)=WbTrayProposal.rotate(w,h,gray,rotationToUpright)
        return find(rw,rh,p,WbTrayProposal.rectToRotation(board,rotationToUpright))
    }
}

/** Score-free stable full-tray snapshot. No missing-slot inference; no verified
 * game transition from a complete tray alone. Board is normalized upright;
 * piece rectangles belong to the original viewport. All live action remains gated. */
internal enum class WbObservationEvidence { TWO_STABLE_GRAYSCALE_CANDIDATES }
internal data class WbReadOnlyObservation(val capture:WbFrameCapture,val board:Long,val tray:WbFullTray,
    val evidence:WbObservationEvidence=WbObservationEvidence.TWO_STABLE_GRAYSCALE_CANDIDATES,
    val verifiedTransition:Boolean=false)
