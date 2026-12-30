package com.wutflow.app.pool

import kotlin.math.*

/** Share one mapping between the on-screen guide and the detector. The
 * detector may see the preceding overlay via a full display projection. */
internal object GuideInk {
    const val PREDICTED=0xfffe20df.toInt()
    const val CUE=0xff13eeff.toInt()
    const val SECONDARY=0xffffb724.toInt()
    const val OBSERVED=0xff28ff54.toInt()
    // Display only. Avoid pure white (game guide) and neon green (observations).
    private val palette=intArrayOf(CUE,0xffffdc35.toInt(),0xff3652ff.toInt(),0xffff3347.toInt(),
        0xffb258ff.toInt(),0xffff8225.toInt(),0xff008952.toInt(),0xff9c2944.toInt(),0xff181523.toInt())
    fun colour(number:Int?,fallback:Int):Int = when {
        number==null -> fallback
        number in 0..8 -> palette[number]
        number in 9..15 -> palette[number-8]
        else -> fallback
    }
    fun width(table:Bounds)=max(1.5,table.h*.006)
    fun pixel(table:Bounds,p:V)=V(table.l+p.x*table.w/2,table.t+p.y*table.h)

    inline fun segments(d:RouteDrawing,draw:(V,V,Int)->Unit) {
        val t=d.table
        val plan=d.board
        if (d.rolls.isNotEmpty()) {
            // A live measured continuation supersedes the earlier aim model.
            // Always render it as a provisional route, not an observed trail.
            for (line in d.rolls) {
                val number=if (line.ball==0) 0 else line.tint ?: line.ball
                val color=if(d.byBall) colour(number,PREDICTED) else if(line.ball==0) CUE else PREDICTED
                // A stop ring touching the tracked disk corrupts its next
                // outline in full-display captures. Keep the prediction in
                // the report even when its final few pixels are hidden.
                val overlap=(line.path.last()-line.path.first()).length()<=2*line.radius+width(t)/t.h
                if (!overlap || line.path.size>2) polyline(line.path,t,color,draw,d.byBall && number in 9..15)
                if (overlap) continue
                val end=pixel(t,line.path.last())
                val r=t.h*line.radius
                for(i in 1 until ring.size) draw(end+ring[i-1]*r,end+ring[i]*r,color)
            }
        } else if (plan==null) {
            // The game's white incoming line is already visible.
            if(d.guideCentre==null)polyline(d.aim,t,CUE,draw)
            if(d.route.points!=d.aim)polyline(d.route.points,t,if (d.byBall) colour(d.primaryNumber,PREDICTED) else PREDICTED,draw,
                d.byBall && d.primaryNumber!=null && d.primaryNumber in 9..15)
            polyline(d.cueTail,t,CUE,draw)
        } else for (line in plan.lines) {
            val number=if (d.byBall) d.numbers.getOrNull(line.index) else null
            val fallback=if (line.index==plan.target) PREDICTED else SECONDARY
            val color=if (line.cue) CUE else colour(number,fallback)
            val ghost=d.guideCentre
            val points=if(line.cue && ghost!=null) {
                val nearest=line.points.indices.minByOrNull{(line.points[it]-ghost).length()}
                if(nearest!=null && (line.points[nearest]-ghost).length()<=line.radius*.9)
                    line.points.drop(nearest)
                else if((line.points.last()-line.points.first()).length()<(ghost-line.points.first()).length()
                    && line.points.size>=2 && ((line.points.last()-line.points.first()).unit() dot (ghost-line.points.first()).unit())>.98)
                    emptyList() // endpoint marker still shows a short stop
                else line.points
            } else line.points
            polyline(points,t,color,draw,number!=null && number in 9..15)
            val end=pixel(t,line.points.last())
            val r=t.h*line.radius
            if (plan.contactOnly) continue
            if (line.potted) {
                // Mark the measured well rather than stopping the cross
                // a ball radius inside the rail. Keep trace positions intact.
                val at=line.points.last()
                val well=d.pockets.singleOrNull { (it-at).length()<.14 }?.let { pixel(t,it) } ?: end
                if (well!=end) draw(end,well,color)
                val diagonal=V(r*.65,r*.65)
                draw(well-diagonal,well+diagonal,color)
                draw(well-diagonal.normal(),well+diagonal.normal(),color)
            } else {
                for (i in 1 until ring.size) draw(end+ring[i-1]*r,end+ring[i]*r,color)
            }
        }
        // A small diamond marks a contact, distinct from a full-sized
        // destination circle or the cross marking a pocket.
        if (plan!=null && d.rolls.isEmpty()) for (event in plan.contacts) {
            val p=pixel(t,event.surface)
            val r=max(2.5,t.h*.01)
            val dx=V(r,0.0)
            val dy=V(0.0,r)
            draw(p-dy,p+dx,SECONDARY)
            draw(p+dx,p+dy,SECONDARY)
            draw(p+dy,p-dx,SECONDARY)
            draw(p-dx,p-dy,SECONDARY)
        }
        polyline(d.measured,t,OBSERVED,draw)
        for (path in d.others) polyline(path,t,OBSERVED,draw)
    }
    val ring=(0..20).map { V.direction(it*18.0) }
    inline fun polyline(points:List<V>,table:Bounds,color:Int,draw:(V,V,Int)->Unit,striped:Boolean=false) {
        for (i in 1 until points.size) {
            val a=pixel(table,points[i-1])
            val b=pixel(table,points[i])
            val axis=(b-a).unit()
            // Leave the ball and the game's short contact guide uncovered.
            val start=if (i==1 && color!=OBSERVED) a+axis*min(table.h*.038,(b-a).length()*.5) else a
            if (!striped) draw(start,b,color) else {
                // The mask and both displays must see the same gaps.
                val length=(b-start).length()
                val unit=width(table)
                var offset=0.0
                while (offset<length) {
                    draw(start+axis*offset,start+axis*min(length,offset+4*unit),color)
                    offset+=6*unit
                }
            }
        }
    }
}

