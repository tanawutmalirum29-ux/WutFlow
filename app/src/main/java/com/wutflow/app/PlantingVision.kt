package com.wutflow.app

import kotlin.math.abs

/** Separate field, inventory and picker contexts, including for the same crop.
 * An incomplete/ambiguous bed must never be promoted by a timer. */
internal object PlantingVision {
    enum class State { EMPTY, PLANTED, GROWING, MATURE, UNCLEAR }
    data class Observation(val state: State, val score: Double? = null, val crop: FieldCrop? = null) {
        private val occupied get() = state == State.PLANTED || state == State.GROWING
        fun agrees(other: Observation): Boolean {
            // Both detectors establish occupancy only. A transition from
            // sprouts to foliage can schedule a recheck, never a gesture.
            if (occupied && other.occupied) return true
            if (state == State.UNCLEAR || state != other.state) return false
            return state == State.EMPTY || crop != null && crop == other.crop
        }
    }
    data class Tool(val point: OverlayPoint, val stock: Int? = null)

    /** The screen scan can veto a contradictory local reading, never promote
     * it. Retain the soil veto for either a matching slot or physical box. */
    fun reconcile(local: Observation, field: VisibleWheatField, slot: String,
                  matches: List<ScanMatch>): Observation {
        if (local.state == State.UNCLEAR) return local
        val bed = field.bounds()
        val conflict = matches.any { m ->
            m.score >= .90 && m.label.category == "crop" && m.label.state == "ripe" &&
                m.label.id != local.crop?.id && (m.layoutPoint?.slot == slot || m.box.sameObject(bed))
        }
        return if (conflict) Observation(State.UNCLEAR) else local
    }

    fun fieldLabel(hints: List<Candidate>): Candidate? {
        val crops = hints.filter { it.label.category == "crop" && it.label.kind == Place.PLOT &&
            it.label.state == "ripe" && it.cosine >= .90 }
        if (crops.map { it.label.id }.distinct().size != 1) return null
        return crops.maxByOrNull { it.cosine }
    }

    /** Positive vegetation + texture at each diamond. This only establishes
     * occupancy, never the species, maturity or presence of a tool. */
    fun foliage(frame: HarvestFrame, p: OverlayPoint, w: Int, h: Int): Boolean {
        var plants = 0
        var colorful = 0
        var textured = 0
        for (row in -3..3) {
            var low = 255
            var high = 0
            for (col in -7..7) {
                val x = p.x + col * w / 32
                val y = p.y + row * h / 18 - h / 8
                if (x !in 0 until frame.w || y !in 0 until frame.h) return false
                val c = frame.rgb[y * frame.w + x]
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                if (g >= 72 && g > b + 35 && (g > r - 21 || r > 170 && g > 106)) plants++
                else if (r >= 150 && r > g + 45 && g > b + 12 && r > b + 80) colorful++
                low = minOf(low, r)
                high = maxOf(high, r)
            }
            if (high - low >= 36) textured++
        }
        // Ripe red crops hide much of the green foliage. Red alone can
        // be bare soil; require co-located leaves, red fruit and texture.
        // Occupancy only: species and native sickle proof remain separate.
        return foliageEvidence(plants,colorful,textured)
    }

    internal fun foliageEvidence(leaves:Int,fruit:Int,textureRows:Int):Boolean =
        textureRows >= 5 && (leaves >= 42 || leaves >= 15 && fruit >= 25 && leaves + fruit >= 65)

