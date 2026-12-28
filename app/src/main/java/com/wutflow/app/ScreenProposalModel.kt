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

    private data class Component(val x:Int,val y:Int,val w:Int,val h:Int,val area:Int)
    private fun components(mask:BooleanArray): List<Component> {
        val queue=IntArray(mask.size)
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
            if(tail>=30)result+=Component(l,t,r-l+1,b-t+1,tail)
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
    private fun shrink(mask:BooleanArray, radius:Int):BooleanArray {
        return BooleanArray(mask.size) { i ->
            val x=i%W;val y=i/W
            x>=radius && x<W-radius && y>=radius && y<H-radius &&
                (-radius..radius).all { dy -> (-radius..radius).all { dx -> mask[i+dy*W+dx] } }
        }
    }
    private fun close(mask:BooleanArray,radius:Int):BooleanArray {
        val expanded=BooleanArray(mask.size)
        for(i in mask.indices)if(mask[i]) {
            val x=i%W;val y=i/W
            for(yy in maxOf(0,y-radius)..minOf(H-1,y+radius))
                for(xx in maxOf(0,x-radius)..minOf(W-1,x+radius))expanded[yy*W+xx]=true
        }
        return shrink(expanded,radius)
    }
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
        return listOfNotNull(alternate,primary).distinct().filter { it.w>=frame.w*.09 && it.h>=frame.h*.13 }
    }
    fun propose(frame:HarvestFrame,weights:ProposalWeights=baseline):List<ScanBox> {
        if(frame.w<240 || frame.h<135 || frame.w.toDouble()/frame.h !in 1.4..2.4)return emptyList()
        val pixels=IntArray(W*H) { i ->
            val x=(2*(i%W)+1)*frame.w/(2*W)
            val y=(2*(i/W)+1)*frame.h/(2*H)
            frame.rgb[y*frame.w+x]
        }
        val roof=BooleanArray(pixels.size)
        val badges=BooleanArray(pixels.size)
        val blue=BooleanArray(pixels.size)
        val darkSilo=BooleanArray(pixels.size)
        val foreground=BooleanArray(pixels.size)
        for(i in pixels.indices) {
            val p=pixels[i];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
            val mx=maxOf(r,g,b);val mn=minOf(r,g,b)
            roof[i]=mx<120 && mx-mn<42
            darkSilo[i]=mx<100 && mx-mn<30
            badges[i]=pale(r,g,b)
            blue[i]=b>r+12 && b>g+3 && b<220 && r<155 && g>r-7
            foreground[i]=!(g>r+6 && g>b+8) && mx>45 && (mx-mn>18 || mx>170)
        }
        val hits=mutableListOf<Pair<Double,List<ScanBox>>>()
        fun evaluate(c:Component,hint:ScanHint,erosion:Int=0) {
            var (x,y,w,h,area)=c
            val ratio=w.toDouble()/h
            val coverage=area.toDouble()/(w*h)
            val coop=hint==ScanHint.COOP
            if(coop) {
                if(w !in 12..82 || h !in 9..61 || ratio !in .75..3.2 || coverage<.30)return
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
        components(roof).forEach { evaluate(it,ScanHint.COOP) }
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
        val ovens=components(close(blue,2)).flatMap { c ->
            if(c.w !in 14..42 || c.h !in 10..32 || c.area<50)emptyList()
            else bakeryCandidates(c.x,c.y,c.w,frame)
        }.take(24)
        // The silo's charcoal oval roof can touch the dark barn in a looser mask.
        // A stricter roof component and red vertical body below it localize the entire silo.
        val silos=components(darkSilo).mapNotNull { c ->
            if(c.w !in 34..105 || c.h !in 16..65 || c.w.toDouble()/c.h !in 1.2..3.2 || c.area<c.w*c.h*.20)return@mapNotNull null
            val bottom=minOf(H,c.y+c.h+(c.w*1.05).toInt())
            var red=0;var total=0
            for(y in c.y+c.h until bottom)for(x in c.x until c.x+c.w) {
                val p=pixels[y*W+x];val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                total++;if(r>110 && r>g*1.45 && r>b*1.35)red++
            }
            if(total==0 || red<total*.18)return@mapNotNull null
            workBox(c.x-c.w*.08,c.y-c.w*.08,c.w*1.16,c.w*1.88,ScanHint.SILO,frame)
        }.take(12)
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
        val proposals=if(menu)first.filter { it.hint==ScanHint.PRODUCT }+
            first.filter { it.hint!=ScanHint.PRODUCT }+silos+ovens+secondary+regions
            else silos+ovens+first+regions+secondary
        return proposals.distinct()
    }
}
