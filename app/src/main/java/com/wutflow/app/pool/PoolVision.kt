package com.wutflow.app.pool

import kotlin.math.*

internal class Pixels(val w: Int, val h: Int, val rgb: IntArray) {
    init { require(w > 0 && h > 0 && rgb.size == w*h) }
    operator fun get(x: Int, y: Int) = rgb[y*w+x] and 0xffffff
}
internal data class Bounds(val l: Int, val t: Int, val r: Int, val b: Int) {
    val w get() = r-l
    val h get() = b-t
    fun point(x: Double, y: Double) = V(2*(x-l)/w,(y-t)/h)
}
internal data class Reading(val number: Int?, val center: V, val radius: Double, val confidence: Double,
                            val darkDisk:Boolean=false, val tint:Int?=null, val remembered:Boolean=false) {
    // Paint only. A colour match never establishes a number, group or legal target.
    val displayNumber get()=number?.takeIf { confidence>=.74 } ?: tint
}
internal data class Indicators(
    val cueAngle: Double? = null, val aimAngle: Double? = null, val contact: V? = null,
    val power: Double? = null, val spin: V? = null, val meter: Bounds? = null,
    val pull: Double? = null, val guide:WhiteContact? = null,
    val verifiedPower:Double? = null, val placing:Boolean=false, val spinButton:V?=null,
    val prohibited:V?=null,val aimOnly:Boolean=false
)
/** Observed ghost ring and separate game-painted exit directions. Index
 * belongs to this exact frame and is never a ball-number prediction. */
internal data class WhiteContact(val target:Int,val centre:V,val cueExit:V?,val objectExit:V?)
internal data class Detection(
    val table: Bounds, val pockets: List<V>, val balls: List<Reading>, val ui: Indicators,
    val surround:PoolSurround=PoolSurround(),val positionsOnly:Boolean=false
) {
    val known get() = balls.mapNotNull { b -> b.number?.let { Ball(it,b.center,b.radius) } }
    val confidence = balls.minOfOrNull { it.confidence } ?: 0.0
    // A rail estimate is only a cross-check, never a source of pot labels.
    val countConflict get() = surround.tray?.let { it+balls.size!=16 }==true
    // A dense rack can collapse into a few outlines. Do not calculate
    // through missing blockers when the independently visible tray disagrees.
    val missingBlockers get() = !positionsOnly && surround.tray?.let { it+balls.size<=14 }==true
    // Small optical errors amplify across a touching pack. Show the
    // incoming ray and wait for actual movement before drawing the spread.
    val packed get() = balls.size==16 && balls.count { it.center.x in 1.44..1.78 &&
        it.center.y in .34.. .66 }==15 && (positionsOnly || surround.tray==0)
    val ready get() = (positionsOnly || !countConflict) && pockets.size == 6 && confidence >= .74 && known.size == balls.size &&
        known.map { it.id }.distinct().size == balls.size
}

/** Small CPU colour/shape classifier. No UI coordinate is returned from a
 * template alone. Each search window needs contrast and measured support. */
internal object PoolVision {
    private fun red(c: Int) = c shr 16 and 255
    private fun green(c: Int) = c shr 8 and 255
    private fun blue(c: Int) = c and 255
    private fun distance(a: Int,b: Int) =
        abs(red(a)-red(b))+abs(green(a)-green(b))+abs(blue(a)-blue(b))
    private fun high(c: Int) = maxOf(red(c),green(c),blue(c))
    private fun low(c: Int) = minOf(red(c),green(c),blue(c))
    private fun white(c: Int) = low(c)>166 && high(c)-low(c)<64
    private fun dark(c: Int) = high(c)<66
    // Prototypes represent colour families, including the regulation stripe pair.
    private val palette = intArrayOf(0xffffff,0xf5d12a,0x264fb8,0xd52c37,0x7e379a,
        0xf48220,0x239455,0x822e28,0x202028)

    // Lighting across blue cloth changes both brightness and saturation.
    // A blue ball has far less green relative to the blue-red interval.
    private fun blueCloth(c: Int): Boolean {
        val b=c and 255
        val r=c ushr 16 and 255
        val g=c ushr 8 and 255
        return b>=94 && b-r>=48 && g<=b+6 && g*100>=b*57+r*43
    }

    // Hue on a circular scale of 360 degrees. Learn it afresh on each
    // frame so brightness gradients and a change of skin do not require a
    // saved table rectangle. Keep the calibrated blue-cloth predicate.
    private fun hue(c:Int):Int {
        val r=red(c)
        val g=green(c)
        val b=blue(c)
        val top=maxOf(r,g,b)
        val span=top-minOf(r,g,b)
        if (span<32 || top<52) return -1
        return when (top) {
            r -> (360+60*(g-b)/span)%360
            g -> 120+60*(b-r)/span
            else -> 240+60*(r-g)/span
        }
    }

    private const val CHARCOAL=360 // low saturation, no hue
    private fun charcoal(c:Int)=high(c)<=82 && high(c)-low(c)<=16

    internal class Cloth(private val tone:Int=-1) {
        val neutral get()=tone==CHARCOAL
        val blue get()=tone<0
        val blueFamily get()=blue || tone in 195..225
        // Paint hints only. The circular red band straddles hue zero.
        val similarTint get()=when {
            blueFamily -> 2
            tone in 340..359 || tone in 0..18 -> 3
            tone in 110..165 -> 6
            else -> null
        }
        fun matches(c:Int):Boolean {
            if (blue) return blueCloth(c)
            if (neutral) return charcoal(c)
            val h=hue(c)
            if (h<0) return false
            val d=abs(h-tone)
            return min(d,360-d)<=9
        }
    }

    private fun clothTone(f:Pixels):Int? {
        val bins=IntArray(360)
        var grey=0
        var total=0
        for (y in f.h/3 until f.h*4/5 step 4) for (x in f.w/4 until f.w*3/4 step 4) {
            val c=f[x,y]
            val h=hue(c)
            if (h>=0) bins[h]++ else if (charcoal(c) && high(c)>5) grey++
            total++
        }
        val centre=bins.indices.maxBy { bins[it] }
        var count=0
        var sum=0
        for (d in -9..9) {
            val n=bins[(centre+d+360)%360]
            count+=n
            sum+=d*n
        }
        if (count<total/3) return CHARCOAL.takeIf { grey*5>=total*3 }
        return (centre+360+(sum.toDouble()/count).roundToInt())%360
    }

    // A projected cyan line can cross a moving ivory disk. Compressed
    // edges of that line resemble the cloth. Bridge only a narrow gap
    // supported by white pixels on opposite sides in the current frame.
    private fun cyan(c:Int)=green(c)>=210 && abs(green(c)-blue(c))<=18 &&
        blue(c)-red(c)>45 && red(c)>=85

    // The translucent ball-in-hand halo is itself pale blue. It must
    // never provide both the gap and the evidence that closes it.
    private fun neutral(c:Int)=white(c) && blue(c)-red(c)<=32
    internal fun overWhite(f:Pixels,j:Int,step:Int)=
        (neutral(f.rgb[j-step]) || neutral(f.rgb[j-2*step])) &&
        (neutral(f.rgb[j+step]) || neutral(f.rgb[j+2*step]))

    // If a cushion has the same hue as the cloth, find its inner seam. Only
    // adjust opposite edges with consistent measured dark transitions.
    private fun inside(f: Pixels, outer: Bounds,cloth:Cloth): Bounds {
        // Compression can split the projection at the seam and leave one
        // edge *inside* the felt. Search on both sides of the initial edge.
        fun seam(horizontal:Boolean,reverse:Boolean):Int? {
            val along=if (horizontal) outer.w else outer.h
            val start=if (horizontal) outer.t else outer.l
            val end=if (horizontal) outer.b else outer.r
            val dir=if (reverse) -1 else 1
            val edge=if (reverse) end else start
            val limit=if (horizontal) f.h else f.w
            fun pixel(i:Int,d:Int)=if (horizontal) f[outer.l+i,edge+d*dir] else f[edge+d*dir,outer.t+i]
            var best:Int?=null
            var bestScore=0
            // A row of balls against one rail can end the felt band a
            // full diameter early. Require the same votes on both sides.
            // A near-vertical guide next to the cushion can split the
            // column band. Look farther out only on an abnormally narrow
            // projection. Still require two real seams with 15 votes each.
            val normal=-outer.h/10
            val reach=if (!horizontal && outer.h>=190 && outer.w<outer.h*1.94) outer.h/6 else -normal
            for (d in outer.h/14 downTo -reach) {
                if (d<normal && best!=null && best>=normal) break
                if (edge+d*dir !in 1 until limit-1) continue
                var votes=0
                var score=0
                for (j in 0 until 40) {
                    val i=along*(j+5)/50
                    val a=pixel(i,d-1)
                    val b=pixel(i,d+1)
                    // A gold trim can be brighter than the seam. For a
                    // coloured cushion require the same hue on its outside
                    // band, then allow either light or dark felt inside.
                    val drop=if (cloth.blue) {
                        // A long white aiming line parallel to a cushion can
                        // have more contrast than the actual blue seam.
                        // Reject both the white core and the leading
                        // dark border immediately followed by that core.
                        if (white(a) || high(b)<105 && edge+(d+4)*dir in 0 until limit &&
                            (white(pixel(i,d+3)) || white(pixel(i,d+4)))) continue
                        green(a)+blue(a)-green(b)-blue(b)
                    } else {
                        if (edge+(d-4)*dir !in 0 until limit || !cloth.matches(pixel(i,d-4))) continue
                        abs(high(a)-high(b))*3
                    }
                    if (drop>48) { votes++; score+=drop }
                }
                if (votes>=15 && score>=bestScore) { best=d; bestScore=score }
            }
            return best
        }
        val l=seam(false,false); val r=seam(false,true)
        val t=seam(true,false); val b=seam(true,true)
        val sides=l!=null && r!=null
        val ends=t!=null && b!=null
        return Bounds(outer.l+if (sides) l else 0, outer.t+if (ends) t else 0,
            outer.r-if (sides) r else 0,outer.b-if (ends) b else 0)
    }

    // A grey playfield and its pockets can both be almost black. Measure
    // long, inward-facing steps on all four cushions, independently of
    // the felt projection (a prize target can split it down the middle).
    private fun neutralSeams(f:Pixels):Bounds? {
        val step=max(1,f.h/480)
        fun edge(horizontal:Boolean,dir:Int):Int? {
            val limit=if (horizontal) f.h else f.w
            val along=if (horizontal) f.w else f.h
            val span=if (horizontal) 10..40 else 16..41
            val search=if (dir>0) limit/12 until limit*2/5 else limit-limit/26 downTo limit*3/5
            var best:Int?=null
            var support=span.count()*2/3
            for (at in search) {
                if (at-4*step<0 || at+4*step>=limit) continue
                var votes=0
                for (j in span) {
                    val i=j*along/50
                    fun value(k:Int)=high(if (horizontal) f[i,at+k*dir*step] else f[at+k*dir*step,i])
                    if (value(-1)>67 && value(1)<35 && value(4)<42 && value(-4)<125) votes++
                }
                if (votes>=support) { best=at; support=votes }
            }
            return best
        }
        return Bounds(edge(false,1) ?: return null,edge(true,1) ?: return null,
            edge(false,-1) ?: return null,edge(true,-1) ?: return null)
    }

    // Segment each mouth independently. A dark rail, margin or nearby eight
    // ball must not pull the centre towards the edge of the search area.
    private fun pocket(f: Pixels,x: Int,y: Int,h: Int,work:Scratch?=null,threshold:Int=48): V? {
        val reach=(h*.115).roundToInt()
        val l=max(0,x-reach)
        val t=max(0,y-reach)
        val w=min(f.w,x+reach+1)-l
        val height=min(f.h,y+reach+1)-t
        val mask=work?.wellMask(w*height) ?: BooleanArray(w*height)
        for (j in 0 until height) {
            val row=(t+j)*f.w+l
            for (i in 0 until w) mask[j*w+i]=high(f.rgb[row+i])<threshold
        }
        val queue=work?.wellQueue(mask.size) ?: IntArray(mask.size)
        var best: V?=null
        var bestArea=0
        for (seed in mask.indices) {
            if (!mask[seed]) continue
            var n=0
            fun visit(i:Int) { if (mask[i]) { mask[i]=false; queue[n++]=i } }
            visit(seed)
            var sx=0L
            var sy=0L
            var idx=0
            var left=w
            var right=0
            var top=height
            var bottom=0
            while (idx<n) {
                val i=queue[idx++]
                val u=i%w
                val v=i/w
                sx+=u
                sy+=v
                left=min(left,u); right=max(right,u)
                top=min(top,v); bottom=max(bottom,v)
                if (u>0) visit(i-1)
                if (u+1<w) visit(i+1)
                if (v>0) visit(i-w)
                if (v+1<height) visit(i+w)
            }
            val dx=right-left+1
            val dy=bottom-top+1
            if (n<=bestArea || n !in (h*h*.0016).toInt()..(h*h*.015).toInt() ||
                n<dx*dy*.53 || min(dx,dy)<max(dx,dy)*.56) continue
            val cx=l+sx.toDouble()/n
            val cy=t+sy.toDouble()/n
            if (abs(cx-x)>.085*h || abs(cy-y)>.085*h ||
                !dark(f[cx.roundToInt(),cy.roundToInt()])) continue
            val radius=sqrt(n/PI)*.67
            val support=(0 until 16).count {
                val i=(cx+cos(it*PI/8)*radius).roundToInt()
                val j=(cy+sin(it*PI/8)*radius).roundToInt()
                i in 0 until f.w && j in 0 until f.h && dark(f[i,j])
            }
            if (support>=13) { bestArea=n; best=V(cx,cy) }
        }
        return best
    }

    /** The red lip and a white guide can split the dark component. Seek
     * a large dark core bounded by a lighter exterior. Never fill in a
     * pocket just because a symmetric table would have one there. */
    private fun shadow(f:Pixels,x:Int,y:Int,h:Int,horizontal:Int,vertical:Int):V? {
        var best=0
        var point:V?=null
        val step=max(1,h/100)
        for (dx in (if (horizontal==0) -2..2 else -1..5)) for (dy in -1..6) {
            val cx=x+dx*step*(if (horizontal==0) 1 else horizontal)
            val cy=y+dy*step*vertical
            if (cx !in 0 until f.w || cy !in 0 until f.h || !dark(f[cx,cy])) continue
            val radius=h*(if (horizontal==0) .044 else .051)
            var core=0
            var edge=0
            var black=0
            var relief=0
            for (k in 0 until 24) {
                val unit=degrees[k*15]
                val ux=radius*unit.x
                val uy=radius*unit.y
                fun at(t:Double):Int? {
                    val i=(cx+ux*t).roundToInt()
                    val j=(cy+uy*t).roundToInt()
                    return if (i in 0 until f.w && j in 0 until f.h) high(f[i,j]) else null
                }
                val c=at(.78) ?: continue
                if (c<88) core++
                if ((at(.46) ?: 255)<41) black++
                val exterior=at(1.42) ?: 0
                if (c<88 && exterior>max(95,c+45)) edge++
                if (c<88 && exterior>c+25) relief++
            }
            // On dark cushions the outside lip can itself be
            // dark. Demand a nearly complete black disk and relative
            // contrast around it, only behind both corner seams.
            val deep=horizontal!=0 && dx>=1 && dy>=1 &&
                core>=22 && black>=21 && relief>=15 && edge>=4
            val score=if (deep) core+black+relief+edge else core+black+edge*2-abs(dx)-abs(dy)
            if ((deep || core>=17 && black>=13 && edge>=9) && score>best) {
                best=score
                point=V(cx.toDouble(),cy.toDouble())
            }
        }
        return point
    }

    // The end-of-round dialog animates from a tiny panel over live felt.
    // Look for paired warm/green controls beneath the same broad dark field,
    // at multiple sizes. A single green object or a dark pocket is insufficient.
    private fun resultPanel(f:Pixels):Boolean {
        val mid=f.w/2
        var span=max(8,f.h/70)
        while (span<min(mid/2,f.h/2)) {
            val step=max(1,span/7)
            for (y in max(f.h/3,span*5/4)..f.h*5/6 step step) {
                if (!dark(f[mid,y-span/2])) continue
                var buttons=0
                var background=0
                for (k in 0 until 12) {
                    val dx=span*(k+3)/9
                    val a=f[mid-dx,y]
                    val b=f[mid+dx,y]
                    if (red(a)>150 && red(a)>blue(a)+85 && green(a)>blue(a)+25 &&
                        green(b)>105 && green(b)>max(red(b),blue(b))+50) buttons++
                    for (j in 2..4) {
                        val top=y-span*j/4
                        if (dark(f[mid-dx,top]) && dark(f[mid+dx,top])) background++
                    }
                }
                if (buttons>=6 && background>=24) return true
            }
            span+=max(1,span/4)
        }
        return false
    }

