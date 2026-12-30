package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** 9×9 appearance fingerprint sampled from the native-size, user-confirmed wheat ear.
 * The count badge and arrow remain separate geometric checks; no saved screenshots or account
 * information are packaged. Gold kernels and their highlights are deliberately distinguished. */
internal object WheatSeedFingerprint {
    private const val WHEAT="002002110000111110002111211002111111021111112021121111111111111012112112000121122"
    internal fun score(f:HarvestFrame,x:Int,y:Int,u:Int):Double {
        var union=0;var intersection=0;var brightUnion=0;var brightIntersection=0;var i=0
        for(b in -4..4)for(a in -4..4){
            val px=x+a*u/4;val py=y+b*u/4
            if(px !in 0 until f.w || py !in 0 until f.h)return 0.0
            val c=f.rgb[py*f.w+px];val r=c shr 16 and 255;val g=c shr 8 and 255;val blue=c and 255
            val v=if(r>=238 && g>=205 && blue>=90 && r-blue>=59)2
                else if(r>=180 && g>=142 && g-blue>=65 && r>=g-10)1 else 0
            val t=WHEAT[i++]-'0'
            if(v>0 || t>0)union++
            if(v>0 && t>0)intersection++
            if(v==2 || t==2)brightUnion++
            if(v==2 && t==2)brightIntersection++
        }
        return .8*intersection/maxOf(1,union)+.2*brightIntersection/maxOf(1,brightUnion)
    }
    fun matches(f:HarvestFrame,x:Int,y:Int,u:Int)=score(f,x,y,u)>=.72
}

/** Grid coordinates describe physical adjacent cells; a missing coordinate is
 * grass, not a tile. The known small numbered plot is a measured 4-cell L or T, not a 4x3
 * rectangle masquerading at a different zoom. */
internal data class WheatCell(val row:Int,val col:Int)
internal enum class WheatFieldShape(val tileCount:Int) {
    RECTANGLE(12), L4(4), T4(4);
    companion object {
        val lCells=listOf(WheatCell(0,0),WheatCell(0,1),WheatCell(1,0),WheatCell(2,0))
        val tCells=listOf(WheatCell(0,0),WheatCell(1,0),WheatCell(1,1),WheatCell(2,0))
        private fun rotations(source:List<WheatCell>):List<List<WheatCell>> {
            var current=source
            return List(4) {
                val r=current.minOf{it.row};val c=current.minOf{it.col}
                val normalized=current.map{WheatCell(it.row-r,it.col-c)}.sortedWith(compareBy({it.row},{it.col}))
                current=current.map{WheatCell(it.col,-it.row)}
                normalized
            }.distinct()
        }
        val lOrientations=rotations(lCells)
        val tOrientations=rotations(tCells)
        fun of(cells:List<WheatCell>)=when(cells){
            in lOrientations -> L4
            in tOrientations -> T4
            else -> RECTANGLE
        }
        fun rectangle(columns:Int,rows:Int)=List(columns*rows){WheatCell(it/columns,it%columns)}
    }
}
internal data class VisibleWheatField(val points:List<OverlayPoint>,val columns:Int,val rows:Int,val tileW:Int,val tileH:Int,
                                     val cells:List<WheatCell> = WheatFieldShape.rectangle(columns,rows)) {
    init {
        require(tileW>0 && tileH>0 && points.size==cells.size && points.distinct().size==points.size)
        require((columns*rows==12 && columns in 3..4 && rows in 3..4 &&
            cells==WheatFieldShape.rectangle(columns,rows)) ||
            (columns in 2..3 && rows in 2..3 && columns*rows==6 &&
                cells.size==4 && WheatFieldShape.of(cells)!=WheatFieldShape.RECTANGLE &&
                columns==cells.maxOf{it.col}+1 && rows==cells.maxOf{it.row}+1))
    }
    val shape get()=WheatFieldShape.of(cells)
    val tileCount get()=cells.size
    fun sameFootprint(other:VisibleWheatField)=columns==other.columns && rows==other.rows && cells==other.cells
    fun bounds():ScanBox {
        val left=points.minOf{it.x};val top=points.minOf{it.y}
        return ScanBox(left-tileW/2,top-tileH/2,points.maxOf{it.x}-left+tileW,
            points.maxOf{it.y}-top+tileH,ScanHint.FIELD)
    }
    fun translated(dx:Int,dy:Int)=copy(points=points.map{OverlayPoint(it.x+dx,it.y+dy)})
    fun stable(other:VisibleWheatField)=sameFootprint(other) &&
        abs(tileW-other.tileW)<=maxOf(3,tileW/20) && abs(tileH-other.tileH)<=maxOf(2,tileH/20) &&
        points.zip(other.points).all{(a,b)->abs(a.x-b.x)+abs(a.y-b.y)<=maxOf(5,tileW/15)}
    /** A complete one-pass path over physically present, orthogonally adjacent
     * cells only. There is no segment through a missing cell in the L. */
    /** Partial sowing may start at an interior L cell. Retrace only real
     * adjacent cells; never cross the grass gap. */
    fun sowRoute(selected:Int):List<OverlayPoint> {
        val direct=route(selected)
        if(direct.isNotEmpty() || selected !in points.indices)return direct
        val visited=mutableSetOf<Int>()
        val path=mutableListOf<Int>()
        fun walk(i:Int){
            visited+=i;path+=i
            for(n in cells.indices.filter{it !in visited && abs(cells[it].row-cells[i].row)+
                abs(cells[it].col-cells[i].col)==1}){
                if(n in visited)continue
                walk(n)
                if(visited.size<tileCount)path+=i
            }
        }
        walk(selected)
        return path.takeIf{visited.size==tileCount}?.map{points[it]}.orEmpty()
    }
    // A verified T has three leaves and cannot have a one-pass Hamilton path.
    // Revisit the central tile only, under the same held-down tool gesture.
    fun harvestRoute(selected:Int)=if(shape==WheatFieldShape.T4)sowRoute(selected) else route(selected)

    fun route(selected:Int):List<OverlayPoint> {
        if(selected !in points.indices)return emptyList()
        val path=ArrayList<Int>(tileCount);val used=BooleanArray(tileCount)
        fun neighbors(i:Int):List<Int> {
            val c=cells[i]
            return listOf(WheatCell(c.row,c.col-1),WheatCell(c.row,c.col+1),
                WheatCell(c.row-1,c.col),WheatCell(c.row+1,c.col))
                .map{cells.indexOf(it)}.filter{it>=0}
        }
        fun visit(i:Int):Boolean {
            used[i]=true;path+=i
            if(path.size==tileCount)return true
            for(n in neighbors(i).filterNot{used[it]}.sortedBy{n->neighbors(n).count{!used[it]}})if(visit(n))return true
            path.removeAt(path.lastIndex);used[i]=false;return false
        }
        return if(visit(selected))path.map{points[it]} else emptyList()
    }
}
internal data class WheatSelection(val field:VisibleWheatField,val selected:Int,val seed:OverlayPoint)
internal data class VisibleWheatReading(val fieldCount:Int,val selectedCount:Int,val selection:WheatSelection?)

