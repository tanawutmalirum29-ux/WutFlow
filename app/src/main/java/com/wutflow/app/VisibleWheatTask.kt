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

internal data class VisibleWheatField(val points:List<OverlayPoint>,val columns:Int,val rows:Int,val tileW:Int,val tileH:Int) {
    init {require(columns*rows==12 && points.size==12 && columns in 3..4 && rows in 3..4)}
    fun translated(dx:Int,dy:Int)=copy(points=points.map{OverlayPoint(it.x+dx,it.y+dy)})
    fun stable(other:VisibleWheatField)=columns==other.columns && rows==other.rows &&
        abs(tileW-other.tileW)<=maxOf(3,tileW/20) && abs(tileH-other.tileH)<=maxOf(2,tileH/20) &&
        points.zip(other.points).all{(a,b)->abs(a.x-b.x)+abs(a.y-b.y)<=maxOf(5,tileW/15)}
    /** A complete orthogonally adjacent, one-pass path starting at the opened tile. */
    fun route(selected:Int):List<OverlayPoint> {
        if(selected !in points.indices)return emptyList()
        val path=ArrayList<Int>(12);val used=BooleanArray(12)
        fun neighbors(i:Int):List<Int> = buildList {
            val row=i/columns;val col=i%columns
            if(col>0)add(i-1);if(col+1<columns)add(i+1);if(row>0)add(i-columns);if(row+1<rows)add(i+columns)
        }
        fun visit(i:Int):Boolean {
            used[i]=true;path+=i
            if(path.size==points.size)return true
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
internal object VisibleWheatVision {
    private fun earth(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return r in 97..237 && g in 33..144 && r-g in 42..142 && g-b in 14..91
    }
    private fun blocked(p:OverlayPoint,m:ScanBox?)=m!=null && p.x in m.x..m.right && p.y in m.y..m.bottom
    fun fields(f:HarvestFrame,mask:ScanBox?=null):List<VisibleWheatField> {
        if(f.w<=f.h || f.w<320 || f.h<180)return emptyList()
        val step=maxOf(2,(f.h/192.0).roundToInt());val gw=(f.w+step-1)/step;val gh=(f.h+step-1)/step
        val x0=(gw*.08).roundToInt();val x1=(gw*.92).roundToInt();val y0=(gh*.09).roundToInt();val y1=(gh*.90).roundToInt()
        val raw=BooleanArray(gw*gh)
        for(y in y0 until y1)for(x in x0 until x1){val p=OverlayPoint(x*step,y*step);if(p.x<f.w && p.y<f.h && !blocked(p,mask))raw[y*gw+x]=earth(f.rgb[p.y*f.w+p.x])}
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
        val filled=morph(morph(raw,true),false);val queue=IntArray(filled.size)
        val fields=ArrayList<VisibleWheatField>()
        for(i in filled.indices){
            if(!filled[i])continue
            var tail=1;var head=0;queue[0]=i;filled[i]=false
            var minX=gw;var maxX=0;var minY=gh;var maxY=0
            while(head<tail){
                val j=queue[head++];val x=j%gw;val y=j/gw
                minX=minOf(minX,x);maxX=maxOf(maxX,x);minY=minOf(minY,y);maxY=maxOf(maxY,y)
                for(dy in -1..1)for(dx in -1..1){val nx=x+dx;val ny=y+dy;if(nx !in 0 until gw || ny !in 0 until gh)continue;val a=ny*gw+nx;if(filled[a]){filled[a]=false;queue[tail++]=a}}
            }
            if(tail*step*step < f.w*f.h*.007 || minX<=x0 || maxX>=x1-1 || minY<=y0 || maxY>=y1-1)continue
            val us=IntArray(tail){j->val q=queue[j];step*(q%gw+2*(q/gw))}.apply{sort()}
            val vs=IntArray(tail){j->val q=queue[j];step*(q%gw-2*(q/gw))}.apply{sort()}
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
    private fun inside(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int,mask:ScanBox?)=p.x-w/2>=1 && p.x+w/2<f.w-1 &&
        p.y-h/2>=1 && p.y+h/2<f.h-1 && (mask==null || !mask.overlaps(ScanBox(p.x-w/2,p.y-h/2,w,h)))
    fun inspect(f:HarvestFrame,mask:ScanBox?=null):VisibleWheatReading {
        val fields=fields(f,mask);val selected=fields.flatMap{field->field.points.indices.filter{i->
            inside(f,field.points[i],(field.tileW*1.08).roundToInt(),(field.tileH*1.12).roundToInt(),mask) &&
                PlantVision.selected(f,field.points[i],(field.tileW*1.08).roundToInt(),(field.tileH*1.12).roundToInt())}.map{field to it}}
        val target=selected.singleOrNull()?.let{(field,i)->
            PlantVision.verifiedWheatSeed(f,field.points[i])?.takeUnless{blocked(it,mask)}?.let{WheatSelection(field,i,it)}
        }
        return VisibleWheatReading(fields.size,selected.size,target)
    }
    fun sprouts(f:HarvestFrame,field:VisibleWheatField,mask:ScanBox?)=field.points.count{p->
        inside(f,p,field.tileW,field.tileH,mask) && PlantVision.isSprouting(f,p,field.tileW,field.tileH)}
    fun empty(f:HarvestFrame,field:VisibleWheatField,mask:ScanBox?)=field.points.count{p->
        inside(f,p,field.tileW,field.tileH,mask) && PlantVision.isSoil(f,p,field.tileW,field.tileH)}
}

/** One deliberate sow command. No camera or menu clicking, no retry drag, no purchase prompt.
 * This first action uses the plot the user has selected in-game, not a potentially wrong slot. */
internal class VisibleWheatCycle {
    sealed class Step {
        data object Wait:Step()
        data class Drag(val points:List<OverlayPoint>):Step()
        data class Stop(val reason:String,val planted:Int=0):Step()
    }
    private var last:WheatSelection?=null
    private var attempts=0
    private var sent:VisibleWheatField?=null
    private var reference:HarvestFrame?=null
    private var confirmed=0
    private var postFrames=0
    private var terminal:Step.Stop?=null
    private fun stop(reason:String,count:Int=0)=Step.Stop(reason,count).also{terminal=it}
    fun inspect(f:HarvestFrame,mask:ScanBox?=null):Step {
        terminal?.let{return it}
        val before=sent
        if(before!=null){
            val ref=requireNotNull(reference)
            if(ref.w!=f.w || ref.h!=f.h)return stop("changed")
            val pan=ScreenCameraMotion.estimate(ref,f,mask)
            val current=if(pan==null)before else before.translated(pan.dx,pan.dy)
            val planted=VisibleWheatVision.sprouts(f,current,mask)
            // A menu still covering a tile cannot prove the sowing result.
            if(planted==12){if(++confirmed>=2)return stop("planted",12)}else confirmed=0
            if(++postFrames>=7)return stop(if(planted==0 && VisibleWheatVision.empty(f,current,mask)==12)"unchanged" else "unverified",planted)
            return Step.Wait
        }
        val read=VisibleWheatVision.inspect(f,mask);val selection=read.selection
        if(selection==null){last=null;if(++attempts>=5)return stop(if(read.selectedCount>0)"seed" else "field");return Step.Wait}
        val previous=last;last=selection
        if(previous==null || !previous.field.stable(selection.field) || previous.selected!=selection.selected ||
            abs(previous.seed.x-selection.seed.x)+abs(previous.seed.y-selection.seed.y)>maxOf(5,f.h/72)){
            if(++attempts>=10)return stop("changed");return Step.Wait
        }
        val path=selection.field.route(selection.selected)
        if(path.size!=12)return stop("field")
        sent=selection.field;reference=f;return Step.Drag(listOf(selection.seed)+path)
    }
}
