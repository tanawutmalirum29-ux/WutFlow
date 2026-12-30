package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Camera navigation only. Never choose a crop/tool or a point from the map alone. */
internal object CameraPanSafety {
    /** Conservative exclusion rectangles around every known physical object,
     * including unrecognized/partially visible crop beds and tall canopies. */
    fun mappedObstacles(template:FarmLayoutTemplate,fit:LayoutFit?,f:HarvestFrame):List<ScanBox> {
        if(fit==null || !fit.stable || fit.anchors<2 || fit.residual>.20)return emptyList()
        return template.points.mapNotNull{p->
            val cx=fit.x(p);val cy=fit.y(p)
            val pad=fit.scale*(if(p.field).19 else .09)
            val l=(cx-p.w*fit.scale/2-pad).roundToInt().coerceIn(0,f.w)
            val r=(cx+p.w*fit.scale/2+pad).roundToInt().coerceIn(0,f.w)
            val t=(cy-p.h*fit.scale/2-pad-(if(p.field)fit.scale*.18 else 0.0)).roundToInt().coerceIn(0,f.h)
            val b=(cy+p.h*fit.scale/2+pad).roundToInt().coerceIn(0,f.h)
            if(r>l && b>t)ScanBox(l,t,r-l,b-t) else null
        }
    }
    private fun white(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return r>225 && g>218 && b>187 || minOf(r,g,b)>=198 && maxOf(r,g,b)-minOf(r,g,b)<=38
    }
    /** The white outline can consist of two disconnected halves, and the picker
     * may obscure enough of the bed that no complete 12-cell footprint exists.
     * Require actual outline, soil (with cloud-tolerant shoulders) and verified
     * wheat picker icon; a white decoration or isolated seed icon is not enough. */
    fun picker(f:HarvestFrame,mask:ScanBox?):ScanBox? {
        if(f.w<240 || f.h<135)return null
        val w=f.w;val h=f.h
        val marks = BooleanArray(w*h)
        var count = 0
        for (y in h/9..h*8/9) for (x in w/10..w*9/10) {
            val i = y*w+x
            if (!white(f.rgb[i]) || mask != null && x in mask.x until mask.right && y in mask.y until mask.bottom) continue
            marks[i] = true
            count++
        }
        // Each marked pixel is enqueued at most once. Most farm frames contain
        // only a few white pixels, even at the largest capture size.
        if (count == 0) return null
        val queue=IntArray(count);val pieces=ArrayList<ScanBox>()
        for(i in marks.indices){
            if(!marks[i])continue
            marks[i]=false;queue[0]=i;var head=0;var tail=1
            var l=i%w;var r=l;var t=i/w;var b=t
            while(head<tail){
                val j=queue[head++];val x=j%w;val y=j/w
                l=minOf(l,x);r=maxOf(r,x);t=minOf(t,y);b=maxOf(b,y)
                for(dy in -1..1)for(dx in -1..1){
                    val xx=x+dx;val yy=y+dy
                    if(xx !in 0 until w || yy !in 0 until h)continue
                    val k=yy*w+xx
                    if(marks[k]){marks[k]=false;queue[tail++]=k}
                }
            }
            val bw=r-l+1;val bh=b-t+1
            if(tail>=maxOf(8,bw/2) && bw in maxOf(20,f.h/32)..f.h/3 && bh in 8..f.h/5)
                pieces+=ScanBox(l,t,bw,bh)
        }
        val candidates=ArrayList<ScanBox>(pieces)
        for(i in pieces.indices)for(j in i+1 until pieces.size){
            val a=pieces[i];val b=pieces[j]
            val overlap=minOf(a.right,b.right)-maxOf(a.x,b.x)
            if(overlap<minOf(a.w,b.w)*.55 || maxOf(a.y,b.y)-minOf(a.bottom,b.bottom)>f.h*.018)continue
            val l=minOf(a.x,b.x);val t=minOf(a.y,b.y);val r=maxOf(a.right,b.right);val bot=maxOf(a.bottom,b.bottom)
            candidates+=ScanBox(l,t,r-l,bot-t)
        }
        for(b in candidates){
            if(b.w.toDouble()/b.h !in 1.50..2.45 || b.h !in maxOf(12,f.h/45)..f.h/6)continue
            val p=OverlayPoint(b.x+b.w/2,b.y+b.h/2)
            if(!VisibleWheatVision.inside(f,p,b.w,b.h,mask))continue
            if(!VisibleWheatVision.pickerSoil(f,p,b.w,b.h))continue
            if(!PlantVision.selected(f,p,b.w,b.h)){
                if(SeedMenuPager.compressedOutline(f,p,b.w,b.h))
                    SeedMenuPager.controls(f,p,b.w,mask)?.let{return it.area}
                continue
            }
            // Pages after the first have no wheat icon. An independently
            // verified highlighted tile plus the real page controls still
            // means camera gestures would be consumed by the seed menu.
            val seed=PlantVision.verifiedWheatSeed(f,p)
            if(seed==null) {
                SeedMenuPager.controls(f,p,b.w,mask)?.let{return it.area}
                continue
            }
            // The picker fans away from the selected tile; cover its full
            // control area and the field itself, not just a single icon.
            val l=(minOf(seed.x,p.x)-f.w*.31).roundToInt().coerceAtLeast(0)
            val r=(maxOf(seed.x,p.x)+f.w*.16).roundToInt().coerceAtMost(f.w)
            val t=(minOf(seed.y,p.y)-f.h*.31).roundToInt().coerceAtLeast(0)
            val bot=(p.y+f.h*.20).roundToInt().coerceAtMost(f.h)
            return ScanBox(l,t,r-l,bot-t)
        }
        return null
    }

