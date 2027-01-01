package com.wutflow.app.pool

import kotlin.math.abs
import kotlin.math.sqrt

/** A route starts at the OBJECT ball. A ray ends at the next possible
 * obstruction, never at an invented stopping distance. The timed
 * solver uses a measured launch or a separate power preview. */
internal data class PoolRoute(val points:List<V>,val end:String,val calibrated:Boolean=false) {
    companion object {
        fun ray(d:Detection,index:Int,ghost:V,axis:V?=null):PoolRoute? {
            val target=d.balls[index]
            val p=target.center
            val r=target.radius
            val v=axis ?: (p-ghost).unit()
            if (v==V.ZERO) return null
            val margin=maxOf(.004,2.0/d.table.h)
            // The measured ghost ring may mark an outline we failed to
            // segment. Never project a different ball through that outline.
            if (d.ui.contact?.let { (it-ghost).length()>r*.8 }==true) return null
            return rayFrom(d,p,r,v,setOf(index,d.balls.indexOfFirst { it.number==0 }))
        }

        /** Geometric continuation only. No predicted stop without speed. */
        fun rayFrom(d:Detection,p:V,r:Double,v:V,skip:Set<Int>):PoolRoute? {
            if(v==V.ZERO)return null
            val margin=maxOf(.004,2.0/d.table.h)
            fun edge(x:Double,dx:Double,limit:Double)=when {
                dx>1e-8 -> (limit-r-x)/dx
                dx< -1e-8 -> (r-x)/dx
                else -> Double.POSITIVE_INFINITY
            }
            val rail=minOf(edge(p.x,v.x,2.0),edge(p.y,v.y,1.0))
            var travel=PoolMouths.read(d.pockets)?.limit(p,v,r,rail) ?: rail
            var end="LIMIT"
            for ((i,b) in d.balls.withIndex()) {
                if(i in skip) continue
                val delta=b.center-p
                val along=delta dot v
                val side=abs(delta dot v.normal())
                val radius=r+b.radius
                if (along<=0 || side>radius+margin) continue
                val dist=along-sqrt(maxOf(0.0,radius*radius-side*side))
                if (dist<travel) {
                    travel=dist
                    end=if (side>=radius-margin) "UNCERTAIN" else "BALL"
                }
            }
            if (!travel.isFinite() || travel<=margin) return null
            return PoolRoute(listOf(p,p+v*travel),end)
        }

        fun plan(ball:Ball,trace:Trace,at:Int):PoolRoute? {
            val points=mutableListOf(ball.p)
            // Object balls have zero spin in this solver, so line segments
            // between exact events preserve the path, including short banks.
            val events=trace.events.filter { e -> e.ms>=at &&
                (e.id==ball.id || e.kind==Impact.BALL && e.other==ball.id) }
            val stamps=events.mapTo(mutableSetOf()) { it.ms }
            for (s in trace.path) if (s.id==ball.id && s.ms>=at && (s.ms in stamps || s.v==V.ZERO)) {
                if ((s.p-points.last()).length()>.001) points+=s.p
                if (points.size==16) return PoolRoute(points,"LIMIT",true)
            }
            val stop=trace.end.single { it.id==ball.id }.p
            if ((stop-points.last()).length()>.001) points+=stop
            if (points.size<2 || (points.last()-ball.p).length()<.002 && points.size==2) return null
            return PoolRoute(points,if (ball.id in trace.potted) "POCKET" else "STOP",true)
        }
    }
}

internal data class RouteDrawing(val table:Bounds,val width:Int,val height:Int,
    val route:PoolRoute,val measured:List<V> = emptyList(),val board:BoardPlan?=null,
    val aim:List<V> = emptyList(),val others:List<List<V>> = emptyList(),
    val rolls:List<RollGuide> = emptyList(),val cueTail:List<V> = emptyList(),val guideCentre:V?=null,
    val pockets:List<V> = emptyList(),val numbers:List<Int?> = emptyList(),
    val primaryNumber:Int?=null,val byBall:Boolean=false,val disks:List<Reading> = emptyList(),
    val selected:Reading?=null,val selectedPocket:V?=null,val selectionAxis:V?=null,val queuedDisks:List<Reading> = emptyList(),val survey:BoardSurvey?=null,
    val gaps:List<Pair<V,V>> = emptyList(),val fineGrid:PoolFineGrid?=null) {
    val hasMotion get()=measured.size>1 || others.isNotEmpty()
}

/** One small list of measured points per moving outline. A lost track
 * stops there. Never jump across a gap or use a forecast to fill one. */
