package com.wutflow.app.pool

import kotlin.math.*

/** No pixels from a simulator or coordinates from a stored trial can
 * authorise a gesture. All positions belong to the current capture. */
internal data class LabScreen(val w:Int,val h:Int,val sw:Int,val sh:Int) {
    val valid get()=w>h && sw>sh && h>0 && sh>0 && abs(w.toDouble()*sh/(sw.toDouble()*h)-1)<.03
    fun project(p:V):V {
        val scale=min(w.toDouble()/sw,h.toDouble()/sh)
        return V((p.x-(w-sw*scale)/2)/scale,(p.y-(h-sh*scale)/2)/scale)
    }
}

internal sealed class LabAction(val screen:LabScreen,val time:Long) {
    class Rotate(s:LabScreen,t:Long,val path:LabDrag):LabAction(s,t)
    // Opening the selector is a tap. Only the drag carries a selection.
    class Spin(s:LabScreen,t:Long,val path:LabDrag,val selection:V?=null):LabAction(s,t)
    class Edit(s:LabScreen,t:Long,val path:LabDrag,val kind:TableEdit,val layout:StudyLayout,
               val before:Detection,val tools:StudyTools):LabAction(s,t)
    class Rack(s:LabScreen,t:Long,val point:V):LabAction(s,t)
    class Shoot(s:LabScreen,t:Long,val plan:PowerPlan):LabAction(s,t)
}

internal object PoolAutoStroke {
    fun valid(p:PowerPlan,s:LabScreen,percent:Int,angle:Double,at:Long,settings:LabSettings):Boolean =
        s.valid && !p.frame.ui.placing && !p.frame.ui.aimOnly && p.frame.ui.prohibited==null &&
            p.capturedAt==at && p.screenW==s.sw && p.screenH==s.sh &&
            p.frameW==s.w && p.frameH==s.h && p.target==percent && settings.allowsPower(p.target) &&
            p.endY>p.y && p.endY-p.y<=p.spanPx*settings.cap/100 &&
            p.angle!=null && abs(PoolAutoAim.error(angle,p.angle))<=PoolAutoAim.TOLERANCE

    /** Recognise a large ivory selector only after opening a measured spin
     * icon. Require a dark surround and a compact red indicator inside.
     * A timeout simply stops the session, without a dismissal tap. */
    fun selector(f:Pixels,desired:V):LabDrag? {
        if (desired.length() !in .0.. .85 || f.h<300 || f.w<=f.h) return null
        val x=f.w/2
        val y=f.h/2
        fun ivory(c:Int):Boolean {
            val r=c shr 16
            val g=c shr 8 and 255
            val b=c and 255
            return minOf(r,g,b)>135 && maxOf(r,g,b)-minOf(r,g,b)<65
        }
        val radii=(0 until 24).mapNotNull { i ->
            val axis=V.direction(i*15.0)
            fun pixel(r:Int)=f[x+(axis.x*r).roundToInt(),y+(axis.y*r).roundToInt()]
            val inner=f.h/5
            if (!ivory(pixel(inner))) return@mapNotNull null
            val r=(inner until f.h*43/100).firstOrNull { !ivory(pixel(it)) } ?: return@mapNotNull null
            val c=pixel(r+f.h/20)
            if (maxOf(c shr 16,c shr 8 and 255,c and 255)>124) null else r
        }.sorted()
        if (radii.size<20) return null
        val r=radii[radii.size/2]
        if (radii.count { abs(it-r)<r*.08 }<20) return null
        var red=0
        var face=0
        var n=0
        var sx=0L
        var sy=0L
        val step=max(1,r/60)
        for (j in -r..r step step) for (i in -r..r step step) {
            // The handle can reach the rim. Inspect the whole circle for
            // red, but measure ivory only inside its shaded outer edge.
            val distance=i*i+j*j
            if (distance>r*r) continue
            val c=f[x+i,y+j]
            if (distance<=r*r*.64) {
                n++
                if (ivory(c)) face++
            }
            if (c shr 16>160 && (c shr 8 and 255)<96 && (c and 255)<96) {
                red++;sx+=i;sy+=j
            }
        }
        if (face<n*.88 || red.toDouble() !in n*.002..n*.08 || hypot(sx.toDouble(),sy.toDouble())>red*r*.90) return null
        // Start on the actual red handle. Its centre can be a few pixels
        // above the sphere centre. The game commits on pointer up.
        val from=V(x+sx.toDouble()/red,y+sy.toDouble()/red)
        fun marker(p:V):Boolean {
            val c=f[p.x.roundToInt(),p.y.roundToInt()]
            return c shr 16>160 && (c shr 8 and 255)<96 && (c and 255)<96
        }
        if (marker(from)) return null
        val arcs=(0 until 16).count { i ->
            val axis=V.direction(i*22.5)
            (9..18).any { marker(from+axis*(it*.01*r)) }
        }
        if (arcs<12) return null
        // Returning to neutral is a drag back to the centre as well.
        return LabDrag(from,V(x+desired.x*r,y-desired.y*r))
    }
}
