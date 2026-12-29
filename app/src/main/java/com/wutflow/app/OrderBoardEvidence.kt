package com.wutflow.app

import kotlin.math.roundToInt

/** The fixed yellow-framed order board is independent of the moving truck.
 * A context-aware embedding may recognize the board and parked truck together,
 * but only the board's own frame and paper/wood panel can locate an overlay. */
internal object OrderBoardEvidence {
    const val ID = "building.board"
    private data class Component(val x:Int,val y:Int,val w:Int,val h:Int,val n:Int)
    private fun gold(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return r>=205 && g in 120..208 && b<=85 && r-g>=38 && g-b>=75
    }
    private fun paper(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return r>=178 && g>=170 && b>=137 && r-g in -10..48 && g-b<=65
    }
    private fun wood(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return r>=130 && g>=75 && b>=40 && r-g in 10..85 && g-b in 8..75
    }
    private fun components(pixels:IntArray,w:Int,h:Int):List<Component> {
        val mask=BooleanArray(w*h){gold(pixels[it])}
        val queue=IntArray(mask.size);val out=mutableListOf<Component>()
        for(i in mask.indices) {
            if(!mask[i])continue
            mask[i]=false;queue[0]=i
            var head=0;var tail=1;var l=i%w;var r=l;var t=i/w;var b=t
            while(head<tail) {
                val p=queue[head++];val x=p%w;val y=p/w
                l=minOf(l,x);r=maxOf(r,x);t=minOf(t,y);b=maxOf(b,y)
                for(yy in maxOf(0,y-1)..minOf(h-1,y+1))for(xx in maxOf(0,x-1)..minOf(w-1,x+1)) {
                    val q=yy*w+xx
                    if(mask[q]){mask[q]=false;queue[tail++]=q}
                }
            }
            if(tail>=24)out+=Component(l,t,r-l+1,b-t+1,tail)
        }
        return out
    }
    /** Test only the supplied localized crop. A board+truck rectangle is too
     * large for the yellow frame, and a truck-only rectangle has no such frame. */
    fun visible(f:HarvestFrame,box:ScanBox):Boolean {
        if(!box.fits(f.w,f.h) || box.w.toDouble()/box.h !in .54..1.16)return false
        val side=72
        val pixels=IntArray(side*side){ i ->
            val x=box.x+(2*(i%side)+1)*box.w/(2*side)
            val y=box.y+(2*(i/side)+1)*box.h/(2*side)
            f.rgb[y*f.w+x]
        }
        return components(pixels,side,side).any{c->
            if(c.w<side*.72 || c.h<side*.67 || c.n.toDouble()/(c.w*c.h) !in .068.. .32)return@any false
            var papers=0;var woods=0
            for(y in c.y until c.y+c.h)for(x in c.x until c.x+c.w) {
                val p=pixels[y*side+x];if(paper(p))papers++;if(wood(p))woods++
            }
            val n=c.w*c.h
            // The paper population may change as orders are submitted.
            // An empty tan board is accepted only by the image model afterwards.
            woods>=n*.18 && (papers>=n*.035 || woods>=n*.38)
        }
    }
    /** A bounded crop localizer for the current view, never tracking the truck. */
    fun proposals(f:HarvestFrame):List<ScanBox> {
        if(f.w<240 || f.h<135 || f.w.toDouble()/f.h !in 1.4..2.4)return emptyList()
        val w=640;val h=360
        val pixels=IntArray(w*h) { i -> f.rgb[((2*(i/w)+1)*f.h/(2*h))*f.w+(2*(i%w)+1)*f.w/(2*w)] }
        val out=mutableListOf<ScanBox>()
        for(c in components(pixels,w,h).sortedByDescending{it.n}) {
            if(c.w !in 24..190 || c.h !in 22..190 || c.w.toDouble()/c.h !in .58..1.25 ||
                c.n.toDouble()/(c.w*c.h) !in .068.. .32)continue
            for(pad in listOf(1.0,1.07)) {
                val l=((c.x-.045*c.w*pad)*f.w/w).roundToInt().coerceAtLeast(0)
                val t=((c.y-.09*c.h*pad)*f.h/h).roundToInt().coerceAtLeast(0)
                val bw=(c.w*1.15*pad*f.w/w).roundToInt()
                val bh=(maxOf(c.h*1.30,c.w*1.47)*pad*f.h/h).roundToInt()
                val box=ScanBox(l,t,minOf(f.w-l,bw),minOf(f.h-t,bh),ScanHint.BOARD,ID)
                if(visible(f,box) && out.none{it.sameObject(box)})out+=box
            }
            if(out.size>=8)break
        }
        return out
    }
}
