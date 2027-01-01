package com.wutflow.app.block

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Additional occupancy witness for experimental read-only Assist. RGB is
 * foreground/background evidence only. An ambiguous cell invalidates the
 * entire board; no color-to-shape mapping and no assumed empty cell. */
internal object WbBoardRgb {
    private data class Cell(val center:IntArray,val edges:List<IntArray>,val rim:List<IntArray>,val interior:List<IntArray>)
    private fun distance(a:IntArray,b:IntArray)=(0..2).maxOf{abs(a[it]-b[it])}
    fun find(w:Int,h:Int,rgb:IntArray,board:WbRect):Long?{
        if(w !in 160..768||h !in 160..768||rgb.size!=w*h||!board.valid)return null
        val bw=board.width*w;val bh=board.height*h
        if(bw<96||bh<96||abs(bw/bh-1.0)>.09)return null
        val cw=bw/8;val ch=bh/8;val cells=ArrayList<Cell>(64)
        for(y in 0..7)for(x in 0..7){
            val ox=board.left*w+x*cw;val oy=board.top*h+y*ch
            fun sample(l:Double,t:Double,r:Double,b:Double):IntArray?{
                val x0=(ox+l*cw).roundToInt();val x1=(ox+r*cw).roundToInt();val y0=(oy+t*ch).roundToInt();val y1=(oy+b*ch).roundToInt()
                if(x0<0||y0<0||x1>w||y1>h||x1-x0<2||y1-y0<2)return null
                val n=(x1-x0)*(y1-y0);val channels=Array(3){IntArray(n)};var k=0
                for(yy in y0 until y1)for(xx in x0 until x1){val p=rgb[yy*w+xx];channels[0][k]=p shr 16 and 255;channels[1][k]=p shr 8 and 255;channels[2][k]=p and 255;k++}
                return IntArray(3){i->channels[i].sort();channels[i][n/2]}
            }
            val c=sample(.28,.28,.72,.72)?:return null
            val e=listOf(sample(.05,.28,.18,.72),sample(.82,.28,.95,.72),sample(.28,.05,.72,.18),sample(.28,.82,.72,.95)).map{it?:return null}
            val rim=listOf(sample(.00,.30,.055,.70),sample(.945,.30,1.0,.70),
                sample(.30,.00,.70,.055),sample(.30,.945,.70,1.0)).map { it?:return null }
            val inside=listOf(sample(.20,.20,.43,.43),sample(.57,.20,.80,.43),
                sample(.20,.57,.43,.80),sample(.57,.57,.80,.80)).map{it?:return null}
            cells+=Cell(c,e,rim,inside)
        }
        fun range(c:Cell)=c.edges.maxOf{a->c.edges.maxOf{b->distance(a,b)}}
        // A theme may use flat faces rather than raised bevels. The
        // narrow grid seam is a geometric witness, not a known background hue.
        // Use a coherent set of low-contrast cell interiors as the reference,
        // so a board with many same-color pieces is not inferred empty.
        val lows=cells.filter{c->range(c)<10 && c.edges.count{distance(it,c.center)<9}>=3 &&
            c.rim.count{distance(it,c.center)<=15}>=3 && c.interior.all{distance(it,c.center)<=7}}
        if(lows.size<4)return null
        val bg=IntArray(3){i->lows.map{it.center[i]}.sorted()[lows.size/2]}
        val noise=lows.map{distance(it.center,bg)}.sorted()[lows.size/2]
        if(noise>5||lows.count{distance(it.center,bg)<=max(6,noise*3)}<4)return null
        val margin=max(6,noise*4)
        fun raised(c:Cell)=distance(c.center,bg)>=max(16,noise*8) && range(c)>=12 && c.edges.maxOf{distance(it,c.center)}>=9
        fun flat(c:Cell)=distance(c.center,bg)>=max(28,noise*10) &&
            c.interior.all{distance(it,bg)>=max(24,noise*8)&&distance(it,c.center)<=18} &&
            c.rim.any{distance(it,c.center)>=15}
        fun strong(c:Cell)=raised(c)||flat(c)
        var bits=0L
        for((i,c) in cells.withIndex()){
            val delta=distance(c.center,bg);val out=c.edges.indices.filter{distance(c.edges[it],bg)>margin}
            val x=i%8;val y=i/8
            val explained=out.singleOrNull()?.let{when(it){0->x==0||strong(cells[i-1]);1->x==7||strong(cells[i+1]);2->y==0||strong(cells[i-8]);else->y==7||strong(cells[i+8])}}==true
            when{
                strong(c)->bits=bits or (1L shl i)
                delta<=margin && (out.isEmpty() || explained)->Unit
                // An isoluminant face is not empty: require at least two raised
                // edge witnesses, otherwise abstain instead of inventing a tile.
                delta>margin && range(c)>=25 && out.size>=2 && c.edges.maxOf{distance(it,c.center)}>=15 ->bits=bits or (1L shl i)
                else->return null
            }
        }
        return bits
    }
}
