package com.wutflow.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.min

internal fun cropColor(state: WheatVisualState?) = when (state) {
    WheatVisualState.READY -> Color.rgb(255,196,71)
    WheatVisualState.GROWING -> Color.rgb(131,235,115)
    WheatVisualState.EMPTY -> Color.rgb(214,136,89)
    else -> Color.rgb(151,177,187)
}

/** North is the original screen's up direction. Unknown territory stays unpainted. */
internal class SurveyMap(context: Context): View(context) {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
    private var memory=SurveySnapshot()
    private var history=FloatArray(0)
    private var farm: FarmPlan?=null
    private var camera: FarmPose?=null
    private var scan: SurveyFrame?=null
    private var left=0f
    private var right=1f
    private var top=0f
    private var bottom=1f

    fun update(plan: FarmPlan,snapshot: SurveySnapshot,pose: FarmPose?,survey: SurveyFrame?) {
        if (farm!==plan || memory.explored!=snapshot.explored) {
            history=FloatArray(snapshot.explored.size*2)
            left=0f; right=1f; top=0f; bottom=1f
            fun include(p: CalibrationPoint) {
                val x=p.x/1e6f
                val y=p.y/1e6f
                left=minOf(left,x); right=maxOf(right,x)
                top=minOf(top,y); bottom=maxOf(bottom,y)
            }
            for ((i,c) in snapshot.explored.withIndex()) {
                val p=plan.field.at(c.col.toDouble(),c.row.toDouble())
                include(p)
                history[2*i]=p.x/1e6f
                history[2*i+1]=p.y/1e6f
            }
            for (c in plan.places.keys) include(plan.field.at(c.col.toDouble(),c.row.toDouble()))
        }
        farm=plan
        camera=pose
        memory=snapshot
        scan=survey
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.rgb(13,31,39))
        val plan=farm ?: return
        val d=resources.displayMetrics.density
        val inv=camera?.inverse()
        val l=minOf(left,inv?.x?.toFloat() ?: 0f)
        val r=maxOf(right,inv?.let { (it.x+it.scale).toFloat() } ?: 1f)
        val t=minOf(top,inv?.y?.toFloat() ?: 0f)
        val b=maxOf(bottom,inv?.let { (it.y+it.scale).toFloat() } ?: 1f)
        val scale=min((width-12*d)/((r-l)*plan.aspect.toFloat()),(height-12*d)/(b-t))
        if (scale<=0f) return
        val sx=scale*plan.aspect.toFloat()
        canvas.save()
        canvas.translate((width-(l+r)*sx)/2,(height-(t+b)*scale)/2)
        pen.style=Paint.Style.FILL
        pen.color=Color.rgb(55,126,160)
        val dot=(scale*.022f).coerceIn(.45f*d,2f*d)
        for (i in history.indices step 2) canvas.drawCircle(history[i]*sx,history[i+1]*scale,dot,pen)
        fun mark(c: FarmCell,radius: Float) {
            val p=plan.field.at(c.col.toDouble(),c.row.toDouble())
            canvas.drawCircle(p.x/1e6f*sx,p.y/1e6f*scale,radius,pen)
        }
        memory.rails?.let {
            val p=plan.field.at(it.col,it.row)
            pen.color=Color.rgb(255,150,43)
            canvas.drawCircle(p.x/1e6f*sx,p.y/1e6f*scale,3*d,pen)
        }
        plan.alignment?.let { marks ->
            pen.style=Paint.Style.STROKE
            pen.strokeWidth=1.4f*d
            fun outline(q: CalibrationQuad,color: Int) {
                pen.color=color
                for (i in 0..3) {
                    val a=q.corners[i]
                    val b=q.corners[(i+1)%4]
                    canvas.drawLine(a.x/1e6f*sx,a.y/1e6f*scale,b.x/1e6f*sx,b.y/1e6f*scale,pen)
                }
            }
            outline(marks.fence,Color.rgb(255,216,89))
            outline(plan.field.outer,Color.rgb(28,255,207))
            pen.style=Paint.Style.FILL
        }
        for ((c,item) in plan.places) {
            pen.color=if (item.anchor?.usable==true) Color.CYAN else Color.LTGRAY
            mark(c,2*d)
        }
        for ((c,record) in scan?.current.orEmpty()) {
            pen.color=cropColor(record.state)
            mark(c,1.6f*d)
        }
        if (inv!=null) {
            pen.style=Paint.Style.STROKE
            pen.strokeWidth=1.25f*d
            pen.color=Color.WHITE
            val bounds=plan.game
            fun x(edge: Int) = ((inv.x+edge/1e6*inv.scale)*sx).toFloat()
            fun y(edge: Int) = ((inv.y+edge/1e6*inv.scale)*scale).toFloat()
            canvas.drawRect(x(bounds.left),y(bounds.top),x(bounds.right),y(bounds.bottom),pen)
        }
        canvas.restore()
    }
}
