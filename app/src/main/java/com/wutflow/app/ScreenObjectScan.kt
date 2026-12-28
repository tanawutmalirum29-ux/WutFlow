package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Read-only bounding boxes in analysis pixels. No world coordinates or gesture API. */
internal data class ScanBox(val x: Int, val y: Int, val w: Int, val h: Int) {
    val right get() = x+w
    val bottom get() = y+h
    fun fits(width: Int,height: Int) = w >= 20 && h >= 20 && x >= 0 && y >= 0 && right <= width && bottom <= height
    fun crop() = CropRegion(x,y,w,h)
    fun overlaps(other: ScanBox): Boolean =
        x < other.right && right > other.x && y < other.bottom && bottom > other.y
    fun iou(other: ScanBox): Double {
        val i = (minOf(right,other.right)-maxOf(x,other.x)).coerceAtLeast(0) *
            (minOf(bottom,other.bottom)-maxOf(y,other.y)).coerceAtLeast(0)
        return i.toDouble()/(w*h+other.w*other.h-i).coerceAtLeast(1)
    }
    fun sameObject(other: ScanBox): Boolean {
        val dx=abs(x+w/2-other.x-other.w/2)
        val dy=abs(y+h/2-other.y-other.h/2)
        return iou(other) >= .40 || (dx < minOf(w,other.w)*.43 && dy < minOf(h,other.h)*.43)
    }
}
internal data class ScanMatch(val box: ScanBox,val label: Identity,val score: Double)
internal data class ScanBatch(val checked: Int,val matches: List<ScanMatch>)

/** Incremental scanner for reviewed object crops. A crop classifier supplies
 * evidence; it is not a detector trained to recover exact silhouettes.
 * Candidates are approximate rectangles, and require two distinct frames
 * before a name is displayed. No results persist when the session ends. */
