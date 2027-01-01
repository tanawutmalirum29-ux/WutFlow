package com.wutflow.app.pool

import kotlin.math.*

/** Share one mapping between the on-screen guide and the detector. The
 * detector may see the preceding overlay via a full display projection. */
internal object GuideInk {
    const val SELECTED=0xffffe32b.toInt()
    const val SELECTED_POCKET=0xff31ff68.toInt()
    const val PREDICTED=0xfffe20df.toInt()
    const val CUE=0xff13eeff.toInt()
    const val SECONDARY=0xffffb724.toInt()
    const val SURVEY=0xffe0a625.toInt()
    const val OBSERVED=0xff28ff54.toInt()
    const val GAP=0xffff8c31.toInt()
    // Distinct from the projection inks. Reserve green for the cue.
    // Solid and striped balls of the same hue get different shades.
    private val trailPalette=intArrayOf(OBSERVED,0xffffe256.toInt(),0xff443aff.toInt(),
        0xffff3755.toInt(),0xffad4cff.toInt(),0xffff8421.toInt(),0xff006d49.toInt(),
        0xff9c143e.toInt(),0xff192036.toInt(),0xfffff6ac.toInt(),0xff90dcff.toInt(),
        0xffff9eab.toInt(),0xffdeb1ff.toInt(),0xffffb96b.toInt(),0xff70ffcf.toInt(),0xffff56c6.toInt())
    fun trailColour(line:BallTrail)=if (line.cue) OBSERVED else trailPalette[1+(line.slot-1)%15]
    fun observed(ink:Int)=ink in trailPalette
    // Display only. Avoid pure white (game guide) and neon green (observations).
    private val palette=intArrayOf(CUE,0xffffdc35.toInt(),0xff3652ff.toInt(),0xffff3347.toInt(),
        0xffb258ff.toInt(),0xffff8225.toInt(),0xff008952.toInt(),0xff9c2944.toInt(),0xff181523.toInt())
    fun colour(number:Int?,fallback:Int):Int = when {
        number==null -> fallback
        number in 0..8 -> palette[number]
        number in 9..15 -> palette[number-8]
        else -> fallback
    }
    // v1.0.9 single-pass colours and opacity. Keep the detector's mask
    // on the same stroke widths as the live surface.
    const val OPACITY=.65f
    // Retain v1.0.10's two-layer rim on the same overlay. Only the
    // trajectory paint needs attenuation to reach 65% after composition.
    const val WINDOW_OPACITY=.76f
    const val OUTLINE_SCALE=1.8f
    const val FACE_CLEARANCE=1.55
    fun rimWidth(table:Bounds)=max(2.5,table.h*.009)
    fun outline(ink:Int)=when (ink) {
        palette[2],palette[7],palette[8] -> 0xff94efff.toInt()
        else -> 0xff03050b.toInt()
    }
    fun width(table:Bounds)=max(1.5,table.h*.006)
    fun strokeWidth(t:Bounds,ink:Int)=width(t)*when (ink) {
        SURVEY -> .48
        SELECTED,SELECTED_POCKET -> 1.5
        PREDICTED -> 1.0
        else -> .72
    }
    fun pixel(table:Bounds,p:V)=V(table.l+p.x*table.w/2,table.t+p.y*table.h)

    // A well sits behind the cushion. Keep the solver endpoint at the
    // mouth, and centre the larger highlight on the well itself.
    const val POCKET_RADIUS=.068
    const val PICK_RING=.086
    const val RIM_SWEEP=150.0
    fun rimStart(well:V):Double {
        // Point away from the cloth, diagonally for corners. Leave
        // clearance even for the rounded caps and their contrasting edge.
        val x=when { well.x<.5 -> -1.0; well.x>1.5 -> 1.0; else -> 0.0 }
        return V(x,if (well.y<.5) -1.0 else 1.0).degrees()-RIM_SWEEP/2
    }

    private fun well(line:BoardLine,pockets:List<V>):V? {
        val end=line.points.last()
        return line.pocket ?: pockets.singleOrNull { (it-end).length()<.14 }
    }

