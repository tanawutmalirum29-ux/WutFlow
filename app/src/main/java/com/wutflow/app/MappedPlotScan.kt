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
        return hits + confirmed
    }

    companion object {
        private val mixed = Identity("plot.field","ข้าวสาลีสุกบางส่วน","Partly ripe wheat","plot",Place.PLOT)
        private val soil = Identity("plot.field","เห็นร่องดินบางส่วน","Visible furrows","plot",Place.PLOT)

        fun fragments(f: HarvestFrame, mask: ScanBox?, template: FarmLayoutTemplate, fit: LayoutFit?,
                      hits: List<ScanMatch>): List<ScanMatch> {
            if (fit == null || !fit.stable || fit.anchors < 2 || fit.residual > .20) return emptyList()
            return template.points.mapNotNull { target ->
                if (!target.field || hits.any { it.layoutPoint?.slot == target.slot }) return@mapNotNull null
                val w = target.w * fit.scale
                val h = target.h * fit.scale
                val cx = fit.x(target)
                val cy = fit.y(target)
                if (w < 84 || h < 40 || cx !in 0.0..f.w.toDouble() || cy !in 0.0..f.h.toDouble()) return@mapNotNull null
                // A mixed ripe/empty bed is not homogeneous soil or wheat.
                // Use the stable map to limit the search, then recover its real
                // footprint and positive crop/soil pixels. Read-only display only.
                val roi=MappedWheatVision.projection(target,fit,f)
                if(roi!=null && roi.x>=f.w*.10 && roi.right<=f.w*.90 &&
                    roi.y>=f.h*.12 && roi.bottom<=f.h*.84 && mask?.overlaps(roi)!=true) {
                    val local=WheatSurvey.local(f,mask,roi)
                    if(local!=null && WheatTile.RIPE in local.tiles &&
                        WheatTile.EMPTY in local.tiles && local.tiles.count{it!=WheatTile.UNKNOWN}>=9) {
                        val b=local.box.copy(hint=ScanHint.LAYOUT)
                        if(b.fits(f.w,f.h) && mask?.overlaps(b)!=true &&
                            hits.none{it.layoutPoint?.slot==target.slot || it.box.sameObject(b)})
                            return@mapNotNull ScanMatch(b,mixed,local.tiles.count{it!=WheatTile.UNKNOWN}/12.0,layoutPoint=target)
                    }
                    // At some zooms the crop canopy obscures a near rim. A
                    // spatially separate gold + soil observation is sufficient
                    // to mark the number, never to claim a complete action route.
                    val crop=HarvestFrame(roi.w,roi.h,IntArray(roi.w*roi.h){i->f.rgb[(roi.y+i/roi.w)*f.w+roi.x+i%roi.w]})
                    if(WheatSurvey.mixedCrop(crop) && hits.none{it.box.sameObject(roi)})
                        return@mapNotNull ScanMatch(roi,mixed,.86,layoutPoint=target)
                }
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