    fun detect(f:Pixels):Detection?=detect(f,FrameAudit())
    // One workspace per capture session. No shared pixels or cross-game state.
    class Scratch(val layout:PoolTableLock?=null) {
        val still=layout?.let { StillBands() }
        // Offline replay opts in. Android pays no timer cost by default.
        var profile:LongArray?=null
        fun mark(stage:Int) { profile?.let { it[stage]=System.nanoTime() } }
        private var distances=IntArray(0)
        private var mask=BooleanArray(0)
        private var queue=IntArray(0)
        fun wellMask(n:Int):BooleanArray {
            if(mask.size!=n)mask=BooleanArray(n)
            return mask // pocket() overwrites every cell before the flood fill
        }
        fun wellQueue(n:Int):IntArray {
            if(queue.size<n)queue=IntArray(n)
            return queue
        }
        var foreground=IntArray(0)
            private set
        fun clear(size:Int):IntArray {
            if (distances.size!=size) {
                distances=IntArray(size)
                foreground=IntArray(size/4)
            } else distances.fill(0)
            return distances
        }
    }
    internal data class TableEvidence(val box:Bounds,val holes:List<V>,val surface:Cloth,
        val pale:Boolean,val glossySeam:Boolean)

    /** While the left control is present, skip empty felt in the expensive
     * distance transform. Sample a grid finer than the smallest disk core
     * on every image, including areas where there was no ball before. Leave
     * room around every hit for the full rim. Blue paint, jaws and guide
     * detection retain their independent searches across the whole cloth. */
    internal class StillBands {
        var left=IntArray(0)
            private set
        var right=IntArray(0)
            private set
        fun measure(f:Pixels,box:Bounds,surface:Cloth) {
            val h=box.h
            val w=box.w
            if (left.size!=h) {
                left=IntArray(h)
                right=IntArray(h)
            }
            left.fill(w)
            right.fill(0)
            val step=max(2,h/90)
            val pad=max(3*step,(h*.04).roundToInt())
            for (y in step until h step step) {
                val row=(box.t+y)*f.w+box.l
                var first=w
                var last=0
                for (x in step until w step step) {
                    val c=f.rgb[row+x]
                    if (surface.matches(c) && !cyan(c)) continue
                    first=min(first,x)
                    last=x
                }
                if (last==0) continue
                val start=max(1,first-pad)
                val end=min(w-1,last+pad+1)
                for (j in max(1,y-pad)..min(h-2,y+pad)) {
                    left[j]=min(left[j],start)
                    right[j]=max(right[j],end)
                }
            }
        }
    }
    private fun findTable(f:Pixels,audit:FrameAudit,scratch:Scratch?=null):TableEvidence? {
        fun reject(issue:FrameIssue):TableEvidence? { audit.reject(issue); return null }
        if (f.w<200 || f.h<100 || f.w>4096 || f.h>4096) return reject(FrameIssue.SIZE)
        if (resultPanel(f)) return reject(FrameIssue.OVERLAY)
        val hist = IntArray(4096)
        var most = 0
        var cloth = 0
        var neutral=0
        for (y in f.h/5 until f.h*4/5 step 3) for (x in f.w/6 until f.w*5/6 step 3) {
            val c = f[x,y]
            if (low(c)>165 && high(c)-low(c)<33) neutral++
            if (high(c)-low(c)<39 || high(c)<75) continue
            val key = (red(c) shr 4)*256+(green(c) shr 4)*16+(blue(c) shr 4)
            if (++hist[key]>most) { most=hist[key]; cloth=c }
        }
        val pale=neutral>f.w*f.h/34
        val surface=if (pale || blueCloth(cloth) && most>=f.w*f.h/1400) Cloth()
            else Cloth(clothTone(f) ?: return reject(FrameIssue.CLOTH))
        fun isFelt(c:Int)=if (pale) low(c)>128 && high(c)-low(c)<42 && blue(c)>=red(c)
            else surface.matches(c)
        audit.felt=::isFelt
        fun felt(x:Int,y:Int)=isFelt(f[x,y])
        val greyBox=if (surface.neutral) neutralSeams(f) ?: return reject(FrameIssue.BOUNDS) else null
        val outer=greyBox ?: run {
            val rows = IntArray(f.h)
            val cols = IntArray(f.w)
            for (y in 0 until f.h step 2) for (x in 0 until f.w step 2) {
                if (felt(x,y)) { rows[y]++; cols[x]++ }
            }
            // A thin guide or cue can break the felt projection across the
            // entire table. Bridge only a short internal break, never extend a
            // band into the player groups. Seams and mouths are checked below.
            fun band(counts:IntArray):IntRange? {
                val cut=counts.maxOrNull()!!*.55
                val gap=max(4,f.h/48)
                var begin=-1
                var end=-1
                var best=IntRange.EMPTY
                for (i in counts.indices step 2) {
                    if (counts[i]<=cut) continue
                    if (begin<0 || i-end>gap) begin=i
                    end=i+2
                    if (end-begin>best.last-best.first+1) best=begin until end
                }
                return best.takeUnless { it.isEmpty() }
            }
            val xs = band(cols) ?: return reject(FrameIssue.BOUNDS)
            val ys = band(rows) ?: return reject(FrameIssue.BOUNDS)
            Bounds(xs.first,ys.first,min(f.w-1,xs.last),min(f.h-1,ys.last))
        }
        audit.box=outer
        if (outer.h < 95 || outer.w < f.w*.44) return reject(FrameIssue.SHAPE)
        val seam=greyBox ?: inside(f,outer,surface)
        // Projection bands are inclusive. On small tables a single pixel
        // of width error is already a large fraction of the ball radius.
        val box=if (seam==outer && outer.h<190 && outer.r+1<f.w && outer.b+1<f.h)
            outer.copy(r=outer.r+1,b=outer.b+1) else seam
        val h = box.h
        audit.box=box
        if (h<95 || box.w.toDouble()/h !in 1.76..2.24 || box.w < f.w*.44) return reject(FrameIssue.SHAPE)
        scratch?.mark(0)
        val holes=mutableListOf<V>()
        for ((row,y) in listOf(box.t,box.b).withIndex()) {
            for ((column,x) in listOf(box.l,(box.l+box.r)/2,box.r).withIndex()) {
                val centre=if (surface.neutral) pocket(f,x,y,h,scratch,threshold=8)
                    else pocket(f,x,y,h,scratch) ?: if (!pale) shadow(f,x,y,h,column-1,2*row-1) else null
                if (centre!=null) {
                    audit.mask=audit.mask or (1 shl (row*3+column))
                    holes+=box.point(centre.x,centre.y)
                }
            }
        }
        if (holes.size<4 || surface.neutral && PoolMouths.read(holes)?.recessed!=true) return reject(FrameIssue.POCKETS)
        scratch?.mark(1)
        return TableEvidence(box,holes,surface,pale,seam!=outer || surface.neutral)
    }

    /** Privacy reads the table geometry from this exact frame, never from
     * tracking memory or a previous AI sample. No ball identification work. */
    fun recordingTable(f:Pixels):Bounds? {
        val audit=FrameAudit()
        val table=findTable(f,audit)
        fun valid(b:Bounds)=b.h>=f.h*.45 && b.w>=f.w*.53 &&
            b.t>=b.h*.20 && b.t<=b.h*.50 && b.b<f.h &&
            b.l in (f.w*.04).roundToInt()..(f.w*.22).roundToInt() &&
            b.r in (f.w*.78).roundToInt()..(f.w*.96).roundToInt()
        fun strongCloth(b:Bounds,felt:(Int)->Boolean):Boolean {
            var cloth=0;var samples=0
            val quadrants=IntArray(4);val totals=IntArray(4)
            for(y in 2..8)for(x in 1..19) {
                val px=b.l+b.w*x/20;val py=b.t+b.h*y/10
                val q=(if(x<=10)0 else 1)+(if(y<=5)0 else 2)
                if(felt(f[px,py])){cloth++;quadrants[q]++}
                samples++;totals[q]++
            }
            return cloth*100>=samples*65 && quadrants.indices.all{quadrants[it]*100>=totals[it]*50}
        }
        if(audit.mask==63 && table!=null && valid(table.box) &&
            strongCloth(table.box,audit.felt))return table.box
        // A large floating status panel or dense ball rack can split the
        // felt projection. Independently look for all six real mouth cores
        // in the full-screen WP layout, with a matching 2:1 cloth interior.
        // Coordinates are just search origins: every mouth must be observed.
        if(audit.issue==FrameIssue.OVERLAY || audit.issue==FrameIssue.SIZE ||
            f.w.toDouble()/f.h !in 1.65..1.95)return null
        val h=(f.h*.70).roundToInt()
        val originX=listOf(.106,.5,.894).map{(f.w*it).roundToInt()}
        val originY=listOf(.217,.933).map{(f.h*it).roundToInt()}
        val mouths=ArrayList<V>(6)
        for((row,y) in originY.withIndex())for((column,x) in originX.withIndex()){
            val found=pocket(f,x,y,h) ?: shadow(f,x,y,h,column-1,row*2-1) ?: return null
            mouths+=found
        }
        if(mouths.distinct().size!=6)return null
        val top=mouths.take(3)
        val bottom=mouths.drop(3)
        if(top.maxOf{it.y}-top.minOf{it.y}>h*.058 ||
            bottom.maxOf{it.y}-bottom.minOf{it.y}>h*.058 ||
            top.zip(bottom).any{(a,b)->abs(a.x-b.x)>h*.05})return null
        val l=((top.first().x+bottom.first().x)/2).roundToInt()
        val r=((top.last().x+bottom.last().x)/2).roundToInt()
        val t=top.map{it.y}.average().roundToInt()
        val b=bottom.map{it.y}.average().roundToInt()
        val box=Bounds(l,t,r,b)
        if(!valid(box) || box.w.toDouble()/box.h !in 1.76..2.24 ||
            abs(top[1].x-(l+r)*.5)>h*.045 || abs(bottom[1].x-(l+r)*.5)>h*.045)return null
        val surface=Cloth(clothTone(f) ?: return null)
        return box.takeIf{strongCloth(box,surface::matches)}
    }

    /** Re-validate the frozen cloth boundary and all six mouths in this
     * frame. A moved table, UI overlay or unreadable well triggers reacquisition. */
    private fun motionTable(f:Pixels,audit:FrameAudit,region:MotionRegion,scratch:Scratch):TableEvidence? {
        val b=region.box
        val h=b.h
        // The bright-blue rail itself also passes the cloth hue test.
        // Sample beyond the rail, in the wooden surround.
        val rim=(h*.055).roundToInt()
        if(b.l<rim || b.t<rim || b.r>=f.w-rim || b.b>=f.h-rim)return null
        val surface=Cloth()
        var edges=0
        for(i in 1..15) {
            val x=b.l+i*b.w/16
            val y=b.t+i*h/16
            if(surface.matches(f[x,b.t+5]) && !surface.matches(f[x,b.t-rim]))edges++
            if(surface.matches(f[x,b.b-5]) && !surface.matches(f[x,b.b+rim]))edges++
            if(surface.matches(f[b.l+5,y]) && !surface.matches(f[b.l-rim,y]))edges++
            if(surface.matches(f[b.r-5,y]) && !surface.matches(f[b.r+rim,y]))edges++
        }
        if(edges<36)return null
        val mouths=ArrayList<V>(6)
        for(row in 0..1)for(col in 0..2) {
            val x=b.l+col*b.w/2
            val y=b.t+row*h
            val p=pocket(f,x,y,h,scratch) ?: shadow(f,x,y,h,col-1,2*row-1) ?: return null
            val q=b.point(p.x,p.y)
            if((q-region.frame.pockets[mouths.size]).length()>.012)return null
            mouths+=q
        }
        audit.box=b
        audit.mask=63
        audit.felt=surface::matches
        return TableEvidence(b,mouths,surface,false,true)
    }

    fun detect(f: Pixels,audit:FrameAudit,scratch:Scratch=Scratch(),positionsOnly:Boolean=false,
               opticalOnly:Boolean=false,soloStroke:Boolean=false,centrePractice:Boolean=false): Detection? =
        detect(f,audit,scratch,positionsOnly,opticalOnly,soloStroke,centrePractice,null)

