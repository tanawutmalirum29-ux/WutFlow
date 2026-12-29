package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Landmarks guide the camera. Only independent live tile evidence can select a crop. */
internal object WheatMapNavigator {
    sealed class Step {
        data object Inspect:Step()
        data object WaitForCrop:Step()
        data class Found(val choice:WheatBedChoice):Step()
        data class Pan(val points:List<OverlayPoint>,val searching:Boolean=false):Step()
    }

    private val plot=Identity("plot.field","แปลง","Plot","crop",Place.PLOT)

    /** A measured footprint is one observation even if the crop classifier
     * also returned several windows for the soil and the plants on that bed. */
    fun landmarks(template:FarmLayoutTemplate,matches:List<ScanMatch>,beds:List<WheatObservation>):List<ScanMatch> {
        val measured=beds.mapNotNull { bed ->
            val coverage=bed.tiles.count{it!=WheatTile.UNKNOWN}/bed.field.tileCount.toDouble()
            if(coverage>=.90)ScanMatch(bed.box,plot,coverage) else null
        }
        val seen=matches.filter { m ->
            m.box.hint!=ScanHint.LAYOUT && m.score>=.85 &&
                if(m.label.category=="crop") m.box.hint==ScanHint.FIELD && m.score>=.90 &&
                    measured.none{it.box.overlapsCenter(m.box)}
                else template.points.any{!it.field && it.id==m.label.id}
        }
        return seen+measured
    }

    private fun ScanBox.overlapsCenter(other:ScanBox) =
        other.x+other.w/2 in x..right && other.y+other.h/2 in y..bottom

    fun readyFit(template:FarmLayoutTemplate,matches:List<ScanMatch>,f:HarvestFrame,
                 beds:List<WheatObservation> = emptyList(),prior:LayoutFit?=null):LayoutFit? {
        val observed=landmarks(template,matches,beds)
        return StandardFarmLayout.fit(template,observed,f.w,f.h,prior)
            ?.takeIf{it.stable && it.anchors>=2 && it.residual<=.20}
    }

    private fun distance(field:VisibleWheatField,target:LayoutPoint,fit:LayoutFit):Double? {
        if(field.shape!=target.wheatShape)return null
        val b=field.bounds()
        val d=hypot(b.x+b.w*.5-fit.x(target),b.y+b.h*.5-fit.y(target))/fit.scale
        return d.takeIf{it<=.40 && b.w/(target.w*fit.scale) in .65..1.55 &&
            b.h/(target.h*fit.scale) in .60..1.65}
    }

    fun targetBed(beds:List<WheatObservation>,target:LayoutPoint,fit:LayoutFit?):WheatObservation? {
        if(fit==null || !fit.stable || fit.anchors<2 || fit.residual>.20)return null
        val ranked=beds.mapNotNull { bed -> distance(bed.field,target,fit)?.let{bed to it} }.sortedBy{it.second}
        return ranked.firstOrNull()?.takeIf{ranked.size==1 || ranked[1].second-it.second>.18}?.first
    }

    fun decide(f:HarvestFrame,mask:ScanBox?,target:LayoutPoint,fit:LayoutFit?,
               choices:List<WheatBedChoice>,matches:List<ScanMatch>,beds:List<WheatObservation> = emptyList()):Step {
        if(fit==null || !fit.stable || fit.anchors<2 || fit.residual>.20)return Step.Inspect
        val x=fit.x(target);val y=fit.y(target)
        val halfW=target.w*fit.scale/2;val halfH=target.h*fit.scale/2
        val visible=x-halfW>=f.w*.12 && x+halfW<=f.w*.88 && y-halfH>=f.h*.14 && y+halfH<=f.h*.82
        val dx=f.w*.5-x;val dy=f.h*.48-y
        // Recenter edge beds before opening the game tool, even when all tiles
        // were detected. Keep the crop picker and the route away from the HUD.
        if((!visible || abs(dx)>f.w*.16 || abs(dy)>f.h*.17) && abs(dx)+abs(dy)>=f.h*.07) {
            val obstacles=matches.map{it.box}+beds.map{it.box}+choices.map{it.field.bounds()}
            return grassDrag(f,mask,obstacles,dx,dy)?.let{Step.Pan(it)} ?: Step.Inspect
        }
        if(!visible)return Step.Inspect
        if(beds.isNotEmpty()){
            val candidate=targetBed(beds,target,fit)
            return candidate?.choice?.takeIf{it in choices}?.let{Step.Found(it)} ?: Step.WaitForCrop
        }
        val ranked=choices.mapNotNull{choice-> distance(choice.field,target,fit)?.let{choice to it} }.sortedBy{it.second}
        return if(ranked.isNotEmpty() && (ranked.size==1 || ranked[1].second-ranked[0].second>.18))
            Step.Found(ranked.first().first) else Step.WaitForCrop
    }