internal class RouteHistory(private val followAll:Boolean=false) {
    private class Trail(val key:Int,val cue:Boolean,start:V) {
        var actual=mutableListOf(start)
        val segments=mutableListOf<List<V>>()
        val gaps=mutableListOf<Pair<V,V>>()
        var samples=1
        var ended=false
    }
    private var pending:RouteDrawing?=null
    private var last=0L
    private var running=false
    private var skipped=false
    private var liveRollSeen=false
    private var trails=emptyList<Trail>()
    fun reset() { pending=null; trails=emptyList(); running=false; liveRollSeen=false; skipped=false }
    fun update(d:Detection?,w:Int,h:Int,ms:Long,focus:PoolFocus?,keys:List<Int>,moving:Boolean,rolls:List<RollGuide> = emptyList()):RouteDrawing? {
        val prior=pending
        if (d==null || d.balls.isEmpty() || keys.size!=d.balls.size || keys.distinct().size!=keys.size) {
            if(moving && ms-last in 1..350)skipped=true else reset()
            return null
        }
        if (prior!=null && (ms-last !in 1..350 || w!=prior.width || h!=prior.height ||
            !sameTable(prior.table,d.table))) reset()
        if (!moving) {
            if (running) reset()
            val board=focus?.board
            val main=board?.lines?.firstOrNull { it.index==board.target } ?: board?.lines?.firstOrNull { it.cue }
            val i=main?.index ?: focus?.target ?: d.balls.indexOfFirst { it.number==0 }.takeIf { it>=0 }
            val route=if (main==null) focus?.route ?: focus?.let { PoolRoute(it.path,it.end) } else
                PoolRoute(main.points,if (board?.contactOnly==true) "BALL" else if (main.potted) "POCKET" else "STOP",
                    requireNotNull(board).calibrated)
            if (focus==null || i==null || route==null || board!=null && main==null) {
                if (focus!=null || d.ui.aimAngle!=null || d.ui.cueAngle!=null) reset()
                else if(trails.isNotEmpty() && trails.all { trail->
                    val observed=d.balls.getOrNull(keys.indexOf(trail.key))
                    observed!=null && !observed.remembered && observed.center==trail.actual.last()
                })last=ms // a fresh observation even when the painted aim vanishes
                return null
            }
            // The meter sometimes returns to rest one frame before motion.
            val armed=pending
            if (armed?.board!=null && armed.board.previewPct==null && board==null && (d.ui.pull ?: 0.0)<.035 &&
                armed.aim.isNotEmpty() && (armed.aim.first()-focus.path.first()).length()<.01 &&
                (armed.aim.last()-focus.path.last()).length()<.018) return armed
            last=ms
            // Freeze the display identities with the plan. A moving frame
            // can reorder the disks or temporarily lose a colour.
            val numbers=d.balls.map { it.displayNumber }
            // Even a red impact ring can have a clearly visible white
            // incoming shaft but no painted exit branches. Avoid tinting
            // that shaft cyan in the next capture. Keep the cue tail.
            val guide=when {
                focus.basis=="AUTO" -> d.ui.contact
                d.ui.guide!=null -> d.ui.guide.centre
                board?.previewPct==null || d.ui.aimAngle==null -> null
                focus.end=="BALL" -> focus.path.last()
                focus.end=="CUSHION" -> d.ui.contact
                else -> null
            }
            pending=RouteDrawing(d.table,w,h,route,board=board,aim=focus.path,cueTail=focus.cueTail,
                guideCentre=guide,pockets=d.pockets,numbers=numbers,primaryNumber=numbers[i])
            val follow=listOf(i)+(board?.lines?.map { it.index } ?: emptyList())
            val indices=if(followAll)follow+d.balls.indices else follow
            trails=indices.distinct().filterNot{d.balls[it].remembered}.map { k ->
                Trail(keys[k],d.balls[k].number==0,d.balls[k].center)
            }
            skipped=false
            return pending
        }
        running=true
        if(rolls.isNotEmpty()) liveRollSeen=true
        if(followAll && pending==null) {
            // The recording may begin mid-shot. Start only at observed disks.
            pending=RouteDrawing(d.table,w,h,PoolRoute(emptyList(),"ROLL"),pockets=d.pockets)
            trails=d.balls.mapIndexedNotNull { i,b->
                if(b.remembered)null else Trail(keys[i],b.number==0,b.center)
            }
            last=ms
        }
        val plan=pending ?: return rolls.firstOrNull()?.let {
            RouteDrawing(d.table,w,h,PoolRoute(it.path,"ROLL"),rolls=rolls)
        }
        val gap=skipped || ms-last>125
        skipped=false
        last=ms
        for (trail in trails) {
            if (trail.ended) continue
            val match=d.balls.getOrNull(keys.indexOfFirst { it==trail.key })
            if (match==null || match.remembered || (match.number==0)!=trail.cue) {
                trail.ended=true
                continue
            }
            val points=trail.actual
            val delta=(match.center-points.last()).length()
            if(trail.samples>=768) { trail.ended=true;continue }
            if(gap) {
                if(points.size>1)trail.segments+=points.toList()
                if(delta>.005)trail.gaps+=points.last() to match.center
                trail.actual=mutableListOf(match.center)
                trail.samples++
            } else if(delta>maxOf(.0025,1.0/d.table.h)) {
                points+=match.center
                trail.samples++
            }
        }
        if (trails.all { it.ended }) {
            reset()
            return rolls.firstOrNull()?.let { RouteDrawing(d.table,w,h,PoolRoute(it.path,"ROLL"),rolls=rolls) }
        }
        val drawing=if(liveRollSeen && rolls.isEmpty())plan.copy(board=null,aim=emptyList(),
            cueTail=emptyList(),route=PoolRoute(emptyList(),"ROLL")) else plan
        return drawing.copy(measured=trails.first().actual.toList(),
            others=trails.flatMap{it.segments}+trails.drop(1).mapNotNull { it.actual.takeIf { p -> p.size>1 }?.toList() },
            gaps=trails.flatMap{it.gaps},rolls=rolls)
    }

    private fun sameTable(a:Bounds,b:Bounds):Boolean {
        val drift=maxOf(3,a.h/120)
        return abs(a.l-b.l)<=drift && abs(a.t-b.t)<=drift &&
            abs(a.r-b.r)<=drift && abs(a.b-b.b)<=drift
    }
}