    fun detect(f:Pixels,audit:FrameAudit,scratch:Scratch,positionsOnly:Boolean,
               opticalOnly:Boolean=false,soloStroke:Boolean=false,centrePractice:Boolean=false,region:MotionRegion?):Detection? {
        // A practice editor can place duplicate-number balls beyond a
        // regulation rack. Only the rotation-only lesson uses this path.
        val expanded=positionsOnly && centrePractice && !opticalOnly
        val layout=scratch.layout?.takeIf { positionsOnly && !opticalOnly && !centrePractice && !soloStroke }
        val fixed=layout?.current(f,audit)
        val table=when {
            fixed!=null -> {
                if (resultPanel(f)) {
                    layout.reset()
                    return audit.reject(FrameIssue.OVERLAY)
                }
                if (region!=null && region.box!=fixed.box) return null
                scratch.mark(0)
                scratch.mark(1)
                fixed
            }
            region==null -> findTable(f,audit,scratch).also { layout?.observe(f,it) } ?: return null
            layout!=null -> return null // reacquire with the full reader on this frame
            else -> motionTable(f,audit,region,scratch) ?: return null
        }
        // A concentric target is not a group of balls. Its measurements
        // remain available to the observer but must not reach the pot solver.
        if (table.surface.neutral) {
            val prize=PoolPrize.read(f,table.box)
            if (prize!=null) {
                audit.prize=prize
                return audit.reject(FrameIssue.OVERLAY)
            }
        }
        // A returning shaft must go through the regular control and aim reader.
        // Absence of a shaft can never end a shot or authorise another one.
        val rollingUI=region?.let { controls(f,table.box) }
        if(rollingUI?.meter!=null || rollingUI?.power!=null)return null
        val box=table.box
        val h=box.h
        val holes=table.holes
        val surface=table.surface
        val pale=table.pale
        val manualUI=if (fixed!=null && region==null) controls(f,box) else null
        val still=if (manualUI?.meter!=null) scratch.still?.also { it.measure(f,box,surface) } else null
        fun felt(x:Int,y:Int)=if (pale) f[x,y].let { c -> low(c)>128 && high(c)-low(c)<42 && blue(c)>=red(c) }
            else surface.matches(f[x,y])
        // Chamfer distance peaks retain individual centres when balls touch.
        val w = box.w
        val dist = scratch.clear(w*h)
        // Close narrow JPEG colour gaps through blue balls without joining
        // adjacent balls across a real cloth channel.
        val gap=max(1,h/110)
        val bridge=max(1,(h*.005).roundToInt())
        val recessedWells=!opticalOnly && PoolMouths.read(holes)?.recessed==true
        val glossy=!pale && h>=190 && (table.glossySeam || recessedWells)
        // Iterate only non-cloth pixels in the reverse and peak passes.
        // A dense overlay falls back to the full scan, with bounded memory.
        val foreground=scratch.foreground
        var count=0
        for (y in 1 until h-1) {
            val row=(box.t+y)*f.w+box.l
            val from=region?.left?.get(y) ?: still?.left?.get(y) ?: 1
            val to=region?.right?.get(y) ?: still?.right?.get(y) ?: w-1
            for (x in from until to) {
                val i=y*w+x
                if (!pale) {
                    val j=row+x
                    if (surface.matches(f.rgb[j]) && (x<=gap || x+gap>=w || y<=gap || y+gap>=h ||
                        dist[i-gap]==0 || surface.matches(f.rgb[j+gap]) ||
                        surface.matches(f.rgb[j-gap*f.w]) || surface.matches(f.rgb[j+gap*f.w]))) {
                        if (!glossy || !cyan(f.rgb[j]) || x<2*bridge || x+2*bridge>=w || y<2*bridge || y+2*bridge>=h ||
                            !(overWhite(f,j,bridge) || overWhite(f,j,bridge*f.w))) continue
                    }
                } else if (felt(x+box.l,y+box.t)) continue
                if (count<foreground.size) foreground[count]=i
                count++
                dist[i]=min(min(dist[i-1],dist[i-w])+3,min(dist[i-w-1],dist[i-w+1])+4)
            }
        }
        val sparse=count<=foreground.size
        val indices=if (sparse) 0 until count else w+1 until dist.size-w-1
        for (k in indices.reversed()) {
            val i=if (sparse) foreground[k] else k
            if (dist[i]!=0) dist[i]=min(dist[i],min(min(dist[i+1],dist[i+w])+3,
                min(dist[i+w-1],dist[i+w+1])+4))
        }
        // Tiny compressed balls may have no unique distance peak. For a
        // single compact component measure its area and centroid instead.
        // Keep the distance transform for contacts and elongated components.
        val compact=if (h<190) smallDisks(dist,w,h) else emptyMap()
        val candidates = compact.keys.toMutableList()
        val blueSeeds=mutableListOf<Int>()
        for (k in indices) {
            val i=if (sparse) foreground[k] else k
            val d=dist[i]
            if (d < h*.032 || d>h*(if (!pale) .139 else .12) || d<dist[i-1] || d<=dist[i+1] ||
                d<dist[i-w] || d<=dist[i+w]) continue
            if (d<h*.057) {
                // A blue ball on blue cloth can leave only its number patch
                // or white stripe in the foreground distance transform.
                if (glossy && blueSeeds.size<128) blueSeeds+=i
                continue
            }
            candidates += i
            if (candidates.size>150) {
                audit.candidates=candidates.size
                return audit.reject(FrameIssue.CLUTTER)
            }
        }
        audit.candidates=candidates.size
        scratch.mark(2)
        val balls = mutableListOf<Reading>()
        val disk=if (glossy) DiskEdge(f.w,h) else null
        // The deepest peak of a touching triangle can be the space
        // between three disks. Give independently exposed rims priority
        // over that peak before suppressing overlapping centres.
        val live=positionsOnly && !soloStroke && !centrePractice && !opticalOnly
        val match=live && recessedWells
        candidates.sortByDescending { dist[it] }
        val initial=candidates.size
        var cursor=0
        while (cursor<candidates.size) {
            val i=candidates[cursor++]
            val seedX=box.l+i%w
            val seedY=box.t+i/w
            val radius=compact[i] ?: (dist[i]/3.0)
            // On blue cloth the shadow and white selection ring can be
            // wider than the ball. Fit the physical edge inside that halo.
            val centre=disk?.refine(f,box,seedX,seedY) ?: (seedX to seedY)
            val x=centre.first
            val y=centre.second
            val p=box.point(x.toDouble(),y.toDouble())
            if (holes.any { (it-p).length()<.043 } || balls.any { (it.center-p).length()<max(.047,it.radius*1.56) }) continue
            val rimRadius=if (glossy) max(radius*1.29,h*.045) else radius*1.29
            var rim=0
            for (v in rimDirections) {
                val xx=(x+rimRadius*v.x).roundToInt()
                val yy=(y+rimRadius*v.y).roundToInt()
                if (xx in box.l..box.r && yy in box.t..box.b && felt(xx,yy)) rim++
            }
            if (match && cursor<=initial && rim in 6..15 && radius>h*.026 &&
                crowdedPeak(candidates,initial,w,h,i)) {
                candidates+=i
                continue
            }
            // The editor draws a narrow white selection ring exactly where
            // we normally expect cloth. Keep the inner disk's centre and
            // radius. Only a filled ivory face may use the cloth beyond it.
            val selected=rim<6 && glossy && recessedWells && surface.blue && radius/h in .023.. .039
            if (selected) rim=selectionRim(f,box,x,y,surface)
            if (rim<10 && (!glossy || rim<6)) continue
            if (glossy) {
                // Reject hollow aim circles and junctions of two guides.
                val support=directions.count { (dx,dy) ->
                    val u=x+(dx*h*.018).roundToInt()
                    val v=y+(dy*h*.018).roundToInt()
                    !felt(u,v) || (u in box.l until box.r && v in box.t until box.b &&
                        cyan(f[u,v]) && dist[(v-box.t)*w+u-box.l]>0)
                }
                if (support<12) continue
            }
            // Sample inside the ball, excluding the dark shadow on glossy cloth.
            val sampleRadius=when {
                h<190 -> min(radius,h*.023)
                // Compression splits the blue stripe into several small
                // distance peaks. Only restore the measured radius when the
                // physical rim has independent blue and white disk support.
                glossy && radius<h*.023 && rim>=14 && x>=h*.03 && y>=h*.03 && x<f.w-h*.03 && y<f.h-h*.03 &&
                    blueStripe(f,x,y,h) -> h*.0295
                glossy -> min(radius,h*.0295)
                !pale -> min(radius,h*.031)
                else -> radius
            }
            val colour=classify(f,x,y,sampleRadius,p,h,rim,glossy,surface,positionsOnly) ?: continue
            if (selected && colour.number!=0) continue
            if (glossy && (colour.number==null || colour.number==0) && caption(f,x,y,h)) continue
            // A partly exposed selection halo leaves 6–9 cloth votes.
            // Recount the *current* ivory face, dark edge, white halo and
            // outer cloth instead of dropping an otherwise visible cue.
            val reading=when {
                h<190 || opticalOnly -> colour.copy(radius=(radius/h).coerceIn(.014,.04))
                fixed!=null && surface.blue && colour.number==0 && rim in 6..9 &&
                    radius/h in .023.. .039 && selectionRim(f,box,x,y,surface)>=12 &&
                    soloFace(f,box,x,y,surface) -> colour.copy(confidence=.80)
                else -> colour
            }
            if (reading.number==0 && radius/h<.0215) balls+=reading.copy(number=null,confidence=.35)
            else balls+=reading
        }
        val matchCloth=match && surface.blueFamily
        if (glossy && (expanded || balls.size<16)) {
            val seeds=blueSeeds.sortedByDescending { dist[it] }.toMutableList()
            if (matchCloth) solidSeeds(f,box,region,seeds,2)
            if (seeds.isNotEmpty()) recoverDisks(f,box,balls,holes,seeds,expanded,matchCloth,surface,2)
            val tint=surface.similarTint
            if (live && holes.size==6 && tint!=null && tint!=2 && balls.size<16) {
                seeds.clear()
                solidSeeds(f,box,region,seeds,tint)
                if (seeds.isNotEmpty()) recoverDisks(f,box,balls,holes,seeds,false,false,surface,tint)
            }
        }
        // Ball diameters should agree on a top-down table. Reject small
        // round rail marks using the rack's measured scale, never by index.
        if (glossy && balls.size>=5) {
            val typical=balls.map { it.radius }.sorted()[balls.size/2]
            balls.removeAll { it.radius<typical*.76 }
            // A compressed outline can lose one chamfer step (1/3 px).
            // Use an independently repeated radius, never the size cap,
            // to stabilise anonymous blockers in a close exchange.
            if (matchCloth && typical<.0295 && balls.count { it.radius==typical }>=3) {
                for (i in balls.indices) {
                    val ball=balls[i]
                    if (ball.number==null && ball.radius<typical && (typical-ball.radius)*h<=.5)
                        balls[i]=ball.copy(radius=typical)
                }
            }
        }
        if (balls.size>16) {
            val typical=balls.map { it.radius }.sorted()[balls.size/2]
            balls.removeAll { it.radius<typical*.80 && (it.center.y<.05 || it.center.y>.95 ||
                it.center.x<.05 || it.center.x>1.95) }
            if (live && glossy && holes.size==6 && balls.size==17) {
                val cue=balls.singleOrNull { it.number==0 }
                if (cue!=null) balls.singleOrNull { it.radius<typical*.90 &&
                    shaftEnd(f,box,surface,cue,it) }?.let { balls.remove(it) }
            }
            if (balls.size>16 && !expanded) return audit.reject(FrameIssue.CLUTTER)
        }
        // Research stops at current-image evidence. No rack reconstruction,
        // remembered balls, canonical pockets or guide-assisted identities.
        if (opticalOnly) {
            val visible=balls.map { disk ->
                if (disk.number!=null && balls.count { it.number==disk.number }>1)
                    disk.copy(number=null,confidence=.35) else disk
            }
            val ui=indicators(f,box,visible.singleOrNull { it.number==0 },null,surface)
            return Detection(box,holes,visible,ui).also(audit::observed)
        }
        if(rollingUI!=null) {
            // Preserve fresh optical classifications only. A merged pair, lost
            // cue or clipped disk is retried by the full detector on this frame.
            // A red spot or captured overlay line can split the usual ivory
            // classifier. Demand a unique, measured, filled face in all four
            // quadrants. A stripe, number patch or touching pair abstains.
            val ivoryDisk=if(balls.none{it.number==0} && region?.frame?.balls?.count{it.number==0}==1)
                balls.singleOrNull { b->
                    !b.darkDisk && b.number==null && b.radius in .023.. .034 &&
                        balls.none{it!==b && (it.center-b.center).length()<.078} &&
                        motionIvory(f,box,b)
                } else null
            val visible=balls.map{when {
                it===ivoryDisk -> it.copy(number=0,confidence=.78,tint=null)
                it.number==0 || it.number==null -> it
                else -> it.copy(number=null)
            }}
            return Detection(box,holes,visible,rollingUI,positionsOnly=true).also(audit::observed)
        }
        val surround=if (!pale && !positionsOnly) PoolSurround.read(f,box) else PoolSurround()
        val recessed=glossy && recessedWells
        if (recessed && (positionsOnly || surround.tray==0) && balls.size in 3..16 &&
            (balls.size<16 || balls.none { it.number==0 })) {
            val seed=balls.singleOrNull { it.center.x<=1.05 }
            if (seed!=null && balls.all { it===seed || it.center.x in 1.44..1.78 && it.center.y in .34.. .66 }) {
                openingDisks(f,box,surface)?.let { pack ->
                    // The cuff can displace the peak away from the ivory
                    // crescent. Only search near a measured disk, after
                    // all 15 rack faces have independently passed.
                    val cue=when {
                        seed.number==0 -> seed
                        seed.number!=null -> return@let
                        handOnCue(f,box,seed) -> seed
                        else -> openingHand(f,box,seed) ?: return@let
                    }
                    // A stationary hand hint covers part of the cue. Require the
                    // real shaft, ring and rack before accepting that outline.
                    val white=if (cue.number==0) cue else {
                        val candidate=cue.copy(number=0,confidence=.80)
                        val ui=indicators(f,box,candidate,null,surface)
                        if (ui.placing || ui.cueAngle==null || ui.aimAngle==null || ui.contact==null ||
                            abs(Math.IEEEremainder(ui.aimAngle-ui.cueAngle,360.0))>2.0) return@let
                        candidate
                    }
                    balls.clear()
                    balls.add(white)
                    balls.addAll(pack)
                }
            }
        }
        if (recessed) {
            // A jaw clips the distance transform. A disk at the lip can
            // appear smaller than the rest of the table even in a clean
            // frame. Refit only when there is a complete independent rim.
            for ((i,ball) in balls.withIndex()) {
                if (ball.number==0 || ball.radius>=.025 ||
                    PoolPhysics.pockets.none { (it-ball.center).length()<.068 }) continue
                val full=lipDisk(f,box,balls.filterIndexed { j,_ -> i!=j },false) ?: continue
                if ((full.center-ball.center).length()<.021) balls[i]=full
            }
        }
        // Revisit present peaks, never project a centre from the last frame.
        // On a locked empty play table also require the live meter, aiming
        // line and stick. A cue alone cannot nominate a target or fire.
        val emptyAim=manualUI?.meter!=null && balls.isEmpty()
        if ((soloStroke || emptyAim) && positionsOnly && recessed && surface.blue && disk!=null && balls.size<=1 &&
            balls.none { it.confidence>=.74 || it.darkDisk || it.tint!=null }) {
            val old=balls.singleOrNull()
            val peaks=if (old==null) (candidates+blueSeeds).sortedByDescending { dist[it] }.take(24)
                else listOf((old.center.y*h).roundToInt()*w+(old.center.x*w/2).roundToInt())
            var found:Reading?=null
            for (i in peaks) {
                val (x,y)=disk.refine(f,box,box.l+i%w,box.t+i/w)
                val p=box.point(x.toDouble(),y.toDouble())
                if (holes.any { (it-p).length()<.074 } || !soloFace(f,box,x,y,surface)) continue
                if (found!=null && (found.center-p).length()>.012) { found=null; break }
                if (found==null) found=Reading(0,p,.0295,.80)
            }
            if (found!=null && (!emptyAim || indicators(f,box,found,null,surface,manualUI).let { u ->
                    !u.placing && u.cueAngle!=null && u.aimAngle!=null &&
                        abs(PoolAutoAim.error(u.cueAngle,u.aimAngle))<=2.0
                })) {
                if (old==null) balls+=found else balls[0]=found
            }
        }
        val handUI=if (positionsOnly && recessed) readHand(f,box,balls,surface) else null
        val overlap=if (glossy && balls.none { it.number==0 && it.confidence>=.74 })
            coveredCue(f,box,balls) else null
        if (overlap!=null) {
            val i=overlap.index
            balls[i]=balls[i].copy(number=0,confidence=.80)
        } else if (glossy && balls.none { it.number==0 && it.confidence>=.74 }) {
            val index=shaftCue(f,box,balls,surface)
            if (index!=null) balls[index]=balls[index].copy(number=0,confidence=.80)
            else if (recessed && balls.none { it.number==0 } && (expanded || balls.size<16)) {
                val atLip=lipDisk(f,box,balls,true,surface)
                if (atLip!=null) balls+=atLip
                else if (positionsOnly || surround.tray?.plus(balls.size)==15)
                    splitCue(f,box,balls,surface)?.let { balls+=it }
            }
        }
        val lip=if (recessed && (expanded || balls.size<16) && (positionsOnly || surround.tray?.plus(balls.size)==15) && balls.count { it.number==0 }==1)
            lipDisk(f,box,balls,false,surface) else null
        if (lip!=null) balls+=lip
        // Duplicate identities are ambiguous even when both outlines are good.
        val unique=if (positionsOnly) balls.map { if (it.number==null || it.number==0) it else it.copy(number=null) }
        else balls.map { b ->
            if (b.number!=null && balls.count { it.number==b.number }>1)
                b.copy(number=null,confidence=.35) else b
        }
        val cue=unique.singleOrNull { it.number==0 }
        scratch.mark(3)
        val observed=handUI ?: indicators(f,box,cue,lip,surface,manualUI)
        val ui=if (positionsOnly && recessed && cue!=null && draggingHand(f,box,cue,observed))
            observed.copy(placing=true) else observed
        val guide=if(cue!=null && ui.aimAngle!=null && ui.contact!=null)
            whiteContact(f,box,unique,cue,ui.contact) else null
        val close=if (glossy && cue!=null && !ui.placing && !ui.aimOnly && ui.prohibited==null && (ui.contact==null || overlap!=null) &&
            unique.any { it!==cue && (it.center-cue.center).length()<3.3*cue.radius })
            closeGuide(f,box,unique,cue,ui,overlap) else null
        val measured=when {
            close!=null -> close
            // The stub under a contact ring may be the outgoing ray.
            // Seeing the cue alone is never enough to arm a pull.
            overlap!=null -> ui.copy(aimAngle=null,cueAngle=null,contact=null,guide=null)
            else -> ui.copy(guide=guide)
        }
        val heading=measured.aimAngle ?: ui.aimAngle ?: measured.cueAngle
        val near=if (ui.meter!=null && measured.contact==null) unique else emptyList()
        val mark=if (overlap?.blocked==true) overlap.ring
            else ui.prohibited ?: PoolProhibition.find(f,box,cue,heading,near,surface.similarTint==3)
        val checked=if (mark==null) measured else measured.copy(contact=null,guide=null,prohibited=mark)
        return Detection(box,holes,unique,checked,surround,positionsOnly).also(audit::observed).also { scratch.mark(4) }
    }

    // Ignore neighbouring maxima on the same flat top. Only defer
    // when competing peaks extend far enough to hide distinct centres.
    private fun crowdedPeak(peaks:List<Int>,size:Int,w:Int,h:Int,seed:Int):Boolean {
        var count=0
        for (k in 0 until size) {
            val dx=peaks[k]%w-seed%w
            val dy=peaks[k]/w-seed/w
            val d2=dx*dx+dy*dy
            if (d2>h*h*.018*.018 && d2<h*h*.047*.047 && ++count>=3) return true
        }
        return false
    }

    // The ornament at the far end of a cue can form a seventeenth
    // distance peak. Require a continuous narrow shaft pointing at the
    // actual white disk, with felt on both sides and beyond the end.
    private fun shaftEnd(f:Pixels,b:Bounds,surface:Cloth,cue:Reading,tip:Reading):Boolean {
        val a=b.onScreen(tip.center)
        val delta=b.onScreen(cue.center)-a
        val length=delta.length()
        val r=b.h*.0295
        if (length<16*r || tip.radius>=.025 || tip.number!=null) return false
        val dir=delta.unit()
        val side=dir.normal()
        fun felt(d:Double,offset:Double):Boolean {
            val x=(a.x+dir.x*d+side.x*offset).roundToInt()
            val y=(a.y+dir.y*d+side.y*offset).roundToInt()
            return x in b.l..b.r && y in b.t..b.b && surface.matches(f[x,y])
        }
        if (felt(-1.4*r,0.0) || felt(-2*r,0.0) || !felt(-4*r,0.0)) return false
        var shaft=0
        var clear=0
        for (i in 0 until 48) {
            val d=2*r+(length-4*r)*i/47
            if (!felt(d,0.0)) shaft++
            if (felt(d,-1.1*r) && felt(d,1.1*r)) clear++
        }
        return shaft>=43 && clear>=36
    }