internal class ScreenObjectScan(
    private val classify: (HarvestFrame,List<ScanBox>) -> ScanBatch,
    private val maxChecks: Int = 16
) {
    private data class Track(val match: ScanMatch,val patch: IntArray,val votes: Int,val verified: Int)
    private var tracks = emptyList<Track>()
    private var queue = emptyList<ScanBox>()
    private var cursor = 0
    private var carry = emptyList<ScanBox>()
    private var tick = 0
    private var width = 0
    private var height = 0

    companion object {
        private const val SAMPLE=8
        /** Interleave size bands so small products and large pens receive work;
         * include the right/bottom edges instead of assuming a fixed grid. */
        internal fun windows(width: Int,height: Int): List<ScanBox> {
            val side=minOf(width,height)
            if (side < 48) return emptyList()
            val sizes=listOf(.34 to .31,.50 to .34,.25 to .25,.16 to .16,.65 to .42,.20 to .33,.32 to .22)
            fun axis(limit: Int,size: Int,step: Int) =
                if (size>limit) emptyList() else ((0..(limit-size) step step).toList()+(limit-size)).distinct()
            val bands=sizes.map { (a,b) ->
                val w=(side*a).roundToInt().coerceAtLeast(20)
                val h=(side*b).roundToInt().coerceAtLeast(20)
                val step=(minOf(w,h)*.40).roundToInt().coerceAtLeast(20)
                axis(height,h,step).flatMap { y -> axis(width,w,step).map { x -> ScanBox(x,y,w,h) } }
                    .sortedBy { box ->
                        val dx=(box.x+box.w*.5-width*.5)/width
                        val dy=(box.y+box.h*.5-height*.5)/height
                        dx*dx+dy*dy
                    }
            }
            return buildList {
                for (i in 0 until (bands.maxOfOrNull { it.size } ?: 0))
                    for (band in bands) band.getOrNull(i)?.let { add(it) }
            }.distinct()
        }

        internal fun sample(frame: HarvestFrame,box: ScanBox): IntArray =
            IntArray(SAMPLE*SAMPLE) { i ->
                val x=box.x+(2*(i%SAMPLE)+1)*box.w/(2*SAMPLE)
                val y=box.y+(2*(i/SAMPLE)+1)*box.h/(2*SAMPLE)
                frame.rgb[y*frame.w+x] and 0xffffff
            }

        private fun detail(pixels: IntArray): Int {
            var result=0
            for (shift in listOf(16,8,0)) {
                val colors=pixels.map { it shr shift and 255 }
                result=maxOf(result,colors.maxOrNull()!!-colors.minOrNull()!!)
            }
            return result
        }

        private fun similarity(a: IntArray,b: IntArray): Double {
            var loss=0
            for (i in a.indices) {
                loss+=abs((a[i] shr 16 and 255)-(b[i] shr 16 and 255))+
                    abs((a[i] shr 8 and 255)-(b[i] shr 8 and 255))+
                    abs((a[i] and 255)-(b[i] and 255))
            }
            return 1.0-loss.toDouble()/(a.size*765)
        }

        /** Local pan tracking. Only fully visible, texture-supported candidates
         * may survive; large movement/zoom is re-discovered, not extrapolated. */
        internal fun follow(frame: HarvestFrame,old: ScanBox,patch: IntArray,mask: ScanBox?): ScanBox? {
            if (detail(patch)<35) return null
            val radius=(minOf(frame.w,frame.h)*.13).roundToInt().coerceAtLeast(8)
            val step=maxOf(2,minOf(old.w,old.h)/9)
            var best: ScanBox?=null;var score=0.0
            fun tryBox(b: ScanBox) {
                if (!b.fits(frame.w,frame.h) || mask?.overlaps(b)==true) return
                val s=similarity(patch,sample(frame,b))
                if(s>score){ score=s;best=b }
            }
            tryBox(old)
            for (dy in -radius..radius step step) for (dx in -radius..radius step step)
                tryBox(old.copy(x=old.x+dx,y=old.y+dy))
            val coarse=best ?: return null
            for (dy in -step..step) for (dx in -step..step)
                tryBox(coarse.copy(x=coarse.x+dx,y=coarse.y+dy))
            return best.takeIf { score>=.92 }
        }
    }

    fun observe(frame: HarvestFrame,mask: ScanBox? = null): List<ScanMatch> {
        tick++
        if(frame.w!=width || frame.h!=height) {
            width=frame.w;height=frame.h;tracks=emptyList();cursor=0;carry=emptyList()
            queue=windows(width,height)
        }
        val followed=tracks.mapNotNull { t ->
            follow(frame,t.match.box,t.patch,mask)?.let { b ->
                t.copy(match=t.match.copy(box=b))
            }
        }.filter { tick-it.verified<=6 }
        val priority=followed.sortedWith(compareBy<Track> { it.votes>=2 }.thenBy { it.verified })
            .take(4)
        val boxes=priority.map { it.match.box }.toMutableList()
        for (b in carry) {
            if(boxes.size>=maxChecks) break
            if(mask?.overlaps(b)!=true && followed.none { it.match.box.sameObject(b) } && b !in boxes)
                boxes+=b
        }
        carry=emptyList()
        if(queue.isNotEmpty()) {
            var examined=0
            while(boxes.size<maxChecks && examined<queue.size) {
                val b=queue[cursor];cursor=(cursor+1)%queue.size;examined++
                if(mask?.overlaps(b)==true || followed.any { it.match.box.sameObject(b) } || b in boxes) continue
                // Low-detail empty regions cannot usefully be compared against icons.
                if(detail(sample(frame,b))>=35) boxes+=b
            }
        }
        if(boxes.isEmpty()) {
            tracks=followed
            return tracks.filter { it.votes>=2 }.map { it.match }
        }
        val batch=classify(frame,boxes)
        val checkedCount=batch.checked.coerceIn(0,boxes.size)
        val checked=boxes.take(checkedCount).toSet()
        carry=boxes.drop(checkedCount).filter { b -> priority.none { it.match.box==b } }
        // Any track explicitly rechecked without the same label is removed.
        val next=followed.filter { it.match.box !in checked }.toMutableList()
        for(m in batch.matches.sortedByDescending { it.score }) {
            if(m.box !in checked || !m.box.fits(width,height) || mask?.overlaps(m.box)==true) continue
            val previous=followed.firstOrNull { it.match.label.id==m.label.id && it.match.box.sameObject(m.box) }
            val conflict=next.any { it.match.box.sameObject(m.box) && it.match.label.id!=m.label.id }
            if(conflict) { next.removeAll { it.match.box.sameObject(m.box) };continue }
            if(next.any { it.match.box.sameObject(m.box) }) continue
            next+=Track(m,sample(frame,m.box),minOf(2,(previous?.votes ?: 0)+1),tick)
        }
        tracks=next.sortedWith(compareByDescending<Track> { it.votes }.thenByDescending { it.match.score }).take(16)
        return tracks.filter { it.votes>=2 }.map { it.match }
    }
}