/** A field's visual footprint is a 4×3 (or rotated 3×4) isometric rectangle. Infer its
 * real corners from one contiguous ridged-soil component, not from a saved screen coordinate.
 * Only an entirely visible field with every tile positively empty is eligible. */
internal data class WheatColorComponent(val points:List<OverlayPoint>,val step:Int)
internal object VisibleWheatVision {
    internal fun earth(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return r in 97..237 && g in 33..144 && r-g in 42..142 && g-b in 14..91
    }
    private fun blocked(p:OverlayPoint,m:ScanBox?)=m!=null && p.x in m.x..m.right && p.y in m.y..m.bottom
    fun interface PixelTest { fun accepts(rgb: Int): Boolean }
    fun components(f:HarvestFrame,mask:ScanBox?,dense:Boolean=false,density:Int=18,predicate:PixelTest):List<WheatColorComponent> {
        if(f.w<=f.h || f.w<320 || f.h<180)return emptyList()
        val step=maxOf(2,(f.h/192.0).roundToInt());val gw=(f.w+step-1)/step;val gh=(f.h+step-1)/step
        val x0=(gw*.08).roundToInt();val x1=(gw*.92).roundToInt();val y0=(gh*.09).roundToInt();val y1=(gh*.90).roundToInt()
        val raw=BooleanArray(gw*gh)
        // Keep the hot loop on primitive integers. A survey runs several
        // passes and only needs point objects for accepted components.
        for (y in y0 until y1) {
            val py = y * step
            val maskedRow = mask != null && py in mask.y..mask.bottom
            for (x in x0 until x1) {
                val px = x * step
                if (maskedRow && px in mask.x..mask.right) continue
                raw[y*gw+x] = predicate.accepts(f.rgb[py*f.w+px])
            }
        }
        val input=if(dense){
            val d=BooleanArray(raw.size)
            for(y in maxOf(2,y0) until minOf(gh-2,y1))for(x in maxOf(2,x0) until minOf(gw-2,x1)){
                var n=0;for(dy in -2..2)for(dx in -2..2)if(raw[(y+dy)*gw+x+dx])n++
                d[y*gw+x]=n>=density
            };d
        }else raw
        fun morph(src:BooleanArray,dilate:Boolean):BooleanArray {
            val out=BooleanArray(src.size)
            for(y in 1 until gh-1)for(x in 1 until gw-1){
                var yes=!dilate
                loop@ for(dy in -1..1)for(dx in -1..1){
                    if(src[(y+dy)*gw+x+dx]==dilate){yes=dilate;break@loop}
                }
                out[y*gw+x]=yes
            }
            return out
        }
        val filled=morph(morph(input,true),false);val queue=IntArray(filled.size)
        val result=ArrayList<WheatColorComponent>()
        for(i in filled.indices){
            if(!filled[i])continue
            var tail=1;var head=0;queue[0]=i;filled[i]=false
            var minX=gw;var maxX=0;var minY=gh;var maxY=0
            while(head<tail){
                val j=queue[head++];val x=j%gw;val y=j/gw
                minX=minOf(minX,x);maxX=maxOf(maxX,x);minY=minOf(minY,y);maxY=maxOf(maxY,y)
                for(dy in -1..1)for(dx in -1..1){val nx=x+dx;val ny=y+dy;if(nx !in 0 until gw || ny !in 0 until gh)continue;val a=ny*gw+nx;if(filled[a]){filled[a]=false;queue[tail++]=a}}
            }
            // Dense-mask erosion shrinks a clipped canopy inward by 1–2 samples.
            // Treat that margin as clipped too; a cropped field must not be mistaken for a smaller 3×4 bed.
            val margin=if(dense)2 else 0
            if(tail*step*step < f.w*f.h*.007 || minX<=x0+margin || maxX>=x1-1-margin || minY<=y0+margin || maxY>=y1-1-margin)continue
            result+=WheatColorComponent(List(tail){j->val q=queue[j];OverlayPoint((q%gw)*step,(q/gw)*step)},step)
        }
        return result
    }
    fun fields(f:HarvestFrame,mask:ScanBox?=null):List<VisibleWheatField> {
        val fields=ArrayList<VisibleWheatField>()
        for(c in components(f,mask,predicate=::earth)){
            val tail=c.points.size;val step=c.step
            val us=IntArray(tail){j->val p=c.points[j];p.x+2*p.y}.apply{sort()}
            val vs=IntArray(tail){j->val p=c.points[j];p.x-2*p.y}.apply{sort()}
            val trim=(tail*.002).toInt();val u0=us[trim];val u1=us[tail-1-trim];val v0=vs[trim];val v1=vs[tail-1-trim]
            val u=u1-u0;val v=v1-v0;if(minOf(u,v)<=0)continue
            val ratio=maxOf(u,v).toDouble()/minOf(u,v);val fill=tail.toDouble()*step*step/(u.toDouble()*v/4)
            if(ratio !in 1.16..1.53 || fill !in .78..1.16)continue
            val cols=if(u>v)4 else 3;val rows=12/cols
            val tileU=u.toDouble()/cols;val tileV=v.toDouble()/rows
            if(tileU/tileV !in .83..1.20)continue
            val tw=((tileU+tileV)/2).roundToInt();val th=((tileU+tileV)/4).roundToInt()
            if(tw !in 20..(f.h*.34).roundToInt() || th<12)continue
            val points=List(12){j->
                val a=u0+(j%cols+.5)*tileU;val b=v1-(j/cols+.5)*tileV
                OverlayPoint(((a+b)/2).roundToInt(),((a-b)/4).roundToInt())
            }
            val field=VisibleWheatField(points,cols,rows,tw,th)
            if(points.all{p->inside(f,p,tw,th,mask) && PlantVision.isSoil(f,p,tw,th)})fields+=field
        }
        return fields
    }
    internal fun inside(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int,mask:ScanBox?)=p.x-w/2>=1 && p.x+w/2<f.w-1 &&
        p.y-h/2>=1 && p.y+h/2<f.h-1 && (mask==null || !mask.overlaps(ScanBox(p.x-w/2,p.y-h/2,w,h)))
    /** After a positively verified empty bed has been opened, a translucent
     * cloud can hide the central sample. Check separated small furrow samples
     * inside the same diamond, never the adjoining tile or a hidden crop. */
    internal fun pickerSoil(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int):Boolean {
        if(PlantVision.isSoil(f,p,w,h))return true
        if(WheatSurvey.shoots(f,p,w,h) || VisibleRipeWheatVision.ripeTile(f,p,w,h))return false
        val sw=w*2/3;val sh=h*2/3
        val offsets=listOf(-.12 to -.12, -.12 to .12, .12 to -.12, .12 to .12, 0.0 to 0.0)
        val good=offsets.filter{(dx,dy)->
            val q=OverlayPoint((p.x+w*dx).roundToInt(),(p.y+h*dy).roundToInt())
            PlantVision.isSoil(f,q,sw,sh)
        }
        return good.any{a->good.any{b->abs(a.first-b.first)+abs(a.second-b.second)>=.23}}
    }
    fun inspect(f:HarvestFrame,mask:ScanBox?=null,local:VisibleWheatField?=null,
                openedBed:Boolean=false):VisibleWheatReading {
        val fields=if(local==null)fields(f,mask) else listOf(local).filter{bed->
            bed.points.all{inside(f,it,bed.tileW,bed.tileH,mask)} &&
                (vacancies(f,bed,mask).isNotEmpty() || openedBed)
        }
        val selected=fields.flatMap{field->field.points.indices.filter{i->
            val p=field.points[i]
            inside(f,p,(field.tileW*1.08).roundToInt(),(field.tileH*1.12).roundToInt(),mask) &&
                (PlantVision.isSoil(f,p,field.tileW,field.tileH) ||
                    openedBed && pickerSoil(f,p,field.tileW,field.tileH)) &&
                PlantVision.selected(f,p,(field.tileW*1.08).roundToInt(),(field.tileH*1.12).roundToInt())}.map{field to it}}
        val target=selected.singleOrNull()?.let{(field,i)->
            PlantVision.verifiedWheatSeed(f,field.points[i])?.takeUnless{blocked(it,mask)}?.let{WheatSelection(field,i,it)}
        }
        return VisibleWheatReading(fields.size,selected.size,target)
    }
    fun sprouts(f:HarvestFrame,field:VisibleWheatField,mask:ScanBox?)=field.points.count{p->
        inside(f,p,field.tileW,field.tileH,mask) && PlantVision.isSprouting(f,p,field.tileW,field.tileH)}
    fun vacancies(f:HarvestFrame,field:VisibleWheatField,mask:ScanBox?)=field.points.indices.filter{i->
        val p=field.points[i]
        inside(f,p,field.tileW,field.tileH,mask) && PlantVision.isSoil(f,p,field.tileW,field.tileH)}
    fun empty(f:HarvestFrame,field:VisibleWheatField,mask:ScanBox?)=vacancies(f,field,mask).size
}