    private fun openingHand(f:Pixels,b:Bounds,seed:Reading):Reading? {
        val reach=(seed.radius*b.h*.85).roundToInt()
        val p=b.onScreen(seed.center)
        val radius=seed.radius*b.h
        var best=0
        var fit:Reading?=null
        for (dy in -reach..reach) for (dx in -reach..reach) {
            val x=p.x+dx
            val y=p.y+dy
            val candidate=seed.copy(center=b.point(x,y))
            if (!handOnCue(f,b,candidate)) continue
            // Fit the exposed left arc, not the centre of the glove.
            var score=0
            for (v in rimDirections) {
                if (v.x>0) continue
                fun light(k:Double)=high(f[(x+radius*k*v.x).roundToInt(),(y+radius*k*v.y).roundToInt()])
                score+=(light(.72)-light(1.05)).coerceIn(0,180)
            }
            if (score>best) { best=score;fit=candidate }
        }
        return fit?.takeIf { best>=900 }
    }

    /** Touching disks have no cloth between them. Use the lattice only
     * to locate search windows. Each disk needs its own boundary, shadow
     * and filled face in this image. A broken pack fails as a whole. */
    internal fun openingDisks(f:Pixels,b:Bounds,surface:Cloth=Cloth()):List<Reading>? {
        val radius=.0295*b.h
        val pitch=.0604*b.h
        val pack=ArrayList<Reading>(15)
        for (column in 0..4) for (row in 0..column) {
            val x=(b.l+b.w*.75+column*pitch*sqrt(.75)).roundToInt()
            val y=(b.t+b.h*.5+(row-.5*column)*pitch).roundToInt()
            var edges=0
            var shadow=0
            var filled=0
            var patch=0
            var contrast=0
            for (dir in rimDirections) {
                val u=dir.x*radius
                val v=dir.y*radius
                val inner=f[x+(.78*u).roundToInt(),y+(.78*v).roundToInt()]
                val outer=f[x+(1.06*u).roundToInt(),y+(1.06*v).roundToInt()]
                if (distance(inner,outer)>100) edges++
                if (high(outer)<110) shadow++
                val face=f[x+(.54*u).roundToInt(),y+(.54*v).roundToInt()]
                if (!surface.matches(face)) filled++
                if (low(face)>126 && high(face)>152) patch++
                if (distance(face,outer)>120) contrast++
            }
            // A matching solid can disappear into the felt mask and
            // the black ball can lose its outer edge. The real number
            // patch must then contrast with a strong surrounding rim.
            val numbered=patch>=10 && shadow>=14 && contrast>=19 && edges>=8
            if (!numbered && (edges<14 || shadow<7 || filled<19)) return null
            // No assumed colour order or numerical identity for a contact.
            pack+=Reading(null,b.point(x.toDouble(),y.toDouble()),.0295,.35)
        }
        return pack
    }

    private val rimDirections=List(32) { V.direction(it*11.25) }
    private val degrees=List(360) { V.direction(it.toDouble()) }
    private val directions=List(16) { V.direction(it*22.5) }
    private class DiskEdge(private val w:Int,h:Int) {
        private val r=h*.0295
        private fun offsets(d:Double)=IntArray(16) {
            val v=directions[it]
            (v.y*d).roundToInt()*w+(v.x*d).roundToInt()
        }
        private val inner=offsets(.78*r)
        private val outer=offsets(1.06*r)
        // On compressed display captures the magenta guide often replaces
        // part of the dark rim. It is neither a disk edge nor a shadow.
        private fun ink(c:Int)=red(c)>116 && blue(c)>100 && min(red(c),blue(c))-green(c)>65
        fun refine(f:Pixels,b:Bounds,x:Int,y:Int):Pair<Int,Int> {
            val range=max(1,b.h/115)
            val pad=r.roundToInt()+2
            var best=Int.MIN_VALUE
            var centre=x to y
            for (j in max(y-range,max(pad,b.t+pad/2))..min(y+range,min(f.h-1-pad,b.b-pad/2))) {
                for (i in max(x-range,max(pad,b.l+pad/2))..min(x+range,min(f.w-1-pad,b.r-pad/2))) {
                    var score=-22*(abs(i-x)+abs(j-y))
                    var shadow=0
                    var covered=0
                    val k=j*f.w+i
                    for (a in inner.indices) {
                        val inside=f.rgb[k+inner[a]]
                        val outside=f.rgb[k+outer[a]]
                        if (ink(inside) || ink(outside)) {
                            covered++
                            score+=100
                            continue
                        }
                        // Bounded radial votes limit the influence of cue lines.
                        score+=min(180,distance(inside,outside))+(high(inside)-high(outside)).coerceIn(-70,70)
                        if (high(outside)<110) shadow++
                    }
                    if (score>best && shadow>=4-min(2,covered/2) && covered<=8) { best=score; centre=i to j }
                }
            }
            return centre
        }
    }

    /** Test the whole disk, including independent votes from all four quadrants. */
    internal fun motionIvory(f:Pixels,box:Bounds,b:Reading):Boolean {
        val p=box.onScreen(b.center)
        val x=p.x.roundToInt()
        val y=p.y.roundToInt()
        val r=(box.h*.024).roundToInt()
        if(r<5 || x !in r until f.w-r || y !in r until f.h-r)return false
        var sum=0
        var n=0
        for(sx in -1..1 step 2)for(sy in -1..1 step 2) {
            var count=0
            var total=0
            for(i in 1..r)for(j in 1..r) {
                if(i*i+j*j>r*r)continue
                val c=f[x+i*sx,y+j*sy]
                if(red(c)>160 && green(c)>150 && blue(c)>132 && high(c)-low(c)<80)count++
                total++
            }
            if(count<total*.63)return false
            sum+=count
            n+=total
        }
        return sum>=n*.82
    }

    /** A clipped rolling disk needs its own complete physical edge. The
     * old board only tells us whether a contour may be missing. Neither
     * a forecast nor the projected search point can label the cue. */
    internal fun recoverMovingCue(f:Pixels,d:Detection,prior:Detection):Detection {
        val b=d.table
        if (!d.positionsOnly || d.ui.meter!=null || d.ui.placing || d.balls.size>16 ||
            d.balls.any { it.remembered || it.number==0 && it.confidence>=.74 } ||
            d.balls.count { it.number==0 }>1) return d
        val r=b.h*.0295
        val pad=ceil(1.96*r).toInt()
        val surface=Cloth()
        val edge=DiskEdge(f.w,b.h)
        fun fit(x:Int,y:Int):Reading? {
            if (x !in pad until f.w-pad || y !in pad until f.h-pad ||
                x !in b.l+r.toInt()..b.r-r.toInt() || y !in b.t+r.toInt()..b.b-r.toInt()) return null
            val p=b.point(x.toDouble(),y.toDouble())
            if (d.pockets.any { (it-p).length()<.074 }) return null
            val ball=Reading(0,p,.0295,.78)
            if (!soloFace(f,b,x,y,surface,allowCrossing=true)) return null
            return ball
        }
        var found:Reading?=null
        var index=-1
        for ((i,old) in d.balls.withIndex()) {
            if (old.darkDisk || old.tint!=null || old.number!=null && old.number!=0 ||
                old.radius !in .018.. .035 || d.balls.any { it!==old && (it.center-old.center).length()<.078 }) continue
            val c=b.onScreen(old.center)
            val x=c.x.roundToInt()
            val y=c.y.roundToInt()
            val candidate=fit(x,y) ?: run {
                val (u,v)=edge.refine(f,b,x,y)
                fit(u,v)
            } ?: run {
                // A codec block can displace the distance peak and edge fit
                // together. Accept the nearest independently supported face.
                for (radius in 1..2) for (dy in -radius..radius) for (dx in -radius..radius) {
                    if (abs(dx)+abs(dy)!=radius) continue
                    fit(x+dx,y+dy)?.let { return@run it }
                }
                null
            } ?: continue
            if (found!=null) return d
            found=candidate
            index=i
        }
        if (found==null && d.balls.size<16 && d.balls.size<prior.balls.size && prior.balls.count { it.number==0 }==1) {
            // A missing peak (e.g. a crossing immediately after contact).
            // Bound the extra pass and require strong four-quadrant ivory,
            // shadow, exterior cloth and a unique, unoccupied physical disk.
            val step=max(3,(r*.55).toInt())
            var inspected=0
            for (y in b.t+step until b.b step step) for (x in b.l+step until b.r step step) {
                if (!ivory(f[x,y])) continue
                if (++inspected>128) return d
                val (u,v)=edge.refine(f,b,x,y)
                val candidate=fit(u,v) ?: continue
                if (!motionIvory(f,b,candidate) || !soloFace(f,b,u,v,surface) ||
                    d.balls.any { (it.center-candidate.center).length()<.078 }) continue
                if (found!=null && (found.center-candidate.center).length()>.012) return d
                if (found==null) found=candidate
            }
        }
        val cue=found ?: return d
        if (d.balls.indices.any { it!=index && d.balls[it].number==0 }) return d
        return d.copy(balls=d.balls.toMutableList().apply { if (index<0) add(cue) else set(index,cue) })
    }

    internal fun soloFace(f:Pixels,b:Bounds,x:Int,y:Int,surface:Cloth=Cloth(),allowCrossing:Boolean=false):Boolean {
        val r=b.h*.0295
        val pad=ceil(1.96*r).toInt()
        if (r<7 || x !in pad until f.w-pad || y !in pad until f.h-pad) return false
        var face=0
        var edge=0
        var cloth=0
        var ring=0
        var sectors=0
        for ((i,v) in rimDirections.withIndex()) {
            fun sample(k:Double)=f[x+(v.x*r*k).roundToInt(),y+(v.y*r*k).roundToInt()]
            if (surface.matches(sample(1.96))) cloth++
            if (neutral(sample(1.50))) ring++
            val shadow=high(sample(1.04))<155 || high(sample(1.14))<155
            if (shadow) edge++
            var count=0
            if (ivory(sample(.44))) count++
            if (ivory(sample(.60))) count++
            if (ivory(sample(.76))) count++
            if (count>=2) {
                face++
                if (shadow) sectors=sectors or (1 shl (i/8))
            }
        }
        if (sectors!=15 || face<19 || edge<19 || cloth<12) return false
        return ring>=10 || edge>=22 && cloth>=21 &&
            (face>=23 || allowCrossing && crossedIvory(f,x,y,r))
    }

    internal fun selectionRim(f:Pixels,b:Bounds,x:Int,y:Int,surface:Cloth=Cloth()):Int {
        val r=b.h*.0295
        var support=0
        for (v in rimDirections) {
            fun sample(scale:Double)=f[x+(v.x*r*scale).roundToInt(),y+(v.y*r*scale).roundToInt()]
            val u=x+(v.x*r*1.95).roundToInt()
            val w=y+(v.y*r*1.95).roundToInt()
            if (u !in b.l..b.r || w !in b.t..b.b || !surface.matches(f[u,w])) continue
            if (!ivory(sample(.66)) || !neutral(sample(1.50))) continue
            if (high(sample(1.06))<155 || high(sample(1.14))<155) support++
        }
        return support.takeIf { it>=12 } ?: 0
    }

    private fun ivory(c:Int)=low(c)>152 && red(c)-blue(c) in 8..64 &&
        red(c)>=green(c)-5 && green(c)>blue(c)+3

    // Never carry a pivot over from the previous shot. Require a single
    // visible hand and the game's matching stick and ring in this image.
    internal fun readHand(f:Pixels,b:Bounds,balls:MutableList<Reading>,surface:Cloth):Indicators? {
        val white=balls.filter { it.number==0 }
        if (white.size>1 || white.any { it.radius>=.025 }) return null
        val extra=white.firstOrNull()
        val (index,disk)=balls.mapIndexedNotNull { i,ball ->
            val fit=if (extra==null && handOnCue(f,b,ball)) ball else fitGlove(f,b,ball)
            fit?.let { i to it }
        }.singleOrNull() ?: return null
        val candidate=disk.copy(number=0,confidence=.80,darkDisk=false,tint=null)
        val ui=handIndicators(f,b,candidate,surface) ?: return null
        // A partial crescent behind a cushion ring can only authorise
        // rotation. A release still needs the full optical cue test.
        if (!ui.aimOnly && !handOnCue(f,b,disk)) return null
        if (extra!=null) {
            // Compression can split off the white cuff as a second, small
            // cue. Merge only inside the verified cuff, where a separate
            // disk would physically overlap the ball. Never drop an object.
            val offset=extra.center-disk.center
            val pixel=GuideInk.pixel(b,extra.center)
            if (!ui.aimOnly || offset.x !in 1.05*disk.radius..1.55*disk.radius ||
                offset.y !in .4*disk.radius.. .85*disk.radius ||
                offset.length()>=.90*(disk.radius+extra.radius) ||
                !glove(f[pixel.x.roundToInt(),pixel.y.roundToInt()])) return null
        }
        balls[index]=candidate
        if (extra!=null) balls.remove(extra)
        return ui
    }

    private fun handIndicators(f:Pixels,b:Bounds,cue:Reading,surface:Cloth):Indicators? {
        val ui=indicators(f,b,cue,null,surface)
        val shaft=ui.cueAngle ?: return null
        if (ui.placing || ui.meter==null) return null
        if (ui.aimAngle!=null) {
            // A slashed circle identifies the forbidden direction. Keep
            // that veto even when the hand obscures most of the cue.
            val marked=if (ui.contact!=null) ui else ui.copy(
                prohibited=PoolProhibition.find(f,b,cue,ui.aimAngle,emptyList(),surface.similarTint==3))
            return marked.takeIf(::handAim)
        }
        // At the cushion the glove can touch the ghost. Accept this
        // short baseline for turning only, never as a stroke direction.
        return if (cushionRing(f,b,cue,shaft)!=null) ui.copy(aimAngle=shaft,aimOnly=true) else null
    }

    private fun cushionRing(f:Pixels,b:Bounds,cue:Reading,shaft:Double):V? {
        val centre=GuideInk.pixel(b,cue.center)
        val ring=ghostRing(f,b,centre.x.roundToInt(),centre.y.roundToInt(),
            (cue.radius*b.h).roundToInt(),shaft,null,true,overlap=true) ?: return null
        val delta=ring-cue.center
        val axis=V.direction(shaft)
        val edge=minOf(ring.x,2-ring.x,ring.y,1-ring.y)
        if (abs(edge-cue.radius)>cue.radius*.35 || abs(delta dot axis.normal())>cue.radius*.35 ||
            (delta dot axis) !in cue.radius..2.5*cue.radius) return null
        return ring
    }

    private fun railCandidate(d:Detection):Boolean {
        val u=d.ui
        return d.positionsOnly && u.aimAngle==null && !u.aimOnly && !u.placing && u.prohibited==null &&
            u.meter!=null && u.contact==null && u.guide==null && (u.pull ?: .0) in .0.. .015
    }

    /** A ring touching the cushion can cover the entire white line.
     * Supply evidence for an initial editor rotation only. Never insert
     * an inferred line or contact into the tracker, forecast or shot. */
    fun shortRailRing(f:Pixels,d:Detection):Boolean {
        if (!railCandidate(d)) return false
        val shaft=d.ui.cueAngle ?: return false
        val cue=d.balls.singleOrNull { it.number==0 && !it.remembered && it.confidence>=.80 } ?: return false
        val p=cue.center
        if (minOf(p.x,2-p.x,p.y,1-p.y)>4*cue.radius) return false
        val ring=cushionRing(f,d.table,cue,shaft) ?: return false
        if (d.pockets.any { (it-ring).length()<4*cue.radius } ||
            d.balls.any { it!==cue && (it.center-ring).length()<3*cue.radius }) return false
        val centre=GuideInk.pixel(d.table,p)
        val wood=woodHeading(f,centre.x.roundToInt(),centre.y.roundToInt(),
            (cue.radius*d.table.h).roundToInt()) ?: return false
        return abs(PoolAutoAim.error(wood,shaft))<=2.0
    }

