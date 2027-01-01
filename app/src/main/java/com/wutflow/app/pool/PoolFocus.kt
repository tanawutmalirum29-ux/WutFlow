package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sqrt

/** A diagnostic of the current heading. No alternative angles, target selection
 * or inputs. All indices address that exact frame, including anonymous balls. */
internal data class PoolFocus(
    val basis:String, val end:String, val path:List<V>, val target:Int?=null, val touch:V?=null,
    val route:PoolRoute?=null,val board:BoardPlan?=null,val cueTail:List<V> = emptyList()
) {
    fun json():JSONObject=JSONObject().put("basis",basis).put("end",end)
        .put("path",JSONArray(path.map { it.xy() })).put("target_index",target)
        .put("touch",touch?.xy())

    companion object {
        /** Only the part of the frozen physics forecast before the first
         * interaction. The surface contact differs from the cue centre. */
        fun fromTrace(balls:List<Ball>,trace:Trace,previewPct:Int?=null,fromHistory:Boolean=false,
                      pockets:List<V> = emptyList()):PoolFocus {
            val event=trace.events.firstOrNull { it.id==0 || it.kind==Impact.BALL && it.other==0 }
            val points=trace.path.filter { it.id==0 && (event==null || it.ms<=event.ms) }
            // Retain curvature and both endpoints, with bounded trace cost.
            val steps=minOf(8,points.lastIndex).coerceAtLeast(1)
            val line=(0..steps).map { points[it*points.lastIndex/steps].p }
            val index=if (event?.kind==Impact.BALL) {
                val other=if (event.id==0) event.other else event.id
                balls.indexOfFirst { it.id==other }.takeIf { it>=0 }
            } else null
            val board=BoardPlan.fromTrace(balls,trace,previewPct==null,showShortCue=previewPct!=null,pockets=pockets)
            val route=index?.let { PoolRoute.plan(balls[it],trace,requireNotNull(event).ms) }
            return PoolFocus(if (previewPct==null) "PLAN" else "PREVIEW",event?.kind?.name ?: "STOP",
                line,index,event?.contact,if (previewPct==null) route else route?.copy(calibrated=false),
                if (previewPct==null) board else board.copy(previewPct=previewPct,fromHistory=fromHistory,
                    lines=if (trace.stopped) board.lines else board.lines.filter { it.cue },contactOnly=!trace.stopped))
        }

        /** The red prohibition marker can replace the white ghost. Only
         * infer a DISPLAY heading when it fits one independently observed
         * blocker and the current white ball; it never authorizes a stroke. */
        fun previewHeading(d:Detection):Double? {
            val cue=d.balls.singleOrNull { it.number==0 && it.confidence>=.74 } ?: return null
            d.ui.aimAngle?.let { return it }
            d.ui.cueAngle?.let { return it }
            val mark=d.ui.prohibited ?: return null
            if (PoolProhibition.target(d)==null || (mark-cue.center).length()<cue.radius*.10) return null
            return ((mark-cue.center).degrees()+360)%360
        }

        /** Straight projection of the measured direction, without any
         * assumption about speed or whether the cue reaches the endpoint. */
        fun direction(d:Detection,image:Pixels?=null):PoolFocus? {
            val cue=d.balls.singleOrNull { it.number==0 && it.confidence>=.74 } ?: return null
            val angle=previewHeading(d) ?: return null
            val v=V.direction(angle)
            val p=cue.center
            val r=cue.radius
            fun edge(x:Double,dx:Double,limit:Double)=when {
                dx>1e-8 -> (limit-r-x)/dx
                dx< -1e-8 -> (r-x)/dx
                else -> Double.POSITIVE_INFINITY
            }
            val rail=minOf(edge(p.x,v.x,2.0),edge(p.y,v.y,1.0))
            val boundary=PoolMouths.read(d.pockets)?.limit(p,v,r,rail) ?: rail
            if (!boundary.isFinite() || boundary<=0) return null
            val tolerance=maxOf(.004,2.0/d.table.h)
            var nearest=boundary
            var index:Int?=null
            var uncertain=Double.POSITIVE_INFINITY
            var certainBlock=Double.POSITIVE_INFINITY
            for ((i,b) in d.balls.withIndex()) {
                if (b===cue) continue
                val delta=b.center-p
                val forward=delta dot v
                if (forward<=0) continue
                val side=abs(delta dot v.normal())
                val radius=r+b.radius
                if (side>radius+tolerance) continue
                val distance=(forward-sqrt(maxOf(0.0,radius*radius-side*side))).coerceAtLeast(0.0)
                if (distance>boundary+tolerance) continue
                if (side<radius-tolerance) certainBlock=minOf(certainBlock,distance)
                if (side>=radius-tolerance || abs(distance-nearest)<=tolerance)
                    uncertain=minOf(uncertain,distance)
                if (distance<nearest) { nearest=distance; index=i }
            }
            // If the game drew a verified ghost, use that centre rather
            // than a radius intersection inferred from noisy ball outlines.
            d.ui.guide?.let { guide ->
                val target=d.balls.getOrNull(guide.target)
                val along=(guide.centre-p) dot v
                if(target!=null && along>tolerance && along<=boundary+tolerance &&
                    (index==guide.target || nearest>=along-r*.8) && uncertain>=along-r*.8) {
                    val axis=guide.objectExit ?: (target.center-guide.centre).unit()
                    val ray=PoolRoute.ray(d,guide.target,guide.centre,axis)
                    val tail=guide.cueExit?.let { out ->
                        PoolRoute.rayFrom(d,guide.centre,r,out,setOf(guide.target,d.balls.indexOf(cue)))?.points
                    }.orEmpty()
                    val touch=guide.centre+(target.center-guide.centre).unit()*r
                    return PoolFocus("AIM","BALL",listOf(p,guide.centre),guide.target,touch,ray,cueTail=tail)
                }
            }
            val basis=if (d.ui.aimAngle!=null || d.ui.prohibited!=null) "AIM" else "CUE"
            // A game-painted ring at the rail is independent evidence that
            // a nearby grazing outline did not block the initial ray. Do
            // not let subpixel radius uncertainty erase the whole preview.
            val railContact=d.ui.contact?.takeIf { d.ui.aimAngle!=null &&
                (it-(p+v*boundary)).length()<=maxOf(2*tolerance,r*.65) }
            if (railContact!=null && certainBlock>=boundary-tolerance)
                return PoolFocus(basis,"LIMIT",listOf(p,railContact))
            if (uncertain<=nearest+tolerance || nearest<=tolerance)
                return PoolFocus(basis,"UNCERTAIN",listOf(p,p+v*minOf(uncertain,nearest)))
            val centre=p+v*nearest
            val target=index?.let { d.balls[it] }
            val touch=target?.let { centre+(it.center-centre).unit()*r }
            return PoolFocus(basis,if (target==null) "LIMIT" else "BALL",listOf(p,centre),index,touch,
                index?.let {
                    val axis=image?.let { pixels -> PoolVision.outgoing(pixels,d.table,d.balls[it],centre) }
                    PoolRoute.ray(d,it,centre,axis)
                })
        }
    }
}

