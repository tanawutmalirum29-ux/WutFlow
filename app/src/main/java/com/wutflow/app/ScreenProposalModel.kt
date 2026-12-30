package com.wutflow.app

import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Two small, trained logistic anchor classifiers, one for a chicken-coop roof
 * and one for a product quantity badge. They only propose locations; the
 * independent reviewed-image embedding must still verify each object name.
 * No image capture, persistent coordinates or game input is performed here.
 */
internal data class AnchorClassifier(val weights: List<Double>,val bias:Double,val cutoff:Double) {
    init { require(weights.size==9 && weights.all { it.isFinite() && it in -100.0..100.0 } &&
        bias.isFinite() && bias in -100.0..100.0 && cutoff in 0.10..0.99) }
    fun probability(features: DoubleArray):Double {
        require(features.size==weights.size)
        return 1.0/(1.0+exp(-(bias+weights.indices.sumOf{weights[it]*features[it]})))
    }
}
internal data class ProposalWeights(val coop:AnchorClassifier,val badge:AnchorClassifier) {
    fun get(hint:ScanHint)=if(hint==ScanHint.COOP)coop else badge
    companion object {
        fun decode(bytes:ByteArray):ProposalWeights {
            val json=JSONObject(bytes.decodeToString())
            require(json.keys().asSequence().toSet()==setOf("schema","coop","badge") && json.getInt("schema")==1)
            fun part(name:String):AnchorClassifier {
                val p=json.getJSONObject(name)
                require(p.keys().asSequence().toSet()==setOf("weights","bias","cutoff"))
                val a=p.getJSONArray("weights")
                require(a.length()==9)
                return AnchorClassifier(List(9){a.getDouble(it)},p.getDouble("bias"),p.getDouble("cutoff"))
            }
            return ProposalWeights(part("coop"),part("badge"))
        }
    }
}
internal object ScreenProposalModel {
    private const val H=360
    private const val W=640
    val baseline=ProposalWeights(
        AnchorClassifier(listOf(1.480866239,2.609469317,-6.425225427,6.021824735,11.324747610,1.505940719,3.837282013,-.337317832,1.114607129),-5.797899160,.55),
        AnchorClassifier(listOf(1.348949209,.215121616,3.729714366,5.238657002,-.772148630,4.314810621,.882244395,5.523556023,-.010797361),-11.363994133,.55)
    )
    internal fun probability(features:DoubleArray,hint:ScanHint)=baseline.get(hint).probability(features)

    private data class Component(val x:Int,val y:Int,val w:Int,val h:Int,val area:Int,
                                 val diagonal:IntArray?=null)
    // One workspace per call, never shared by concurrent scans. Each detector
    // consumes its mask before the next one starts. Components own their output.
    private class Masks {
        val queue = IntArray(W*H)
        val horizontal = BooleanArray(W*H)
        val output = BooleanArray(W*H)
        val sums = IntArray((W+1)*(H+1))
    }