/** Native-size sampled sickle: crescent, concave opening, olive handle, amber arrow
 * and the white outline beside the arrow must all agree. Coordinates are relative
 * appearance samples (not screen positions); no private screenshots are bundled. */
internal object WheatSickleFingerprint {
    private val blade=intArrayOf(-13,-16,-17,-8,-16,0,-12,8,-4,16,-5,-20,4,-23,16,-23,27,-20)
    private val opening=intArrayOf(6,-2,11,-10,24,-8,31,-2,2,7)
    private val handle=intArrayOf(-20,44,-14,41,-8,36)
    private val arrow=intArrayOf(13,25,20,32,30,41,40,47,46,53,50,58,17,45)
    private val outline=intArrayOf(56,42,58,48,61,56,63,60,67,66)
    private fun silver(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return b>171 && g>166 && r>156 && r-b<26 && abs(r-g)<42
    }
    private fun white(c:Int)=(c shr 16 and 255)>=228 && (c shr 8 and 255)>=225 && (c and 255)>=205
    /** At a different camera zoom the picker has a fixed UI size but its
     * distance to the selected tile changes. The tile's real white edge is
     * independent confirmation, rather than a fixed offset from the arrow. */
    private fun selectedEdge(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int):Boolean {
        val radius=maxOf(2,(h*.07).roundToInt())
        for(shift in listOf(0.0,.08,.16)){
            var points=0
            for(i in 0..6){
                val q=.05+.90*i/6
                val x=(p.x-w*.5+q*w*.5).roundToInt()
                val y=(p.y+q*h*.5+shift*h).roundToInt()
                var hit=false
                for(yy in maxOf(0,y-radius)..minOf(f.h-1,y+radius))
                    for(xx in maxOf(0,x-radius)..minOf(f.w-1,x+radius))if(white(f.rgb[yy*f.w+xx]))hit=true
                if(hit)points++
            }
            if(points>=5)return true
        }
        return false
    }
    fun find(f:HarvestFrame,field:VisibleWheatField):HarvestVision.SickleEvidence? {
        val p=field.points;val w=field.tileW;val h=field.tileH
        val highlighted=p.map{selectedEdge(f,it,w,h)}
        var best=0;var evidence:HarvestVision.SickleEvidence?=null
        for(rad in maxOf(9,f.h/32)..minOf(f.h/9,f.w/10)){
            val step=maxOf(1,rad/15)
            val x0=maxOf(rad*2,p.minOf{it.x}-w*2)
            val x1=minOf(f.w-rad*3-1,p.maxOf{it.x}+w/2)
            val y0=maxOf(rad*2,p.minOf{it.y}-h*3)
            val y1=minOf(f.h-rad*3-1,p.maxOf{it.y}+h)
            for(y in y0..y1 step step)for(x in x0..x1 step step){
                fun px(a:Int,b:Int)=f.rgb[(y+(b*rad/32.0).roundToInt())*f.w+x+(a*rad/32.0).roundToInt()]
                if(!silver(px(-16,0)) || silver(px(11,-10)))continue
                fun count(a:IntArray,predicate:(Int)->Boolean):Int {
                    var n=0;for(i in a.indices step 2)if(predicate(px(a[i],a[i+1])))n++;return n
                }
                val s=count(blade,::silver);if(s<7)continue
                val o=count(opening){!silver(it)};if(o<4)continue
                val m=count(handle){c->val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;r in 95..220 && g in 70..190 && b<g-18 && r-g<68};if(m<2)continue
                val a=count(arrow){c->val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;r>=220 && g>=172 && b in 67..179 && g-b>=37 && r-g<=74};if(a<5)continue
                val t=count(outline,::white)
                val target=OverlayPoint(x+(rad*2.7).roundToInt(),y+(rad*1.7).roundToInt())
                val index=p.indices.minByOrNull{i->abs(p[i].x-target.x).toDouble()/w+abs(p[i].y-target.y).toDouble()/h} ?: continue
                val distance=abs(p[index].x-target.x).toDouble()/w+abs(p[index].y-target.y).toDouble()/h
                if(distance>.85)continue
                // Retain the original fingerprint. If the UI-to-field gap
                // differs, demand an even stronger blade/arrow shape and the
                // selected diamond's actual continuous white border.
                val edge=t<2 && s>=8 && o>=5 && m>=2 && a>=6 && highlighted[index]
                if(t<2 && !edge)continue
                val score=s+o+m+a+if(edge)3 else t
                if(score>best){best=score;evidence=HarvestVision.SickleEvidence(OverlayPoint(x-rad/6,y+rad/2),target)}
            }
        }
        return evidence
    }
}

