package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Recovery policy shared by vision consumers. It proposes only camera gestures,
 * never taps, seed/tool paths, purchases or progress-panel buttons. */
internal object ActiveVision {
    enum class Problem { OCCLUDED, EDGE, SMALL, INCOMPLETE, MOVING, CONFLICT, POSITION }
    enum class Method { PAN, ZOOM_IN, ZOOM_OUT, RELOCALIZE, WAIT }
    data class Observation(val target: ScanBox?, val confidence: Double, val obstruction: ScanBox? = null,
                           val complete: Boolean = true, val detail: Boolean = true,
                           val steady: Boolean = true, val conflict: Boolean = false) {
        fun problem(frame: HarvestFrame): Problem = when {
            !steady -> Problem.MOVING
            obstruction != null -> Problem.OCCLUDED
            target == null -> Problem.POSITION
            !target.fits(frame.w, frame.h) || target.x < frame.w*.09 ||
                target.right > frame.w*.91 || target.y < frame.h*.12 || target.bottom > frame.h*.82 -> Problem.EDGE
            !detail -> Problem.SMALL
            !complete -> Problem.INCOMPLETE
            conflict -> Problem.CONFLICT
            else -> Problem.POSITION
        }
    }
    data class Move(val method: Method, val problem: Problem, val path: List<OverlayPoint> = emptyList(),
                    val pinch: Pinch? = null)
    data class Outcome(val problem: Problem, val method: Method, val dx: Int, val dy: Int,
                       val zoom: Int, val zoomRatio:Double, val before: Double, val after: Double, val elapsedMs: Long,
                       val success: Boolean)
    /** Bounded aggregate, not a new model or pseudo-label. A caller must provide
     * independent verified evidence before a successful observation counts. */
    class History(initial: Map<String, Pair<Int,Int>> = emptyMap(), private val persist: (Map<String,Pair<Int,Int>>,Outcome) -> Unit = {_,_->}) {
        private val totals = initial.toMutableMap()
        private fun key(p:Problem,m:Method) = "${p.name}/${m.name}"
        @Synchronized fun preference(p:Problem,m:Method):Double {
            val (n, wins) = totals[key(p,m)] ?: (0 to 0)
            return (wins+1.0)/(n+2.0)
        }
        @Synchronized fun record(outcome:Outcome) {
            val key=key(outcome.problem,outcome.method)
            val (n,w)=totals[key]?: (0 to 0)
            totals[key]=(n+1) to (w+if(outcome.success)1 else 0)
            persist(totals.toMap(),outcome)
        }
    }
    /** A different technique is tried after an unsuccessful one. No recovery
     * work, allocations or captures on the fast path when the frame is clear. */
    class Session(private val history:History=History(), private val trace:(Outcome)->Unit={}) {
        private data class Pending(val move:Move,val confidence:Double,val time:Long)
        private var pending:Pending?=null
        private val tried=mutableSetOf<Pair<Problem,Method>>()
        private var start:Long?=null
        private var actions=0
        /** A finished crop action starts a new recovery budget, but keeps
         * accumulated verified history shared by the same visit. */
        fun nextAction(){pending=null;tried.clear();start=null;actions=0}
        fun timedOut(now:Long)=start?.let{now-it>=12_000}==true
        fun exhausted(now:Long) = actions>=4 || timedOut(now)
        fun observe(now:Long, confidence:Double, verified:Boolean) {
            val p=pending?:return
            val path=p.move.path
            val zoomRatio=p.move.pinch?.let{pinch->
                fun separation(i:Int)=kotlin.math.hypot((pinch.first[i].x-pinch.second[i].x).toDouble(),
                    (pinch.first[i].y-pinch.second[i].y).toDouble())
                separation(1)/separation(0).coerceAtLeast(1.0)
            }?:1.0
            val outcome=Outcome(p.move.problem,p.move.method,
                if(path.size==2)path[1].x-path[0].x else 0,
                if(path.size==2)path[1].y-path[0].y else 0,
                if(p.move.method==Method.ZOOM_IN)1 else if(p.move.method==Method.ZOOM_OUT)-1 else 0,
                zoomRatio,p.confidence,confidence,(now-p.time).coerceAtLeast(0),
                verified && confidence>p.confidence+.01)
            history.record(outcome);trace(outcome);pending=null
        }
        fun choose(f:HarvestFrame, controls:ScanBox?, observation:Observation, obstacles:List<ScanBox>, now:Long,
                   objects:List<ScanBox> = emptyList(), fit:LayoutFit?=null, memory:CameraLawn.Memory?=null):Move? {
            if(exhausted(now))return null
            if(start==null)start=now
            val problem=observation.problem(f)
            // Explicit reasons control which alternatives are safe/useful.
            val choices=when(problem){
                Problem.OCCLUDED -> listOf(Method.PAN,Method.RELOCALIZE,Method.ZOOM_OUT)
                Problem.EDGE -> if(observation.complete) listOf(Method.PAN,Method.ZOOM_OUT,Method.RELOCALIZE)
                    else listOf(Method.ZOOM_OUT,Method.PAN,Method.RELOCALIZE)
                Problem.SMALL -> listOf(Method.ZOOM_IN,Method.PAN,Method.RELOCALIZE)
                Problem.INCOMPLETE -> listOf(Method.ZOOM_OUT,Method.PAN,Method.RELOCALIZE)
                Problem.MOVING -> listOf(Method.WAIT,Method.RELOCALIZE)
                Problem.CONFLICT -> listOf(Method.ZOOM_IN,Method.PAN,Method.RELOCALIZE)
                Problem.POSITION -> listOf(Method.RELOCALIZE,Method.ZOOM_OUT)
            }
            val blocked=obstacles+listOfNotNull(observation.obstruction)
            // Keep the primary physical remedy preferred initially; successful
            // verified history can reorder the alternatives for this problem.
            val origins = objects + listOfNotNull(observation.target)
            val ranked=choices.sortedByDescending{ history.preference(problem,it) - choices.indexOf(it)*.08 }
            for(method in ranked){
                if(!tried.add(problem to method))continue
                val move=when(method){
                    Method.PAN -> shortPan(f,controls,observation.target,blocked,observation.obstruction,origins)
                        ?.let{Move(method,problem,it)}
                    Method.ZOOM_IN,Method.ZOOM_OUT -> FarmCamera.pinch(f,controls,blocked+origins,method==Method.ZOOM_IN,fit=fit,memory=memory)
                        ?.let{Move(method,problem,pinch=it)}
                    else -> Move(method,problem)
                }?:continue
                actions++;pending=Pending(move,observation.confidence,now)
                return move
            }
            return null
        }
    }