    /** Mature corn's tall yellow-green heads occupy the upper part of every
     * measured diamond while stalks and exposed soil remain below. The normal
     * green+soil seedling test can therefore vote SHOOT on a ripe corn bed.
     * This is additional live maturity evidence only; it never supplies the
     * species, tool identity, or a route on its own. */
    fun matureCornTile(frame: HarvestFrame, p: OverlayPoint, w: Int, h: Int): Boolean {
        fun sample(up: Double, minimum: Int, dx:Int, dy:Int): Boolean {
            var total = 0
            var yellow = 0
            var textured = 0
            var earth = 0
            for (row in -4..4) {
                var low = 255
                var high = 0
                for (col in -8..8) {
                    val x = p.x + dx + col * w / 40
                    val y = p.y + dy - (h * up).toInt() + row * w / 50
                    if (x !in 0 until frame.w || y !in 0 until frame.h) return false
                    val c = frame.rgb[y * frame.w + x]
                    val r = c shr 16 and 255
                    val g = c shr 8 and 255
                    val b = c and 255
                    if (r >= 165 && g >= 136 && g * 100 >= r * 85 && g - b >= 65 && b <= 115) {
                        yellow++
                        // Texture within ripe yellow heads, not an edge where
                        // a flat yellow roof meets grass or bare soil.
                        low = minOf(low, r)
                        high = maxOf(high, r)
                    }
                    if (VisibleWheatVision.earth(c)) earth++
                    total++
                }
                if (high - low >= 28) textured++
            }
            return yellow * 100 >= total * minimum && earth * 100 <= total * 12 && textured >= 5
        }
        // At farther zooms the measured footprint can differ by a few pixels
        // along a visible stalk. Search only within one tenth of this tile;
        // both separated bands must still pass the original color/texture gates.
        for(dx in listOf(0,-w/10,w/10))for(dy in listOf(0,-h/12,h/12))
            if(sample(.80,65,dx,dy) && sample(.45,43,dx,dy))return true
        return false
    }

    /** Green canopies sometimes hide the two lower soil edges. Segment textured
     * vegetation from uniform lawn locally, then run the existing physical edge
     * and missing-cell checks on the mask. Classification uses the original RGB. */
    fun measure(f: HarvestFrame, mask: ScanBox?, region: ScanBox, shape: WheatFieldShape,
                reference: VisibleWheatField? = null): VisibleWheatField? {
        MappedWheatVision.locate(f, mask, region, shape, reference)?.let { return it }
        if (!region.fits(f.w, f.h) || mask?.overlaps(region) == true) return null
        val radius = (region.w / 90).coerceIn(1, 4)
        val pad = region.w / 4
        val segmented = IntArray(f.rgb.size)
        val offsets = intArrayOf(-radius, radius, -radius * f.w, radius * f.w)
        for (y in maxOf(radius, region.y - pad) until minOf(f.h - radius, region.bottom + pad)) {
            for (x in maxOf(radius, region.x - pad) until minOf(f.w - radius, region.right + pad)) {
                val i = y * f.w + x
                val c = f.rgb[i]
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                if (VisibleWheatVision.earth(c) || HarvestVision.wheat(c)) {
                    segmented[i] = c
                } else if (g > b + 25 && g > 68 && g >= r - 28) {
                    val texture = offsets.count { delta ->
                        val n = f.rgb[i + delta]
                        abs(r - (n shr 16 and 255)) + abs(g - (n shr 8 and 255)) >= 40
                    }
                    segmented[i] = if (texture >= 1) 0xb55124 else c
                }
            }
        }
        return MappedWheatVision.locate(HarvestFrame(f.w, f.h, segmented), mask, region, shape, reference)
    }

    /** Only for a missed menu tap after a completed harvest. One far
     * corner may be washed out by a cloud. Require real furrows in both
     * lower samples within that diamond, and strict bare soil at the tap.
     * This is never a crop-state vote or permission to drag. */
    fun canReopen(f: HarvestFrame, field: VisibleWheatField, selected: Int, mask: ScanBox?): Boolean {
        val bare = VisibleWheatVision.vacancies(f,field,mask)
        if (selected !in bare) return false
        if (bare.size == field.tileCount) return true
        if (field.tileCount != 12 || bare.size != 11) return false
        val p = field.points[field.points.indices.single { it !in bare }]
        val w = field.tileW
        val h = field.tileH
        if (!VisibleWheatVision.inside(f,p,w,h,mask) ||
            WheatSurvey.occupied(f,p,w,h) || foliage(f,p,w,h)) return false
        val y = p.y + h*18/100
        return PlantVision.isSoil(f,OverlayPoint(p.x-w/11,y),w*2/3,h/2) &&
            PlantVision.isSoil(f,OverlayPoint(p.x+w/11,y),w*2/3,h/2)
    }