    fun lineColour(d:RouteDrawing,line:BoardLine):Int {
        if (line.cue) return CUE
        val fallback=if (line.index==d.board?.target) PREDICTED else SECONDARY
        return if (d.byBall) colour(d.numbers.getOrNull(line.index),fallback) else fallback
    }

    fun highlights(plan:BoardPlan?,pockets:List<V>,ink:(BoardLine)->Int):Map<V,List<Int>> {
        if (plan==null || plan.contactOnly || plan.lines.none { it.potted }) return emptyMap()
        // Split a shared pocket into stable colour arcs even if the next
        // detection changes ball order. Repeated colours need only one arc.
        val marks=linkedMapOf<V,MutableSet<Int>>()
        for (line in plan.lines) if (line.potted) {
            val center=well(line,pockets) ?: continue
            marks.getOrPut(center) { mutableSetOf() }.add(ink(line))
        }
        return marks.mapValues { it.value.sorted() }
    }

    fun bounds(d:RouteDrawing):Bounds {
        val t=d.table
        if (d.selected!=null || d.queuedDisks.isNotEmpty()) {
            val pad=ceil(t.h*.17).toInt()
            return Bounds(max(0,t.l-pad),max(0,t.t-pad),min(d.width,t.r+pad),min(d.height,t.b+pad))
        }
        val plan=d.board ?: return t
        if (plan.contactOnly || d.rolls.isNotEmpty()) return t
        val pad=t.h*POCKET_RADIUS+rimWidth(t)*OUTLINE_SCALE/2+1
        var area=t
        for (line in plan.lines) if (line.potted) {
            val p=pixel(t,well(line,d.pockets) ?: continue)
            area=Bounds(minOf(area.l,floor(p.x-pad).toInt()).coerceAtLeast(0),
                minOf(area.t,floor(p.y-pad).toInt()).coerceAtLeast(0),
                maxOf(area.r,ceil(p.x+pad).toInt()).coerceAtMost(d.width),
                maxOf(area.b,ceil(p.y+pad).toInt()).coerceAtMost(d.height))
        }
        return area
    }

    inline fun pocketArcs(d:RouteDrawing,draw:(V,V,Int)->Unit) {
        if (d.rolls.isNotEmpty()) return
        val marks=highlights(d.board,d.pockets) { lineColour(d,it) }
        val radius=POCKET_RADIUS*d.table.h
        for ((well,colours) in marks) {
            val center=pixel(d.table,well)
            val start=rimStart(well)
            val steps=30
            var a=center+V.direction(start)*radius
            for (i in 0 until steps) {
                val b=center+V.direction(start+RIM_SWEEP*(i+1)/steps)*radius
                draw(a,b,colours[i*colours.size/steps])
                a=b
            }
        }
    }

    inline fun segments(d:RouteDrawing,draw:(V,V,Int)->Unit) {
        lines(d,draw)
        pocketArcs(d,draw)
    }

