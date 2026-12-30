package com.wutflow.app

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.roundToInt

/** Native seed-menu navigation, not a generic orange-button clicker. A pair of
 * opposed chevrons and a row of page rings with one filled dot are required. */
internal object SeedMenuPager {
    data class Page(val back:OverlayPoint,val page:Int,val area:ScanBox,val diameter:Int,val anchor:OverlayPoint?=null) {
        fun stable(other:Page)=page==other.page &&
            abs(diameter - other.diameter) <= maxOf(2, diameter / 10) &&
            abs(back.x-other.back.x)+abs(back.y-other.back.y)<=maxOf(5,diameter/8)
    }
    private fun white(c:Int)=(c shr 16 and 255)>218 && (c shr 8 and 255)>211 && (c and 255)>165
    private fun orange(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return r>220 && g in 115..214 && b<100 && r-g>40 && g-b>65
    }
    // Normalized double-chevron face, sampled above its coloured circular rim.
    // Both directions must independently pass and disagree with the other.
    private val leftPattern=listOf("00011000110000","00111001100001","00110011100000",
        "01110011100000","00110001100000","00011001110000")
    private val rightPattern=listOf("00011001110010","10001100110010","00001110011000",
        "00001110111000","00001100111000","00011001110000")
    private fun arrow(f:HarvestFrame,b:ScanBox,pattern:List<String>):Double {
        var best=0.0
        for(dy in listOf(-.06,0.0,.06))for(dx in listOf(-.04,0.0,.04)) {
            var hit=0;var positives=0;var yes=0;var no=0;var negatives=0
            for(j in pattern.indices)for(i in 1..12) {
                val x=(b.x+b.w*((i+.5)/14+dx)).roundToInt()
                val y=(b.y+b.w*(-.16+(j+1.5)/12*.98+dy)).roundToInt()
                if(x !in 0 until f.w || y !in 0 until f.h)continue
                val target=pattern[j][i]=='1';val actual=white(f.rgb[y*f.w+x])
                if(target){positives++;if(actual)yes++}else{negatives++;if(!actual)no++}
                if(target==actual)hit++
            }
            if(positives>0 && negatives>0 && yes.toDouble()/positives>=.69 && no.toDouble()/negatives>=.67)
                best=maxOf(best,hit.toDouble()/(positives+negatives))
        }
        return best
    }
    private data class Button(val box:ScanBox,val left:Boolean) {
        val cx get()=box.x+box.w/2
        val cy get()=box.y+(box.w*.30).roundToInt()
    }
    private data class Dot(val x:Int,val y:Int,val filled:Boolean,val score:Int)
    private fun buttons(f:HarvestFrame,p:OverlayPoint,tile:Int,mask:ScanBox?):List<Button> {
        // Menu buttons have native UI scale, not the camera's tile scale.
        // A zoomed-out field can have a small tile beside a full-size picker.
        val rx=maxOf(tile*8,(f.h*.70).roundToInt())
        val ry=maxOf(tile*4,(f.h*.39).roundToInt())
        val l=maxOf(0,p.x-rx);val r=minOf(f.w,p.x+rx)
        val t=maxOf(0,p.y-ry);val bottom=minOf(f.h,p.y+ry)
        val w=r-l;val h=bottom-t
        if(w<=0 || h<=0)return emptyList()
        val marks=BooleanArray(w*h)
        var count=0
        for (y in t until bottom) for (x in l until r) {
            if (orange(f.rgb[y*f.w+x])) {
                marks[(y-t)*w+x-l]=true
                count++
            }
        }
        // Each arrow needs at least 20 x 12 pixels with 27% orange.
        if (count < 2*65) return emptyList()
        val queue=IntArray(count);val out=mutableListOf<Button>()
        for(i in marks.indices){
            if(!marks[i])continue
            marks[i]=false;queue[0]=i;var head=0;var tail=1
            var x0=i%w;var x1=x0;var y0=i/w;var y1=y0
            while(head<tail){
                val j=queue[head++];val x=j%w;val y=j/w
                x0=minOf(x0,x);x1=maxOf(x1,x);y0=minOf(y0,y);y1=maxOf(y1,y)
                fun push(k:Int){if(marks[k]){marks[k]=false;queue[tail++]=k}}
                if(x>0)push(j-1);if(x<w-1)push(j+1);if(y>0)push(j-w);if(y<h-1)push(j+w)
            }
            val bw=x1-x0+1;val bh=y1-y0+1
            val minWidth=maxOf(20,minOf((tile*.46).roundToInt(),(f.h*.05).roundToInt()))
            val maxWidth=maxOf((tile*1.18).roundToInt(),(f.h*.13).roundToInt())
            if(bw !in minWidth..maxWidth ||
                bh.toDouble()/bw !in .60..1.15 || tail<bw*bh*.27)continue
            val b=ScanBox(l+x0,t+y0,bw,bh)
            val guarded=ScanBox(b.x-bw/5,b.y-bw/4,bw+bw*2/5,bh+bw/2)
            if(!guarded.fits(f.w,f.h) || mask?.overlaps(guarded)==true)continue
            val a=arrow(f,b,leftPattern);val z=arrow(f,b,rightPattern)
            if(maxOf(a,z)<.75 || abs(a-z)<.08)continue
            out+=Button(b,a>z)
        }
        return out
    }
    private fun dots(f:HarvestFrame,a:Button,b:Button,mask:ScanBox?):List<Dot> {
        val w=(a.box.w+b.box.w)/2;val cy=(a.cy+b.cy)/2
        val left=a.cx+(w*.70).roundToInt();val right=b.cx-(w*.70).roundToInt()
        if(right<=left)return emptyList()
        val region=ScanBox(left-w/4,cy-w/3,right-left+w/2,w*2/3)
        if(mask?.overlaps(region)==true || !region.fits(f.w,f.h))return emptyList()
        val raw=mutableListOf<Dot>()
        for(x in left..right) for(y in cy-maxOf(2,w/12)..cy+maxOf(2,w/12)) {
            var best=0
            for(scale in listOf(.18,.20,.22)){
                val radius=w*scale
                val count=(0 until 12).count { i ->
                    val px=(x+radius*cos(i*Math.PI/6)).roundToInt();val py=(y+radius*sin(i*Math.PI/6)).roundToInt()
                    white(f.rgb[py*f.w+px])
                }
                best=maxOf(best,count)
            }
            if(best<9)continue
            val d=maxOf(2,w/16)
            val inner=listOf(0 to 0,d to 0,-d to 0,0 to d,0 to -d).count{(dx,dy)->white(f.rgb[(y+dy)*f.w+x+dx])}
            if(inner in 2..3 || inner>=4 && best<10)continue
            raw+=Dot(x,y,inner>=4,best)
        }
        val result=mutableListOf<Dot>()
        for(d in raw.sortedWith(compareByDescending<Dot>{it.score}.thenBy{abs(it.y-cy)})) {
            if(result.none{abs(it.x-d.x)<w*.30})result+=d
        }
        val ordered=result.sortedBy{it.x}
        // A translucent ring can lose three pixels against a bright farm.
        // Allow a single weak hollow ring only within a complete regular row
        // with a strongly verified active dot and both opposed arrows.
        if(ordered.size !in 3..6 || ordered.count{it.filled}!=1 || ordered.count{it.score<10}>1 ||
            (ordered.first().x-a.cx).toDouble()/w !in .70..1.35 ||
            (b.cx-ordered.last().x).toDouble()/w !in .70..1.40 ||
            ordered.zipWithNext().any{(x,y)->(y.x-x.x).toDouble()/w !in .35.. .77 ||
                abs(y.y-x.y)>w*.13})return emptyList()
        return ordered
    }
    /** Caller must independently prove the exact highlighted soil diamond. */
    fun controls(f:HarvestFrame,p:OverlayPoint,tile:Int,mask:ScanBox?):Page? {
        val buttons=buttons(f,p,tile,mask)
        val valid=mutableListOf<Page>()
        for(a in buttons.filter{it.left})for(b in buttons.filterNot{it.left}){
            val w=(a.box.w+b.box.w)/2
            if(a.cx>=b.cx || abs(a.cy-b.cy)>w*.16 ||
                a.box.w.toDouble()/b.box.w !in .80..1.25 || (b.cx-a.cx).toDouble()/w !in 2.9..5.1)continue
            val dots=dots(f,a,b,mask)
            if(dots.isEmpty())continue
            // Use the visible active indicator, never assume a fixed coordinate.
            val page=dots.indexOfFirst{it.filled}+1
            val extent=maxOf(tile,w)
            val l=(minOf(a.box.x,p.x)-extent).coerceAtLeast(0)
            val r=(maxOf(b.box.right,p.x)+extent).coerceAtMost(f.w)
            val t=(minOf(a.box.y,p.y)-extent*5).coerceAtLeast(0)
            val bot=(maxOf(b.box.bottom,p.y)+extent).coerceAtMost(f.h)
            valid+=Page(OverlayPoint(a.cx,a.cy),page,ScanBox(l,t,r-l,bot-t),w)
        }
        return valid.singleOrNull()
    }
    /** Opposed arrows and a unique active dot veto camera gestures even
     * when compression split the selected outline. Never a seed/tap vote. */
    fun panelVisible(f: HarvestFrame): Boolean {
        if (f.w < 240 || f.h < 135) return false
        // The selected tile is unknown. Cover the same button sizes as
        // onBed, including the large native page controls on small displays.
        val extent = maxOf((f.w+15)/16, (f.h+4)/5)
        return controls(f, OverlayPoint(f.w/2,f.h/2), extent, null) != null
    }