    /** At the rail the outlined ring can lie directly over the ivory
     * instead of in front of it. This copy belongs only to AssistFrame.
     * Keep the original measured pivot, without creating a white ray. */
    fun editorRail(f:Pixels,d:Detection):Detection? {
        if (!railCandidate(d) || d.balls.any { it.remembered }) return null
        if (d.balls.size !in 2..16) return null
        val known=d.balls.singleOrNull { it.number==0 }
        if (known!=null) {
            if (known.confidence<.80) return null
            if (shortRailRing(f,d)) return d
        } else if (d.ui.cueAngle!=null || d.balls.any { it.number==0 }) return null
        // The centre dot can leave enough ivory for the regular reader
        // to identify the cue. A concentric ring has no visible ray even
        // then. Require the same rim and shaft checks on that disk only.
        var result:Detection?=null
        for (disk in d.balls) {
            if (if (known!=null) disk!==known else disk.number!=null) continue
            val p=disk.center
            val a=disk.radius
            if (disk.darkDisk || disk.tint!=null || a !in .025.. .033 ||
                minOf(p.x,2-p.x,p.y,1-p.y) !in .65*a..1.5*a ||
                d.pockets.any { (it-p).length()<4*a } ||
                d.balls.any { it!==disk && (it.center-p).length()<3*a }) continue
            val pixel=GuideInk.pixel(d.table,p)
            val x=pixel.x.roundToInt()
            val y=pixel.y.roundToInt()
            val r=(a*d.table.h).roundToInt()
            if (r<7 || minOf(x,y,f.w-1-x,f.h-1-y)<2*r) continue
            val ring=ivoryRing(f,d.table,p,r) ?: continue
            val coarse=woodHeading(f,x,y,r) ?: continue
            val wood=fitCueAxis(f,x,y,r,(coarse+180)%360 to 16*r) ?: continue
            val heading=(wood+180)%360
            if (d.ui.cueAngle!=null && abs(PoolAutoAim.error(d.ui.cueAngle,heading))>2.0) continue
            val axis=V.direction(heading)
            val delta=ring-p
            if ((delta dot axis) !in -.25*a.. .55*a || abs(delta dot axis.normal())>.35*a ||
                !(ring.x<1.3*a && axis.x<-.2 || 2-ring.x<1.3*a && axis.x>.2 ||
                  ring.y<1.3*a && axis.y<-.2 || 1-ring.y<1.3*a && axis.y>.2)) continue
            if (result!=null) return null
            val balls=if (known!=null) d.balls else d.balls.map { if (it===disk) it.copy(number=0,confidence=.80) else it }
            result=d.copy(balls=balls,ui=d.ui.copy(cueAngle=heading))
        }
        return result
    }

    // The dark dot and the ivory centre can pull a white-pixel circle
    // fit off the rim. Search only within the original cue outline.
    private fun ivoryRing(f:Pixels,b:Bounds,point:V,r:Int):V? {
        val p=GuideInk.pixel(b,refineRing(f,b,point,r))
        if (rimVotes(f,p,r,ivoryFace=true)>=20) return b.point(p.x,p.y)
        val origin=GuideInk.pixel(b,point)
        val reach=min(4,(r*.35).roundToInt())
        var best=19
        var centre:V?=null
        for (dy in -reach..reach) for (dx in -reach..reach) {
            if (dx*dx+dy*dy>reach*reach) continue
            val q=V(origin.x+dx,origin.y+dy)
            val votes=rimVotes(f,q,r,ivoryFace=true)
            if (votes>best) {
                best=votes
                centre=b.point(q.x,q.y)
            }
        }
        return centre
    }

    internal fun outlinedRing(f:Pixels,p:V,r:Int)=r>=7 &&
        minOf(p.x,p.y,f.w-1-p.x,f.h-1-p.y)>=2*r && rimVotes(f,p,r,ivoryFace=false)>=20

    private fun rimVotes(f:Pixels,p:V,r:Int,ivoryFace:Boolean):Int {
        var face=0
        var core=0
        var rim=0
        for (v in rimDirections) {
            fun sample(scale:Double)=f[(p.x+v.x*r*scale).roundToInt(),(p.y+v.y*r*scale).roundToInt()]
            if (ivoryFace) {
                val inside=sample(.55)
                if (high(inside)-low(inside)>65) return 0
                if (ivory(inside)) face++
                if (high(sample(.27))<115) core++
            }
            if (high(sample(.80))<132 && high(sample(1.26))<132 &&
                (white(sample(1.0)) || white(sample(1.08)))) rim++
        }
        return if (ivoryFace && (face<16 || core<8)) 0 else rim
    }

    internal fun handAim(ui:Indicators)=!ui.placing && ui.meter!=null && (ui.contact!=null || ui.prohibited!=null) &&
        ui.aimAngle!=null && ui.cueAngle!=null &&
        abs(Math.IEEEremainder(ui.aimAngle-ui.cueAngle,360.0))<=2.0

    private fun glove(c:Int)=low(c)>142 && high(c)-low(c)<49 && red(c)<=blue(c)+6

    // The stick and power bar disappear before the translucent halo
    // fades in. Mark placement before the tracker infers a shot.
    internal fun draggingHand(f:Pixels,b:Bounds,cue:Reading,ui:Indicators)=
        !ui.placing && ui.meter==null && ui.cueAngle==null && ui.aimAngle==null &&
            fitGlove(f,b,cue)!=null

    /** A hand and a cushion ring can merge with the disk, shifting its
     * distance peak. Fit the two sloped edges of the cuff to their dark
     * outlines within a fraction of a radius of this frame's disk. */
    private fun fitGlove(f:Pixels,b:Bounds,ball:Reading):Reading? {
        val r=ball.radius*b.h
        if (r<7 || ball.radius !in .025.. .034) return null
        val seed=GuideInk.pixel(b,ball.center)
        val sx=seed.x.roundToInt()
        val sy=seed.y.roundToInt()
        val shift=(r*.36).roundToInt().coerceAtMost(6)
        if (sx-shift-1.1*r<b.l || sy-shift-r<b.t ||
            sx+shift+2.5*r>=b.r || sy+shift+1.8*r>=b.b) return null
        if (!glove(f[sx+(1.2*r).roundToInt(),sy+(.7*r).roundToInt()])) return null
        // The fading halo can soften part of one edge. Require support
        // on both slopes and at least 13 of the 18 pairs overall.
        var best=13
        var bestIvory=0
        var total=V.ZERO
        var matches=0
        for (x in sx-shift..sx+shift) for (y in sy-shift..sy+shift) {
            fun at(u:Double,v:Double)=f[x+(r*u).roundToInt(),y+(r*v).roundToInt()]
            var palm=0
            var cuff=0
            var rim=0
            for (i in 0..8) {
                val u=.28+.165*i
                val v=.69+.42*u
                if (glove(at(u,v-.13)) && high(at(u,v+.13))<160) palm++
                val a=1.73+.065*i
                val h=3.22-a
                if (glove(at(a-.09,h-.09)) && high(at(a+.09,h+.09))<160) cuff++
                if (high(at(-1.02,(i-4)*.09))<145) rim++
            }
            if (cuff<6 || rim<4 || palm+cuff<best) continue
            var warm=0
            for (i in 0..5) for (j in -4..4)
                if (ivory(at(-.78+.095*i,j*.135))) warm++
            if (warm<3 || palm+cuff==best && warm<bestIvory) continue
            // Prefer the exposed ivory on equally strong edges. Average
            // any remaining ties so scan order cannot shift the pivot.
            if (palm+cuff>best || warm>bestIvory) {
                best=palm+cuff
                bestIvory=warm
                total=V.ZERO
                matches=0
            }
            total+=b.point(x.toDouble(),y.toDouble())
            matches++
        }
        return if (matches==0) null else ball.copy(center=total*(1.0/matches))
    }

    // The static placement hint leaves the left ivory crescent visible
    // and a pale glove extending diagonally past the rim. A drag halo or
    // an ordinary guide through a striped disk must not establish a cue.
    internal fun handOnCue(f:Pixels,b:Bounds,ball:Reading):Boolean {
        if (ball.radius !in .025.. .034) return false
        val x=(b.l+ball.center.x*b.w/2).roundToInt()
        val y=(b.t+ball.center.y*b.h).roundToInt()
        val r=ball.radius*b.h
        val pad=ceil(r*2).toInt()
        if (r<7 || x-pad<b.l || x+pad>=b.r || y-pad<b.t || y+pad>=b.b) return false
        var crescent=0
        var upper=0
        var gloveHits=0
        var rim=0
        fun at(u:Double,v:Double)=f[x+(r*u).roundToInt(),y+(r*v).roundToInt()]
        for (i in 0..4) for (j in 0..4) {
            if (ivory(at(-.77+i*.105,-.39+j*.195))) crescent++
            // A nearly horizontal game line cuts through the left crescent.
            if (ivory(at(-.72+i*.105,-.67+j*.085))) upper++
            if (glove(at(.91+i*.14,.52+j*.135))) gloveHits++
        }
        for (i in -4..4) if (high(at(-1.02,i*.09))<145) rim++
        return rim>=4 && (crescent>=10 && gloveHits>=14 || upper>=10 && gloveHits>=20)
    }

    /** A cyan marker touching the cue rim can erase the distance peak.
     * Search only for the last missing disk. Require two ivory rings,
     * its own rim and both game-painted branches on this very frame. */
    internal fun splitCue(f:Pixels,b:Bounds,balls:List<Reading>,surface:Cloth=Cloth()):Reading? {
        val r=.0295*b.h
        val pad=ceil(r*1.3).toInt()
        if (r<7) return null
        val step=max(2,(r/4).roundToInt())
        var candidate:Reading?=null
        var best=0
        for (y in b.t+pad until b.b-pad step step) for (x in b.l+pad until b.r-pad step step) {
            if (!ivory(f[x,y])) continue
            val p=b.point(x.toDouble(),y.toDouble())
            if (balls.any { (it.center-p).length()<.047 }) continue
            var core=0; var face=0; var edge=0
            for (v in directions) {
                fun at(scale:Double)=f[x+(scale*v.x*r).roundToInt(),y+(scale*v.y*r).roundToInt()]
                if (ivory(at(.44))) core++
                val inner=at(.72)
                if (ivory(inner)) face++
                val outer=at(1.21)
                if (distance(inner,outer)>125 && (high(outer)<140 || surface.matches(outer))) edge++
            }
            if (core<8 || face<9 || edge<11) continue
            if (candidate!=null && (candidate.center-p).length()>.03) return null
            if (face+core+edge<=best) continue
            best=face+core+edge
            candidate=Reading(0,p,.0295,.8)
        }
        val cue=candidate ?: return null
        val ui=indicators(f,b,cue,null,surface)
        if (ui.placing || closeGuide(f,b,balls+cue,cue,ui,null)==null) return null
        return cue
    }

    /** A coloured overlay can split the real cue along the game's
     * black-edged aiming line. Require an ivory face on BOTH sides,
     * plus a long painted guide and an opposing wooden shaft. No reuse
     * of a past location, label, meter or display path. */
    internal fun shaftCue(f:Pixels,b:Bounds,balls:List<Reading>,surface:Cloth=Cloth()):Int? {
        return balls.indices.singleOrNull { i ->
            val ball=balls[i]
            if (ball.number!=null && ball.number!=0 || ball.radius !in .025.. .033) return@singleOrNull false
            val x=(b.l+ball.center.x*b.w/2).roundToInt()
            val y=(b.t+ball.center.y*b.h).roundToInt()
            val r=(ball.radius*b.h).roundToInt()
            if (r<7 || minOf(x,y,f.w-1-x,f.h-1-y)<r) return@singleOrNull false
            val face=directions.count { v -> ivory(f[x+(v.x*r*.65).roundToInt(),y+(v.y*r*.65).roundToInt()]) }
            if (face<6) return@singleOrNull false
            val ui=indicators(f,b,ball,null,surface)
            val a=ui.aimAngle ?: return@singleOrNull false
            val wood=ui.cueAngle ?: return@singleOrNull false
            val contact=ui.contact ?: return@singleOrNull false
            if (abs((a-wood+540)%360-180)>3 || (contact-ball.center).length()<6*ball.radius)
                return@singleOrNull false
            val normal=V.direction(a).normal()
            var left=0; var right=0; var warm=0; var count=0
            for (dy in -r..r) for (dx in -r..r) {
                if (dx*dx+dy*dy>r*r*.72) continue
                count++
                if (!ivory(f[x+dx,y+dy])) continue
                warm++
                val side=dx*normal.x+dy*normal.y
                if (side>r*.25) left++
                if (side< -r*.25) right++
            }
            warm>=count*.38 && min(left,right)>=count*.10
        }
    }

    internal data class Covered(val index:Int,val ring:V,val blocked:Boolean,val heading:Double?=null)

    /** On a frozen cut the game's contact ring can cover the cue itself.
     * Require actual warm ivory under the outline on this frame, a dark
     * edged ring and another disk at contact distance. Never carry over a
     * previous cue or classify an empty circle by its white stroke. */
    internal fun coveredCue(f:Pixels,b:Bounds,balls:List<Reading>):Covered? {
        val r=(b.h*.0295).roundToInt()
        if (r<7) return null
        var found:Covered?=null
        for ((i,ball) in balls.withIndex()) {
            if (ball.radius*b.h<r*.8) continue
            val x=(b.l+ball.center.x*b.w/2).roundToInt()
            val y=(b.t+ball.center.y*b.h).roundToInt()
            if (minOf(x,y,f.w-1-x,f.h-1-y)<3*r) continue
            val nearby=balls.filter { it!==ball && (it.center-ball.center).length()<3.6*ball.radius }
            if (nearby.isEmpty()) continue
            fun redInk(c:Int)=red(c)>115 && red(c)>2*green(c) && red(c)>2*blue(c)
            var warm=0; var count=0; var dark=0; var red=0; var other=0
            for (dy in -r..r) for (dx in -r..r) {
                if (dx*dx+dy*dy>r*r*.72) continue
                val c=f[x+dx,y+dy]
                count++
                when {
                    ivory(c) -> warm++
                    high(c)<115 -> dark++
                    redInk(c) -> red++
                    high(c)-low(c)>65 -> other++
                }
            }
            val blocked=red>count*.10
            if (warm<count*.15 || dark<count*.13 || other>count*.08 ||
                blocked && warm<count*.25 || !blocked && ball.number!=null && ball.number!=0) continue
            var best=Double.NEGATIVE_INFINITY
            var ring:V?=null
            val heading=if (blocked) null else woodHeading(f,x,y,r)
            val shaft=heading?.let(V::direction)
            // The ghost may cover only the front crescent of the cue.
            // Search a radius, then demand independent shaft alignment for
            // offsets beyond the original half-radius window.
            val range=r
            val stride=maxOf(1,r/6)
            val reach=range/stride*stride
            for (dy in -reach..reach step stride) for (dx in -reach..reach step stride) {
                if (dx*dx+dy*dy>r*r*1.25) continue
                val point=b.point((x+dx).toDouble(),(y+dy).toDouble())
                val contact=nearby.minOf { abs((it.center-point).length()-it.radius-ball.radius) }
                if (contact>=ball.radius*.4) continue
                val delta=point-ball.center
                val side=if (shaft==null) 0.0 else abs(delta dot shaft.normal())
                if (shaft!=null && (side>ball.radius*.55 || (delta dot shaft)<-ball.radius*.35)) continue
                var votes=0
                for (v in directions) {
                    fun pixel(d:Int)=f[x+dx+(v.x*d).roundToInt(),y+dy+(v.y*d).roundToInt()]
                    if ((r-2..r+2).none { val c=pixel(it); if (blocked) redInk(c) else white(c) && !ivory(c) }) continue
                    if ((r+1..r+4).any { high(pixel(it))<125 }) votes++
                }
                if (votes<11) continue
                if (!blocked && delta.length()>ball.radius*.5 &&
                    (shaft==null || (shaft dot delta.unit())<.90 || nearby.none {
                        ((it.center-point).unit() dot shaft)>.12 &&
                            abs((it.center-point).length()-it.radius-ball.radius)<ball.radius*.4
                    })) continue
                // Tie-break on real contact and shaft alignment. Picking the
                // first equal vote shifts the ring toward the top left.
                val score=votes-(side+contact)/ball.radius*2
                if (score>best) { best=score; ring=point }
            }
            if (ring==null) continue
            if (found!=null) return null
            found=Covered(i,ring,blocked,heading)
        }
        return found
    }

    /** The cloth distance transform clips disks overhanging the jaws.
     * Look across both sides of the lip for a complete rim. A cue must
     * have ivory across its face. Other disks remain anonymous. */
    internal fun lipDisk(f:Pixels,b:Bounds,balls:List<Reading>,cue:Boolean,surface:Cloth=Cloth()):Reading? {
        val r=b.h*.0295
        val pad=ceil(1.2*r).toInt()
        if (r<7 || minOf(b.l,b.t,f.w-1-b.r,f.h-1-b.b)<pad) return null
        fun offsets(scale:Double)=IntArray(directions.size) {
            val v=directions[it]*r*scale
            v.y.roundToInt()*f.w+v.x.roundToInt()
        }
        val inner=offsets(.72)
        val outer=offsets(1.18)
        val core=offsets(.42)
        var found:Reading?=null
        for (corner in PoolPhysics.pockets) {
            if (balls.any { (it.center-corner).length()<3*r/b.h }) continue
            val side=corner.x==1.0
            val extent=(1.6*r).toInt()
            var best=0
            var point:V?=null
            val horizontal=if (side) -extent..extent else 0..extent
            val vertical=if (side) (r*.65).toInt() else extent
            for (dy in 0..vertical) for (dx in horizontal) {
                if (!side && (min(dx,dy)>r*.8 || dx+dy>2*r)) continue
                val x=when (corner.x) { 0.0 -> b.l+dx; 1.0 -> b.l+b.w/2+dx; else -> b.r-dx }
                val y=if (corner.y==0.0)b.t+dy else b.b-dy
                val k=y*f.w+x
                var rim=0
                var colour=0
                var score=0
                var warm=0
                for (i in inner.indices) {
                    val a=f.rgb[k+inner[i]]
                    if (high(a)<115 || surface.matches(a)) continue
                    val z=f.rgb[k+outer[i]]
                    val contrast=distance(a,z)
                    if (contrast<120 || high(z)>105 && !surface.matches(z)) continue
                    rim++
                    if (ivory(a)) warm++
                    if (high(a)-low(a)>65) colour++
                    score+=min(250,contrast)
                }
                if (rim<12 || score<=best) continue
                if (cue) {
                    if (colour>2 || warm<9 || core.count { ivory(f.rgb[k+it]) }<9) continue
                } else if (colour<6) continue
                best=score
                point=b.point(x.toDouble(),y.toDouble())
            }
            if (point!=null) {
                if (found!=null) return null
                found=if (cue) Reading(0,point,r/b.h,.82) else Reading(null,point,r/b.h,.35)
            }
        }
        return found
    }

