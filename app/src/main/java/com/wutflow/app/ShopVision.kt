package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Screen-local shop menu evidence. Reference coordinates describe the native
 * modal proportions, never an unconditional tap. Recheck positive anchors,
 * click controls and digits in each fresh frame; unknown states are not acted on. */
internal object ShopVision {
    const val RESERVE=120
    const val FREE_AD_MS=300_000L
    enum class Screen { BOARD, NEW, EDIT, UNKNOWN }
    enum class SlotState { EMPTY, LISTED, SOLD, LOCKED, UNKNOWN }
    data class Slot(val center:OverlayPoint,val state:SlotState,val column:Int,val row:Int)
    data class Reading(val screen:Screen,val slots:List<Slot> = emptyList(),val end:Boolean=false,
                       val stock:Int?=null,val quantity:Int?=null,val sellEnabled:Boolean=false,
                       val silo:Boolean=false,val siloTab:Boolean=false,val listingSafe:Boolean=false,val freePaper:Boolean=false,val adEnabled:Boolean=false,
                       val advertised:Boolean=false,val premium:Boolean=false,val signature:Long=0L)
    // White interior strokes of native outlined numeric glyphs, derived from
    // owner-labelled stock screenshots; no screenshot or account data stored.
    private val ratios=doubleArrayOf(0.46875,0.266667,0.466667,0.4375,0.517241,0.451613,0.566667,0.466667,0.566667,0.548387)
    private val digits=listOf(
        "000001000000011111000111111110011100111001100011100110001110111000011111100001111110000111111000011111100001111110000110111000111001100011100110001110011111110000111110000000100000",
        "001111111111111111110111111111000011111100001111110000111111000011111100001111110000111111000011111100001111110000111111000011111100001111110000111111000011111100001111110000111111",
        "000111110001111111100111001110001100111100000011110000001111000000111000000111100000111110000011111000001110000011110000001111000001111000000111100000111111111001111111100111100000",
        "000011000001111111101111111110010001111000000011100000001110000001111000001111000001111000000111111000000111100000001111000000111100000011110000001110011111111011111111000001000000",
        "000110000000011110000001110000000111000000111111100011111110011111111001111011100111001110111100111011110111101111111111011111111101111111100000001110000000111000000011100000001110",
        "011111111001111111100111100000011100000001110000000111000000011110000001111111000111111110001111111000000011110000001111000000111100000011110000001110011111111011111111000001100000",
        "000001100000001110000011110000001110000001111000000111000000011100000001110110001111111110111111111011111011101111000111111100011111110001100111001110011100111000111111000001110000",
        "111111111011111111111111111111000000111100000011100000011110000001111000001111000000111000000011100000001100000001110000000111000000111100000111100000011110000001110000000011000000",
        "000111110000111111100111111110011100111101110001110111000111111100111101111011100111111110011111111001111011111111001111111100111111110011101111001110011111111001111111100011111000",
        "000011100000111111000111011110011100111011100011101110001110111000111111110011110111111110011111111000000011100000001110000000111000000111000000011100000111100000011100000001000000"
    )
    private const val EMPTY="d93da3da3da3ea3ea3ea3ea3da3d93ea3eb3eb3eb3b94ec3eb3eb3ea3ea3ea3eb3ec3b94ec4ec3db5ec3eb3ea3eb3eb3ec3fd3ed3fd3fc3fc3eb3ea3eb3fb3fc3fd3fd3fd3fd3fc3eb3ea3eb3fb3fc3ed4861fd3fd3ec3eb3ea3ea3eb3ec3fc3fd3fd3ec3ec3eb3ea3ea3eb3fb3ec3ec3961fb3eb3da3ea3ea3b95eb3eb3eb4961da5eb4ea3ea3e93e92ea3ea3ea3ea3ea3ea3e93d93"
    private const val FREE_TEXT="fc2fc2fc2fc2fc2fc2fc2fc2fc2fc2fc2fb2fc2fc2fc2fc2fc2fc2fc2fc2fb2ffdfb2fb2fb2fb2fb2fb2fb2fb2fb2b83fb2fb2fc2fc2fb2fb2fb2fb2fb2b82764753fb3ffeffeffefb2fb2fb1b83864655a72861eeefedfb1fb1fb1776864753bbb961443aaafb1fb1fb1fb1fc2fb1fb1fb2fb2fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1fb1"
    private const val SOLD="fc5b62b83321aa9553333c94741fc6ccbfee877777edb444996fe9fc5fc6b93fffffbffbffbd92ffbfeafd6fc6fc5fd7ffbffbffbd93ffbffafd6ec6fc5fd7ffaed8ffbd92ffaffaec5eb6eb5eb5feac81c81c82da4fe9eb3da4eb4ea3fd7fe9c81c81fe9fd7eb2da3eb3ec4fc5fc5c81c71fc5fc6eb3ea3eb3c72d81eb2fc4ec4eb2c71c72ea3ea3eb3eb3da3c72c72da3ec3eb3ea3"
    /** Match layout using game-height scaling around center. Unknown aspect
     * or uncovered frame bounds cannot dispatch. */
    class Frame(val f:HarvestFrame,val mask:ScanBox?=null) {
        val scale=f.h/576.0
        val left=(f.w-1024*scale)/2
        val supported=f.w.toDouble()/f.h in 1.63..2.35 && f.h>=270
        fun point(x:Int,y:Int)=OverlayPoint((left+x*scale).roundToInt(),(y*scale).roundToInt())
        fun actual(x:Int,y:Int,w:Int,h:Int):ScanBox { val a=point(x,y);val b=point(x+w,y+h);return ScanBox(a.x,a.y,b.x-a.x,b.y-a.y) }
        fun safe(x:Int,y:Int,r:Int=16):Boolean {val b=actual(x-r,y-r,r*2,r*2);return supported&&b.w>0&&b.h>0&&b.x>=0&&b.y>=0&&b.right<=f.w&&b.bottom<=f.h&&mask?.overlaps(b)!=true}
        fun rgb(x:Int,y:Int):Int {val p=point(x,y);return if(p.x in 0 until f.w && p.y in 0 until f.h) f.rgb[p.y*f.w+p.x] else 0}
        fun patch(x:Int,y:Int,r:Int=3,predicate:(Int,Int,Int)->Boolean):Double {var ok=0;var n=0;for(yy in y-r..y+r step 2)for(xx in x-r..x+r step 2){val c=rgb(xx,yy);if(predicate(c shr 16 and 255,c shr 8 and 255,c and 255))ok++;n++};return ok.toDouble()/n}
        fun proportion(x:Int,y:Int,w:Int,h:Int,predicate:(Int,Int,Int)->Boolean):Double {var ok=0;var n=0;for(yy in y until y+h step 2)for(xx in x until x+w step 2){val c=rgb(xx,yy);if(predicate(c shr 16 and 255,c shr 8 and 255,c and 255))ok++;n++};return ok.toDouble()/maxOf(1,n)}
        fun signature(x:Int,y:Int,w:Int,h:Int):Long {var a=17L;for(yy in 0..7)for(xx in 0..7){val c=rgb(x+(xx*2+1)*w/16,y+(yy*2+1)*h/16);a=31*a+((c shr 20 and 15)*256+(c shr 12 and 15)*16+(c shr 4 and 15))};return a}
    }
    private fun cream(r:Int,g:Int,b:Int)=r>=228&&g>=220&&b>=180&&r-b<=65
    private fun golden(r:Int,g:Int,b:Int)=r>=216&&g in 145..233&&r-b>=87&&b<165
    private fun orange(r:Int,g:Int,b:Int)=r>=232&&g in 145..210&&b<=70
    private fun white(r:Int,g:Int,b:Int)=r>=220&&g>=220&&b>=225&&maxOf(r,g,b)-minOf(r,g,b)<25
    private fun red(r:Int,g:Int,b:Int)=r>=170&&g<115&&b<115&&r-g>=60
    private fun neutral(r:Int,g:Int,b:Int)=abs(r-g)<=15&&abs(g-b)<=18&&r in 100..240
    private fun close(v:Frame,x:Int,y:Int)=v.safe(x,y)&&v.proportion(x-18,y-18,36,36,::red)>.22&&v.proportion(x-30,y-30,60,60,::golden)>.10
    private fun c(v:Frame,x:Int,y:Int)=v.patch(x,y,predicate=::cream)>.6
    private fun o(v:Frame,x:Int,y:Int)=v.patch(x,y,predicate=::orange)>.6
    private fun signatureDistance(v:Frame,x:Int,y:Int,w:Int,h:Int,signature:String):Double { var d=0;var i=0
        for(yy in 0..9)for(xx in 0..9){val c=v.rgb(x+(xx*2+1)*w/20,y+(yy*2+1)*h/20);d+=abs((c shr 20 and 15)-signature[i++].digitToInt(16));d+=abs((c shr 12 and 15)-signature[i++].digitToInt(16));d+=abs((c shr 4 and 15)-signature[i++].digitToInt(16))};return d/300.0 }
    /** Gold tray rims provide the moved horizontal lattice. Gray locked
     * columns never qualify. At most fully visible columns are actionable. */
    private fun centers(v:Frame):List<Int> {
        val observations=mutableListOf<Int>()
        for(y in listOf(147,312,294,459)){
            var start=-1
            for(x in 122..900){val hit=x<900&&v.patch(x,y,1,::golden)>.6
                if(hit&&start<0)start=x
                if(!hit&&start>=0){val n=x-start
                    if(y==147||y==312){if(n in 102..128)observations+=(start+x)/2}
                    else if(n in 63..140)observations+=x-67
                    start=-1
                }
            }
        }
        if(observations.size<2)return emptyList()
        fun circular(a:Int,b:Int):Int {val d=abs((a-b)%152);return minOf(d,152-d)}
        val best=observations.maxByOrNull { a->observations.count{b->circular(a,b)<=7} }?:return emptyList()
        val support=observations.filter{circular(best,it)<=7};if(support.size<2)return emptyList()
        val offsets=support.map { a-> val h=(a-best)%152;when{h>76->h-152;h< -76->h+152;else->h} }.sorted()
        val phase=(best+offsets[offsets.size/2])%152
        return (195..830).filter{circular(it,phase)==0}
    }
    private fun slot(v:Frame,x:Int,y:Int):SlotState {
        if(!v.safe(x,y+80,62))return SlotState.UNKNOWN
        val rim=v.proportion(x-57,y+2,22,22,::golden)+v.proportion(x-60,y+134,40,14,::golden)+v.proportion(x+40,y+132,22,15,::golden)
        val gray=v.proportion(x-50,y+12,100,32,::neutral)
        if(gray>.60 && rim<.9)return SlotState.LOCKED
        if(rim<.85)return SlotState.UNKNOWN
        val e=signatureDistance(v,x-50,y+22,100,97,EMPTY)
        val s=signatureDistance(v,x-48,y+8,96,84,SOLD)
        if(e<=1.05 && s>=1.7)return SlotState.EMPTY
        if(s<=1.45 && e>=1.25)return SlotState.SOLD
        val price=v.proportion(x-35,y+90,95,50){r,g,b->r>220&&g>210&&b>150&&r-b<100}
        val label=v.proportion(x-55,y+6,48,40,::white)
        return if(price>=.25&&label>=.07)SlotState.LISTED else SlotState.UNKNOWN
    }
    private fun newList(v:Frame):Boolean=close(v,870,60)&&listOf(215 to 110,210 to 540,550 to 530,610 to 134,849 to 320).count{c(v,it.first,it.second)}>=4&&o(v,600,350)&&o(v,852,490)
    private fun edit(v:Frame):Boolean=close(v,657,68)&&c(v,375,160)&&c(v,640,160)&&o(v,355,250)&&o(v,650,350)&&o(v,400,480)&&!c(v,215,110)
    private fun board(v:Frame):Boolean=close(v,863,56)&&v.patch(130,65,predicate=::white)>.58&&v.patch(175,65,predicate=::red)>.50&&v.patch(400,480){r,g,b->r in 190..245&&g in 145..205&&b in 112..175}>.6
    private fun enabled(v:Frame,x:Int,y:Int,w:Int,h:Int)=v.proportion(x,y,w,h,::golden)>.45 && v.proportion(x,y,w,h,::neutral)<.35
    private fun newspaper(v:Frame,x:Int,y:Int):Boolean=v.proportion(x-18,y-23,36,43,::cream)>.32
    private fun premium(v:Frame)=v.proportion(557,314,70,34,::cream)>.40
    private fun greenCheck(v:Frame,x:Int,y:Int)=v.proportion(x-24,y-23,48,44){r,g,b->g>=130&&g>r+22&&g>b+28}>.12
    fun inspect(f:HarvestFrame,mask:ScanBox?=null):Reading {
        val v=Frame(f,mask);if(!v.supported)return Reading(Screen.UNKNOWN)
        if(newList(v)){
            val siloTab=v.proportion(110,154,45,60){r,g,b->r>=160&&r-g>55&&r-b>60}>.12
            val silo=siloTab && v.patch(165,180){r,g,b->r>235&&g>=185&&b<120}>.5
            val stock=if(silo&&v.safe(280,171,42))number(v,240,147,72,48,25,35) else null
            val quantity=if(v.safe(690,163,32))number(v,665,140,55,46,23,35,.25) else null
            val sell=enabled(v,610,518,235,37)&&v.safe(728,539,32)
            val listingSafe=newspaper(v,674,452)&&!greenCheck(v,674,452)&&v.proportion(635,500,79,11,::golden)>.90
            return Reading(Screen.NEW,stock=stock,quantity=quantity,sellEnabled=sell,silo=silo,siloTab=siloTab,listingSafe=listingSafe,signature=v.signature(205,108,352,430))
        }
        if(edit(v)){
            val active=greenCheck(v,508,302)
            val cost=premium(v)
            val positiveFree=signatureDistance(v,385,263,165,55,FREE_TEXT)<=1.05&&v.proportion(557,315,70,35,::golden)>.80
            return Reading(Screen.EDIT,freePaper=!active&&!cost&&positiveFree&&newspaper(v,590,280)&&v.safe(590,284,35),
                adEnabled=!active&&!cost&&positiveFree&&enabled(v,385,365,240,38)&&v.safe(504,387,35),advertised=active,premium=cost)
        }
        if(board(v)){
            val cs=centers(v);val slots=cs.flatMapIndexed{i,x->listOf(144,309).mapIndexed{r,y->Slot(v.point(x,y+80),slot(v,x,y),i,r)}}
            val end=slots.any{it.state==SlotState.LOCKED&&it.column==cs.lastIndex}
            return Reading(Screen.BOARD,slots,end,signature=v.signature(135,144,765,320))
        }
        return Reading(Screen.UNKNOWN)
    }
    /** White glyph interior is separated by black native outline. Require
     * every component to be unambiguous, full height and in a common row. */
    internal fun number(v:Frame,x:Int,y:Int,w:Int,h:Int,minH:Int,maxH:Int,maxError:Double=.23):Int? {
        val area=v.actual(x,y,w,h);if(!area.fits(v.f.w,v.f.h)||v.mask?.overlaps(area)==true)return null
        val pixels=BooleanArray(w*h){i->val c=v.rgb(x+i%w,y+i/w);white(c shr 16 and 255,c shr 8 and 255,c and 255)}
        val queue=IntArray(pixels.size);val parts=mutableListOf<Triple<Int,Int,Int>>()
        for(i in pixels.indices){if(!pixels[i])continue;var head=0;var tail=1;queue[0]=i;pixels[i]=false
            var l=i%w;var r=l;var t=i/w;var b=t
            fun add(j:Int){if(pixels[j]){pixels[j]=false;queue[tail++]=j}}
            while(head<tail){val j=queue[head++];val xx=j%w;val yy=j/w;l=minOf(l,xx);r=maxOf(r,xx);t=minOf(t,yy);b=maxOf(b,yy);if(xx>0)add(j-1);if(xx<w-1)add(j+1);if(yy>0)add(j-w);if(yy<h-1)add(j+w)}
            val bw=r-l+1;val bh=b-t+1
            if(bw !in 5..23 || bh !in minH..maxH || tail<55)continue
            val member=queue.take(tail).toHashSet()
            val bits=CharArray(180){j->val xx=l+((j%10+.5)*bw/10).toInt();val yy=t+((j/10+.5)*bh/18).toInt();if(yy*w+xx in member)'1'else'0'}
            val scores=digits.indices.map{d-> d to (bits.indices.count{bits[it]!=digits[d][it]}/180.0+abs(bw.toDouble()/bh-ratios[d])*.6)}.sortedBy{it.second}
            if(scores[0].second>maxError||scores[1].second-scores[0].second<.065)return null
            parts+=Triple(l,t,scores[0].first)
        }
        if(parts.isEmpty()||parts.size>4||parts.maxOf{it.second}-parts.minOf{it.second}>5)return null
        val ordered=parts.sortedBy{it.first};if(ordered.first().third==0&&ordered.size>1)return null
        return ordered.fold(0){a,b->a*10+b.third}
    }
}
