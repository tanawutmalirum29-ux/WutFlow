package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Map is a navigation prior only. A positive field classifier must independently
 * confirm the exact projected plot before a tap or crop drag is allowed. */
internal object WheatMapNavigator {
    sealed class Step {
        data object Inspect:Step()
        data object WaitForCrop:Step()
        data class Found(val choice:WheatBedChoice):Step()
        data class Pan(val points:List<OverlayPoint>):Step()
    }
    fun readyFit(template:FarmLayoutTemplate,matches:List<ScanMatch>,f:HarvestFrame):LayoutFit? {
        // Avoid weak/carried registration and inference from layout-only grass.
        val observed=matches.filter{it.score>=.85 && it.box.hint!=ScanHint.LAYOUT && (!it.label.id.startsWith("crop.") || it.box.hint==ScanHint.FIELD && it.score>=.90)}
        return StandardFarmLayout.fit(template,observed,f.w,f.h)?.takeIf{it.stable&&it.anchors>=2&&it.residual<=.20}
    }
    fun decide(f:HarvestFrame,mask:ScanBox?,target:LayoutPoint,fit:LayoutFit?,
               choices:List<WheatBedChoice>,matches:List<ScanMatch>):Step {
        if(fit==null || !fit.stable || fit.anchors<2 || fit.residual>.20)return Step.Inspect
        val x=fit.x(target);val y=fit.y(target);val s=fit.scale
        val projectedW=target.w*s;val projectedH=target.h*s
        val ranked=choices.mapNotNull{choice->
            val field=choice.field
            val cx=field.points.sumOf{it.x}.toDouble()/12;val cy=field.points.sumOf{it.y}.toDouble()/12
            val w=(field.points.maxOf{it.x}-field.points.minOf{it.x}+field.tileW).toDouble()
            val h=(field.points.maxOf{it.y}-field.points.minOf{it.y}+field.tileH).toDouble()
            val d=hypot(cx-x,cy-y)/s
            if(d<=.40 && w/projectedW in .65..1.55 && h/projectedH in .60..1.65)choice to d else null
        }.sortedBy{it.second}
        if(ranked.isNotEmpty()&&(ranked.size==1||ranked[1].second-ranked[0].second>.18))
            return Step.Found(ranked.first().first)
        // If the projected plot is already fully visible, do not pan away or
        // choose a neighboring crop. Wait for actual pixels to qualify.
        if(x-projectedW/2>=f.w*.12 && x+projectedW/2<=f.w*.88 &&
            y-projectedH/2>=f.h*.14 && y+projectedH/2<=f.h*.82)return Step.WaitForCrop
        val dx=(f.w*.5-x).coerceIn(-f.w*.28,f.w*.28).roundToInt()
        val dy=(f.h*.48-y).coerceIn(-f.h*.27,f.h*.27).roundToInt()
        if(abs(dx)+abs(dy)<f.h*.07)return Step.Inspect
        // Start camera drag only on real, unobstructed grass, not a machine,
        // crop, HUD, toolbar, guessed map object, or the floating W.
        val obstacles=matches.map{it.box}+choices.map{c->
            val p=c.field.points;val w=c.field.tileW;val h=c.field.tileH
            ScanBox(p.minOf{it.x}-w/2,p.minOf{it.y}-h,p.maxOf{it.x}-p.minOf{it.x}+w,p.maxOf{it.y}-p.minOf{it.y}+2*h)
        }
        fun grass(px:Int,py:Int):Boolean{
            val r=maxOf(5,f.h/45)
            val box=ScanBox(px-r,py-r,2*r+1,2*r+1)
            if(mask?.overlaps(box)==true||obstacles.any{it.overlaps(box)})return false
            var n=0;var green=0
            for(yy in py-r..py+r step 2)for(xx in px-r..px+r step 2){
                if(xx !in 0 until f.w||yy !in 0 until f.h)return false
                val c=f.rgb[yy*f.w+xx];val red=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;n++
                if(g>=red+10 && g>=b+20 && g in 95..225)green++
            }
            return green*100>=n*92
        }
        for(yy in listOf(.48,.34,.62,.24,.73))for(xx in listOf(.5,.35,.65,.25,.75)){
            val px=(f.w*xx).roundToInt();val py=(f.h*yy).roundToInt()
            val q=OverlayPoint(px+dx,py+dy)
            if(q.x !in (f.w*.12).toInt()..(f.w*.88).toInt()||q.y !in (f.h*.14).toInt()..(f.h*.82).toInt())continue
            val l=minOf(px,q.x); val t=minOf(py,q.y)
            if(mask?.overlaps(ScanBox(l,t,abs(dx)+1,abs(dy)+1))==true)continue
            if(grass(px,py))return Step.Pan(listOf(OverlayPoint(px,py),q))
        }
        return Step.Inspect
    }
}
