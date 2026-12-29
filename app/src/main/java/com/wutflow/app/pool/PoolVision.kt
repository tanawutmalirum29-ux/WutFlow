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
internal data class Reading(val number: Int?, val center: V, val radius: Double, val confidence: Double)
internal data class Indicators(
    val cueAngle: Double? = null, val aimAngle: Double? = null, val contact: V? = null,
    val power: Double? = null, val spin: V? = null, val meter: Bounds? = null
)
internal data class Detection(
    val table: Bounds, val pockets: List<V>, val balls: List<Reading>, val ui: Indicators
) {
    val known get() = balls.mapNotNull { b -> b.number?.let { Ball(it,b.center,b.radius) } }
    val confidence = balls.minOfOrNull { it.confidence } ?: 0.0
    val ready get() = pockets.size == 6 && confidence >= .74 && known.size == balls.size &&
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
        val range=blue(c)-red(c)
        return range>=48 && blue(c)>=94 && green(c)<=blue(c)+6 &&
            (green(c)-red(c))*100>=range*57
    }

    // If a cushion has the same hue as the cloth, find its inner seam. Only
    // adjust opposite edges with consistent measured dark transitions.
    private fun inside(f: Pixels, outer: Bounds): Bounds {
        fun seam(horizontal: Boolean,reverse: Boolean): Int {
            val along=if (horizontal) outer.w else outer.h
            val origin=if (horizontal) outer.t else outer.l
            val end=if (horizontal) outer.b else outer.r
            val dir=if (reverse) -1 else 1
            val edge=if (reverse) end else origin
            fun brightness(i: Int,d: Int): Int {
                val c=if (horizontal) f[outer.l+i,edge+d*dir] else f[edge+d*dir,outer.t+i]
                return green(c)+blue(c)
            }
            var best=0
            var count=14
            for (d in max(2,outer.h/55)..outer.h/16) {
                var votes=0
                for (j in 0 until 40) {
                    val i=along*(j+5)/50
                    if (brightness(i,d-1)-brightness(i,d+1)>48) votes++
                }
                if (votes>count) { best=d; count=votes }
            }
            return best
        }
        val l=seam(false,false); val r=seam(false,true)
        val t=seam(true,false); val b=seam(true,true)
        val sides=min(l,r)>0 && abs(l-r)<=outer.h/60
        val ends=min(t,b)>0 && abs(t-b)<=outer.h/60
        return Bounds(outer.l+if (sides) l else 0, outer.t+if (ends) t else 0,
            outer.r-if (sides) r else 0,outer.b-if (ends) b else 0)
    }

    fun detect(f: Pixels): Detection? {
        if (f.w<200 || f.h<100 || f.w>4096 || f.h>4096) return null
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
        if (!pale && most< f.w*f.h/1400) return null
        val blueTable=blueCloth(cloth)
        val redTable=red(cloth)>green(cloth)*3 && red(cloth)>blue(cloth)*3
        val greenTable=green(cloth)>red(cloth)+40 && green(cloth)>blue(cloth)+24
        fun felt(x: Int, y: Int): Boolean {
            val c=f[x,y]
            if (pale) return low(c)>128 && high(c)-low(c)<42 && blue(c)>=red(c)
            if (blueTable) return blueCloth(c)
            if (redTable) return red(c) in 66..211 && max(green(c),blue(c))<red(c)*.29
            if (greenTable) return green(c)>65 && red(c)<green(c)*.42 && blue(c)<green(c)*.72
            return distance(c,cloth)<53
        }
        val rows = IntArray(f.h)
        val cols = IntArray(f.w)
        for (y in 0 until f.h step 2) for (x in 0 until f.w step 2) {
            if (felt(x,y)) { rows[y]++; cols[x]++ }
        }
        fun band(counts: IntArray): IntRange? {
            val cut = counts.maxOrNull()!! * .55
            var begin = -1
            var best = IntRange.EMPTY
            for (i in 0..counts.size+1 step 2) {
                if (i < counts.size && counts[i] > cut) {
                    if (begin<0) begin=i
                } else if (begin>=0) {
                    if (i-begin>best.last-best.first+1) best=begin until i
                    begin=-1
                }
            }
            return best.takeUnless { it.isEmpty() }
        }
        val xs = band(cols) ?: return null
        val ys = band(rows) ?: return null
        val outer = Bounds(xs.first,ys.first,min(f.w-1,xs.last),min(f.h-1,ys.last))
        if (outer.h < 95 || outer.w < f.w*.44) return null
        val box=inside(f,outer)
        val h = box.h
        if (h<95 || box.w.toDouble()/h !in 1.76..2.24 || box.w < f.w*.44) return null
        val holes = mutableListOf<V>()
        val search = (h*.09).roundToInt()
        for (y in listOf(box.t,box.b)) for (x in listOf(box.l,(box.l+box.r)/2,box.r)) {
            var sx = 0L
            var sy = 0L
            var n = 0
            for (j in max(0,y-search)..min(f.h-1,y+search))
                for (i in max(0,x-search)..min(f.w-1,x+search)) {
                    if (high(f[i,j])>=48) continue
                    n++; sx+=i; sy+=j
                }
            if (n !in (h*h*.0016).toInt()..(h*h*.015).toInt()) continue
            val cx = sx.toDouble()/n
            val cy = sy.toDouble()/n
            val radius = sqrt(n/PI)*.67
            var support = 0
            for (k in 0 until 16) {
                val a = k*PI/8
                val i = (cx+cos(a)*radius).roundToInt()
                val j = (cy+sin(a)*radius).roundToInt()
                if (i in 0 until f.w && j in 0 until f.h && dark(f[i,j])) support++
            }
            if (support>=13 && dark(f[cx.roundToInt(),cy.roundToInt()]))
                holes += box.point(cx,cy)
        }
        if (holes.size<4) return null
        // Chamfer distance peaks retain individual centres when balls touch.
        val w = box.w
        val dist = IntArray(w*h)
        for (y in 1 until h-1) for (x in 1 until w-1) {
            if (felt(x+box.l,y+box.t)) continue
            val i=y*w+x
            dist[i]=min(min(dist[i-1],dist[i-w])+3,min(dist[i-w-1],dist[i-w+1])+4)
        }
        for (y in h-2 downTo 1) for (x in w-2 downTo 1) {
            val i=y*w+x
            if (dist[i]!=0) dist[i]=min(dist[i],min(min(dist[i+1],dist[i+w])+3,
                min(dist[i+w-1],dist[i+w+1])+4))
        }
        val candidates = mutableListOf<Int>()
        for (i in w+1 until dist.size-w-1) {
            val d=dist[i]
            if (d < h*.057 || d>h*.12 || d<dist[i-1] || d<=dist[i+1] ||
                d<dist[i-w] || d<=dist[i+w]) continue
            candidates += i
            if (candidates.size>150) return null
        }
        val balls = mutableListOf<Reading>()
        for (i in candidates.sortedByDescending { dist[it] }) {
            val x=box.l+i%w
            val y=box.t+i/w
            val p=box.point(x.toDouble(),y.toDouble())
            val radius=dist[i]/3.0
            if (holes.any { (it-p).length()<.043 } || balls.any { (it.center-p).length()<it.radius*1.6 }) continue
            var rim=0
            for (k in 0 until 32) {
                val a=k*PI/16
                val xx=(x+radius*1.29*cos(a)).roundToInt()
                val yy=(y+radius*1.29*sin(a)).roundToInt()
                if (xx in box.l..box.r && yy in box.t..box.b && felt(xx,yy)) rim++
            }
            if (rim<10) continue
            val reading=classify(f,x,y,radius,p,h,rim)
            if (reading.number==0 && radius/h<.0215) balls+=reading.copy(number=null,confidence=.35)
            else balls+=reading
            if (balls.size>16) return null
        }
        // Duplicate identities are ambiguous even when both outlines are good.
        val unique=balls.map { b ->
            if (b.number!=null && balls.count { it.number==b.number }>1)
                b.copy(number=null,confidence=.35) else b
        }
        val cue=unique.singleOrNull { it.number==0 }
        return Detection(box,holes,unique,if (cue==null) Indicators() else indicators(f,box,cue))
    }

    private fun classify(f: Pixels,x: Int,y: Int,r: Double,p: V,h: Int,rim: Int): Reading {
        var count=0
        var whites=0
        var blacks=0
        var n=0
        var outerWhite=0
        var sr=0
        var sg=0
        var sb=0
        for (j in -r.toInt()..r.toInt()) for (i in -r.toInt()..r.toInt()) {
            if (i*i+j*j > r*r*.89) continue
            val c=f[x+i,y+j]
            count++
            when {
                white(c) -> { whites++; if (i*i+j*j>r*r*.46) outerWhite++ }
                dark(c) -> blacks++
                high(c)-low(c)>45 -> { n++; sr+=red(c); sg+=green(c); sb+=blue(c) }
            }
        }
        val fraction=whites.toDouble()/count
        val edge=outerWhite.toDouble()/count
        // A rotating number patch can be white even on a solid. A stripe
        // needs broad white coverage or white reaching the outer rim.
        val stripe=(fraction>.34 && edge>.045) || (fraction>.18 && edge>.16)
        val number=when {
            fraction>.68 && n<count*.10 && blacks<count*.22 -> 0
            blacks>count*.52 && n<count*.1 -> 8
            n<count*.14 || (fraction in .14..0.21 && edge>.025 && !stripe) -> null
            else -> {
                val rgb=(sr/n shl 16) or (sg/n shl 8) or (sb/n)
                val scores=(1..7).map { it to distance(rgb,palette[it]) }.sortedBy { it.second }
                if (scores[0].second>140 || scores[1].second-scores[0].second<22) null
                else scores[0].first + if (stripe) 8 else 0
            }
        }
        return Reading(number,p,(r/h).coerceIn(.014,.04),if (number==null) .35 else min(.98,.61+rim*.014))
    }

    private fun indicators(f: Pixels,b: Bounds,cue: Reading): Indicators {
        val x=(b.l+cue.center.x*b.w/2).roundToInt()
        val y=(b.t+cue.center.y*b.h).roundToInt()
        val r=max(2,(cue.radius*b.h).roundToInt())
        fun line(light: Boolean): Pair<Double,Int>? {
            var best=0
            var heading=0
            for (a in 0 until 360) {
                val v=V.direction(a.toDouble())
                var hit=0
                var gaps=0
                var far=0
                for (d in r*2..2*b.h) {
                    val i=x+(v.x*d).roundToInt()
                    val j=y+(v.y*d).roundToInt()
                    if (i !in b.l..b.r || j !in b.t..b.b) break
                    var match=false
                    for (off in -1..1) {
                        val xx=(i-v.y*off).roundToInt()
                        val yy=(j+v.x*off).roundToInt()
                        if (xx !in b.l..b.r || yy !in b.t..b.b) continue
                        val c=f[xx,yy]
                        if (if (light) white(c) else red(c)>100 && red(c)>green(c)+14 && green(c)>blue(c)+12) {
                            match=true
                            break
                        }
                    }
                    if (match) { hit++; far=d; gaps=0 } else if (++gaps>max(2,r/2)) break
                }
                if (hit>=r*3 && far>best) { best=far; heading=a }
            }
            return if (best>=r*4) heading.toDouble() to best else null
        }
        val aim=if (white(f[(b.l+b.w/3),b.t+b.h/2]) &&
            white(f[b.l+b.w/4,b.t+b.h/3])) null else line(true)
        val cueAngle=line(false)?.first?.let { (it+180)%360 }?.takeIf {
            aim==null || abs((aim.first-it+540)%360-180)<6
        }
        var contact: V?=null
        if (aim!=null) {
            val v=V.direction(aim.first)
            var best=14
            for (d in max(2*r,aim.second-2*r)..aim.second+r) {
                val a=x+v.x*d
                val c=y+v.y*d
                var ring=0
                for (k in 0 until 24) {
                    for (radius in r-1..r+1) {
                        val i=(a+radius*cos(k*PI/12)).roundToInt()
                        val j=(c+radius*sin(k*PI/12)).roundToInt()
                        if (i in b.l..b.r && j in b.t..b.b && white(f[i,j])) { ring++; break }
                    }
                }
                if (ring>best && a in b.l.toDouble()..b.r.toDouble() && c in b.t.toDouble()..b.b.toDouble()) {
                    contact=b.point(a,c); best=ring
                }
            }
        }
        // Locate the light wooden shaft and its bright tip separately from
        // meters with two calibrated caps. A shaft alone gives no force.
        var power: Double?=null
        var meter: Bounds?=null
        var previousFill: Double?=null
        for (i in max(0,b.l-b.h/2) until b.l) {
            var fill: Double?=null
            var bands=0
            var previous=0
            var start=-1
            var filled=0
            var width=0
            var wood=0
            var tip=-1
            for (j in b.t..b.b) {
                val c=f[i,j]
                if (white(c)) { tip=j; wood=0 }
                if (tip>=0 && red(c)>150 && red(c)>green(c)+15 && green(c)>blue(c)+25) {
                    wood++
                    if (wood>b.h*.34 && wood>.80*(j-tip)) {
                        val old=meter
                        meter=if (old==null || i-old.r>2) Bounds(i,tip,i,j)
                            else Bounds(old.l,min(old.t,tip),i,max(old.b,j))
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
        // Red spin marker inside a measured white circle in the top right UI.
        var spin: V?=null
        val points=mutableListOf<V>()
        fun pearl(c: Int)=low(c)>123 && high(c)-low(c)<49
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
            if (minOf(l,right,t,bottom)>0 && diameter in r*2.2..r*9.0 && abs(l+right-t-bottom)<diameter*.25)
                spin=V((l-right)/diameter,(bottom-t)/diameter).takeIf { it.length()<=1 }
        }
        return Indicators(cueAngle,aim?.first,contact,power,spin,
            meter?.takeIf { it.w in 1..b.h/16 })
    }
}