/** Separate ripe-wheat canopy detector. A dense yellow lower envelope must form a
 * complete 4×3 bed; corn/husks, scattered icons and partial fields cannot qualify. */
internal object VisibleRipeWheatVision {
    internal fun ripeTile(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int,highlighted:Boolean=false):Boolean {
        var n=0;var gold=0;var green=0;var textured=0;var highlight=0
        for(row in -4..4){var hits=0;var lo=255;var hi=0
            for(col in -12..12){if(abs(col)+abs(row)*2>12)continue
                val x=p.x+col*w/36;val y=p.y+row*h/16-(h*.18).roundToInt()
                if(x !in 0 until f.w || y !in 0 until f.h)return false
                val c=f.rgb[y*f.w+x];val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;n++
                if(HarvestVision.wheat(c)){gold++;hits++;lo=minOf(lo,g);hi=maxOf(hi,g)}
                if(g>r+7 && g>b+12)green++
                if(r>=220 && g>=195 && b>=100 && r-b>=20)highlight++
            }
            if(hits>=3 && hi-lo>=18)textured++
        }
        return n>=64 && green*100<=n*10 && textured>=5 && (gold*100>=n*72 || highlighted && gold*100>=n*55 && highlight*100>=n*40)
    }
    private fun exposedSoil(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int):Boolean =
        PlantVision.isSoil(f,p,w,h) || WheatSurvey.upperSoil(f,p,w,h) ||
            PlantVision.isSoil(f,OverlayPoint(p.x,p.y+(h*.24).roundToInt()),(w*.62).roundToInt(),(h*.55).roundToInt()) ||
            PlantVision.isSoil(f,OverlayPoint(p.x-(w*.16).roundToInt(),p.y+(h*.12).roundToInt()),(w*.62).roundToInt(),(h*.65).roundToInt())
    // The soil rim and the base of the canopy have the same two sloping edges.
    // Recover the whole bed even if the crop above that rim has several heights.
    internal fun footprints(f:HarvestFrame,mask:ScanBox?,components:List<WheatColorComponent>,
                            canopy:Boolean):List<VisibleWheatField>{
        val out=ArrayList<VisibleWheatField>()
        for(c in components){
            val extrema=c.points.map{it.x}.sorted();val trim=(extrema.size*.002).toInt();val xmin=extrema[trim];val xmax=extrema[extrema.lastIndex-trim]
            val width=xmax-xmin;if(width<70)continue
            val edge=c.points.groupBy{it.x}.map{(x,p)->OverlayPoint(x,p.maxOf{it.y})}.sortedBy{it.x}.filter{it.x in xmin..xmax}
            if(edge.size<12)continue
            val ymax=edge.maxOf{it.y};val tolerance=maxOf(4.0,width*.025)
            var best:OverlayPoint?=null;var bestVotes=0;var bestError=Double.POSITIVE_INFINITY
            for(q in edge.filter{it.y>=ymax-maxOf(6,(width*.035).roundToInt())}){
                val errors=edge.map{p->abs(p.y-(q.y-abs(p.x-q.x)*.5))};val votes=errors.count{it<=tolerance};val error=errors.sorted()[errors.size/2]
                if(votes>bestVotes || votes==bestVotes && error<bestError){best=q;bestVotes=votes;bestError=error}
            }
            val bottom=best?:continue
            if(bestVotes*100<edge.size*86 || bestError>maxOf(3.0,width*.018))continue
            val left=(bottom.x-xmin+c.step).toDouble();val right=(xmax-bottom.x+c.step).toDouble()
            if(minOf(left,right)<=0 || maxOf(left,right)/minOf(left,right) !in 1.16..1.55)continue
            val cols=if(left>right)4 else 3;val rows=12/cols
            val xStep=left/cols;val yStep=right/rows;if(xStep/yStep !in .81..1.22)continue
            val tw=(xStep+yStep).roundToInt();val th=(tw*.5).roundToInt()
            if(tw !in 20..(f.h*.34).roundToInt() || th<12)continue
            // Dense mask ends just above the actual soil edge: compensate for the
            // local erosion/canopy at this scale, then use the field-plane centers.
            val bx=bottom.x.toDouble();val by=bottom.y+(if(canopy)tw*.10 else c.step*.5)
            val tx=bx-left+right;val ty=by-(left+right)*.5
            val points=List(12){i->val u=(i%cols+.5)*xStep;val v=(i/cols+.5)*yStep
                OverlayPoint((tx+u-v).roundToInt(),(ty+(u+v)*.5).roundToInt())}
            val field=VisibleWheatField(points,cols,rows,tw,th)
            if(!points.all{p->VisibleWheatVision.inside(f,p,tw,th,mask)})continue
            out+=field
        }
        return out
    }
    fun fields(f:HarvestFrame,mask:ScanBox?=null,allowSelectedHighlight:Boolean=false,allowPartial:Boolean=false):List<VisibleWheatField>{
        val dense=VisibleWheatVision.components(f,mask,dense=true,density=if(allowSelectedHighlight)16 else 18,predicate=HarvestVision::wheat)
        val candidates=footprints(f,mask,dense,true).toMutableList()
        if(allowPartial){
            val mixed=VisibleWheatVision.components(f,mask){c->VisibleWheatVision.earth(c)||HarvestVision.wheat(c)}
            val (exposed,covered)=mixed.partition{c->
                c.points.count{p->VisibleWheatVision.earth(f.rgb[p.y*f.w+p.x])}>=c.points.size*.03
            }
            candidates+=footprints(f,mask,exposed,false)
            candidates+=footprints(f,mask,covered,true)
        }
        val out=ArrayList<VisibleWheatField>()
        for(field in candidates){
            if(accepts(f,field,allowPartial,allowSelectedHighlight) && out.none{it.stable(field)})out+=field
        }
        return out
    }
    internal fun accepts(f:HarvestFrame,field:VisibleWheatField,allowPartial:Boolean,allowSelectedHighlight:Boolean=false):Boolean {
        val points=field.points;val tw=field.tileW;val th=field.tileH
        val strict=points.indices.filter{ripeTile(f,points[it],tw,th)}
        if(strict.isEmpty() || points.indices.any{it !in strict && WheatSurvey.shoots(f,points[it],tw,th)})return false
        val unclear=points.indices.filterNot{i->i in strict || allowPartial && exposedSoil(f,points[i],tw,th)}
        return unclear.isEmpty() || allowSelectedHighlight && unclear.size==1 && ripeTile(f,points[unclear.single()],tw,th,true)
    }
    fun ripePoints(f:HarvestFrame,field:VisibleWheatField,mask:ScanBox?)=field.points.filter{p->VisibleWheatVision.inside(f,p,field.tileW,field.tileH,mask)&&ripeTile(f,p,field.tileW,field.tileH)}
    fun ripe(f:HarvestFrame,field:VisibleWheatField,mask:ScanBox?)=field.points.count{p->VisibleWheatVision.inside(f,p,field.tileW,field.tileH,mask)&&ripeTile(f,p,field.tileW,field.tileH)}
    fun inspect(f:HarvestFrame,mask:ScanBox?=null,local:VisibleWheatField?=null):VisibleWheatReading {
        val fields=if(local==null)fields(f,mask,allowSelectedHighlight=true,allowPartial=true)
            else listOf(local).filter{accepts(f,it,allowPartial=true,allowSelectedHighlight=true)}
        val matches=fields.mapNotNull{field->
            val p=field.points;val w=field.tileW;val h=field.tileH
            val sickle=WheatSickleFingerprint.find(f,field)?:return@mapNotNull null
            if(mask?.overlaps(ScanBox(sickle.handle.x-5,sickle.handle.y-5,11,11))==true)return@mapNotNull null
            // The arrow must point into this particular ripe diamond. No new tap on a guessed field.
            val candidate=p.indices.minByOrNull{i->abs(p[i].x-sickle.target.x).toDouble()/w+abs(p[i].y-sickle.target.y).toDouble()/h}?:return@mapNotNull null
            val point=p[candidate];val d=abs(point.x-sickle.target.x).toDouble()/w+abs(point.y-sickle.target.y).toDouble()/h
            if(d>.85 || !ripeTile(f,p[candidate],w,h,true) || p.indices.any{i->!ripeTile(f,p[i],w,h,i==candidate) && !exposedSoil(f,p[i],w,h)})return@mapNotNull null
            WheatSelection(field,candidate,sickle.handle)
        }
        return VisibleWheatReading(fields.size,matches.size,matches.singleOrNull())
    }
}