    inline fun lines(d:RouteDrawing,draw:(V,V,Int)->Unit) {
        val t=d.table
        d.survey?.let { grid ->
            for(x in grid.columns.drop(1).dropLast(1))
                draw(pixel(t,V(x,0.0)),pixel(t,V(x,1.0)),SURVEY)
            for(y in grid.rows.drop(1).dropLast(1))
                draw(pixel(t,V(0.0,y)),pixel(t,V(2.0,y)),SURVEY)
            for(cell in grid.refined) {
                val col=cell[0]-'A';val row=cell[1]-'1'
                val l=grid.columns[col];val r=grid.columns[col+1]
                val a=grid.rows[row];val b=grid.rows[row+1]
                draw(pixel(t,V((l+r)/2,a)),pixel(t,V((l+r)/2,b)),SURVEY)
                draw(pixel(t,V(l,(a+b)/2)),pixel(t,V(r,(a+b)/2)),SURVEY)
            }
        }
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
                if (!overlap || line.path.size>2) polyline(line.path,t,color,draw)
                if (overlap) continue
                val end=pixel(t,line.path.last())
                val r=t.h*line.radius
                for(i in 1 until ring.size) draw(end+ring[i-1]*r,end+ring[i]*r,color)
            }
        } else if (plan==null) {
            // The game's white incoming line is already visible.
            if(d.guideCentre==null)polyline(d.aim,t,CUE,draw)
            if(d.route.points!=d.aim)polyline(d.route.points,t,if (d.byBall) colour(d.primaryNumber,PREDICTED) else PREDICTED,draw)
            polyline(d.cueTail,t,CUE,draw)
        } else for (line in plan.lines) {
            val color=lineColour(d,line)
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
            if (line.cue && ghost!=null && points.size>=2)
                cuePath(points,t,color,line.points.first(),ghost,draw)
            else polyline(points,t,color,draw)
            if (plan.contactOnly || line.potted) continue
            val end=pixel(t,line.points.last())
            val r=t.h*line.radius
            for (i in 1 until ring.size) draw(end+ring[i-1]*r,end+ring[i]*r,color)
        }
        // A small diamond marks a contact, distinct from a full-sized
        // destination circle or an outer pocket arc.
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
        for((a,b) in d.gaps)draw(pixel(t,a),pixel(t,b),GAP)
        if (d.byBall && d.trails.isNotEmpty()) {
            for (trail in d.trails) for (path in trail.pieces) polyline(path,t,trailColour(trail),draw)
        } else {
            polyline(d.measured,t,OBSERVED,draw)
            for (path in d.others) polyline(path,t,OBSERVED,draw)
        }
        for (disk in d.queuedDisks) {
            val center=pixel(t,disk.center)
            val radius=t.h*disk.radius*FACE_CLEARANCE+width(t)
            for(i in 1 until ring.size)draw(center+ring[i-1]*radius,center+ring[i]*radius,SELECTED)
        }
        d.selected?.let { disk ->
            val center=pixel(t,disk.center)
            val radius=t.h*disk.radius*FACE_CLEARANCE+width(t)
            // Two side arcs keep the game's contact ring and outgoing ray
            // visible. The screen painter and cleanup mask share these gaps.
            val axis=d.selectionAxis
            for (i in 1 until ring.size) {
                if (axis!=null && abs(((ring[i-1]+ring[i])*.5) dot axis)>.65) continue
                draw(center+ring[i-1]*radius,center+ring[i]*radius,SELECTED)
            }
        }
        d.selectedPocket?.let { well ->
            val center=pixel(t,well)
            val radius=t.h*PICK_RING
            for (i in 1 until ring.size) draw(center+ring[i-1]*radius,center+ring[i]*radius,SELECTED_POCKET)
        }
    }
    val ring=(0..20).map { V.direction(it*18.0) }
    // A square bank can run back over the same white shaft several times.
    // Clip only nearly coincident segments, keeping crossings and extensions
    // past either end of the game's guide. The mask uses the same segments.
    private inline fun cuePath(points:List<V>,t:Bounds,color:Int,cue:V,ghost:V,draw:(V,V,Int)->Unit) {
        val start=pixel(t,cue)
        val axis=pixel(t,ghost)-start
        val length=axis.length()
        val unit=axis.unit(length)
        val normal=unit.normal()
        val margin=width(t)*2
        polyline(points,t,color,{ a,b,ink ->
            val u=(a-start) dot unit
            val v=(b-start) dot unit
            if (abs((a-start) dot normal)>margin || abs((b-start) dot normal)>margin ||
                max(u,v)<=0 || min(u,v)>=length) draw(a,b,ink)
            else {
                val delta=b-a
                if (u<0 || u>length) draw(a,a+delta*((u.coerceIn(.0,length)-u)/(v-u)),ink)
                if (v<0 || v>length) draw(a+delta*((v.coerceIn(.0,length)-u)/(v-u)),b,ink)
            }
        })
    }

    inline fun polyline(points:List<V>,table:Bounds,color:Int,draw:(V,V,Int)->Unit) {
        for (i in 1 until points.size) {
            val a=pixel(table,points[i-1])
            val b=pixel(table,points[i])
            val axis=(b-a).unit()
            // Leave the ball and the game's short contact guide uncovered.
            val start=if (i==1 && !observed(color)) a+axis*min(table.h*.038,(b-a).length()*.5) else a
            draw(start,b,color)
        }
    }
}