    /** A single landmark may suggest which part of the farm to reveal, never a
     * field number. Small search movements require visual farm evidence. */
    fun explore(f:HarvestFrame,mask:ScanBox?,template:FarmLayoutTemplate,target:LayoutPoint,
                matches:List<ScanMatch>,beds:List<WheatObservation>,attempt:Int):Step {
        val seen=landmarks(template,matches,beds)
        if(attempt !in 0..3 || seen.isEmpty())return Step.Inspect
        val single=seen.firstOrNull{m->m.score>=.90 && template.points.count{it.id==m.label.id}==1 &&
            m.box.x>1 && m.box.y>1 && m.box.right<f.w-1 && m.box.bottom<f.h-1}
        val hint=single?.let{StandardFarmLayout.fit(template,listOf(it),f.w,f.h)}
        val directions=mutableListOf<Pair<Double,Double>>()
        if(hint!=null)directions+=f.w*.5-hint.x(target) to f.h*.48-hint.y(target)
        // Reveal the rest of the observed cluster first, then adjacent areas.
        val cx=seen.map{it.box.x+it.box.w*.5}.average()
        val cy=seen.map{it.box.y+it.box.h*.5}.average()
        val sx=if(cx>f.w*.5)-1 else 1
        val sy=if(cy>f.h*.5)-1 else 1
        directions+=listOf(sx*f.w*.14 to sy*f.h*.10, -sx*f.w*.19 to 0.0,
            -sx*f.w*.12 to -sy*f.h*.17, sx*f.w*.18 to 0.0)
        val obstacles=matches.map{it.box}+beds.map{it.box}
        for((dx,dy) in directions.drop(attempt)){
            if(abs(dx)+abs(dy)<f.h*.08)continue
            grassDrag(f,mask,obstacles,dx,dy)?.let{return Step.Pan(it,searching=true)}
        }
        return Step.Inspect
    }

    /** Search a dense grid for a patch of real grass. Shorten the same direction
     * if the only available patch is near the edge. Limit diagonal travel so
     * the motion estimator still has enough overlapping texture after a drag. */
    private fun grassDrag(f:HarvestFrame,mask:ScanBox?,obstacles:List<ScanBox>,
                          dx:Double,dy:Double):List<OverlayPoint>? {
        val factor=maxOf(1.0,abs(dx)/(f.w*.20),abs(dy)/(f.h*.20))
        val r=maxOf(5,f.h/45)
        fun grass(px:Int,py:Int):Boolean{
            val box=ScanBox(px-r,py-r,2*r+1,2*r+1)
            if(mask?.overlaps(box)==true||obstacles.any{it.overlaps(box)})return false
            var n=0;var green=0
            for(yy in py-r..py+r step 2)for(xx in px-r..px+r step 2){
                if(xx !in 0 until f.w||yy !in 0 until f.h)return false
                val c=f.rgb[yy*f.w+xx];val red=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;n++
                if(g>=red+25 && g>=b+25 && g in 95..225)green++
            }
            return green*100>=n*92
        }
        val xs=((f.w*.16).roundToInt()..(f.w*.84).roundToInt() step r).sortedBy{abs(it-f.w/2)}
        val ys=((f.h*.20).roundToInt()..(f.h*.78).roundToInt() step r).sortedBy{abs(it-f.h/2)}
        for(length in listOf(1.0,.72,.50)){
            val mx=(dx*length/factor).roundToInt();val my=(dy*length/factor).roundToInt()
            if(hypot(mx.toDouble(),my.toDouble())<f.h*.05)continue
            for(py in ys)for(px in xs){
                val q=OverlayPoint(px+mx,py+my)
                if(q.x !in (f.w*.12).toInt()..(f.w*.88).toInt()||q.y !in (f.h*.14).toInt()..(f.h*.82).toInt())continue
                val path=ScanBox(minOf(px,q.x)-2,minOf(py,q.y)-2,abs(mx)+5,abs(my)+5)
                if(mask?.overlaps(path)==true)continue
                if(grass(px,py))return listOf(OverlayPoint(px,py),q)
            }
        }
        return null
    }
}