    fun inspect(frame: HarvestFrame, field: VisibleWheatField, mask: ScanBox?,
                classify: (HarvestFrame, List<ScanBox>) -> List<Pair<ScanBox, Candidate>> = VisionBrain::plantingHints): Observation {
        val w = field.tileW
        val h = field.tileH
        val unclear = Observation(State.UNCLEAR)
        if (!field.points.all { VisibleWheatVision.inside(frame, it, w, h, mask) }) return unclear
        val empty = VisibleWheatVision.empty(frame, field, mask)
        if (empty == field.tileCount) return Observation(State.EMPTY)
        if (empty != 0) return unclear
        val sprouts = field.points.count { WheatSurvey.shoots(frame, it, w, h) }
        // Only a genuinely tall, fully occupied corn canopy may challenge a
        // seedling vote. Ordinary seedlings still short-circuit without a
        // model guess, and mixed/obscured evidence remains non-actionable.
        val cornTiles = if (sprouts == 0) 0 else field.points.count { p ->
            val upper = ScanBox(p.x - w / 3, p.y - h * 3 / 2, w * 2 / 3 + 2, h * 3 / 2 + h / 4)
            upper.fits(frame.w, frame.h) && mask?.overlaps(upper) != true &&
                matureCornTile(frame, p, w, h)
        }
        // Incomplete canopy stays uncertain, not visually ripe. The native
        // sickle probe can resolve this without weakening the visual gate.
        val tallCorn = cornTiles == field.tileCount
        if (sprouts == field.tileCount && !tallCorn) {
            // A largely tall canopy with one missing/obscured tile is not a
            // proven seedling bed either. Recheck, don't harvest or sow.
            return if (cornTiles >= (field.tileCount * 3 + 3) / 4) unclear else Observation(State.PLANTED)
        }
        if (!field.points.all { WheatSurvey.occupied(frame, it, w, h) || foliage(frame, it, w, h) }) return unclear
        val bed = field.bounds()
        val probes = listOf(bed, bed.copy(y = bed.y - h, h = bed.h + h),
            bed.copy(x = bed.x + bed.w / 8, w = bed.w * 3 / 4, y = bed.y - h / 2))
            .filter { it.fits(frame.w, frame.h) && mask?.overlaps(it) != true }
        val hints = classify(frame, probes).filter { it.first in probes }.distinctBy { it.first }.map { it.second }
        val match = fieldLabel(hints)
        // If normal sprouts overlap ripe corn, require two independent
        // geometrical probes to agree with the signed ripe corn label. Other
        // crops and the standard no-sprout path retain their prior checks.
        val cornAgrees = tallCorn && hints.count { c -> c.label.id == Crop.CORN.fieldId &&
            c.label.category == "crop" && c.label.kind == Place.PLOT &&
            c.label.state == "ripe" && c.cosine >= .90 } >= 2
        if (match != null && (sprouts == 0 || match.label.id == Crop.CORN.fieldId && cornAgrees)) {
            val crop = match.label.let { FieldCrop(it.id, it.th, it.en) }
            return Observation(State.MATURE, match.cosine, crop)
        }
        if (hints.any { it.label.category == "crop" && it.label.state == "ripe" } || tallCorn) return unclear
        // An established bed with positive occupancy and no recognized
        // mature crop is a growing bed; there is no seedling species class.
        return Observation(State.GROWING)
    }

