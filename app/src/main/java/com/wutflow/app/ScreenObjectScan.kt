package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Read-only bounding boxes in analysis pixels. No world coordinates or gesture API. */
internal enum class ScanHint { NONE, COOP, COW, BOARD, PRODUCT, BAKERY, SILO, SUGAR, POPCORN, DAIRY, FIELD, OBJECT, LAYOUT }
internal data class ScanBox(val x: Int, val y: Int, val w: Int, val h: Int, val hint: ScanHint=ScanHint.NONE,val expectedId:String?=null,val strongLayout:Boolean=false) {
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
        val pen = when {
            hint==ScanHint.COOP -> "animal.chicken"
            hint==ScanHint.COW -> "animal.cow"
            hint==ScanHint.LAYOUT && expectedId in setOf("animal.chicken","animal.cow") -> expectedId
            else -> null
        }
        val otherPen = when {
            other.hint==ScanHint.COOP -> "animal.chicken"
            other.hint==ScanHint.COW -> "animal.cow"
            other.hint==ScanHint.LAYOUT && other.expectedId in setOf("animal.chicken","animal.cow") -> other.expectedId
            else -> null
        }
        if(pen!=null && pen==otherPen && dx>=minOf(w,other.w)*(if(pen=="animal.cow").36 else .45))return false
        return iou(other) >= .40 || (dx < minOf(w,other.w)*.43 && dy < minOf(h,other.h)*.43)
    }
}
internal data class ScanMatch(val box: ScanBox,val label: Identity,val score: Double,val vector:FloatArray?=null,val layoutPoint:LayoutPoint?=null) {
    fun title(thai:Boolean):String {
        val point=layoutPoint
        val number=point?.number
        val name=when {
            label.id=="crop.field_empty" || label.category=="crop" && label.state=="soil" -> if(thai)"ว่าง" else "empty"
            label.category=="crop" && label.state !in setOf("ripe","recognized") -> if(thai)"ปลูกแล้ว" else "planted"
            else -> label.name(thai)
        }
        return when {
            number!=null -> (if(thai) "แปลง $number" else "Plot $number") + " • " + name
            point!=null && point.slot.startsWith("coop-") -> if(thai) point.name else "Coop "+point.slot.substringAfterLast('-')
            label.id==BakeryEvidence.ID -> name
            point!=null && thai -> point.name
            else -> name
        }
    }
}
internal data class ScanBatch(val checked: Int,val matches: List<ScanMatch>)

/** Incremental scanner for reviewed object crops. A crop classifier supplies
 * evidence; it is not a detector trained to recover exact silhouettes.
 * Candidates are approximate rectangles, and require two distinct frames
 * before a name is displayed. No results persist when the session ends. */