/** Immutable samples retained only within the active session. The UI never
 * draws into the capture. A short-lived candidate bridges meter release. */
internal data class FocusFrame(val pixels:Pixels,val detection:Detection,val focus:PoolFocus?,
                               val index:Long,val ms:Long,val guide:RouteDrawing?=null,val exactPrediction:Boolean=false,val survey:BoardSurvey?=null)

internal class FocusHistory {
    var current:FocusFrame?=null
        private set
    var before:FocusFrame?=null
        private set
    var lastTrails:FocusFrame?=null
        private set
    private var candidate:FocusFrame?=null
    private var running=false

    fun update(frame:FocusFrame?,moving:Boolean) {
        current=frame
        if (moving && !running) {
            lastTrails=null
            before=candidate?.takeIf { frame!=null && frame.ms-it.ms in 1..350 &&
                frame.pixels.w==it.pixels.w && frame.pixels.h==it.pixels.h &&
                sameTable(frame.detection.table,it.detection.table) }
        }
        val observed=frame?.guide
        val frozen=before
        val original=frozen?.guide
        if (moving && original!=null && observed!=null && observed.hasMotion &&
            (observed.motionOrigin ?: observed.route)===original.route) {
            // Keep the same pre-shot pixels. New measured points must come
            // from the exact prediction frozen at release.
            before=frozen.copy(guide=original.copy(measured=observed.measured,
                others=observed.others,gaps=observed.gaps,trails=observed.trails))
            if (observed.trails.isNotEmpty()) lastTrails=before
        } else if (moving && frame!=null && observed!=null && observed.trails.isNotEmpty()) {
            // A missed preview or a session started mid-stroke still has
            // real paths. Do not label a moving image as the pre-shot frame.
            lastTrails=frame
        }
        running=moving
        if (frame==null || moving || frame.focus!=null) candidate=frame?.takeIf { !moving && it.focus!=null }
        else if (candidate?.let { frame.ms-it.ms>350 }==true) candidate=null
    }

    private fun sameTable(a:Bounds,b:Bounds):Boolean {
        val drift=maxOf(3,a.h/120)
        return abs(a.l-b.l)<=drift && abs(a.t-b.t)<=drift &&
            abs(a.r-b.r)<=drift && abs(a.b-b.b)<=drift
    }

    fun pause() { candidate=null; running=false }
    fun reset() { current=null; before=null; lastTrails=null; pause() }
}