/** Only repair a known stroke if BOTH neighbours have similar background
 * and its colour is consistent with alpha compositing the exact ink. Retain
 * sparse originals until MP4 capture. Never paint over a ball boundary. */
internal class GuideMask {
    private val indices=IntArray(49152)
    private val colors=IntArray(indices.size)
    private var size=0

    // A display projection can contain our translucent map. Inspect only
    // painted strips. Require flat neighbours AND the expected composite,
    // leaving moving disks, game ink and patterned areas alone.
    private fun cleanGrid(image:Pixels,grid:PoolFineGrid,retain:Boolean) {
        val t=grid.table
        val thickness=max(1,(t.h*.0016).roundToInt())+1
        val rgb=image.rgb
        for (s in grid.strips) {
            val vertical=s.h>s.w
            val across=if (vertical) 1 else image.w
            val along=if (vertical) image.w else 1
            val width=if (vertical) s.w else s.h
            val length=if (vertical) s.h else s.w
            val step=if (vertical) t.h.toDouble()/PoolFineGrid.ROWS else t.w.toDouble()/PoolFineGrid.COLUMNS
            val origin=if (vertical) s.t-t.t else s.l-t.l
            var first=s.t*image.w+s.l
            for (i in 0 until length) {
                // At an intersection both immediate neighbours are tinted.
                val at=origin+i+.5
                val crossed=abs(at-round(at/step)*step)<=thickness*.5+.5
                val anchor=if (crossed) first+along*(thickness+1) else first
                val left=rgb[anchor-across]
                val right=rgb[anchor+across*width]
                if (diff(left,right)<=30) {
                    val bg=(left and right)+(((left xor right) and 0xfefefe) ushr 1)
                    for (j in 0 until width) {
                        val k=first+j*across
                        val input=rgb[k]
                        if (!gridTint(input,bg)) continue
                        if (retain) {
                            if (size==indices.size) return
                            indices[size]=k
                            colors[size++]=input
                        }
                        rgb[k]=(bg and 0xffffff) or (input and -0x1000000)
                    }
                }
                first+=along
            }
        }
    }
    private fun gridTint(input:Int,bg:Int):Boolean {
        if (diff(input,bg)<20) return false
        for (shift in 0..16 step 8) {
            val base=bg shr shift and 255
            val expected=base+((PoolFineGrid.INK shr shift and 255)-base)*PoolFineGrid.OPACITY
            if (abs((input shr shift and 255)-expected)>7) return false
        }
        return true
    }
    fun clean(image:Pixels,previous:List<RouteDrawing>,retain:Boolean=true) {
        size=0
        var lastGrid:PoolFineGrid?=null
        for (d in previous) {
            val grid=d.fineGrid ?: continue
            if (d.width!=image.w || d.height!=image.h || grid==lastGrid) continue
            cleanGrid(image,grid,retain)
            lastGrid=grid
        }
        for (d in previous) {
            if (d.width!=image.w || d.height!=image.h) continue
            val t=d.table
            val area=GuideInk.bounds(d)
            fun stroke(a:V,b:V,color:Int,outlined:Boolean) {
                val core=(if (outlined) GuideInk.rimWidth(t) else GuideInk.strokeWidth(t,color))*.5
                val half=ceil(core*(if (outlined) GuideInk.OUTLINE_SCALE else 1f)+.5).toInt()
                val edge=GuideInk.outline(color)
                val delta=b-a
                val count=ceil(delta.length()).toInt()
                val v=delta.unit()
                val n=v.normal()
                val dx=(n.x*(half+2)).roundToInt()
                val dy=(n.y*(half+2)).roundToInt()
                val skip=dy*image.w+dx
                val middle=core*(1+GuideInk.OUTLINE_SCALE)/2
                val rim=(n.y*middle).roundToInt()*image.w+(n.x*middle).roundToInt()
                for (i in 0..count) {
                    val x=(a.x+v.x*i).roundToInt()
                    val y=(a.y+v.y*i).roundToInt()
                    if (x !in abs(dx) until image.w-abs(dx) || y !in abs(dy) until image.h-abs(dy)) continue
                    val pos=y*image.w+x
                    val left=image.rgb[pos-skip]
                    val right=image.rgb[pos+skip]
                    if (diff(left,right)>54) continue
                    val bg=((left and 0xfefefe) ushr 1)+((right and 0xfefefe) ushr 1)
                    // On blue felt a blue line alone can look like a small
                    // change in the cloth. Require the other layer as
                    // independent evidence before accepting low contrast.
                    val hasEdge=outlined && (blended(image.rgb[pos+rim],bg,edge) || blended(image.rgb[pos-rim],bg,edge))
                    val hasCore=outlined && blended(image.rgb[pos],bg,color)
                    for (j in -half..half) {
                        val u=x+(j*n.x).roundToInt()
                        val w=y+(j*n.y).roundToInt()
                        if (u !in area.l until area.r || w !in area.t until area.b) continue
                        if (u !in 0 until image.w || w !in 0 until image.h) continue
                        val k=w*image.w+u
                        val input=image.rgb[k]
                        val offset=abs(j)
                        if (offset<=core+1 && blended(input,bg,color,hasEdge) ||
                            outlined && offset>=core-1 && blended(input,bg,edge,hasCore) ||
                            (hasEdge || hasCore) && abs(offset-core)<=1 && seam(input,bg,color,edge)) {
                            // Match the window's cut-outs. A real highlight
                            // or rim inside one of them cannot be our ink.
                            if (d.disks.any { disk ->
                                val x0=u-t.l-disk.center.x*t.w*.5
                                val y0=w-t.t-disk.center.y*t.h
                                val r=disk.radius*t.h*GuideInk.FACE_CLEARANCE
                                x0*x0+y0*y0<=r*r
                            }) continue
                            if (retain) {
                                if (size==indices.size) return
                                indices[size]=k
                                colors[size++]=input
                            }
                            image.rgb[k]=bg or (input and -0x1000000)
                        }
                    }
                }
            }
            GuideInk.lines(d) { a,b,color -> stroke(a,b,color,false) }
            GuideInk.pocketArcs(d) { a,b,color -> stroke(a,b,color,true) }
        }
    }
    private fun diff(a:Int,b:Int)=abs((a and 255)-(b and 255))+
        abs((a shr 8 and 255)-(b shr 8 and 255))+abs((a shr 16 and 255)-(b shr 16 and 255))