/** Positive, per-cell post-sowing evidence can survive a temporary cloud.
 * Each of the same bed's cells needs two fresh observations. Clear
 * bare soil contradicts earlier evidence; a changed camera geometry resets
 * the partial votes. No input or tool selection is performed here. */
internal class PostPlantEvidence {
    private var votes=IntArray(0)
    private var previous:VisibleWheatField?=null
    fun observe(field:VisibleWheatField,sprouts:Set<Int>,bare:Set<Int>):Int {
        if(votes.size!=field.tileCount || previous?.stable(field)==false)votes=IntArray(field.tileCount)
        previous=field
        for(i in votes.indices){
            when {
                i in bare -> votes[i]=0
                i in sprouts -> votes[i]=minOf(2,votes[i]+1)
            }
        }
        return votes.count{it>=2}
    }
}

/** One deliberate sow or harvest command. Locate one visible bed, open its menu
 * with a verified tap when necessary, then confirm the actual tool on that same bed.
 * Never guess a hidden icon, tap another bed after selecting, or retry a drag. */
internal data class WheatBedLock(val field:VisibleWheatField,val frame:HarvestFrame,val local:Boolean=false)
internal class VisibleWheatCycle(private val harvesting:Boolean=false,private val lock:WheatBedLock?=null) {
    var verifiedBed:WheatBedLock?=null
        private set
    sealed class Step {
        data object Wait:Step()
        data class Tap(val point:OverlayPoint):Step()
        data class Drag(val points:List<OverlayPoint>):Step()
        data class Stop(val reason:String,val planted:Int=0):Step()
    }
    private var last:WheatSelection?=null
    private var candidate:VisibleWheatField?=null
    private var opened:VisibleWheatField?=null
    private var openFrame:HarvestFrame?=null
    private var attempts=0
    private var sent:VisibleWheatField?=null
    private var reference:HarvestFrame?=null
    private var confirmed=0
    private var postFrames=0
    private var lastVacancies:Set<Int>?=null
    private var vacancyVotes=0
    private var terminal:Step.Stop?=null
    private fun stop(reason:String,count:Int=0)=Step.Stop(reason,count).also{terminal=it}
    private fun sameBed(old:VisibleWheatField,new:VisibleWheatField,ref:HarvestFrame,now:HarvestFrame,mask:ScanBox?):Boolean {
        if(!old.sameFootprint(new) || abs(old.tileW-new.tileW)>maxOf(5,old.tileW/8))return false
        fun agrees(f:VisibleWheatField)=f.points.zip(new.points).all{(a,b)->abs(a.x-b.x)+abs(a.y-b.y)<=maxOf(9,old.tileW/4)}
        if(agrees(old))return true
        val pan=ScreenCameraMotion.estimate(ref,now,mask)?:return false
        return agrees(old.translated(pan.dx,pan.dy))
    }
    fun inspect(f:HarvestFrame,mask:ScanBox?=null):Step {
        terminal?.let{return it}
        val before=sent
        if(before!=null){
            val ref=requireNotNull(reference)
            if(ref.w!=f.w || ref.h!=f.h)return stop("changed")
            val pan=ScreenCameraMotion.estimate(ref,f,mask)
            val current=if(pan==null)before else before.translated(pan.dx,pan.dy)
            val count=current.tileCount
            val bare=VisibleWheatVision.vacancies(f,current,mask).toSet()
            val clear=current.points.all{VisibleWheatVision.inside(f,it,current.tileW,current.tileH,mask)}
            if(harvesting){
                if(bare.size==count){
                    if(++confirmed>=2){verifiedBed=WheatBedLock(current,f,lock?.local==true);return stop("harvested",count)}
                }else confirmed=0
                if(++postFrames>=12){
                    val unchanged=VisibleRipeWheatVision.ripe(f,current,mask)==count
                    return stop(if(bare.isEmpty() && unchanged)"unchanged" else "harvest_unverified",bare.size)
                }
            }else{
                // A vacancy is positive furrow evidence, not a failure to
                // recognize a particular seedling. Unknown/occluded != empty.
                if(clear && lastVacancies==bare)vacancyVotes++ else vacancyVotes=if(clear)1 else 0
                lastVacancies=bare
                if(vacancyVotes>=2 && (bare.isEmpty() || postFrames>=5)){
                    verifiedBed=WheatBedLock(current,f,lock?.local==true)
                    if(bare.isNotEmpty())return stop("vacancies",count-bare.size)
                    // No visible empty cell is enough to wait, but not to
                    // report that an opaque cloud was a successful sow.
                    val occupied=current.points.count{p->WheatSurvey.occupied(f,p,current.tileW,current.tileH)}
                    return stop(if(occupied==count)"planted" else "unverified",occupied)
                }
                if(++postFrames>=12){
                    verifiedBed=WheatBedLock(current,f,lock?.local==true)
                    return stop("unverified",count-bare.size)
                }
            }
            return Step.Wait
        }
        // A map-local bed can still touch the road after selection. Re-measure
        // it on every frame including the tool frames, never reuse old pixels.
        val local=lock?.takeIf{it.local}?.let { locked ->
            val pan=ScreenCameraMotion.estimate(locked.frame,f,mask)
            val near=if(pan==null)locked.field else locked.field.translated(pan.dx,pan.dy)
            val measured=MappedWheatVision.locate(f,mask,near.bounds(),near.shape,near)
                ?: if(!harvesting) WheatSurvey.read(f,mask).map{it.field}
                    .firstOrNull{sameBed(locked.field,it,locked.frame,f,mask)} else null
            measured?.takeIf{sameBed(locked.field,it,locked.frame,f,mask)}
        }
        var read=if(harvesting)VisibleRipeWheatVision.inspect(f,mask,local) else VisibleWheatVision.inspect(f,mask,local)
        val original=opened
        // Picker only: a real vacant cell was verified before opening.
        // Re-measure the same geometry and verify the selected vacant cell,
        // including positive furrow shoulders if a cloud partly covers it.
        // A guessed map location alone never enters this fallback.
        if(!harvesting && original!=null && read.selection==null){
            val ref=requireNotNull(openFrame)
            if(VisibleWheatVision.vacancies(ref,original,mask).isNotEmpty()){
                val pan=ScreenCameraMotion.estimate(ref,f,mask)
                val near=if(pan==null)original else original.translated(pan.dx,pan.dy)
                val recovered=(MappedWheatVision.locate(f,mask,near.bounds(),near.shape,near)
                    ?: WheatSurvey.read(f,mask).map{it.field}.firstOrNull{sameBed(original,it,ref,f,mask)})
                    ?.takeIf{sameBed(original,it,ref,f,mask)}
                if(recovered!=null)read=VisibleWheatVision.inspect(f,mask,recovered,openedBed=true)
            }
        }
        val selection=read.selection?.takeIf{lock==null || sameBed(lock.field,it.field,lock.frame,f,mask)}
            ?.takeIf{harvesting || original==null || run {
                val ref=requireNotNull(openFrame)
                val pan=ScreenCameraMotion.estimate(ref,f,mask)
                val selectedPoint=it.field.points[it.selected]
                VisibleWheatVision.vacancies(ref,original,mask).any { i ->
                    val p=original.points[i]
                    val dx=selectedPoint.x-p.x-(pan?.dx?:0);val dy=selectedPoint.y-p.y-(pan?.dy?:0)
                    abs(dx)+abs(dy)<=maxOf(9,original.tileW/4) ||
                        abs(selectedPoint.x-p.x)+abs(selectedPoint.y-p.y)<=maxOf(9,original.tileW/4)
                }
            }}
        if(selection!=null){
            if(original!=null && !sameBed(original,selection.field,requireNotNull(openFrame),f,mask)){
                last=null;if(++attempts>=10)return stop("changed");return Step.Wait
            }
            val previous=last;last=selection
            if(previous==null || !previous.field.stable(selection.field) || previous.selected!=selection.selected ||
                abs(previous.seed.x-selection.seed.x)+abs(previous.seed.y-selection.seed.y)>maxOf(5,f.h/72)){
                if(++attempts>=12)return stop("changed");return Step.Wait
            }
            val path=if(harvesting)selection.field.harvestRoute(selection.selected) else selection.field.sowRoute(selection.selected)
            if(path.distinct().size!=selection.field.tileCount)return stop(if(harvesting)"ripe_field" else "field")
            sent=selection.field;reference=f;return Step.Drag(listOf(selection.seed)+path)
        }
        last=null
        // We have already tapped one field. Wait for its tool; never tap repeatedly.
        if(original!=null || read.selectedCount>0){
            if(++attempts>=10)return stop(if(harvesting)"tool" else "seed")
            return Step.Wait
        }
        val fields=when {
            local!=null -> if(harvesting)
                listOfNotNull(WheatSurvey.verifyLocal(f,mask,local)?.choice?.takeIf{!it.sowing}?.field)
                else listOf(local).filter{VisibleWheatVision.vacancies(f,it,mask).isNotEmpty()}
            harvesting -> VisibleRipeWheatVision.fields(f,mask,allowPartial=true)
            else -> WheatSurvey.read(f,mask).mapNotNull{it.choice?.takeIf{choice->choice.sowing}?.field}
        }
        val field=fields.filter{v->lock==null||sameBed(lock.field,v,lock.frame,f,mask)}.minByOrNull{v->
            val x=v.points.sumOf{it.x}.toDouble()/v.tileCount/f.w-.5
            val y=v.points.sumOf{it.y}.toDouble()/v.tileCount/f.h-.5
            x*x+y*y
        }
        if(field==null){candidate=null;if(++attempts>=6)return stop(if(harvesting)"ripe_field" else "field");return Step.Wait}
        val prior=candidate;candidate=field
        if(prior==null || !prior.stable(field)){
            if(++attempts>=10)return stop("changed");return Step.Wait
        }
        val available=if(harvesting)VisibleRipeWheatVision.ripePoints(f,field,mask)
            else VisibleWheatVision.vacancies(f,field,mask).map{field.points[it]}
        // A one-pass L has only two valid endpoints. Never open a menu
        // on its interior and then improvise an out-of-plot route.
        val target=available.filter{!harvesting || field.shape==WheatFieldShape.RECTANGLE || field.harvestRoute(field.points.indexOf(it)).distinct().size==field.tileCount}
            .minByOrNull{it.x}?:return stop(if(harvesting)"ripe_field" else "field")
        opened=field;openFrame=f;attempts=0
        return Step.Tap(target)
    }
}