    private fun Masks.components(mask:BooleanArray,diagonal:Boolean=false): List<Component> {
        val result=mutableListOf<Component>()
        for(i in mask.indices) {
            if(!mask[i]) continue
            var head=0; var tail=1; queue[0]=i; mask[i]=false
            var l=i%W;var r=l;var t=i/W;var b=t
            fun add(n:Int) { if(mask[n]) { mask[n]=false;queue[tail++]=n } }
            while(head<tail) {
                val at=queue[head++];val x=at%W;val y=at/W
                l=minOf(l,x);r=maxOf(r,x);t=minOf(t,y);b=maxOf(b,y)
                if(x>0)add(at-1)
                if(x<W-1)add(at+1)
                if(y>0)add(at-W)
                if(y<H-1)add(at+W)
            }
            if(tail>=30) {
                // Trim the connected component in isometric coordinates: nearby orange signs or
                // road corners can otherwise enlarge the enclosing rectangle and spoil the crop.
                val axes=if(diagonal && tail>=600) {
                    val u=IntArray(tail){ i->queue[i]%W+2*(queue[i]/W) }.apply{sort()}
                    val v=IntArray(tail){ i->queue[i]%W-2*(queue[i]/W) }.apply{sort()}
                    val cut=(tail*.02).toInt()
                    intArrayOf(u[cut],u[tail-1-cut],v[cut],v[tail-1-cut])
                } else null
                result+=Component(l,t,r-l+1,b-t+1,tail,axes)
            }
        }
        return result
    }
    internal fun project(x:Int,y:Int,w:Int,h:Int,hint:ScanHint,frameW:Int,frameH:Int):List<ScanBox> {
        val shapes=if(hint==ScanHint.COOP) listOf(
            doubleArrayOf(x-1.95*w,y-.12*w,4.5*w,3.8*w),
            doubleArrayOf(x-1.90*w,y-.10*w,4.3*w,3.45*w)
        ) else listOf(
            doubleArrayOf(x+.45*w,y+.56*h,1.25*w,1.17*w),
            doubleArrayOf(x+.60*w,y+.70*h,1.13*w,1.12*w)
        )
        return shapes.mapNotNull { c ->
            val left=(c[0]*frameW/W).roundToInt()
            val top=(c[1]*frameH/H).roundToInt()
            val width=(c[2]*frameW/W).roundToInt()
            val height=(c[3]*frameH/H).roundToInt()
            val l=left.coerceAtLeast(0);val t=top.coerceAtLeast(0)
            val r=(left+width).coerceAtMost(frameW);val b=(top+height).coerceAtMost(frameH)
            ScanBox(l,t,r-l,b-t,hint).takeIf {
                it.fits(frameW,frameH) && it.w.toDouble()*it.h >= width.toDouble()*height*.55
            }
        }.distinct()
    }
    private fun pale(r:Int,g:Int,b:Int)=r>225 && g>215 && b>172 && r-g<35 && g-b<65
    /** Square morphology in two linear passes, keeping large field masks cheap. */
    private fun Masks.morph(mask:BooleanArray,radius:Int,erosion:Boolean):BooleanArray {
        val span=2*radius+1
        // Finish all horizontal reads before overwriting the vertical result.
        // This also permits a close operation to consume the preceding pass.
        val horiz = horizontal
        val out = output
        for(y in 0 until H){
            var count=0
            for(x in 0..minOf(W-1,radius))if(mask[y*W+x])count++
            for(x in 0 until W){
                horiz[y*W+x]=if(erosion)count==span else count>0
                if(x-radius>=0 && mask[y*W+x-radius])count--
                if(x+radius+1<W && mask[y*W+x+radius+1])count++
            }
        }
        for(x in 0 until W){
            var count=0
            for(y in 0..minOf(H-1,radius))if(horiz[y*W+x])count++
            for(y in 0 until H){
                out[y*W+x]=if(erosion)count==span else count>0
                if(y-radius>=0 && horiz[(y-radius)*W+x])count--
                if(y+radius+1<H && horiz[(y+radius+1)*W+x])count++
            }
        }
        return out
    }
    /** Density of green/yellow corn leaves, separate from dense golden wheat.
     * Integral image keeps a 13x13 neighborhood test linear in frame size. */
    private fun Masks.dense(mask:BooleanArray,radius:Int=6,percent:Int=20):BooleanArray {
        val stride=W+1
        for(y in 0 until H){
            var row=0
            for(x in 0 until W){
                if(mask[y*W+x])row++
                sums[(y+1)*stride+x+1]=sums[y*stride+x+1]+row
            }
        }
        for (i in output.indices) {
            val x=i%W;val y=i/W
            val l=maxOf(0,x-radius);val r=minOf(W,x+radius+1)
            val t=maxOf(0,y-radius);val b=minOf(H,y+radius+1)
            val total=sums[b*stride+r]-sums[b*stride+l]-sums[t*stride+r]+sums[t*stride+l]
            output[i] = total*100>=(r-l)*(b-t)*percent
        }
        return output
    }
    private fun Masks.shrink(mask:BooleanArray,radius:Int)=morph(mask,radius,true)
    private fun Masks.close(mask:BooleanArray,radius:Int)=shrink(morph(mask,radius,false),radius)
    private fun workBox(x:Double,y:Double,w:Double,h:Double,hint:ScanHint,frame:HarvestFrame):ScanBox? {
        val l=(x*frame.w/W).roundToInt().coerceAtLeast(0)
        val t=(y*frame.h/H).roundToInt().coerceAtLeast(0)
        val r=((x+w)*frame.w/W).roundToInt().coerceAtMost(frame.w)
        val b=((y+h)*frame.h/H).roundToInt().coerceAtMost(frame.h)
        return ScanBox(l,t,r-l,b-t,hint).takeIf { it.fits(frame.w,frame.h) }
    }
    internal fun bakeryCandidates(x:Int,y:Int,w:Int,frame:HarvestFrame):List<ScanBox> {
        val primary=workBox(x-2.25*w,y-1.25*w,5.15*w,4.4*w,ScanHint.BAKERY,frame)
        // At a clipped edge, the normal whole-object crop can include the HUD or
        // an unrelated adjacent building instead of the visible oven. Prefer a
        // second, tighter edge geometry and still require visual classification.
        val edge=x-2.25*w<0 || y-1.25*w<0 || x+2.9*w>W || y+3.15*w>H
        val alternate=if(edge)workBox(x-1.86*w,y-1.30*w,4.89*w,4.60*w,ScanHint.BAKERY,frame) else null
        return listOfNotNull(alternate,primary).distinct().filter { it.w>=maxOf(24,(frame.w*.045).roundToInt()) && it.h>=maxOf(24,(frame.h*.065).roundToInt()) }
    }
    fun propose(frame:HarvestFrame,weights:ProposalWeights=baseline):List<ScanBox> {
        if(frame.w<240 || frame.h<135 || frame.w.toDouble()/frame.h !in 1.4..2.4)return emptyList()
        return Masks().collect(frame, weights)
    }

