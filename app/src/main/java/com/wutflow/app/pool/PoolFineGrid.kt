package com.wutflow.app.pool

import kotlin.math.*

internal fun fineGridLabel(on:Boolean)=if (on) "ปิดตาราง 32×16" else "เปิดตาราง 32×16"

/** Display coordinates only. No survey, training data or synthetic readings.
 * The renderer and the recapture filter use exactly the same filled strips. */
internal data class PoolFineGrid(val table:Bounds,val strips:List<Bounds>) {
    companion object {
        const val COLUMNS=32
        const val ROWS=16
        const val INK=0xffd8eaff.toInt()
        const val OPACITY=.24f

        fun cell(point:V):Pair<Int,Int>? {
            if (point.x !in .0..2.0 || point.y !in .0..1.0) return null
            return min(COLUMNS,1+(point.x*COLUMNS/2).toInt()) to min(ROWS,1+(point.y*ROWS).toInt())
        }

        fun from(d:Detection,w:Int,h:Int):PoolFineGrid? {
            val t=d.table
            if (t.l<0 || t.t<0 || t.r>w || t.b>h || t.h<128 || t.w<256 ||
                d.balls.isEmpty() || PoolMouths.read(d.pockets)==null) return null
            val thin=max(1,(t.h*.0016).roundToInt())
            val margin=max(3,(t.h*.014).roundToInt())
            val strips=ArrayList<Bounds>(96)
            val cuts=ArrayList<IntRange>()
            val cue=d.balls.singleOrNull { it.number==0 && !it.remembered }?.center
            val ghost=d.ui.contact ?: d.ui.guide?.centre
            val aim=cue?.let { GuideInk.pixel(t,it) }
            val end=ghost?.let { GuideInk.pixel(t,it) }
            val disks=d.balls.map { GuideInk.pixel(t,it.center) to it.radius*t.h*GuideInk.FACE_CLEARANCE }
            val wells=d.pockets.map { GuideInk.pixel(t,it) }
            // Preserve the physical cue and both short painted branches too.
            // Even a faint mark can move the fitted centre of the wood.
            val rays=buildList {
                if (aim!=null) {
                    if (end!=null) add(Triple(aim,end,.010))
                    else d.ui.aimAngle?.let { add(Triple(aim,aim+V.direction(it)*(t.h*2.25),.010)) }
                    d.ui.cueAngle?.let { add(Triple(aim,aim-V.direction(it)*(t.h*2.25),.023)) }
                }
                d.ui.guide?.let { guide ->
                    val center=GuideInk.pixel(t,guide.centre)
                    guide.cueExit?.let { add(Triple(center,center+it*(t.h*.17),.017)) }
                    val target=d.balls.getOrNull(guide.target)?.let { GuideInk.pixel(t,it.center) }
                    if (target!=null) guide.objectExit?.let { add(Triple(target,target+it*(t.h*.17),.017)) }
                }
            }

            fun axis(vertical:Boolean,count:Int) {
                val across=if (vertical) t.w else t.h
                val origin=if (vertical) t.l else t.t
                val start=(if (vertical) t.t else t.l)+margin
                val limit=(if (vertical) t.b else t.r)-margin
                fun normal(p:V)=if (vertical) p.x else p.y
                fun along(p:V)=if (vertical) p.y else p.x
                for (i in 1 until count) {
                    val width=if (i%4==0) thin+1 else thin
                    val lo=origin+(across*i.toDouble()/count-width*.5).roundToInt()
                    val hi=lo+width
                    cuts.clear()
                    fun omit(a:Double,b:Double) {
                        cuts+=floor(a).toInt() until ceil(b).toInt()
                    }
                    fun clear(p:V,r:Double) {
                        val offset=normal(p)-normal(p).coerceIn(lo.toDouble(),hi.toDouble())
                        if (abs(offset)>=r) return
                        val span=sqrt(r*r-offset*offset)
                        omit(along(p)-span,along(p)+span)
                    }
                    for ((p,r) in disks) clear(p,r+1)
                    for (p in wells) clear(p,t.h*.073)
                    if (end!=null) clear(end,t.h*.049)
                    for ((source,dest,half) in rays) {
                        val pad=max(2.0,t.h*half)
                        val a=normal(source)
                        val b=normal(dest)
                        if (min(a,b)<=hi+pad && max(a,b)>=lo-pad) {
                            fun at(x:Double)=along(source)+(along(dest)-along(source))*((x-a)/(b-a)).coerceIn(.0,1.0)
                            val p=if (abs(a-b)<1e-6) along(source) else at(lo-pad)
                            val q=if (abs(a-b)<1e-6) along(dest) else at(hi+pad)
                            omit(min(p,q)-pad,max(p,q)+pad)
                        }
                    }
                    fun add(a:Int,b:Int) {
                        if (b>a) strips+=if (vertical) Bounds(lo,a,hi,b) else Bounds(a,lo,b,hi)
                    }
                    var from=start
                    cuts.sortBy { it.first }
                    for (cut in cuts) {
                        add(from,min(limit,cut.first))
                        from=max(from,cut.last+1)
                    }
                    add(from,limit)
                }
            }
            axis(true,COLUMNS)
            axis(false,ROWS)
            return PoolFineGrid(t,strips)
        }
    }
}

/** Add visible layers after the route history and forecasts are frozen. */
internal fun FocusFrame.overlays(routes:Boolean,grid:Boolean,surveyMode:Boolean):RouteDrawing? {
    val route=guide.takeIf { routes }
    val surveyLayer=survey.takeIf { surveyMode }
    val fine=if (grid && !surveyMode) PoolFineGrid.from(detection,pixels.w,pixels.h) else null
    if (fine==null && surveyLayer==null) return route
    val base=route ?: RouteDrawing(detection.table,pixels.w,pixels.h,
        PoolRoute(emptyList(),if (fine==null) "SURVEY" else "GRID"),disks=detection.balls)
    return base.copy(survey=surveyLayer,fineGrid=fine)
}