/** Only repair a known stroke if BOTH neighbours have similar background
 * and its colour is consistent with alpha compositing the exact ink. Retain
 * sparse originals until MP4 capture. Never paint over a ball boundary. */
internal class GuideMask {
    private val indices=IntArray(16384)
    private val colors=IntArray(indices.size)
    private var size=0

    fun clean(image:Pixels,previous:List<RouteDrawing>) {
        size=0
        for (d in previous) {
            if (d.width!=image.w || d.height!=image.h) continue
            val half=ceil(GuideInk.width(d.table)*.5+1.0).toInt()
            GuideInk.segments(d) { a,b,color ->
                val delta=b-a
                val count=ceil(delta.length()).toInt()
                val v=delta.unit()
                val n=v.normal()
                val dx=(n.x*(half+2)).roundToInt()
                val dy=(n.y*(half+2)).roundToInt()
                val skip=dy*image.w+dx
                for (i in 0..count) {
                    val x=(a.x+v.x*i).roundToInt()
                    val y=(a.y+v.y*i).roundToInt()
                    if (x !in abs(dx) until image.w-abs(dx) || y !in abs(dy) until image.h-abs(dy)) continue
                    val pos=y*image.w+x
                    val left=image.rgb[pos-skip]
                    val right=image.rgb[pos+skip]
                    if (diff(left,right)>54) continue
                    val bg=((left and 0xfefefe) ushr 1)+((right and 0xfefefe) ushr 1)
                    for (j in -half..half) {
                        val u=x+(j*n.x).roundToInt()
                        val w=y+(j*n.y).roundToInt()
                        if (u !in 0 until image.w || w !in 0 until image.h) continue
                        val k=w*image.w+u
                        val input=image.rgb[k]
                        if (size<indices.size && blended(input,bg,color)) {
                            indices[size]=k
                            colors[size++]=input
                            image.rgb[k]=bg or (input and -0x1000000)
                        }
                    }
                }
            }
        }
    }
    private fun diff(a:Int,b:Int)=abs((a and 255)-(b and 255))+
        abs((a shr 8 and 255)-(b shr 8 and 255))+abs((a shr 16 and 255)-(b shr 16 and 255))

    private fun blended(c:Int,bg:Int,ink:Int):Boolean {
        val change=diff(c,bg)
        val extent=diff(bg,ink)
        if (change<40 || change*5>extent*4 || extent<128) return false
        for (shift in 0..16 step 8) {
            val base=bg shr shift and 255
            val delta=(c shr shift and 255)-base
            val guide=(ink shr shift and 255)-base
            if (abs(delta*extent-change*guide)>extent*16) return false
        }
        return true
    }
    fun restore(image:Pixels) {
        while (size>0) { size--; image.rgb[indices[size]]=colors[size] }
    }
}