    private fun smallDisks(dist:IntArray,w:Int,h:Int):Map<Int,Double> {
        val seen=BooleanArray(dist.size)
        val queue=IntArray(dist.size)
        val disks=mutableMapOf<Int,Double>()
        for (start in dist.indices) {
            if (seen[start] || dist[start]==0) continue
            var n=0
            fun visit(index:Int) {
                if (dist[index]!=0 && !seen[index]) { seen[index]=true; queue[n++]=index }
            }
            visit(start)
            var k=0
            var left=w
            var right=0
            var top=h
            var bottom=0
            var sx=0
            var sy=0
            while (k<n) {
                val i=queue[k++]
                val x=i%w
                val y=i/w
                left=min(left,x); right=max(right,x)
                top=min(top,y); bottom=max(bottom,y)
                sx+=x; sy+=y
                visit(i-1); visit(i+1); visit(i-w); visit(i+w)
            }
            val radius=sqrt(n/PI)
            val width=right-left+1
            val height=bottom-top+1
            if (radius !in h*.018..h*.039 || n<width*height*.48 ||
                min(width,height)<max(width,height)*.58) continue
            val mid=((sy+n/2)/n)*w+(sx+n/2)/n
            if (dist[mid]==0) continue
            repeat(n) { dist[queue[it]]=0 }
            disks[mid]=radius
        }
        return disks
    }

    private fun paint(c:Int,tint:Int)=when (tint) {
        3 -> red(c)>=110 && red(c)-green(c)>=65 && red(c)-blue(c)>=55
        6 -> green(c)>=85 && green(c)-red(c)>=48 && green(c)-blue(c)>=42
        else -> blue(c)-red(c)>=96 && blue(c)-green(c)>=54
    }

    /** Even the number patch can be too small to produce a distance peak.
     * These three-sided shadow hints use the same grid for local and full scans. */
    private fun solidSeeds(f:Pixels,b:Bounds,region:MotionRegion?,seeds:MutableList<Int>,tint:Int) {
        val r=b.h*.0295
        if (r<6) return
        val step=(r*.42).roundToInt()
        val inner=(r*.5).roundToInt()
        val near=(r*.90).roundToInt()
        val edge=(r*1.10).roundToInt()
        val far=(r*1.30).roundToInt()
        val outer=(r*1.65).roundToInt()
        val margin=minOf(b.l,b.t,f.w-b.r,f.h-b.b)
        val pad=max(step*2,outer-margin)
        fun shadow(k:Int,d:Int):Boolean {
            val low=minOf(high(f.rgb[k+d*near]),high(f.rgb[k+d*edge]),high(f.rgb[k+d*far]))
            return high(f.rgb[k+d*inner])-low>35 && high(f.rgb[k+d*outer])-low>20
        }
        val limit=seeds.size+32
        val directions=intArrayOf(1,-1,f.w,-f.w)
        for (y in pad until b.h-pad step step) {
            val row=(b.t+y)*f.w+b.l
            val from=region?.left?.get(y) ?: 0
            val to=region?.right?.get(y) ?: b.w
            for (x in pad until min(to,b.w-pad) step step) {
                if (x<from) continue
                val k=row+x
                val c=f.rgb[k]
                if (!paint(c,tint)) continue
                if (directions.count { shadow(k,it) }<3) continue
                seeds+=y*b.w+x
                if (seeds.size>=limit) return
            }
        }
    }

    /** Reuse the blue disk search without changing the predicate used
     * for table geometry. Each colour needs its own face and rim votes. */
    private fun recoverDisks(f:Pixels,b:Bounds,balls:MutableList<Reading>,holes:List<V>,
                             seeds:List<Int>,expanded:Boolean,solids:Boolean,surface:Cloth,tint:Int) {
        val r=b.h*.0295
        if (r<6) return
        val pad=ceil(r*1.65).toInt()
        val search=ceil(r*(if (tint==2) .65 else .55)).toInt()
        fun bluePaint(c:Int)=blue(c)>red(c)+45 && blue(c)>green(c)+24
        fun offsets(scale:Double)=IntArray(rimDirections.size) { i ->
            val v=rimDirections[i]
            (v.y*r*scale).roundToInt()*f.w+(v.x*r*scale).roundToInt()
        }
        val core=offsets(.50)
        val face=offsets(.72)
        val edge=offsets(1.08)
        val rim=offsets(.95)
        val outside=offsets(1.60)
        // On red and green cloth the face itself can match the cloth.
        // Require a dark trough and paint distinct from its surroundings.
        // A hollow ring or a small white number alone is insufficient.
        fun matchingScore(k:Int):Int {
            var fill=0; var colour=0; var contrast=0; var shadow=0
            var felt=0; var distinct=0; var whiteRim=0
            for (i in face.indices) {
                val a=f.rgb[k+face[i]]
                val c=f.rgb[k+core[i]]
                val e=f.rgb[k+edge[i]]
                val z=f.rgb[k+outside[i]]
                if (white(e)) whiteRim++
                if (paint(c,tint) || white(c)) fill++
                val painted=paint(a,tint)
                if (painted) colour++
                if (high(a)-high(e)>34 && distance(a,e)>57) contrast++
                if (high(z)-high(e)>18) shadow++
                if (surface.matches(z)) {
                    felt++
                    if (painted && distance(a,z)>50 && distance(c,z)>40) distinct++
                }
            }
            if (fill<23 || colour<12 || contrast<19 || shadow<16 || felt<21 || distinct<10 || whiteRim>2) return 0
            return contrast*4+shadow*2+colour+fill
        }
        for (seed in seeds) {
            if (!expanded && balls.size>=16) break
            val sx=b.l+seed%b.w
            val sy=b.t+seed/b.w
            if (balls.any { (it.center-b.point(sx.toDouble(),sy.toDouble())).length()<.040 }) continue
            var best=0
            var centre:V?=null
            for (y in maxOf(b.t+1,sy-search,pad)..minOf(b.b-1,sy+search,f.h-1-pad)) {
                for (x in maxOf(b.l+1,sx-search,pad)..minOf(b.r-1,sx+search,f.w-1-pad)) {
                    val p=b.point(x.toDouble(),y.toDouble())
                    if (holes.any { (it-p).length()<.045 } || balls.any { (it.center-p).length()<.050 }) continue
                    val k=y*f.w+x
                    if (tint!=2) {
                        val score=matchingScore(k)
                        if (score>best) { best=score;centre=p }
                        continue
                    }
                    var blueVotes=0;var light=0;var coreLight=0;var rimLight=0;var edgeLight=0
                    var blueOutside=0;var boundary=0;var shadow=0;var score=0
                    var saturated=0
                    for (i in face.indices) {
                        val a=f.rgb[k+face[i]] and 0xffffff
                        val c=f.rgb[k+core[i]] and 0xffffff
                        val e=f.rgb[k+edge[i]] and 0xffffff
                        val z=f.rgb[k+outside[i]] and 0xffffff
                        if (bluePaint(a)) blueVotes++
                        if (solids && blue(c)-red(c)>115 && blue(c)-green(c)>65) saturated++
                        if (white(a) || white(c)) light++
                        if (white(c)) coreLight++
                        if (white(f.rgb[k+rim[i]] and 0xffffff)) rimLight++
                        if (white(e)) edgeLight++
                        if (bluePaint(z)) blueOutside++
                        val contrast=distance(a,e)
                        if (high(a)-high(e)>35 && contrast>90) {
                            boundary++
                            score+=min(250,contrast)
                        }
                        if (high(z)-high(e)>20) shadow++
                    }
                    // A white ghost ring on blue cloth has a hollow/dark
                    // centre and white outer rim. It is never another ball.
                    // Without a number patch require a filled, saturated
                    // core and a surrounding shadow on most of the rim.
                    val solid=saturated>=18 && blueVotes>=18 && boundary>=23 && shadow>=20
                    if (blueVotes<12 || (!solid && (light<4 || coreLight<8)) || rimLight>4 || edgeLight>2 ||
                        blueOutside<23 || boundary<22 || shadow<10) continue
                    score+=boundary*80+shadow*35+coreLight*12-12*(abs(x-sx)+abs(y-sy))
                    if (score>best) { best=score;centre=p }
                }
            }
            centre?.let { p ->
                // Paint colour is proven; the number/stripe identity is not.
                balls+=Reading(null,p,.0295,.35,tint=tint)
            }
        }
    }

    private fun blueStripe(f:Pixels,x:Int,y:Int,h:Int):Boolean {
        var blueVotes=0
        var light=0
        for (v in rimDirections) {
            val i=x+(v.x*h*.023).roundToInt()
            val j=y+(v.y*h*.023).roundToInt()
            if (i !in 0 until f.w || j !in 0 until f.h) return false
            val c=f[i,j]
            if (white(c)) light++
            if (!blueCloth(c) && blue(c)>red(c)+65 && blue(c)>green(c)+38) blueVotes++
        }
        return blueVotes>=12 && light>=4 && blueVotes+light>=24
    }

    // Text over the cloth can contain several white disk-like peaks.
    // Check for broad neutral strokes beyond the disk on the same line.
    private fun caption(f:Pixels,x:Int,y:Int,h:Int):Boolean {
        val step=max(1,h/190)
        fun ink(dx:Int,dy:Int):Boolean {
            val u=x+step*dx
            val v=y+step*dy
            if (u !in 0 until f.w || v !in 0 until f.h) return false
            val c=f[u,v]
            return low(c)>118 && high(c)-low(c)<46
        }
        var centre=0
        for (i in -6..6) for (j in -5..5) if (ink(i,j)) centre++
        if (centre<42) return false
        // Descenders may place the seed below the baseline of the text.
        for (offset in -5..5 step 5) {
            var left=0
            var right=0
            for (i in 8..32) for (j in -5..5) {
                if (ink(-i,j+offset)) left++
                if (ink(i,j+offset)) right++
            }
            if (left+right>=202 && max(left,right)>=129) return true
            // Fading turn banners leave round glyphs near their ends.
            // Require a second broad run of lettering well outside the
            // candidate. An isolated stripe or a thin guide cannot pass.
            if (centre>=56 && left+right>=178 && max(left,right)>=120) {
                val side=if (left>right) -1 else 1
                var extended=0
                for (i in 33..56) for (j in -5..5) if (ink(side*i,j+offset)) extended++
                if (extended>=100) return true
            }
        }
        return false
    }

    /** A projection may still contain the previous green trail across
     * today's moving cue. Test for one thin line on a filled ivory disk.
     * A coloured patch, a hollow ring or a white number cannot suffice. */
    internal fun crossedIvory(f:Pixels,x:Int,y:Int,r:Double):Boolean {
        val n=r.toInt()
        if (n<7 || minOf(x,y,f.w-1-x,f.h-1-y)<n) return false
        var count=0; var ink=0; var face=0; var other=0
        var sx=0.0; var sy=0.0; var xx=0.0; var yy=0.0; var xy=0.0
        for (j in -n..n) for (i in -n..n) {
            if (i*i+j*j>r*r*.89) continue
            val c=f[x+i,y+j]
            count++
            if (ivory(c)) face++
            else if (green(c)>200 && green(c)>red(c)+35 && green(c)>blue(c)-21 &&
                red(c)>70 && blue(c)>=128) {
                ink++
                sx+=i; sy+=j; xx+=i*i; yy+=j*j; xy+=i*j
            } else if (high(c)-low(c)>65) other++
        }
        if (face<count*.45 || ink<count*.08 || ink>count*.38 || other>count*.08) return false
        sx/=ink; sy/=ink
        xx=xx/ink-sx*sx; yy=yy/ink-sy*sy; xy=xy/ink-sx*sy
        val delta=hypot(xx-yy,2*xy)
        if ((xx+yy-delta)*.5>r*r*.045 || (xx+yy+delta)*.5<r*r*.16) return false
        val axis=atan2(2*xy,xx-yy)*.5
        val dx=-sin(axis); val dy=cos(axis)
        val centre=sx*dx+sy*dy
        if (abs(centre)>r*.44) return false
        var left=0; var right=0
        for (j in -n..n) for (i in -n..n) {
            if (i*i+j*j>r*r*.89 || !ivory(f[x+i,y+j])) continue
            val side=i*dx+j*dy-centre
            if (side>r*.23) left++
            if (side< -r*.23) right++
        }
        return min(left,right)>=count*.05
    }

    private fun classify(f: Pixels,x: Int,y: Int,r: Double,p: V,h: Int,rim: Int,glossy:Boolean,surface:Cloth,positionsOnly:Boolean): Reading? {
        var count=0
        var whites=0
        var blacks=0
        var coreDark=0
        var core=0
        var n=0
        var outerWhite=0
        var ivory=0
        var cyanPixels=0
        var clothPixels=0
        var redPixels=0
        var sr=0
        var sg=0
        var sb=0
        for (j in -r.toInt()..r.toInt()) for (i in -r.toInt()..r.toInt()) {
            if (i*i+j*j > r*r*.89) continue
            val c=f[x+i,y+j]
            count++
            if (glossy && i*i+j*j<=r*r*.40) {
                core++
                if (dark(c)) coreDark++
            }
            if (glossy && surface.matches(c)) clothPixels++
            if (glossy && red(c)>100 && red(c)>green(c)+50 && red(c)>blue(c)+45) redPixels++
            if (low(c)>152 && red(c)>=blue(c)+8 && red(c)-blue(c)<65) ivory++
            when {
                white(c) -> {
                    whites++
                    if (i*i+j*j>r*r*.46) outerWhite++
                }
                dark(c) -> blacks++
                high(c)-low(c)>45 -> {
                    if (glossy && cyan(c)) cyanPixels++
                    n++; sr+=red(c); sg+=green(c); sb+=blue(c)
                }
            }
        }
        // The red prohibition ring contains blue cloth inside the outline.
        if (clothPixels>count*.17 && redPixels>count*.14) return null
        val fraction=whites.toDouble()/count
        val edge=outerWhite.toDouble()/count
        // Live aim and play need just the paint colour. White coverage
        // still distinguishes the cue, but only numbered lab readings
        // need to classify the pattern or disambiguate a number patch.
        val stripe=!positionsOnly && ((fraction>.34 && edge>.045) ||
            (fraction>.18 && edge>.16) || (glossy && fraction>.17 && edge>.13))
        val number=when {
            (fraction>.68 || fraction>.53 && ivory>count*.35) && n<count*.10 && blacks<count*.22 -> 0
            glossy && fraction>.55 && ivory>count*.45 && edge>.17 && blacks<count*.22 &&
                cyanPixels in 1..(count*.23).toInt() && n-cyanPixels<count*.08 -> 0
            glossy && fraction>.55 && ivory>count*.42 && blacks<count*.10 &&
                edge>.16 && crossedIvory(f,x,y,r) -> 0
            blacks>count*.52 && n<count*.1 -> 8
            // A centre biased toward the blue shadow can include felt.
            // Require a separate dark core and limit non-felt chroma.
            glossy && blacks>count*.65 && coreDark>core*.80 && n-count*.10<clothPixels && n<count*.18 -> 8
            n<count*.14 || positionsOnly && rim<10 -> null
            !positionsOnly && fraction in .14..0.21 && edge>.025 && !stripe ->
                if (glossy && n>count*.55) PoolColour.solid(sr/n,sg/n,sb/n,edge) else null
            else -> {
                val rgb=(sr/n shl 16) or (sg/n shl 8) or (sb/n)
                var nearest=0
                var best=Int.MAX_VALUE
                var second=Int.MAX_VALUE
                for (it in 1..7) {
                    val base=distance(rgb,palette[it])
                    // Amber highlights can shift yellow toward orange.
                    val shaded=when (it) {
                        1 -> 0xe6aa21
                        4 -> 0x502486
                        5 -> 0xdf6111
                        7 -> 0x661b0e
                        else -> palette[it]
                    }
                    val score=when {
                        glossy -> min(base,distance(rgb,shaded))
                        it==1 -> min(base,distance(rgb,0xffb916))
                        else -> base
                    }
                    if (score<best) { second=best; best=score; nearest=it }
                    else if (score<second) second=score
                }
                if (best>140 || second-best<22) null
                else nearest + if (stripe) 8 else 0
            }
        }
        val id=number.takeUnless { positionsOnly && it!=0 }
        return Reading(id,p,(r/h).coerceIn(.014,.04),if (id==null) .35 else min(.98,.61+rim*.014),
            darkDisk=positionsOnly && id==null && blacks>count*.38 && n<count*.18,
            tint=number?.takeIf { positionsOnly && it!=0 && rim>=10 })
    }