    private fun blended(c:Int,bg:Int,ink:Int,confirmed:Boolean=false):Boolean {
        val change=diff(c,bg)
        val extent=diff(bg,ink)
        if (change<40 || change*5>extent*4 || extent<128 && !confirmed) return false
        for (shift in 0..16 step 8) {
            val base=bg shr shift and 255
            val delta=(c shr shift and 255)-base
            val guide=(ink shr shift and 255)-base
            if (abs(delta*extent-change*guide)>extent*16) return false
        }
        return true
    }
    // An anti-aliased inner edge mixes the two inks before Android
    // composites the window. Check the distance to that RGB segment.
    private fun seam(c:Int,bg:Int,ink:Int,edge:Int):Boolean {
        if (diff(c,bg)<40) return false
        var dot=0f
        var length2=0
        var distance2=0f
        for (shift in 0..16 step 8) {
            val base=bg shr shift and 255
            val border=edge shr shift and 255
            val axis=(ink shr shift and 255)-border
            val delta=(c shr shift and 255)-base-GuideInk.WINDOW_OPACITY*(border-base)
            dot+=axis*delta
            length2+=axis*axis
            distance2+=delta*delta
        }
        return dot>0 && dot<GuideInk.WINDOW_OPACITY*length2 && distance2-dot*dot/length2<=16*16
    }
    fun restore(image:Pixels) {
        while (size>0) { size--; image.rgb[indices[size]]=colors[size] }
    }
}