/** The 120-second clock begins at successful completion of the sowing gesture,
 * never at the beginning of harvest or at the first seed. A fixed bed identity
 * is carried between phases; no fallback to a different bed or blind gesture. */
internal data class WheatBedChoice(val field:VisibleWheatField,val sowing:Boolean,val local:Boolean=false)
internal class WheatProductionCycle(private val autoHarvest:Boolean=true,private val autoPlant:Boolean=true) {
    sealed class Step {
        data object InspectAgain:Step()
        data class Action(val points:List<OverlayPoint>,val sowing:Boolean):Step()
        data class Growing(val remainingMs:Long):Step()
        data class Stop(val reason:String,val verified:Int=0):Step()
    }
    private var bed:WheatBedLock?=null
    private var action:VisibleWheatCycle?=null
    private var sowing=false
    private var lastSeedAt:Long?=null
    private var due:Long?=null
    private var startedGrowing=false
    private var topUpUsed=false
    private var terminal:Step.Stop?=null
    private fun stop(reason:String,verified:Int=0)=Step.Stop(reason,verified).also{terminal=it}
    private fun nextPhase(sow:Boolean) {sowing=sow;action=VisibleWheatCycle(harvesting=!sow,lock=bed)}
    val tileCount get()=bed?.field?.tileCount
    val centerRetrace get()=bed?.field?.shape==WheatFieldShape.T4
    fun choices(f:HarvestFrame,mask:ScanBox?,survey:List<WheatObservation> = WheatSurvey.read(f,mask)):List<WheatBedChoice> {
        return survey.mapNotNull{observation->
            val choice=observation.choice
            if(autoPlant && !autoHarvest && choice?.sowing==false &&
                VisibleWheatVision.vacancies(f,observation.field,mask).isNotEmpty())
                WheatBedChoice(observation.field,true,local=true)
            else choice
        }
            .filter{if(it.sowing)autoPlant else autoHarvest}
            .sortedWith(compareBy({it.field.points.sumOf{p->p.y}/maxOf(1,f.h/8)},{it.field.points.sumOf{p->p.x}}))
    }
    fun select(choice:WheatBedChoice,f:HarvestFrame) {
        require(action==null && bed==null && (if(choice.sowing)autoPlant else autoHarvest))
        bed=WheatBedLock(choice.field,f,choice.local);nextPhase(choice.sowing)
    }
    fun returnToBed(choice:WheatBedChoice,f:HarvestFrame,now:Long){
        require(due?.let{now>=it}==true && (if(choice.sowing)autoPlant else autoHarvest))
        bed=WheatBedLock(choice.field,f,choice.local)
        if(choice.sowing){due=null;lastSeedAt=null;topUpUsed=false}
        nextPhase(choice.sowing);startedGrowing=!choice.sowing
    }
    fun gestureCompleted(points:Int,sow:Boolean,now:Long) {
        if(points>1 && sow && sowing)lastSeedAt=now
    }
    fun sowingFailed(now:Long):Step.Growing? {
        if(!sowing || !autoHarvest || bed==null)return null
        due=(lastSeedAt?:now)+120_000;action=null;startedGrowing=false
        return Step.Growing(remaining(now))
    }
    fun remaining(now:Long)=due?.let{(it-now).coerceAtLeast(0)}?:0
    fun inspect(f:HarvestFrame,mask:ScanBox?,now:Long):Step {
        terminal?.let{return it}
        val wake=due
        if(wake!=null){
            if(now<wake)return Step.Growing(wake-now)
            if(action==null){nextPhase(false);startedGrowing=true}
        }
        if(action==null)return stop("no_bed")
        val current=requireNotNull(action)
        return when(val step=current.inspect(f,mask)){
            VisibleWheatCycle.Step.Wait->Step.InspectAgain
            is VisibleWheatCycle.Step.Tap->Step.Action(listOf(step.point),sowing)
            is VisibleWheatCycle.Step.Drag->Step.Action(step.points,sowing)
            is VisibleWheatCycle.Step.Stop->when(step.reason){
                "harvested"->{if(!autoPlant)return stop("harvested",step.planted);bed=requireNotNull(current.verifiedBed);due=null;lastSeedAt=null;startedGrowing=false;topUpUsed=false;nextPhase(true);Step.InspectAgain}
                "planted"->{if(!autoHarvest)return stop("planted",step.planted);bed=requireNotNull(current.verifiedBed)
                    due=(lastSeedAt?:now)+120_000;action=null;startedGrowing=false;Step.Growing(remaining(now))}
                "vacancies"->{
                    if(!topUpUsed && current.verifiedBed!=null){
                        topUpUsed=true;bed=current.verifiedBed;nextPhase(true);Step.InspectAgain
                    }else if(autoHarvest){
                        due=(lastSeedAt?:now)+120_000;action=null;startedGrowing=false;Step.Growing(remaining(now))
                    }else stop("unverified",step.planted)
                }
                "unverified","unchanged","seed","field","changed"->if(sowing && autoHarvest){
                    // A failed top-up must never cancel the harvest scheduler.
                    // Wait from the most recent actual sowing gesture, or
                    // conservatively from now if the tool could not be opened.
                    due=(lastSeedAt?:now)+120_000;action=null;startedGrowing=false;Step.Growing(remaining(now))
                }else stop(step.reason,step.planted)
                // Allow slow growth/temporary cover without blindly tapping or
                // losing the locked bed. Recheck the same field until visually ripe.
                "ripe_field"->if(startedGrowing && wake!=null){action=null;Step.Growing(5_000)}else stop(step.reason,step.planted)
                else->stop(step.reason,step.planted)
            }
        }
    }
}