    // The exposed yellow-to-red slot on both sides of the tip provides a
    // second, independent reference if the session began with a drawn cue.
    private fun exposedPull(f:Pixels,b:Bounds,m:Bounds):Double? {
        val gap=max(2,b.h/120)
        val left=m.l-gap
        val right=m.r+gap
        if (left<0 || right>=b.l) return null
        fun warm(c:Int)=red(c)>85 && red(c)>blue(c)+55 &&
            (green(c)>blue(c)+10 || blue(c)<30 && red(c)>green(c)*2)
        var top=m.b
        var misses=0
        var votes=0
        for (y in m.b downTo b.t) {
            if (warm(f[left,y]) && warm(f[right,y])) { top=y; misses=0; votes++ }
            else if (++misses>max(3,b.h/60)) break
        }
        val length=m.b-top
        if (length !in (b.h*.62).toInt()..(b.h*.9).toInt() || votes<length*.84 ||
            top<=b.t+gap || m.t<top || m.t>=m.b) return null
        // The lower end is pure red. Require yellow near the top as
        // independent evidence of a full scale, not a red UI background.
        val yellow=top+length/10
        if (green(f[left,yellow])<80 || green(f[right,yellow])<80) return null
        return (m.t-top).toDouble()/length
    }

    private fun controls(f:Pixels,b:Bounds):Indicators {
        // Locate the light wooden shaft and its bright tip separately from
        // meters with two calibrated caps. A shaft alone gives no force.
        var power: Double?=null
        val shafts=mutableListOf<Bounds>()
        var previousFill: Double?=null
        for (i in max(0,b.l-b.h/2) until b.l) {
            var fill: Double?=null
            var bands=0
            var previous=0
            var start=-1
            var filled=0
            var width=0
            var wood=0
            var lastWood=-1
            var tip=-1
            for (j in b.t..b.b) {
                val c=f[i,j]
                // The aiming cue can cross below the gauge. End an
                // established shaft at a gap, even when the total column
                // still has enough wood pixels to pass the density test.
                if (wood>b.h*.075 && j-lastWood>max(3,b.h/45)) tip=-1
                if (white(c)) { tip=j; wood=0 }
                if (tip>=0 && red(c)>150 && red(c)>green(c)+15 && green(c)>blue(c)+25) {
                    wood++
                    lastWood=j
                    if (wood>b.h*.075 && wood>.72*(j-tip)) {
                        val old=shafts.lastOrNull()
                        if (old?.l==i) shafts[shafts.lastIndex]=Bounds(i,tip,i,j)
                        else shafts.add(Bounds(i,tip,i,j))
                    }
                }
                if (white(c)) {
                    if (start>=0 && j-start>b.h*.35 && width>.96*(j-start) && filled>0 && bands<=2) {
                        fill=filled.toDouble()/(j-start-1)
                        val prior=previousFill
                        if (prior!=null && abs(prior-fill)<.02) power=fill
                        break
                    }
                    start=j; filled=0; width=0; bands=0; previous=0
                } else {
                    val kind=when {
                        dark(c) -> 1
                        red(c)>145 && green(c)<210 && blue(c)<95 -> 2
                        else -> 0
                    }
                    if (kind!=0) {
                        width++
                        if (kind!=previous) bands++
                        if (kind==2) filled++
                        previous=kind
                    }
                }
            }
            previousFill=fill
            if (power!=null) break
        }
        // A moving tip must have adjacent supporting columns, with both
        // ends in agreement. The bottom remains fixed as the tip travels.
        val tolerance=max(2,b.h/60)
        // Gold trim below a row of white studs on the green table can
        // outvote the real shaft, even while the game hides the slider.
        // Exclude the decorative surround next to the cloth and require
        // the fixed butt to end inside the scan. Never impose this limit
        // on the moving tip or infer a pull from a shaft alone.
        val surround=min(b.h/8,b.l/2)
        shafts.removeAll { b.l-it.l<=surround || it.b-b.t<b.h*.60 || b.b-it.b<=tolerance }
        val group=shafts.map { a -> shafts.filter {
            abs(a.l-it.l)<=b.h/24 && abs(a.t-it.t)<=tolerance && abs(a.b-it.b)<=tolerance
        } }.maxByOrNull { it.size }
        val meter=group?.takeIf { it.size>=max(2,b.h/180) }?.let {
            val middle=it.size/2
            Bounds(it.first().l,it.map { s->s.t }.sorted()[middle],it.last().r,it.map { s->s.b }.sorted()[middle])
        }
        val measured=meter?.takeIf { it.w in 1..b.h/16 && it.w<2*group.size }
        return Indicators(power=power,meter=measured,pull=measured?.let { exposedPull(f,b,it) })
    }

    // Some skins dim the guide while the power bar is hidden. A grey
    // centre alone is not evidence: require the two dark borders of the
    // narrow painted line. This fallback never supplies an idle gauge.
    private fun outlinedGrey(f:Pixels,x:Int,y:Int,axis:V,r:Int):Boolean {
        val c=f[x,y]
        if (low(c)<122 || high(c)-low(c)>38) return false
        for (offset in max(2,r/6)..max(3,r/4)) {
            val dx=(axis.y*offset).roundToInt()
            val dy=(axis.x*offset).roundToInt()
            if (x !in abs(dx) until f.w-abs(dx) || y !in abs(dy) until f.h-abs(dy)) continue
            if (max(high(f[x+dx,y-dy]),high(f[x-dx,y+dy]))<low(c)-48) return true
        }
        return false
    }

    /** Refine the 1° search using the centre of the bright shaft. On a
     * long shot one bin can move the ghost by more than half a radius. */
    private fun shaft(f:Pixels,b:Bounds,x:Int,y:Int,r:Int,coarse:Pair<Double,Int>,dim:Boolean):Pair<Double,Int> {
        val v=V.direction(coarse.first)
        val n=v.normal()
        var sum=0.0
        var norm=0.0
        var hits=0
        val last=coarse.second-2*r
        for (d in 2*r..last step 2) {
            var offset=0.0
            var count=0
            val width=max(3,r/2)
            for (t in -width..width) {
                val i=x+(d*v.x+t*n.x).roundToInt()
                val j=y+(d*v.y+t*n.y).roundToInt()
                if (i in b.l until b.r && j in b.t until b.b && (white(f[i,j]) || dim && outlinedGrey(f,i,j,v,r))) {
                    count++
                    offset+=t
                }
            }
            if (count !in 1..width+1) continue
            sum+=offset/count*d
            norm+=d.toDouble()*d
            hits++
        }
        if (hits<r || hits*4<last-2*r) return coarse
        val correction=Math.toDegrees(atan(sum/norm))
        return if (abs(correction)>1.5) coarse else (coarse.first+correction+360)%360 to coarse.second
    }

    /** A short outlined white guide sometimes continues through the target.
     * Fit its centre line only if it agrees with the collision normal. The
     * guide is evidence of direction, never speed or a measured outcome. */
    fun outgoing(f:Pixels,b:Bounds,target:Reading,ghost:V):V? =
        outlinedRay(f,b,target.center,target.radius,(target.center-ghost).unit(),true,(target.center-ghost).length()*b.h)

    /** Sample each image pixel once. Sampling a rounded ray instead can
     * repeat the same pixel and rotate a short diagonal branch by several
     * degrees. Require a dark outline on both sides and a long, thin fit. */
    private fun branch(f:Pixels,x:Double,y:Double,r:Int,v:V,offset:Double=0.0):V? {
        val n=v.normal()
        val span=5*r
        val endX=x+v.x*span
        val endY=y+v.y*span
        val pad=2*r
        val dx=IntArray(4){ (n.x*(it+1)).roundToInt() }
        val dy=IntArray(4){ (n.y*(it+1)).roundToInt() }
        var count=0
        var sum=0.0
        var side=0.0
        var cross=0.0
        var norm=0.0
        var scatter=0.0
        for (j in max(4,min(y,endY).toInt()-pad)..min(f.h-5,max(y,endY).toInt()+pad)) {
            for (i in max(4,min(x,endX).toInt()-pad)..min(f.w-5,max(x,endX).toInt()+pad)) {
                val c=f[i,j]
                if (low(c)<=160 || high(c)-low(c)>=72) continue
                val a=(i-x)*v.x+(j-y)*v.y
                val t=(i-x)*n.x+(j-y)*n.y
                if (a<r*.8 || a>span || abs(t)>r*.36+.28*a) continue
                if (dx.indices.none { high(f[i+dx[it],j+dy[it]])<140 } ||
                    dx.indices.none { high(f[i-dx[it],j-dy[it]])<140 }) continue
                count++
                sum+=a
                side+=t
                cross+=t*a
                norm+=a*a
                scatter+=t*t
            }
        }
        if (count<max(10,r+3)) return null
        val den=norm-sum*sum/count
        if (den<count*r*r*.25) return null
        val slope=(cross-sum*side/count)/den
        val deviation=(scatter-side*side/count-den*slope*slope)/count
        if (abs(slope)>.32 || deviation>max(.8,r*r*.008) || abs(side-sum*slope)>count*r*.34) return null
        val fit=(cross+offset*side)/(norm+2*offset*sum+count*offset*offset)
        return (v+n*fit).unit()
    }

    /** Fit one narrow, dark-edged painted branch outside its origin, not
     * any bright ball number or the incoming shaft through the ghost. */
    private fun outlinedRay(f:Pixels,b:Bounds,origin:V,radius:Double,v:V,objectLine:Boolean=false,offset:Double=0.0):V? {
        if(v==V.ZERO)return null
        val n=v.normal()
        val r=(radius*b.h).roundToInt()
        if (r<6) return null
        val x=b.l+origin.x*b.w/2
        val y=b.t+origin.y*b.h
        if (objectLine) branch(f,x,y,r,v,offset)?.let { return it }
        var count=0
        var along=0.0
        var side=0.0
        var sum=0.0
        var norm=0.0
        var scatter=0.0
        var outer=0
        fun pixel(d:Int,t:Int):Int? {
            val i=(x+v.x*d+n.x*t).roundToInt()
            val j=(y+v.y*d+n.y*t).roundToInt()
            return if (i in 0 until f.w && j in 0 until f.h) f[i,j] else null
        }
        for (d in (if(objectLine)max(2,r/4) else r)..r*5) {
            val half=r/2+d/4
            var start=0
            var stop=0
            var hits=0
            for (t in -half..half) {
                if (!white(pixel(d,t) ?: continue)) continue
                if (hits++==0) start=t
                stop=t
            }
            if (hits !in 1..max(3,r/2) || stop-start+1!=hits) continue
            fun outline(t:Int,dir:Int)=(1..max(2,r/4)).any {
                high(pixel(d,t+dir*it) ?: 0xffffff)<140
            }
            if (!outline(start,-1) || !outline(stop,1)) continue
            val m=(start+stop)*.5
            if(d>=r*.65)outer++
            count++
            along+=d
            side+=m
            sum+=m*d
            norm+=d*d
            scatter+=m*m
        }
        if (count<max(5,r/2) || objectLine && outer<3) return null
        val denom=norm-along*along/count
        if (denom<count*3.0) return null
        val slope=(sum-along*side/count)/denom
        val deviation=(scatter-side*side/count-denom*slope*slope)/count
        if (abs(slope)>.36 || deviation>.9 || abs((side-along*slope)/count)>max(3.0,r*.33)) return null
        // Fit from the observed contact ring through the short stub.
        val fit=(sum+offset*side)/(norm+2*offset*along+count*offset*offset)
        return (v+n*fit).unit()
    }

    private fun whiteContact(f:Pixels,b:Bounds,balls:List<Reading>,cue:Reading,ghost:V,
                             incoming:V=(ghost-cue.center).unit()):WhiteContact? {
        val near=balls.indices.filter { i ->
            val target=balls[i]
            target!==cue && (target.center-cue.center dot incoming)>0 &&
                abs((target.center-ghost).length()-cue.radius-target.radius)<=max(3.0/b.h,cue.radius*.45)
        }
        // At a close pair the ring alone can touch both outlines. Require
        // exactly one independent painted branch to disambiguate them.
        val index=near.singleOrNull() ?: near.singleOrNull { i ->
            val b0=balls[i]
            val v=(b0.center-ghost).unit()
            (v dot incoming)>.15 && branch(f,b.l+b0.center.x*b.w/2,b.t+b0.center.y*b.h,
                (b0.radius*b.h).roundToInt(),v)!=null
        } ?: return null
        val target=balls[index]
        val normal=(target.center-ghost).unit()
        val tangent=normal.normal().let { if((it dot incoming)>=0)it else it*-1.0 }
        val cueAxis=if((incoming dot tangent)>.11)outlinedRay(f,b,ghost,cue.radius,tangent) else null
        val observed=outgoing(f,b,target,ghost)
        val perpendicular=cueAxis?.normal()?.let { if ((it dot normal)<0) it*-1.0 else it }
        val objectAxis=if (observed!=null && perpendicular!=null && (perpendicular dot observed)>.98)
            // The cue stub is shorter and supplies only a cross-check.
            (observed*3.0+perpendicular).unit() else observed
        return WhiteContact(index,ghost,cueAxis,objectAxis)
    }

    /** On very short shots the contact ring overlaps the cue ball.
     * Require an actual wooden shaft pointing to that ring AND two
     * independently visible exit branches. A remote stripe alone is unsafe. */
    private fun closeGuide(f:Pixels,b:Bounds,balls:List<Reading>,cue:Reading,ui:Indicators,overlap:Covered?):Indicators? {
        val x=(b.l+cue.center.x*b.w/2).roundToInt()
        val y=(b.t+cue.center.y*b.h).roundToInt()
        val r=(cue.radius*b.h).roundToInt()
        val angle=overlap?.heading ?: woodHeading(f,x,y,r) ?: return null
        return shortContact(f,b,balls,cue,ui,overlap,angle,x,y,r)
    }

    private fun woodHeading(f:Pixels,x:Int,y:Int,r:Int):Double? {
        if (r<6) return null
        var best=0
        var angle=0.0
        for ((index,v) in degrees.withIndex()) {
            var count=0
            var gaps=0
            for (d in 3*r..30*r) {
                val i=x+(d*v.x).roundToInt()
                val j=y+(d*v.y).roundToInt()
                if (i !in 0 until f.w || j !in 0 until f.h) break
                val c=f[i,j]
                if (woodPixel(c)) {
                    count++
                    gaps=0
                } else if (++gaps>if (count<r) 11*r else r/2) break
            }
            if (count>best) { best=count; angle=(index+180)%360.0 }
        }
        return angle.takeIf { best>=5*r }
    }

    private fun shortContact(f:Pixels,b:Bounds,balls:List<Reading>,cue:Reading,ui:Indicators,
                             overlap:Covered?,angle:Double,x:Int,y:Int,r:Int):Indicators? {
        if (overlap!=null) {
            if (overlap.blocked) return null
            val axis=V.direction(angle)
            val delta=overlap.ring-cue.center
            if ((delta dot axis)<-cue.radius*.4 || abs(delta dot axis.normal())>cue.radius*.6) return null
            val guide=whiteContact(f,b,balls,cue,overlap.ring,axis) ?: return null
            if (guide.cueExit!=null && guide.objectExit!=null)
                return ui.copy(aimAngle=angle,contact=overlap.ring,guide=guide)
            // A one-pixel ring fit error can clip a very short branch.
            // Retry only inside this outline and never change target.
            for (i in 0 until 8) {
                val point=overlap.ring+directions[i*2]*(1.0/b.h)
                val refined=whiteContact(f,b,balls,cue,point,axis) ?: continue
                if (refined.target==guide.target && refined.cueExit!=null && refined.objectExit!=null)
                    return ui.copy(aimAngle=angle,contact=point,guide=refined)
            }
            // Near a full hit the white's exit can end inside the ring.
            // The object ray confirms contact, not the incoming angle.
            // Use only the measured stick to turn away. Never arm power.
            val target=balls[guide.target]
            if (ui.meter!=null && overlap.heading!=null &&
                singleExitAligned(cue,target,guide,axis))
                return ui.copy(aimAngle=angle,cueAngle=angle,contact=overlap.ring,guide=guide,aimOnly=true)
            return null
        }
        val ghost=ghostRing(f,b,x,y,r,angle,null,true,overlap=true) ?: return null
        val guide=whiteContact(f,b,balls,cue,ghost) ?: return null
        if (guide.cueExit==null || guide.objectExit==null ||
            ((ghost-cue.center).unit() dot V.direction(angle))<.96) return null
        return ui.copy(aimAngle=angle,contact=ghost,guide=guide)
    }

