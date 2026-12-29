package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Read-only screen annotations for beds cropped by the HUD. A numbered
 * fragment is neither a new map anchor nor evidence that a whole bed is empty. */
internal class MappedPlotScan {
    private var previous = emptyList<ScanMatch>()

    fun clear() { previous = emptyList() }

    fun annotate(frame: HarvestFrame, mask: ScanBox?, template: FarmLayoutTemplate?, fit: LayoutFit?,
                 hits: List<ScanMatch>, commit: Boolean): List<ScanMatch> {
        val current = if (template != null) fragments(frame,mask,template,fit,hits) else emptyList()
        val confirmed = current.filter { hit ->
            previous.any { it.layoutPoint == hit.layoutPoint && it.box.iou(hit.box) >= .60 }
        }
        if (commit) previous = current
        // A classifier can see just the ripe cluster within a mixed bed.
        // A verified larger footprint replaces that fragment, not a second label.
        val expanded=confirmed.mapNotNull{it.layoutPoint?.slot}.toSet()
        return hits.filterNot{it.layoutPoint?.slot in expanded} + confirmed
    }

    companion object {
        private val soil = Identity("plot.field","เห็นร่องดินบางส่วน","Visible furrows","plot",Place.PLOT)
        private val occupied=Identity("plot.field","ปลูกแล้ว","Planted","plot",Place.PLOT)
        private val vacant=Identity("plot.field","ว่าง","Empty","plot",Place.PLOT)

        fun fragments(f: HarvestFrame, mask: ScanBox?, template: FarmLayoutTemplate, fit: LayoutFit?,
                      hits: List<ScanMatch>): List<ScanMatch> {
            if (fit == null || !fit.stable || fit.anchors < 2 || fit.residual > .20) return emptyList()
            // A complete foliage footprint can establish occupancy, not
            // a crop species. Only the visual classifier supplies names.
            val canopy by lazy {
                VisibleRipeWheatVision.fields(f,mask,allowPartial=false).map{it.bounds()}
            }
            return template.points.mapNotNull { target ->
                if (!target.field) return@mapNotNull null
                val existing=hits.firstOrNull { it.layoutPoint?.slot == target.slot }
                if(existing!=null && (existing.label.id !in setOf("crop.wheat","crop.field_empty") ||
                    existing.label.category=="crop" && existing.label.state=="ripe")) return@mapNotNull null
                val w = target.w * fit.scale
                val h = target.h * fit.scale
                val cx = fit.x(target)
                val cy = fit.y(target)
                if (w < (if(target.wheatShape==WheatFieldShape.L4)65 else 84) ||
                    h < (if(target.wheatShape==WheatFieldShape.L4)26 else 40) || cx !in 0.0..f.w.toDouble() || cy !in 0.0..f.h.toDouble()) return@mapNotNull null
                // A mixed ripe/empty bed is not homogeneous soil or wheat.
                // Use the stable map to limit the search, then recover its real
                // footprint and positive crop/soil pixels. Read-only display only.
                val roi=MappedWheatVision.projection(target,fit,f)
                val edgeSafe=existing!=null || fit.anchors>=3 && fit.residual<=.10
                if(roi!=null && roi.x>=f.w*(if(edgeSafe).05 else .10) && roi.right<=f.w*(if(edgeSafe).98 else .90) &&
                    roi.y>=f.h*(if(edgeSafe).08 else .12) && roi.bottom<=f.h*(if(edgeSafe).91 else .84) && mask?.overlaps(roi)!=true) {
                    val local=WheatSurvey.local(f,mask,roi,target.wheatShape)
                    // A measured bed can establish empty/occupied status,
                    // but a golden/green pixel is not a crop species. Do not
                    // manufacture names or partial-ripe labels from colors.
                    if(local!=null && local.tiles.count{it!=WheatTile.UNKNOWN}>=(local.field.tileCount*3+3)/4 &&
                        hits.none{it.layoutPoint?.slot!=target.slot && it.box.sameObject(local.box)}) {
                        val empty=local.tiles.count{it==WheatTile.EMPTY}
                        val planted=local.tiles.any{it==WheatTile.SHOOT || it==WheatTile.GREEN || it==WheatTile.RIPE}
                        val tag=when {
                            empty==local.field.tileCount -> if(target.wheatShape==WheatFieldShape.L4)
                                Identity("plot.field","ว่าง $empty ช่อง","$empty empty","plot",Place.PLOT) else vacant
                            planted -> if(empty>0) Identity("plot.field","ปลูกแล้ว • ว่าง $empty ช่อง","Planted • $empty empty","plot",Place.PLOT) else occupied
                            else -> null
                        }
                        if(tag!=null)return@mapNotNull ScanMatch(local.box.copy(hint=ScanHint.LAYOUT),tag,1.0,layoutPoint=target)
                    }
                    if(target.wheatShape==WheatFieldShape.L4)return@mapNotNull null
                    val whole=canopy.filter{b->
                        b.iou(roi)>=.55 && b.w/roi.w.toDouble() in .75..1.25 &&
                            b.h/roi.h.toDouble() in .60..1.65 &&
                            hits.none{it.layoutPoint?.slot!=target.slot && it.box.sameObject(b)}
                    }.maxByOrNull{it.iou(roi)}
                    if(whole!=null)return@mapNotNull ScanMatch(whole.copy(hint=ScanHint.LAYOUT),occupied,1.0,layoutPoint=target)
                }
                if(existing!=null || target.wheatShape==WheatFieldShape.L4)return@mapNotNull null
                val sw = (w * .25).roundToInt()
                val sh = (h * .24).roundToInt()
                val samples = mutableListOf<OverlayPoint>()
                var checked = 0
                for (j in -3..3) for (i in -4..4) {
                    if (abs(i) + abs(j) > 4) continue
                    val p = OverlayPoint((cx + i*w/10).roundToInt(), (cy + j*h/10).roundToInt())
                    if (p.x !in (f.w*.10).toInt()..(f.w*.90).toInt() || p.y > f.h*.84 ||
                        !VisibleWheatVision.inside(f,p,sw,sh,mask)) continue
                    checked++
                    if (PlantVision.isBedSoil(f,p,sw,sh)) samples += p
                }
                if (samples.size < 8 || samples.size*2 < checked) return@mapNotNull null
                val l = samples.minOf { it.x }
                val r = samples.maxOf { it.x }
                val t = samples.minOf { it.y }
                val b = samples.maxOf { it.y }
                if (r-l < w*.39 || b-t < h*.19) return@mapNotNull null
                val box = ScanBox(l-sw/3,t-sh/4,r-l+2*(sw/3),b-t+2*(sh/4),ScanHint.LAYOUT)
                if (mask?.overlaps(box)==true || hits.any { it.box.sameObject(box) }) return@mapNotNull null
                ScanMatch(box,soil,samples.size.toDouble()/checked,layoutPoint=target)
            }
        }
    }
}
