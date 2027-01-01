package com.wutflow.app.block

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** High-detail grayscale lattice proposal for calibration only. Never supplies
 * action authority or recognizes the contents of a board. */
internal object WbGridProposal {
    private data class Box(val x0:Int,val y0:Int,val x1:Int,val y1:Int){
        val width get()=x1-x0
        val height get()=y1-y0
        fun overlaps(other:Box):Double{
            val a=max(0,min(x1,other.x1)-max(x0,other.x0))*max(0,min(y1,other.y1)-max(y0,other.y0))
            return a.toDouble()/(width*height+other.width*other.height-a).coerceAtLeast(1)
        }
    }
    private data class Scored(val box:Box,val score:Double)
    fun find(w:Int,h:Int,gray:IntArray):WbBoardProposal.Candidate? {
        if(w !in 160..768 || h !in 160..768 || gray.size!=w*h || gray.any{it !in 0..255})return null
        val histogram=IntArray(256)
        gray.forEach{histogram[it]++}
        if(gray.maxOrNull()!!-gray.minOrNull()!!<10)return null
        val thresholds=linkedSetOf<Int>()
        for(q in doubleArrayOf(.10,.18,.25,.32,.40,.48,.56,.65,.75,.86,.93)){
            val target=(gray.size*q).roundToInt();var total=0
            for(i in histogram.indices){total+=histogram[i];if(total>=target){thresholds+=i;break}}
        }
        val short=min(w,h)
        val minPixels=(short*short*.065).toInt().coerceAtLeast(20)
        val seenBoxes=hashSetOf<Box>()
        val ranked=ArrayList<Scored>()
        val visited=IntArray(gray.size)
        val queue=IntArray(gray.size)
        var epoch=0
        for(t in thresholds)for(high in listOf(false,true)){
            epoch++
            for(seed in gray.indices){
                if(visited[seed]==epoch)continue
                visited[seed]=epoch
                if(if(high)gray[seed]<t else gray[seed]>t)continue
                var start=0;var end=1;queue[0]=seed
                var minX=w;var minY=h;var maxX=0;var maxY=0
                while(start<end){
                    val index=queue[start++];val x=index%w;val y=index/w
                    minX=min(minX,x);maxX=max(maxX,x);minY=min(minY,y);maxY=max(maxY,y)
                    fun visit(pos:Int){
                        if(visited[pos]==epoch)return
                        visited[pos]=epoch
                        if(if(high)gray[pos]>=t else gray[pos]<=t)queue[end++]=pos
                    }
                    if(x>0)visit(index-1);if(x+1<w)visit(index+1)
                    if(y>0)visit(index-w);if(y+1<h)visit(index+w)
                }
                if(end<minPixels)continue
                val b=Box(minX,minY,maxX+1,maxY+1)
                if(min(b.width,b.height)<short*.35 || max(b.width,b.height)>short*.99 ||
                    b.width.toDouble()/b.height !in .91..1.10 || end.toDouble()/(b.width*b.height)<.26 || !seenBoxes.add(b))continue
                val score=quality(w,gray,b)?:continue
                ranked+=Scored(b,score)
            }
        }
        val sorted=ranked.sortedByDescending{it.score}
        val winner=sorted.firstOrNull()?:return null
        if(sorted.drop(1).any{it.box.overlaps(winner.box)<.72 && it.score>=winner.score*.85})return null
        val b=winner.box
        return WbBoardProposal.Candidate(WbRect(b.x0.toDouble()/w,b.y0.toDouble()/h,b.x1.toDouble()/w,b.y1.toDouble()/h),winner.score)
    }

    private fun quality(w:Int,p:IntArray,b:Box):Double?{
        if(min(b.width,b.height)<96)return null
        fun axis(vertical:Boolean):Pair<Int,Double>?{
            val n=if(vertical)b.width else b.height
            val m=if(vertical)b.height else b.width
            val step=n/8.0
            if(step<12)return null
            val d=max(2,(.18*step).roundToInt());val tol=max(1,(.08*step).roundToInt())
            val samples=DoubleArray(m)
            fun contrast(j:Int):Double{
                if(j-d<0||j+d>=n)return 0.0
                for(i in 0 until m){
                    fun pixel(k:Int)=if(vertical)p[(b.y0+i)*w+b.x0+k] else p[(b.y0+k)*w+b.x0+i]
                    samples[i]=(pixel(j-d)+pixel(j+d))*.5-pixel(j)
                }
                samples.sort()
                return if(m%2==0)(samples[m/2-1]+samples[m/2])*.5 else samples[m/2]
            }
            val local=DoubleArray(7)
            var positive=0;var negative=0
            for(i in 1..7){
                val pos=(i*step).roundToInt()
                var pk=0.0
                for(j in pos-tol..pos+tol){
                    val v=contrast(j)
                    if(abs(v)>abs(pk))pk=v
                }
                val off=max(abs(contrast((pos-.30*step).roundToInt())),abs(contrast((pos+.30*step).roundToInt())))
                if(abs(pk)>=max(2.2,off+1.35)){
                    if(pk>0)positive++ else if(pk<0)negative++
                }
                local[i-1]=min(25.0,abs(pk)-off)
            }
            val consistent=max(positive,negative)
            if(consistent<5)return null
            local.sort()
            return consistent to local[3]
        }
        val v=axis(true)?:return null;val h=axis(false)?:return null
        return min(v.first,h.first)*3+v.second+h.second-abs(b.width.toDouble()/b.height-1)*50
    }
}

/** Advisory-only optimization: compare all grayscale pixels of the freshly
 * captured frame. Reuse only a successful grid proposal for an exactly
 * identical frame (never similarity, timestamps or an old board state).
 * Occupancy, tray, foreground and ghost position are independently re-read. */
internal class WbAssistGridCache(private val probe:(Int,Int,IntArray)->WbBoardProposal.Candidate?=WbGridProposal::find){
    private var width=0;private var height=0;private var pixels:IntArray?=null
    private var candidate:WbBoardProposal.Candidate?=null
    fun reset(){pixels=null;candidate=null;width=0;height=0}
    fun find(w:Int,h:Int,gray:IntArray):WbBoardProposal.Candidate?{
        val old=pixels
        if(w==width&&h==height&&candidate!=null&&old!=null&&old.contentEquals(gray))return candidate
        val next=probe(w,h,gray)
        if(next==null){reset();return null}
        width=w;height=h;pixels=gray.copyOf();candidate=next;return next
    }
}