    internal fun singleExitAligned(cue:Reading,target:Reading,guide:WhiteContact,axis:V):Boolean {
        val ray=guide.objectExit ?: return false
        val delta=guide.centre-cue.center
        val normal=target.center-guide.centre
        return guide.cueExit==null && (delta dot axis) in 0.0..cue.radius*1.12 &&
            abs(delta dot axis.normal())<=cue.radius*.35 &&
            abs(normal.length()-cue.radius-target.radius)<=cue.radius*.28 &&
            (normal.unit() dot ray)>.985 && (ray dot axis)>.95
    }

    /** Search the real outlined contact circle near the measured shaft.
     * Both radial coverage and a hollow interior are required; the centre
     * may be slightly off the initial one-degree heading. */
    private fun ghostRing(f:Pixels,b:Bounds,x:Int,y:Int,r:Int,angle:Double,far:Int?,short:Boolean,overlap:Boolean=false,nearLip:Boolean=false):V? {
        val v=V.direction(angle);val n=v.normal()
        val lo=if (overlap) r/2 else if(short)max(r+3,2*r-3) else max(r+3,requireNotNull(far)-3*r)
        val hi=when {
            overlap -> 3*r
            short -> 8*r
            nearLip -> requireNotNull(far)+r
            else -> 2*b.h
        }
        var best=Int.MIN_VALUE
        var result:V?=null
        val maxSide=if (nearLip) 2*r else max(3,r)
        for(d in lo..hi)for(t in -maxSide..maxSide){
            val cx=x+v.x*d+n.x*t;val cy=y+v.y*d+n.y*t
            if(cx<b.l-r || cy<b.t-r || cx>b.r+r || cy>b.b+r)continue
            fun at(px:Double,py:Double):Int {
                val i=px.roundToInt();val j=py.roundToInt()
                return if(i in 0 until f.w && j in 0 until f.h)f[i,j] else 0
            }
            // Quick cardinal prefilter avoids a full ring search on cloth.
            var quick=0
            for(k in 0 until 32 step 4) {
                val dir=rimDirections[k]
                if((max(2,r-2)..r+2).any { rr->white(at(cx+dir.x*rr,cy+dir.y*rr)) })quick++
            }
            if(quick<5)continue
            var rim=0;var core=0;var outlined=0
            for(k in 0 until 32){
                val dir=rimDirections[k]
                if(white(at(cx+dir.x*r*.52,cy+dir.y*r*.52)))core++
                var found=false
                for(rr in max(2,r-2)..r+2) {
                    if(white(at(cx+dir.x*rr,cy+dir.y*rr))) {
                        found=true
                        if((1..3).any { e->high(at(cx+dir.x*(rr+e),cy+dir.y*(rr+e)))<116 }) outlined++
                        break
                    }
                }
                if(found)rim++
            }
            if (overlap) {
                if (rim>=22 && core<=19 && outlined>=14) {
                    val score=rim*5+outlined*2-core*3-abs(t)*3
                    if (score>best) { best=score; result=b.point(cx,cy) }
                }
                continue
            }
            if(rim<21 || core>11 || outlined<12)continue
            val heading=V(cx-x,cy-y).unit()
            val span=V(cx-x,cy-y).length().roundToInt()
            var support=0;var checked=0
            fun connected(c:Int)=white(c) || cyan(c)
            for(back in r+2..min(3*r,span-r-1)) {
                checked++
                if((-1..1).any { off->connected(at(cx-heading.x*back+heading.normal().x*off,cy-heading.y*back+heading.normal().y*off)) })support++
            }
            if(checked<3 || support*4<checked*3)continue
            // A distant circle must be connected by the actual shaft, not
            // another ball's number on a similar bearing.
            var chain=0;var steps=0
            val transverse=heading.normal()
            for(a in r+2..span-r-1 step max(1,r/2)) {
                steps++
                if((-2..2).any { off->connected(at(x+heading.x*a+transverse.x*off,y+heading.y*a+transverse.y*off)) })chain++
            }
            if(steps==0 || chain*4<steps*3)continue
            val score=rim*5+outlined*2-core*3-abs(t)*2
            if(score>best){best=score;result=b.point(cx,cy)}
        }
        return result?.let { refineRing(f,b,it,r) }
    }

    /** A coarse scan can put the centre on either side of a thick rim.
     * Opposite arcs of the original white ring constrain the centre to
     * subpixel precision. Refit only an already verified ring. */
    private fun refineRing(f:Pixels,b:Bounds,initial:V,r:Int):V {
        if (r<7) return initial
        val x=b.l+initial.x*b.w/2
        val y=b.t+initial.y*b.h
        var cx=x
        var cy=y
        var radius=r.toDouble()
        val pad=r+4
        repeat(3) {
            var xx=0.0; var xy=0.0; var yy=0.0
            var sx=0.0; var sy=0.0; var sr=0.0
            var xr=0.0; var yr=0.0; var count=0
            for (j in max(0,y.toInt()-pad)..min(f.h-1,y.toInt()+pad)) {
                for (i in max(0,x.toInt()-pad)..min(f.w-1,x.toInt()+pad)) {
                    if (!white(f[i,j])) continue
                    val dx=i-cx; val dy=j-cy
                    val d2=dx*dx+dy*dy
                    if (abs(d2-radius*radius)>radius*5.5) continue
                    count++
                    sx+=dx; sy+=dy; sr+=d2
                    xx+=dx*dx; xy+=dx*dy; yy+=dy*dy
                    xr+=dx*d2; yr+=dy*d2
                }
            }
            if (count<4*r) return initial
            // Solve 2*offset dot pixel + constant = squared distance.
            xx-=sx*sx/count; yy-=sy*sy/count; xy-=sx*sy/count
            xr-=sx*sr/count; yr-=sy*sr/count
            val det=xx*yy-xy*xy
            if (det<.1*(xx+yy)*(xx+yy)) return initial
            val dx=(xr*yy-yr*xy)/(2*det)
            val dy=(yr*xx-xr*xy)/(2*det)
            radius=sqrt((sr-2*(dx*sx+dy*sy))/count+dx*dx+dy*dy)
            cx+=dx; cy+=dy
            if (abs(radius-r)>2 || hypot(cx-x,cy-y)>3) return initial
        }
        return b.point(cx,cy)
    }

    // Each chord through the red mark measures one component of
    // its displacement. A score badge may cover part of the left rim.
    // Take the median of the axial and two diagonal-pair estimates.
    private fun estimateSpin(extent:(V)->Int,diameter:Double):V? {
        fun shift(v:V)=(extent(v*-1.0)-extent(v))/diameter
        val axial=V(shift(V(1.0,0.0)),shift(V(0.0,1.0)))
        fun pair(axis:V)=axis*shift(axis)+axis.normal()*shift(axis.normal())
        val a=pair(rimDirections[3])
        val b=pair(rimDirections[5])
        fun median(x:Double,y:Double,z:Double)=x+y+z-minOf(x,y,z)-maxOf(x,y,z)
        val offset=V(median(axial.x,a.x,b.x),-median(axial.y,a.y,b.y))
        return offset.takeIf { it.length()<=1 }?.let { if (it.length()<.10) V.ZERO else it }
    }

    /** The wide translucent ball-in-hand halo moves with the cue.
     * Compare both sides of its rim on independent cloth sectors, so
     * a bright ball, a guide or a gradual felt gradient is insufficient. */
    internal fun placementHalo(f:Pixels,b:Bounds,x:Int,y:Int,surface:Cloth=Cloth()):Boolean {
        if (b.h<190) return false
        var votes=0
        for (v in rimDirections) {
            val i=x+(v.x*b.h*.153).roundToInt()
            val j=y+(v.y*b.h*.153).roundToInt()
            val u=x+(v.x*b.h*.178).roundToInt()
            val w=y+(v.y*b.h*.178).roundToInt()
            if (u !in b.l until b.r || w !in b.t until b.b) continue
            val inside=f[i,j]
            val outside=f[u,w]
            if (!surface.matches(outside)) continue
            if (surface.blue) {
                if (blue(inside)>green(inside) && green(inside)>red(inside)+20 &&
                    red(inside)-red(outside)>=15 && green(inside)-green(outside)>=6) votes++
            } else if (low(inside)-low(outside)>=15 && high(inside)-high(outside)>=6) votes++
        }
        return votes>=15
    }

    // The farthest coloured pixel can be on the edge of a short cue.
    // Fit the centres of narrow wood cross-sections with a free intercept
    // so that a small error in the cue ball centre cannot tilt the shaft.
    internal fun cueAxis(f:Pixels,x:Int,y:Int,r:Int,wood:Pair<Double,Int>)=
        fitCueAxis(f,x,y,r,wood) ?: wood.first

    private fun fitCueAxis(f:Pixels,x:Int,y:Int,r:Int,wood:Pair<Double,Int>):Double? {
        val (heading,end)=wood
        if (r<6) return null
        val v=V.direction(heading)
        val n=v.normal()
        val width=r*3/4
        var count=0
        var sum=0.0
        var side=0.0
        var norm=0.0
        var cross=0.0
        var scatter=0.0
        for (d in 2*r..min(end,16*r)) {
            var lo=width
            var hi=-width
            var hits=0
            for (t in -width..width) {
                val i=x+(d*v.x+t*n.x).roundToInt()
                val j=y+(d*v.y+t*n.y).roundToInt()
                if (i !in 0 until f.w || j !in 0 until f.h) continue
                if (woodPixel(f[i,j])) {
                    lo=min(lo,t)
                    hi=max(hi,t)
                    hits++
                }
            }
            if (lo==-width || hi==width || hits !in 2..r*2/3 || hi-lo>hits) continue
            val offset=(lo+hi)*.5
            count++
            sum+=d
            side+=offset
            norm+=d.toDouble()*d
            cross+=offset*d
            scatter+=offset*offset
        }
        if (count<2*r) return null
        val spread=norm-sum*sum/count
        if (spread<count*r*r*.50) return null
        val slope=(cross-side*sum/count)/spread
        val shift=(side-slope*sum)/count
        val residual=(scatter-side*side/count-slope*slope*spread)/count
        val correction=Math.toDegrees(atan(slope))
        if (abs(shift)>.35*r || residual>1.0 || abs(correction)>4) return null
        return (heading+correction+360)%360
    }

    private fun woodPixel(c:Int)=red(c)>100 && red(c)>green(c)+14 &&
        green(c)>blue(c)+12 && green(c)*3>red(c)

    private fun indicators(f: Pixels,b: Bounds,cue: Reading?,lip:Reading?,surface:Cloth,measured:Indicators?=null): Indicators {
        val controls=measured ?: controls(f,b)
        if (cue==null) return controls
        val x=(b.l+cue.center.x*b.w/2).roundToInt()
        val y=(b.t+cue.center.y*b.h).roundToInt()
        val r=max(2,(cue.radius*b.h).roundToInt())
        if (placementHalo(f,b,x,y,surface)) return controls.copy(placing=true)
        val dim=!surface.blue && controls.meter==null
        var nearby:Int?=null
        var length=0
        fun line(light: Boolean,expected:Double?=null): Pair<Double,Int>? {
            var best=0
            var heading=0
            for (a in 0 until 360) {
                if (expected!=null && abs((a-expected+540)%360-180)>5) continue
                val v=degrees[a]
                var hit=0
                var whites=0
                var gaps=0
                var far=0
                for (d in (if (light) 2*r else max(2,r*3/2))..2*b.h) {
                    val i=x+(v.x*d).roundToInt()
                    val j=y+(v.y*d).roundToInt()
                    if (i !in 0 until f.w || j !in 0 until f.h ||
                        light && (i !in b.l..b.r || j !in b.t..b.b)) break
                    var match=false
                    for (off in -1..1) {
                        val xx=(i-v.y*off).roundToInt()
                        val yy=(j+v.x*off).roundToInt()
                        if (xx !in 0 until f.w || yy !in 0 until f.h) continue
                        val c=f[xx,yy]
                        if (light) {
                            // Cyan can bridge a covered part of the shaft,
                            // but the overlay cannot establish aim on its own.
                            if (white(c) || dim && outlinedGrey(f,xx,yy,v,r)) { whites++; match=true; break }
                            if (cyan(c)) match=true
                        } else if (woodPixel(c)) {
                            match=true
                            break
                        }
                    }
                    if (match) { hit++; far=d; gaps=0 } else if (++gaps>max(2,if (light || hit>0) r/2 else if (expected==null) r else 10*r)) break
                }
                if (light && whites<max(3,hit/3)) continue
                if (light && hit>=r && hit>length && far<=8*r) {
                    nearby=a
                    length=hit
                }
                if (hit>=r*3 && far>best) { best=far; heading=a }
            }
            return if (best>=r*4) heading.toDouble() to best else null
        }
        val coarse=if (white(f[(b.l+b.w/3),b.t+b.h/2]) &&
            white(f[b.l+b.w/4,b.t+b.h/3])) null else line(true)?.let { shaft(f,b,x,y,r,it,dim) }
        val cueAngle=line(false,coarse?.let { (it.first+180)%360 })?.let { (cueAxis(f,x,y,r,it)+180)%360 }?.takeIf {
            coarse==null || abs((coarse.first-it+540)%360-180)<6
        }
        // Near shots have too few shaft pixels for the long-line detector.
        // The ring can promote the aim only when actual white pixels support it.
        var contact=if(coarse!=null)ghostRing(f,b,x,y,r,coarse.first,coarse.second,false)
            else (cueAngle ?: nearby?.toDouble())?.let { ghostRing(f,b,x,y,r,it,null,true) }
        // Overlapping guide ink can interrupt the long shaft before
        // the corner. A second search still needs a real, connected ring.
        if (contact==null && lip!=null && coarse!=null) {
            val delta=lip.center-cue.center
            val axis=V.direction(coarse.first)
            if ((delta dot axis)>4*cue.radius && abs(delta dot axis.normal())<=3*cue.radius) {
                val range=(delta.length()*b.h).roundToInt()
                contact=ghostRing(f,b,x,y,r,delta.degrees(),range,false,nearLip=true)
                    ?.takeIf { abs((it-lip.center).length()-cue.radius-lip.radius)<cue.radius*.45 }
            }
        }
        val aim=contact?.let { (it-cue.center).degrees().let { a->(a+360)%360 } } ?: coarse?.first
        // Red spin marker inside a measured white circle in the top right UI.
        var spin: V?=null
        var spinButton:V?=null
        val points=mutableListOf<V>()
        fun pearl(c: Int)=low(c)>103 && high(c)-low(c)<49
        for (j in max(0,b.t-b.h/2) until b.t) for (i in b.r until min(f.w,b.r+b.h*2/5)) {
            val c=f[i,j]
            if (red(c)>118 && red(c)-green(c)>48 && red(c)-blue(c)>48 &&
                i>=r && i+r<f.w && j>=r && j+r<f.h &&
                pearl(f[i-r,j]) && pearl(f[i+r,j]) && pearl(f[i,j-r]) && pearl(f[i,j+r]))
                points+=V(i.toDouble(),j.toDouble())
            if (points.size>r*r*5) break
        }
        if (points.size in 3..r*r*5) {
            val center=points.reduce(V::plus)*(1.0/points.size)
            fun extent(step: V): Int {
                var last=0
                for (d in 1..r*6) {
                    val q=center+step*d.toDouble()
                    if (q.x.toInt() !in 0 until f.w || q.y.toInt() !in 0 until f.h) break
                    if (pearl(f[q.x.roundToInt().coerceIn(0,f.w-1),q.y.roundToInt().coerceIn(0,f.h-1)])) last=d
                    else if (last!=0 && d>r) break
                }
                return last
            }
            val l=extent(V(-1.0,0.0)); val right=extent(V(1.0,0.0))
            val t=extent(V(0.0,-1.0)); val bottom=extent(V(0.0,1.0))
            val diameter=(l+right+t+bottom)/2.0
            val compact=points.all { (it-center).length()<diameter*.22 }
            if (compact && minOf(l,right,t,bottom)>0 && diameter in r*2.2..r*9.0 && abs(l+right-t-bottom)<diameter*.25) {
                spin=estimateSpin(::extent,diameter)
                if (spin!=null) spinButton=center+V((right-l)*.5,(bottom-t)*.5)
            }
        }
        return controls.copy(cueAngle=cueAngle,aimAngle=aim,contact=contact,spin=spin,spinButton=spinButton)
    }
}