    fun sickle(f: HarvestFrame, field: VisibleWheatField, selected: Int, mask: ScanBox?): Tool? {
        val s = WheatSickleFingerprint.find(f, field) ?: return null
        val p = field.points[selected]
        fun distance(q: OverlayPoint) = abs(q.x - s.target.x).toDouble() / field.tileW +
            abs(q.y - s.target.y).toDouble() / field.tileH
        if (distance(p) > .85 || field.points.minByOrNull(::distance) != p ||
            mask?.overlaps(ScanBox(s.handle.x - 6, s.handle.y - 6, 13, 13)) == true) return null
        return Tool(s.handle)
    }

    fun seed(f: HarvestFrame, field: VisibleWheatField, selected: Int, mask: ScanBox?, crop: Crop,
             page:SeedMenuPager.Page?=null,
             classify:(HarvestFrame,List<ScanBox>)->List<Pair<ScanBox,Candidate>> = VisionBrain::plantingHints): Tool? {
        if(selected !in field.points.indices)return null
        val p=field.points[selected]
        // A verified native page-one menu is a stronger independent context
        // than guessing a fixed wheat position at every zoom. Locate icons
        // by adjacent badge geometry without reading any stock amount.
        if(page!=null && page.page!=1)return null
        val otherIcons = if (page != null) {
            val related=pageIconProbes(f,page.anchor?:p,page,mask)
            // Check the two best-ranked scales at each badge first.
            // A complete five-label page, with no equal or conflicting
            // badges, is strong independent evidence; do not classify
            // redundant smaller crops. An incomplete/ambiguous page still
            // evaluates every remaining proposal on the same fresh frame.
            val groups=related.entries.groupBy{it.value}
            val initial=groups.values.flatMap{it.take(2).map{entry->entry.key}}
            val first=classify(f,initial)
            val results=if(fullSeedPage(first,related))first else
                first+classify(f,related.keys.filterNot{it in initial})
            val match = uniqueSeed(crop, results, related)
            if (match != null) return match.copy(stock = null)
            // A detected target rejected by uniqueSeed is ambiguous. When
            // the target is missing, only unrelated positions may fall back.
            val recognized = results.filter { (box, hit) -> box in related && isMenuEvidence(hit) }
            if (recognized.any { it.second.label.id == crop.pickerId }) return null
            recognized
        } else emptyList()
        fun disputed(point: OverlayPoint, expected: Crop) = otherIcons.any { (box, hit) ->
            hit.label.id != expected.pickerId && point.x in box.x until box.right && point.y in box.y until box.bottom
        }
        // Legacy/native small wheat fingerprint remains a second independent
        // path, never used on a known other page, with no count requirement.
        val picker=VisibleWheatVision.inspect(f,mask,field,openedBed=true).selection ?: return null
        if(picker.selected!=selected)return null
        val wheat=picker.seed
        if (disputed(wheat, Crop.WHEAT)) return null
        if(crop==Crop.WHEAT)return Tool(wheat)
        val unit=(p.y-wheat.y)/4
        if(unit<6)return null
        val related=SeedBadge.find(f,p,unit,mask,readStock=false).flatMap{badge->badge.icons(unit).map{it to badge}}
            .filter{(box,_)->box.fits(f.w,f.h)&&mask?.overlaps(box)!=true &&
                abs(box.x+box.w/2-wheat.x)+abs(box.y+box.h/2-wheat.y)>unit}
            .sortedBy{(box,_)->abs(box.w-2*unit)}.toMap()
        return uniqueSeed(crop,classify(f,related.keys.toList()),related)
            ?.takeUnless { disputed(it.point, crop) }?.copy(stock=null)
    }

