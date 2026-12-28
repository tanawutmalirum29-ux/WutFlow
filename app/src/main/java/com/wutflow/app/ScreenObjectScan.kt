package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Read-only bounding boxes in analysis pixels. No world coordinates or gesture API. */
internal enum class ScanHint { NONE, COOP, PRODUCT }
internal data class ScanBox(val x: Int, val y: Int, val w: Int, val h: Int, val hint: ScanHint=ScanHint.NONE) {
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
        if(hint==ScanHint.COOP && other.hint==ScanHint.COOP && dx>=minOf(w,other.w)*.45) return false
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
    private val maxChecks: Int = 32,
    private val propose: (HarvestFrame)->List<ScanBox> = { ScreenProposalModel.propose(it) },
    private val aiVersion: ()->String? = { null }
) {
    private data class Track(val match: ScanMatch,val patch: IntArray,val votes: Int,val verified: Int,val visible: Boolean)
    private var tracks = emptyList<Track>()
    private var queue = emptyList<ScanBox>()
    private val pending = linkedSetOf<ScanBox>()
    private var carry = emptyList<ScanBox>()
    private var scene = emptyList<IntArray>()
    private var clean: HarvestFrame? = null
    private var displayed = emptyList<ScanMatch>()
    private var lastMask: ScanBox? = null
    var lastChecked = 0
        private set
    val remaining get() = pending.size+carry.size
    private var tick = 0
    private var currentVersion:String?=null
    private var width = 0
    private var height = 0

    companion object {
        private const val SAMPLE=8
        /** Interleave size bands so small products and large pens receive work;
         * include the right/bottom edges instead of assuming a fixed grid. */
        internal fun windows(width: Int,height: Int): List<ScanBox> {
            val side=minOf(width,height)
            if (side < 48) return emptyList()
            val sizes=listOf(.34 to .31,.50 to .34,.25 to .25,.16 to .16,.65 to .42,.20 to .33,.32 to .22,.10 to .11,.13 to .12,.12 to .16)
            fun axis(limit: Int,size: Int,step: Int) =
                if (size>limit) emptyList() else ((0..(limit-size) step step).toList()+(limit-size)).distinct()
            val bands=sizes.map { (a,b) ->
                val w=(side*a).roundToInt().coerceAtLeast(20)
                val h=(side*b).roundToInt().coerceAtLeast(20)
                val step=(minOf(w,h)*(if(a<.16) .65 else .40)).roundToInt().coerceAtLeast(20)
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
            }.distinct().let { base ->
                // Include visible fragments at all four screen boundaries.
                val edge=base.flatMap { b ->
                    val w=(b.w*.65).roundToInt();val h=(b.h*.65).roundToInt()
                    buildList {
                        if(b.x==0 && w>=20)add(b.copy(w=w))
                        if(b.right==width && w>=20)add(b.copy(x=width-w,w=w))
                        if(b.y==0 && h>=20)add(b.copy(h=h))
                        if(b.bottom==height && h>=20)add(b.copy(y=height-h,h=h))
                    }
                }.distinct()
                base.take(80)+edge+base.drop(80)
            }
        }

        internal fun sample(frame: HarvestFrame,box: ScanBox): IntArray =
            IntArray(SAMPLE*SAMPLE) { i ->
                val padX=(box.w*.12).roundToInt().coerceAtMost((box.w-1)/2)
                val padY=(box.h*.12).roundToInt().coerceAtMost((box.h-1)/2)
                val x=box.x+padX+(2*(i%SAMPLE)+1)*(box.w-2*padX)/(2*SAMPLE)
                val y=box.y+padY+(2*(i/SAMPLE)+1)*(box.h-2*padY)/(2*SAMPLE)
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

    /** Thin annotation pixels are restored from the preceding clean view, only in
     * a read-only session. Interior pixels are still from the fresh screen.
     * If the camera materially changes, drop these patches and all rectangles
     * and reacquire a clean frame before comparing anything again. */
    private fun withoutAnnotations(frame: HarvestFrame): HarvestFrame {
        val prior=clean ?: return frame
        if(displayed.isEmpty() || prior.w!=frame.w || prior.h!=frame.h) return frame
        val pixels=frame.rgb.copyOf()
        val side=minOf(frame.w,frame.h)
        val edge=maxOf(3,(side*.012).roundToInt())
        val header=maxOf(18,(side*.065).roundToInt())
        fun restore(l: Int,t: Int,r: Int,b: Int) {
            val left=l.coerceIn(0,frame.w);val right=r.coerceIn(left,frame.w)
            for(y in t.coerceIn(0,frame.h) until b.coerceIn(0,frame.h)) {
                val from=y*frame.w+left
                prior.rgb.copyInto(pixels,from,from,y*frame.w+right)
            }
        }
        for(hit in displayed) {
            val b=hit.box
            val titleWidth=maxOf(b.w,(hit.label.th.length.coerceAtLeast(hit.label.en.length)*side*.033).roundToInt())
            restore(b.x-edge,b.y-header,b.x+titleWidth+edge,
                if(b.y<header) b.y+header else b.y+edge)
            restore(b.x-edge,b.y-edge,b.x+edge,b.bottom+edge)
            restore(b.right-edge,b.y-edge,b.right+edge,b.bottom+edge)
            restore(b.x-edge,b.bottom-edge,b.right+edge,b.bottom+edge)
        }
        return HarvestFrame(frame.w,frame.h,pixels)
    }

    private fun tiles(frame: HarvestFrame): List<ScanBox> {
        if(frame.w<10 || frame.h<6) return emptyList()
        return buildList {
            for(y in 0 until 6) for(x in 0 until 10) {
                val l=x*frame.w/10;val t=y*frame.h/6
                add(ScanBox(l,t,(x+1)*frame.w/10-l,(y+1)*frame.h/6-t))
            }
        }
    }

    fun observe(raw: HarvestFrame,mask: ScanBox? = null,annotationsVisible: Boolean = false): List<ScanMatch> {
        lastChecked=0
        val frame=if(annotationsVisible) withoutAnnotations(raw) else raw
        tick++
        val version=aiVersion()
        if(frame.w!=width || frame.h!=height || version!=currentVersion) {
            currentVersion=version
            width=frame.w;height=frame.h;tracks=emptyList();carry=emptyList();displayed=emptyList()
            scene=emptyList();clean=null
            queue=windows(width,height);pending.clear();pending.addAll(queue)
        }
        val tiles=tiles(frame)
        val samples=tiles.map { sample(frame,it) }
        val dirty=if(scene.size==samples.size) tiles.indices.filter {
            mask?.overlaps(tiles[it])!=true && similarity(scene[it],samples[it])<.93
        } else emptyList()
        val moved=dirty.size>=maxOf(5,tiles.size/5)
        if(moved && annotationsVisible && displayed.isNotEmpty()) {
            // Never classify a moved scene from pixels patched under old annotations.
            // The overlay disappears once; the very next frame is a clean acquisition.
            tracks=emptyList();displayed=emptyList();scene=emptyList();clean=null
            carry=emptyList();pending.clear();pending.addAll(queue)
            return emptyList()
        }
        if(scene.size!=samples.size || moved) {
            scene=samples
            carry=emptyList();pending.clear();pending.addAll(propose(frame));pending.addAll(queue)
            if(moved) tracks=emptyList()
        } else if(dirty.isNotEmpty()) {
            val changed=dirty.map { tiles[it] }
            scene=scene.mapIndexed { i,p -> if(i in dirty) samples[i] else p }
            // A local change only invalidates overlapping tiles, not the full camera.
            val affected=queue.filter { b -> changed.any { it.overlaps(b) } }
            val first=affected.take(maxChecks/2)
            val rest=pending.toList()
            pending.clear();pending.addAll(propose(frame).filter { b -> changed.any { it.overlaps(b) } });pending.addAll(first);pending.addAll(rest);pending.addAll(affected)
        }
        if(lastMask!=mask) lastMask?.let { old -> pending.addAll(queue.filter { old.overlaps(it) }) }
        lastMask=mask
        clean=frame
        val followed=tracks.mapNotNull { t ->
            val old=t.match.box
            val stable=old.fits(width,height) && mask?.overlaps(old)!=true &&
                similarity(t.patch,sample(frame,old))>=.96
            if(stable) t
            else follow(frame,old,t.patch,mask)?.let { b ->
                val keep=t.visible && similarity(t.patch,sample(frame,b))>=.97
                t.copy(match=t.match.copy(box=b),visible=keep,verified=if(t.visible) tick-1 else t.verified)
            }
        }.filter { it.visible || tick-it.verified<=6 }
        val priority=followed.filterNot { it.visible }.sortedBy { it.verified }.take(minOf(4,maxChecks))
        val boxes=priority.map { it.match.box }.toMutableList()
        for (b in carry) {
            if(mask?.overlaps(b)!=true && followed.none { it.match.box.sameObject(b) } && b !in boxes) {
                if(boxes.size<maxChecks) boxes+=b else pending.add(b)
            }
        }
        carry=emptyList()
        val iter=pending.iterator()
        while(boxes.size<maxChecks && iter.hasNext()) {
            val b=iter.next();iter.remove()
            if(mask?.overlaps(b)==true || followed.any { it.match.box.sameObject(b) } || b in boxes) continue
            if(detail(sample(frame,b))>=35) boxes+=b
        }
        if(boxes.isEmpty()) {
            tracks=followed
            displayed=tracks.filter { it.visible }.map { it.match }
            return displayed
        }
        val batch=classify(frame,boxes)
        val checkedCount=batch.checked.coerceIn(0,boxes.size)
        lastChecked=checkedCount
        val checked=boxes.take(checkedCount).toSet()
        carry=boxes.drop(checkedCount).filter { b -> priority.none { it.match.box==b } }
        // Any track explicitly rechecked without the same label is removed.
        val next=followed.filter { it.match.box !in checked }.toMutableList()
        for(m in batch.matches.sortedWith(compareByDescending<ScanMatch> { it.box.hint!=ScanHint.NONE }.thenByDescending { it.score })) {
            if(m.box !in checked || !m.box.fits(width,height) || mask?.overlaps(m.box)==true) continue
            val previous=followed.firstOrNull { it.match.label.id==m.label.id && it.match.box.sameObject(m.box) }
            if(m.box.hint==ScanHint.NONE && next.count { it.match.box.hint!=ScanHint.NONE && it.match.box.overlaps(m.box) }>=2) continue
            val conflict=next.any { it.match.box.sameObject(m.box) && it.match.label.id!=m.label.id }
            if(conflict) { next.removeAll { it.match.box.sameObject(m.box) };continue }
            if(next.any { it.match.box.sameObject(m.box) }) continue
            val votes=minOf(2,(previous?.votes ?: 0)+1)
            next+=Track(m,sample(frame,m.box),votes,tick,votes>=2)
        }
        tracks=next.sortedWith(compareByDescending<Track> { it.votes }.thenByDescending { it.match.score }).take(64)
        displayed=tracks.filter { it.visible }.map { it.match }
        return displayed
    }
}