internal class ScreenObjectScan(
    private val classify: (HarvestFrame,List<ScanBox>) -> ScanBatch,
    private val maxChecks: Int = 64,
    private val propose: (HarvestFrame)->List<ScanBox> = { ScreenProposalModel.propose(it) },
    private val aiVersion: ()->String? = { null },
    private val layout: (List<ScanMatch>,Int,Int)->List<ScanBox> = { _,_,_ -> emptyList() },
    private val template:()->FarmLayoutTemplate?={null}
) {
    private data class Track(val match: ScanMatch,val patch: IntArray,val votes: Int,val verified: Int,val visible: Boolean,val fullBox:ScanBox=match.box)
    private var tracks = emptyList<Track>()
    private var queue = emptyList<ScanBox>()
    private val pending = linkedSetOf<ScanBox>()
    private var carry = emptyList<ScanBox>()
    private var scene = emptyList<IntArray>()
    private var clean: HarvestFrame? = null
    private var displayed = emptyList<ScanMatch>()
    private val plotScan = MappedPlotScan()
    private var lastMask: ScanBox? = null
    private var refinements = emptyList<ScanBox>()
    private var stillFrames = 0
    var lastMoving=false
        private set
    var lastChecked = 0
        private set
    val remaining get() = pending.size+carry.size
    private var tick = 0
    private var currentVersion:String?=null
    private var lastLayoutKey:String?=null
    private var registrationKey:String?=null
    var registration:LayoutFit?=null
        private set
    private var width = 0
    private var height = 0

    /** Invalidate all translation-only trackers after a two-finger zoom. */
    fun resetCamera() {
        width = 0
        registration = null
        lastMoving = false
        lastMask = null
    }

    companion object {
        private const val SAMPLE=8
        /** Retry a bounded number of *visual component* proposals at two
         * scales. Never create evidence by cropping around a map projection. */
        internal fun refine(boxes: List<ScanBox>, w: Int, h: Int): List<ScanBox> {
            val hints = setOf(ScanHint.COW,ScanHint.COOP,ScanHint.SILO,ScanHint.SUGAR,
                ScanHint.POPCORN,ScanHint.BOARD,ScanHint.BAKERY,ScanHint.DAIRY)
            return boxes.filter { it.hint in hints && it.fits(w,h) }.take(12).flatMap { b ->
                listOf(.86,1.16).mapNotNull { factor ->
                    val bw = (b.w*factor).roundToInt()
                    val bh = (b.h*factor).roundToInt()
                    b.copy(x=b.x+(b.w-bw)/2,y=b.y+(b.h-bh)/2,w=bw,h=bh)
                        .takeIf { it.fits(w,h) }
                }
            }.distinct()
        }
        private fun directKey(b:ScanBox):String? = when(b.hint) {
            ScanHint.NONE,ScanHint.PRODUCT,ScanHint.LAYOUT -> null
            ScanHint.OBJECT -> b.expectedId
            else -> b.expectedId ?: b.hint.name
        }
        // First distinct visual object per location/identity, then close variants.
        // All candidates remain available; no recognition timeout or hard cap added.
        internal fun prioritizeVisual(boxes:List<ScanBox>):List<ScanBox> {
            val primary=mutableListOf<ScanBox>();val retry=mutableListOf<ScanBox>();val generic=mutableListOf<ScanBox>()
            for(b in boxes){
                val key=directKey(b)
                if(key==null)generic+=b
                else if(primary.any{directKey(it)==key && it.iou(b)>=.60})retry+=b
                else primary+=b
            }
            return primary+retry+generic
        }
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
                    .let { candidates ->
                        val cells=candidates.groupBy { b ->
                            val col=((b.x+b.w/2)*4/width).coerceIn(0,3)
                            val row=((b.y+b.h/2)*3/height).coerceIn(0,2)
                            row*4+col
                        }.values.map { group -> group.sortedBy { b ->
                            val dx=(b.x+b.w*.5-width*.5)/width
                            val dy=(b.y+b.h*.5-height*.5)/height
                            dx*dx+dy*dy
                        } }
                        buildList {
                            for(i in 0 until (cells.maxOfOrNull { it.size }?:0))
                                for(cell in cells)cell.getOrNull(i)?.let { add(it) }
                        }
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

        private fun pad(size: Int) = (size * .12).roundToInt().coerceAtMost((size - 1) / 2)
        private fun offset(i: Int, size: Int, pad: Int) = pad + (2*i+1)*(size-2*pad)/(2*SAMPLE)

        internal fun sample(frame: HarvestFrame,box: ScanBox): IntArray {
            val px = pad(box.w)
            val py = pad(box.h)
            return IntArray(SAMPLE*SAMPLE) { i ->
                val x = box.x + offset(i % SAMPLE, box.w, px)
                val y = box.y + offset(i / SAMPLE, box.h, py)
                frame.rgb[y*frame.w+x] and 0xffffff
            }
        }

        private fun detail(pixels: IntArray): Int {
            var r0=255;var r1=0;var g0=255;var g1=0;var b0=255;var b1=0
            for(p in pixels) {
                val r=p shr 16 and 255;val g=p shr 8 and 255;val b=p and 255
                r0=minOf(r0,r);r1=maxOf(r1,r);g0=minOf(g0,g);g1=maxOf(g1,g);b0=minOf(b0,b);b1=maxOf(b1,b)
            }
            return maxOf(r1-r0,g1-g0,b1-b0)
        }

        private fun difference(a: Int, b: Int) = abs((a shr 16 and 255)-(b shr 16 and 255)) +
            abs((a shr 8 and 255)-(b shr 8 and 255)) + abs((a and 255)-(b and 255))

        private fun similarity(a: IntArray,b: IntArray): Double {
            var loss=0
            for (i in a.indices) loss += difference(a[i], b[i])
            return 1.0-loss.toDouble()/(a.size*765)
        }

        /** Local pan tracking. Only fully visible, texture-supported candidates
         * may survive; large movement/zoom is re-discovered, not extrapolated. */
        internal fun follow(frame: HarvestFrame,old: ScanBox,patch: IntArray,mask: ScanBox?): ScanBox? {
            if (detail(patch)<35) return null
            val radius=(minOf(frame.w,frame.h)*.13).roundToInt().coerceAtLeast(8)
            val step=maxOf(2,minOf(old.w,old.h)/9)
            // All candidates have the same sampling pattern. Compare in place
            // and stop when a nonnegative RGB loss cannot beat the current best.
            // Keep the best coarse position even below the acceptance threshold.
            val px = pad(old.w)
            val py = pad(old.h)
            val offsets = IntArray(SAMPLE*SAMPLE) { i ->
                offset(i / SAMPLE, old.h, py) * frame.w + offset(i % SAMPLE, old.w, px)
            }
            val maximum = offsets.size * 765
            var best: ScanBox? = null
            var bestLoss = maximum
            fun tryBox(x: Int, y: Int) {
                if (x < 0 || y < 0 || x+old.w > frame.w || y+old.h > frame.h ||
                    mask != null && x < mask.right && x+old.w > mask.x && y < mask.bottom && y+old.h > mask.y) return
                val start = y * frame.w + x
                var loss = 0
                for (i in offsets.indices) {
                    loss += difference(patch[i], frame.rgb[start + offsets[i]])
                    if (loss >= bestLoss) return
                }
                bestLoss = loss
                best = old.copy(x = x, y = y)
            }
            if (old.w < 20 || old.h < 20 || patch.size != offsets.size) return null
            tryBox(old.x, old.y)
            if (bestLoss == 0) return best
            for (dy in -radius..radius step step) for (dx in -radius..radius step step)
                tryBox(old.x+dx, old.y+dy)
            val coarse=best ?: return null
            if (bestLoss == 0) return coarse
            for (dy in -step..step) for (dx in -step..step)
                tryBox(coarse.x+dx, coarse.y+dy)
            return best.takeIf { 1.0 - bestLoss.toDouble()/maximum >= .92 }
        }
    }

    /** Thin annotation pixels are restored from the preceding clean view, only in
     * a read-only session. Interior pixels are still from the fresh screen.
     * If the camera materially changes, drop these patches and all rectangles
     * and reacquire a clean frame before comparing anything again. */
    private fun withoutAnnotations(frame: HarvestFrame,pan:ScreenPan?): HarvestFrame {
        val prior=clean ?: return frame
        if(displayed.isEmpty() || prior.w!=frame.w || prior.h!=frame.h) return frame
        val pixels=frame.rgb.copyOf()
        val side=minOf(frame.w,frame.h)
        val edge=maxOf(3,(side*.012).roundToInt())
        val header=maxOf(18,(side*.065).roundToInt())
        fun restore(l: Int,t: Int,r: Int,b: Int) {
            val dx=pan?.dx ?: 0;val dy=pan?.dy ?: 0
            val left=maxOf(l,0,dx).coerceAtMost(frame.w)
            val right=minOf(r,frame.w,frame.w+dx).coerceAtLeast(left)
            for(y in maxOf(t,0,dy) until minOf(b,frame.h,frame.h+dy)) {
                val from=(y-dy)*frame.w+left-dx
                prior.rgb.copyInto(pixels,y*frame.w+left,from,from+right-left)
            }
        }
        for(hit in displayed) {
            val b=hit.box
            val titleWidth=maxOf(b.w,(hit.title(true).length.coerceAtLeast(hit.title(false).length)*side*.033).roundToInt())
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

    private fun visiblePart(box:ScanBox):ScanBox? {
        val l=box.x.coerceAtLeast(0);val t=box.y.coerceAtLeast(0)
        val r=box.right.coerceAtMost(width);val b=box.bottom.coerceAtMost(height)
        return box.copy(x=l,y=t,w=r-l,h=b-t).takeIf { it.fits(width,height) &&
            it.w.toLong()*it.h>=box.w.toLong()*box.h*.50 }
    }
    /** Compare the original template against only pixels that remain visible.
     * Never stretch a partially clipped object into a new template. */
    private fun partialSimilarity(frame:HarvestFrame,box:ScanBox,patch:IntArray):Double {
        var loss=0;var count=0
        val px = pad(box.w)
        val py = pad(box.h)
        for(i in patch.indices) {
            val x = box.x + offset(i % SAMPLE, box.w, px)
            val y = box.y + offset(i / SAMPLE, box.h, py)
            if(x !in 0 until frame.w || y !in 0 until frame.h)continue
            val a=patch[i];val b=frame.rgb[y*frame.w+x]
            loss += difference(a, b)
            count++
        }
        return if(count>=SAMPLE*SAMPLE/2) 1.0-loss.toDouble()/(count*765) else 0.0
    }
    private fun moveTrack(t:Track,frame:HarvestFrame,pan:ScreenPan?,mask:ScanBox?):Track? {
        val expected=t.fullBox.copy(x=t.fullBox.x+(pan?.dx?:0),y=t.fullBox.y+(pan?.dy?:0))
        if(visiblePart(expected)==null)return null
        // Refine small registration error locally without jumping to an adjacent identical object.
        var best=expected;var score=partialSimilarity(frame,expected,t.patch)
        if(pan!=null) {
            val radius=maxOf(3,(minOf(width,height)*.012).roundToInt())
            val step=maxOf(1,radius/3)
            for(dy in -radius..radius step step)for(dx in -radius..radius step step) {
                val candidate=expected.copy(x=expected.x+dx,y=expected.y+dy)
                if(visiblePart(candidate)==null)continue
                val s=partialSimilarity(frame,candidate,t.patch)
                if(s>score){score=s;best=candidate}
            }
        } else if(score<.96 && expected.fits(width,height)) {
            follow(frame,expected,t.patch,mask)?.let {
                best=it;score=partialSimilarity(frame,it,t.patch)
            }
        }
        val clipped=visiblePart(best)?:return null
        // A moving truck must never carry the stationary order-board label.
        if(t.match.label.id==OrderBoardEvidence.ID && !OrderBoardEvidence.visible(frame,clipped))return null
        if(mask?.overlaps(clipped)==true || score<(if(pan!=null) .85 else .92))return null
        val keep=t.visible && score>=(if(pan!=null) .85 else if(best==expected) .96 else .97)
        val patch=if(best.fits(width,height) && score>=.96)sample(frame,best) else t.patch
        return t.copy(match=t.match.copy(box=clipped),fullBox=best,patch=patch,visible=keep,
            verified=if(keep)tick else t.verified)
    }
    private fun sameInstance(a:ScanMatch,b:ScanMatch):Boolean {
        if(a.label.id!=b.label.id)return a.box.sameObject(b.box)
        if(a.box.sameObject(b.box))return true
        // A full machine and its learned occluded fragment are one instance.
        val field=a.label.category=="crop" && (a.box.hint==ScanHint.FIELD || b.box.hint==ScanHint.FIELD)
        if(a.label.category !in setOf("machine","building") && !field)return false
        val x=a.box;val y=b.box
        val intersection=(minOf(x.right,y.right)-maxOf(x.x,y.x)).coerceAtLeast(0)*
            (minOf(x.bottom,y.bottom)-maxOf(x.y,y.y)).coerceAtLeast(0)
        return intersection>=minOf(x.w*x.h,y.w*y.h)*(if(field).68 else .48) ||
            (abs(x.x+x.w/2-y.x-y.w/2)<maxOf(x.w,y.w)*.30 &&
                abs(x.y+x.h/2-y.y-y.h/2)<maxOf(x.h,y.h)*.30)
    }

    /** Copy only the object crop from the annotation-cleaned scan frame.
     * Caller must still ask the user to confirm its label. */
    fun reviewCrop(hit:ScanMatch):HarvestFrame? {
        val f=clean?:return null
        if(!hit.box.fits(f.w,f.h) || hit.box.w.toLong()*hit.box.h>f.w.toLong()*f.h*.28)return null
        return runCatching{ReviewImageScan.forStorage(ReviewImageScan.crop(f,hit.box.crop()))}.getOrNull()
    }

    private fun identify(matches:List<ScanMatch>):List<ScanMatch> {
        val t=template()?:return matches
        val consistent=StandardFarmLayout.rejectContradictions(t,matches,width,height)
        // A projected box can never refresh or replace an independent anchor.
        // A changed hint, score or pixel position must invalidate the old fit.
        val observed=consistent.filterNot { it.box.hint == ScanHint.LAYOUT }
        val key=t.version+";"+observed.joinToString(";") { m ->
            with(m.box) { "${m.label.id}:${m.label.category}:${m.score}:$hint:$x,$y,$w,$h" }
        }
        if(key!=registrationKey) {
            registrationKey=key
            registration=StandardFarmLayout.fit(t,observed,width,height,registration)
        }
        return StandardFarmLayout.assign(t,consistent,width,height,registration)
    }

    fun observe(raw: HarvestFrame,mask: ScanBox? = null,annotationsVisible: Boolean = false,
                expectedDrag:OverlayPoint? = null, confirming: Boolean = false,
                navigating: Boolean = false, onTracked:(List<ScanMatch>)->Unit = {}): List<ScanMatch> {
        val wasMoving=lastMoving
        lastChecked=0;lastMoving=false
        tick++
        val version=aiVersion()
        if(raw.w!=width || raw.h!=height || version!=currentVersion) {
            plotScan.clear()
            currentVersion=version;width=raw.w;height=raw.h
            tracks=emptyList();carry=emptyList();displayed=emptyList();scene=emptyList();clean=null;lastLayoutKey=null;registration=null;registrationKey=null
            queue=windows(width,height);pending.clear();pending.addAll(queue)
        }
        val pan=clean?.let { ScreenCameraMotion.estimate(it,raw,mask,expectedDrag) }
        lastMoving=pan!=null
        val frame=if(annotationsVisible) withoutAnnotations(raw,pan) else raw
        val tiles=tiles(frame)
        val samples=tiles.map { sample(frame,it) }
        val dirty=if(scene.size==samples.size) tiles.indices.filter {
            mask?.overlaps(tiles[it])!=true && similarity(scene[it],samples[it])<.93
        } else emptyList()
        val moved=dirty.size>=maxOf(5,tiles.size/5)
        val settled=wasMoving && pan==null
        if(moved || pan!=null || settled || !annotationsVisible)plotScan.clear()
        if(moved && pan==null) { registration=null;registrationKey=null }
        else if(pan!=null) { registration=registration?.moved(pan.dx,pan.dy);registrationKey=null }
        if((moved || settled) && pan==null && annotationsVisible && displayed.isNotEmpty()) {
            tracks=emptyList();displayed=emptyList();scene=emptyList();clean=null
            carry=emptyList();pending.clear();pending.addAll(queue)
            onTracked(emptyList())
            return emptyList()
        }
        if((moved || settled && annotationsVisible) && pan==null)tracks=emptyList()
        val followed=tracks.mapNotNull { moveTrack(it,frame,pan,mask) }
            .filter { it.visible || tick-it.verified<=6 }
        // Show translated, still supported instances before any expensive model call.
        val visual=identify(followed.filter { it.visible }.map { it.match })
        // Add read-only fragments only after identifying the independent
        // landmarks. The early UI callback must not cast a second frame vote.
        fun annotate(hits:List<ScanMatch>,commit:Boolean) =
            if(annotationsVisible)plotScan.annotate(frame,mask,template(),registration,hits,commit) else hits
        onTracked(annotate(visual,false))
        if(scene.size!=samples.size || moved || pan!=null || wasMoving) {
            scene=samples
            val shapes = prioritizeVisual(propose(frame))
            stillFrames = 0
            refinements = if (template()!=null) refine(shapes,width,height) else emptyList()
            carry=emptyList();pending.clear();pending.addAll(shapes);pending.addAll(queue)
        } else if (++stillFrames==2 && refinements.isNotEmpty() && registration?.stable!=true) {
            val rest=pending.toList()
            pending.clear()
            pending.addAll(refinements)
            pending.addAll(rest)
            refinements=emptyList()
        } else if(dirty.isNotEmpty()) {
            val changed=dirty.map { tiles[it] }
            scene=scene.mapIndexed { i,p -> if(i in dirty) samples[i] else p }
            val affected=queue.filter { b -> changed.any { it.overlaps(b) } }
            val first=affected.take(maxChecks/2)
            val rest=pending.toList()
            pending.clear();pending.addAll(prioritizeVisual(propose(frame).filter { b -> changed.any { it.overlaps(b) } }))
            pending.addAll(first);pending.addAll(rest);pending.addAll(affected)
        }
        val maskChanged = lastMask != mask
        if(maskChanged) lastMask?.let { old -> pending.addAll(queue.filter { old.overlaps(it) }) }
        lastMask=mask
        clean=frame
        val layoutKey=visual.joinToString(";") { "${it.label.id}:${it.box.x/8},${it.box.y/8},${it.box.w/8},${it.box.h/8}" }
        if(layoutKey!=lastLayoutKey || pan!=null) {
            lastLayoutKey=layoutKey
            val hints=template()?.let { StandardFarmLayout.proposals(it,visual,width,height,registration) } ?: layout(visual,width,height)
            val rest=pending.toList()
            pending.clear()
            // A fresh shape anchor is more useful than a guessed old projection
            // immediately after a pan/zoom. Reacquire pen geometry first.
            if(pan!=null || wasMoving)pending.addAll(rest.filter{it.hint in setOf(ScanHint.COW,ScanHint.COOP,ScanHint.BOARD)})
            // During camera navigation a guessed layout box cannot become an
            // anchor. Give independent shape proposals near the predicted landmarks
            // a chance before scanning background products and generic windows.
            if (registration?.stable!=true) {
                val landmarks = hints.filter { it.expectedId != "crop.*" }
                pending.addAll(rest.filter { b ->
                    directKey(b)!=null && b.hint!=ScanHint.FIELD &&
                        landmarks.any { b.iou(it) > .17 }
                }.take(24))
            }
            pending.addAll(hints);pending.addAll(rest)
        }
        // On an unchanged farm with independent landmarks, spend the next
        // capture confirming the bed. Leave excess discovery work queued.
        // Moving W, a changed tile or a lost landmark restores normal search.
        val still = !annotationsVisible && expectedDrag == null && !lastMoving &&
            !wasMoving && !maskChanged && dirty.isEmpty()
        val verifyBed = confirming && still && registration?.stable == true &&
            visual.count { it.box.hint != ScanHint.LAYOUT && it.label.category != "crop" } >= 2
        // When two independent fixed landmarks remain visible and the
        // complete scene is unchanged, a caller confirming the same bed
        // needs fresh local crop evidence, not unrelated model proposals.
        // Texture tracking and layout registration ran on this very frame.
        // Keep all pending work; any movement/change restores discovery.
        val fixed=visual.filter{it.box.hint!=ScanHint.LAYOUT &&
            it.label.category in setOf("building","machine","animal") && it.layoutPoint!=null}
        val need = if (navigating && registration?.residual?.let{it<=.12}==true) 2 else 3
        val unconfirmed = followed.filterNot { it.visible }.sortedBy { it.verified }
        if(verifyBed && registration?.anchors?.let{it>=need}==true &&
            fixed.map{it.layoutPoint!!.slot}.distinct().size>=need &&
            fixed.map{it.label.id}.distinct().size>=2 &&
            unconfirmed.none { it.match.label.category=="crop" }) {
            tracks=followed
            displayed=visual
            return displayed
        }
        // A promising first pass gets a dedicated second vote on a fresh
        // frame. Leave discovery queued, including any unchecked crops.
        // Resume the full search immediately if these observations disagree.
        val voting = navigating && still && stillFrames==1 && unconfirmed.size in 2..12 &&
            unconfirmed.count { it.match.box.hint!=ScanHint.LAYOUT &&
                it.match.label.category in setOf("building","machine","animal","crop") }>=2
        val budget=minOf(maxChecks,when {
            voting -> unconfirmed.size
            lastMoving || verifyBed || navigating && expectedDrag!=null -> 12
            navigating && confirming && still && fixed.isNotEmpty() -> 8
            else -> maxChecks
        })
        val priority=unconfirmed.take(minOf(if(pan!=null || wasMoving) 4 else 12,budget))
        val boxes=priority.map { it.match.box }.toMutableList()
        fun covered(b:ScanBox)=followed.any {
            val expected=when(b.hint){ScanHint.BOARD->OrderBoardEvidence.ID;ScanHint.COW->"animal.cow";ScanHint.COOP->"animal.chicken";ScanHint.BAKERY->"machine.bakery";ScanHint.SILO->"building.silo";
                ScanHint.SUGAR->"machine.sugar_mill";ScanHint.POPCORN->"machine.popcorn_pot";ScanHint.DAIRY->"machine.dairy";else->b.expectedId}
            val compatible=when(expected){null->true;"crop.*"->it.match.label.category=="crop";else->it.match.label.id==expected}
            val freshPen=b.hint in setOf(ScanHint.COW,ScanHint.COOP,ScanHint.BOARD) &&
                (pan!=null || wasMoving || !it.visible)
            val closePen=abs(b.x+b.w*.5-it.match.box.x-it.match.box.w*.5)<b.w*.10 &&
                abs(b.y+b.h*.5-it.match.box.y-it.match.box.h*.5)<b.h*.12
            !freshPen && it.match.box.sameObject(b) && compatible &&
                (b.hint !in setOf(ScanHint.COW,ScanHint.COOP) || closePen) && !(b.hint in setOf(ScanHint.BOARD,ScanHint.COW,ScanHint.COOP,ScanHint.BAKERY,ScanHint.SILO,ScanHint.SUGAR,ScanHint.POPCORN,ScanHint.DAIRY,ScanHint.FIELD) &&
                it.match.box.hint!=b.hint)
        }
        if (boxes.size < budget) {
            val eligible=carry.filter{b->mask?.overlaps(b)!=true && !covered(b) && b !in boxes}
            // Prioritize newly located full visual landmarks and fields before stale
            // sliding windows, but keep every carried candidate for later.
            val visualPending=pending.filter{directKey(it)!=null && !covered(it) && mask?.overlaps(it)!=true}
            for(b in prioritizeVisual(eligible.filter{directKey(it)!=null}+visualPending).distinct()){
                if(boxes.size>=budget)break
                if(b !in boxes && detail(sample(frame,b))>=35){boxes+=b;pending.remove(b)}
            }
            for (b in carry) {
                if(mask?.overlaps(b)!=true && !covered(b) && b !in boxes) {
                    if(boxes.size<budget) boxes+=b else pending.add(b)
                }
            }
            carry=emptyList()
            val iter=pending.iterator()
            while(boxes.size<budget && iter.hasNext()) {
                val b=iter.next();iter.remove()
                if(mask?.overlaps(b)==true || covered(b) || b in boxes) continue
                if(detail(sample(frame,b))>=35) boxes+=b
            }
        }
        if(boxes.isEmpty()) {
            tracks=followed
            displayed=annotate(identify(tracks.filter { it.visible }.map { it.match }),true)
            return displayed
        }
        val batch=classify(frame,boxes)
        val checkedCount=batch.checked.coerceIn(0,boxes.size)
        lastChecked=checkedCount
        val checked=boxes.take(checkedCount).toSet()
        carry=boxes.drop(checkedCount).filter { b -> priority.none { it.match.box==b } } + carry
        // Any track explicitly rechecked without the same label is removed.
        val next=followed.filter { it.match.box !in checked }.toMutableList()
        for(m in batch.matches.sortedWith(compareByDescending<ScanMatch> { it.box.hint in setOf(ScanHint.BOARD,ScanHint.COW,ScanHint.COOP,ScanHint.BAKERY,ScanHint.SILO,ScanHint.SUGAR,ScanHint.POPCORN,ScanHint.DAIRY,ScanHint.FIELD) }.thenByDescending { it.box.hint!=ScanHint.NONE }.thenByDescending { it.score })) {
            if(m.box !in checked || !m.box.fits(width,height) || mask?.overlaps(m.box)==true) continue
            val previous=followed.firstOrNull { it.match.label.id==m.label.id && sameInstance(it.match,m) }
            if(m.box.hint in setOf(ScanHint.NONE,ScanHint.OBJECT) && m.label.id in setOf("animal.cow","animal.chicken") &&
                next.any{it.match.label.id==m.label.id && it.match.box.hint in setOf(ScanHint.COW,ScanHint.COOP) && it.match.box.overlaps(m.box)})continue
            if(m.box.hint==ScanHint.NONE && next.count { it.match.box.hint!=ScanHint.NONE && it.match.box.overlaps(m.box) }>=2) continue
            val conflicting=next.filter { it.match.label.id!=m.label.id && it.match.box.sameObject(m.box) &&
                (!(it.match.label.category=="crop" || m.label.category=="crop") || it.match.box.iou(m.box)>=.65) }
            if(conflicting.isNotEmpty()) {
                val penHint=setOf(ScanHint.COW,ScanHint.COOP,ScanHint.BOARD)
                val genericHint=setOf(ScanHint.NONE,ScanHint.OBJECT)
                // A broad visual window cannot erase a verified individual pen.
                if(m.box.hint in genericHint && conflicting.any{it.match.box.hint in penHint})continue
                if(m.box.hint in penHint && conflicting.all{it.match.box.hint in genericHint})next.removeAll(conflicting.toSet())
                else { next.removeAll { it.match.box.sameObject(m.box) };continue }
            }
            if(m.box.hint in setOf(ScanHint.BOARD,ScanHint.COW,ScanHint.COOP,ScanHint.BAKERY,ScanHint.SILO,ScanHint.SUGAR,ScanHint.POPCORN,ScanHint.DAIRY,ScanHint.FIELD)) {
                next.removeAll { it.match.label.id==m.label.id && it.match.box.hint!=m.box.hint &&
                    (sameInstance(it.match,m) || m.box.hint in setOf(ScanHint.COW,ScanHint.COOP) &&
                        it.match.box.hint in setOf(ScanHint.NONE,ScanHint.OBJECT) && it.match.box.overlaps(m.box)) }
            }
            if(m.box.hint in setOf(ScanHint.COW,ScanHint.COOP,ScanHint.BOARD) && (pan!=null || wasMoving))
                next.removeAll{it.match.label.id==m.label.id && sameInstance(it.match,m)}
            if(next.any { sameInstance(it.match,m) }) continue
            val votes=minOf(2,(previous?.votes ?: 0)+1)
            next+=Track(m,sample(frame,m.box),votes,tick,votes>=2)
        }
        val unique=mutableListOf<Track>()
        for(t in next.sortedWith(compareByDescending<Track> { it.votes }.thenByDescending { it.match.box.hint in setOf(ScanHint.BOARD,ScanHint.COW,ScanHint.COOP,ScanHint.BAKERY,ScanHint.SILO,ScanHint.SUGAR,ScanHint.POPCORN,ScanHint.DAIRY,ScanHint.FIELD) }
            .thenByDescending { it.match.box.w*it.match.box.h }.thenByDescending { it.match.score })) {
            if(unique.none { it.match.label.id==t.match.label.id && sameInstance(it.match,t.match) })unique+=t
        }
        tracks=unique.take(64)
        displayed=annotate(identify(tracks.filter { it.visible }.map { it.match }),true)
        return displayed
    }
}