    /** Ground start must be a contiguous green lawn, not one green pixel.
     * Exclude known objects, projected beds, toolbar, and the failed start. */
    fun grass(f:HarvestFrame,mask:ScanBox?,obstacles:List<ScanBox>,px:Int,py:Int):Boolean {
        val radius=maxOf(5,f.h/36)
        val box=ScanBox(px-radius,py-radius,2*radius+1,2*radius+1)
        if(mask?.overlaps(box)==true || obstacles.any{it.overlaps(box)})return false
        var n=0;var green=0
        for(y in py-radius..py+radius step 2)for(x in px-radius..px+radius step 2){
            if(x !in 0 until f.w || y !in 0 until f.h)return false
            val c=f.rgb[y*f.w+x];val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
            n++;if(g>=r+25 && g>=b+25 && g in 95..225)green++
        }
        return green*100>=n*92
    }
    /** A long camera drag is not a tap. Prefer grass, but ordinary visible
     * dirt/roads and positively recognized farm objects are also valid origins.
     * A map prediction on its own never authorizes this fallback. */
    fun ordinaryGround(f:HarvestFrame,px:Int,py:Int):Boolean {
        val radius=maxOf(5,f.h/36)
        var n=0;var earth=0;var minLight=765;var maxLight=0
        for(y in py-radius..py+radius step 2)for(x in px-radius..px+radius step 2){
            if(x !in 0 until f.w || y !in 0 until f.h)return false
            val c=f.rgb[y*f.w+x];val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
            n++
            if(r in 90..245 && g in 55..225 && r>=g && g>=b && r-b>=12){
                earth++
                minLight=minOf(minLight,r+g+b);maxLight=maxOf(maxLight,r+g+b)
            }
        }
        // A flat brown overlay is not evidence of a real road.
        return earth*100>=n*85 && maxLight-minLight>=15
    }
    /** Optional preference only, not an exclusion from the map. A camera
     * pinch should start away from a known selectable crop when feasible. */
    fun cropContact(f:HarvestFrame,p:OverlayPoint):Boolean {
        val w=maxOf(24,f.h/10)
        return PlantingVision.foliage(f,p,w,w/2)
    }
    fun cropAreas(matches:List<ScanMatch>,beds:List<WheatObservation> = emptyList()):List<ScanBox> =
        (matches.filter{it.label.category=="crop" && it.label.kind!=Place.MENU &&
            it.box.hint!=ScanHint.PRODUCT}.map{it.box}+
            beds.filter{b->b.tiles.any{it!=WheatTile.EMPTY && it!=WheatTile.UNKNOWN}}.map{it.box}).distinct()
    fun interactive(matches:List<ScanMatch>):List<ScanBox> = matches.filter{m->
        m.label.kind==Place.MENU || m.box.hint==ScanHint.PRODUCT ||
            m.label.category in setOf("product","menu","tool","seed","ui")
    }.map{it.box}
    fun worldObjects(matches:List<ScanMatch>):List<ScanBox> = matches.filter{m->
        m.score>=.85 && m.box.hint!=ScanHint.LAYOUT && m.box.hint!=ScanHint.PRODUCT &&
            m.label.kind!=Place.MENU &&
            m.label.category in setOf("crop","machine","building","animal","landmark","object")
    }.map{it.box}
    fun sceneStart(f:HarvestFrame,world:List<ScanBox>,px:Int,py:Int):Boolean =
        ordinaryGround(f,px,py) || world.any{
            val pad=maxOf(2,f.h/100)
            px in (it.x+pad)..(it.right-pad) && py in (it.y+pad)..(it.bottom-pad)
        }
    fun cameraPoints(f:HarvestFrame):Sequence<OverlayPoint> {
        val r=maxOf(5,f.h/45)
        val xs=((f.w*.16).roundToInt()..(f.w*.84).roundToInt() step r).sortedBy{abs(it-f.w/2)}
        val ys=((f.h*.20).roundToInt()..(f.h*.78).roundToInt() step r).sortedBy{abs(it-f.h/2)}
        return sequence{for(y in ys)for(x in xs)yield(OverlayPoint(x,y))}
    }
    fun dismissPoint(f:HarvestFrame,mask:ScanBox?,obstacles:List<ScanBox>,menu:ScanBox):OverlayPoint? =
        cameraPoints(f).firstOrNull{grass(f,mask,obstacles+menu,it.x,it.y)}
    fun failedStart(f:HarvestFrame,p:OverlayPoint):ScanBox {
        val r=(f.h*.09).roundToInt()
        return ScanBox(p.x-r,p.y-r,2*r+1,2*r+1)
    }
}