    /** Start and end on safe, visible play area. A growth panel (including the
     * adjacent diamond purchase control) and interactive UI are excluded.
     * Direction is based on free screen space, not a fixed swipe sequence. */
    fun shortPan(f:HarvestFrame,mask:ScanBox?,target:ScanBox?,obstacles:List<ScanBox>,panel:ScanBox?,
                 objects:List<ScanBox> = emptyList()):List<OverlayPoint>? {
        target?:return null
        if(PlantingVision.covered(f))return null
        val cx=target.x+target.w/2;val cy=target.y+target.h/2
        val n=(f.h*.075).roundToInt().coerceAtLeast(12)
        val paths=listOf(0 to -n,0 to n,-n to 0,n to 0,-n to -n,n to -n,-n to n,n to n)
        val desiredX=f.w*.5-cx
        val desiredY=(if(panel!=null)f.h*.42 else f.h*.48)-cy
        val directions=paths.sortedByDescending{(dx,dy)->dx*desiredX+dy*desiredY}
        val growth=SowResultEvidence.growthPanel(f)
        val safe=ScanBox((f.w*.12).toInt(),(f.h*.15).toInt(),(f.w*.76).toInt(),(f.h*.64).toInt())
        val lawn=CameraLawn(f,objects+obstacles+listOfNotNull(target,panel,growth,mask))
        for(useTerrain in listOf(false,true)) for(preferOutsideTarget in listOf(true,false)) for((dx,dy) in directions){
            val moved=target.copy(x=target.x+dx,y=target.y+dy)
            // Never move an already clipped target farther off-screen.
            val oldVisible=visibleArea(target,safe)
            val newVisible=visibleArea(moved,safe)
            if(newVisible<oldVisible || newVisible==0L)continue
            for(p in CameraPanSafety.cameraPoints(f)){
                if (!(if(useTerrain)lawn.clearTerrain(p.x,p.y) else lawn.clear(p.x,p.y))) continue
                val q=OverlayPoint(p.x+dx,p.y+dy)
                val pad=maxOf(6,f.h/36)
                val sweep=ScanBox(minOf(p.x,q.x)-pad,minOf(p.y,q.y)-pad,abs(dx)+2*pad+1,abs(dy)+2*pad+1)
                if(!sweep.fits(f.w,f.h) || mask?.overlaps(sweep)==true ||
                    obstacles.any{it.overlaps(sweep)} || growth?.overlaps(sweep)==true || panel?.overlaps(sweep)==true || (preferOutsideTarget && target.overlaps(sweep)) ||
                    q.x !in safe.x until safe.right || q.y !in safe.y until safe.bottom)continue
                return listOf(p,q)
            }
        }
        return null
    }
    private fun visibleArea(a:ScanBox,b:ScanBox):Long =
        (minOf(a.right,b.right)-maxOf(a.x,b.x)).coerceAtLeast(0).toLong() *
            (minOf(a.bottom,b.bottom)-maxOf(a.y,b.y)).coerceAtLeast(0)

    /** Route only through connected, positively bare cells. No crossing a
     * planted/unknown diamond to reach another vacancy. */
    fun vacancyRoute(field:VisibleWheatField,bare:Set<Int>,selected:Int):List<OverlayPoint> {
        if(selected !in bare || bare.any{it !in field.points.indices})return emptyList()
        var best=listOf(selected)
        val path=mutableListOf(selected)
        fun walk(i:Int){
            if(path.size>best.size)best=path.toList()
            val c=field.cells[i]
            for(j in bare)if(j !in path && abs(c.row-field.cells[j].row)+abs(c.col-field.cells[j].col)==1){
                path+=j;walk(j);path.removeAt(path.lastIndex)
            }
        }
        walk(selected)
        return best.map{field.points[it]}
    }
}