    /** Page controls fix the native UI scale independently of the farm zoom.
     * Group the same pale badge across nearby scales and scan every icon at
     * the preferred scale before secondary crops. A badge is localization,
     * not a stock check or a crop prediction. */
    internal fun pageIconProbes(f: HarvestFrame, p: OverlayPoint, page: SeedMenuPager.Page,
                                mask: ScanBox?): Map<ScanBox,SeedBadge> {
        if(page.page!=1)return emptyMap()
        val unit=(page.diameter/2).coerceAtLeast(6)
        val badges=mutableListOf<SeedBadge>()
        for(factor in listOf(1.0,.82,1.20)){
            val u=(unit*factor).toInt().coerceAtLeast(6)
            for(b in SeedBadge.find(f,p,u,mask,readStock=false,verifiedMenu=true)){
                if(b.cx !in page.area.x until page.area.right ||
                    b.cy !in page.area.y until minOf(page.area.bottom,page.back.y-unit/2) ||
                    badges.any{abs(it.cx-b.cx)+abs(it.cy-b.cy)<=unit})continue
                badges+=b
            }
        }
        val ordered=badges.sortedBy{abs(it.cx-p.x)+abs(it.cy-p.y)}
        return listOf(1.4,1.6,1.18,.95).flatMap{factor->
            val radius=(unit*factor).toInt().coerceAtLeast(10)
            ordered.map{b->ScanBox(b.cx-radius,b.cy-radius,radius*2,radius*2,ScanHint.PRODUCT) to b}
        }.filter{(box,_)->box.fits(f.w,f.h)&&mask?.overlaps(box)!=true}.toMap()
    }

    private fun isMenuEvidence(hit: Candidate) = hit.cosine >= .90 &&
        (SeedPickerKnowledge.isLabel(hit.label) || InventoryKnowledge.isLabel(hit.label))

    internal fun fullSeedPage(results:List<Pair<ScanBox,Candidate>>,badges:Map<ScanBox,SeedBadge>):Boolean {
        val locations=badges.values.toSet()
        if(locations.size!=SeedPickerKnowledge.ids.size)return false
        val byBadge=results.filter{(box,hit)->box in badges && isMenuEvidence(hit)}
            .groupBy{badges.getValue(it.first)}
        if(byBadge.keys!=locations)return false
        val labels=byBadge.values.map{hits->hits.map{it.second.label.id}.distinct().singleOrNull()}
        return labels.none{it==null} && labels.toSet()==SeedPickerKnowledge.ids
    }

    internal fun uniqueSeed(crop: Crop, results: List<Pair<ScanBox, Candidate>>,
                            badges: Map<ScanBox, SeedBadge>): Tool? {
        val icons = results.filter { (box, hit) -> box in badges && isMenuEvidence(hit) }
        val target = icons.filter { it.second.label.id == crop.pickerId }.maxByOrNull { it.second.cosine } ?: return null
        val badge = badges.getValue(target.first)
        if (icons.any { (box, hit) -> (badges[box] == badge) != (hit.label.id == crop.pickerId) }) return null
        return Tool(OverlayPoint(target.first.x + target.first.w / 2, target.first.y + target.first.h / 2), badge.stock)
    }

    /** Block a central paper dialog or a dimmed scene. Never tap an alert, even
     * when its text is unfamiliar. No action for purchase/sale/speed-up exists. */
    enum class Cover { CLEAR, DIM, DIALOG }
    fun covered(f: HarvestFrame) = cover(f) != Cover.CLEAR
    fun cover(f: HarvestFrame): Cover {
        var light = 0
        var dim = 0
        var total = 0
        for (y in f.h / 3 until 2 * f.h / 3 step 4) for (x in f.w / 3 until 2 * f.w / 3 step 4) {
            val c = f.rgb[y * f.w + x]
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            if (r > 222 && g > 187 && b > 125 && r >= g - 12) light++
            if (maxOf(r, g, b) < 90) dim++
            total++
        }
        return when {
            total == 0 || light * 100 > total * 48 -> Cover.DIALOG
            dim * 100 > total * 78 -> Cover.DIM
            else -> Cover.CLEAR
        }
    }
}
