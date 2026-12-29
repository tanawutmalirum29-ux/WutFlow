package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A cow pen is an isometric fenced footprint, not a generic visual tile.
 * Find its individual yellow-feed/grey trough, then propose the surrounding
 * pen. Neighbouring troughs corroborate zoom, even when pens share fences.
 * These are read-only search regions; the image model still verifies each pen.
 */
internal object CowPenProposals {
    private const val W = 640
    private const val H = 360
    private data class Anchor(val x:Int,val y:Int,val w:Int,val h:Int,val quality:Double) {
        val cx get()=x+w*.5
        val cy get()=y+h*.5
    }
    private val feed = listOf(8 to 2,9 to 2,6 to 3,7 to 3,4 to 4,5 to 4,3 to 5)
    private val rim = listOf(10 to 4,9 to 5,2 to 7,3 to 7,2 to 6,4 to 8)
    private val shade = listOf(9 to 0,10 to 0,6 to 1,4 to 2,2 to 4)
    fun propose(frame:HarvestFrame):List<ScanBox> {
        if(frame.w<240 || frame.h<135 || frame.w.toDouble()/frame.h !in 1.4..2.4)return emptyList()
        val gold=BooleanArray(W*H);val grey=BooleanArray(W*H);val dark=BooleanArray(W*H)
        for(i in gold.indices){
            val p=frame.rgb[((2*(i/W)+1)*frame.h/(2*H))*frame.w+(2*(i%W)+1)*frame.w/(2*W)]
            val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
            val chroma=maxOf(r,g,b)-minOf(r,g,b)
            gold[i]=r>=148 && g>=100 && r>=g && g-b>=48 && r-g<=90
            grey[i]=chroma<=30 && r in 75..215
            dark[i]=chroma<=45 && r in 43..129
        }
        val candidates=mutableListOf<Anchor>()
        for(w in 12..48 step 2){
            val h=(w*.73).roundToInt()
            fun offsets(points:List<Pair<Int,Int>>)=points.map{(x,y)->((y+.5)*h/9).toInt()*W+((x+.5)*w/12).toInt()}.toIntArray()
            val f=offsets(feed);val r=offsets(rim);val d=offsets(shade)
            for(y in 0..H-h step 2)for(x in 0..W-w step 2){
                val at=y*W+x
                if(!gold[at+f[0]] || !gold[at+f[2]])continue
                val a=f.count{gold[at+it]};if(a<6)continue
                val b=r.count{grey[at+it]};if(b<4)continue
                val c=d.count{dark[at+it]};if(c<1)continue
                val score=a+b+c*.4
                if(score>=12.8)candidates+=Anchor(x,y,w,h,score)
            }
        }
        val anchors=mutableListOf<Anchor>()
        for(a in candidates.sortedByDescending{it.quality}){
            if(anchors.none{abs(it.cx-a.cx)<maxOf(it.w,a.w)*.55 && abs(it.cy-a.cy)<maxOf(it.h,a.h)*.6})anchors+=a
            if(anchors.size>=12)break
        }
        // The three pens form a left/middle/right chevron in the fixed layout.
        // Pairs estimate scale without relying on any one partially covered trough.
        fun pairScale(a:Anchor,b:Anchor):Double?{
            val left=if(a.cx<b.cx)a else b;val right=if(a.cx<b.cx)b else a
            val dx=right.cx-left.cx;val dy=right.cy-left.cy
            return listOf(1.18 to .60,1.17 to -.57,2.35 to .04).mapNotNull{(rx,ry)->
                val s=dx/rx
                s.takeIf{it in 30.0..145.0 && abs(dy-ry*s)<s*.16 &&
                    left.w/s in .22.. .44 && right.w/s in .22.. .44}
            }.minByOrNull{abs(it-(a.w+b.w)/.68)}
        }
        return anchors.mapNotNull{a->
            val scales=anchors.filter{it!==a}.mapNotNull{pairScale(a,it)}.sorted()
            // A single visible trough can still seed recognition; an independent
            // neighbour gives a more accurate estimate than width alone.
            val s=if(scales.isNotEmpty())scales[scales.size/2] else a.w/.34
            val x=a.cx+.39*s;val y=a.cy+.25*s
            val l=(x-1.24*s).coerceAtLeast(0.0);val t=(y-.73*s).coerceAtLeast(0.0)
            val rr=(x+1.24*s).coerceAtMost(W.toDouble());val bb=(y+.73*s).coerceAtMost(H.toDouble())
            val left=(l*frame.w/W).roundToInt();val top=(t*frame.h/H).roundToInt()
            val right=(rr*frame.w/W).roundToInt();val bottom=(bb*frame.h/H).roundToInt()
            ScanBox(left,top,right-left,bottom-top,ScanHint.COW,"animal.cow").takeIf{
                it.fits(frame.w,frame.h) && (rr-l)*(bb-t)>=2.48*1.46*s*s*.52
            }
        }.distinct()
    }
}
