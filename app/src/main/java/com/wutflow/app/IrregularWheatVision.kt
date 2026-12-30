package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Recover a documented four-cell plot from actual color edges. Layout is
 * only the bounded search area. Support both L and T with four rotations:
 * every occupied center must show soil/wheat, both missing lattice cells
 * must show grass, and exposed lower edges must prove the physical boundary.
 * Never infer a tile solely from its projected map position.
 */
internal object IrregularWheatVision {
    private val sides=listOf(WheatCell(0,-1),WheatCell(-1,0),WheatCell(0,1),WheatCell(1,0))
    private data class Shape(val cells:List<WheatCell>) {
        val cols=cells.maxOf{it.col}+1
        val rows=cells.maxOf{it.row}+1
        val missing=WheatFieldShape.rectangle(cols,rows).filter{it !in cells}
        val edges=cells.flatMap{c->sides.filter{d->WheatCell(c.row+d.row,c.col+d.col) !in cells}.map{d->c to d}}
        val xmin=cells.minOf{it.col-it.row}
        val xmax=cells.maxOf{it.col-it.row}
        val ymin=cells.minOf{it.col+it.row}
        val ymax=cells.maxOf{it.col+it.row}
        val spanW=(xmax-xmin+2).toDouble()
        val spanH=(ymax-ymin)*.5+1
        val midX=(xmax+xmin)*.5
        val midY=(ymax+ymin)*.25
    }
    private val lShapes=WheatFieldShape.lOrientations.map(::Shape)
    private val tShapes=WheatFieldShape.tOrientations.map(::Shape)
    private fun grass(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return g>=80 && g>r+12 && g>b+22
    }
    private fun ground(c:Int)=VisibleWheatVision.earth(c) || HarvestVision.wheat(c)
    private data class Pose(val shape:Shape,val x:Double,val y:Double,val s:Double,val score:Double) {
        fun cx()=x+shape.midX*s
        fun cy()=y+shape.midY*s
        fun field()=VisibleWheatField(shape.cells.map{c->
            OverlayPoint((x+(c.col-c.row)*s).roundToInt(),(y+(c.col+c.row)*s*.5).roundToInt())
        },shape.cols,shape.rows,(s*2).roundToInt(),s.roundToInt(),shape.cells)
    }