    /** The picker may stay fixed while the game continues centering the
     * selected tile. Match against the last closed view, then require both
     * a highlighted tile on this frame and independent background texture. */
    fun reacquire(origin: WheatBedLock, f: HarvestFrame, selected: Int, mask: ScanBox?): Pair<VisibleWheatField,Page>? {
        val shift = ScreenCameraMotion.estimate(origin.frame,f,mask) ?: return null
        val field = origin.field.translated(shift.dx,shift.dy)
        if (!field.points.all { VisibleWheatVision.inside(f,it,field.tileW,field.tileH,mask) }) return null
        val page = onBed(f,field,selected,mask) ?: return null
        // The native fan can cover half the screen. Use the same distributed
        // raw texture test as post-action registration, with the fan excluded
        // only at the destination. The source is the original closed view.
        if (!ScreenCameraMotion.registeredOutsideRegions(origin.frame,f,listOfNotNull(mask),
                listOfNotNull(mask,page.area),shift,(field.tileW/12).coerceIn(2,8))) return null
        return field to page
    }

    /** Compressed native captures can reduce the white outline to neutral
     * grey pixels. Only after proving the real paired page controls, require
     * all four diamond edges, not a relaxed generic white-pixel detector. */
    internal fun compressedOutline(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int):Boolean {
        if(!VisibleWheatVision.inside(f,p,w+8,h+8,null))return false
        val radius=maxOf(2,h/10)
        return listOf(-1,1).all{sx->listOf(-1,1).all{sy->
            (1..7).count{i->
                val x=p.x+sx*i*w/16
                val y=p.y+sy*(8-i)*h/16
                (-radius..radius).any{dy->(-radius..radius).any{dx->
                    val c=f.rgb[(y+dy)*f.w+x+dx];val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
                    minOf(r,g,b)>=198 && maxOf(r,g,b)-minOf(r,g,b)<=38
                }}
            }>=5
        }}
    }
    fun onBed(f:HarvestFrame,field:VisibleWheatField,selected:Int,mask:ScanBox?):Page? {
        if(selected !in field.points.indices)return null
        val w=(field.tileW*1.08).roundToInt();val h=(field.tileH*1.12).roundToInt()
        fun outlined(p:OverlayPoint)=VisibleWheatVision.inside(f,p,w,h,mask) &&
            VisibleWheatVision.pickerSoil(f,p,field.tileW,field.tileH) &&
            PlantVision.selected(f,p,w,h)
        if(field.points.indices.any{it!=selected && outlined(field.points[it])})return null
        // Auto-recentering can finish with a few pixels of translation
        // between captures. Check only a tiny neighborhood of the locked cell.
        val target=field.points[selected]
        val offsets=listOf(0,-field.tileW/12,field.tileW/12)
        val ys=listOf(0,-field.tileH/5,field.tileH/5)
        val probes=offsets.flatMap{dx->ys.map{dy->OverlayPoint(target.x+dx,target.y+dy)}}
        val p=probes.firstOrNull(::outlined)
        if(p!=null)return controls(f,p,field.tileW,mask)?.copy(anchor=p)
        val page=controls(f,target,field.tileW,mask)?:return null
        // The native highlight can be narrower than the measured ground
        // diamond after zoom/recenter. Only with independently verified
        // opposed pager controls, test a small range of actual outline sizes.
        // Four visible edges and positive soil still have to agree; this
        // never infers a selection from the menu location alone.
        fun compressed(q:OverlayPoint)=VisibleWheatVision.inside(f,q,w+8,h+8,mask) &&
            VisibleWheatVision.pickerSoil(f,q,field.tileW,field.tileH) &&
            listOf(1.0,.90,1.10).any { scale ->
                compressedOutline(f,q,(w*scale).roundToInt(),(h*scale).roundToInt())
            }
        if(field.points.indices.any{it!=selected && compressed(field.points[it])})return null
        val widerX=listOf(0,-field.tileW/12,field.tileW/12,-field.tileW/6,field.tileW/6)
        val widerY=listOf(0,-field.tileH/5,field.tileH/5,-field.tileH/3,field.tileH/3)
        val q=widerX.flatMap{dx->widerY.map{dy->OverlayPoint(target.x+dx,target.y+dy)}}
            .firstOrNull(::compressed)?:return null
        return page.copy(anchor=q)
    }
}
