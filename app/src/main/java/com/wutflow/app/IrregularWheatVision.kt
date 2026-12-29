package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Independently recover the documented four-cell L using actual colour edges.
 * Layout gives only a bounded search area/size. The two missing lattice cells
 * must show grass, the four occupied centers must show soil/wheat, and the
 * exposed lower rim of each arm must have positive ground-to-grass transitions.
 * The caller separately verifies texture/state before a tool or route is used.
 */
internal object IrregularWheatVision {
    private val cells=WheatFieldShape.lCells
    private val missing=listOf(WheatCell(1,1),WheatCell(2,1))
    private val sides=listOf(WheatCell(0,-1),WheatCell(-1,0),WheatCell(0,1),WheatCell(1,0))
    private val edges=cells.flatMap{c->sides.filter{d->WheatCell(c.row+d.row,c.col+d.col) !in cells}
        .map { d -> c to d }}
    private fun grass(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return g>=80 && g>r+12 && g>b+22
    }
    private fun ground(c:Int)=VisibleWheatVision.earth(c) || HarvestVision.wheat(c)
    private data class Pose(val x:Double,val y:Double,val s:Double,val score:Double)
    fun locate(f:HarvestFrame,mask:ScanBox?,region:ScanBox,reference:VisibleWheatField?=null):VisibleWheatField? {
        if(!region.fits(f.w,f.h) || region.w.toDouble()/region.h !in 2.15..2.90)return null
        val unit=region.w/5.0
        if(unit<13 || unit>f.h*.17)return null
        val cx=region.x+region.w*.5;val cy=region.y+region.h*.5
        val x0=cx+unit*.5;val y0=cy-unit*.5
        // Limit sampling to the actual projected neighborhood, then read only
        // immutable frame-local pixels; no fixed screen coordinates or history.
        val xMin=maxOf(0,(region.x-unit).roundToInt());val xMax=minOf(f.w-1,(region.right+unit).roundToInt())
        val yMin=maxOf(0,(region.y-unit).roundToInt());val yMax=minOf(f.h-1,(region.bottom+unit).roundToInt())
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
        fun evaluate(x:Double,y:Double,s:Double):Pose? {
            fun kind(row:Double,col:Double):Int {
                val px=(x+(col-row)*s).roundToInt()-xMin;val py=(y+(col+row)*s*.5).roundToInt()-yMin
                return if(px in 0 until sw && py in 0 until sh)kinds[py*sw+px].toInt() else 0
            }
            var inside=25
            for(c in cells){
                var n=0
                for(dr in -2..2)for(dc in -2..2)if(kind(c.row+dr*.15,c.col+dc*.15)==1)n++
                if(n<19)return null
                inside=minOf(inside,n)
            }
            var outside=9
            for(c in missing){
                var n=0
                for(dr in -1..1)for(dc in -1..1)if(kind(c.row+dr*.20,c.col+dc*.20)==2)n++
                if(n<7)return null
                outside=minOf(outside,n)
            }
            var all=0;var front=0;var frontCount=0
            val supported=mutableSetOf<WheatCell>()
            for((c,d) in edges){
                var n=0
                for(j in -3..3){
                    val r=c.row+d.col*j*.10;val q=c.col+d.row*j*.10
                    if(kind(r+d.row*.40,q+d.col*.40)==1 && kind(r+d.row*.60,q+d.col*.60)==2)n++
                }
                all+=n
                if(d.row>0 || d.col>0){
                    front+=n;frontCount+=7
                    if(n>=3)supported+=c
                }
            }
            // Every exposed arm/leaf needs its own measured front rim. Missing
            // corner, adjacent rectangle or guessed tile cannot qualify.
            if(supported.size<3 || front<frontCount*.62 || all<edges.size*7*.40)return null
            val score=inside/25.0+outside/9.0+all/(edges.size*7.0)+front/frontCount.toDouble()
            return Pose(x,y,s,score)
        }
        fun valid(field:VisibleWheatField):Boolean {
            val box=field.bounds()
            return abs(cx-box.x-box.w*.5)<=unit*.65 && abs(cy-box.y-box.h*.5)<=unit*.55 &&
                box.x>=f.w*.08 && box.right<=f.w*.92 && box.y>=f.h*.09 && box.bottom<=f.h*.90 &&
                mask?.overlaps(box)!=true && field.points.all{VisibleWheatVision.inside(f,it,field.tileW,field.tileH,mask)}
        }
        // A highlighted tile alters the apparent edge after opening the picker.
        // Keep its already measured pose only if the same actual four interiors,
        // missing grass cells and front rims independently pass on this frame.
        // This avoids a few pixels of edge jitter moving the tool onto a neighbor.
        if(reference?.shape==WheatFieldShape.L4 && valid(reference)){
            val p=reference.points.first()
            val s=(reference.tileW*.5+reference.tileH)*.5
            if(s/unit in .84..1.18 && evaluate(p.x.toDouble(),p.y.toDouble(),s)!=null)return reference
        }
        val step=maxOf(2.0,unit*.10)
        val coarse=mutableListOf<Pose>()
        for(iz in -3..3){
            val s=unit*(1+iz*.055)
            for(iy in -6..6)for(ix in -6..6)evaluate(x0+ix*step,y0+iy*step,s)?.let{coarse+=it}
        }
        val best0=coarse.maxByOrNull{it.score} ?: return null
        // Refine true boundary intercepts to improve cell-center/textural checks.
        val refined=mutableListOf(best0)
        for(base in coarse.sortedByDescending{it.score}.take(4))for(iz in -2..2)
            for(iy in -2..2)for(ix in -2..2)
                evaluate(base.x+ix*step*.30,base.y+iy*step*.30,base.s*(1+iz*.012))?.let{refined+=it}
        val best=refined.maxByOrNull{it.score} ?: return null
        if(coarse.any{it.score>=best.score-.05 && hypot(it.x-best.x,it.y-best.y)>unit*.55})return null
        val points=cells.map{c->OverlayPoint((best.x+(c.col-c.row)*best.s).roundToInt(),
            (best.y+(c.col+c.row)*best.s*.5).roundToInt())}
        val field=VisibleWheatField(points,2,3,(best.s*2).roundToInt(),best.s.roundToInt(),cells)
        return field.takeIf(::valid)
    }
}