    fun locate(f:HarvestFrame,mask:ScanBox?,region:ScanBox,reference:VisibleWheatField?=null,
               requested:WheatFieldShape=WheatFieldShape.L4):VisibleWheatField? {
        if(!region.fits(f.w,f.h) || region.w.toDouble()/region.h !in 1.50..2.90)return null
        // The signed map may still use the old L bounds. Do not make the
        // rectangle wider to match; independently estimate the actual tile size.
        val shapes=when {
            reference!=null -> (lShapes+tShapes).filter{it.cells==reference.cells}
            requested==WheatFieldShape.T4 -> tShapes
            else -> lShapes+tShapes
        }
        val cx=region.x+region.w*.5;val cy=region.y+region.h*.5
        val pad=region.w*.28
        val xMin=maxOf(0,(region.x-pad).roundToInt());val xMax=minOf(f.w-1,(region.right+pad).roundToInt())
        val yMin=maxOf(0,(region.y-pad).roundToInt());val yMax=minOf(f.h-1,(region.bottom+pad).roundToInt())
        val sw=xMax-xMin+1;val sh=yMax-yMin+1
        val kinds=ByteArray(sw*sh){i->
            val x=xMin+i%sw;val y=yMin+i/sw
            val c=f.rgb[y*f.w+x]
            when {
                mask!=null && x in mask.x until mask.right && y in mask.y until mask.bottom -> 0
                ground(c)->1
                grass(c)->2
                else->0
            }.toByte()
        }
        fun evaluate(shape:Shape,x:Double,y:Double,s:Double):Pose? {
            fun kind(row:Double,col:Double):Int {
                val px=(x+(col-row)*s).roundToInt()-xMin;val py=(y+(col+row)*s*.5).roundToInt()-yMin
                return if(px in 0 until sw && py in 0 until sh)kinds[py*sw+px].toInt() else 0
            }
            var inside=25
            for(c in shape.cells){
                var n=0
                for(dr in -2..2)for(dc in -2..2)if(kind(c.row+dr*.15,c.col+dc*.15)==1)n++
                if(n<19)return null
                inside=minOf(inside,n)
            }
            var outside=9
            for(c in shape.missing){
                var n=0
                for(dr in -1..1)for(dc in -1..1)if(kind(c.row+dr*.20,c.col+dc*.20)==2)n++
                if(n<7)return null
                outside=minOf(outside,n)
            }
            var all=0;var front=0;var frontCount=0
            val supported=mutableSetOf<WheatCell>()
            for((c,d) in shape.edges){
                var n=0;var joined=0
                for(j in -3..3){
                    val r=c.row+d.col*j*.10;val q=c.col+d.row*j*.10
                    if(kind(r+d.row*.40,q+d.col*.40)==1){
                        when(kind(r+d.row*.60,q+d.col*.60)){
                            2 -> n++
                            1 -> joined++
                        }
                    }
                }
                // An extra, continuously attached tile is not the expected
                // four-cell bed. A road on the edge can safely defer action.
                if(joined>=5){
                    val r=c.row+d.row;val q=c.col+d.col
                    var adjacent=0
                    for(dr in -1..1)for(dc in -1..1)if(kind(r+dr*.20,q+dc*.20)==1)adjacent++
                    if(adjacent>=5)return null
                }
                all+=n
                if(d.row>0 || d.col>0){front+=n;frontCount+=7;if(n>=3)supported+=c}
            }
            if(supported.size<3 || front<frontCount*.62 || all<shape.edges.size*7*.40)return null
            val score=inside/25.0+outside/9.0+all/(shape.edges.size*7.0)+front/frontCount.toDouble()
            return Pose(shape,x,y,s,score)
        }
        fun valid(field:VisibleWheatField,s:Double):Boolean {
            val box=field.bounds()
            return abs(cx-box.x-box.w*.5)<=s*.80 && abs(cy-box.y-box.h*.5)<=s*.65 &&
                box.w/region.w.toDouble() in .64..1.48 && box.h/region.h.toDouble() in .64..1.48 &&
                box.x>=f.w*.08 && box.right<=f.w*.92 && box.y>=f.h*.09 && box.bottom<=f.h*.90 &&
                mask?.overlaps(box)!=true && field.points.all{VisibleWheatVision.inside(f,it,field.tileW,field.tileH,mask)}
        }
        if(reference?.tileCount==4 && shapes.size==1){
            val shape=shapes.single()
            val s=(reference.tileW*.5+reference.tileH)*.5
            val p=reference.points.first();val cell=shape.cells.first()
            if(valid(reference,s) && evaluate(shape,p.x-(cell.col-cell.row)*s,p.y-(cell.col+cell.row)*s*.5,s)!=null)return reference
        }
        val coarse=mutableListOf<Pose>()
        for(shape in shapes){
            val uw=region.w/shape.spanW;val uh=region.h/shape.spanH
            if(uw/uh !in .60..1.70)continue
            val unit=(uw+uh)*.5
            if(unit<13 || unit>f.h*.17)continue
            val step=maxOf(2.0,unit*.10)
            for(iz in -4..4){
                val s=unit*(1+iz*.05)
                if(shape.spanW*s/region.w !in .64..1.48 || shape.spanH*s/region.h !in .64..1.48)continue
                val x0=cx-shape.midX*s;val y0=cy-shape.midY*s
                for(iy in -6..6)for(ix in -6..6)evaluate(shape,x0+ix*step,y0+iy*step,s)?.let{coarse+=it}
            }
        }
        if(coarse.isEmpty())return null
        val refined=ArrayList<Pose>(coarse)
        // Refine each orientation separately, so an ambiguous competing
        // footprint cannot be hidden by four nearby poses of the winner.
        for((shape,poses) in coarse.groupBy{it.shape}){
            for(base in poses.sortedByDescending{it.score}.take(4)){
                val step=maxOf(2.0,base.s*.10)
                for(iz in -2..2)for(iy in -2..2)for(ix in -2..2)
                    evaluate(shape,base.x+ix*step*.30,base.y+iy*step*.30,base.s*(1+iz*.012))?.let{refined+=it}
            }
        }
        val plausible=refined.filter{valid(it.field(),it.s)}
        val best=plausible.maxByOrNull{it.score} ?: return null
        if(plausible.any{p->p.score>=best.score-.05 &&
            (p.shape!=best.shape || hypot(p.cx()-best.cx(),p.cy()-best.cy())>best.s*.55)})return null
        return best.field()
    }
}