    private fun Masks.collect(frame: HarvestFrame, weights: ProposalWeights): List<ScanBox> {
        val pixels=IntArray(W*H) { i ->
            val x=(2*(i%W)+1)*frame.w/(2*W)
            val y=(2*(i/W)+1)*frame.h/(2*H)
            frame.rgb[y*frame.w+x]
        }
        val roof=BooleanArray(pixels.size)
        val houseRoof=BooleanArray(pixels.size)
        val shopPink=BooleanArray(pixels.size)
        val cottonBlossom=BooleanArray(pixels.size)
        val pumpkins=BooleanArray(pixels.size)
        val stallWood=BooleanArray(pixels.size)
        val badges=BooleanArray(pixels.size)
        val blue=BooleanArray(pixels.size)
        val gray=BooleanArray(pixels.size)
        val dairyRoof=BooleanArray(pixels.size)
        val darkSilo=BooleanArray(pixels.size)
        val redShaft=BooleanArray(pixels.size)
        val soilField=BooleanArray(pixels.size)
        val wheatField=BooleanArray(pixels.size)
        val tomatoField=BooleanArray(pixels.size)
        val cornLeaf=BooleanArray(pixels.size)
        val cornHead=BooleanArray(pixels.size)
        val beanLeaf=BooleanArray(pixels.size)
        val beanPod=BooleanArray(pixels.size)
        val foreground=BooleanArray(pixels.size)
        for(i in pixels.indices) {
            val p=pixels[i];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
            val mx=maxOf(r,g,b);val mn=minOf(r,g,b)
            roof[i]=mx<120 && mx-mn<42
            shopPink[i]=r>=175 && g in 65..205 && b>=g+12 && r-g>=35 && r-b>=25 && b>=90
            houseRoof[i]=r in 125..240 && g>=120 && g>=r*.88 && g<=r*1.15 && g-b>=65 && b<115
            cottonBlossom[i]=r>=208 && g>=190 && b>=145 && r-g<=40 && g-b<=60
            pumpkins[i]=r>=210 && g in 120..205 && r-g>=35 && g-b>=65 && b<=95
            stallWood[i]=r in 105..215 && g in 50..155 && r-g>=34 && g-b>=15 && b<=105
            darkSilo[i]=mx<100 && mx-mn<30
            redShaft[i]=r>110 && r>g*1.45 && r>b*1.35 && g<130 && b<130
            soilField[i]=r in 130..217 && g in 48..129 && r-g>=62 && g-b>=30 && b<=85
            wheatField[i]=r>=190 && g>=140 && g-b>=65 && r-g>=28
            tomatoField[i]=r>=190 && r-g>=105 && r>g*1.9 && b<100
            cornLeaf[i]=r in 125..190 && g>=125 && g>=r*.90 && g-b>=65 && b<=65
            // Golden corn heads may be much brighter than the old green-leaf
            // band. Propose their entire canopy; the signed model still has
            // to match crop.corn rather than wheat, soil or a roadside object.
            cornHead[i]=r>=165 && g>=139 && g*100>=r*85 && g-b>=80 && b<=115
            // Full mature black bean beds have olive-green leaves and pale
            // beige pods. The lawn is substantially greener and the furrows
            // are much redder. A textured variant retains cloud-brightened
            // foliage without joining it to the neighboring bare ground.
            beanLeaf[i]=r>=75 && g in 75..200 && r*100>=g*82 && g*100>=r*88 &&
                g-b>=60 && b<=110
            beanPod[i]=r>=155 && g>=115 && b in 55..155 && r-g in 17..70 && g-b in 25..90
            if(!beanLeaf[i] && r>=75 && g>=155 && r*100>=g*84 && g*100>=r*87 && g-b>=58 && b<=135 &&
                i%W>0 && i>=W) {
                fun difference(q:Int)=kotlin.math.abs(r-(q shr 16 and 255))+
                    kotlin.math.abs(g-(q shr 8 and 255))+kotlin.math.abs(b-(q and 255))
                beanLeaf[i]=difference(pixels[i-1])+difference(pixels[i-W])>42
            }
            badges[i]=pale(r,g,b)
            blue[i]=b>r+12 && b>g+3 && b<220 && r<155 && g>r-7
            gray[i]=mx<170 && mn>35 && mx-mn<45
            dairyRoof[i]=r in 155..248 && g in 55..155 && b<=115 && r-g>=46 && g-b>=14 && r<g*2.9
            foreground[i]=!(g>r+6 && g>b+8) && mx>45 && (mx-mn>18 || mx>170)
        }
        val hits=mutableListOf<Pair<Double,List<ScanBox>>>()
        fun evaluate(c:Component,hint:ScanHint,erosion:Int=0) {
            var (x,y,w,h,area)=c
            val ratio=w.toDouble()/h
            val coverage=area.toDouble()/(w*h)
            val coop=hint==ScanHint.COOP
            if(coop) {
                if(w !in 8..82 || h !in 6..61 || ratio !in .75..3.2 || coverage<.30)return
            } else {
                if(w !in 24..68 || h !in 9..43 || ratio !in 1.15..4.0 || coverage<.38)return
                x=(x-erosion).coerceAtLeast(0);y=(y-erosion).coerceAtLeast(0)
                w=(w+2*erosion).coerceAtMost(W-x);h=(h+2*erosion).coerceAtMost(H-y)
            }
            val right=minOf(W,x+if(coop)(w*1.15).toInt() else w)
            val bottom=minOf(H,y+h+if(coop)(w*.75).toInt() else 0)
            var red=0;var white=0;var dark=0;var light=0;var green=0
            for(yy in y until bottom)for(xx in x until right) {
                val p=pixels[yy*W+xx];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                if(r>125 && r>g*1.45 && r>b*1.35)red++
                if(r>190 && g>180 && b>150)white++
                if(r<110 && g<110 && b<100)dark++
                if(pale(r,g,b))light++
                if(g>r+12 && g>b+12)green++
            }
            val n=((right-x)*(bottom-y)).toDouble().coerceAtLeast(1.0)
            val features=doubleArrayOf(w.toDouble()/H,h.toDouble()/H,w.toDouble()/h/4,
                area.toDouble()/(w*h),red/n,white/n,dark/n,light/n,green/n)
            val classifier=weights.get(hint)
            val score=classifier.probability(features)
            if(score>=classifier.cutoff) {
                val boxes=project(x,y,w,h,hint,frame.w,frame.h)
                if(boxes.isNotEmpty())hits+=score to boxes
            }
        }
        components(roof.copyOf()).forEach { evaluate(it,ScanHint.COOP) }
        components(shrink(badges,1)).forEach { evaluate(it,ScanHint.PRODUCT,1) }
        // Secondary erosion can separate two touching pale badge regions.
        components(shrink(badges,2)).forEach { evaluate(it,ScanHint.PRODUCT,2) }
        val selected=mutableListOf<List<ScanBox>>()
        for((_,boxes) in hits.sortedByDescending { it.first }) {
            if(selected.none { it.first().sameObject(boxes.first()) })selected+=boxes
            if(selected.size>=40)break
        }
        // A blue oven-door anchor is cheap to find throughout the frame, including the top edge.
        // It is only a location hint: the complete crop must independently verify machine.bakery.
        val blueParts=components(close(blue,2))
        val ovens=blueParts.flatMap { c ->
            if(c.w !in 8..42 || c.h !in 6..32 || c.area<30)emptyList()
            else bakeryCandidates(c.x,c.y,c.w,frame)
        }.take(24)
        // User-confirmed separator machines. Color components propose a crop; the
        // reviewed-image classifier still has to distinguish a sugar mill from a bakery.
        val sugar=blueParts.flatMap { c ->
            if(c.w !in 16..155 || c.h !in 12..165 || c.area<c.w*c.h*.20)return@flatMap emptyList()
            var red=0;var total=0
            for(y in maxOf(0,c.y-(c.h*.9).roundToInt()) until c.y)
                for(x in maxOf(0,c.x-c.w/6) until minOf(W,c.x+c.w+c.w/6)){
                    val p=pixels[y*W+x];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                    total++;if(r>110 && r>g*1.25 && r>b*1.30)red++
                }
            if(total==0 || red<total*.06)return@flatMap emptyList()
            // The sugar mill has dark rollers above the blue cabinet. Reject
            // tiny colored UI badges or red/blue decorations without rollers.
            var rollers=0;var central=0
            for(y in maxOf(0,c.y-(c.h*.80).roundToInt()) until minOf(H,c.y+(c.h*.32).roundToInt()))
                for(x in c.x+(c.w*.14).roundToInt() until minOf(W,c.x+(c.w*.86).roundToInt())){
                    val p=pixels[y*W+x];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                    val max=maxOf(r,g,b);val min=minOf(r,g,b);central++
                    if(max<130 && min>25 && max-min<38)rollers++
                }
            if(central==0 || rollers<central*.08)return@flatMap emptyList()
            // The closest confirmed view includes the rollers in the blue component.
            // Use a tighter whole-machine crop at that zoom instead of excess grass.
            val closeView=c.w>100 || c.h>100
            listOfNotNull(
                if(closeView)workBox(c.x-.07*c.w,c.y-.22*c.h,1.14*c.w,1.30*c.h,ScanHint.SUGAR,frame)
                else workBox(c.x-.12*c.w,c.y-.80*c.h,1.25*c.w,2.20*c.h,ScanHint.SUGAR,frame),
                workBox(c.x-.08*c.w,c.y-.40*c.h,1.18*c.w,1.45*c.h,ScanHint.SUGAR,frame))
        }.take(20)
        val popcorn=components(close(gray,1)).filter { c -> c.w in 14..165 && c.h in 14..170 &&
            c.w.toDouble()/c.h in .45..2.3 && c.area>=c.w*c.h*.24
        }.sortedByDescending{it.area}.take(14).flatMap { c ->
            listOfNotNull(
                workBox(c.x-.26*c.w,c.y-.08*c.h,1.74*c.w,1.53*c.h,ScanHint.POPCORN,frame),
                workBox(c.x-.075*c.w,c.y-.14*c.h,1.72*c.w,1.67*c.h,ScanHint.POPCORN,frame),
                // Far gray components may include an adjacent path/field edge.
                if(c.w<=75)workBox(c.x+.35*c.w,c.y-.08*c.h,1.10*c.w,1.60*c.h,ScanHint.POPCORN,frame)else null,
                // Close/partially obscured views may hide the wooden base behind UI.
                if(c.w>90 || c.h>90)workBox(c.x-.05*c.w,c.y-.03*c.h,1.20*c.w,1.20*c.h,ScanHint.POPCORN,frame)else null)
        }
        // The salad bar has a connected wooden counter and upright rack.
        // Keep the nearby bench and red/orange crops out of the crop.
        val salads=components(close(stallWood,1)).filter { c ->
            c.w in 30..145 && c.h in 28..155 && c.w.toDouble()/c.h in .65..1.75 &&
                c.area>=c.w*c.h*.20 && c.area<=c.w*c.h*.65
        }.sortedByDescending{it.area}.take(14).flatMap { c ->
            listOfNotNull(
                workBox(c.x-.04*c.w,c.y-.035*c.h,1.08*c.w,1.08*c.h,ScanHint.OBJECT,frame),
                workBox(c.x-.07*c.w,c.y-.065*c.h,1.14*c.w,1.14*c.h,ScanHint.OBJECT,frame),
                // A nearby bench can join the oak pixels after compression.
                if(c.h>c.w*1.10)workBox(c.x+.02*c.w,c.y+.05*c.h,.96*c.w,.72*c.h,ScanHint.OBJECT,frame)else null,
                if(c.h>c.w*1.10)workBox(c.x-.04*c.w,c.y+.04*c.h,1.03*c.w,.79*c.h,ScanHint.OBJECT,frame)else null,
                // Visible rack and counter remain distinctive when the
                // lower stool is obscured by a moving game badge.
                workBox(c.x-.13*c.w,c.y+.03*c.h,1.11*c.w,minOf(c.h*.86,c.w*.76),ScanHint.OBJECT,frame),
                workBox(c.x-.15*c.w,c.y-.035*c.h,1.12*c.w,minOf(c.h*1.0,c.w*.90),ScanHint.OBJECT,frame)
            ).map { it.copy(expectedId="machine.salad_bar") }
        }.take(32)
        val warmRoofs=components(close(dairyRoof,2))
        // Sushi bar: terracotta canopy over a dark countertop. Unlike the
        // dairy's pale walls, dark steel surrounds the work surface.
        val sushi=warmRoofs.filter{c->
            c.w in 22..160 && c.h in 15..155 && c.w.toDouble()/c.h in .62..2.8 &&
                c.area>=c.w*c.h*.20
        }.sortedByDescending{it.area}.take(20).flatMap{c->
            val l=maxOf(0,c.x-(c.w*.25).roundToInt())
            val r=minOf(W,c.x+(c.w*1.35).roundToInt())
            val bottom=minOf(H,c.y+maxOf(c.h,(c.w*1.40).roundToInt()))
            var dark=0;var total=0
            for(y in minOf(bottom,c.y+(c.w*.30).roundToInt()) until bottom)for(x in l until r){
                val p=pixels[y*W+x];val red=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                total++;if(maxOf(red,g,b)<140 && maxOf(red,g,b)-minOf(red,g,b)<40)dark++
            }
            if(total==0 || dark<total*.065)return@flatMap emptyList()
            listOfNotNull(
                if(c.h>c.w*1.10)workBox(c.x-.29*c.w,c.y-.035*c.w,1.76*c.w,1.14*c.h,ScanHint.OBJECT,frame)else null,
                workBox(c.x-.15*c.w,c.y-.11*c.w,1.59*c.w,1.48*c.w,ScanHint.OBJECT,frame),
                workBox(c.x-.10*c.w,c.y-.19*c.w,1.53*c.w,1.42*c.w,ScanHint.OBJECT,frame),
                workBox(c.x-.18*c.w,c.y-.045*c.w,1.63*c.w,1.41*c.w,ScanHint.OBJECT,frame)
            ).map{it.copy(expectedId="machine.sushi_bar")}
        }.take(24)
        // Both orientations of the dairy have the terracotta roof and pale
        // walls below. Use whole-building proposals in both directions.
        val dairies=warmRoofs.flatMap { c ->
            if(c.w !in 28..240 || c.h !in 15..155 || c.area<c.w*c.h*.23)return@flatMap emptyList()
            var paleWall=0;var total=0
            for(y in c.y+c.h until minOf(H,c.y+c.h+(c.h*1.2).roundToInt()))
                for(x in c.x until minOf(W,c.x+c.w)){
                    val p=pixels[y*W+x];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                    total++;if(r>150 && g>135 && b>105 && r-g<45 && g-b<48)paleWall++
                }
            if(total==0 || paleWall<total*.12)return@flatMap emptyList()
            listOfNotNull(
                workBox(c.x-.07*c.w,c.y-.04*c.h,1.49*c.w,1.69*c.h,ScanHint.DAIRY,frame),
                workBox(c.x-.50*c.w,c.y-.07*c.h,1.66*c.w,1.72*c.h,ScanHint.DAIRY,frame),
                // Roof may be cropped by the screen top; retain entire visible wall/base.
                if(c.y<=3)workBox(c.x-.50*c.w,0.0,1.66*c.w,maxOf(c.w.toDouble(),1.72*c.h),ScanHint.DAIRY,frame)else null)
        }.take(20)
        // Roadside shop: its pink/yellow striped awning is a cheap direct image
        // proposal even when no complete cow-pen group is in view. Closing only
        // pink pixels joins its stripes without attaching a nearby golden field.
        // The signed embedding must still independently verify the exact label.
        val shopRoofs=components(close(shopPink,5)) + components(close(shopPink,12))
        val shops=shopRoofs.filter { c -> c.w in 22..250 && c.h in 12..180 &&
            c.w.toDouble()/c.h in 1.0..2.3 && c.area>=c.w*c.h*.33
        }.mapNotNull { c ->
            var pink=0;var yellow=0
            for(y in c.y until c.y+c.h)for(x in c.x until c.x+c.w){
                val i=y*W+x;val p=pixels[i];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                if(shopPink[i])pink++
                if(r>=170 && g>=145 && g*100>=r*82 && g-b>=50 && b in 45..170)yellow++
            }
            val area=c.w*c.h
            if(pink<area*.12 || yellow<area*.12)return@mapNotNull null
            val mixed=(pink+yellow).toDouble()/area
            c to mixed
        }.sortedByDescending { (c,mixed) -> mixed*c.w*c.h }.flatMap { (c,_) ->
            listOfNotNull(
                workBox(c.x-.40*c.w,c.y-.10*c.w,1.50*c.w,1.60*c.w,ScanHint.OBJECT,frame),
                workBox(c.x-.29*c.w,c.y-.13*c.w,1.39*c.w,1.60*c.w,ScanHint.OBJECT,frame)
            ).map{it.copy(expectedId="building.shop")}
        }.distinct().take(8)
        // Farmhouse: large yellow-green sloped roof with pale walls below.
        // Search at startup zoom as well as medium zoom; independently verify
        // the signed farmhouse identity before allowing a map bearing.
        val houses=components(close(houseRoof,2)).filter { c ->
            c.w in 50..310 && c.h in 28..200 &&
                c.w.toDouble()/c.h in 1.15..2.35 && c.area>=c.w*c.h*.32
        }.sortedByDescending { it.area }.take(6).flatMap { c ->
            val bottom=minOf(H,c.y+(c.w*1.23).roundToInt())
            val left=maxOf(0,c.x-(c.w*.12).roundToInt())
            val right=minOf(W,c.x+c.w+(c.w*.12).roundToInt())
            var paleWall=0;var total=0
            for(y in minOf(bottom,c.y+(c.h*.75).roundToInt()) until bottom)
                for(x in left until right) {
                    val p=pixels[y*W+x];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                    total++
                    if(r>165 && g>155 && b>135 && r-g<38 && g-b<42)paleWall++
                }
            if(total==0 || paleWall<total*.10)return@flatMap emptyList()
            listOfNotNull(
                workBox(c.x-.10*c.w,c.y-.015*c.w,1.23*c.w,1.15*c.w,ScanHint.OBJECT,frame),
                workBox(c.x-.13*c.w,c.y-.025*c.w,1.30*c.w,1.23*c.w,ScanHint.OBJECT,frame)
            ).map { it.copy(expectedId="building.farmhouse") }
        }.take(8)
        // The user's full red barn is much larger than a chicken-house
        // roof or generic foreground component at close zoom. Find the
        // charcoal roof together with its red body and white trim. These
        // boxes remain strict, building.barn-only visual candidates.
        val barns=components(close(roof,2)).filter { c ->
            c.w in 46..225 && c.h in 34..215 &&
                c.w.toDouble()/c.h in .70..2.5 && c.area>=c.w*c.h*.22
        }.sortedByDescending { it.area }.take(8).flatMap { c ->
            val left=maxOf(0,c.x-(c.w*.20).roundToInt())
            val right=minOf(W,c.x+(c.w*1.2).roundToInt())
            val bottom=minOf(H,c.y+c.h+(c.w*.48).roundToInt())
            var red=0;var white=0;var total=0;var lastWall=0
            for(y in c.y until bottom) {
                var wall=0
                for(x in left until right) {
                    val p=pixels[y*W+x];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                    total++
                    if(r>110 && r>g*1.45 && r>b*1.35 && g<130 && b<130) {
                        red++
                        if(x in c.x until c.x+c.w)wall++
                    }
                    if(r>190 && g>175 && b>145 && r-g<45)white++
                }
                // Extend toward a substantial row of red wall under the
                // charcoal roof, not toward isolated decorations at its side.
                if(y>=c.y+c.h*.55 && wall>=c.w*.12)lastWall=y
            }
            if(total==0 || red<total*.07 || white<total*.018)return@flatMap emptyList()
            val top=if(c.y<=3)0.0 else c.y+c.w*.04
            val alternateTop=if(c.y<=3)0.0 else c.y-c.w*.02
            val wallBottom=minOf(bottom.toDouble(),lastWall+c.w*.035)
            val wide=workBox(c.x-.15*c.w,top,1.25*c.w,maxOf(c.h*1.28,c.w*1.12,wallBottom-top),ScanHint.OBJECT,frame)
            val tight=workBox(c.x-.14*c.w,alternateTop,.98*c.w,maxOf(c.h*1.35,c.w*.90,wallBottom-alternateTop),ScanHint.OBJECT,frame)
            // At the farther/edge view the roof is wide and shorter; the
            // tight crop excludes more adjacent buildings and game HUD.
            (if(c.h < c.w*.85)listOfNotNull(tight,wide) else listOfNotNull(wide,tight))
                .map{it.copy(expectedId="building.barn")}
        }.take(8)
        // The silo's charcoal oval roof can touch the dark barn in a looser mask.
        // A stricter roof component and red vertical body below it localize the entire silo.
        val silos=components(darkSilo).mapNotNull { c ->
            if(c.w !in 28..160 || c.h !in 12..100 || c.w.toDouble()/c.h !in 1.2..3.2 || c.area<c.w*c.h*.20)return@mapNotNull null
            val bottom=minOf(H,c.y+c.h+(c.w*1.05).toInt())
            var red=0;var total=0
            for(y in c.y+c.h until bottom)for(x in c.x until c.x+c.w) {
                val p=pixels[y*W+x];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                total++;if(r>110 && r>g*1.45 && r>b*1.35)red++
            }
            if(total==0 || red<total*.18)return@mapNotNull null
            workBox(c.x-c.w*.08,c.y-c.w*.08,c.w*1.16,c.w*1.98,ScanHint.SILO,frame)
        }.take(12)
        // Top-edge silo: roof may be absent. Locate a narrow red shaft which
        // has the vertical gold window and off-white trim, then verify its crop.
        val clippedSilos=components(close(redShaft,2)).flatMap { c ->
            if(c.y>35 || c.w !in 25..110 || c.h !in 35..150 || c.w.toDouble()/c.h !in .35..1.25 ||
                c.area<c.w*c.h*.30)return@flatMap emptyList()
            var goldColumn=0.0;var whiteColumn=0.0
            for(x in c.x+(c.w*.22).toInt() until c.x+(c.w*.80).toInt()){
                var gold=0;var white=0
                for(y in c.y until c.y+c.h){
                    val p=pixels[y*W+x];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                    if(r>175 && g>105 && g-b>45 && b<120)gold++
                    if(r>185 && g>170 && b>140 && r-g<60)white++
                }
                goldColumn=maxOf(goldColumn,gold.toDouble()/c.h)
                whiteColumn=maxOf(whiteColumn,white.toDouble()/c.h)
            }
            if(goldColumn<.25 || whiteColumn<.35)return@flatMap emptyList()
            listOfNotNull(
                workBox(c.x-.025*c.w,c.y+.16*c.h,.94*c.w,1.0*c.h,ScanHint.SILO,frame),
                workBox(c.x-.025*c.w,c.y+.05*c.h,.82*c.w,1.08*c.h,ScanHint.SILO,frame))
        }.take(10)
        // Find crop beds across the whole view; group the furrowed diamond or
        // visually coherent crop patch rather than waiting for small grid windows.
        fun fields(mask:BooleanArray,id:String):List<ScanBox>{
            val merged=if(id=="crop.tomato")morph(mask,3,false) else if(id=="crop.corn")close(mask,3) else close(mask,2)
            return components(merged,id=="crop.field_empty").filter { c ->
                c.w in (if(id=="crop.field_empty")24 else 38)..350 && c.h in (if(id=="crop.field_empty")14 else 20)..230 &&
                c.w.toDouble()/c.h in .8..4.5 && c.area>=c.w*c.h*.30
            }.sortedByDescending{it.area}.take(10).flatMap { c ->
                val iso=if(id=="crop.field_empty")c.diagonal?.let { a ->
                    val dw=(a[1]-a[0]+a[3]-a[2])*.5
                    val dh=dw*.5
                    val fill=c.area/(((a[1]-a[0])*(a[3]-a[2])*.25).coerceAtLeast(1.0))
                    if(fill in .62..1.30 && dw in 38.0..350.0)workBox((a[0]+a[2])*.5,(a[0]-a[3])*.25,dw,dh,ScanHint.FIELD,frame) else null
                } else null
                val wide=if(id=="crop.field_empty")workBox(c.x-.04*c.w,c.y-.20*c.h,1.14*c.w,1.33*c.h,ScanHint.FIELD,frame)
                    else workBox(c.x-.04*c.w,c.y-.06*c.h,1.08*c.w,1.12*c.h,ScanHint.FIELD,frame)
                val tight=if(id=="crop.field_empty")workBox(c.x.toDouble(),c.y.toDouble(),c.w.toDouble(),c.h.toDouble(),ScanHint.FIELD,frame)
                    else workBox(c.x+.02*c.w,c.y+.02*c.h,.96*c.w,.96*c.h,ScanHint.FIELD,frame)
                // A clipped visible component may overlap the HUD. Verify a smaller interior
                // crop as a distinct candidate rather than losing the entire visible bed.
                val edge=if(id=="crop.field_empty" && c.x<=3)
                    workBox(c.x+.40*c.w,c.y+.20*c.h,.60*c.w,.72*c.h,ScanHint.FIELD,frame)
                    else if(id=="crop.field_empty" && c.x+c.w>=W-3)
                        workBox(c.x.toDouble(),c.y+.10*c.h,.60*c.w,.80*c.h,ScanHint.FIELD,frame) else null
                listOfNotNull(iso,tight,edge,wide).map{it.copy(expectedId=id)}.filter { b ->
                    id!="crop.field_empty" || PlantVision.isVisibleBed(frame,OverlayPoint(b.x+b.w/2,b.y+b.h/2),b.w,b.h)
                }
            }.distinct()
        }
        // Sparse cotton blossoms or separate orange pumpkins belong to a
        // single planted bed. Group spatially dense positive pixels first,
        // then verify the complete crop with its signed visual embedding.
        fun wholeRipe(mask:BooleanArray,id:String,radius:Int,percent:Int):List<ScanBox>{
            return components(close(dense(mask,radius,percent),2)).filter { c ->
                c.w in 40..345 && c.h in 25..215 && c.w.toDouble()/c.h in 1.35..3.30 &&
                    c.area>=c.w*c.h*.40
            }.sortedByDescending{it.area}.take(8).flatMap { c ->
                listOfNotNull(
                    workBox(c.x-.022*c.w,c.y-.025*c.h,1.045*c.w,1.12*c.h,ScanHint.FIELD,frame),
                    workBox(c.x+.015*c.w,c.y+.025*c.h,.97*c.w,1.02*c.h,ScanHint.FIELD,frame)
                ).map{it.copy(expectedId=id)}
            }.take(12)
        }
        // Mature bean proposals require coherent diamond-like foliage and
        // repeated pods across the bed. They are search crops only; the
        // signed visual classifier must independently name crop.black_bean.
        // Do not infer maturity/identity or a gesture from this color mask.
        val beanParts=components(close(dense(beanLeaf,6,30),2)).filter { c ->
            c.w in 45..480 && c.h in 26..300 && c.w.toDouble()/c.h in 1.32..3.2 &&
                c.area>=c.w*c.h*.42 && c.area<=c.w*c.h*.76
        }.mapNotNull { c ->
            val votes=IntArray(4)
            var n=0
            val cx=c.x+c.w*.5
            val cy=c.y+c.h*.5
            for(y in c.y until c.y+c.h)for(x in c.x until c.x+c.w) {
                // Test the diamond interior, not nearby road, field or HUD.
                if(kotlin.math.abs(x-cx)*2/c.w+kotlin.math.abs(y-cy)*2/c.h>1.0)continue
                n++
                if(beanPod[y*W+x])votes[(if(x>=cx)1 else 0)+(if(y>=cy)2 else 0)]++
            }
            val pods=votes.sum()
            if(n==0 || pods<maxOf(8,(n*.012).roundToInt()) ||
                votes.count{it>=maxOf(2,(n*.002).roundToInt())}<3)return@mapNotNull null
            val box=workBox(c.x-.03*c.w,c.y-.045*c.h,1.06*c.w,1.19*c.h,ScanHint.FIELD,frame)
                ?:return@mapNotNull null
            val tight=workBox(c.x-.015*c.w,c.y-.02*c.h,1.03*c.w,1.13*c.h,ScanHint.FIELD,frame)
            c.area to listOfNotNull(box,tight).map{it.copy(expectedId="crop.black_bean")}
        }.sortedByDescending{it.first}
        val beanGroups=mutableListOf<List<ScanBox>>()
        for((_,boxes) in beanParts) {
            if(beanGroups.none { old -> old.first().iou(boxes.first())>=.78 })beanGroups+=boxes
            if(beanGroups.size>=3)break
        }
        val beans=beanGroups.flatMap{it}.distinct().take(6)
        val cotton=wholeRipe(cottonBlossom,"crop.cotton",7,5)+wholeRipe(cottonBlossom,"crop.cotton",9,4)
        val pumpkin=wholeRipe(pumpkins,"crop.pumpkin",7,8)
        val soil=fields(soilField,"crop.field_empty")
        val wheat=fields(wheatField,"crop.wheat")
        val tomato=fields(tomatoField,"crop.tomato")
        val corn=fields(dense(cornHead),"crop.corn").take(8)+fields(dense(cornLeaf),"crop.corn")
        // Interleave across crop types and groups so empty fields are not starved.
        // Take one crop per distinct visible bed first, not three variants of the first bed.
        val uniqueSoil=mutableListOf<ScanBox>()
        for(b in soil)if(uniqueSoil.none{it.sameObject(b)})uniqueSoil+=b
        val fieldFirst=buildList {
            addAll(cotton.take(1));addAll(pumpkin.take(1));addAll(uniqueSoil)
            val lists=listOf(cotton.drop(1),pumpkin.drop(1),wheat,tomato,corn,soil.filter{it !in uniqueSoil})
            for(i in 0 until (lists.maxOfOrNull{it.size}?:0))for(list in lists)list.getOrNull(i)?.let{add(it)}
        }.take(40)
        // Broad color-separated components provide proposals for other known types
        // instead of forcing all first checks to start in a center-first grid.
        val regions=components(close(foreground,1)).filter { c ->
            c.w in 23..180 && c.h in 18..150 && c.area>=c.w*c.h*.23
        }.sortedByDescending { it.area }.take(32).mapNotNull { c ->
            workBox(c.x-c.w*.15,c.y-c.h*.15,c.w*1.3,c.h*1.3,ScanHint.OBJECT,frame)
        }
        val first=selected.map { it.first() }
        val secondary=selected.mapNotNull { it.getOrNull(1) }
        val menu=first.count { it.hint==ScanHint.PRODUCT }>=2
        val landmarks=buildList {
            val lists=listOf(CowPenProposals.propose(frame),OrderBoardEvidence.proposals(frame),shops,houses,barns,salads,sushi,silos+clippedSilos,ovens,sugar,popcorn,dairies,
                first.filter { it.hint!=ScanHint.PRODUCT },beans,fieldFirst)
            for(i in 0 until (lists.maxOfOrNull{it.size}?:0))
                for(list in lists)list.getOrNull(i)?.let{add(it)}
        }
        val product=first.filter{it.hint==ScanHint.PRODUCT}
        val proposals=if(menu)product+landmarks+secondary+regions
            else landmarks+product+regions+secondary
        return proposals.distinct()
    }
}
